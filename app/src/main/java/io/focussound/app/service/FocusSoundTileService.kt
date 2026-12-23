package io.focussound.app.service

import android.os.Build
import android.service.quicksettings.TileService
import io.focussound.app.FocusSoundRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Quick Settings tile allowing one-tap ambient soundscape toggle directly from the Android
 * notification shade, synchronized with [AmbientPlaybackService] and [FocusSoundRuntime].
 */
class FocusSoundTileService : TileService() {

    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectorJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        val controller = FocusSoundRuntime.get(applicationContext).controller
        applyTileModel(PlaybackDisplayMapper.buildQuickSettingsTileModel(controller.uiState.value))

        collectorJob?.cancel()
        collectorJob = tileScope.launch {
            controller.uiState
                .map { PlaybackDisplayMapper.buildQuickSettingsTileModel(it) }
                .distinctUntilChanged()
                .collect { model ->
                    applyTileModel(model)
                }
        }
    }

    override fun onStopListening() {
        collectorJob?.cancel()
        collectorJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        AmbientPlaybackService.requestTogglePlaybackFromTile(this)
        val controller = FocusSoundRuntime.get(applicationContext).controller
        applyTileModel(PlaybackDisplayMapper.buildQuickSettingsTileModel(controller.uiState.value))
    }

    override fun onDestroy() {
        collectorJob?.cancel()
        tileScope.cancel()
        super.onDestroy()
    }

    private fun applyTileModel(model: QuickSettingsTileModel) {
        val tile = qsTile ?: return
        tile.state = model.tileState
        tile.label = model.label
        tile.contentDescription = model.contentDescription
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = model.subtitle
        }
        tile.updateTile()
    }
}
