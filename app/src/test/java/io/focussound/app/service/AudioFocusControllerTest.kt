package io.focussound.app.service

import android.media.AudioManager
import io.focussound.dsp.ProceduralSoundEngine
import io.focussound.dsp.ScenePresetStore
import io.focussound.dsp.SoundscapeMixer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

private class FakeAudioFocusBackend(
    var nextGrantResult: AudioFocusGrantResult = AudioFocusGrantResult.GRANTED,
) : AudioFocusBackend {
    var requestCount = 0
    var abandonCount = 0
    private var activeListener: ((Int) -> Unit)? = null

    override fun requestFocus(listener: (Int) -> Unit): AudioFocusGrantResult {
        requestCount += 1
        activeListener = listener
        return nextGrantResult
    }

    override fun abandonFocus() {
        abandonCount += 1
        activeListener = null
    }

    fun dispatchFocusChange(focusChange: Int) {
        activeListener?.invoke(focusChange)
    }
}

private class RecordingAudioFocusCallbacks : AudioFocusCallbacks {
    var playing = false
    var resumeCount = 0
    var pauseCount = 0
    var lastPauseWasTransient: Boolean? = null
    val duckGains = mutableListOf<Float>()

    override fun onStartOrResumePlayback() {
        resumeCount += 1
        playing = true
    }

    override fun onPausePlayback(transientLoss: Boolean) {
        pauseCount += 1
        lastPauseWasTransient = transientLoss
        playing = false
    }

    override fun onDuckVolume(gain: Float) {
        duckGains.add(gain)
    }
}

class AudioFocusControllerTest {

    @Test
    fun permanentLossPausesAndAbandonsWithoutAutoResumeOnLaterGain() {
        val backend = FakeAudioFocusBackend(AudioFocusGrantResult.GRANTED)
        val callbacks = RecordingAudioFocusCallbacks().apply { playing = true }
        val controller = AudioFocusController(
            backend = backend,
            callbacks = callbacks,
            isCurrentlyPlayingProvider = { callbacks.playing },
        )

        assertEquals(AudioFocusGrantResult.GRANTED, controller.requestFocus())
        assertTrue(controller.hasFocus)

        backend.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(controller.hasFocus)
        assertFalse(controller.pausedByTransientLoss)
        assertEquals(1, callbacks.pauseCount)
        assertEquals(false, callbacks.lastPauseWasTransient)
        assertEquals(1, backend.abandonCount)

        // Even if a stray AUDIOFOCUS_GAIN arrives later, permanent loss must NOT auto-resume
        controller.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(0, callbacks.resumeCount)
    }

    @Test
    fun transientLossPausesWhilePlayingAndResumesOnGain() {
        val backend = FakeAudioFocusBackend(AudioFocusGrantResult.GRANTED)
        val callbacks = RecordingAudioFocusCallbacks().apply { playing = true }
        val controller = AudioFocusController(
            backend = backend,
            callbacks = callbacks,
            isCurrentlyPlayingProvider = { callbacks.playing },
        )

        assertEquals(AudioFocusGrantResult.GRANTED, controller.requestFocus())
        backend.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)

        assertFalse(controller.hasFocus)
        assertTrue(controller.pausedByTransientLoss)
        assertEquals(1, callbacks.pauseCount)
        assertEquals(true, callbacks.lastPauseWasTransient)
        assertFalse(callbacks.playing)

        backend.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(controller.hasFocus)
        assertFalse(controller.pausedByTransientLoss)
        assertEquals(1, callbacks.resumeCount)
        assertTrue(callbacks.playing)
    }

    @Test
    fun transientLossWhileAlreadyPausedDoesNotStartPlaybackOnGain() {
        val backend = FakeAudioFocusBackend(AudioFocusGrantResult.GRANTED)
        val callbacks = RecordingAudioFocusCallbacks().apply { playing = false }
        val controller = AudioFocusController(
            backend = backend,
            callbacks = callbacks,
            isCurrentlyPlayingProvider = { callbacks.playing },
        )

        controller.requestFocus()
        backend.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(0, callbacks.pauseCount)
        assertFalse(controller.pausedByTransientLoss)

        backend.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(0, callbacks.resumeCount)
    }

    @Test
    fun canDuckLowersVolumeWithoutPausingAndRestoresOnGain() {
        val backend = FakeAudioFocusBackend(AudioFocusGrantResult.GRANTED)
        val callbacks = RecordingAudioFocusCallbacks().apply { playing = true }
        val controller = AudioFocusController(
            backend = backend,
            callbacks = callbacks,
            isCurrentlyPlayingProvider = { callbacks.playing },
        )

        controller.requestFocus()
        backend.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)

        assertTrue(controller.isDucked)
        assertTrue("Ducking must keep audio playing", callbacks.playing)
        assertEquals(0, callbacks.pauseCount)
        assertEquals(listOf(AudioFocusController.DEFAULT_DUCK_GAIN), callbacks.duckGains)

        backend.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(controller.isDucked)
        assertEquals(
            listOf(AudioFocusController.DEFAULT_DUCK_GAIN, AudioFocusController.NORMAL_GAIN),
            callbacks.duckGains,
        )
        assertEquals(0, callbacks.resumeCount)
    }

    @Test
    fun becomingNoisyPausesImmediatelyAndPreventsAutoResume() {
        val backend = FakeAudioFocusBackend(AudioFocusGrantResult.GRANTED)
        val callbacks = RecordingAudioFocusCallbacks().apply { playing = true }
        val controller = AudioFocusController(
            backend = backend,
            callbacks = callbacks,
            isCurrentlyPlayingProvider = { callbacks.playing },
        )

        controller.requestFocus()
        backend.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertTrue(controller.isDucked)

        controller.onAudioBecomingNoisy()
        assertFalse(callbacks.playing)
        assertFalse(controller.isDucked)
        assertFalse(controller.pausedByTransientLoss)
        assertEquals(1, callbacks.pauseCount)
        assertEquals(false, callbacks.lastPauseWasTransient)
        assertEquals(AudioFocusController.NORMAL_GAIN, callbacks.duckGains.last(), 0.0001f)

        // Later AUDIOFOCUS_GAIN must NOT auto-resume after headphones unplug
        backend.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(0, callbacks.resumeCount)
    }

    @Test
    fun delayedFocusStartsPlaybackOnceGainArrives() {
        val backend = FakeAudioFocusBackend(AudioFocusGrantResult.DELAYED)
        val callbacks = RecordingAudioFocusCallbacks().apply { playing = false }
        val controller = AudioFocusController(
            backend = backend,
            callbacks = callbacks,
            isCurrentlyPlayingProvider = { callbacks.playing },
        )

        assertEquals(AudioFocusGrantResult.DELAYED, controller.requestFocus())
        assertTrue(controller.playbackDelayed)
        assertFalse(controller.hasFocus)
        assertEquals(0, callbacks.resumeCount)

        backend.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(controller.hasFocus)
        assertFalse(controller.playbackDelayed)
        assertEquals(1, callbacks.resumeCount)
        assertTrue(callbacks.playing)
    }

    @Test
    fun failedFocusRequestLeavesUnfocusedAndAbandonRestoresDucking() {
        val backend = FakeAudioFocusBackend(AudioFocusGrantResult.FAILED)
        val callbacks = RecordingAudioFocusCallbacks().apply { playing = false }
        val controller = AudioFocusController(
            backend = backend,
            callbacks = callbacks,
            isCurrentlyPlayingProvider = { callbacks.playing },
        )

        assertEquals(AudioFocusGrantResult.FAILED, controller.requestFocus())
        assertFalse(controller.hasFocus)
        assertFalse(controller.playbackDelayed)

        // Grant then duck then abandon -> restores normal gain cleanly
        backend.nextGrantResult = AudioFocusGrantResult.GRANTED
        assertEquals(AudioFocusGrantResult.GRANTED, controller.requestFocus())
        backend.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertTrue(controller.isDucked)

        controller.abandonFocus()
        assertFalse(controller.hasFocus)
        assertFalse(controller.isDucked)
        assertEquals(1, backend.abandonCount)
        assertEquals(AudioFocusController.NORMAL_GAIN, callbacks.duckGains.last(), 0.0001f)
    }

    @Test
    fun mixerDuckingMultiplierAttenuatesPcmOutputWithoutMutatingMasterVolume() {
        val normalMixer = SoundscapeMixer(ProceduralSoundEngine(masterSeed = 101L))
        val duckedMixer = SoundscapeMixer(ProceduralSoundEngine(masterSeed = 101L))
        val preset = ScenePresetStore.BUILT_IN_PRESETS.first()
        normalMixer.applyPreset(preset, immediate = true)
        duckedMixer.applyPreset(preset, immediate = true)

        duckedMixer.setDuckingGainMultiplier(AudioFocusController.DEFAULT_DUCK_GAIN, immediate = true)
        assertEquals(AudioFocusController.DEFAULT_DUCK_GAIN, duckedMixer.duckingGainMultiplier(), 0.0001f)

        val normalBuf = normalMixer.renderStereoFloat(1024)
        val duckedBuf = duckedMixer.renderStereoFloat(1024)

        val normalPeak = normalBuf.left.maxOf { abs(it) }
        val duckedPeak = duckedBuf.left.maxOf { abs(it) }
        assertTrue("Normal audio should be audible ($normalPeak)", normalPeak > 0.05f)
        assertTrue("Ducked audio ($duckedPeak) must be significantly quieter than normal ($normalPeak)", duckedPeak < normalPeak * 0.45f)

        duckedMixer.setDuckingGainMultiplier(AudioFocusController.NORMAL_GAIN, immediate = true)
        assertEquals(AudioFocusController.NORMAL_GAIN, duckedMixer.duckingGainMultiplier(), 0.0001f)
    }
}
