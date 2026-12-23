package io.focussound.app.service

import io.focussound.dsp.TimerPhase
import io.focussound.dsp.TimerState
import io.focussound.dsp.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeWakeLockHandle(
    private val throwOnRelease: Boolean = false,
) : WakeLockHandle {
    override var isHeld: Boolean = false
        private set

    val acquiredTimeouts = mutableListOf<Long>()
    var releaseCount = 0

    override fun acquire(timeoutMs: Long) {
        isHeld = true
        acquiredTimeouts.add(timeoutMs)
    }

    override fun release() {
        releaseCount += 1
        isHeld = false
        if (throwOnRelease) {
            throw RuntimeException("Simulated WakeLock already under-locked")
        }
    }
}

class TimedWakeLockManagerTest {

    @Test
    fun wakeLockIsNotHeldDuringPomodoroOrBeforeSleepFadeWindow() {
        val handle = FakeWakeLockHandle()
        val manager = TimedWakeLockManager(handle)

        val workRunning = TimerState(
            phase = TimerPhase.WORK,
            status = TimerStatus.RUNNING,
            remainingSeconds = 60,
            totalSeconds = 1500,
            sleepFadeOutSeconds = 120,
        )
        assertFalse(manager.updateForState(workRunning, isAudioPlaying = true))
        assertFalse(handle.isHeld)
        assertTrue(handle.acquiredTimeouts.isEmpty())

        // Sleep timer running, but still outside fade window (500s left, fadeOut = 120s)
        val sleepPreFade = TimerState(
            phase = TimerPhase.SLEEP,
            status = TimerStatus.RUNNING,
            remainingSeconds = 500,
            totalSeconds = 1800,
            sleepFadeOutSeconds = 120,
        )
        assertFalse(manager.updateForState(sleepPreFade, isAudioPlaying = true))
        assertFalse(handle.isHeld)
        assertTrue(handle.acquiredTimeouts.isEmpty())
    }

    @Test
    fun acquiresBoundedTimeoutInSleepFadeWindowAndReleasesOnCompletionOrPause() {
        val handle = FakeWakeLockHandle()
        val manager = TimedWakeLockManager(handle)

        val sleepFadeStart = TimerState(
            phase = TimerPhase.SLEEP,
            status = TimerStatus.RUNNING,
            remainingSeconds = 120,
            totalSeconds = 1800,
            sleepFadeOutSeconds = 120,
        )
        assertTrue(manager.updateForState(sleepFadeStart, isAudioPlaying = true))
        assertTrue(handle.isHeld)
        assertTrue(manager.isAcquired)
        assertEquals(listOf(120_000L + WakeLockPolicy.FADE_BUFFER_MS), handle.acquiredTimeouts)

        // Subsequent countdown ticks inside same fade window do NOT re-acquire redundantly
        val sleepMidFade = sleepFadeStart.copy(remainingSeconds = 45)
        assertTrue(manager.updateForState(sleepMidFade, isAudioPlaying = true))
        assertEquals(1, handle.acquiredTimeouts.size)

        // Pause releases immediately
        val sleepPaused = sleepMidFade.copy(status = TimerStatus.PAUSED)
        assertFalse(manager.updateForState(sleepPaused, isAudioPlaying = false))
        assertFalse(handle.isHeld)
        assertFalse(manager.isAcquired)
        assertEquals(1, handle.releaseCount)

        // Resume inside fade window acquires a tighter bounded timeout for remaining 45s
        assertTrue(manager.updateForState(sleepMidFade, isAudioPlaying = true))
        assertEquals(2, handle.acquiredTimeouts.size)
        assertEquals(45_000L + WakeLockPolicy.FADE_BUFFER_MS, handle.acquiredTimeouts.last())

        // Completion (remainingSeconds = 0, stopped) releases cleanly
        val sleepDone = sleepMidFade.copy(status = TimerStatus.STOPPED, remainingSeconds = 0)
        assertFalse(manager.updateForState(sleepDone, isAudioPlaying = false))
        assertFalse(handle.isHeld)
        assertFalse(manager.isAcquired)
        assertEquals(2, handle.releaseCount)
    }

    @Test
    fun timeoutIsStrictlyClampedBetweenMinAndMaxBounds() {
        val shortFade = TimerState(
            phase = TimerPhase.SLEEP,
            status = TimerStatus.RUNNING,
            remainingSeconds = 1,
            totalSeconds = 60,
            sleepFadeOutSeconds = 10,
        )
        assertEquals(1_000L + WakeLockPolicy.FADE_BUFFER_MS, WakeLockPolicy.computeBoundedTimeoutMs(shortFade))

        val zeroRemaining = shortFade.copy(remainingSeconds = 0)
        assertEquals(WakeLockPolicy.FADE_BUFFER_MS, WakeLockPolicy.computeBoundedTimeoutMs(zeroRemaining))
        assertFalse(WakeLockPolicy.shouldHoldWakeLock(zeroRemaining, isAudioPlaying = true))

        // Extreme fade duration is strictly capped at MAX_TIMEOUT_MS (65 min)
        val hugeFade = TimerState(
            phase = TimerPhase.SLEEP,
            status = TimerStatus.RUNNING,
            remainingSeconds = 10_000,
            totalSeconds = 10_000,
            sleepFadeOutSeconds = 10_000,
        )
        assertEquals(WakeLockPolicy.MAX_TIMEOUT_MS, WakeLockPolicy.computeBoundedTimeoutMs(hugeFade))
    }

    @Test
    fun releaseIsIdempotentAndExceptionSafe() {
        val handle = FakeWakeLockHandle(throwOnRelease = true)
        val manager = TimedWakeLockManager(handle)

        val fadeState = TimerState(
            phase = TimerPhase.SLEEP,
            status = TimerStatus.RUNNING,
            remainingSeconds = 30,
            totalSeconds = 300,
            sleepFadeOutSeconds = 60,
        )
        assertTrue(manager.updateForState(fadeState, isAudioPlaying = true))
        assertTrue(manager.isAcquired)

        // Must swallow RuntimeException cleanly and reset internal state
        manager.release()
        assertFalse(manager.isAcquired)
        assertEquals(0L, manager.lastAcquiredTimeoutMs)
        assertEquals(1, handle.releaseCount)

        // Second release is a safe no-op
        manager.release()
        assertEquals(1, handle.releaseCount)
    }
}
