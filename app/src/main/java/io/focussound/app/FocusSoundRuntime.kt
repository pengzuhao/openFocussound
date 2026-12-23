package io.focussound.app

import android.content.Context
import io.focussound.app.data.SharedPrefsFocusPersistence
import io.focussound.app.service.AmbientPlaybackService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Process-scoped runtime hosting the single shared [FocusSoundController] instance so
 * [FocusSoundViewModel], [AmbientPlaybackService], and [io.focussound.app.service.FocusSoundTileService]
 * remain continuously synchronized even when `MainActivity` is destroyed or the screen is locked.
 */
class FocusSoundRuntime private constructor(appContext: Context) {
    private val runtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val serviceBridge = object : PlaybackServiceBridge {
        override fun onStartAudioRequested(fadeInSeconds: Float) {
            AmbientPlaybackService.startPlayback(appContext, fadeInSeconds)
        }

        override fun onPauseOrStopAudioRequested(timerStillRunning: Boolean) {
            if (timerStillRunning) {
                AmbientPlaybackService.pauseAudioOnly(appContext)
            } else {
                AmbientPlaybackService.stopPlayback(appContext)
            }
        }

        override fun onForegroundSyncRequested() {
            AmbientPlaybackService.syncForeground(appContext)
        }

        override fun onStopAllRequested() {
            AmbientPlaybackService.stopPlayback(appContext)
        }

        override fun onSleepCompleted() {
            AmbientPlaybackService.notifySleepCompleted(appContext)
        }
    }

    val controller: FocusSoundController = FocusSoundController(
        scope = runtimeScope,
        persistence = SharedPrefsFocusPersistence(appContext),
        playbackBridge = serviceBridge,
    )

    companion object {
        @Volatile
        private var instance: FocusSoundRuntime? = null

        fun get(context: Context): FocusSoundRuntime {
            return instance ?: synchronized(this) {
                instance ?: FocusSoundRuntime(context.applicationContext).also { instance = it }
            }
        }
    }
}
