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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.prismcam.app.model.PrismThemeId
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamSource
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.service.PrismCamService
import com.prismcam.app.ui.components.AmbientGlassBackdrop
import com.prismcam.app.ui.components.BentoCard
import com.prismcam.app.ui.screens.HubScreen
import com.prismcam.app.ui.screens.SettingsCategory
import com.prismcam.app.ui.screens.SettingsScreen
import com.prismcam.app.ui.screens.ViewfinderScreen
import com.prismcam.app.ui.theme.LocalPrismColors
import com.prismcam.app.ui.theme.PrismCamTheme
import com.prismcam.app.util.ThemePreferences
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
        // Read saved theme synchronously BEFORE setContent {} so Prism Lime never flashes on startup.
        val initialSavedTheme = ThemePreferences.loadTheme(this)

        enableEdgeToEdge()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val serviceIntent = Intent(this, PrismCamService::class.java)
        startService(serviceIntent)
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE)

        setContent {
            var activeTheme by remember { mutableStateOf(initialSavedTheme) }
            val fallbackConfig = remember { MutableStateFlow(StreamConfig(theme = initialSavedTheme)) }
            val configFlow = remember(boundService) { boundService?.config ?: fallbackConfig }
            val config by configFlow.collectAsState()

            LaunchedEffect(boundService, config.theme) {
                if (boundService != null && config.theme != activeTheme) {
                    activeTheme = config.theme
                }
            }

            LaunchedEffect(config.landscapeLock) {
                requestedOrientation = if (config.landscapeLock) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }

            PrismCamTheme(themeId = activeTheme) {
                PrismCamRoot(
                    service = boundService,
                    initialTheme = initialSavedTheme,
                    onThemeSelected = { nextTheme ->
                        ThemePreferences.saveTheme(this@MainActivity, nextTheme)
                        activeTheme = nextTheme
                        boundService?.updateConfig { it.copy(theme = nextTheme) }
                    },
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

@Composable
private fun PrismCamRoot(
    service: PrismCamService?,
    initialTheme: PrismThemeId,
    onThemeSelected: (PrismThemeId) -> Unit,
    onKeepScreenAwake: (Boolean) -> Unit
) {
    val palette = LocalPrismColors.current
    val context = LocalContext.current

    var showSettings by remember { mutableStateOf(false) }
    var settingsCategory by remember { mutableStateOf<SettingsCategory?>(null) }
    var showViewfinder by remember { mutableStateOf(false) }
    var activePreviewView by remember { mutableStateOf<TextureView?>(null) }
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

    val fallbackConfig = remember { MutableStateFlow(StreamConfig(theme = initialTheme)) }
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
            showSettings && settingsCategory != null -> {
                settingsCategory = null
            }
            showSettings -> {
                showSettings = false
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

    // Mutually exclusive top-level routes guarantee ZERO UI bleed-through or ghosting across all 10 themes.
    Box(modifier = Modifier.fillMaxSize().background(palette.bg)) {
        when {
            !hasCameraPermission && config.source == StreamSource.CAMERA -> {
                PermissionRequiredCard { permissionLauncher.launch(requiredPermissions) }
            }
            showViewfinder -> {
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
                    onEndLive = {
                        service?.updateConfig { it.copy(oledSaverEnabled = false) }
                        service?.pauseServer()
                        showViewfinder = false
                        Toast.makeText(context, "Live ended • Server paused", Toast.LENGTH_SHORT).show()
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
            showSettings -> {
                Box(modifier = Modifier.fillMaxSize().background(palette.bg)) {
                    SettingsScreen(
                        config = config,
                        telemetry = telemetry,
                        selectedCategory = settingsCategory,
                        hasScreenProjectionConsent = service?.hasScreenProjectionConsent() == true,
                        onSelectCategory = { settingsCategory = it },
                        onBack = {
                            if (settingsCategory != null) {
                                settingsCategory = null
                            } else {
                                showSettings = false
                            }
                        },
                        onSourceChanged = { src -> requestSourceSwitch(src) },
                        onDroidCamPortChanged = { p -> service?.updatePort(p) ?: false },
                        onMdnsChanged = { enabled -> service?.updateMdnsEnabled(enabled) },
                        onWebControlChanged = { en, p, localOnly ->
                            service?.updateWebControl(en, p, localOnly) ?: false
                        },
                        onRegenerateWebPin = { service?.regenerateWebPin().orEmpty() },
                        onSetCustomWebPin = { pin -> service?.setCustomWebPin(pin) ?: false },
                        onRevokeWebSessions = { service?.revokeWebSessions() },
                        onThemeSelected = onThemeSelected,
                        onResetSettings = {
                            service?.resetSettingsKeepTheme()
                            Toast.makeText(context, "Settings reset • Theme preserved", Toast.LENGTH_SHORT).show()
                        },
                        onUpdateConfig = { transform -> service?.updateConfig(transform) }
                    )
                }
            }
            else -> {
                AmbientGlassBackdrop(modifier = Modifier.fillMaxSize()) {
                    HubScreen(
                        config = config,
                        telemetry = telemetry,
                        onConnectionModeChanged = { mode -> service?.updateConfig { it.copy(connectionMode = mode) } },
                        onSourceChanged = { src -> requestSourceSwitch(src) },
                        onOpenSettings = {
                            settingsCategory = null
                            showSettings = true
                        },
                        onToggleMicMute = { service?.updateConfig { it.copy(micMuted = !it.micMuted) } },
                        onOpenViewfinder = {
                            if (config.source == StreamSource.SCREEN) {
                                requestSourceSwitch(StreamSource.SCREEN)
                            } else {
                                if (!telemetry.isStreaming) {
                                    service?.startTestCamera()
                                }
                                showViewfinder = true
                            }
                        },
                        onEndLive = {
                            service?.pauseServer()
                            Toast.makeText(context, "Live ended • Server paused", Toast.LENGTH_SHORT).show()
                        },
                        onResumeServer = {
                            service?.resumeServer()
                            Toast.makeText(context, "Server ready • Listening for PC", Toast.LENGTH_SHORT).show()
                        },
                        onStopScreenShare = {
                            service?.pauseServer()
                            service?.switchToCameraSource()
                        }
                    )
                }
            }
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
