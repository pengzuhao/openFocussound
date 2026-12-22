package io.focussound.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.focussound.app.FocusUiState
import io.focussound.dsp.FocusTimerEngine
import io.focussound.dsp.TimerPhase
import io.focussound.dsp.TimerStatus
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SleepScreen(
    state: FocusUiState,
    onUpdateSleepConfig: (durationMinutes: Int, fadeOutSeconds: Int) -> Unit,
    onStartSleep: (useOceanNightPreset: Boolean) -> Unit,
    onStopSleep: () -> Unit,
) {
    val isSleepRunning = state.timerState.phase == TimerPhase.SLEEP && state.timerState.status == TimerStatus.RUNNING
    val sleepAccent = Color(0xFF818CF8)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Sleep Fade-Out Engine",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = "Smooth cosine fade-out automatically silences and stops AudioTrack playback when the countdown finishes.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Active Sleep Status & Live Fade Curve Preview
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (isSleepRunning) "Sleep Countdown Active" else "Fade Envelope Preview",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (isSleepRunning) {
                            "${formatClock(state.timerState.remainingSeconds)} left"
                        } else {
                            "${state.sleepConfig.durationMinutes} min"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = sleepAccent,
                        fontWeight = FontWeight.Bold,
                    )
                }

                // Cosine fade-out envelope visualization
                val totalSec = state.sleepConfig.durationSeconds
                val fadeSec = state.sleepConfig.effectiveFadeOutSeconds
                val progressFraction = if (isSleepRunning) state.timerState.progress else 0f
                val gridColor = MaterialTheme.colorScheme.outline

                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp),
                ) {
                    val steps = 80
                    val path = Path()
                    for (i in 0..steps) {
                        val frac = i.toFloat() / steps.toFloat()
                        val remaining = ((1f - frac) * totalSec).roundToInt()
                        val gain = FocusTimerEngine.computeSleepFadeGain(remaining, fadeSec)
                        val x = frac * size.width
                        val y = size.height - (gain * (size.height - 16f) + 8f)
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(
                        path = path,
                        color = sleepAccent,
                        style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                    )
                    if (isSleepRunning) {
                        val cursorX = progressFraction * size.width
                        drawLine(
                            color = gridColor,
                            start = androidx.compose.ui.geometry.Offset(cursorX, 0f),
                            end = androidx.compose.ui.geometry.Offset(cursorX, size.height),
                            strokeWidth = 2.dp.toPx(),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Current Sleep Gain: ${(state.timerState.sleepFadeGain * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text(
                        text = "Fade Window: ${formatFadeLabel(state.sleepConfig.effectiveFadeOutSeconds)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                LinearProgressIndicator(
                    progress = { state.timerState.sleepFadeGain.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                    color = sleepAccent,
                )
            }
        }

        // Sleep Duration Selector
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Total Sleep Duration",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(15, 30, 45, 60, 90).forEach { mins ->
                        FilterChip(
                            selected = state.sleepConfig.durationMinutes == mins,
                            onClick = { onUpdateSleepConfig(mins, state.sleepConfig.fadeOutSeconds) },
                            label = { Text("$mins min") },
                        )
                    }
                }

                Text(
                    text = "Fade-Out Curve Duration",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(30 to "30 sec", 120 to "2 min", 300 to "5 min", 600 to "10 min").forEach { (sec, label) ->
                        FilterChip(
                            selected = state.sleepConfig.fadeOutSeconds == sec,
                            onClick = { onUpdateSleepConfig(state.sleepConfig.durationMinutes, sec) },
                            label = { Text(label) },
                        )
                    }
                }
            }
        }

        // Actions
        if (isSleepRunning) {
            Button(
                onClick = onStopSleep,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) {
                Icon(Icons.Default.Stop, contentDescription = null)
                Text(" Stop Sleep Timer & Audio")
            }
        } else {
            Button(
                onClick = { onStartSleep(false) },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = sleepAccent),
            ) {
                Icon(Icons.Default.Bedtime, contentDescription = null)
                Text(" Start Sleep Fade-Out (Current Mix)")
            }
            OutlinedButton(
                onClick = { onStartSleep(true) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Start with Ocean Night + 6Hz Theta Sleep")
            }
        }
    }
}

private fun formatFadeLabel(seconds: Int): String =
    if (seconds < 60) "${seconds}s" else "${seconds / 60}m"
