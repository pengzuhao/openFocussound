package io.focussound.dsp

import kotlin.math.PI
import kotlin.math.cos

/**
 * Active mode or phase of [FocusTimerEngine].
 */
enum class TimerPhase(val label: String) {
    IDLE("Ready"),
    WORK("Focus"),
    SHORT_BREAK("Short Break"),
    LONG_BREAK("Long Break"),
    SLEEP("Sleep Fade"),
}

/**
 * Execution state of the timer.
 */
enum class TimerStatus {
    STOPPED,
    RUNNING,
    PAUSED,
}

/**
 * Pomodoro cycle configuration.
 */
data class PomodoroConfig(
    val workMinutes: Int = 25,
    val shortBreakMinutes: Int = 5,
    val longBreakMinutes: Int = 15,
    val cyclesBeforeLongBreak: Int = 4,
    val autoStartBreaks: Boolean = true,
    val autoStartWork: Boolean = false,
) {
    init {
        require(workMinutes in 1..180) { "workMinutes must be in 1..180" }
        require(shortBreakMinutes in 1..60) { "shortBreakMinutes must be in 1..60" }
        require(longBreakMinutes in 1..90) { "longBreakMinutes must be in 1..90" }
        require(cyclesBeforeLongBreak in 1..12) { "cyclesBeforeLongBreak must be in 1..12" }
    }
}

/**
 * Sleep countdown configuration with automatic fade-out window.
 */
data class SleepTimerConfig(
    val durationMinutes: Int = 30,
    val fadeOutSeconds: Int = 120,
) {
    init {
        require(durationMinutes in 1..240) { "durationMinutes must be in 1..240" }
        require(fadeOutSeconds in 5..3600) { "fadeOutSeconds must be in 5..3600" }
    }

    val durationSeconds: Int get() = durationMinutes * 60
    val effectiveFadeOutSeconds: Int get() = fadeOutSeconds.coerceAtMost(durationSeconds)
}

/**
 * Completed focus or sleep session record persisted for history and daily statistics.
 */
data class FocusSessionRecord(
    val id: String,
    val startedAtEpochMs: Long,
    val completedAtEpochMs: Long,
    val phase: TimerPhase,
    val durationMinutes: Int,
    val presetName: String,
)

/**
 * Aggregated focus analytics derived from [FocusSessionRecord] history.
 */
data class FocusStats(
    val todayFocusMinutes: Int,
    val totalFocusMinutes: Int,
    val completedPomodoros: Int,
    val currentStreakDays: Int,
    val dailyMinutesLast7Days: List<DailyFocusPoint>,
)

data class DailyFocusPoint(
    val dayIndex: Long,
    val focusMinutes: Int,
)

/**
 * Events emitted by [FocusTimerEngine] when phase boundaries or sleep completion occur.
 */
sealed class TimerEvent {
    data class PhaseCompleted(val completedPhase: TimerPhase, val nextPhase: TimerPhase) : TimerEvent()
    data class SessionRecorded(val record: FocusSessionRecord) : TimerEvent()
    data object SleepCompletedAutoStop : TimerEvent()
}

/**
 * Immutable snapshot of timer state for UI observation.
 */
data class TimerState(
    val phase: TimerPhase = TimerPhase.WORK,
    val status: TimerStatus = TimerStatus.STOPPED,
    val remainingSeconds: Int = 25 * 60,
    val totalSeconds: Int = 25 * 60,
    val completedWorkInCycle: Int = 0,
    val cyclesBeforeLongBreak: Int = 4,
    val totalCompletedPomodoros: Int = 0,
    val sleepFadeGain: Float = 1.0f,
    val sleepFadeOutSeconds: Int = 120,
    val activePresetName: String = "Deep Code",
) {
    val progress: Float
        get() = if (totalSeconds <= 0) 0f else ((totalSeconds - remainingSeconds).toFloat() / totalSeconds.toFloat()).coerceIn(0f, 1f)
}

/**
 * Deterministic Pomodoro focus & sleep fade-out timer state machine.
 */
class FocusTimerEngine(
    initialConfig: PomodoroConfig = PomodoroConfig(),
    initialHistory: List<FocusSessionRecord> = emptyList(),
) {
    var config: PomodoroConfig = initialConfig
        private set

    private var sleepConfig: SleepTimerConfig = SleepTimerConfig()

    private val history = initialHistory.toMutableList()
    private var currentSessionStartMs: Long = 0L
    private var sessionCounter: Int = initialHistory.size

    var state: TimerState = TimerState(
        phase = TimerPhase.WORK,
        status = TimerStatus.STOPPED,
        remainingSeconds = initialConfig.workMinutes * 60,
        totalSeconds = initialConfig.workMinutes * 60,
        completedWorkInCycle = 0,
        cyclesBeforeLongBreak = initialConfig.cyclesBeforeLongBreak,
        totalCompletedPomodoros = initialHistory.count { it.phase == TimerPhase.WORK },
        sleepFadeGain = 1.0f,
        sleepFadeOutSeconds = sleepConfig.effectiveFadeOutSeconds,
    )
        private set

    fun sessionHistory(): List<FocusSessionRecord> = history.toList()

    fun setActivePresetName(presetName: String) {
        state = state.copy(activePresetName = presetName)
    }

    fun updateConfig(newConfig: PomodoroConfig) {
        config = newConfig
        if (state.status == TimerStatus.STOPPED && state.phase != TimerPhase.SLEEP) {
            val sec = durationSecondsFor(state.phase)
            state = state.copy(
                remainingSeconds = sec,
                totalSeconds = sec,
                cyclesBeforeLongBreak = newConfig.cyclesBeforeLongBreak,
            )
        } else {
            state = state.copy(cyclesBeforeLongBreak = newConfig.cyclesBeforeLongBreak)
        }
    }

    fun startWork(nowEpochMs: Long = System.currentTimeMillis()): TimerState {
        val total = config.workMinutes * 60
        currentSessionStartMs = nowEpochMs
        state = state.copy(
            phase = TimerPhase.WORK,
            status = TimerStatus.RUNNING,
            remainingSeconds = total,
            totalSeconds = total,
            sleepFadeGain = 1.0f,
        )
        return state
    }

    fun startSleep(
        sleepTimerConfig: SleepTimerConfig = this.sleepConfig,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): TimerState {
        sleepConfig = sleepTimerConfig
        val total = sleepTimerConfig.durationSeconds
        currentSessionStartMs = nowEpochMs
        state = state.copy(
            phase = TimerPhase.SLEEP,
            status = TimerStatus.RUNNING,
            remainingSeconds = total,
            totalSeconds = total,
            sleepFadeOutSeconds = sleepTimerConfig.effectiveFadeOutSeconds,
            sleepFadeGain = computeSleepFadeGain(total, sleepTimerConfig.effectiveFadeOutSeconds),
        )
        return state
    }

    fun startOrResume(nowEpochMs: Long = System.currentTimeMillis()): TimerState {
        return when (state.status) {
            TimerStatus.RUNNING -> state
            TimerStatus.PAUSED -> {
                state = state.copy(status = TimerStatus.RUNNING)
                state
            }
            TimerStatus.STOPPED -> {
                if (state.phase == TimerPhase.SLEEP) {
                    startSleep(sleepConfig, nowEpochMs)
                } else {
                    val phase = if (state.phase == TimerPhase.IDLE) TimerPhase.WORK else state.phase
                    val total = durationSecondsFor(phase)
                    currentSessionStartMs = nowEpochMs
                    state = state.copy(
                        phase = phase,
                        status = TimerStatus.RUNNING,
                        remainingSeconds = if (state.remainingSeconds > 0) state.remainingSeconds else total,
                        totalSeconds = total,
                        sleepFadeGain = 1.0f,
                    )
                    state
                }
            }
        }
    }

    fun pause(): TimerState {
        if (state.status == TimerStatus.RUNNING) {
            state = state.copy(status = TimerStatus.PAUSED)
        }
        return state
    }

    fun resume(): TimerState {
        if (state.status == TimerStatus.PAUSED) {
            state = state.copy(status = TimerStatus.RUNNING)
        }
        return state
    }

    fun reset(): TimerState {
        val resetPhase = if (state.phase == TimerPhase.SLEEP) TimerPhase.WORK else state.phase
        val sec = durationSecondsFor(resetPhase)
        state = state.copy(
            phase = resetPhase,
            status = TimerStatus.STOPPED,
            remainingSeconds = sec,
            totalSeconds = sec,
            sleepFadeGain = 1.0f,
        )
        return state
    }

    /**
     * Skips the current Pomodoro phase immediately without logging an incomplete work session.
     */
    fun skip(nowEpochMs: Long = System.currentTimeMillis()): List<TimerEvent> {
        if (state.phase == TimerPhase.SLEEP) {
            state = state.copy(
                phase = TimerPhase.WORK,
                status = TimerStatus.STOPPED,
                remainingSeconds = config.workMinutes * 60,
                totalSeconds = config.workMinutes * 60,
                sleepFadeGain = 1.0f,
            )
            return listOf(TimerEvent.SleepCompletedAutoStop)
        }
        return transitionPhase(completedNormally = false, nowEpochMs = nowEpochMs)
    }

    /**
     * Advances the timer by [elapsedSeconds] (typically 1 second per tick).
     * Returns any boundary events emitted during this tick.
     */
    fun tick(elapsedSeconds: Int = 1, nowEpochMs: Long = System.currentTimeMillis()): List<TimerEvent> {
        require(elapsedSeconds >= 0) { "elapsedSeconds must be non-negative" }
        if (state.status != TimerStatus.RUNNING || elapsedSeconds == 0) {
            return emptyList()
        }

        val events = mutableListOf<TimerEvent>()
        var remainingToConsume = elapsedSeconds

        while (remainingToConsume > 0 && state.status == TimerStatus.RUNNING) {
            if (remainingToConsume < state.remainingSeconds) {
                val nextRemaining = state.remainingSeconds - remainingToConsume
                val fadeGain = if (state.phase == TimerPhase.SLEEP) {
                    computeSleepFadeGain(nextRemaining, state.sleepFadeOutSeconds)
                } else {
                    1.0f
                }
                state = state.copy(
                    remainingSeconds = nextRemaining,
                    sleepFadeGain = fadeGain,
                )
                remainingToConsume = 0
            } else {
                remainingToConsume -= state.remainingSeconds
                state = state.copy(
                    remainingSeconds = 0,
                    sleepFadeGain = if (state.phase == TimerPhase.SLEEP) 0f else 1f,
                )
                events += transitionPhase(completedNormally = true, nowEpochMs = nowEpochMs)
            }
        }

        return events
    }

    private fun transitionPhase(completedNormally: Boolean, nowEpochMs: Long): List<TimerEvent> {
        val events = mutableListOf<TimerEvent>()
        val finishedPhase = state.phase

        when (finishedPhase) {
            TimerPhase.SLEEP -> {
                if (completedNormally) {
                    val record = recordSession(TimerPhase.SLEEP, sleepConfig.durationMinutes, nowEpochMs)
                    events += TimerEvent.SessionRecorded(record)
                }
                state = state.copy(
                    phase = TimerPhase.SLEEP,
                    status = TimerStatus.STOPPED,
                    remainingSeconds = 0,
                    sleepFadeGain = 0f,
                )
                events += TimerEvent.PhaseCompleted(TimerPhase.SLEEP, TimerPhase.IDLE)
                events += TimerEvent.SleepCompletedAutoStop
            }

            TimerPhase.WORK -> {
                var newCycleCount = state.completedWorkInCycle
                var newTotalPomodoros = state.totalCompletedPomodoros
                if (completedNormally) {
                    newCycleCount += 1
                    newTotalPomodoros += 1
                    val record = recordSession(TimerPhase.WORK, config.workMinutes, nowEpochMs)
                    events += TimerEvent.SessionRecorded(record)
                } else {
                    newCycleCount += 1
                }

                val isLongBreak = newCycleCount >= config.cyclesBeforeLongBreak
                val nextPhase = if (isLongBreak) TimerPhase.LONG_BREAK else TimerPhase.SHORT_BREAK
                val nextDuration = durationSecondsFor(nextPhase)
                val nextStatus = if (config.autoStartBreaks) TimerStatus.RUNNING else TimerStatus.STOPPED

                currentSessionStartMs = nowEpochMs
                state = state.copy(
                    phase = nextPhase,
                    status = nextStatus,
                    remainingSeconds = nextDuration,
                    totalSeconds = nextDuration,
                    completedWorkInCycle = if (isLongBreak) 0 else newCycleCount,
                    totalCompletedPomodoros = newTotalPomodoros,
                    sleepFadeGain = 1.0f,
                )
                events += TimerEvent.PhaseCompleted(TimerPhase.WORK, nextPhase)
            }

            TimerPhase.SHORT_BREAK, TimerPhase.LONG_BREAK, TimerPhase.IDLE -> {
                val nextPhase = TimerPhase.WORK
                val nextDuration = durationSecondsFor(nextPhase)
                val nextStatus = if (config.autoStartWork) TimerStatus.RUNNING else TimerStatus.STOPPED
                currentSessionStartMs = nowEpochMs
                state = state.copy(
                    phase = nextPhase,
                    status = nextStatus,
                    remainingSeconds = nextDuration,
                    totalSeconds = nextDuration,
                    sleepFadeGain = 1.0f,
                )
                events += TimerEvent.PhaseCompleted(finishedPhase, nextPhase)
            }
        }

        return events
    }

    private fun recordSession(phase: TimerPhase, durationMinutes: Int, completedAtEpochMs: Long): FocusSessionRecord {
        sessionCounter += 1
        val startMs = if (currentSessionStartMs > 0L && currentSessionStartMs <= completedAtEpochMs) {
            currentSessionStartMs
        } else {
            completedAtEpochMs - durationMinutes * 60_000L
        }
        val record = FocusSessionRecord(
            id = "sess-$sessionCounter-$completedAtEpochMs",
            startedAtEpochMs = startMs,
            completedAtEpochMs = completedAtEpochMs,
            phase = phase,
            durationMinutes = durationMinutes,
            presetName = state.activePresetName,
        )
        history.add(record)
        return record
    }

    private fun durationSecondsFor(phase: TimerPhase): Int = when (phase) {
        TimerPhase.WORK, TimerPhase.IDLE -> config.workMinutes * 60
        TimerPhase.SHORT_BREAK -> config.shortBreakMinutes * 60
        TimerPhase.LONG_BREAK -> config.longBreakMinutes * 60
        TimerPhase.SLEEP -> sleepConfig.durationSeconds
    }

    /**
     * Computes daily focus minutes, total Pomodoros, 7-day breakdown, and consecutive-day streak.
     */
    fun computeStats(nowEpochMs: Long = System.currentTimeMillis()): FocusStats {
        val todayDay = epochDayUtc(nowEpochMs)
        val workSessions = history.filter { it.phase == TimerPhase.WORK }

        val minutesByDay = mutableMapOf<Long, Int>()
        for (session in workSessions) {
            val day = epochDayUtc(session.completedAtEpochMs)
            minutesByDay[day] = (minutesByDay[day] ?: 0) + session.durationMinutes
        }

        val todayMinutes = minutesByDay[todayDay] ?: 0
        val totalMinutes = workSessions.sumOf { it.durationMinutes }

        // Streak counts consecutive days with >= 1 completed focus session ending today (or yesterday if today not yet done)
        var streak = 0
        var cursorDay = if ((minutesByDay[todayDay] ?: 0) > 0) todayDay else todayDay - 1
        while ((minutesByDay[cursorDay] ?: 0) > 0) {
            streak += 1
            cursorDay -= 1
        }

        val last7Days = ((todayDay - 6)..todayDay).map { day ->
            DailyFocusPoint(dayIndex = day, focusMinutes = minutesByDay[day] ?: 0)
        }

        return FocusStats(
            todayFocusMinutes = todayMinutes,
            totalFocusMinutes = totalMinutes,
            completedPomodoros = workSessions.size,
            currentStreakDays = streak,
            dailyMinutesLast7Days = last7Days,
        )
    }

    companion object {
        private const val MILLIS_PER_DAY = 86_400_000L

        fun epochDayUtc(epochMs: Long): Long = Math.floorDiv(epochMs, MILLIS_PER_DAY)

        /**
         * Cosine ease-out fade curve during the final [fadeOutSeconds] of a sleep countdown.
         * Returns 1.0 before the fade window starts and smoothly decays to 0.0 at remainingSeconds == 0.
         */
        fun computeSleepFadeGain(remainingSeconds: Int, fadeOutSeconds: Int): Float {
            if (remainingSeconds <= 0) return 0f
            if (fadeOutSeconds <= 0 || remainingSeconds >= fadeOutSeconds) return 1f
            val fractionRemaining = remainingSeconds.toDouble() / fadeOutSeconds.toDouble()
            // Cosine S-curve: 0.5 * (1 - cos(pi * fractionRemaining)) maps [0..1] -> [0..1] smoothly
            return (0.5 * (1.0 - cos(PI * fractionRemaining))).toFloat().coerceIn(0f, 1f)
        }
    }
}
