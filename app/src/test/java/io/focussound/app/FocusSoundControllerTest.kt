package io.focussound.app

import io.focussound.app.audio.AmbientAudioPlayer
import io.focussound.app.audio.PcmAudioSink
import io.focussound.app.data.InMemoryFocusPersistence
import io.focussound.dsp.BinauralProfile
import io.focussound.dsp.ProceduralSoundEngine
import io.focussound.dsp.ScenePresetStore
import io.focussound.dsp.SoundChannelId
import io.focussound.dsp.SoundscapeMixer
import io.focussound.dsp.TimerPhase
import io.focussound.dsp.TimerStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private class FakeAudioSink(
    private val minWritesLatch: CountDownLatch? = null,
) : PcmAudioSink {
    val writeCount = AtomicInteger(0)
    val totalShortsWritten = AtomicInteger(0)
    @Volatile
    var openedSampleRate: Int = 0
    @Volatile
    var released: Boolean = false
    @Volatile
    var nonZeroSamplesSeen: Boolean = false

    override fun open(sampleRate: Int, bufferSizeBytes: Int) {
        openedSampleRate = sampleRate
    }

    override fun play() = Unit

    override fun write(pcm: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int {
        for (i in offsetInShorts until (offsetInShorts + sizeInShorts)) {
            if (pcm[i].toInt() != 0) {
                nonZeroSamplesSeen = true
                break
            }
        }
        writeCount.incrementAndGet()
        totalShortsWritten.addAndGet(sizeInShorts)
        minWritesLatch?.countDown()
        Thread.sleep(2)
        return sizeInShorts
    }

    override fun stopAndRelease() {
        released = true
    }
}

class FocusSoundControllerTest {

    @Test
    fun ambientAudioPlayerStreamsNonZeroPcmOnBackgroundThreadAndReleasesCleanly() {
        val mixer = SoundscapeMixer(ProceduralSoundEngine(masterSeed = 404L))
        mixer.applyPreset(ScenePresetStore.BUILT_IN_PRESETS.first(), immediate = true)

        val latch = CountDownLatch(3)
        val fakeSink = FakeAudioSink(latch)
        val player = AmbientAudioPlayer(
            mixer = mixer,
            sinkFactory = { fakeSink },
            framesPerBuffer = 256,
        )

        player.start(fadeInSeconds = 0f)
        assertTrue("Expected at least 3 PCM writes", latch.await(2, TimeUnit.SECONDS))
        assertTrue(player.isPlaying.value)
        assertEquals(44_100, fakeSink.openedSampleRate)
        assertTrue("Streamed PCM should contain non-zero audio", fakeSink.nonZeroSamplesSeen)

        player.stop()
        assertFalse(player.isPlaying.value)
        assertTrue("AudioSink must be released on stop", fakeSink.released)
    }

    @Test
    fun controllerCoordinatesSleepAutoStopAndPresetPersistence() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val persistence = InMemoryFocusPersistence()
            var fakeNowMs = 1_760_000_000_000L
            val sinkRef = FakeAudioSink()
            val controller = FocusSoundController(
                scope = scope,
                persistence = persistence,
                clockMs = { fakeNowMs },
                sinkFactory = { sinkRef },
            )

            // Customize mix & save custom preset
            controller.setTrackVolume(SoundChannelId.RAIN, 0.7f)
            controller.setBinauralProfile(BinauralProfile.THETA_6HZ)
            controller.saveCurrentMixAsPreset("Night Lab", "Rain + 6Hz Theta")
            assertEquals(1, persistence.loadCustomPresets().size)
            assertEquals("Night Lab", persistence.loadCustomPresets().first().name)

            // Arm sleep timer and advance to completion
            controller.updateSleepConfig(durationMinutes = 2, fadeOutSeconds = 30)
            controller.startSleepTimer(applyOceanNightPreset = true)
            assertEquals(TimerPhase.SLEEP, controller.uiState.value.timerState.phase)
            assertEquals(TimerStatus.RUNNING, controller.uiState.value.timerState.status)
            assertTrue(controller.audioPlayer.isPlaying.value)

            fakeNowMs += 105_000L
            controller.stepTimerSeconds(105)
            assertTrue("Sleep gain should be fading at 15s left", controller.uiState.value.timerState.sleepFadeGain < 0.6f)

            fakeNowMs += 15_000L
            controller.stepTimerSeconds(15)
            assertEquals(0, controller.uiState.value.timerState.remainingSeconds)
            assertFalse("Audio playback must auto-stop after sleep fade completes", controller.audioPlayer.isPlaying.value)
            assertEquals(1, persistence.loadSessionHistory().size)

            controller.release()
        } finally {
            scope.cancel()
        }
    }
}
