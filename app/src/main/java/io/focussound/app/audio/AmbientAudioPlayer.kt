package io.focussound.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import io.focussound.dsp.DEFAULT_SAMPLE_RATE
import io.focussound.dsp.FadeCurve
import io.focussound.dsp.SoundscapeMixer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Abstraction over real-time PCM-16 stereo audio output so [AmbientAudioPlayer] can run
 * with Android [AudioTrack] in production and deterministic fakes in JVM unit tests.
 */
interface PcmAudioSink {
    fun open(sampleRate: Int, bufferSizeBytes: Int)
    fun play()
    fun write(pcm: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int
    fun stopAndRelease()
}

/**
 * Production Android [AudioTrack] streaming sink (44.1 kHz, Stereo, 16-bit PCM).
 */
class AndroidAudioTrackSink : PcmAudioSink {
    private val trackRef = AtomicReference<AudioTrack?>(null)

    override fun open(sampleRate: Int, bufferSizeBytes: Int) {
        stopAndRelease()
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(bufferSizeBytes)

        val audioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        val created = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(audioFormat)
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (created.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { created.release() }
            throw IllegalStateException("Failed to initialize AudioTrack (state=${created.state})")
        }
        trackRef.set(created)
    }

    override fun play() {
        trackRef.get()?.play()
    }

    override fun write(pcm: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int {
        val t = trackRef.get() ?: return -1
        return try {
            t.write(pcm, offsetInShorts, sizeInShorts, AudioTrack.WRITE_BLOCKING)
        } catch (_: IllegalStateException) {
            -1
        }
    }

    override fun stopAndRelease() {
        val t = trackRef.getAndSet(null) ?: return
        try {
            val state = t.playState
            if (state == AudioTrack.PLAYSTATE_PLAYING || state == AudioTrack.PLAYSTATE_PAUSED) {
                if (state == AudioTrack.PLAYSTATE_PLAYING) {
                    t.pause()
                }
                t.flush()
                t.stop()
            }
        } catch (_: IllegalStateException) {
            // Track already stopped
        } finally {
            runCatching { t.release() }
        }
    }
}

/**
 * Background-thread real-time ambient audio player pulling live stereo PCM-16 frames from
 * [SoundscapeMixer] and streaming them to Android [AudioTrack].
 */
class AmbientAudioPlayer(
    private val mixer: SoundscapeMixer,
    private val sinkFactory: () -> PcmAudioSink = { AndroidAudioTrackSink() },
    private val framesPerBuffer: Int = 1024,
) {
    private val running = AtomicBoolean(false)
    private val generation = AtomicLong(0L)
    private val lock = Any()
    private var audioThread: Thread? = null
    private var activeSink: PcmAudioSink? = null

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _peakLevel = MutableStateFlow(0f)
    val peakLevel: StateFlow<Float> = _peakLevel.asStateFlow()

    fun start(fadeInSeconds: Float = 0.6f) {
        synchronized(lock) {
            if (running.get()) return
            val sessionToken = generation.incrementAndGet()
            running.set(true)
            _isPlaying.value = true

            if (fadeInSeconds > 0f) {
                mixer.fadeEnvelope.setImmediate(0f)
                mixer.fadeEnvelope.startFadeIn(fadeInSeconds, FadeCurve.COSINE)
            } else {
                mixer.fadeEnvelope.setImmediate(1f)
            }

            val sink = sinkFactory()
            activeSink = sink
            val sampleRate = mixer.sampleRate.takeIf { it > 0 } ?: DEFAULT_SAMPLE_RATE
            val bufferBytes = framesPerBuffer * 2 * 2 // stereo * 2 bytes/sample

            val thread = Thread({
                try {
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                    sink.open(sampleRate, bufferBytes)
                    if (!running.get() || generation.get() != sessionToken) {
                        return@Thread
                    }
                    sink.play()
                    val pcmBuffer = ShortArray(framesPerBuffer * 2)

                    var consecutiveZeroWrites = 0
                    while (running.get() && generation.get() == sessionToken) {
                        mixer.renderPcm16Interleaved(framesPerBuffer, pcmBuffer)
                        if (!running.get() || generation.get() != sessionToken) break
                        _peakLevel.value = mixer.lastPeakLevel
                        val written = sink.write(pcmBuffer, 0, pcmBuffer.size)
                        if (written < 0) {
                            break
                        }
                        if (written == 0) {
                            if (++consecutiveZeroWrites >= MAX_CONSECUTIVE_ZERO_WRITES) {
                                break
                            }
                            try {
                                Thread.sleep(5L)
                            } catch (_: InterruptedException) {
                                break
                            }
                        } else {
                            consecutiveZeroWrites = 0
                        }
                    }
                } finally {
                    sink.stopAndRelease()
                    synchronized(lock) {
                        if (generation.get() == sessionToken) {
                            running.set(false)
                            if (activeSink === sink) activeSink = null
                            if (audioThread === Thread.currentThread()) audioThread = null
                            _isPlaying.value = false
                            _peakLevel.value = 0f
                        }
                    }
                }
            }, "FocusSound-AudioThread-$sessionToken")
            thread.isDaemon = true
            audioThread = thread
            thread.start()
        }
    }

    fun stop() {
        val threadToJoin: Thread?
        val sinkToStop: PcmAudioSink?
        synchronized(lock) {
            generation.incrementAndGet()
            val wasRunning = running.getAndSet(false)
            threadToJoin = audioThread
            audioThread = null
            sinkToStop = activeSink
            activeSink = null
            _isPlaying.value = false
            _peakLevel.value = 0f
            if (!wasRunning && threadToJoin == null && sinkToStop == null) {
                return
            }
        }
        // Release/stop sink FIRST to immediately unblock native AudioTrack.write(WRITE_BLOCKING)
        // without stalling the caller thread for 250ms, then interrupt & join cleanly.
        sinkToStop?.stopAndRelease()
        threadToJoin?.interrupt()
        if (threadToJoin != null && threadToJoin.isAlive) {
            try {
                threadToJoin.join(1_000L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    fun release() {
        stop()
    }

    companion object {
        private const val MAX_CONSECUTIVE_ZERO_WRITES = 16
    }
}
