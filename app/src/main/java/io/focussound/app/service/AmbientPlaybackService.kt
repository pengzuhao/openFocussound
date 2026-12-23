package io.focussound.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import io.focussound.app.FocusSoundController
import io.focussound.app.FocusSoundRuntime
import io.focussound.app.MainActivity
import io.focussound.app.R
import io.focussound.dsp.TimerPhase
import io.focussound.dsp.TimerStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground `mediaPlayback` service hosting the real-time ambient playback & Pomodoro/Sleep
 * timer lifecycle across screen locks and Android Doze, wired with:
 * - Android [AudioManager] `AudioFocusRequest` (pause on loss/transient, smooth duck on can-duck,
 *   resume on gain) + `ACTION_AUDIO_BECOMING_NOISY` handling
 * - Framework [MediaSession] with live preset/countdown metadata, [PlaybackState], and transport callbacks
 * - Live [Notification.MediaStyle] foreground notification with Pause/Resume/Stop actions
 * - Bounded-timeout `PARTIAL_WAKE_LOCK` held only during active sleep fade-out and always released
 */
class AmbientPlaybackService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): AmbientPlaybackService = this@AmbientPlaybackService
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var controller: FocusSoundController
    private lateinit var notificationManager: NotificationManager
    private lateinit var mediaSession: MediaSession
    private lateinit var audioFocusController: AudioFocusController
    private lateinit var wakeLockManager: TimedWakeLockManager

    private var stateObserverJob: Job? = null
    private var noisyReceiverRegistered: Boolean = false
    private var isInForeground: Boolean = false
    private var pausedSessionRetained: Boolean = false
    private var pendingFadeInSeconds: Float = DEFAULT_FADE_IN_SECONDS

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                audioFocusController.onAudioBecomingNoisy()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        controller = FocusSoundRuntime.get(applicationContext).controller
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureNotificationChannel()

        wakeLockManager = TimedWakeLockManager(AndroidPartialWakeLockHandle(this))

        audioFocusController = AudioFocusController(
            backend = AndroidAudioFocusBackend(this, mainHandler),
            callbacks = object : AudioFocusCallbacks {
                override fun onStartOrResumePlayback() {
                    registerBecomingNoisyReceiver()
                    controller.startAudioNow(pendingFadeInSeconds)
                    pausedSessionRetained = false
                    syncNotificationAndSession(promoteForeground = true)
                }

                override fun onPausePlayback(transientLoss: Boolean) {
                    if (transientLoss) {
                        controller.pauseAudioOnly()
                    } else {
                        unregisterBecomingNoisyReceiver()
                        controller.pausePlaybackAndTimer()
                        pausedSessionRetained = true
                        wakeLockManager.release()
                    }
                    syncNotificationAndSession(
                        promoteForeground = controller.uiState.value.timerState.status == TimerStatus.RUNNING,
                    )
                }

                override fun onDuckVolume(gain: Float) {
                    controller.setDuckingGain(gain)
                    syncNotificationAndSession(promoteForeground = isInForeground)
                }
            },
            isCurrentlyPlayingProvider = { controller.uiState.value.isAudioPlaying },
        )

        mediaSession = MediaSession(this, MEDIA_SESSION_TAG).apply {
            setCallback(
                object : MediaSession.Callback() {
                    override fun onPlay() {
                        handleResumeOrPlay(resumeTimer = true, fadeInSeconds = 0.4f)
                    }

                    override fun onPause() {
                        handlePauseAction()
                    }

                    override fun onStop() {
                        handleStopAction()
                    }
                },
                mainHandler,
            )
            isActive = true
        }

        startObservingControllerState()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> {
                val fadeIn = intent.getFloatExtra(EXTRA_FADE_IN_SECONDS, DEFAULT_FADE_IN_SECONDS)
                handleResumeOrPlay(resumeTimer = false, fadeInSeconds = fadeIn)
            }
            ACTION_RESUME -> {
                val fadeIn = intent.getFloatExtra(EXTRA_FADE_IN_SECONDS, 0.4f)
                handleResumeOrPlay(resumeTimer = true, fadeInSeconds = fadeIn)
            }
            ACTION_SYNC_FOREGROUND -> {
                pausedSessionRetained = false
                syncNotificationAndSession(promoteForeground = true)
            }
            ACTION_PAUSE -> {
                handlePauseAction()
            }
            ACTION_PAUSE_AUDIO_ONLY -> {
                handlePauseAudioOnly()
            }
            ACTION_TILE_TOGGLE_OFF -> {
                val timerRunning = controller.uiState.value.timerState.status == TimerStatus.RUNNING
                if (timerRunning) {
                    handlePauseAction()
                } else {
                    handleStopAction()
                }
            }
            ACTION_STOP -> {
                handleStopAction()
            }
            ACTION_SLEEP_COMPLETED -> {
                handleSleepCompleted()
            }
            else -> {
                if (controller.uiState.value.isAudioPlaying ||
                    controller.uiState.value.timerState.status == TimerStatus.RUNNING
                ) {
                    syncNotificationAndSession(promoteForeground = true)
                } else {
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val state = controller.uiState.value
        if (!state.isAudioPlaying && state.timerState.status != TimerStatus.RUNNING) {
            handleStopAction()
        }
    }

    override fun onDestroy() {
        try {
            stateObserverJob?.cancel()
            serviceScope.cancel()
            unregisterBecomingNoisyReceiver()
            audioFocusController.abandonFocus()
            controller.setDuckingGain(AudioFocusController.NORMAL_GAIN)
            if (::mediaSession.isInitialized) {
                mediaSession.isActive = false
                mediaSession.release()
            }
        } finally {
            if (::wakeLockManager.isInitialized) {
                wakeLockManager.release()
            }
            super.onDestroy()
        }
    }

    private fun handleResumeOrPlay(resumeTimer: Boolean, fadeInSeconds: Float) {
        pendingFadeInSeconds = fadeInSeconds
        pausedSessionRetained = false
        // Promote immediately to satisfy startForegroundService 5-second contract on API 26+
        syncNotificationAndSession(promoteForeground = true)

        when (audioFocusController.requestFocus()) {
            AudioFocusGrantResult.GRANTED -> {
                registerBecomingNoisyReceiver()
                if (resumeTimer) {
                    controller.resumePlaybackAndTimer(fadeInSeconds = fadeInSeconds)
                } else {
                    controller.startAudioNow(fadeInSeconds = fadeInSeconds)
                }
                syncNotificationAndSession(promoteForeground = true)
            }
            AudioFocusGrantResult.DELAYED -> {
                // Keep foreground notification visible while awaiting AUDIOFOCUS_GAIN
                syncNotificationAndSession(promoteForeground = true)
            }
            AudioFocusGrantResult.FAILED -> {
                val timerRunning = controller.uiState.value.timerState.status == TimerStatus.RUNNING
                if (!timerRunning) {
                    handleStopAction()
                } else {
                    syncNotificationAndSession(promoteForeground = true)
                }
            }
        }
    }

    private fun handlePauseAction() {
        unregisterBecomingNoisyReceiver()
        controller.pausePlaybackAndTimer()
        wakeLockManager.release()
        pausedSessionRetained = true

        val model = PlaybackDisplayMapper.buildPlaybackModel(
            state = controller.uiState.value,
            isDucked = audioFocusController.isDucked,
            hasPausedSession = true,
        )
        updateMediaSession(model)
        val notification = buildNotification(model)
        if (isInForeground) {
            stopForeground(STOP_FOREGROUND_DETACH)
            isInForeground = false
        }
        postNotificationIfPermitted(notification)
        requestQuickSettingsTileRefresh()
    }

    private fun handlePauseAudioOnly() {
        unregisterBecomingNoisyReceiver()
        audioFocusController.abandonFocus()
        controller.pauseAudioOnly()
        wakeLockManager.release()

        val state = controller.uiState.value
        val timerRunning = state.timerState.status == TimerStatus.RUNNING
        if (timerRunning) {
            syncNotificationAndSession(promoteForeground = true)
        } else {
            handleStopAction()
        }
    }

    private fun handleStopAction() {
        try {
            pausedSessionRetained = false
            unregisterBecomingNoisyReceiver()
            controller.stopPlaybackAndTimer()
            audioFocusController.abandonFocus()
            shutdownForegroundAndSession()
        } finally {
            wakeLockManager.release()
        }
        stopSelf()
    }

    private fun handleSleepCompleted() {
        try {
            pausedSessionRetained = false
            unregisterBecomingNoisyReceiver()
            audioFocusController.abandonFocus()
            controller.setDuckingGain(AudioFocusController.NORMAL_GAIN)
            shutdownForegroundAndSession()
        } finally {
            wakeLockManager.release()
        }
        stopSelf()
    }

    private fun shutdownForegroundAndSession() {
        val stoppedModel = PlaybackDisplayMapper.buildPlaybackModel(
            state = controller.uiState.value,
            isDucked = false,
            hasPausedSession = false,
        )
        updateMediaSession(stoppedModel)
        mediaSession.isActive = false
        if (isInForeground) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            isInForeground = false
        }
        notificationManager.cancel(NOTIFICATION_ID)
        requestQuickSettingsTileRefresh()
    }

    private fun startObservingControllerState() {
        stateObserverJob?.cancel()
        stateObserverJob = serviceScope.launch {
            controller.uiState
                .map { state ->
                    val display = PlaybackDisplayMapper.buildPlaybackModel(
                        state = state,
                        isDucked = audioFocusController.isDucked,
                        hasPausedSession = pausedSessionRetained,
                    )
                    ObservedServiceState(
                        display = display,
                        timerPhase = state.timerState.phase,
                        timerStatus = state.timerState.status,
                        remainingSeconds = state.timerState.remainingSeconds,
                        sleepFadeOutSeconds = state.timerState.sleepFadeOutSeconds,
                        isAudioPlaying = state.isAudioPlaying,
                    )
                }
                .distinctUntilChanged()
                .collect { observed ->
                    val currentTimerState = controller.uiState.value.timerState
                    wakeLockManager.updateForState(currentTimerState, observed.isAudioPlaying)

                    if (observed.display.isForegroundRequired) {
                        pausedSessionRetained = false
                        mediaSession.isActive = true
                        updateMediaSession(observed.display)
                        val notification = buildNotification(observed.display)
                        if (!isInForeground) {
                            promoteToForeground(notification)
                        } else {
                            postNotificationIfPermitted(notification)
                        }
                        requestQuickSettingsTileRefresh()
                    } else if (pausedSessionRetained ||
                        observed.timerStatus == TimerStatus.PAUSED ||
                        audioFocusController.pausedByTransientLoss ||
                        audioFocusController.playbackDelayed
                    ) {
                        updateMediaSession(observed.display)
                        val notification = buildNotification(observed.display)
                        if (isInForeground && !audioFocusController.playbackDelayed) {
                            stopForeground(STOP_FOREGROUND_DETACH)
                            isInForeground = false
                        }
                        postNotificationIfPermitted(notification)
                        requestQuickSettingsTileRefresh()
                    } else if (isInForeground) {
                        shutdownForegroundAndSession()
                        stopSelf()
                    } else {
                        requestQuickSettingsTileRefresh()
                    }
                }
        }
    }

    private fun syncNotificationAndSession(promoteForeground: Boolean) {
        val state = controller.uiState.value
        wakeLockManager.updateForState(state.timerState, state.isAudioPlaying)
        val model = PlaybackDisplayMapper.buildPlaybackModel(
            state = state,
            isDucked = audioFocusController.isDucked,
            hasPausedSession = pausedSessionRetained,
        )
        mediaSession.isActive = model.isForegroundRequired || pausedSessionRetained || audioFocusController.playbackDelayed
        updateMediaSession(model)
        val notification = buildNotification(model)
        if (promoteForeground) {
            promoteToForeground(notification)
        } else {
            if (isInForeground) {
                stopForeground(STOP_FOREGROUND_DETACH)
                isInForeground = false
            }
            postNotificationIfPermitted(notification)
        }
        requestQuickSettingsTileRefresh()
    }

    private fun promoteToForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        isInForeground = true
    }

    private fun updateMediaSession(model: PlaybackDisplayModel) {
        val metadataBuilder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, model.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, model.subtitle)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, getString(R.string.app_name))
        if (model.durationMs > 0L) {
            metadataBuilder.putLong(MediaMetadata.METADATA_KEY_DURATION, model.durationMs)
        }
        mediaSession.setMetadata(metadataBuilder.build())

        val speed = if (model.playbackStateCode == PlaybackState.STATE_PLAYING) 1.0f else 0.0f
        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP

        val playbackState = PlaybackState.Builder()
            .setActions(actions)
            .setState(model.playbackStateCode, model.positionMs, speed)
            .build()
        mediaSession.setPlaybackState(playbackState)
    }

    private fun buildNotification(model: PlaybackDisplayModel): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            REQ_CONTENT,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val primaryAction = if (model.primaryActionIsPause) {
            val pausePi = PendingIntent.getService(
                this,
                REQ_PAUSE,
                Intent(this, AmbientPlaybackService::class.java).setAction(ACTION_PAUSE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_media_pause),
                getString(R.string.notification_action_pause),
                pausePi,
            ).build()
        } else {
            val resumePi = PendingIntent.getForegroundService(
                this,
                REQ_RESUME,
                Intent(this, AmbientPlaybackService::class.java).setAction(ACTION_RESUME),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_media_play),
                getString(R.string.notification_action_resume),
                resumePi,
            ).build()
        }

        val stopPi = PendingIntent.getService(
            this,
            REQ_STOP,
            Intent(this, AmbientPlaybackService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_media_stop),
            getString(R.string.notification_action_stop),
            stopPi,
        ).build()

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_focussound)
            .setContentTitle(model.title)
            .setContentText(model.subtitle)
            .setContentIntent(contentIntent)
            .setOngoing(model.isForegroundRequired)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .addAction(primaryAction)
            .addAction(stopAction)
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1),
            )
            .build()
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun postNotificationIfPermitted(notification: Notification) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationManager.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun registerBecomingNoisyReceiver() {
        if (noisyReceiverRegistered) return
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        ContextCompat.registerReceiver(
            this,
            becomingNoisyReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        noisyReceiverRegistered = true
    }

    private fun unregisterBecomingNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        runCatching { unregisterReceiver(becomingNoisyReceiver) }
        noisyReceiverRegistered = false
    }

    private fun requestQuickSettingsTileRefresh() {
        runCatching {
            TileService.requestListeningState(
                this,
                ComponentName(this, FocusSoundTileService::class.java),
            )
        }
    }

    private data class ObservedServiceState(
        val display: PlaybackDisplayModel,
        val timerPhase: TimerPhase,
        val timerStatus: TimerStatus,
        val remainingSeconds: Int,
        val sleepFadeOutSeconds: Int,
        val isAudioPlaying: Boolean,
    )

    companion object {
        const val CHANNEL_ID = "focussound_playback"
        const val NOTIFICATION_ID = 1001
        private const val MEDIA_SESSION_TAG = "FocusSoundMediaSession"
        private const val DEFAULT_FADE_IN_SECONDS = 0.5f

        const val ACTION_PLAY = "io.focussound.app.action.PLAY"
        const val ACTION_RESUME = "io.focussound.app.action.RESUME"
        const val ACTION_PAUSE = "io.focussound.app.action.PAUSE"
        const val ACTION_PAUSE_AUDIO_ONLY = "io.focussound.app.action.PAUSE_AUDIO_ONLY"
        const val ACTION_STOP = "io.focussound.app.action.STOP"
        const val ACTION_SYNC_FOREGROUND = "io.focussound.app.action.SYNC_FOREGROUND"
        const val ACTION_TILE_TOGGLE_OFF = "io.focussound.app.action.TILE_TOGGLE_OFF"
        const val ACTION_SLEEP_COMPLETED = "io.focussound.app.action.SLEEP_COMPLETED"
        const val EXTRA_FADE_IN_SECONDS = "extra_fade_in_seconds"

        private const val REQ_CONTENT = 10
        private const val REQ_PAUSE = 11
        private const val REQ_RESUME = 12
        private const val REQ_STOP = 13

        fun startPlayback(context: Context, fadeInSeconds: Float = DEFAULT_FADE_IN_SECONDS) {
            val intent = Intent(context, AmbientPlaybackService::class.java).apply {
                action = ACTION_PLAY
                putExtra(EXTRA_FADE_IN_SECONDS, fadeInSeconds)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun syncForeground(context: Context) {
            val intent = Intent(context, AmbientPlaybackService::class.java).apply {
                action = ACTION_SYNC_FOREGROUND
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun pauseAudioOnly(context: Context) {
            val intent = Intent(context, AmbientPlaybackService::class.java).apply {
                action = ACTION_PAUSE_AUDIO_ONLY
            }
            runCatching { context.startService(intent) }
                .onFailure { FocusSoundRuntime.get(context).controller.pauseAudioOnly() }
        }

        fun stopPlayback(context: Context) {
            val intent = Intent(context, AmbientPlaybackService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
                .onFailure { FocusSoundRuntime.get(context).controller.stopPlaybackAndTimer() }
        }

        fun notifySleepCompleted(context: Context) {
            val intent = Intent(context, AmbientPlaybackService::class.java).apply {
                action = ACTION_SLEEP_COMPLETED
            }
            runCatching { context.startService(intent) }
        }

        fun requestTogglePlaybackFromTile(context: Context) {
            val controller = FocusSoundRuntime.get(context).controller
            if (controller.uiState.value.isAudioPlaying) {
                val intent = Intent(context, AmbientPlaybackService::class.java).apply {
                    action = ACTION_TILE_TOGGLE_OFF
                }
                runCatching { context.startService(intent) }
                    .onFailure { controller.pausePlaybackAndTimer() }
            } else {
                startPlayback(context, fadeInSeconds = 0.5f)
            }
        }
    }
}
