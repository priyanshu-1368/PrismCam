package com.prismcam.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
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
import com.prismcam.app.model.ConnectionMode
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamSource
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.ui.components.BentoCard
import com.prismcam.app.ui.components.CodecBadge
import com.prismcam.app.ui.theme.LocalPrismColors
import com.prismcam.app.ui.theme.tabular
import com.prismcam.app.util.QrCodeGenerator
import kotlinx.coroutines.delay

@Composable
fun HubScreen(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onConnectionModeChanged: (ConnectionMode) -> Unit,
    onSourceChanged: (StreamSource) -> Unit,
    onOpenSettings: () -> Unit,
    onToggleMicMute: () -> Unit,
    onOpenViewfinder: () -> Unit,
    onEndLive: () -> Unit,
    onResumeServer: () -> Unit,
    onStopScreenShare: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPrismColors.current
    val context = LocalContext.current
    val droidCamUrl = remember(telemetry.localIp, config.port, config.connectionMode, config.codec) {
        telemetry.droidCamUrl(config.port, config.connectionMode, config.codec)
    }
    val webUrl = remember(telemetry.localIp, config.webControlPort, config.connectionMode, config.webLocalhostOnly) {
        telemetry.webControlUrl(config.webControlPort, config.connectionMode, config.webLocalhostOnly)
    }
    val qrBitmap = remember(droidCamUrl) {
        QrCodeGenerator.generate(droidCamUrl, sizePx = 420)
    }

    var copied by remember { mutableStateOf(false) }
    var copiedWeb by remember { mutableStateOf(false) }
    var copiedAdb by remember { mutableStateOf(false) }
    var revealWebPin by remember { mutableStateOf(false) }

    LaunchedEffect(copied) { if (copied) { delay(1800L); copied = false } }
    LaunchedEffect(copiedWeb) { if (copiedWeb) { delay(1800L); copiedWeb = false } }
    LaunchedEffect(copiedAdb) { if (copiedAdb) { delay(1800L); copiedAdb = false } }

    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 14.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header Row (Settings icon in top-right corner, auto IP via NetworkCallback)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("PrismCam Hub", style = MaterialTheme.typography.headlineSmall, color = palette.textPrimary)
                Text("v4.2 • DroidCam + Camera2", style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
            }
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(palette.surface.copy(alpha = 0.85f))
                    .border(1.dp, palette.border, CircleShape)
                    .clickable(onClick = onOpenSettings),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Settings, contentDescription = "Settings", tint = palette.textPrimary, modifier = Modifier.size(21.dp))
            }
        }

        // Thermal / Low-Battery Warning Banner
        if (config.thermalWarningEnabled && telemetry.isThermalWarning) {
            BentoCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 18.dp,
                containerColor = Color(0xFF2B1C14),
                borderColor = Color(0xFFF59E0B),
                contentPadding = PaddingValues(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(20.dp))
                    Text(
                        text = "Warning: ${String.format("%.1f", telemetry.temperatureC)}°C • Battery ${telemetry.batteryPercent}%. Use OLED Blackout while streaming.",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = palette.textPrimary
                    )
                }
            }
        }

        // Stream Source Switcher: Camera | Screen Share
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(18.dp))
                .padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StreamSource.entries.forEach { src ->
                val selected = config.source == src
                val bg by animateColorAsState(if (selected) palette.accent else Color.Transparent, label = "srcBg")
                val fg by animateColorAsState(if (selected) palette.accentText else palette.textSecondary, label = "srcFg")
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(bg)
                        .clickable { onSourceChanged(src) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (src == StreamSource.CAMERA) Icons.Rounded.Videocam else Icons.Rounded.ScreenShare,
                        contentDescription = null,
                        tint = fg,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = src.label,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = fg
                    )
                }
            }
        }

        // Standby / Live / Paused Status Card (Sensor OFF when idle; End Live pauses server)
        StandbyStatusCard(
            config = config,
            telemetry = telemetry,
            onToggleMicMute = onToggleMicMute,
            onOpenViewfinder = onOpenViewfinder,
            onEndLive = onEndLive,
            onResumeServer = onResumeServer,
            onStopScreenShare = onStopScreenShare
        )

        // Connection Mode Segmented Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(18.dp))
                .padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ConnectionMode.entries.forEach { mode ->
                val selected = config.connectionMode == mode
                val bg by animateColorAsState(if (selected) palette.accent else Color.Transparent, label = "modeBg")
                val fg by animateColorAsState(if (selected) palette.accentText else palette.textSecondary, label = "modeFg")
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(bg)
                        .clickable { onConnectionModeChanged(mode) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (mode == ConnectionMode.WIFI_LAN) Icons.Rounded.Wifi else Icons.Rounded.Usb,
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

        // DroidCam Endpoint Card (Wi-Fi IP + editable Port 4747 + Copy URL + QR Code)
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (config.connectionMode == ConnectionMode.WIFI_LAN) "DroidCam Endpoint (LAN)" else "DroidCam Endpoint (USB ADB)",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary
                )
                CodecBadge(label = "${config.codec.shortLabel} • ${config.port}")
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(116.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White)
                        .padding(6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "Scan PrismCam URL",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.bg.copy(alpha = 0.72f))
                            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = if (config.connectionMode == ConnectionMode.WIFI_LAN) "Wi-Fi IP" else "USB Host",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary
                        )
                        Text(
                            text = if (config.connectionMode == ConnectionMode.WIFI_LAN) telemetry.localIp else "127.0.0.1",
                            style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold),
                            color = palette.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.bg.copy(alpha = 0.72f))
                            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenSettings)
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Port", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                            Text(
                                text = "${config.port}",
                                style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold),
                                color = palette.textPrimary,
                                maxLines = 1
                            )
                        }
                        Text(
                            text = "EDIT",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.accent
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (copied) palette.accent else Color(0xFF232826))
                            .border(1.dp, if (copied) palette.accent else palette.border, RoundedCornerShape(12.dp))
                            .clickable {
                                copyToClipboard(context, "PrismCam URL", droidCamUrl)
                                copied = true
                                Toast.makeText(context, "DroidCam URL copied", Toast.LENGTH_SHORT).show()
                            },
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = "Copy URL",
                            tint = if (copied) palette.accentText else palette.textPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (copied) "Copied URL" else "Copy URL",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (copied) palette.accentText else palette.textPrimary
                        )
                    }
                }
            }

            if (config.connectionMode == ConnectionMode.USB_ADB) {
                Spacer(modifier = Modifier.height(12.dp))
                val adbCmd = "adb forward tcp:${config.port} tcp:${config.port} && adb forward tcp:${config.webControlPort} tcp:${config.webControlPort}"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.bg)
                        .border(1.dp, palette.border, RoundedCornerShape(12.dp))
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
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Text(if (copiedAdb) "COPIED" else "COPY", style = MaterialTheme.typography.labelSmall, color = palette.accent)
                }
            }
        }

        // Offline Web Control Studio Card (strictly hidden when Web Control is OFF)
        if (config.webControlEnabled) {
            BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.accent.copy(alpha = 0.14f))
                                .border(1.dp, palette.accent.copy(alpha = 0.35f), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Language, contentDescription = null, tint = palette.accent, modifier = Modifier.size(20.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (config.webLocalhostOnly) "Web Control (USB Localhost)" else "Web Control Studio",
                                style = MaterialTheme.typography.titleSmall,
                                color = palette.textPrimary
                            )
                            Text(
                                text = webUrl,
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                color = palette.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(
                            modifier = Modifier
                                .height(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (copiedWeb) palette.accent else Color(0xFF232826))
                                .border(1.dp, if (copiedWeb) palette.accent else palette.border, RoundedCornerShape(10.dp))
                                .clickable {
                                    copyToClipboard(context, "Web Control URL", webUrl)
                                    copiedWeb = true
                                    Toast.makeText(context, "Web Control URL copied", Toast.LENGTH_SHORT).show()
                                }
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (copiedWeb) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = "Copy Web Control URL",
                                tint = if (copiedWeb) palette.accentText else palette.textPrimary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = if (copiedWeb) "Copied" else "Copy",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (copiedWeb) palette.accentText else palette.textPrimary
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.bg)
                            .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                            .clickable { revealWebPin = !revealWebPin }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (revealWebPin) "PIN: ${telemetry.webPin}" else "PIN: •••••• (tap to reveal)",
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            color = if (revealWebPin) palette.accent else palette.textSecondary
                        )
                        Icon(
                            imageVector = if (revealWebPin) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = "Reveal PIN",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // Client Status Tile
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            val isConnected = telemetry.connectedClients > 0
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isConnected) palette.accent.copy(alpha = 0.16f) else Color(0xFF232826))
                        .border(1.dp, if (isConnected) palette.accent.copy(alpha = 0.45f) else palette.border, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Devices,
                        contentDescription = null,
                        tint = if (isConnected) palette.accent else palette.textSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (isConnected) palette.accent else Color(0xFF64748B))
                        )
                        Text(
                            text = if (isConnected) "PC Connected" else "Waiting for PC...",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (isConnected) {
                            "${telemetry.lastClientIp ?: "Active"} • ${telemetry.activeCodec.shortLabel}${if (telemetry.isHdrActive) " HDR" else ""}"
                        } else {
                            "mDNS + port ${config.port} ready"
                        },
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = if (isConnected) "${telemetry.activeFps} FPS" else "0 FPS",
                        style = MaterialTheme.typography.titleMedium.tabular(),
                        color = if (isConnected) palette.accent else palette.textSecondary,
                        maxLines = 1
                    )
                    Text(
                        text = "${String.format("%.1f", telemetry.bitrateMbps)} Mbps",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = palette.textSecondary,
                        maxLines = 1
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
    onOpenViewfinder: () -> Unit,
    onEndLive: () -> Unit,
    onResumeServer: () -> Unit,
    onStopScreenShare: () -> Unit
) {
    val palette = LocalPrismColors.current
    val pulse = rememberInfiniteTransition(label = "standbyPulse")
    val dotAlpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(animation = tween(1100, easing = FastOutSlowInEasing), repeatMode = RepeatMode.Reverse),
        label = "standbyDotAlpha"
    )
    val isScreen = config.source == StreamSource.SCREEN
    val isPaused = telemetry.isServerPaused
    val isLive = telemetry.isStreaming || telemetry.connectedClients > 0
    val statusColor = when {
        isLive -> palette.liveRed
        isPaused -> Color(0xFFF59E0B)
        telemetry.isServerRunning -> palette.accent
        else -> Color(0xFF64748B)
    }

    BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .alpha(if (isLive || isPaused) 1f else dotAlpha)
                        .clip(CircleShape)
                        .background(statusColor)
                )
                Text(
                    text = when {
                        isLive && isScreen -> "Screen Share Live"
                        isLive -> "Streaming Headless • Live"
                        isPaused -> "Server Paused"
                        telemetry.isScreenSharing -> "Screen Share Active"
                        isScreen -> "Screen Share Standby"
                        telemetry.isServerRunning -> "Ready • Waiting for PC"
                        else -> "Starting listener..."
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(statusColor.copy(alpha = 0.14f))
                    .border(1.dp, statusColor.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    Icons.Rounded.BatterySaver,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = when {
                        isLive -> "LIVE"
                        isPaused -> "PAUSED"
                        telemetry.isScreenSharing -> "SHARING"
                        else -> "SENSOR OFF"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        val resText = if (isScreen) "${telemetry.screenWidth}x${telemetry.screenHeight}" else config.resolutionLabel
        Text(
            text = if (isPaused) {
                "Tap \"Go Ready\" to allow PC connections again"
            } else {
                "$resText • ${config.targetFps} FPS • ${config.codec.shortLabel}${if (config.hdrEnabled && config.codec.name == "HEVC") " HDR" else ""}  |  ${telemetry.batteryPercent}% • ${String.format("%.1f", telemetry.temperatureC)}°C"
            },
            style = MaterialTheme.typography.bodySmall.tabular(),
            color = palette.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(16.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isPaused) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.accent)
                        .clickable(onClick = onResumeServer),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = palette.accentText, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Go Ready / Start Listening",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = palette.accentText,
                        maxLines = 1
                    )
                }
            } else if (telemetry.isScreenSharing && !isLive) {
                Row(
                    modifier = Modifier
                        .height(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF232826))
                        .border(1.dp, if (config.micMuted) palette.border else palette.accent.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                        .clickable(onClick = onToggleMicMute)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = if (config.micMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                        contentDescription = "Toggle microphone",
                        tint = if (config.micMuted) palette.textSecondary else palette.accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.liveRed)
                        .clickable(onClick = onStopScreenShare),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Rounded.StopCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("End Live", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), color = Color.White)
                }
            } else if (isLive) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.accent)
                        .clickable(onClick = onOpenViewfinder),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = if (isScreen) Icons.Rounded.ScreenShare else Icons.Rounded.Videocam,
                        contentDescription = null,
                        tint = palette.accentText,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isScreen) "Screen Active" else "Open Viewfinder",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = palette.accentText,
                        maxLines = 1
                    )
                }
                Row(
                    modifier = Modifier
                        .height(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.liveRed)
                        .clickable(onClick = onEndLive)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Rounded.StopCircle, contentDescription = "End Live", tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("End Live", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), color = Color.White)
                }
            } else {
                Row(
                    modifier = Modifier
                        .height(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF232826))
                        .border(1.dp, if (config.micMuted) palette.border else palette.accent.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                        .clickable(onClick = onToggleMicMute)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = if (config.micMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                        contentDescription = "Toggle microphone",
                        tint = if (config.micMuted) palette.textSecondary else palette.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (config.micMuted) "Mic Off" else "Mic On",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (config.micMuted) palette.textSecondary else palette.textPrimary
                    )
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.accent)
                        .clickable(onClick = onOpenViewfinder),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = if (isScreen) Icons.Rounded.ScreenShare else Icons.Rounded.Videocam,
                        contentDescription = null,
                        tint = palette.accentText,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isScreen) "Start Screen Share" else "Open Viewfinder",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = palette.accentText
                    )
                }
            }
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}
