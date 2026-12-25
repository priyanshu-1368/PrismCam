package com.prismcam.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.ViewGroup
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.prismcam.app.model.ConnectionMode
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.ui.components.BentoCard
import com.prismcam.app.ui.components.CodecBadge
import com.prismcam.app.ui.components.GlassPill
import com.prismcam.app.ui.theme.BentoBorder
import com.prismcam.app.ui.theme.BentoControlInactive
import com.prismcam.app.ui.theme.GlassBorder
import com.prismcam.app.ui.theme.GlassOverlay
import com.prismcam.app.ui.theme.LimeAccent
import com.prismcam.app.ui.theme.LiveRed
import com.prismcam.app.ui.theme.ObsidianBg
import com.prismcam.app.ui.theme.TextPrimary
import com.prismcam.app.ui.theme.TextSecondary
import com.prismcam.app.ui.theme.tabular
import com.prismcam.app.util.QrCodeGenerator
import kotlinx.coroutines.delay

@Composable
fun HubScreen(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onAttachPreview: (PreviewView) -> Unit,
    onDetachPreview: (PreviewView) -> Unit,
    onLifecycleResume: (PreviewView?) -> Unit,
    onConnectionModeChanged: (ConnectionMode) -> Unit,
    onToggleMicMute: () -> Unit,
    onRefreshIp: () -> Unit,
    onOpenFullCamera: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val streamUrl = remember(telemetry.localIp, config.port, config.connectionMode) {
        telemetry.streamUrl(config.port, config.connectionMode)
    }
    val qrBitmap = remember(streamUrl) {
        QrCodeGenerator.generate(streamUrl, sizePx = 420)
    }

    var copied by remember { mutableStateOf(false) }
    var copiedAdb by remember { mutableStateOf(false) }
    var hubPreviewRef by remember { mutableStateOf<PreviewView?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800L)
            copied = false
        }
    }
    LaunchedEffect(copiedAdb) {
        if (copiedAdb) {
            delay(1800L)
            copiedAdb = false
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onLifecycleResume(hubPreviewRef)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            hubPreviewRef?.let { onDetachPreview(it) }
        }
    }

    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp)
            .padding(top = 14.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "PrismCam Hub",
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = "Wireless & USB Virtual Webcam",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(BentoControlInactive)
                    .border(1.dp, BentoBorder, CircleShape)
                    .clickable(onClick = onRefreshIp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Refresh local IP",
                    tint = TextPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // Mini Live Preview Card (20dp rounded corners, Sentry-inspired)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(20.dp))
                .border(1.dp, BentoBorder, RoundedCornerShape(20.dp))
                .background(Color.Black)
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
                        hubPreviewRef = this
                        onAttachPreview(this)
                    }
                },
                update = { pv ->
                    pv.scaleX = if (config.mirrorEnabled) -1f else 1f
                    if (hubPreviewRef !== pv) {
                        hubPreviewRef = pv
                        onAttachPreview(pv)
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            // Bottom subtle vignette
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(listOf(Color.Transparent, Color(0xBB0B0D0C)))
                    )
            )

            // Pulsing Live Badge (top-right)
            val pulse = rememberInfiniteTransition(label = "liveDot")
            val dotAlpha by pulse.animateFloat(
                initialValue = 1f,
                targetValue = if (telemetry.isStreaming) 0.35f else 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(750, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "dotAlpha"
            )

            GlassPill(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .alpha(dotAlpha)
                            .clip(CircleShape)
                            .background(if (telemetry.isStreaming) LiveRed else Color(0xFF64748B))
                    )
                    Text(
                        text = if (telemetry.isStreaming) "Live" else "Preview",
                        style = MaterialTheme.typography.labelMedium,
                        color = TextPrimary
                    )
                }
            }

            // Bottom-left resolution & FPS badge
            GlassPill(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(
                    text = "${config.resolution.label} • ${if (telemetry.isStreaming) telemetry.activeFps else config.targetFps} FPS",
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = TextPrimary
                )
            }

            // Bottom-right quick actions (Mic Mute + Expand Fullscreen)
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MiniPreviewActionButton(
                    icon = if (config.micMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    active = !config.micMuted,
                    onClick = onToggleMicMute
                )
                MiniPreviewActionButton(
                    icon = Icons.Rounded.Fullscreen,
                    active = false,
                    onClick = onOpenFullCamera
                )
            }
        }

        // Connection Mode Segmented Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF161918))
                .border(1.dp, BentoBorder, RoundedCornerShape(18.dp))
                .padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ConnectionMode.entries.forEach { mode ->
                val selected = config.connectionMode == mode
                val bg by animateColorAsState(
                    targetValue = if (selected) LimeAccent else Color.Transparent,
                    label = "modeBg"
                )
                val fg by animateColorAsState(
                    targetValue = if (selected) ObsidianBg else TextSecondary,
                    label = "modeFg"
                )

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(bg)
                        .clickable { onConnectionModeChanged(mode) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (mode == ConnectionMode.WIFI_LAN) {
                            Icons.Rounded.Wifi
                        } else {
                            Icons.Rounded.Usb
                        },
                        contentDescription = null,
                        tint = fg,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = mode.label,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = fg
                    )
                }
            }
        }

        // IP & Port Hero Card with real ZXing QR Code
        BentoCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (config.connectionMode == ConnectionMode.WIFI_LAN) {
                        "Stream Endpoint (LAN)"
                    } else {
                        "Stream Endpoint (USB ADB)"
                    },
                    style = MaterialTheme.typography.titleMedium
                )
                CodecBadge(label = "PORT ${config.port}")
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // QR Code Container
                Box(
                    modifier = Modifier
                        .size(124.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(TextPrimary)
                        .padding(6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "Scan to open PrismCam stream",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                // URL & Copy Controls
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Scan QR or paste into PC client / browser",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF0E1110))
                            .border(1.dp, BentoBorder, RoundedCornerShape(14.dp))
                            .clickable {
                                copyToClipboard(context, "PrismCam URL", streamUrl)
                                copied = true
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = streamUrl,
                            style = MaterialTheme.typography.bodySmall.tabular().copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = LimeAccent,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (copied) LimeAccent else BentoControlInactive)
                            .border(1.dp, if (copied) LimeAccent else BentoBorder, RoundedCornerShape(12.dp))
                            .clickable {
                                copyToClipboard(context, "PrismCam URL", streamUrl)
                                copied = true
                            },
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = "Copy URL",
                            tint = if (copied) ObsidianBg else TextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (copied) "Copied URL" else "Copy URL",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (copied) ObsidianBg else TextPrimary
                        )
                    }
                }
            }

            // USB ADB Forwarding Helper
            if (config.connectionMode == ConnectionMode.USB_ADB) {
                Spacer(modifier = Modifier.height(14.dp))
                val adbCmd = "adb forward tcp:${config.port} tcp:${config.port}"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF0E1110))
                        .border(1.dp, BentoBorder, RoundedCornerShape(12.dp))
                        .clickable {
                            copyToClipboard(context, "ADB Forward", adbCmd)
                            copiedAdb = true
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = adbCmd,
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = TextPrimary,
                        maxLines = 1
                    )
                    Text(
                        text = if (copiedAdb) "COPIED" else "COPY",
                        style = MaterialTheme.typography.labelSmall,
                        color = LimeAccent
                    )
                }
            }
        }

        // Client Status Tile
        BentoCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(18.dp)
        ) {
            val isConnected = telemetry.connectedClients > 0
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isConnected) Color(0x26A3E635) else BentoControlInactive)
                            .border(
                                1.dp,
                                if (isConnected) Color(0x66A3E635) else BentoBorder,
                                RoundedCornerShape(14.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Devices,
                            contentDescription = null,
                            tint = if (isConnected) LimeAccent else TextSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (isConnected) LimeAccent else Color(0xFF64748B))
                            )
                            Text(
                                text = if (isConnected) "Connected" else "Waiting for PC...",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (isConnected) {
                                "Client: ${telemetry.lastClientIp ?: "Active"} • ${telemetry.connectedClients} stream(s)"
                            } else {
                                "Server listening on port ${config.port}"
                            },
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = TextSecondary
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = if (isConnected || telemetry.isStreaming) "${telemetry.activeFps} FPS" else "-- FPS",
                        style = MaterialTheme.typography.titleMedium.tabular(),
                        color = if (isConnected) LimeAccent else TextSecondary
                    )
                    Text(
                        text = "${String.format("%.1f", telemetry.bitrateMbps)} Mbps",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniPreviewActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(if (active) Color(0xCC161918) else GlassOverlay)
            .border(1.dp, if (active) LimeAccent else GlassBorder, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) LimeAccent else TextPrimary,
            modifier = Modifier.size(17.dp)
        )
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}
