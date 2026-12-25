package com.prismcam.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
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
import kotlinx.coroutines.flow.MutableStateFlow
import com.prismcam.app.model.AppTab
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.service.PrismCamService
import com.prismcam.app.ui.components.BentoCard
import com.prismcam.app.ui.components.FloatingNavDock
import com.prismcam.app.ui.components.ProControlsSheet
import com.prismcam.app.ui.screens.HubScreen
import com.prismcam.app.ui.screens.SettingsScreen
import com.prismcam.app.ui.screens.ViewfinderScreen
import com.prismcam.app.ui.theme.LimeAccent
import com.prismcam.app.ui.theme.ObsidianBg
import com.prismcam.app.ui.theme.PrismCamTheme
import com.prismcam.app.ui.theme.TextSecondary

class MainActivity : ComponentActivity() {

    private var boundService by mutableStateOf<PrismCamService?>(null)
    private var isBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val localBinder = service as? PrismCamService.LocalBinder
            boundService = localBinder?.getService()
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
            PrismCamTheme {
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
                // Ignored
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
    val context = androidx.compose.ui.platform.LocalContext.current
    var selectedTab by remember { mutableStateOf(AppTab.CAMERA) }
    var showProSheet by remember { mutableStateOf(false) }
    var activePreviewView by remember { mutableStateOf<PreviewView?>(null) }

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
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasCameraPermission = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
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

    // Ensure camera binds the instant service connects or camera permission is granted
    LaunchedEffect(service, hasCameraPermission, activePreviewView) {
        val svc = service ?: return@LaunchedEffect
        if (!hasCameraPermission) return@LaunchedEffect
        activePreviewView?.let { pv ->
            svc.ensureCameraBound(pv)
        }
    }

    LaunchedEffect(telemetry.isStreaming, config.oledSaverEnabled) {
        onKeepScreenAwake(telemetry.isStreaming || config.oledSaverEnabled)
    }

    DisposableEffect(Unit) {
        onDispose { onKeepScreenAwake(false) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
    ) {
        if (!hasCameraPermission) {
            PermissionRequiredCard(
                onRequestPermissions = { permissionLauncher.launch(requiredPermissions) }
            )
            return@Box
        }

        Crossfade(
            targetState = selectedTab,
            label = "tabCrossfade",
            modifier = Modifier.fillMaxSize()
        ) { tab ->
            when (tab) {
                AppTab.CAMERA -> {
                    ViewfinderScreen(
                        config = config,
                        telemetry = telemetry,
                        onAttachPreview = { pv ->
                            activePreviewView = pv
                            service?.ensureCameraBound(pv)
                        },
                        onDetachPreview = { pv ->
                            if (activePreviewView === pv) {
                                activePreviewView = null
                            }
                            service?.detachPreviewView(pv)
                        },
                        onLifecycleResume = { pv ->
                            if (pv != null) {
                                activePreviewView = pv
                            }
                            service?.onUiResume(pv ?: activePreviewView)
                        },
                        onLifecyclePause = { service?.onUiPause() },
                        onLifecycleStop = { service?.onUiStop() },
                        onTapToFocus = { x, y -> service?.tapToFocus(x, y) },
                        onToggleStream = { service?.toggleStreaming() },
                        onToggleTorch = {
                            service?.updateConfig { it.copy(torchEnabled = !it.torchEnabled) }
                        },
                        onFlipCamera = {
                            service?.updateConfig {
                                it.copy(
                                    useFrontCamera = !it.useFrontCamera,
                                    torchEnabled = false,
                                    focusLocked = false
                                )
                            }
                        },
                        onToggleGrid = {
                            service?.updateConfig { it.copy(gridEnabled = !it.gridEnabled) }
                        },
                        onToggleMirror = {
                            service?.updateConfig { it.copy(mirrorEnabled = !it.mirrorEnabled) }
                        },
                        onToggleOledSaver = {
                            service?.updateConfig { it.copy(oledSaverEnabled = !it.oledSaverEnabled) }
                        },
                        onExposureChange = { ev ->
                            service?.updateConfig { it.copy(exposureEv = ev) }
                        },
                        onOpenHub = { selectedTab = AppTab.HUB },
                        onOpenProControls = { showProSheet = true }
                    )
                }

                AppTab.HUB -> {
                    HubScreen(
                        config = config,
                        telemetry = telemetry,
                        onAttachPreview = { pv ->
                            activePreviewView = pv
                            service?.ensureCameraBound(pv)
                        },
                        onDetachPreview = { pv ->
                            if (activePreviewView === pv) {
                                activePreviewView = null
                            }
                            service?.detachPreviewView(pv)
                        },
                        onLifecycleResume = { pv ->
                            if (pv != null) {
                                activePreviewView = pv
                            }
                            service?.onUiResume(pv ?: activePreviewView)
                        },
                        onConnectionModeChanged = { mode ->
                            service?.updateConfig { it.copy(connectionMode = mode) }
                        },
                        onToggleMicMute = {
                            service?.updateConfig { it.copy(micMuted = !it.micMuted) }
                        },
                        onRefreshIp = { service?.refreshNetworkIp() },
                        onOpenFullCamera = { selectedTab = AppTab.CAMERA }
                    )
                }

                AppTab.SETTINGS -> {
                    SettingsScreen(
                        config = config,
                        onJpegQualityChanged = { q ->
                            service?.updateConfig { it.copy(jpegQuality = q) }
                        },
                        onResolutionSelected = { res ->
                            service?.updateConfig {
                                it.copy(resolution = res, jpegQuality = res.defaultQuality)
                            }
                        },
                        onAutoHideDockChanged = { hide ->
                            service?.updateConfig { it.copy(autoHideDockOnStream = hide) }
                        },
                        onMirrorChanged = { m ->
                            service?.updateConfig { it.copy(mirrorEnabled = m) }
                        },
                        onGridChanged = { g ->
                            service?.updateConfig { it.copy(gridEnabled = g) }
                        },
                        onOledSaverChanged = { o ->
                            service?.updateConfig { it.copy(oledSaverEnabled = o) }
                        }
                    )
                }
            }
        }

        // Floating Bottom Navigation Dock (auto-hideable in full-screen stream mode)
        val shouldShowDock = !(selectedTab == AppTab.CAMERA &&
            telemetry.isStreaming &&
            config.autoHideDockOnStream) &&
            !config.oledSaverEnabled

        AnimatedVisibility(
            visible = shouldShowDock,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
        ) {
            FloatingNavDock(
                selectedTab = selectedTab,
                onTabSelected = { selectedTab = it }
            )
        }

        // Pro Controls Modal Bottom Sheet
        if (showProSheet) {
            ProControlsSheet(
                config = config,
                telemetry = telemetry,
                onDismiss = { showProSheet = false },
                onResolutionSelected = { res ->
                    service?.updateConfig {
                        it.copy(resolution = res, jpegQuality = res.defaultQuality)
                    }
                },
                onTargetFpsSelected = { fps ->
                    service?.updateConfig { it.copy(targetFps = fps) }
                },
                onWhiteBalanceSelected = { wb ->
                    service?.updateConfig { it.copy(whiteBalance = wb) }
                },
                onFocusLockChanged = { locked ->
                    service?.updateConfig { it.copy(focusLocked = locked) }
                },
                onExposureLockChanged = { locked ->
                    service?.updateConfig { it.copy(exposureLocked = locked) }
                },
                onMicMutedChanged = { muted ->
                    service?.updateConfig { it.copy(micMuted = muted) }
                }
            )
        }
    }
}

@Composable
private fun PermissionRequiredCard(
    onRequestPermissions: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        BentoCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(24.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(LimeAccent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Videocam,
                        contentDescription = null,
                        tint = ObsidianBg,
                        modifier = Modifier.size(34.dp)
                    )
                }
                Text(
                    text = "PrismCam Permissions",
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = "Camera and Microphone access are required to stream low-latency video and live audio telemetry to your PC.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(LimeAccent)
                        .clickable(onClick = onRequestPermissions),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Grant Access",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = ObsidianBg
                    )
                }
            }
        }
    }
}
