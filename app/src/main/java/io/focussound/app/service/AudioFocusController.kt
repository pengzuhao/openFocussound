package io.focussound.app.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler

enum class AudioFocusGrantResult {
    GRANTED,
    DELAYED,
    FAILED,
}

/**
 * Callbacks invoked by [AudioFocusController] in response to audio focus or noisy-output events.
 */
interface AudioFocusCallbacks {
    fun onStartOrResumePlayback()
    fun onPausePlayback(transientLoss: Boolean)
    fun onDuckVolume(gain: Float)
}

/**
 * Abstraction over Android's [AudioManager] focus APIs (API 26+) so all audio focus transitions
 * can be exhaustively verified in deterministic JVM unit tests.
 */
interface AudioFocusBackend {
    fun requestFocus(listener: (Int) -> Unit): AudioFocusGrantResult
    fun abandonFocus()
}

/**
 * Production API 26+ [AudioFocusRequest.Builder] adapter configured for `USAGE_MEDIA` /
 * `CONTENT_TYPE_MUSIC` with smooth ducking and delayed focus support.
 */
class AndroidAudioFocusBackend(
    context: Context,
    private val callbackHandler: Handler,
) : AudioFocusBackend {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val lock = Any()
    private var activeRequest: AudioFocusRequest? = null

    override fun requestFocus(listener: (Int) -> Unit): AudioFocusGrantResult {
        synchronized(lock) {
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()

            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setAcceptsDelayedFocusGain(true)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener({ focusChange -> listener(focusChange) }, callbackHandler)
                .build()

            activeRequest = request
            return when (audioManager.requestAudioFocus(request)) {
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> AudioFocusGrantResult.GRANTED
                AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> AudioFocusGrantResult.DELAYED
                else -> {
                    activeRequest = null
                    AudioFocusGrantResult.FAILED
                }
            }
        }
    }

    override fun abandonFocus() {
        synchronized(lock) {
            val req = activeRequest ?: return
            activeRequest = null
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
    }
}

/**
 * Pure state machine coordinating Android AudioFocus transitions (`GAIN`, `LOSS`,
 * `LOSS_TRANSIENT`, `LOSS_TRANSIENT_CAN_DUCK`) and `ACTION_AUDIO_BECOMING_NOISY`.
 */
class AudioFocusController(
    private val backend: AudioFocusBackend,
    private val callbacks: AudioFocusCallbacks,
    private val isCurrentlyPlayingProvider: () -> Boolean,
    private val duckGain: Float = DEFAULT_DUCK_GAIN,
) {
    private val lock = Any()

    @Volatile
    var hasFocus: Boolean = false
        private set

    @Volatile
    var isDucked: Boolean = false
        private set

    @Volatile
    var pausedByTransientLoss: Boolean = false
        private set

    @Volatile
    var playbackDelayed: Boolean = false
        private set

    fun requestFocus(): AudioFocusGrantResult {
        val result: AudioFocusGrantResult
        var restoreNormalGain = false
        synchronized(lock) {
            if (hasFocus) {
                if (isDucked) {
                    isDucked = false
                    restoreNormalGain = true
                }
                pausedByTransientLoss = false
                playbackDelayed = false
                result = AudioFocusGrantResult.GRANTED
            } else {
                result = backend.requestFocus { focusChange ->
                    onAudioFocusChange(focusChange)
                }
                when (result) {
                    AudioFocusGrantResult.GRANTED -> {
                        hasFocus = true
                        if (isDucked) {
                            isDucked = false
                            restoreNormalGain = true
                        }
                        pausedByTransientLoss = false
                        playbackDelayed = false
                    }
                    AudioFocusGrantResult.DELAYED -> {
                        hasFocus = false
                        playbackDelayed = true
                        pausedByTransientLoss = false
                    }
                    AudioFocusGrantResult.FAILED -> {
                        hasFocus = false
                        playbackDelayed = false
                        pausedByTransientLoss = false
                    }
                }
            }
        }
        if (restoreNormalGain) {
            callbacks.onDuckVolume(NORMAL_GAIN)
        }
        return result
    }

    fun onAudioFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> handleGain()
            AudioManager.AUDIOFOCUS_LOSS -> handlePermanentLoss()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> handleTransientLoss()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> handleDuck()
        }
    }

    fun onAudioBecomingNoisy() {
        var shouldPause = false
        var restoreGain = false
        synchronized(lock) {
            pausedByTransientLoss = false
            playbackDelayed = false
            if (isDucked) {
                isDucked = false
                restoreGain = true
            }
            shouldPause = isCurrentlyPlayingProvider()
        }
        if (restoreGain) {
            callbacks.onDuckVolume(NORMAL_GAIN)
        }
        if (shouldPause) {
            callbacks.onPausePlayback(transientLoss = false)
        }
    }

    fun abandonFocus() {
        var restoreGain = false
        synchronized(lock) {
            hasFocus = false
            pausedByTransientLoss = false
            playbackDelayed = false
            if (isDucked) {
                isDucked = false
                restoreGain = true
            }
            backend.abandonFocus()
        }
        if (restoreGain) {
            callbacks.onDuckVolume(NORMAL_GAIN)
        }
    }

    private fun handleGain() {
        var restoreGain = false
        var shouldResume = false
        synchronized(lock) {
            hasFocus = true
            if (isDucked) {
                isDucked = false
                restoreGain = true
            }
            if (pausedByTransientLoss || playbackDelayed) {
                pausedByTransientLoss = false
                playbackDelayed = false
                shouldResume = true
            }
        }
        if (restoreGain) {
            callbacks.onDuckVolume(NORMAL_GAIN)
        }
        if (shouldResume) {
            callbacks.onStartOrResumePlayback()
        }
    }

    private fun handlePermanentLoss() {
        var restoreGain = false
        synchronized(lock) {
            hasFocus = false
            pausedByTransientLoss = false
            playbackDelayed = false
            if (isDucked) {
                isDucked = false
                restoreGain = true
            }
            backend.abandonFocus()
        }
        if (restoreGain) {
            callbacks.onDuckVolume(NORMAL_GAIN)
        }
        callbacks.onPausePlayback(transientLoss = false)
    }

    private fun handleTransientLoss() {
        var restoreGain = false
        var shouldPause = false
        synchronized(lock) {
            hasFocus = false
            val playing = isCurrentlyPlayingProvider()
            if (playing) {
                pausedByTransientLoss = true
                shouldPause = true
            }
            if (isDucked) {
                isDucked = false
                restoreGain = true
            }
        }
        if (restoreGain) {
            callbacks.onDuckVolume(NORMAL_GAIN)
        }
        if (shouldPause) {
            callbacks.onPausePlayback(transientLoss = true)
        }
    }

    private fun handleDuck() {
        synchronized(lock) {
            isDucked = true
        }
        callbacks.onDuckVolume(duckGain.coerceIn(0.05f, 1.0f))
    }

    companion object {
        const val DEFAULT_DUCK_GAIN = 0.25f
        const val NORMAL_GAIN = 1.0f
    }
}
