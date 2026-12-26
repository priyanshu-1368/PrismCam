package com.prismcam.app.ui.screens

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.prismcam.app.model.ConnectionMode
import com.prismcam.app.model.FocusMode
import com.prismcam.app.model.H264BitratePreset
import com.prismcam.app.model.PrismThemeId
import com.prismcam.app.model.QualityPreset
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamResolution
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.model.VideoCodec
import com.prismcam.app.ui.components.BentoCard
import com.prismcam.app.ui.components.CodecBadge
import com.prismcam.app.ui.components.LimeToggleSwitch
import com.prismcam.app.ui.components.SelectablePillButton
import com.prismcam.app.ui.theme.LocalPrismColors
import com.prismcam.app.ui.theme.tabular

@Composable
fun SettingsScreen(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onUpdateConfig: ((StreamConfig) -> StreamConfig) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPrismColors.current
    val isWifi = config.connectionMode == ConnectionMode.WIFI_LAN
    val supportsManualFocus = telemetry.minFocusDistance > 0f

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 14.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, color = palette.textPrimary)
        Text("PrismCam v3.4 • Camera2 • Swipe right for Hub", style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)

        // 1. Video & Stream
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Video & Stream", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
                CodecBadge(label = config.codec.wireName)
            }
            Spacer(modifier = Modifier.height(12.dp))

            Text("Resolution", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
            Spacer(modifier = Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StreamResolution.entries.forEach { res ->
                    val gatedByWifi = isWifi && res.usbOnly
                    val label = if (gatedByWifi) "${res.label}*" else res.label
                    SelectablePillButton(
                        text = label,
                        selected = config.resolution == res,
                        enabled = !gatedByWifi,
                        onClick = {
                            onUpdateConfig { it.copy(resolution = res, jpegQuality = res.defaultQuality) }
                        },
                        modifier = Modifier.weight(1f),
                        height = 38.dp
                    )
                }
            }
            if (isWifi) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "* 1440p & 4K60 are USB Only (Wi-Fi capped at 1080p60).",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text("Frame Rate", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
            Spacer(modifier = Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(24, 30, 60).forEach { fps ->
                    SelectablePillButton(
                        text = "$fps FPS",
                        selected = config.targetFps == fps,
                        onClick = { onUpdateConfig { it.copy(targetFps = fps) } },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text("Video Format / Codec", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
            Spacer(modifier = Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VideoCodec.entries.forEach { codec ->
                    SelectablePillButton(
                        text = if (codec == VideoCodec.H264) "H.264 (HW)" else "MJPEG",
                        selected = config.codec == codec,
                        onClick = { onUpdateConfig { it.copy(codec = codec) } },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("H.264 Bitrate", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
                Text("${config.h264BitrateMbps} Mbps", style = MaterialTheme.typography.labelMedium.tabular(), color = palette.accent)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                H264BitratePreset.entries.forEach { br ->
                    SelectablePillButton(
                        text = br.label,
                        selected = config.h264BitrateMbps == br.mbps,
                        onClick = { onUpdateConfig { it.copy(h264BitrateMbps = br.mbps) } },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text("MJPEG Quality", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
            Spacer(modifier = Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QualityPreset.entries.forEach { preset ->
                    SelectablePillButton(
                        text = preset.label,
                        selected = config.qualityPreset == preset,
                        onClick = { onUpdateConfig { it.copy(qualityPreset = preset, jpegQuality = preset.jpegQuality) } },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            SettingsToggleRow(
                title = "Landscape Orientation Lock",
                subtitle = "Locks phone UI to landscape for desk/tripod mounting",
                checked = config.landscapeLock,
                onCheckedChange = { v -> onUpdateConfig { it.copy(landscapeLock = v) } }
            )
        }

        // 2. Pro Camera & Focus
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            Text("Pro Camera & Focus", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
            Spacer(modifier = Modifier.height(10.dp))
            Text("Focus Mode", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
            Spacer(modifier = Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FocusMode.entries.forEach { mode ->
                    val enabled = mode != FocusMode.MANUAL || supportsManualFocus
                    SelectablePillButton(
                        text = mode.label,
                        selected = config.focusMode == mode,
                        enabled = enabled,
                        onClick = { onUpdateConfig { it.copy(focusMode = mode) } },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (supportsManualFocus) {
                Spacer(modifier = Modifier.height(12.dp))
                val d = config.manualFocusNormalized * telemetry.minFocusDistance
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Manual Focus Distance", style = MaterialTheme.typography.bodySmall, color = palette.textPrimary)
                    Text("${String.format("%.2f", d)} D", style = MaterialTheme.typography.bodySmall.tabular(), color = palette.accent)
                }
                Slider(
                    value = config.manualFocusNormalized,
                    onValueChange = { v -> onUpdateConfig { it.copy(focusMode = FocusMode.MANUAL, manualFocusNormalized = v) } },
                    valueRange = 0f..1f,
                    colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent, inactiveTrackColor = Color(0xFF2B312E))
                )
            } else {
                Spacer(modifier = Modifier.height(6.dp))
                Text("Fixed-focus lens detected (Manual Focus unavailable).", style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Default Exposure (EV)", style = MaterialTheme.typography.bodySmall, color = palette.textPrimary)
                Text("${String.format("%.1f EV", config.exposureEv)}", style = MaterialTheme.typography.bodySmall.tabular(), color = palette.accent)
            }
            Slider(
                value = config.exposureEv,
                onValueChange = { v -> onUpdateConfig { it.copy(exposureEv = v) } },
                valueRange = -2f..2f,
                colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent, inactiveTrackColor = Color(0xFF2B312E))
            )

            SettingsToggleRow(
                title = "Pinch-to-Zoom",
                subtitle = "Allow two-finger zoom directly in viewfinder",
                checked = config.pinchToZoomEnabled,
                onCheckedChange = { v -> onUpdateConfig { it.copy(pinchToZoomEnabled = v) } }
            )
        }

        // 3. Audio
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            Text("Audio", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
            Spacer(modifier = Modifier.height(12.dp))
            SettingsToggleRow(
                title = "Microphone (OFF by default)",
                subtitle = "Stays muted on launch to save battery & privacy",
                checked = !config.micMuted,
                onCheckedChange = { on -> onUpdateConfig { it.copy(micMuted = !on) } }
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(48000 to "48 kHz", 44100 to "44.1 kHz").forEach { (rate, label) ->
                    SelectablePillButton(
                        text = label,
                        selected = config.audioSampleRate == rate,
                        onClick = { onUpdateConfig { it.copy(audioSampleRate = rate) } },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 4. Appearance (All 10 Synced Themes, Prism Lime Default)
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Appearance", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
                CodecBadge(label = config.theme.displayName)
            }
            Spacer(modifier = Modifier.height(12.dp))
            val themes = PrismThemeId.entries
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                themes.chunked(2).forEach { pair ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { t ->
                            val selected = config.theme == t
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) Color(t.accentHex) else Color(t.surfaceHex))
                                    .border(1.dp, if (selected) Color(t.accentHex) else palette.border, RoundedCornerShape(12.dp))
                                    .clickable { onUpdateConfig { it.copy(theme = t) } }
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(if (selected) Color(t.accentTextHex) else Color(t.accentHex))
                                )
                                Text(
                                    text = t.displayName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) Color(t.accentTextHex) else palette.textPrimary,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }

        // 5. Connection & Battery
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            Text("Connection & Battery", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Default Stream Port", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
                Text("${config.port}", style = MaterialTheme.typography.titleSmall.tabular(), color = palette.accent)
            }
            Spacer(modifier = Modifier.height(12.dp))
            SettingsToggleRow(
                title = "Thermal / Low-Battery Warning",
                subtitle = "Warns above 42°C or below 10% and suggests OLED Blackout",
                checked = config.thermalWarningEnabled,
                onCheckedChange = { v -> onUpdateConfig { it.copy(thermalWarningEnabled = v) } }
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "PrismCam v3.4 • Native Camera2 • Android 8–17 • Zero cloud relay",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary
            )
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = LocalPrismColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
        }
        LimeToggleSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
