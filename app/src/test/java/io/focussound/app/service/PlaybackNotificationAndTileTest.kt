package io.focussound.app.service

import android.media.session.PlaybackState
import android.service.quicksettings.Tile
import io.focussound.app.FocusSoundController
import io.focussound.app.FocusUiState
import io.focussound.app.PlaybackServiceBridge
import io.focussound.app.audio.PcmAudioSink
import io.focussound.app.data.InMemoryFocusPersistence
import io.focussound.dsp.ScenePresetStore
import io.focussound.dsp.TimerPhase
import io.focussound.dsp.TimerState
import io.focussound.dsp.TimerStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class NoOpPcmSink : PcmAudioSink {
    override fun open(sampleRate: Int, bufferSizeBytes: Int) = Unit
    override fun play() = Unit
    override fun write(pcm: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int {
        Thread.sleep(2)
        return sizeInShorts
    }
    override fun stopAndRelease() = Unit
}

class PlaybackNotificationAndTileTest {

    @Test
    fun formatCountdownHandlesZeroMinutesAndMultiHourSessions() {
        assertEquals("00:00", PlaybackDisplayMapper.formatCountdown(-5))
        assertEquals("00:00", PlaybackDisplayMapper.formatCountdown(0))
        assertEquals("00:07", PlaybackDisplayMapper.formatCountdown(7))
        assertEquals("25:00", PlaybackDisplayMapper.formatCountdown(25 * 60))
        assertEquals("59:59", PlaybackDisplayMapper.formatCountdown(3599))
        assertEquals("1:00:00", PlaybackDisplayMapper.formatCountdown(3600))
        assertEquals("1:30:45", PlaybackDisplayMapper.formatCountdown(5445))
    }

    @Test
    fun playbackDisplayModelMapsPomodoroSleepPausedAndAmbientStates() {
        val builtIn = ScenePresetStore.BUILT_IN_PRESETS
        val deepCode = builtIn.first()

        // Running Focus Pomodoro
        val focusRunning = FocusUiState(
            timerState = TimerState(
                phase = TimerPhase.WORK,
                status = TimerStatus.RUNNING,
                remainingSeconds = 1470,
                totalSeconds = 1500,
            ),
            isAudioPlaying = true,
            presets = builtIn,
            activePresetId = deepCode.id,
        )
        val focusModel = PlaybackDisplayMapper.buildPlaybackModel(focusRunning)
        assertEquals(deepCode.name, focusModel.title)
        assertEquals("Focus • 24:30", focusModel.subtitle)
        assertEquals(PlaybackState.STATE_PLAYING, focusModel.playbackStateCode)
        assertEquals(30_000L, focusModel.positionMs)
        assertEquals(1_500_000L, focusModel.durationMs)
        assertTrue(focusModel.isForegroundRequired)
        assertTrue(focusModel.primaryActionIsPause)

        // Paused Focus Pomodoro
        val focusPaused = focusRunning.copy(
            timerState = focusRunning.timerState.copy(status = TimerStatus.PAUSED),
            isAudioPlaying = false,
        )
        val pausedModel = PlaybackDisplayMapper.buildPlaybackModel(focusPaused, hasPausedSession = true)
        assertEquals("Paused • Focus 24:30", pausedModel.subtitle)
        assertEquals(PlaybackState.STATE_PAUSED, pausedModel.playbackStateCode)
        assertFalse(pausedModel.isForegroundRequired)
        assertFalse(pausedModel.primaryActionIsPause)

        // Active Sleep Fade-Out + Ducked
        val sleepFading = FocusUiState(
            timerState = TimerState(
                phase = TimerPhase.SLEEP,
                status = TimerStatus.RUNNING,
                remainingSeconds = 45,
                totalSeconds = 1800,
                sleepFadeOutSeconds = 120,
            ),
            isAudioPlaying = true,
            presets = builtIn,
            activePresetId = null, // Custom mix
        )
        val sleepModel = PlaybackDisplayMapper.buildPlaybackModel(sleepFading, isDucked = true)
        assertEquals("Custom Mix", sleepModel.title)
        assertEquals("Sleep Fade • 00:45 (Fading) • Ducked", sleepModel.subtitle)
        assertEquals(PlaybackState.STATE_PLAYING, sleepModel.playbackStateCode)

        // Ambient-only playback (no active timer)
        val ambientOnly = FocusUiState(
            timerState = TimerState(status = TimerStatus.STOPPED),
            isAudioPlaying = true,
            presets = builtIn,
            activePresetId = deepCode.id,
        )
        val ambientModel = PlaybackDisplayMapper.buildPlaybackModel(ambientOnly)
        assertEquals("Ambient Soundscape", ambientModel.subtitle)
        assertEquals(-1L, ambientModel.durationMs)
        assertEquals(0L, ambientModel.positionMs)
        assertTrue(ambientModel.isForegroundRequired)

        // Fully stopped
        val stopped = ambientOnly.copy(isAudioPlaying = false)
        val stoppedModel = PlaybackDisplayMapper.buildPlaybackModel(stopped)
        assertEquals(PlaybackState.STATE_STOPPED, stoppedModel.playbackStateCode)
        assertEquals("Ready", stoppedModel.subtitle)
        assertFalse(stoppedModel.isForegroundRequired)
    }

    @Test
    fun quickSettingsTileMapperTracksActiveInactiveAndSubtitles() {
        val builtIn = ScenePresetStore.BUILT_IN_PRESETS
        val ocean = builtIn.first { it.name == "Ocean Night" }

        val playingWithTimer = FocusUiState(
            timerState = TimerState(
                phase = TimerPhase.WORK,
                status = TimerStatus.RUNNING,
                remainingSeconds = 605,
                totalSeconds = 1500,
            ),
            isAudioPlaying = true,
            presets = builtIn,
            activePresetId = ocean.id,
        )
        val activeTimerTile = PlaybackDisplayMapper.buildQuickSettingsTileModel(playingWithTimer)
        assertTrue(activeTimerTile.isActive)
        assertEquals(Tile.STATE_ACTIVE, activeTimerTile.tileState)
        assertEquals("FocusSound", activeTimerTile.label)
        assertEquals("Ocean Night • 10:05", activeTimerTile.subtitle)

        val playingAmbient = playingWithTimer.copy(
            timerState = playingWithTimer.timerState.copy(status = TimerStatus.STOPPED),
        )
        val activeAmbientTile = PlaybackDisplayMapper.buildQuickSettingsTileModel(playingAmbient)
        assertEquals(Tile.STATE_ACTIVE, activeAmbientTile.tileState)
        assertEquals("Ocean Night", activeAmbientTile.subtitle)

        val pausedTimer = playingWithTimer.copy(
            isAudioPlaying = false,
            timerState = playingWithTimer.timerState.copy(status = TimerStatus.PAUSED),
        )
        val pausedTile = PlaybackDisplayMapper.buildQuickSettingsTileModel(pausedTimer)
        assertFalse(pausedTile.isActive)
        assertEquals(Tile.STATE_INACTIVE, pausedTile.tileState)
        assertEquals("Paused • 10:05", pausedTile.subtitle)

        val idleCustom = FocusUiState(
            timerState = TimerState(status = TimerStatus.STOPPED),
            isAudioPlaying = false,
            presets = builtIn,
            activePresetId = null,
        )
        val idleTile = PlaybackDisplayMapper.buildQuickSettingsTileModel(idleCustom)
        assertEquals(Tile.STATE_INACTIVE, idleTile.tileState)
        assertEquals("Custom Mix • Off", idleTile.subtitle)
    }

    @Test
    fun controllerDelegatesServiceTransitionsAndHandlesPauseResumeStopAndSleepCompletion() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var startRequests = 0
            var pauseOrStopRequests = 0
            var stopAllRequests = 0
            var sleepCompletedCallbacks = 0
            lateinit var controller: FocusSoundController

            val bridge = object : PlaybackServiceBridge {
                override fun onStartAudioRequested(fadeInSeconds: Float) {
                    startRequests += 1
                    controller.startAudioNow(fadeInSeconds)
                }

                override fun onPauseOrStopAudioRequested(timerStillRunning: Boolean) {
                    pauseOrStopRequests += 1
                    controller.pauseAudioOnly()
                }

                override fun onForegroundSyncRequested() = Unit

                override fun onStopAllRequested() {
                    stopAllRequests += 1
                    controller.stopPlaybackAndTimer()
                }

                override fun onSleepCompleted() {
                    sleepCompletedCallbacks += 1
                }
            }

            var fakeNowMs = 1_760_200_000_000L
            controller = FocusSoundController(
                scope = scope,
                persistence = InMemoryFocusPersistence(),
                clockMs = { fakeNowMs },
                sinkFactory = { NoOpPcmSink() },
                playbackBridge = bridge,
            )

            // Start Pomodoro -> requests foreground audio via bridge
            controller.startOrPauseTimer()
            assertEquals(1, startRequests)
            assertTrue(controller.uiState.value.isAudioPlaying)
            assertEquals(TimerStatus.RUNNING, controller.uiState.value.timerState.status)

            // Notification / MediaSession Pause pauses both audio and timer
            controller.pausePlaybackAndTimer()
            assertFalse(controller.uiState.value.isAudioPlaying)
            assertEquals(TimerStatus.PAUSED, controller.uiState.value.timerState.status)

            // Notification / MediaSession Resume resumes both timer and audio
            controller.resumePlaybackAndTimer()
            assertTrue(controller.uiState.value.isAudioPlaying)
            assertEquals(TimerStatus.RUNNING, controller.uiState.value.timerState.status)

            // Toggle audio off while timer running routes through bridge
            controller.toggleAudioPlayback()
            assertEquals(1, pauseOrStopRequests)
            assertFalse(controller.uiState.value.isAudioPlaying)
            assertEquals(TimerStatus.RUNNING, controller.uiState.value.timerState.status)

            // Stop all resets timer, stops audio, and clears ducking
            controller.setDuckingGain(0.25f)
            controller.stopPlaybackAndTimer()
            assertEquals(TimerStatus.STOPPED, controller.uiState.value.timerState.status)
            assertEquals(1.0f, controller.mixer.duckingGainMultiplier(), 0.0001f)

            // Sleep completion triggers onSleepCompleted bridge callback
            controller.updateSleepConfig(durationMinutes = 1, fadeOutSeconds = 15)
            controller.startSleepTimer(applyOceanNightPreset = false)
            fakeNowMs += 60_000L
            controller.stepTimerSeconds(60)
            assertEquals(1, sleepCompletedCallbacks)
            assertFalse(controller.uiState.value.isAudioPlaying)

            // Explicit stopSleepTimer routes through onStopAllRequested
            controller.startSleepTimer(applyOceanNightPreset = false)
            controller.stopSleepTimer()
            assertEquals(1, stopAllRequests)

            controller.release()
        } finally {
            scope.cancel()
        }
    }
}
