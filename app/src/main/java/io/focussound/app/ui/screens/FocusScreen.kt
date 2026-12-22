package io.focussound.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.focussound.app.FocusUiState
import io.focussound.dsp.TimerPhase
import io.focussound.dsp.TimerStatus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FocusScreen(
    state: FocusUiState,
    onStartPause: () -> Unit,
    onSkip: () -> Unit,
    onReset: () -> Unit,
    onToggleAudio: () -> Unit,
    onSelectCyclePreset: (workMin: Int, shortMin: Int, longMin: Int) -> Unit,
    onSelectSoundPreset: (String) -> Unit,
) {
    val timer = state.timerState
    val phaseAccent = when (timer.phase) {
        TimerPhase.WORK, TimerPhase.IDLE -> MaterialTheme.colorScheme.primary
        TimerPhase.SHORT_BREAK, TimerPhase.LONG_BREAK -> MaterialTheme.colorScheme.secondary
        TimerPhase.SLEEP -> Color(0xFF818CF8)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Header + quick audio indicator
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "FocusSound",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Zero-bloat procedural DSP ambience",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AssistChip(
                onClick = onToggleAudio,
                label = { Text(if (state.isAudioPlaying) "Sound On" else "Sound Off") },
                leadingIcon = {
                    Icon(
                        imageVector = if (state.isAudioPlaying) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                        contentDescription = "Toggle ambient audio",
                        modifier = Modifier.size(18.dp),
                    )
                },
            )
        }

        // Circular Progress Ring
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(256.dp),
        ) {
            val trackColor = MaterialTheme.colorScheme.surfaceVariant
            val pulseRadiusBoost = (state.peakLevel * 8f).coerceIn(0f, 8f)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokeWidth = 14.dp.toPx()
                val pad = strokeWidth / 2f + 10.dp.toPx()
                val arcSize = Size(size.width - pad * 2, size.height - pad * 2)
                val topLeft = Offset(pad, pad)

                // Subtle audio-reactive outer halo
                if (state.isAudioPlaying) {
                    drawCircle(
                        color = phaseAccent.copy(alpha = 0.14f),
                        radius = (size.minDimension / 2f) - 4.dp.toPx() + pulseRadiusBoost,
                    )
                }

                drawArc(
                    color = trackColor,
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                )

                drawArc(
                    color = phaseAccent,
                    startAngle = -90f,
                    sweepAngle = 360f * timer.progress.coerceIn(0f, 1f),
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = phaseAccent.copy(alpha = 0.18f),
                ) {
                    Text(
                        text = timer.phase.label.uppercase(),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = phaseAccent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = formatClock(timer.remainingSeconds),
                    fontSize = 48.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(timer.cyclesBeforeLongBreak) { idx ->
                        val filled = idx < timer.completedWorkInCycle
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .background(
                                    color = if (filled) phaseAccent else MaterialTheme.colorScheme.outline,
                                    shape = CircleShape,
                                ),
                        )
                    }
                }
            }
        }

        // Transport Controls
        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalIconButton(
                onClick = onReset,
                modifier = Modifier.size(52.dp),
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "Reset timer")
            }

            FilledIconButton(
                onClick = onStartPause,
                modifier = Modifier.size(72.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = phaseAccent),
            ) {
                Icon(
                    imageVector = if (timer.status == TimerStatus.RUNNING) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (timer.status == TimerStatus.RUNNING) "Pause" else "Start",
                    modifier = Modifier.size(34.dp),
                )
            }

            FilledTonalIconButton(
                onClick = onSkip,
                modifier = Modifier.size(52.dp),
            ) {
                Icon(Icons.Default.SkipNext, contentDescription = "Skip phase")
            }
        }

        // Pomodoro Cycle Presets
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Pomodoro Cycle",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val cycles = listOf(
                        Triple(25, 5, 15) to "Classic 25 / 5",
                        Triple(50, 10, 20) to "Deep 50 / 10",
                        Triple(15, 3, 10) to "Sprint 15 / 3",
                        Triple(90, 15, 30) to "Ultradian 90 / 15",
                    )
                    cycles.forEach { (cfg, label) ->
                        val selected = state.pomodoroConfig.workMinutes == cfg.first &&
                            state.pomodoroConfig.shortBreakMinutes == cfg.second
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectCyclePreset(cfg.first, cfg.second, cfg.third) },
                            label = { Text(label) },
                        )
                    }
                }
            }
        }

        // Quick Soundscape Scene Switcher
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Active Soundscape",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.presets.forEach { preset ->
                        FilterChip(
                            selected = state.activePresetId == preset.id,
                            onClick = { onSelectSoundPreset(preset.id) },
                            label = { Text(preset.name) },
                        )
                    }
                }
            }
        }
    }
}

internal fun formatClock(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val mins = safe / 60
    val secs = safe % 60
    return "%02d:%02d".format(mins, secs)
}
