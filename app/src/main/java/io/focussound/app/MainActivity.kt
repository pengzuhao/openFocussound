package io.focussound.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.focussound.app.ui.screens.FocusScreen
import io.focussound.app.ui.screens.MixerScreen
import io.focussound.app.ui.screens.SleepScreen
import io.focussound.app.ui.screens.StatsScreen
import io.focussound.app.ui.theme.FocusSoundTheme

private enum class FocusTab(val label: String, val icon: ImageVector) {
    FOCUS("Focus", Icons.Default.Timer),
    MIXER("Mixer", Icons.Default.Tune),
    SLEEP("Sleep", Icons.Default.Bedtime),
    STATS("Stats", Icons.Default.BarChart),
}

class MainActivity : ComponentActivity() {
    private val viewModel: FocusSoundViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermissionIfNeeded()
        setContent {
            FocusSoundTheme {
                FocusSoundApp(viewModel = viewModel)
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun FocusSoundApp(viewModel: FocusSoundViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val controller = viewModel.controller
    var currentTab by rememberSaveable { mutableStateOf(FocusTab.FOCUS) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.lastBannerMessage) {
        val msg = state.lastBannerMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            controller.clearBanner()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                FocusTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (currentTab) {
                FocusTab.FOCUS -> FocusScreen(
                    state = state,
                    onStartPause = controller::startOrPauseTimer,
                    onSkip = controller::skipTimerPhase,
                    onReset = controller::resetTimer,
                    onToggleAudio = controller::toggleAudioPlayback,
                    onSelectCyclePreset = { w, s, l -> controller.updatePomodoroConfig(w, s, l) },
                    onSelectSoundPreset = controller::selectPreset,
                )
                FocusTab.MIXER -> MixerScreen(
                    state = state,
                    onToggleAudio = controller::toggleAudioPlayback,
                    onSelectPreset = controller::selectPreset,
                    onDeletePreset = controller::deleteCustomPreset,
                    onSavePreset = controller::saveCurrentMixAsPreset,
                    onSetMasterVolume = controller::setMasterVolume,
                    onSetTrackVolume = controller::setTrackVolume,
                    onToggleTrackMute = controller::toggleTrackMute,
                    onSelectBinauralProfile = controller::setBinauralProfile,
                )
                FocusTab.SLEEP -> SleepScreen(
                    state = state,
                    onUpdateSleepConfig = controller::updateSleepConfig,
                    onStartSleep = controller::startSleepTimer,
                    onStopSleep = controller::stopSleepTimer,
                )
                FocusTab.STATS -> StatsScreen(state = state)
            }
        }
    }
}
