package com.prismcam.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Save
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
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
import androidx.compose.animation.animateColorAsState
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
import com.prismcam.app.ui.theme.LocalPrismColors
import com.prismcam.app.ui.theme.tabular
import com.prismcam.app.util.QrCodeGenerator
import kotlinx.coroutines.delay

@Composable
fun HubScreen(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onConnectionModeChanged: (ConnectionMode) -> Unit,
    onPortChanged: (Int) -> Boolean,
    onToggleMicMute: () -> Unit,
    onRefreshIp: () -> Unit,
    onTestCamera: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPrismColors.current
    val context = LocalContext.current
    val streamUrl = remember(telemetry.localIp, config.port, config.connectionMode, config.codec) {
        telemetry.streamUrl(config.port, config.connectionMode, config.codec)
    }
    val qrBitmap = remember(streamUrl) {
        QrCodeGenerator.generate(streamUrl, sizePx = 420)
    }

    var copied by remember { mutableStateOf(false) }
    var copiedAdb by remember { mutableStateOf(false) }
    var editingPort by remember { mutableStateOf(false) }
    var portDraft by remember(config.port) { mutableStateOf(config.port.toString()) }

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

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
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
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "PrismCam Hub", style = MaterialTheme.typography.headlineSmall, color = palette.textPrimary)
                Text(text = "v3.4 • Camera2 • Swipe left for Settings", style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
            }
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(palette.surface)
                    .border(1.dp, palette.border, CircleShape)
                    .clickable(onClick = onRefreshIp),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh IP", tint = palette.textPrimary, modifier = Modifier.size(20.dp))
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

        // Battery-First Standby Card (NO live camera bound!)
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
                        .height(42.dp)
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

        // IP & Port Hero Card with real ZXing QR Code
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (config.connectionMode == ConnectionMode.WIFI_LAN) "Stream Endpoint (LAN)" else "Stream Endpoint (USB ADB)",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary
                )
                CodecBadge(label = "${config.codec.wireName} • ${config.port}")
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(120.dp)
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
                    // Clean Wi-Fi IP field (NO raw http:// URL on card!)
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

                    // Editable Port field with inline Edit / Save
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.bg.copy(alpha = 0.72f))
                            .border(1.dp, if (editingPort) palette.accent else palette.border, RoundedCornerShape(12.dp))
                            .padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Port",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.textSecondary
                            )
                            if (editingPort) {
                                BasicTextField(
                                    value = portDraft,
                                    onValueChange = { raw ->
                                        portDraft = raw.filter { it.isDigit() }.take(5)
                                    },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    textStyle = MaterialTheme.typography.titleSmall.tabular().copy(
                                        color = palette.textPrimary,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    cursorBrush = SolidColor(palette.accent)
                                )
                            } else {
                                Text(
                                    text = "${config.port}",
                                    style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold),
                                    color = palette.textPrimary,
                                    maxLines = 1
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (editingPort) palette.accent else Color(0xFF232826))
                                .clickable {
                                    if (editingPort) {
                                        val parsed = portDraft.toIntOrNull()
                                        if (parsed != null && parsed in 1024..65535) {
                                            val ok = onPortChanged(parsed)
                                            if (ok) {
                                                editingPort = false
                                                Toast.makeText(context, "Listening on port $parsed", Toast.LENGTH_SHORT).show()
                                            }
                                        } else {
                                            Toast.makeText(context, "Port must be 1024–65535", Toast.LENGTH_SHORT).show()
                                        }
                                    } else {
                                        portDraft = config.port.toString()
                                        editingPort = true
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (editingPort) Icons.Rounded.Save else Icons.Rounded.Edit,
                                contentDescription = if (editingPort) "Save Port" else "Edit Port",
                                tint = if (editingPort) palette.accentText else palette.textPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (copied) palette.accent else Color(0xFF232826))
                            .border(1.dp, if (copied) palette.accent else palette.border, RoundedCornerShape(12.dp))
                            .clickable {
                                copyToClipboard(context, "PrismCam URL", streamUrl)
                                copied = true
                                Toast.makeText(context, "Stream URL copied", Toast.LENGTH_SHORT).show()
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
                Spacer(modifier = Modifier.height(14.dp))
                val adbCmd = "adb forward tcp:${config.port} tcp:${config.port}"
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
                    Text(text = if (copiedAdb) "COPIED" else "COPY", style = MaterialTheme.typography.labelSmall, color = palette.accent)
                }
            }
        }

        // Fixed Client Status Tile — ZERO overlap between status text and FPS/Mbps readout
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            val isConnected = telemetry.connectedClients > 0
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isConnected) palette.accent.copy(alpha = 0.16f) else Color(0xFF232826))
                        .border(
                            1.dp,
                            if (isConnected) palette.accent.copy(alpha = 0.45f) else palette.border,
                            RoundedCornerShape(14.dp)
                        ),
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

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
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
                            "Client: ${telemetry.lastClientIp ?: "Active"} (${telemetry.connectedClients})"
                        } else {
                            "Port ${config.port} listening • idle"
                        },
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.Center
                ) {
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
    onTestCamera: () -> Unit
) {
    val palette = LocalPrismColors.current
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
                        .alpha(dotAlpha)
                        .clip(CircleShape)
                        .background(if (telemetry.isServerRunning) palette.accent else Color(0xFF64748B))
                )
                Text(
                    text = if (telemetry.isServerRunning) "Ready • Waiting for PC" else "Starting listener...",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.accent.copy(alpha = 0.14f))
                    .border(1.dp, palette.accent.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(Icons.Rounded.BatterySaver, contentDescription = null, tint = palette.accent, modifier = Modifier.size(13.dp))
                Text(text = "SENSOR OFF", style = MaterialTheme.typography.labelSmall, color = palette.accent)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "${config.resolution.label} • ${config.targetFps} FPS • ${config.codec.wireName}  |  ${telemetry.batteryPercent}% • ${String.format("%.1f", telemetry.temperatureC)}°C",
            style = MaterialTheme.typography.bodySmall.tabular(),
            color = palette.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .height(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF232826))
                    .border(
                        1.dp,
                        if (config.micMuted) palette.border else palette.accent.copy(alpha = 0.55f),
                        RoundedCornerShape(14.dp)
                    )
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
                    .clickable(onClick = onTestCamera),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(Icons.Rounded.Videocam, contentDescription = null, tint = palette.accentText, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Test Camera",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = palette.accentText
                )
            }
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}
