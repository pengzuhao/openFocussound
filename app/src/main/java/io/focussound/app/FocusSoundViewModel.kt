package io.focussound.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import io.focussound.app.audio.AmbientAudioPlayer
import io.focussound.app.audio.PcmAudioSink
import io.focussound.app.data.FocusPersistence
import io.focussound.app.data.InMemoryFocusPersistence
import io.focussound.dsp.BinauralProfile
import io.focussound.dsp.FocusSessionRecord
import io.focussound.dsp.FocusStats
import io.focussound.dsp.FocusTimerEngine
import io.focussound.dsp.PomodoroConfig
import io.focussound.dsp.ProceduralSoundEngine
import io.focussound.dsp.ScenePresetStore
import io.focussound.dsp.SleepTimerConfig
import io.focussound.dsp.SoundChannelId
import io.focussound.dsp.SoundscapeMixer
import io.focussound.dsp.SoundscapePreset
import io.focussound.dsp.TimerEvent
import io.focussound.dsp.TimerPhase
import io.focussound.dsp.TimerState
import io.focussound.dsp.TimerStatus
import io.focussound.dsp.TrackMixState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class FocusUiState(
    val timerState: TimerState = TimerState(),
    val pomodoroConfig: PomodoroConfig = PomodoroConfig(),
    val sleepConfig: SleepTimerConfig = SleepTimerConfig(),
    val isAudioPlaying: Boolean = false,
    val peakLevel: Float = 0f,
    val masterVolume: Float = 0.85f,
    val tracks: List<TrackMixState> = emptyList(),
    val binauralCarrierHz: Float = BinauralProfile.FOCUS_40HZ.carrierHz,
    val binauralBeatHz: Float = BinauralProfile.FOCUS_40HZ.beatHz,
    val presets: List<SoundscapePreset> = ScenePresetStore.BUILT_IN_PRESETS,
    val activePresetId: String? = ScenePresetStore.BUILT_IN_PRESETS.first().id,
    val stats: FocusStats = FocusStats(0, 0, 0, 0, emptyList()),
    val recentSessions: List<FocusSessionRecord> = emptyList(),
    val lastBannerMessage: String? = null,
)

/**
 * Bridge decoupling [FocusSoundController] from Android foreground service orchestration so
 * JVM unit tests can run deterministically without Android framework services while production
 * routes playback, AudioFocus, MediaSession, and WakeLock through `AmbientPlaybackService`.
 */
interface PlaybackServiceBridge {
    fun onStartAudioRequested(fadeInSeconds: Float)
    fun onPauseOrStopAudioRequested(timerStillRunning: Boolean)
    fun onForegroundSyncRequested()
    fun onStopAllRequested()
    fun onSleepCompleted()
}

/**
 * Pure Kotlin controller coordinating DSP synthesis, mixing, AudioTrack playback,
 * Pomodoro/Sleep timer state machine, and preset/history persistence.
 */
class FocusSoundController(
    private val scope: CoroutineScope,
    private val persistence: FocusPersistence = InMemoryFocusPersistence(),
    private val tickerDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    sinkFactory: (() -> PcmAudioSink)? = null,
    playbackBridge: PlaybackServiceBridge? = null,
) {
    val soundEngine = ProceduralSoundEngine()
    val mixer = SoundscapeMixer(soundEngine)
    val presetStore = ScenePresetStore(persistence.loadCustomPresets())
    val timerEngine = FocusTimerEngine(
        initialConfig = PomodoroConfig(),
        initialHistory = persistence.loadSessionHistory(),
    )
    val audioPlayer = if (sinkFactory != null) {
        AmbientAudioPlayer(mixer = mixer, sinkFactory = sinkFactory)
    } else {
        AmbientAudioPlayer(mixer = mixer)
    }

    private val bridge: PlaybackServiceBridge = playbackBridge ?: object : PlaybackServiceBridge {
        override fun onStartAudioRequested(fadeInSeconds: Float) {
            startAudioNow(fadeInSeconds)
        }

        override fun onPauseOrStopAudioRequested(timerStillRunning: Boolean) {
            pauseAudioOnly()
        }

        override fun onForegroundSyncRequested() = Unit

        override fun onStopAllRequested() {
            audioPlayer.stop()
        }

        override fun onSleepCompleted() = Unit
    }

    private val stateLock = Any()
    private var sleepConfig = SleepTimerConfig(durationMinutes = 30, fadeOutSeconds = 120)
    private var masterVolume = 0.85f
    private var activePresetId: String? = ScenePresetStore.BUILT_IN_PRESETS.first().id
    private var tickerJob: Job? = null

    private val _uiState = MutableStateFlow(FocusUiState())
    val uiState: StateFlow<FocusUiState> = _uiState.asStateFlow()

    init {
        val initialPreset = presetStore.allPresets().first()
        mixer.applyPreset(initialPreset, immediate = true)
        timerEngine.setActivePresetName(initialPreset.name)
        publishState()

        scope.launch {
            audioPlayer.isPlaying.collect { playing ->
                _uiState.update { it.copy(isAudioPlaying = playing) }
            }
        }
        scope.launch {
            audioPlayer.peakLevel.collect { peak ->
                _uiState.update { it.copy(peakLevel = peak) }
            }
        }
    }

    fun toggleAudioPlayback() {
        if (audioPlayer.isPlaying.value) {
            val timerRunning = synchronized(stateLock) { timerEngine.state.status == TimerStatus.RUNNING }
            bridge.onPauseOrStopAudioRequested(timerStillRunning = timerRunning)
        } else {
            ensureActiveChannel()
            val inRunningSleep = synchronized(stateLock) {
                timerEngine.state.phase == TimerPhase.SLEEP && timerEngine.state.status == TimerStatus.RUNNING
            }
            if (!inRunningSleep) {
                mixer.setSleepGainMultiplier(1.0f, immediate = true)
            }
            bridge.onStartAudioRequested(0.5f)
        }
    }

    /**
     * Direct AudioTrack start invoked by [AmbientPlaybackService] after AudioFocus is granted
     * (or directly by the default JVM test bridge).
     */
    fun startAudioNow(fadeInSeconds: Float = 0.5f) {
        ensureActiveChannel()
        val inRunningSleep = synchronized(stateLock) {
            timerEngine.state.phase == TimerPhase.SLEEP && timerEngine.state.status == TimerStatus.RUNNING
        }
        if (!inRunningSleep) {
            mixer.setSleepGainMultiplier(1.0f, immediate = true)
        }
        audioPlayer.start(fadeInSeconds = fadeInSeconds)
        publishState()
    }

    /**
     * Pauses only AudioTrack playback (used for transient AudioFocus loss, noisy output, or
     * audio-off while a silent Pomodoro timer continues running).
     */
    fun pauseAudioOnly() {
        audioPlayer.stop()
        publishState()
    }

    /**
     * Pauses both AudioTrack playback and any running Pomodoro/Sleep timer (used by notification
     * Pause, MediaSession onPause, and QS Tile toggle while timer is active).
     */
    fun pausePlaybackAndTimer() {
        val pausedTimer = synchronized(stateLock) {
            if (timerEngine.state.status == TimerStatus.RUNNING) {
                timerEngine.pause()
                true
            } else {
                false
            }
        }
        if (pausedTimer) {
            stopTicker()
        }
        audioPlayer.stop()
        publishState()
    }

    /**
     * Resumes paused timer (if any) and starts AudioTrack playback (used by notification Resume
     * and MediaSession onPlay after AudioFocus is granted).
     */
    fun resumePlaybackAndTimer(fadeInSeconds: Float = 0.4f) {
        val shouldStartTicker = synchronized(stateLock) {
            if (timerEngine.state.status == TimerStatus.PAUSED) {
                timerEngine.resume()
                true
            } else {
                false
            }
        }
        if (shouldStartTicker) {
            startTicker()
        }
        startAudioNow(fadeInSeconds = fadeInSeconds)
    }

    /**
     * Stops audio playback, resets any running/paused timer, and restores gain multipliers.
     */
    fun stopPlaybackAndTimer() {
        synchronized(stateLock) {
            timerEngine.reset()
        }
        stopTicker()
        mixer.setSleepGainMultiplier(1.0f, immediate = false)
        mixer.setDuckingGainMultiplier(1.0f, immediate = false)
        audioPlayer.stop()
        publishState()
    }

    fun setDuckingGain(gain: Float) {
        mixer.setDuckingGainMultiplier(gain, immediate = false)
    }

    private fun ensureActiveChannel() {
        if (mixer.activeChannelCount() == 0) {
            selectPreset(presetStore.builtInPresets().first().id)
        }
    }

    fun startOrPauseTimer() {
        var shouldStartAudio = false
        var fadeInSec = 0.4f
        var shouldStartTicker = false
        var shouldStopTicker = false

        synchronized(stateLock) {
            when (timerEngine.state.status) {
                TimerStatus.RUNNING -> {
                    timerEngine.pause()
                    shouldStopTicker = true
                }
                TimerStatus.PAUSED -> {
                    timerEngine.resume()
                    if (!audioPlayer.isPlaying.value) {
                        shouldStartAudio = true
                        fadeInSec = 0.4f
                    }
                    shouldStartTicker = true
                }
                TimerStatus.STOPPED -> {
                    timerEngine.startOrResume(clockMs())
                    mixer.setSleepGainMultiplier(timerEngine.state.sleepFadeGain, immediate = true)
                    if (!audioPlayer.isPlaying.value) {
                        shouldStartAudio = true
                        fadeInSec = 0.6f
                    }
                    shouldStartTicker = true
                }
            }
        }
        if (shouldStopTicker) stopTicker()
        if (shouldStartTicker) startTicker()
        publishState()
        if (shouldStartAudio) {
            ensureActiveChannel()
            bridge.onStartAudioRequested(fadeInSec)
        } else if (shouldStartTicker) {
            bridge.onForegroundSyncRequested()
        }
    }

    fun skipTimerPhase() {
        val (events, shouldStopTicker) = synchronized(stateLock) {
            val ev = timerEngine.skip(clockMs())
            ev to (timerEngine.state.status != TimerStatus.RUNNING)
        }
        handleTimerEvents(events)
        if (shouldStopTicker) {
            stopTicker()
        }
        publishState()
    }

    fun resetTimer() {
        synchronized(stateLock) {
            timerEngine.reset()
        }
        stopTicker()
        mixer.setSleepGainMultiplier(1.0f, immediate = false)
        publishState()
    }

    fun updatePomodoroConfig(workMinutes: Int, shortBreakMinutes: Int, longBreakMinutes: Int, cycles: Int = 4) {
        synchronized(stateLock) {
            timerEngine.updateConfig(
                PomodoroConfig(
                    workMinutes = workMinutes,
                    shortBreakMinutes = shortBreakMinutes,
                    longBreakMinutes = longBreakMinutes,
                    cyclesBeforeLongBreak = cycles,
                    autoStartBreaks = true,
                    autoStartWork = false,
                )
            )
        }
        publishState()
    }

    fun updateSleepConfig(durationMinutes: Int, fadeOutSeconds: Int) {
        synchronized(stateLock) {
            sleepConfig = SleepTimerConfig(durationMinutes = durationMinutes, fadeOutSeconds = fadeOutSeconds)
        }
        publishState()
    }

    fun startSleepTimer(applyOceanNightPreset: Boolean = false) {
        if (applyOceanNightPreset) {
            val oceanPreset = presetStore.findByName("Ocean Night")
            if (oceanPreset != null) {
                selectPreset(oceanPreset.id)
            }
        } else if (mixer.activeChannelCount() == 0) {
            selectPreset(presetStore.builtInPresets().first().id)
        }
        val (bannerText, fadeGain) = synchronized(stateLock) {
            timerEngine.startSleep(sleepConfig, clockMs())
            val msg = "Sleep fade-out armed (${sleepConfig.durationMinutes}m, fade ${sleepConfig.effectiveFadeOutSeconds}s)"
            msg to timerEngine.state.sleepFadeGain
        }
        mixer.setSleepGainMultiplier(fadeGain, immediate = true)
        startTicker()
        publishState(banner = bannerText)
        if (!audioPlayer.isPlaying.value) {
            bridge.onStartAudioRequested(1.0f)
        } else {
            bridge.onForegroundSyncRequested()
        }
    }

    fun stopSleepTimer() {
        synchronized(stateLock) {
            timerEngine.reset()
        }
        stopTicker()
        mixer.setSleepGainMultiplier(1.0f, immediate = false)
        mixer.setDuckingGainMultiplier(1.0f, immediate = false)
        publishState(banner = "Sleep timer stopped")
        bridge.onStopAllRequested()
    }

    fun selectPreset(presetId: String) {
        val preset = synchronized(stateLock) {
            val found = presetStore.findById(presetId) ?: return
            activePresetId = found.id
            timerEngine.setActivePresetName(found.name)
            found
        }
        mixer.applyPreset(preset, immediate = false)
        publishState(banner = "Loaded preset: ${preset.name}")
    }

    fun setTrackVolume(channelId: SoundChannelId, volume: Float) {
        mixer.setTrackVolume(channelId, volume, immediate = false)
        synchronized(stateLock) { activePresetId = null }
        publishState()
    }

    fun toggleTrackMute(channelId: SoundChannelId) {
        val current = mixer.snapshotTrackStates().firstOrNull { it.channelId == channelId } ?: return
        mixer.setTrackMuted(channelId, !current.muted, immediate = false)
        publishState()
    }

    fun setMasterVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        synchronized(stateLock) { masterVolume = clamped }
        mixer.setMasterVolume(clamped, immediate = false)
        publishState()
    }

    fun setBinauralProfile(profile: BinauralProfile) {
        mixer.setBinauralFrequencies(profile.carrierHz, profile.beatHz, immediate = false)
        if ((mixer.snapshotTrackStates().firstOrNull { it.channelId == SoundChannelId.BINAURAL_BEATS }?.volume ?: 0f) < 0.05f) {
            mixer.setTrackVolume(SoundChannelId.BINAURAL_BEATS, 0.30f, immediate = false)
        }
        synchronized(stateLock) { activePresetId = null }
        publishState()
    }

    fun setCustomBinaural(carrierHz: Float, beatHz: Float) {
        mixer.setBinauralFrequencies(carrierHz, beatHz, immediate = false)
        synchronized(stateLock) { activePresetId = null }
        publishState()
    }

    fun saveCurrentMixAsPreset(name: String, description: String = "Custom soundscape") {
        val volumes = mixer.snapshotTrackStates()
            .filter { !it.muted && it.volume > 0.01f }
            .associate { it.channelId to it.volume }
        if (volumes.isEmpty()) {
            publishState(banner = "Turn up at least one unmuted channel before saving a preset")
            return
        }
        val saved = synchronized(stateLock) {
            val s = presetStore.saveCustomPreset(
                name = name,
                description = description,
                trackVolumes = volumes,
                binauralCarrierHz = soundEngine.binauralGenerator.carrierHz,
                binauralBeatHz = soundEngine.binauralGenerator.beatHz,
            )
            persistence.saveCustomPresets(presetStore.customPresets())
            activePresetId = s.id
            timerEngine.setActivePresetName(s.name)
            s
        }
        publishState(banner = "Saved preset: ${saved.name}")
    }

    fun deleteCustomPreset(presetId: String) {
        val deleted = synchronized(stateLock) {
            if (presetStore.deleteCustomPreset(presetId)) {
                persistence.saveCustomPresets(presetStore.customPresets())
                if (activePresetId == presetId) activePresetId = null
                true
            } else {
                false
            }
        }
        if (deleted) {
            publishState(banner = "Deleted custom preset")
        }
    }

    fun clearBanner() {
        _uiState.update { it.copy(lastBannerMessage = null) }
    }

    /** Exposed for deterministic JVM unit tests. */
    fun stepTimerSeconds(seconds: Int) {
        val (events, sleepGain) = synchronized(stateLock) {
            val ev = timerEngine.tick(seconds, clockMs())
            val gain = if (timerEngine.state.phase == TimerPhase.SLEEP) timerEngine.state.sleepFadeGain else null
            ev to gain
        }
        if (sleepGain != null) {
            mixer.setSleepGainMultiplier(sleepGain, immediate = false)
        }
        handleTimerEvents(events)
        publishState()
    }

    private fun startTicker() {
        stopTicker()
        tickerJob = scope.launch(tickerDispatcher) {
            while (isActive) {
                val stillRunning = synchronized(stateLock) { timerEngine.state.status == TimerStatus.RUNNING }
                if (!stillRunning) break
                delay(1_000L)
                stepTimerSeconds(1)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun handleTimerEvents(events: List<TimerEvent>) {
        var banner: String? = null
        var shouldStopSleep = false
        for (event in events) {
            when (event) {
                is TimerEvent.SessionRecorded -> {
                    val snapshot = synchronized(stateLock) { timerEngine.sessionHistory() }
                    persistence.saveSessionHistory(snapshot)
                }
                is TimerEvent.PhaseCompleted -> {
                    banner = "${event.completedPhase.label} complete → ${event.nextPhase.label}"
                }
                TimerEvent.SleepCompletedAutoStop -> {
                    shouldStopSleep = true
                    banner = "Sleep fade-out finished — playback stopped"
                }
            }
        }
        if (shouldStopSleep) {
            stopTicker()
            mixer.setSleepGainMultiplier(0f, immediate = true)
            audioPlayer.stop()
            bridge.onSleepCompleted()
        }
        if (banner != null) {
            _uiState.update { it.copy(lastBannerMessage = banner) }
        }
    }

    private fun publishState(banner: String? = null) {
        val now = clockMs()
        val snapshot = synchronized(stateLock) {
            val history = timerEngine.sessionHistory().asReversed().take(20)
            FocusUiState(
                timerState = timerEngine.state,
                pomodoroConfig = timerEngine.config,
                sleepConfig = sleepConfig,
                isAudioPlaying = audioPlayer.isPlaying.value,
                peakLevel = audioPlayer.peakLevel.value,
                masterVolume = masterVolume,
                tracks = mixer.snapshotTrackStates(),
                binauralCarrierHz = soundEngine.binauralGenerator.carrierHz,
                binauralBeatHz = soundEngine.binauralGenerator.beatHz,
                presets = presetStore.allPresets(),
                activePresetId = activePresetId,
                stats = timerEngine.computeStats(now),
                recentSessions = history,
                lastBannerMessage = banner,
            )
        }
        _uiState.update { prev ->
            snapshot.copy(lastBannerMessage = banner ?: prev.lastBannerMessage)
        }
    }

    fun release() {
        stopTicker()
        audioPlayer.release()
    }
}

class FocusSoundViewModel(application: Application) : AndroidViewModel(application) {
    val controller: FocusSoundController = FocusSoundRuntime.get(application).controller

    val uiState: StateFlow<FocusUiState> = controller.uiState
}
