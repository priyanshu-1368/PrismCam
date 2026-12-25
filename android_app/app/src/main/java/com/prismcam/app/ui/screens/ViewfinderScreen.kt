package com.prismcam.app.ui.screens

import android.view.ViewGroup
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Exposure
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.GridOff
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.prismcam.app.model.FocusMode
import com.prismcam.app.model.FocusReticleState
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.ui.components.ExposureSlider
import com.prismcam.app.ui.components.GlassPill
import com.prismcam.app.ui.theme.GlassBorder
import com.prismcam.app.ui.theme.GlassOverlay
import com.prismcam.app.ui.theme.LocalPrismColors
import com.prismcam.app.ui.theme.tabular
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
fun ViewfinderScreen(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onAttachPreview: (PreviewView) -> Unit,
    onDetachPreview: (PreviewView) -> Unit,
    onLifecycleResume: (PreviewView?) -> Unit,
    onLifecycleStop: () -> Unit,
    onBackToHub: () -> Unit,
    onTapToFocus: (Float, Float, Boolean) -> Unit,
    onZoomChange: (Float) -> Unit,
    onToggleTorch: () -> Unit,
    onFlipCamera: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleMirror: () -> Unit,
    onToggleOledSaver: () -> Unit,
    onExposureChange: (Float) -> Unit,
    onFocusModeChange: (FocusMode) -> Unit,
    onManualFocusChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPrismColors.current
    var containerSize by remember { mutableStateOf(IntSize(1, 1)) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var controlsVisible by remember { mutableStateOf(telemetry.isTestCameraActive) }
    var evExpanded by remember { mutableStateOf(false) }
    var focusExpanded by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var focusReticle by remember { mutableStateOf(FocusReticleState()) }
    var liveZoom by remember(config.zoomRatio) { mutableFloatStateOf(config.zoomRatio) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Auto-hide controls after 3.5s of inactivity
    LaunchedEffect(controlsVisible, interactionTick, config.oledSaverEnabled) {
        if (controlsVisible && !config.oledSaverEnabled) {
            delay(3500L)
            controlsVisible = false
            evExpanded = false
            focusExpanded = false
        }
    }

    LaunchedEffect(focusReticle.timestamp) {
        if (focusReticle.visible) {
            delay(1500L)
            focusReticle = focusReticle.copy(visible = false)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> onLifecycleResume(previewViewRef)
                Lifecycle.Event.ON_STOP -> onLifecycleStop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            previewViewRef?.let { onDetachPreview(it) }
        }
    }

    fun registerInteraction() {
        interactionTick++
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { containerSize = it }
    ) {
        // 1. Stable CameraX Preview + Pinch-to-Zoom + Tap/Long-Press Focus
        StableCameraPreview(
            mirrorEnabled = config.mirrorEnabled,
            pinchEnabled = config.pinchToZoomEnabled,
            minZoom = telemetry.minZoomRatio,
            maxZoom = telemetry.maxZoomRatio,
            currentZoom = liveZoom,
            onPreviewCreated = { pv ->
                previewViewRef = pv
                onAttachPreview(pv)
            },
            onPinchZoom = { newZoom ->
                liveZoom = newZoom
                onZoomChange(newZoom)
                registerInteraction()
            },
            onSingleTap = { offset ->
                if (config.oledSaverEnabled) return@StableCameraPreview
                val w = containerSize.width.coerceAtLeast(1).toFloat()
                val h = containerSize.height.coerceAtLeast(1).toFloat()
                if (controlsVisible) {
                    controlsVisible = false
                    evExpanded = false
                    focusExpanded = false
                } else {
                    controlsVisible = true
                    registerInteraction()
                    if (config.focusMode == FocusMode.TAP_LOCK) {
                        focusReticle = FocusReticleState(offset.x, offset.y, true, false, System.currentTimeMillis())
                        onTapToFocus(offset.x / w, offset.y / h, false)
                    }
                }
            },
            onLongPress = { offset ->
                if (config.oledSaverEnabled || config.focusMode == FocusMode.MANUAL) return@StableCameraPreview
                val w = containerSize.width.coerceAtLeast(1).toFloat()
                val h = containerSize.height.coerceAtLeast(1).toFloat()
                focusReticle = FocusReticleState(offset.x, offset.y, true, true, System.currentTimeMillis())
                onTapToFocus(offset.x / w, offset.y / h, true)
                controlsVisible = true
                registerInteraction()
            },
            modifier = Modifier.fillMaxSize()
        )

        if (config.gridEnabled && !config.oledSaverEnabled) {
            RuleOfThirdsGrid(modifier = Modifier.fillMaxSize())
        }

        // Animated tap / lock focus reticle
        val density = LocalDensity.current
        AnimatedVisibility(
            visible = focusReticle.visible && !config.oledSaverEnabled,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(240)),
            modifier = Modifier.offset {
                val halfPx = with(density) { 36.dp.roundToPx() }
                IntOffset((focusReticle.x - halfPx).roundToInt(), (focusReticle.y - halfPx).roundToInt())
            }
        ) {
            FocusBracketReticle(color = if (focusReticle.locked) palette.accent else Color.White)
        }

        // Tiny subtle 18% opacity live corner dot when HUD hidden
        if (!controlsVisible && !config.oledSaverEnabled) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 14.dp, end = 16.dp)
                    .size(8.dp)
                    .alpha(0.2f)
                    .clip(CircleShape)
                    .background(if (telemetry.isStreaming) palette.liveRed else palette.accent)
            )
        }

        // YouTube-style auto-hide HUD overlay
        AnimatedVisibility(
            visible = controlsVisible && !config.oledSaverEnabled,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(220)),
            modifier = Modifier.fillMaxSize()
        ) {
            ViewfinderHudOverlay(
                config = config,
                telemetry = telemetry,
                liveZoom = liveZoom,
                evExpanded = evExpanded,
                focusExpanded = focusExpanded,
                onBackToHub = onBackToHub,
                onZoomPreset = { ratio ->
                    liveZoom = ratio
                    onZoomChange(ratio)
                    registerInteraction()
                },
                onToggleTorch = { registerInteraction(); onToggleTorch() },
                onFlipCamera = { registerInteraction(); onFlipCamera() },
                onToggleGrid = { registerInteraction(); onToggleGrid() },
                onToggleMirror = { registerInteraction(); onToggleMirror() },
                onToggleOledSaver = {
                    controlsVisible = false
                    evExpanded = false
                    focusExpanded = false
                    onToggleOledSaver()
                },
                onToggleEv = {
                    registerInteraction()
                    focusExpanded = false
                    evExpanded = !evExpanded
                },
                onToggleFocus = {
                    registerInteraction()
                    evExpanded = false
                    focusExpanded = !focusExpanded
                },
                onExposureChange = { registerInteraction(); onExposureChange(it) },
                onFocusModeChange = { registerInteraction(); onFocusModeChange(it) },
                onManualFocusChange = { registerInteraction(); onManualFocusChange(it) }
            )
        }

        // True #000000 OLED blackout mode (stream continues live)
        AnimatedVisibility(
            visible = config.oledSaverEnabled,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clickable {
                        onToggleOledSaver()
                        controlsVisible = true
                        registerInteraction()
                    }
            )
        }
    }
}

@Composable
private fun StableCameraPreview(
    mirrorEnabled: Boolean,
    pinchEnabled: Boolean,
    minZoom: Float,
    maxZoom: Float,
    currentZoom: Float,
    onPreviewCreated: (PreviewView) -> Unit,
    onPinchZoom: (Float) -> Unit,
    onSingleTap: (Offset) -> Unit,
    onLongPress: (Offset) -> Unit,
    modifier: Modifier = Modifier
) {
    AndroidView(
        factory = { ctx ->
            PreviewView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
                onPreviewCreated(this)
            }
        },
        update = { pv ->
            pv.scaleX = if (mirrorEnabled) -1f else 1f
        },
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = onSingleTap,
                    onLongPress = onLongPress
                )
            }
            .pointerInput(pinchEnabled, minZoom, maxZoom, currentZoom) {
                if (!pinchEnabled) return@pointerInput
                detectTransformGestures { _, _, zoomChange, _ ->
                    if (zoomChange != 1f) {
                        val next = (currentZoom * zoomChange).coerceIn(minZoom, maxZoom)
                        onPinchZoom(next)
                    }
                }
            }
    )
}

@Composable
private fun ViewfinderHudOverlay(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    liveZoom: Float,
    evExpanded: Boolean,
    focusExpanded: Boolean,
    onBackToHub: () -> Unit,
    onZoomPreset: (Float) -> Unit,
    onToggleTorch: () -> Unit,
    onFlipCamera: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleMirror: () -> Unit,
    onToggleOledSaver: () -> Unit,
    onToggleEv: () -> Unit,
    onToggleFocus: () -> Unit,
    onExposureChange: (Float) -> Unit,
    onFocusModeChange: (FocusMode) -> Unit,
    onManualFocusChange: (Float) -> Unit
) {
    val palette = LocalPrismColors.current
    val hasTorch = telemetry.hasTorch && !config.useFrontCamera
    val supportsManualFocus = telemetry.minFocusDistance > 0f

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(100.dp)
                .align(Alignment.TopCenter)
                .background(Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent)))
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .align(Alignment.BottomCenter)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xB8000000))))
        )

        // Top Bar: Back + Slim Status Pill
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(GlassOverlay)
                    .border(1.dp, GlassBorder, CircleShape)
                    .clickable(onClick = onBackToHub),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to Hub", tint = palette.textPrimary, modifier = Modifier.size(20.dp))
            }

            GlassPill(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (telemetry.isStreaming) palette.liveRed else palette.accent)
                    )
                    Text(
                        text = if (telemetry.isStreaming) {
                            "LIVE • ${config.codec.wireName} ${config.resolution.label} ${telemetry.activeFps} FPS"
                        } else {
                            "TEST • ${config.resolution.label}"
                        },
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = palette.textPrimary,
                        maxLines = 1
                    )
                    if (telemetry.isStreaming) {
                        Text(
                            text = "${String.format("%.1f", telemetry.bitrateMbps)}M",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = palette.accent,
                            maxLines = 1
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Icon(
                            imageVector = if (telemetry.isCharging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryFull,
                            contentDescription = "Battery",
                            tint = if (telemetry.batteryPercent <= 10) palette.liveRed else palette.textPrimary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "${telemetry.batteryPercent}%",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = palette.textPrimary,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // Bottom Controls: Quick Zoom Pills + Expandable EV/Focus Panel + Uniform Scrollable Tool Pill
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Quick Zoom Pills (0.5x if supported, 1x, 2x)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val presets = buildList {
                    if (telemetry.minZoomRatio <= 0.65f) add(0.5f to "0.5x")
                    add(1.0f to "1x")
                    if (telemetry.maxZoomRatio >= 2.0f) add(2.0f to "2x")
                }
                presets.forEach { (ratio, label) ->
                    val active = kotlin.math.abs(liveZoom - ratio) < 0.15f
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (active) palette.accent else Color(0xAA121514))
                            .border(1.dp, if (active) palette.accent else GlassBorder, CircleShape)
                            .clickable { onZoomPreset(ratio) }
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            color = if (active) palette.accentText else palette.textPrimary
                        )
                    }
                }
            }

            // Expandable EV Slider
            AnimatedVisibility(visible = evExpanded, enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xD9121514),
                    border = BorderStroke(1.dp, GlassBorder),
                    modifier = Modifier.fillMaxWidth(0.92f)
                ) {
                    ExposureSlider(
                        valueEv = config.exposureEv,
                        minEv = telemetry.exposureRange.minEv,
                        maxEv = telemetry.exposureRange.maxEv,
                        onValueChange = onExposureChange,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }

            // Expandable Pro Manual Focus Panel
            AnimatedVisibility(visible = focusExpanded, enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xD9121514),
                    border = BorderStroke(1.dp, GlassBorder),
                    modifier = Modifier.fillMaxWidth(0.92f)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FocusMode.entries.forEach { mode ->
                                val enabled = mode != FocusMode.MANUAL || supportsManualFocus
                                val selected = config.focusMode == mode
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(34.dp)
                                        .alpha(if (enabled) 1f else 0.4f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (selected) palette.accent else Color(0xFF232826))
                                        .clickable(enabled = enabled) { onFocusModeChange(mode) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) palette.accentText else palette.textPrimary,
                                        maxLines = 1
                                    )
                                }
                            }
                        }

                        if (config.focusMode == FocusMode.MANUAL && supportsManualFocus) {
                            val diopters = config.manualFocusNormalized * telemetry.minFocusDistance
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Infinity (∞)", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                                Text(
                                    text = "${String.format("%.2f", diopters)} D",
                                    style = MaterialTheme.typography.labelMedium.tabular(),
                                    color = palette.accent
                                )
                                Text("Macro", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                            }
                            Slider(
                                value = config.manualFocusNormalized,
                                onValueChange = onManualFocusChange,
                                valueRange = 0f..1f,
                                colors = SliderDefaults.colors(
                                    thumbColor = palette.accent,
                                    activeTrackColor = palette.accent,
                                    inactiveTrackColor = Color(0xFF2B312E)
                                )
                            )
                        }
                    }
                }
            }

            // Uniform 44dp Horizontally Scrollable Pill Bar (ZERO squished buttons on narrow screens!)
            Surface(
                shape = CircleShape,
                color = Color(0xCC121514),
                border = BorderStroke(1.dp, GlassBorder)
            ) {
                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    UniformHudButton(Icons.Rounded.Cameraswitch, "Flip", config.useFrontCamera, onClick = onFlipCamera)
                    UniformHudButton(
                        if (config.torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                        "Flash",
                        config.torchEnabled && hasTorch,
                        enabled = hasTorch,
                        onClick = onToggleTorch
                    )
                    UniformHudButton(Icons.Rounded.Flip, "Mirror", config.mirrorEnabled, onClick = onToggleMirror)
                    UniformHudButton(
                        if (config.gridEnabled) Icons.Rounded.GridOn else Icons.Rounded.GridOff,
                        "Grid",
                        config.gridEnabled,
                        onClick = onToggleGrid
                    )
                    UniformHudButton(Icons.Rounded.DarkMode, "OLED", config.oledSaverEnabled, onClick = onToggleOledSaver)
                    UniformHudButton(Icons.Rounded.Exposure, "EV", evExpanded || config.exposureEv != 0f, onClick = onToggleEv)
                    UniformHudButton(
                        Icons.Rounded.CenterFocusStrong,
                        "Focus",
                        focusExpanded || config.focusMode == FocusMode.MANUAL,
                        onClick = onToggleFocus
                    )
                }
            }
        }
    }
}

@Composable
private fun UniformHudButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val palette = LocalPrismColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 2.dp)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(
                    when {
                        !enabled -> Color(0x22000000)
                        active -> palette.accent
                        else -> Color(0x44262B29)
                    }
                )
                .border(1.dp, if (active && enabled) palette.accent else GlassBorder, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = when {
                    !enabled -> Color(0x5594A3B8)
                    active -> palette.accentText
                    else -> palette.textPrimary
                },
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.Medium),
            color = if (active && enabled) palette.accent else palette.textSecondary,
            maxLines = 1
        )
    }
}

@Composable
private fun RuleOfThirdsGrid(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val c = Color(0x33FFFFFF)
        val w = 1.dp.toPx()
        drawLine(c, Offset(size.width / 3f, 0f), Offset(size.width / 3f, size.height), w)
        drawLine(c, Offset(size.width * 2f / 3f, 0f), Offset(size.width * 2f / 3f, size.height), w)
        drawLine(c, Offset(0f, size.height / 3f), Offset(size.width, size.height / 3f), w)
        drawLine(c, Offset(0f, size.height * 2f / 3f), Offset(size.width, size.height * 2f / 3f), w)
    }
}

@Composable
private fun FocusBracketReticle(color: Color) {
    Canvas(modifier = Modifier.size(72.dp)) {
        val len = 14.dp.toPx()
        val s = 2.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(color, Offset(0f, 0f), Offset(len, 0f), s, StrokeCap.Round)
        drawLine(color, Offset(0f, 0f), Offset(0f, len), s, StrokeCap.Round)
        drawLine(color, Offset(w, 0f), Offset(w - len, 0f), s, StrokeCap.Round)
        drawLine(color, Offset(w, 0f), Offset(w, len), s, StrokeCap.Round)
        drawLine(color, Offset(0f, h), Offset(len, h), s, StrokeCap.Round)
        drawLine(color, Offset(0f, h), Offset(0f, h - len), s, StrokeCap.Round)
        drawLine(color, Offset(w, h), Offset(w - len, h), s, StrokeCap.Round)
        drawLine(color, Offset(w, h), Offset(w, h - len), s, StrokeCap.Round)
    }
}
