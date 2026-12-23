package io.focussound.app.service

import android.content.Context
import android.os.PowerManager
import io.focussound.dsp.TimerPhase
import io.focussound.dsp.TimerState
import io.focussound.dsp.TimerStatus

/**
 * Pure policy deciding when a bounded partial WakeLock should be held during active sleep
 * fade-out so Android Doze does not freeze the cosine ramp or miss final auto-stop.
 */
object WakeLockPolicy {
    const val FADE_BUFFER_MS: Long = 15_000L
    const val MIN_TIMEOUT_MS: Long = 10_000L
    const val MAX_TIMEOUT_MS: Long = 65L * 60_000L // Hard cap: 65 minutes

    fun shouldHoldWakeLock(timerState: TimerState, isAudioPlaying: Boolean): Boolean {
        return isAudioPlaying &&
            timerState.phase == TimerPhase.SLEEP &&
            timerState.status == TimerStatus.RUNNING &&
            timerState.remainingSeconds > 0 &&
            timerState.remainingSeconds <= timerState.sleepFadeOutSeconds
    }

    fun computeBoundedTimeoutMs(timerState: TimerState): Long {
        val remainingMs = timerState.remainingSeconds.coerceAtLeast(0).toLong() * 1_000L
        return (remainingMs + FADE_BUFFER_MS).coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
    }
}

/**
 * Abstraction over Android [PowerManager.WakeLock] for safe bounded acquisition & JVM testing.
 */
interface WakeLockHandle {
    val isHeld: Boolean
    fun acquire(timeoutMs: Long)
    fun release()
}

class AndroidPartialWakeLockHandle(context: Context) : WakeLockHandle {
    private val powerManager =
        context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val wakeLock: PowerManager.WakeLock = powerManager.newWakeLock(
        PowerManager.PARTIAL_WAKE_LOCK,
        WAKELOCK_TAG,
    ).apply {
        setReferenceCounted(false)
    }

    override val isHeld: Boolean
        get() = wakeLock.isHeld

    override fun acquire(timeoutMs: Long) {
        val bounded = timeoutMs.coerceIn(WakeLockPolicy.MIN_TIMEOUT_MS, WakeLockPolicy.MAX_TIMEOUT_MS)
        wakeLock.acquire(bounded)
    }

    override fun release() {
        if (wakeLock.isHeld) {
            wakeLock.release()
        }
    }

    companion object {
        private const val WAKELOCK_TAG = "FocusSound:SleepFadeWakeLock"
    }
}

/**
 * Manages a single bounded-timeout partial WakeLock during active sleep fade-out and guarantees
 * idempotent, exception-safe release on stop, pause, fade completion, or service teardown.
 */
class TimedWakeLockManager(
    private val handle: WakeLockHandle,
) {
    private val lock = Any()

    @Volatile
    var isAcquired: Boolean = false
        private set

    @Volatile
    var lastAcquiredTimeoutMs: Long = 0L
        private set

    fun updateForState(timerState: TimerState, isAudioPlaying: Boolean): Boolean {
        synchronized(lock) {
            val needed = WakeLockPolicy.shouldHoldWakeLock(timerState, isAudioPlaying)
            if (needed) {
                val timeoutMs = WakeLockPolicy.computeBoundedTimeoutMs(timerState)
                if (!isAcquired || !handle.isHeld || timeoutMs > lastAcquiredTimeoutMs) {
                    handle.acquire(timeoutMs)
                    isAcquired = true
                    lastAcquiredTimeoutMs = timeoutMs
                }
                return true
            } else {
                releaseLocked()
                return false
            }
        }
    }

    fun release() {
        synchronized(lock) {
            releaseLocked()
        }
    }

    private fun releaseLocked() {
        try {
            if (isAcquired || handle.isHeld) {
                handle.release()
            }
        } catch (_: RuntimeException) {
            // Never allow WakeLock release edge cases to abort service teardown
        } finally {
            isAcquired = false
            lastAcquiredTimeoutMs = 0L
        }
    }
}
