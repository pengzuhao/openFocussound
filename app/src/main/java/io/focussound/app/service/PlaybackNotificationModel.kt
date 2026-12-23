package io.focussound.app.service

import android.media.session.PlaybackState
import android.service.quicksettings.Tile
import io.focussound.app.FocusUiState
import io.focussound.dsp.TimerPhase
import io.focussound.dsp.TimerStatus
import java.util.Locale

data class PlaybackDisplayModel(
    val title: String,
    val subtitle: String,
    val isPlaying: Boolean,
    val isTimerRunning: Boolean,
    val isForegroundRequired: Boolean,
    val playbackStateCode: Int,
    val positionMs: Long,
    val durationMs: Long,
    val primaryActionIsPause: Boolean,
)

data class QuickSettingsTileModel(
    val isActive: Boolean,
    val tileState: Int,
    val label: String,
    val subtitle: String,
    val contentDescription: String,
)

/**
 * Pure-Kotlin state mappers & countdown formatters shared by [AmbientPlaybackService]
 * (notification + MediaSession) and [FocusSoundTileService] (Quick Settings Tile).
 */
object PlaybackDisplayMapper {

    fun formatCountdown(totalSeconds: Int): String {
        val safe = totalSeconds.coerceAtLeast(0)
        val hours = safe / 3600
        val minutes = (safe % 3600) / 60
        val seconds = safe % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun resolveMixTitle(state: FocusUiState): String {
        val activeId = state.activePresetId
        if (activeId != null) {
            val preset = state.presets.firstOrNull { it.id == activeId }
            if (preset != null) return preset.name
        }
        return "Custom Mix"
    }

    fun buildPlaybackModel(
        state: FocusUiState,
        isDucked: Boolean = false,
        hasPausedSession: Boolean = false,
    ): PlaybackDisplayModel {
        val timer = state.timerState
        val isPlaying = state.isAudioPlaying
        val isTimerRunning = timer.status == TimerStatus.RUNNING
        val isTimerPaused = timer.status == TimerStatus.PAUSED
        val title = resolveMixTitle(state)
        val countdown = formatCountdown(timer.remainingSeconds)

        val subtitle = when {
            isTimerRunning && timer.phase == TimerPhase.SLEEP -> {
                val inFade = timer.remainingSeconds in 1..timer.sleepFadeOutSeconds
                val base = if (inFade) "Sleep Fade • $countdown (Fading)" else "Sleep Fade • $countdown"
                if (isDucked) "$base • Ducked" else base
            }
            isTimerRunning -> {
                val base = "${timer.phase.label} • $countdown"
                if (isDucked) "$base • Ducked" else base
            }
            isTimerPaused -> {
                "Paused • ${timer.phase.label} $countdown"
            }
            isPlaying -> {
                if (isDucked) "Ambient Soundscape • Ducked" else "Ambient Soundscape"
            }
            hasPausedSession -> {
                "Paused • $title"
            }
            else -> {
                "Ready"
            }
        }

        val playbackStateCode = when {
            isPlaying || isTimerRunning -> PlaybackState.STATE_PLAYING
            isTimerPaused || hasPausedSession -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_STOPPED
        }

        val hasTimerDuration = isTimerRunning || isTimerPaused
        val durationMs = if (hasTimerDuration && timer.totalSeconds > 0) {
            timer.totalSeconds.toLong() * 1_000L
        } else {
            -1L
        }
        val positionMs = if (hasTimerDuration && timer.totalSeconds > 0) {
            (timer.totalSeconds - timer.remainingSeconds).coerceAtLeast(0).toLong() * 1_000L
        } else {
            0L
        }

        return PlaybackDisplayModel(
            title = title,
            subtitle = subtitle,
            isPlaying = isPlaying,
            isTimerRunning = isTimerRunning,
            isForegroundRequired = isPlaying || isTimerRunning,
            playbackStateCode = playbackStateCode,
            positionMs = positionMs,
            durationMs = durationMs,
            primaryActionIsPause = isPlaying || isTimerRunning,
        )
    }

    fun buildQuickSettingsTileModel(state: FocusUiState): QuickSettingsTileModel {
        val timer = state.timerState
        val isActive = state.isAudioPlaying
        val mixTitle = resolveMixTitle(state)
        val countdown = formatCountdown(timer.remainingSeconds)

        val subtitle = when {
            isActive && timer.status == TimerStatus.RUNNING -> "$mixTitle • $countdown"
            isActive -> mixTitle
            timer.status == TimerStatus.PAUSED -> "Paused • $countdown"
            else -> "$mixTitle • Off"
        }

        val contentDescription = if (isActive) {
            "FocusSound active: $subtitle"
        } else {
            "FocusSound inactive: $mixTitle"
        }

        return QuickSettingsTileModel(
            isActive = isActive,
            tileState = if (isActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE,
            label = "FocusSound",
            subtitle = subtitle,
            contentDescription = contentDescription,
        )
    }
}
