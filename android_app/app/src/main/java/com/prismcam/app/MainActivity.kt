package com.prismcam.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.prismcam.app.model.AppTab
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.service.PrismCamService
import com.prismcam.app.ui.components.BentoCard
import com.prismcam.app.ui.components.FloatingNavDock
import com.prismcam.app.ui.screens.HubScreen
import com.prismcam.app.ui.screens.SettingsScreen
import com.prismcam.app.ui.screens.ViewfinderScreen
import com.prismcam.app.ui.theme.LocalPrismColors
import com.prismcam.app.ui.theme.PrismCamTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private var boundService by mutableStateOf<PrismCamService?>(null)
    private var isBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            boundService = (service as? PrismCamService.LocalBinder)?.getService()
            isBound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundService = null
            isBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val serviceIntent = Intent(this, PrismCamService::class.java)
        startService(serviceIntent)
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE)

        setContent {
            val fallbackConfig = remember { MutableStateFlow(StreamConfig()) }
            val configFlow = remember(boundService) { boundService?.config ?: fallbackConfig }
            val config by configFlow.collectAsState()

            LaunchedEffect(config.landscapeLock) {
                requestedOrientation = if (config.landscapeLock) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
            }

            PrismCamTheme(themeId = config.theme) {
                PrismCamRoot(
                    service = boundService,
                    onKeepScreenAwake = { awake ->
                        if (awake) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }
                )
            }
        }
    }

    override fun onDestroy() {
        if (isBound) {
            try {
                unbindService(serviceConnection)
            } catch (_: Exception) {
            }
            isBound = false
        }
        super.onDestroy()
    }
}

@Composable
private fun PrismCamRoot(
    service: PrismCamService?,
    onKeepScreenAwake: (Boolean) -> Unit
) {
    val palette = LocalPrismColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var selectedTab by remember { mutableStateOf(AppTab.HUB) }
    var activePreviewView by remember { mutableStateOf<PreviewView?>(null) }
    var previousStreamingState by remember { mutableStateOf(false) }

    val requiredPermissions = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasCameraPermission = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(requiredPermissions)
        }
    }

    val fallbackConfig = remember { MutableStateFlow(StreamConfig()) }
    val fallbackTelemetry = remember { MutableStateFlow(StreamTelemetry()) }
    val configFlow = remember(service) { service?.config ?: fallbackConfig }
    val telemetryFlow = remember(service) { service?.telemetry ?: fallbackTelemetry }
    val config by configFlow.collectAsState()
    val telemetry by telemetryFlow.collectAsState()

    LaunchedEffect(telemetry.isStreaming) {
        if (telemetry.isStreaming && !previousStreamingState) {
            selectedTab = AppTab.CAMERA
        } else if (!telemetry.isStreaming && previousStreamingState) {
            service?.updateConfig { it.copy(oledSaverEnabled = false) }
            selectedTab = AppTab.HUB
        }
        previousStreamingState = telemetry.isStreaming
    }

    LaunchedEffect(service, selectedTab, activePreviewView) {
        val svc = service ?: return@LaunchedEffect
        if (selectedTab == AppTab.CAMERA) {
            activePreviewView?.let { svc.attachPreviewView(it, forceRefreshSurface = true) }
        }
    }

    LaunchedEffect(telemetry.isStreaming, telemetry.isTestCameraActive, config.oledSaverEnabled) {
        onKeepScreenAwake(telemetry.isStreaming || telemetry.isTestCameraActive || config.oledSaverEnabled)
    }

    DisposableEffect(Unit) {
        onDispose { onKeepScreenAwake(false) }
    }

    Box(modifier = Modifier.fillMaxSize().background(palette.bg)) {
        if (!hasCameraPermission) {
            PermissionRequiredCard { permissionLauncher.launch(requiredPermissions) }
            return@Box
        }

        Crossfade(targetState = selectedTab, label = "tabCrossfade", modifier = Modifier.fillMaxSize()) { tab ->
            when (tab) {
                AppTab.HUB -> HubScreen(
                    config = config,
                    telemetry = telemetry,
                    onConnectionModeChanged = { mode -> service?.updateConfig { it.copy(connectionMode = mode) } },
                    onToggleMicMute = { service?.updateConfig { it.copy(micMuted = !it.micMuted) } },
                    onRefreshIp = { service?.refreshNetworkIp() },
                    onTestCamera = {
                        service?.startTestCamera()
                        selectedTab = AppTab.CAMERA
                    }
                )

                AppTab.CAMERA -> ViewfinderScreen(
                    config = config,
                    telemetry = telemetry,
                    onAttachPreview = { pv ->
                        activePreviewView = pv
                        service?.attachPreviewView(pv, forceRefreshSurface = true)
                    },
                    onDetachPreview = { pv ->
                        if (activePreviewView === pv) activePreviewView = null
                        service?.detachPreviewView(pv)
                    },
                    onLifecycleResume = { pv ->
                        if (pv != null) activePreviewView = pv
                        service?.onUiResume(pv ?: activePreviewView)
                    },
                    onLifecycleStop = { service?.onUiStop() },
                    onBackToHub = {
                        service?.updateConfig { it.copy(oledSaverEnabled = false) }
                        if (!telemetry.isStreaming) service?.stopTestCamera()
                        selectedTab = AppTab.HUB
                    },
                    onTapToFocus = { x, y, lock -> service?.tapToFocus(x, y, lock) },
                    onZoomChange = { ratio -> service?.setZoomRatio(ratio) },
                    onToggleTorch = { service?.updateConfig { it.copy(torchEnabled = !it.torchEnabled) } },
                    onFlipCamera = {
                        service?.updateConfig { it.copy(useFrontCamera = !it.useFrontCamera, torchEnabled = false, focusLocked = false) }
                    },
                    onToggleGrid = { service?.updateConfig { it.copy(gridEnabled = !it.gridEnabled) } },
                    onToggleMirror = { service?.updateConfig { it.copy(mirrorEnabled = !it.mirrorEnabled) } },
                    onToggleOledSaver = { service?.updateConfig { it.copy(oledSaverEnabled = !it.oledSaverEnabled) } },
                    onExposureChange = { ev -> service?.updateConfig { it.copy(exposureEv = ev) } },
                    onFocusModeChange = { mode -> service?.updateConfig { it.copy(focusMode = mode) } },
                    onManualFocusChange = { dist -> service?.updateConfig { it.copy(manualFocusNormalized = dist) } }
                )

                AppTab.SETTINGS -> SettingsScreen(
                    config = config,
                    telemetry = telemetry,
                    onUpdateConfig = { transform -> service?.updateConfig(transform) }
                )
            }
        }

        AnimatedVisibility(
            visible = selectedTab != AppTab.CAMERA,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
        ) {
            FloatingNavDock(
                selectedTab = selectedTab,
                onTabSelected = { target ->
                    if (selectedTab == AppTab.CAMERA && !telemetry.isStreaming) service?.stopTestCamera()
                    selectedTab = target
                }
            )
        }
    }
}

@Composable
private fun PermissionRequiredCard(onRequestPermissions: () -> Unit) {
    val palette = LocalPrismColors.current
    Box(
        modifier = Modifier.fillMaxSize().background(palette.bg).padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(24.dp)) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier.size(64.dp).clip(RoundedCornerShape(20.dp)).background(palette.accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Videocam, contentDescription = null, tint = palette.accentText, modifier = Modifier.size(34.dp))
                }
                Text("PrismCam Permissions", style = MaterialTheme.typography.headlineSmall, color = palette.textPrimary)
                Text(
                    "Camera and Microphone access are required when your PC connects to PrismCam.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.accent)
                        .clickable(onClick = onRequestPermissions),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "Grant Access",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = palette.accentText
                    )
                }
            }
        }
    }
}
