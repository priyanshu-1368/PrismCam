package com.prismcam.app.ui.screens

import android.graphics.SurfaceTexture
import android.view.TextureView
import android.view.ViewGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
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
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.ZoomIn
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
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
import com.prismcam.app.ui.components.ProRulerSlider
import com.prismcam.app.ui.theme.GlassBorder
import com.prismcam.app.ui.theme.GlassOverlay
import com.prismcam.app.ui.theme.LocalPrismColors
import com.prismcam.app.ui.theme.tabular
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
fun ViewfinderScreen(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onAttachPreview: (TextureView) -> Unit,
    onDetachPreview: (TextureView) -> Unit,
    onSurfaceAvailable: (TextureView, SurfaceTexture, Int, Int) -> Unit,
    onSurfaceSizeChanged: (TextureView, Int, Int) -> Unit,
    onSurfaceDestroyed: (SurfaceTexture) -> Unit,
    onLifecycleResume: (TextureView?) -> Unit,
    onLifecycleStop: () -> Unit,
    onBackToHub: () -> Unit,
    onEndLive: () -> Unit,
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
    val haptic = LocalHapticFeedback.current
    var containerSize by remember { mutableStateOf(IntSize(1, 1)) }
    var previewViewRef by remember { mutableStateOf<TextureView?>(null) }
    // ALWAYS-VISIBLE HUD while streaming (only hidden during explicit OLED blackout)
    var controlsVisible by remember { mutableStateOf(true) }
    var evExpanded by remember { mutableStateOf(false) }
    var focusExpanded by remember { mutableStateOf(false) }
    var zoomExpanded by remember { mutableStateOf(false) }
    var lastHapticStop by remember { mutableIntStateOf(-1) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var focusReticle by remember { mutableStateOf(FocusReticleState()) }
    var liveZoom by remember { mutableFloatStateOf(config.zoomRatio) }
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(config.zoomRatio) {
        if (abs(config.zoomRatio - liveZoom) > 0.05f && !zoomExpanded) {
            liveZoom = config.zoomRatio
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

    fun applyZoom(nextRatio: Float, expandSlider: Boolean = false) {
        val safeMin = telemetry.minZoomRatio.coerceAtLeast(0.5f)
        val safeMax = telemetry.maxZoomRatio.coerceAtLeast(safeMin + 0.5f)
        val clamped = nextRatio.coerceIn(safeMin, safeMax)
        val stopBucket = (clamped * 2f).roundToInt()
        if (stopBucket != lastHapticStop && (abs(clamped - 0.6f) < 0.08f || abs(clamped - 1.0f) < 0.08f || abs(clamped - 2.0f) < 0.08f || abs(clamped - 5.0f) < 0.08f)) {
            lastHapticStop = stopBucket
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        liveZoom = clamped
        onZoomChange(clamped)
        if (expandSlider) {
            evExpanded = false
            focusExpanded = false
            zoomExpanded = true
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { containerSize = it }
    ) {
        // 1. Native Camera2 TextureView Preview + Conflict-Free Multi-Touch Pinch-to-Zoom + Tap/Long-Press
        StableCameraPreview(
            mirrorEnabled = config.mirrorEnabled,
            pinchEnabled = config.pinchToZoomEnabled,
            minZoom = telemetry.minZoomRatio,
            maxZoom = telemetry.maxZoomRatio,
            getCurrentZoom = { liveZoom },
            onPreviewCreated = { tv ->
                previewViewRef = tv
                onAttachPreview(tv)
            },
            onSurfaceAvailable = onSurfaceAvailable,
            onSurfaceSizeChanged = onSurfaceSizeChanged,
            onSurfaceDestroyed = onSurfaceDestroyed,
            onPinchZoom = { newZoom ->
                applyZoom(newZoom, expandSlider = true)
            },
            onSingleTap = { offset ->
                if (config.oledSaverEnabled) return@StableCameraPreview
                val w = containerSize.width.coerceAtLeast(1).toFloat()
                val h = containerSize.height.coerceAtLeast(1).toFloat()
                // Native phone camera tap-to-autofocus & metering (NEVER hides HUD!)
                focusReticle = FocusReticleState(offset.x, offset.y, true, false, System.currentTimeMillis())
                onTapToFocus(offset.x / w, offset.y / h, false)
                controlsVisible = true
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

        if (telemetry.isHdrActive) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color(0xFF0A0C0B)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "HLG10 HDR Streaming Active",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.accent
                    )
                    Text(
                        text = "Local preview paused to keep 10-bit HDR pipeline stable",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
            }
        }

        if (config.gridEnabled && !config.oledSaverEnabled && !telemetry.isHdrActive) {
            RuleOfThirdsGrid(modifier = Modifier.fillMaxSize())
        }

        // Animated tap / lock focus reticle
        val density = LocalDensity.current
        AnimatedVisibility(
            visible = focusReticle.visible && config.tapFocusReticleEnabled && !config.oledSaverEnabled,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(240)),
            modifier = Modifier.offset {
                val halfPx = with(density) { 36.dp.roundToPx() }
                IntOffset((focusReticle.x - halfPx).roundToInt(), (focusReticle.y - halfPx).roundToInt())
            }
        ) {
            FocusBracketReticle(color = if (focusReticle.locked) palette.accent else Color.White)
        }

        // Tiny subtle corner live dot when HUD hidden
        if (!controlsVisible && !config.oledSaverEnabled) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .padding(top = 14.dp, end = 16.dp)
                    .size(8.dp)
                    .alpha(0.22f)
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
                zoomExpanded = zoomExpanded,
                onBackToHub = onBackToHub,
                onEndLive = onEndLive,
                onZoomPreset = { ratio ->
                    applyZoom(ratio, expandSlider = false)
                    registerInteraction()
                },
                onZoomSliderChange = { ratio ->
                    applyZoom(ratio, expandSlider = true)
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
                    zoomExpanded = false
                    onToggleOledSaver()
                },
                onToggleZoom = {
                    registerInteraction()
                    evExpanded = false
                    focusExpanded = false
                    zoomExpanded = !zoomExpanded
                },
                onToggleEv = {
                    registerInteraction()
                    focusExpanded = false
                    zoomExpanded = false
                    evExpanded = !evExpanded
                },
                onToggleFocus = {
                    registerInteraction()
                    evExpanded = false
                    zoomExpanded = false
                    focusExpanded = !focusExpanded
                },
                onExposureChange = { registerInteraction(); onExposureChange(it) },
                onFocusModeChange = { registerInteraction(); onFocusModeChange(it) },
                onManualFocusChange = { registerInteraction(); onManualFocusChange(it) }
            )
        }

        // True #000000 OLED blackout mode (single tap wakes preview & permanently visible controls)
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
    getCurrentZoom: () -> Float,
    onPreviewCreated: (TextureView) -> Unit,
    onSurfaceAvailable: (TextureView, SurfaceTexture, Int, Int) -> Unit,
    onSurfaceSizeChanged: (TextureView, Int, Int) -> Unit,
    onSurfaceDestroyed: (SurfaceTexture) -> Unit,
    onPinchZoom: (Float) -> Unit,
    onSingleTap: (Offset) -> Unit,
    onLongPress: (Offset) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentGetZoom by rememberUpdatedState(getCurrentZoom)
    val currentOnPinchZoom by rememberUpdatedState(onPinchZoom)
    val currentOnSingleTap by rememberUpdatedState(onSingleTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentMinZoom by rememberUpdatedState(minZoom)
    val currentMaxZoom by rememberUpdatedState(maxZoom)

    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                val tv = this
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                isOpaque = true
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                        onSurfaceAvailable(tv, surface, width, height)
                    }

                    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                        onSurfaceSizeChanged(tv, width, height)
                    }

                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                        onSurfaceDestroyed(surface)
                        return true
                    }

                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                }
                onPreviewCreated(tv)
            }
        },
        update = { tv ->
            tv.scaleX = if (mirrorEnabled) -1f else 1f
        },
        modifier = modifier.pointerInput(pinchEnabled) {
            // Unified gesture recognizer using fresh rememberUpdatedState references so pinch NEVER locks!
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val downPos = down.position
                val downTime = System.currentTimeMillis()
                var pinched = false
                var movedFar = false
                var longPressed = false

                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break

                    if (pressed.size >= 2 && pinchEnabled) {
                        val zoomDelta = event.calculateZoom()
                        if (abs(zoomDelta - 1f) > 0.004f) {
                            pinched = true
                            val safeMin = currentMinZoom.coerceAtLeast(0.5f)
                            val safeMax = currentMaxZoom.coerceAtLeast(safeMin + 0.5f)
                            val next = (currentGetZoom() * zoomDelta).coerceIn(safeMin, safeMax)
                            currentOnPinchZoom(next)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } else if (!pinched && pressed.size == 1) {
                        val p = pressed.first()
                        if ((p.position - downPos).getDistance() > 24f) {
                            movedFar = true
                        } else if (!longPressed && !movedFar && (System.currentTimeMillis() - downTime) > 550L) {
                            longPressed = true
                            currentOnLongPress(downPos)
                        }
                    }
                }

                if (!pinched && !movedFar && !longPressed) {
                    currentOnSingleTap(downPos)
                }
            }
        }
    )
}

@Composable
private fun RealmeZoomRuler(
    zoomRatio: Float,
    minZoom: Float,
    maxZoom: Float,
    onZoomDragged: (Float) -> Unit
) {
    val palette = LocalPrismColors.current
    val safeMin = minZoom.coerceAtLeast(0.5f)
    val safeMax = maxZoom.coerceAtLeast(safeMin + 0.5f)
    val logRange = ln(safeMax / safeMin).coerceAtLeast(0.1f)
    val norm = (ln(zoomRatio.coerceIn(safeMin, safeMax) / safeMin) / logRange).coerceIn(0f, 1f)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Floating live zoom readout badge
        Surface(
            shape = CircleShape,
            color = palette.accent,
            shadowElevation = 6.dp
        ) {
            Text(
                text = String.format("%.1fx", zoomRatio),
                style = MaterialTheme.typography.labelLarge.tabular().copy(fontWeight = FontWeight.Bold),
                color = palette.accentText,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
            )
        }

        // Frosted-glass horizontal tick ruler
        Box(
            modifier = Modifier
                .width(260.dp)
                .height(44.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xC8121514))
                .border(1.dp, GlassBorder, RoundedCornerShape(22.dp))
                .pointerInput(safeMin, safeMax) {
                    detectHorizontalDragGestures { change, dragAmount ->
                        change.consume()
                        val deltaNorm = -dragAmount / size.width.coerceAtLeast(1)
                        val curNorm = (ln(zoomRatio.coerceIn(safeMin, safeMax) / safeMin) / logRange).coerceIn(0f, 1f)
                        val nextNorm = (curNorm + deltaNorm * 0.9f).coerceIn(0f, 1f)
                        val nextRatio = safeMin * (safeMax / safeMin).toDouble().pow(nextNorm.toDouble()).toFloat()
                        onZoomDragged(nextRatio)
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                val centerX = size.width / 2f
                val totalTicks = 40
                val spacing = 14.dp.toPx()
                val offsetPx = (norm * totalTicks) * spacing

                for (i in 0..totalTicks) {
                    val x = centerX + (i * spacing - offsetPx)
                    if (x < 0f || x > size.width) continue
                    val distRatio = (1f - (abs(x - centerX) / (size.width / 2f))).coerceIn(0f, 1f)
                    val isMajor = i % 5 == 0
                    val tickH = if (isMajor) 16.dp.toPx() else 9.dp.toPx()
                    drawLine(
                        color = Color.White.copy(alpha = (if (isMajor) 0.9f else 0.45f) * distRatio),
                        start = Offset(x, (size.height - tickH) / 2f),
                        end = Offset(x, (size.height + tickH) / 2f),
                        strokeWidth = if (isMajor) 2.dp.toPx() else 1.2.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }

                // Glowing center needle
                drawLine(
                    color = palette.accent,
                    start = Offset(centerX, 6.dp.toPx()),
                    end = Offset(centerX, size.height - 6.dp.toPx()),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

@Composable
private fun ViewfinderHudOverlay(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    liveZoom: Float,
    evExpanded: Boolean,
    focusExpanded: Boolean,
    zoomExpanded: Boolean,
    onBackToHub: () -> Unit,
    onEndLive: () -> Unit,
    onZoomPreset: (Float) -> Unit,
    onZoomSliderChange: (Float) -> Unit,
    onToggleTorch: () -> Unit,
    onFlipCamera: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleMirror: () -> Unit,
    onToggleOledSaver: () -> Unit,
    onToggleZoom: () -> Unit,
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
                .displayCutoutPadding()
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
                            "LIVE • ${telemetry.activeCodec.shortLabel}${if (telemetry.isHdrActive) " HDR" else ""} ${config.resolutionLabel} ${telemetry.activeFps} FPS"
                        } else {
                            "TEST • ${config.resolutionLabel}"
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

        // Bottom Controls: Realme Lens Pills + Expandable EV/Focus + Scrollable Uniform Tool Pill (with Mirror!)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .displayCutoutPadding()
                .padding(horizontal = 12.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0x99121514))
                    .border(1.dp, GlassBorder, CircleShape)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            ) {
                val presets = buildList {
                    if (telemetry.minZoomRatio <= 0.68f) add(0.6f to "0.6x")
                    add(1.0f to "1x")
                    if (telemetry.maxZoomRatio >= 2.0f) add(2.0f to "2x")
                    if (telemetry.maxZoomRatio >= 5.0f) add(5.0f to "5x")
                }
                presets.forEach { (ratio, label) ->
                    val active = abs(liveZoom - ratio) < 0.22f
                    val pillBg by animateColorAsState(if (active) palette.accent else Color.Transparent, label = "zBg")
                    val pillFg by animateColorAsState(if (active) palette.accentText else palette.textPrimary, label = "zFg")
                    val pillW by animateDpAsState(if (active) 48.dp else 40.dp, spring(stiffness = Spring.StiffnessMediumLow), label = "zW")
                    Box(
                        modifier = Modifier
                            .width(pillW)
                            .height(28.dp)
                            .clip(CircleShape)
                            .background(pillBg)
                            .clickable { onZoomPreset(ratio) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (active) String.format("%.1fx", liveZoom) else label,
                            style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = if (active) FontWeight.Bold else FontWeight.Medium),
                            color = pillFg,
                            maxLines = 1
                        )
                    }
                }
            }

            AnimatedVisibility(visible = zoomExpanded, enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
                val safeMin = telemetry.minZoomRatio.coerceAtLeast(0.5f)
                val safeMax = telemetry.maxZoomRatio.coerceAtLeast(safeMin + 0.5f)
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xD9121514),
                    border = BorderStroke(1.dp, GlassBorder),
                    modifier = Modifier.fillMaxWidth(0.92f)
                ) {
                    ProRulerSlider(
                        value = liveZoom.coerceIn(safeMin, safeMax),
                        minValue = safeMin,
                        maxValue = safeMax,
                        defaultValue = 1.0f.coerceIn(safeMin, safeMax),
                        formattedValue = String.format("%.2fx", liveZoom.coerceIn(safeMin, safeMax)),
                        onValueChange = onZoomSliderChange,
                        logarithmic = true,
                        majorStops = listOf(0.6f, 1.0f, 2.0f, 5.0f, safeMax),
                        leadingLabel = {
                            Text(
                                text = String.format("%.1fx", safeMin),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = palette.textSecondary
                            )
                        },
                        trailingLabel = {
                            Text(
                                text = String.format("%.1fx", safeMax),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = palette.textSecondary
                            )
                        },
                        tickCount = 32,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }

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
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Infinity", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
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
                    UniformHudButton(Icons.Rounded.ZoomIn, "Zoom", zoomExpanded || abs(liveZoom - 1.0f) > 0.08f, onClick = onToggleZoom)
                    UniformHudButton(Icons.Rounded.Exposure, "EV", evExpanded || config.exposureEv != 0f, onClick = onToggleEv)
                    UniformHudButton(
                        Icons.Rounded.CenterFocusStrong,
                        "Focus",
                        focusExpanded || config.focusMode == FocusMode.MANUAL,
                        onClick = onToggleFocus
                    )
                    if (telemetry.isStreaming || telemetry.connectedClients > 0) {
                        UniformHudButton(
                            icon = Icons.Rounded.StopCircle,
                            label = "End Live",
                            active = true,
                            activeBgColor = palette.liveRed,
                            activeContentColor = Color.White,
                            onClick = onEndLive
                        )
                    }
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
    activeBgColor: Color? = null,
    activeContentColor: Color? = null,
    onClick: () -> Unit
) {
    val palette = LocalPrismColors.current
    val resolvedBg = activeBgColor ?: palette.accent
    val resolvedFg = activeContentColor ?: palette.accentText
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
                        active -> resolvedBg
                        else -> Color(0x44262B29)
                    }
                )
                .border(1.dp, if (active && enabled) resolvedBg else GlassBorder, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = when {
                    !enabled -> Color(0x5594A3B8)
                    active -> resolvedFg
                    else -> palette.textPrimary
                },
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.Medium),
            color = if (active && enabled) resolvedBg else palette.textSecondary,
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
