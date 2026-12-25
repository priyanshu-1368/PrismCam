package com.prismcam.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prismcam.app.model.ConnectionMode
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.ui.components.BentoCard
import com.prismcam.app.ui.components.CodecBadge
import com.prismcam.app.ui.theme.BentoBorder
import com.prismcam.app.ui.theme.BentoControlInactive
import com.prismcam.app.ui.theme.LimeAccent
import com.prismcam.app.ui.theme.ObsidianBg
import com.prismcam.app.ui.theme.TextPrimary
import com.prismcam.app.ui.theme.TextSecondary
import com.prismcam.app.ui.theme.tabular
import com.prismcam.app.util.QrCodeGenerator
import kotlinx.coroutines.delay

/**
 * Battery-first default home screen.
 * CameraX stays 100% UNBOUND while waiting for a PC connection (green camera indicator OFF).
 */
@Composable
fun HubScreen(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onConnectionModeChanged: (ConnectionMode) -> Unit,
    onToggleMicMute: () -> Unit,
    onRefreshIp: () -> Unit,
    onTestCamera: () -> Unit,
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

        // Minimal Battery-First Standby Status Card (NO live camera bound!)
        StandbyStatusCard(
            config = config,
            telemetry = telemetry,
            onToggleMicMute = onToggleMicMute,
            onTestCamera = onTestCamera
        )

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
                        text = "Connect from PrismCam PC Client or browser. Camera auto-starts on connect.",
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
                                text = if (isConnected) "PC Connected" else "Waiting for PC...",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (isConnected) {
                                "Client: ${telemetry.lastClientIp ?: "Active"} • ${telemetry.connectedClients} stream(s)"
                            } else {
                                "HTTP listener active on port ${config.port} (camera idle)"
                            },
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = TextSecondary
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = if (isConnected) "${telemetry.activeFps} FPS" else "0 FPS",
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
private fun StandbyStatusCard(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onToggleMicMute: () -> Unit,
    onTestCamera: () -> Unit
) {
    val pulse = rememberInfiniteTransition(label = "standbyPulse")
    val dotAlpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "standbyDotAlpha"
    )

    BentoCard(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .alpha(dotAlpha)
                        .clip(CircleShape)
                        .background(if (telemetry.isServerRunning) LimeAccent else Color(0xFF64748B))
                )
                Text(
                    text = if (telemetry.isServerRunning) "Ready • Waiting for PC" else "Starting listener...",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0x1FA3E635))
                    .border(1.dp, Color(0x4DA3E635), RoundedCornerShape(10.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.BatterySaver,
                    contentDescription = null,
                    tint = LimeAccent,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = "SENSOR OFF",
                    style = MaterialTheme.typography.labelSmall,
                    color = LimeAccent
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = "${config.resolution.label} • ${config.targetFps} FPS • MJPEG  |  Battery ${telemetry.batteryPercent}%",
            style = MaterialTheme.typography.bodySmall.tabular(),
            color = TextSecondary
        )

        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Mic Mute Toggle Pill
            Row(
                modifier = Modifier
                    .height(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(BentoControlInactive)
                    .border(1.dp, if (config.micMuted) BentoBorder else Color(0x66A3E635), RoundedCornerShape(14.dp))
                    .clickable(onClick = onToggleMicMute)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = if (config.micMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    contentDescription = "Toggle microphone",
                    tint = if (config.micMuted) TextSecondary else LimeAccent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = if (config.micMuted) "Mic Off" else "Mic Ready",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (config.micMuted) TextSecondary else TextPrimary
                )
            }

            // Optional Test Camera Button (binds preview-only temporarily)
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(LimeAccent)
                    .clickable(onClick = onTestCamera),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Videocam,
                    contentDescription = null,
                    tint = ObsidianBg,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Test Camera",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = ObsidianBg
                )
            }
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}
