package com.prismcam.app

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.TextureView
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.prismcam.app.model.AppTab
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamSource
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.service.PrismCamService
import com.prismcam.app.ui.components.AmbientGlassBackdrop
import com.prismcam.app.ui.components.BentoCard
import com.prismcam.app.ui.components.FloatingNavDock
import com.prismcam.app.ui.screens.HubScreen
import com.prismcam.app.ui.screens.SettingsScreen
import com.prismcam.app.ui.screens.ViewfinderScreen
import com.prismcam.app.ui.theme.LocalPrismColors
import com.prismcam.app.ui.theme.PrismCamTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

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
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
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
            try { unbindService(serviceConnection) } catch (_: Exception) {}
            isBound = false
        }
        super.onDestroy()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PrismCamRoot(
    service: PrismCamService?,
    onKeepScreenAwake: (Boolean) -> Unit
) {
    val palette = LocalPrismColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
    var showViewfinder by remember { mutableStateOf(false) }
    var activePreviewView by remember { mutableStateOf<TextureView?>(null) }
    var previousStreamingState by remember { mutableStateOf(false) }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }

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

    val screenCaptureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            service?.startScreenShareWithProjection(result.resultCode, data)
            showViewfinder = false
            Toast.makeText(context, "Screen Share ready on DroidCam port", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "Screen Share permission cancelled", Toast.LENGTH_SHORT).show()
        }
    }

    fun requestSourceSwitch(target: StreamSource) {
        if (target == StreamSource.SCREEN) {
            if (service?.hasScreenProjectionConsent() == true) {
                service.updateConfig { it.copy(source = StreamSource.SCREEN, hdrEnabled = false) }
            } else {
                val mp = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                if (mp != null) {
                    screenCaptureLauncher.launch(mp.createScreenCaptureIntent())
                } else {
                    Toast.makeText(context, "MediaProjection unavailable on this device", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            service?.switchToCameraSource()
        }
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

    BackHandler {
        when {
            showViewfinder -> {
                service?.updateConfig { it.copy(oledSaverEnabled = false) }
                if (!telemetry.isStreaming) service?.stopTestCamera()
                showViewfinder = false
            }
            pagerState.currentPage != 0 -> {
                scope.launch { pagerState.animateScrollToPage(0) }
            }
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs < 2000L) {
                    val act = context as? Activity
                    if (telemetry.isStreaming || telemetry.isScreenSharing) {
                        act?.moveTaskToBack(true)
                    } else {
                        act?.finish()
                    }
                } else {
                    lastBackPressMs = now
                    val msg = if (telemetry.isStreaming || telemetry.isScreenSharing) {
                        "Press back again to run in background"
                    } else {
                        "Press back again to exit"
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    LaunchedEffect(telemetry.isStreaming, config.source) {
        if (telemetry.isStreaming && !previousStreamingState && config.source == StreamSource.CAMERA) {
            showViewfinder = true
        } else if (!telemetry.isStreaming && previousStreamingState) {
            service?.updateConfig { it.copy(oledSaverEnabled = false) }
            showViewfinder = false
        }
        previousStreamingState = telemetry.isStreaming
    }

    LaunchedEffect(service, showViewfinder, activePreviewView) {
        val svc = service ?: return@LaunchedEffect
        if (showViewfinder && config.source == StreamSource.CAMERA) {
            activePreviewView?.let { svc.attachPreviewView(it) }
        }
    }

    LaunchedEffect(telemetry.isStreaming, telemetry.isTestCameraActive, telemetry.isScreenSharing, config.oledSaverEnabled) {
        onKeepScreenAwake(telemetry.isStreaming || telemetry.isTestCameraActive || telemetry.isScreenSharing || config.oledSaverEnabled)
    }

    DisposableEffect(Unit) {
        onDispose { onKeepScreenAwake(false) }
    }

    Box(modifier = Modifier.fillMaxSize().background(palette.bg)) {
        if (!hasCameraPermission && config.source == StreamSource.CAMERA) {
            PermissionRequiredCard { permissionLauncher.launch(requiredPermissions) }
            return@Box
        }

        AmbientGlassBackdrop(modifier = Modifier.fillMaxSize()) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                if (page == 0) {
                    HubScreen(
                        config = config,
                        telemetry = telemetry,
                        onConnectionModeChanged = { mode -> service?.updateConfig { it.copy(connectionMode = mode) } },
                        onSourceChanged = { src -> requestSourceSwitch(src) },
                        onPortChanged = { newPort -> service?.updatePort(newPort) ?: false },
                        onToggleMicMute = { service?.updateConfig { it.copy(micMuted = !it.micMuted) } },
                        onRefreshIp = { service?.refreshNetworkIp() },
                        onTestCamera = {
                            if (config.source == StreamSource.SCREEN) {
                                requestSourceSwitch(StreamSource.SCREEN)
                            } else {
                                service?.startTestCamera()
                                showViewfinder = true
                            }
                        },
                        onStopScreenShare = { service?.switchToCameraSource() }
                    )
                } else {
                    SettingsScreen(
                        config = config,
                        telemetry = telemetry,
                        onSourceChanged = { src -> requestSourceSwitch(src) },
                        onWebControlChanged = { en, p -> service?.updateWebControl(en, p) ?: false },
                        onUpdateConfig = { transform -> service?.updateConfig(transform) }
                    )
                }
            }

            AnimatedVisibility(
                visible = !showViewfinder,
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .displayCutoutPadding()
                    .padding(bottom = 16.dp)
            ) {
                val activeTab = if (pagerState.currentPage == 0) AppTab.HUB else AppTab.SETTINGS
                FloatingNavDock(
                    selectedTab = activeTab,
                    onTabSelected = { target ->
                        val pageIdx = if (target == AppTab.HUB) 0 else 1
                        scope.launch { pagerState.animateScrollToPage(pageIdx) }
                    }
                )
            }
        }

        AnimatedVisibility(
            visible = showViewfinder,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            ViewfinderScreen(
                config = config,
                telemetry = telemetry,
                onAttachPreview = { tv ->
                    activePreviewView = tv
                    service?.attachPreviewView(tv)
                },
                onDetachPreview = { tv ->
                    if (activePreviewView === tv) activePreviewView = null
                    service?.detachPreviewView(tv)
                },
                onSurfaceAvailable = { tv, st, w, h ->
                    activePreviewView = tv
                    service?.onPreviewSurfaceAvailable(tv, st, w, h)
                },
                onSurfaceSizeChanged = { tv, w, h ->
                    service?.onPreviewSurfaceSizeChanged(tv, w, h)
                },
                onSurfaceDestroyed = { st ->
                    service?.onPreviewSurfaceDestroyed(st)
                },
                onLifecycleResume = { tv ->
                    if (tv != null) activePreviewView = tv
                    service?.onUiResume(tv ?: activePreviewView)
                },
                onLifecycleStop = { service?.onUiStop() },
                onBackToHub = {
                    service?.updateConfig { it.copy(oledSaverEnabled = false) }
                    if (!telemetry.isStreaming) service?.stopTestCamera()
                    showViewfinder = false
                },
                onTapToFocus = { x, y, lock -> service?.tapToFocus(x, y, lock) },
                onZoomChange = { ratio -> service?.setZoomRatio(ratio) },
                onToggleTorch = { service?.updateConfig { it.copy(torchEnabled = !it.torchEnabled) } },
                onFlipCamera = {
                    service?.updateConfig {
                        val nextFront = !it.useFrontCamera
                        val lensId = telemetry.availableLenses.firstOrNull { l -> l.facing == if (nextFront) "front" else "back" }?.id
                            ?: if (nextFront) "front" else "back"
                        it.copy(useFrontCamera = nextFront, selectedCameraId = lensId, torchEnabled = false, focusLocked = false)
                    }
                },
                onToggleGrid = { service?.updateConfig { it.copy(gridEnabled = !it.gridEnabled) } },
                onToggleMirror = { service?.updateConfig { it.copy(mirrorEnabled = !it.mirrorEnabled) } },
                onToggleOledSaver = { service?.updateConfig { it.copy(oledSaverEnabled = !it.oledSaverEnabled) } },
                onExposureChange = { ev -> service?.updateConfig { it.copy(exposureEv = ev) } },
                onFocusModeChange = { mode -> service?.updateConfig { it.copy(focusMode = mode) } },
                onManualFocusChange = { dist -> service?.updateConfig { it.copy(manualFocusNormalized = dist) } }
            )
        }
    }
}

@Composable
private fun PermissionRequiredCard(onRequestPermissions: () -> Unit) {
    val palette = LocalPrismColors.current
    AmbientGlassBackdrop {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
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
}
