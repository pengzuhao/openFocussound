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

    @Test
    fun rapidStartStopRestartDoesNotLeakThreadsOrKillActivePlaybackAndLiveSliderChangesApply() {
        val mixer = SoundscapeMixer(ProceduralSoundEngine(masterSeed = 777L))
        mixer.applyPreset(ScenePresetStore.BUILT_IN_PRESETS.first(), immediate = true)

        val createdSinks = mutableListOf<FakeAudioSink>()
        val player = AmbientAudioPlayer(
            mixer = mixer,
            sinkFactory = {
                val s = FakeAudioSink()
                synchronized(createdSinks) { createdSinks.add(s) }
                s
            },
            framesPerBuffer = 256,
        )

        repeat(4) {
            player.start(fadeInSeconds = 0f)
            Thread.sleep(15)
            // Mutate mixer sliders & binaural frequencies while audio thread is actively rendering
            mixer.setTrackVolume(SoundChannelId.RAIN, 0.8f, immediate = false)
            mixer.setTrackMuted(SoundChannelId.BROWN_NOISE, it % 2 == 0, immediate = false)
            mixer.setBinauralFrequencies(220f, 10f, immediate = false)
            mixer.setMasterVolume(0.75f, immediate = false)
            Thread.sleep(15)
            player.stop()
            assertFalse(player.isPlaying.value)
        }

        // Start once more and confirm previous thread teardown never kills the new session
        val finalLatch = CountDownLatch(3)
        val finalPlayer = AmbientAudioPlayer(
            mixer = mixer,
            sinkFactory = { FakeAudioSink(finalLatch) },
            framesPerBuffer = 256,
        )
        finalPlayer.start(fadeInSeconds = 0f)
        assertTrue(finalLatch.await(2, TimeUnit.SECONDS))
        assertTrue(finalPlayer.isPlaying.value)
        finalPlayer.release()
        assertFalse(finalPlayer.isPlaying.value)
        assertTrue("All prior sinks must be cleanly released", createdSinks.all { it.released })
    }

    @Test
    fun rejectsSavingSilentPresetAndPersistsPomodoroFocusStatsAcrossRestart() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val persistence = InMemoryFocusPersistence()
            var fakeNowMs = 1_760_100_000_000L
            val controller1 = FocusSoundController(
                scope = scope,
                persistence = persistence,
                clockMs = { fakeNowMs },
                sinkFactory = { FakeAudioSink() },
            )

            // Mute all channels -> saving preset should be rejected cleanly
            for (ch in SoundChannelId.entries) {
                controller1.setTrackVolume(ch, 0f)
            }
            controller1.saveCurrentMixAsPreset("Silent Mix")
            assertEquals(0, persistence.loadCustomPresets().size)
            assertTrue(controller1.uiState.value.lastBannerMessage.orEmpty().contains("Turn up at least one"))

            // Run a 1-minute Pomodoro work session to completion
            controller1.updatePomodoroConfig(workMinutes = 1, shortBreakMinutes = 1, longBreakMinutes = 2)
            controller1.startOrPauseTimer()
            fakeNowMs += 60_000L
            controller1.stepTimerSeconds(60)
            assertEquals(1, controller1.uiState.value.stats.completedPomodoros)
            assertEquals(1, controller1.uiState.value.stats.todayFocusMinutes)
            controller1.release()

            // Recreate controller from persistence -> stats survive restart
            val controller2 = FocusSoundController(
                scope = scope,
                persistence = persistence,
                clockMs = { fakeNowMs },
                sinkFactory = { FakeAudioSink() },
            )
            assertEquals(1, controller2.uiState.value.stats.completedPomodoros)
            assertEquals(1, controller2.uiState.value.stats.todayFocusMinutes)
            controller2.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun ambientAudioPlayerExitsCleanlyOnConsecutiveZeroWritesWithoutSpinning() {
        val mixer = SoundscapeMixer(ProceduralSoundEngine(masterSeed = 909L))
        mixer.applyPreset(ScenePresetStore.BUILT_IN_PRESETS.first(), immediate = true)
        val zeroWrites = AtomicInteger(0)
        val releasedLatch = CountDownLatch(1)
        val stalledSink = object : PcmAudioSink {
            override fun open(sampleRate: Int, bufferSizeBytes: Int) = Unit
            override fun play() = Unit
            override fun write(pcm: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int {
                zeroWrites.incrementAndGet()
                return 0 // simulate halted AudioTrack returning 0 bytes written
            }
            override fun stopAndRelease() {
                releasedLatch.countDown()
            }
        }
        val player = AmbientAudioPlayer(mixer = mixer, sinkFactory = { stalledSink }, framesPerBuffer = 256)
        player.start(fadeInSeconds = 0f)
        assertTrue("Expected stalled sink to trigger clean shutdown and release", releasedLatch.await(2, TimeUnit.SECONDS))
        Thread.sleep(30)
        assertFalse(player.isPlaying.value)
        assertTrue("Expected bounded zero-write retries, got ${zeroWrites.get()}", zeroWrites.get() in 1..20)
        player.release()
    }
}
