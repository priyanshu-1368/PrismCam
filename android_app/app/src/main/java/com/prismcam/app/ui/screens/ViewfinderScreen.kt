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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Exposure
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.GridOff
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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

/**
 * Pure fullscreen YouTube-style live camera viewfinder.
 * - Default: 100% clean camera feed with all controls hidden (only tiny 10% opacity live dot).
 * - Single tap anywhere: toggles translucent dark controls on/off.
 * - Auto-hides controls after 3.5 seconds of inactivity (reset on every control interaction).
 * - No shutter/capture button, no duplicate navigation dock, no permanent EV bar.
 */
@Composable
fun ViewfinderScreen(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onAttachPreview: (PreviewView) -> Unit,
    onDetachPreview: (PreviewView) -> Unit,
    onLifecycleResume: (PreviewView?) -> Unit,
    onLifecycleStop: () -> Unit,
    onBackToHub: () -> Unit,
    onToggleTorch: () -> Unit,
    onFlipCamera: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleMirror: () -> Unit,
    onToggleOledSaver: () -> Unit,
    onExposureChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var controlsVisible by remember { mutableStateOf(telemetry.isTestCameraActive) }
    var evExpanded by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Auto-hide controls after 3.5s of inactivity
    LaunchedEffect(controlsVisible, interactionTick, config.oledSaverEnabled) {
        if (controlsVisible && !config.oledSaverEnabled) {
            delay(3500L)
            controlsVisible = false
            evExpanded = false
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
    ) {
        // 1. Stable PreviewView outside recomposing HUD scopes (zero jitter)
        StableCameraPreview(
            mirrorEnabled = config.mirrorEnabled,
            onPreviewCreated = { pv ->
                previewViewRef = pv
                onAttachPreview(pv)
            },
            onSingleTap = {
                if (config.oledSaverEnabled) return@StableCameraPreview
                if (controlsVisible) {
                    controlsVisible = false
                    evExpanded = false
                } else {
                    controlsVisible = true
                    registerInteraction()
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 2. Optional Rule-of-Thirds Grid (only when enabled)
        if (config.gridEnabled && !config.oledSaverEnabled) {
            RuleOfThirdsGrid(modifier = Modifier.fillMaxSize())
        }

        // 3. Subtle 10% opacity corner dot when controls are hidden (unobtrusive live cue)
        if (!controlsVisible && !config.oledSaverEnabled) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 14.dp, end = 16.dp)
                    .size(8.dp)
                    .alpha(0.18f)
                    .clip(CircleShape)
                    .background(if (telemetry.isStreaming) LiveRed else LimeAccent)
            )
        }

        // 4. YouTube-Style Tap-to-Reveal / Auto-Hide HUD Overlay (alpha-only, GPU-friendly)
        AnimatedVisibility(
            visible = controlsVisible && !config.oledSaverEnabled,
            enter = fadeIn(animationSpec = tween(durationMillis = 180)),
            exit = fadeOut(animationSpec = tween(durationMillis = 220)),
            modifier = Modifier.fillMaxSize()
        ) {
            ViewfinderHudOverlay(
                config = config,
                telemetry = telemetry,
                evExpanded = evExpanded,
                onBackToHub = onBackToHub,
                onToggleTorch = {
                    registerInteraction()
                    onToggleTorch()
                },
                onFlipCamera = {
                    registerInteraction()
                    onFlipCamera()
                },
                onToggleGrid = {
                    registerInteraction()
                    onToggleGrid()
                },
                onToggleMirror = {
                    registerInteraction()
                    onToggleMirror()
                },
                onToggleOledSaver = {
                    controlsVisible = false
                    evExpanded = false
                    onToggleOledSaver()
                },
                onToggleEv = {
                    registerInteraction()
                    evExpanded = !evExpanded
                },
                onExposureChange = { ev ->
                    registerInteraction()
                    onExposureChange(ev)
                }
            )
        }

        // 5. True #000000 OLED Blackout Overlay (keeps PC stream live, tap wakes cleanly)
        AnimatedVisibility(
            visible = config.oledSaverEnabled,
            enter = fadeIn(animationSpec = tween(durationMillis = 200)),
            exit = fadeOut(animationSpec = tween(durationMillis = 180)),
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
    onPreviewCreated: (PreviewView) -> Unit,
    onSingleTap: () -> Unit,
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
        modifier = modifier.pointerInput(Unit) {
            detectTapGestures { onSingleTap() }
        }
    )
}

@Composable
private fun ViewfinderHudOverlay(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    evExpanded: Boolean,
    onBackToHub: () -> Unit,
    onToggleTorch: () -> Unit,
    onFlipCamera: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleMirror: () -> Unit,
    onToggleOledSaver: () -> Unit,
    onToggleEv: () -> Unit,
    onExposureChange: (Float) -> Unit
) {
    val hasTorch = telemetry.hasTorch && !config.useFrontCamera

    Box(modifier = Modifier.fillMaxSize()) {
        // Lightweight edge scrims (alpha gradient, zero expensive blur)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent))
                )
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(190.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA000000)))
                )
        )

        // Top Bar: Back to Hub + Slim Status Pill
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
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(GlassOverlay)
                    .border(1.dp, GlassBorder, CircleShape)
                    .clickable(onClick = onBackToHub),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back to Hub",
                    tint = TextPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }

            GlassPill(
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (telemetry.isStreaming) LiveRed else LimeAccent)
                    )
                    Text(
                        text = if (telemetry.isStreaming) {
                            "LIVE • ${config.resolution.label} ${telemetry.activeFps} FPS"
                        } else {
                            "PREVIEW • ${config.resolution.label}"
                        },
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = TextPrimary,
                        maxLines = 1
                    )
                    if (telemetry.isStreaming) {
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .height(12.dp)
                                .background(GlassBorder)
                        )
                        Text(
                            text = "${String.format("%.1f", telemetry.bitrateMbps)} Mbps",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = LimeAccent,
                            maxLines = 1
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Icon(
                            imageVector = if (telemetry.isCharging) {
                                Icons.Rounded.BatteryChargingFull
                            } else {
                                Icons.Rounded.BatteryFull
                            },
                            contentDescription = "Battery",
                            tint = if (telemetry.batteryPercent <= 15) LiveRed else TextPrimary,
                            modifier = Modifier.size(14.dp)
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

        // Bottom Controls: Expandable EV Slider + Single Compact Pill Bar
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AnimatedVisibility(
                visible = evExpanded,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150))
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xCC121514),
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

            Surface(
                shape = CircleShape,
                color = Color(0xBF121514),
                border = BorderStroke(1.dp, GlassBorder)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HudToolButton(
                        icon = Icons.Rounded.Cameraswitch,
                        label = "Flip",
                        active = config.useFrontCamera,
                        onClick = onFlipCamera
                    )
                    HudToolButton(
                        icon = if (config.torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                        label = "Flash",
                        active = config.torchEnabled && hasTorch,
                        enabled = hasTorch,
                        onClick = onToggleTorch
                    )
                    HudToolButton(
                        icon = Icons.Rounded.Flip,
                        label = "Mirror",
                        active = config.mirrorEnabled,
                        onClick = onToggleMirror
                    )
                    HudToolButton(
                        icon = if (config.gridEnabled) Icons.Rounded.GridOn else Icons.Rounded.GridOff,
                        label = "Grid",
                        active = config.gridEnabled,
                        onClick = onToggleGrid
                    )
                    HudToolButton(
                        icon = Icons.Rounded.DarkMode,
                        label = "OLED",
                        active = config.oledSaverEnabled,
                        onClick = onToggleOledSaver
                    )
                    HudToolButton(
                        icon = Icons.Rounded.Exposure,
                        label = "EV",
                        active = evExpanded || config.exposureEv != 0f,
                        onClick = onToggleEv
                    )
                }
            }
        }
    }
}

@Composable
private fun HudToolButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(
                    when {
                        !enabled -> Color(0x22000000)
                        active -> LimeAccent
                        else -> Color(0x44262B29)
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
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium
            ),
            color = if (active && enabled) LimeAccent else TextSecondary,
            maxLines = 1
        )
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
