package io.focussound.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusTimerEngineTest {

    @Test
    fun fullPomodoroCycleTransitionsThroughShortAndLongBreaks() {
        val config = PomodoroConfig(
            workMinutes = 25,
            shortBreakMinutes = 5,
            longBreakMinutes = 15,
            cyclesBeforeLongBreak = 4,
            autoStartBreaks = true,
            autoStartWork = true,
        )
        val engine = FocusTimerEngine(initialConfig = config)
        engine.setActivePresetName("Deep Code")

        var clockMs = 1_760_000_000_000L
        engine.startWork(nowEpochMs = clockMs)
        assertEquals(TimerPhase.WORK, engine.state.phase)
        assertEquals(TimerStatus.RUNNING, engine.state.status)

        // Pause & resume should hold remaining time steady
        engine.tick(60, clockMs + 60_000L)
        assertEquals(24 * 60, engine.state.remainingSeconds)
        engine.pause()
        engine.tick(120, clockMs + 180_000L)
        assertEquals(24 * 60, engine.state.remainingSeconds)
        engine.resume()

        // Complete 1st work session -> SHORT_BREAK
        clockMs += 25 * 60_000L
        val events1 = engine.tick(24 * 60, clockMs)
        assertTrue(events1.any { it is TimerEvent.SessionRecorded })
        assertTrue(events1.any { it == TimerEvent.PhaseCompleted(TimerPhase.WORK, TimerPhase.SHORT_BREAK) })
        assertEquals(TimerPhase.SHORT_BREAK, engine.state.phase)
        assertEquals(1, engine.state.completedWorkInCycle)
        assertEquals(1, engine.state.totalCompletedPomodoros)

        // Finish cycles 2 and 3 (short breaks) and cycle 4 (triggers LONG_BREAK)
        for (cycle in 2..4) {
            // Finish preceding short break -> WORK
            clockMs += 5 * 60_000L
            engine.tick(5 * 60, clockMs)
            assertEquals(TimerPhase.WORK, engine.state.phase)

            // Finish work session
            clockMs += 25 * 60_000L
            val ev = engine.tick(25 * 60, clockMs)
            val expectedBreak = if (cycle == 4) TimerPhase.LONG_BREAK else TimerPhase.SHORT_BREAK
            assertTrue("Cycle $cycle expected $expectedBreak", ev.contains(TimerEvent.PhaseCompleted(TimerPhase.WORK, expectedBreak)))
            assertEquals(expectedBreak, engine.state.phase)
        }

        assertEquals(4, engine.state.totalCompletedPomodoros)
        assertEquals(0, engine.state.completedWorkInCycle) // reset after triggering long break
        assertEquals(15 * 60, engine.state.remainingSeconds)

        // Skip long break -> back to WORK
        val skipEvents = engine.skip(clockMs)
        assertTrue(skipEvents.contains(TimerEvent.PhaseCompleted(TimerPhase.LONG_BREAK, TimerPhase.WORK)))
        assertEquals(TimerPhase.WORK, engine.state.phase)
    }

    @Test
    fun sleepCountdownAppliesSmoothFadeCurveAndEmitsAutoStop() {
        val engine = FocusTimerEngine()
        val sleepConfig = SleepTimerConfig(durationMinutes = 5, fadeOutSeconds = 60)
        val startMs = 1_760_000_000_000L

        engine.startSleep(sleepConfig, nowEpochMs = startMs)
        assertEquals(TimerPhase.SLEEP, engine.state.phase)
        assertEquals(300, engine.state.remainingSeconds)
        assertEquals(1.0f, engine.state.sleepFadeGain, 1e-5f)

        // Advance 3 minutes (120s left > 60s fade window): gain stays 1.0
        engine.tick(180, startMs + 180_000L)
        assertEquals(120, engine.state.remainingSeconds)
        assertEquals(1.0f, engine.state.sleepFadeGain, 1e-5f)

        // Advance into fade window (30s left = midpoint of 60s fade window -> gain ~ 0.5)
        engine.tick(90, startMs + 270_000L)
        assertEquals(30, engine.state.remainingSeconds)
        assertEquals(0.5f, engine.state.sleepFadeGain, 0.02f)

        // Advance 20s more (10s left -> gain much lower)
        engine.tick(20, startMs + 290_000L)
        assertTrue("Gain at 10s left should be < 0.15, was ${engine.state.sleepFadeGain}", engine.state.sleepFadeGain < 0.15f)

        // Final 10 seconds -> hits 0, stops timer, emits SleepCompletedAutoStop
        val finalEvents = engine.tick(10, startMs + 300_000L)
        assertEquals(0, engine.state.remainingSeconds)
        assertEquals(0.0f, engine.state.sleepFadeGain, 1e-6f)
        assertEquals(TimerStatus.STOPPED, engine.state.status)
        assertTrue(finalEvents.contains(TimerEvent.SleepCompletedAutoStop))
    }

    @Test
    fun dailyFocusStatsAndConsecutiveDayStreakAreCalculatedAccurately() {
        val dayMs = 86_400_000L
        val todayBase = 20_500L * dayMs + 3_600_000L // clean UTC day boundary + 1h

        val history = listOf(
            FocusSessionRecord("1", todayBase - 3 * dayMs, todayBase - 3 * dayMs + 1_500_000L, TimerPhase.WORK, 25, "Deep Code"),
            // gap at day - 2? No, add day - 2 and day - 1 and today for a 4-day streak
            FocusSessionRecord("2", todayBase - 2 * dayMs, todayBase - 2 * dayMs + 1_500_000L, TimerPhase.WORK, 50, "40Hz Flow"),
            FocusSessionRecord("3", todayBase - 1 * dayMs, todayBase - 1 * dayMs + 1_500_000L, TimerPhase.WORK, 25, "Rainy Cabin"),
            FocusSessionRecord("4", todayBase, todayBase + 1_500_000L, TimerPhase.WORK, 25, "Deep Code"),
            FocusSessionRecord("5", todayBase + 2_000_000L, todayBase + 3_500_000L, TimerPhase.WORK, 30, "Deep Code"),
            // Sleep record should not inflate focus minutes
            FocusSessionRecord("6", todayBase + 4_000_000L, todayBase + 5_800_000L, TimerPhase.SLEEP, 30, "Ocean Night"),
        )

        val engine = FocusTimerEngine(initialHistory = history)
        val stats = engine.computeStats(nowEpochMs = todayBase + 6_000_000L)

        assertEquals(55, stats.todayFocusMinutes)
        assertEquals(155, stats.totalFocusMinutes)
        assertEquals(5, stats.completedPomodoros)
        assertEquals(4, stats.currentStreakDays)
        assertEquals(7, stats.dailyMinutesLast7Days.size)
        assertEquals(55, stats.dailyMinutesLast7Days.last().focusMinutes)
    }
}
