package com.prismcam.app.ui.screens

import android.view.ViewGroup
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.GridOff
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.prismcam.app.model.FocusReticleState
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.ui.components.ExposureSlider
import com.prismcam.app.ui.components.GlassPill
import com.prismcam.app.ui.theme.GlassBorder
import com.prismcam.app.ui.theme.GlassOverlay
import com.prismcam.app.ui.theme.LimeAccent
import com.prismcam.app.ui.theme.LiveRed
import com.prismcam.app.ui.theme.ObsidianBg
import com.prismcam.app.ui.theme.TextPrimary
import com.prismcam.app.ui.theme.TextSecondary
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
    onLifecyclePause: () -> Unit,
    onLifecycleStop: () -> Unit,
    onTapToFocus: (Float, Float) -> Unit,
    onToggleStream: () -> Unit,
    onToggleTorch: () -> Unit,
    onFlipCamera: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleMirror: () -> Unit,
    onToggleOledSaver: () -> Unit,
    onExposureChange: (Float) -> Unit,
    onOpenHub: () -> Unit,
    onOpenProControls: () -> Unit,
    modifier: Modifier = Modifier
) {
    var containerSize by remember { mutableStateOf(IntSize(1, 1)) }
    var focusReticle by remember { mutableStateOf(FocusReticleState()) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current

    // Auto-hide tap-to-focus reticle after 1.6s
    LaunchedEffect(focusReticle.timestamp) {
        if (focusReticle.visible) {
            delay(1600L)
            focusReticle = focusReticle.copy(visible = false)
        }
    }

    // Properly handle ON_RESUME, ON_PAUSE, ON_STOP so PreviewView never goes black
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> onLifecycleResume(previewViewRef)
                Lifecycle.Event.ON_PAUSE -> onLifecyclePause()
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

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .onSizeChanged { containerSize = it }
    ) {
        // 1. Full-Bleed CameraX Preview
        AndroidView(
            factory = { ctx ->
                PreviewView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                    previewViewRef = this
                    onAttachPreview(this)
                }
            },
            update = { pv ->
                pv.scaleX = if (config.mirrorEnabled) -1f else 1f
                if (previewViewRef !== pv) {
                    previewViewRef = pv
                    onAttachPreview(pv)
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(containerSize) {
                    detectTapGestures { offset ->
                        val w = containerSize.width.coerceAtLeast(1).toFloat()
                        val h = containerSize.height.coerceAtLeast(1).toFloat()
                        focusReticle = FocusReticleState(
                            x = offset.x,
                            y = offset.y,
                            visible = true,
                            timestamp = System.currentTimeMillis()
                        )
                        onTapToFocus(offset.x / w, offset.y / h)
                    }
                }
        )

        // Subtle top & bottom gradient scrims for flagship readability
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xB80B0D0C), Color.Transparent)
                    )
                )
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(280.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color(0xCC0B0D0C), Color(0xF50B0D0C))
                    )
                )
        )

        // 2. Toggleable Rule-of-Thirds Grid Overlay
        if (config.gridEnabled) {
            RuleOfThirdsGrid(modifier = Modifier.fillMaxSize())
        }

        // 3. Static Subtle Center Reticle + Animated Tap-to-Focus Crosshair
        if (config.gridEnabled) {
            CenterCrosshair(
                color = Color(0x55FFFFFF),
                modifier = Modifier.align(Alignment.Center)
            )
        }

        val density = LocalDensity.current
        AnimatedVisibility(
            visible = focusReticle.visible,
            enter = fadeIn(tween(150)) + scaleIn(
                initialScale = 1.35f,
                animationSpec = spring(dampingRatio = 0.65f, stiffness = 420f)
            ),
            exit = fadeOut(tween(260)) + scaleOut(targetScale = 0.9f),
            modifier = Modifier.offset {
                val halfPx = with(density) { 42.dp.roundToPx() }
                IntOffset(
                    x = (focusReticle.x - halfPx).roundToInt(),
                    y = (focusReticle.y - halfPx).roundToInt()
                )
            }
        ) {
            FocusBracketReticle()
        }

        // 4. Top Status Pill (Glassmorphic)
        TopStatusBar(
            config = config,
            telemetry = telemetry,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 14.dp, start = 14.dp, end = 14.dp)
        )

        // 5. Right Floating Vertical Tool Rail (Glassmorphic Capsule)
        RightToolRail(
            config = config,
            hasTorch = telemetry.hasTorch && !config.useFrontCamera,
            onToggleTorch = onToggleTorch,
            onFlipCamera = onFlipCamera,
            onToggleGrid = onToggleGrid,
            onToggleMirror = onToggleMirror,
            onToggleOledSaver = onToggleOledSaver,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 14.dp, bottom = 52.dp)
        )

        // 6. Bottom Camera Control Deck
        val bottomDockClearance = if (telemetry.isStreaming && config.autoHideDockOnStream) 20.dp else 88.dp
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = bottomDockClearance),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ExposureSlider(
                valueEv = config.exposureEv,
                minEv = telemetry.exposureRange.minEv,
                maxEv = telemetry.exposureRange.maxEv,
                onValueChange = onExposureChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
            )

            Spacer(modifier = Modifier.height(18.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left Flanking Glass Button: Connection / IP Hub
                CircularGlassDeckButton(
                    icon = Icons.Rounded.Hub,
                    contentDescription = "Connection Hub",
                    badgeActive = telemetry.connectedClients > 0,
                    onClick = onOpenHub
                )

                // Center Primary Shutter / Stream Button
                StreamShutterButton(
                    isStreaming = telemetry.isStreaming,
                    onClick = onToggleStream
                )

                // Right Flanking Glass Button: Pro Controls Sheet
                CircularGlassDeckButton(
                    icon = Icons.Rounded.Tune,
                    contentDescription = "Pro Controls",
                    badgeActive = config.focusLocked || config.exposureLocked,
                    onClick = onOpenProControls
                )
            }
        }

        // 7. OLED Battery Saver Overlay (Tap anywhere to wake UI)
        AnimatedVisibility(
            visible = config.oledSaverEnabled,
            enter = fadeIn(tween(240)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize()
        ) {
            OledSaverOverlay(
                telemetry = telemetry,
                config = config,
                onWake = onToggleOledSaver
            )
        }
    }
}

@Composable
private fun TopStatusBar(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    modifier: Modifier = Modifier
) {
    val activeDotColor = if (telemetry.isStreaming) LimeAccent else Color(0xFF64748B)
    val fpsDisplay = if (telemetry.isStreaming && telemetry.activeFps > 0) {
        telemetry.activeFps
    } else {
        config.targetFps
    }

    GlassPill(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(activeDotColor)
            )
            Text(
                text = if (telemetry.isStreaming) {
                    "STATUS: ACTIVE • ${config.resolution.label} $fpsDisplay FPS"
                } else {
                    "STATUS: STANDBY • ${config.resolution.label} ${config.targetFps} FPS"
                },
                style = MaterialTheme.typography.labelMedium.tabular().copy(
                    letterSpacing = 0.5.sp
                ),
                color = TextPrimary,
                maxLines = 1
            )

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(14.dp)
                    .background(GlassBorder)
            )

            Text(
                text = if (telemetry.isStreaming) {
                    "${String.format("%.1f", telemetry.bitrateMbps)} Mbps"
                } else {
                    "0.0 Mbps"
                },
                style = MaterialTheme.typography.bodySmall.tabular(),
                color = if (telemetry.isStreaming) LimeAccent else TextSecondary,
                maxLines = 1
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Icon(
                    imageVector = if (telemetry.isCharging) {
                        Icons.Rounded.BatteryChargingFull
                    } else {
                        Icons.Rounded.BatteryFull
                    },
                    contentDescription = "Battery",
                    tint = if (telemetry.batteryPercent <= 15) LiveRed else TextPrimary,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "${telemetry.batteryPercent}%",
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = TextPrimary,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun RightToolRail(
    config: StreamConfig,
    hasTorch: Boolean,
    onToggleTorch: () -> Unit,
    onFlipCamera: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleMirror: () -> Unit,
    onToggleOledSaver: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(32.dp),
        color = GlassOverlay,
        border = BorderStroke(1.dp, GlassBorder)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            RailButton(
                icon = if (config.torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                label = "FLASH",
                active = config.torchEnabled && hasTorch,
                enabled = hasTorch,
                onClick = onToggleTorch
            )
            RailButton(
                icon = Icons.Rounded.Cameraswitch,
                label = "FLIP",
                active = config.useFrontCamera,
                onClick = onFlipCamera
            )
            RailButton(
                icon = if (config.gridEnabled) Icons.Rounded.GridOn else Icons.Rounded.GridOff,
                label = "GRID",
                active = config.gridEnabled,
                onClick = onToggleGrid
            )
            RailButton(
                icon = Icons.Rounded.Flip,
                label = "MIRROR",
                active = config.mirrorEnabled,
                onClick = onToggleMirror
            )
            RailButton(
                icon = Icons.Rounded.DarkMode,
                label = "OLED",
                active = config.oledSaverEnabled,
                onClick = onToggleOledSaver
            )
        }
    }
}

@Composable
private fun RailButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 2.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(
                    when {
                        !enabled -> Color(0x22000000)
                        active -> LimeAccent
                        else -> Color(0x4D262B29)
                    }
                )
                .border(
                    width = 1.dp,
                    color = if (active && enabled) LimeAccent else GlassBorder,
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = when {
                    !enabled -> Color(0x5594A3B8)
                    active -> ObsidianBg
                    else -> TextPrimary
                },
                modifier = Modifier.size(19.dp)
            )
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp),
            color = if (active && enabled) LimeAccent else TextSecondary,
            maxLines = 1
        )
    }
}

@Composable
private fun CircularGlassDeckButton(
    icon: ImageVector,
    contentDescription: String,
    badgeActive: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(GlassOverlay)
            .border(1.dp, GlassBorder, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = TextPrimary,
            modifier = Modifier.size(24.dp)
        )
        if (badgeActive) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(11.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(LimeAccent)
            )
        }
    }
}

@Composable
private fun StreamShutterButton(
    isStreaming: Boolean,
    onClick: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "shutterPulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    Box(
        modifier = Modifier
            .size(82.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        // Pulsing halo when actively streaming
        if (isStreaming) {
            Box(
                modifier = Modifier
                    .size(78.dp)
                    .scale(pulseScale)
                    .clip(CircleShape)
                    .background(Color(0x33EF4444))
            )
        }

        // Outer crisp white ring
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(Color(0x260B0D0C))
                .border(3.5.dp, TextPrimary, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (isStreaming) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(LiveRed),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = "Stop Stream",
                        tint = TextPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .clip(CircleShape)
                        .background(TextPrimary),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .border(2.5.dp, ObsidianBg, CircleShape)
                    )
                }
            }
        }
    }
}

@Composable
private fun RuleOfThirdsGrid(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val strokeColor = Color(0x33FFFFFF)
        val strokeWidth = 1.dp.toPx()

        val thirdW = size.width / 3f
        val thirdH = size.height / 3f

        drawLine(strokeColor, Offset(thirdW, 0f), Offset(thirdW, size.height), strokeWidth)
        drawLine(strokeColor, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), strokeWidth)
        drawLine(strokeColor, Offset(0f, thirdH), Offset(size.width, thirdH), strokeWidth)
        drawLine(strokeColor, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), strokeWidth)
    }
}

@Composable
private fun CenterCrosshair(
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(22.dp)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val stroke = 1.5.dp.toPx()
        drawLine(color, Offset(cx - 8.dp.toPx(), cy), Offset(cx + 8.dp.toPx(), cy), stroke, StrokeCap.Round)
        drawLine(color, Offset(cx, cy - 8.dp.toPx()), Offset(cx, cy + 8.dp.toPx()), stroke, StrokeCap.Round)
    }
}

@Composable
private fun FocusBracketReticle() {
    Canvas(modifier = Modifier.size(84.dp)) {
        val len = 18.dp.toPx()
        val stroke = 2.dp.toPx()
        val c = LimeAccent
        val w = size.width
        val h = size.height

        // Corner brackets (Apex Pro inspired)
        drawLine(c, Offset(0f, 0f), Offset(len, 0f), stroke, StrokeCap.Round)
        drawLine(c, Offset(0f, 0f), Offset(0f, len), stroke, StrokeCap.Round)

        drawLine(c, Offset(w, 0f), Offset(w - len, 0f), stroke, StrokeCap.Round)
        drawLine(c, Offset(w, 0f), Offset(w, len), stroke, StrokeCap.Round)

        drawLine(c, Offset(0f, h), Offset(len, h), stroke, StrokeCap.Round)
        drawLine(c, Offset(0f, h), Offset(0f, h - len), stroke, StrokeCap.Round)

        drawLine(c, Offset(w, h), Offset(w - len, h), stroke, StrokeCap.Round)
        drawLine(c, Offset(w, h), Offset(w, h - len), stroke, StrokeCap.Round)

        // Inner crosshair
        val cx = w / 2f
        val cy = h / 2f
        drawLine(Color.White, Offset(cx - 9.dp.toPx(), cy), Offset(cx + 9.dp.toPx(), cy), 1.6.dp.toPx(), StrokeCap.Round)
        drawLine(Color.White, Offset(cx, cy - 9.dp.toPx()), Offset(cx, cy + 9.dp.toPx()), 1.6.dp.toPx(), StrokeCap.Round)
    }
}

@Composable
private fun OledSaverOverlay(
    telemetry: StreamTelemetry,
    config: StreamConfig,
    onWake: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xF5000000))
            .clickable(onClick = onWake),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (telemetry.isStreaming) LimeAccent else Color(0xFF3F4643))
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = if (telemetry.isStreaming) "OLED SAVER • STREAMING LIVE" else "OLED SAVER • STANDBY",
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = Color(0x99F8FAFC)
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "${config.resolution.label} • ${telemetry.activeFps} FPS • ${telemetry.batteryPercent}%",
                style = MaterialTheme.typography.bodySmall.tabular(),
                color = Color(0x6694A3B8)
            )
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = "Tap anywhere to wake preview",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = Color(0x4D94A3B8)
            )
        }
    }
}
