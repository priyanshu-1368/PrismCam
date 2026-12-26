package com.prismcam.app.ui.screens

import android.widget.Toast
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prismcam.app.model.BitratePreset
import com.prismcam.app.model.FocusMode
import com.prismcam.app.model.PrismThemeId
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamResolution
import com.prismcam.app.model.StreamSource
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.model.VideoCodec
import com.prismcam.app.ui.components.BentoCard
import com.prismcam.app.ui.components.CodecBadge
import com.prismcam.app.ui.components.LimeToggleSwitch
import com.prismcam.app.ui.components.SelectablePillButton
import com.prismcam.app.ui.theme.LocalPrismColors
import com.prismcam.app.ui.theme.tabular
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onSourceChanged: (StreamSource) -> Unit,
    onWebControlChanged: (Boolean, Int) -> Boolean,
    onUpdateConfig: ((StreamConfig) -> StreamConfig) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPrismColors.current
    val context = LocalContext.current
    val isScreen = config.source == StreamSource.SCREEN
    val supportsManualFocus = telemetry.minFocusDistance > 0f

    var customWDraft by remember(config.activeWidth) { mutableStateOf(config.activeWidth.toString()) }
    var customHDraft by remember(config.activeHeight) { mutableStateOf(config.activeHeight.toString()) }
    var webPortDraft by remember(config.webControlPort) { mutableStateOf(config.webControlPort.toString()) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 14.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, color = palette.textPrimary)
        Text("PrismCam v4.0 • Swipe right for Hub", style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)

        // 1. Stream Source
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            Text("Stream Source", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
            Spacer(modifier = Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StreamSource.entries.forEach { src ->
                    SelectablePillButton(
                        text = src.label,
                        selected = config.source == src,
                        onClick = { onSourceChanged(src) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            if (isScreen) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Screen Share active (${telemetry.screenWidth}x${telemetry.screenHeight}). Camera-only controls are hidden.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
            }
        }

        // 2. Video Format & Dynamic Encoding Controls (MJPEG / AVC / HEVC+HDR)
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Video Format & Encoding", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
                CodecBadge(label = config.codec.shortLabel)
            }
            Spacer(modifier = Modifier.height(12.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VideoCodec.entries.forEach { codec ->
                    val enabled = codec != VideoCodec.HEVC || telemetry.hevcSupported
                    SelectablePillButton(
                        text = codec.shortLabel,
                        selected = config.codec == codec,
                        enabled = enabled,
                        onClick = {
                            onUpdateConfig {
                                it.copy(
                                    codec = codec,
                                    hdrEnabled = if (codec == VideoCodec.HEVC) it.hdrEnabled else false
                                )
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Dynamic codec-specific controls:
            // - MJPEG -> JPEG Quality (50–100%, default 85%) ONLY
            // - AVC   -> Bitrate (Auto + 8/16/28/45/60 Mbps + slider) ONLY
            // - HEVC  -> Bitrate + HLG10 HDR toggle (Android 13+ & hardware gated)
            when (config.codec) {
                VideoCodec.MJPEG -> {
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("JPEG Quality", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
                        Text("${config.jpegQuality}%", style = MaterialTheme.typography.labelMedium.tabular(), color = palette.accent)
                    }
                    Slider(
                        value = config.jpegQuality.toFloat(),
                        onValueChange = { v -> onUpdateConfig { it.copy(jpegQuality = v.roundToInt().coerceIn(50, 100)) } },
                        valueRange = 50f..100f,
                        colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent, inactiveTrackColor = Color(0xFF2B312E))
                    )
                }
                VideoCodec.H264, VideoCodec.HEVC -> {
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Bitrate", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
                        Text(
                            text = if (config.bitrateAuto) "Auto" else "${config.bitrateMbps} Mbps",
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            color = palette.accent
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        BitratePreset.entries.forEach { preset ->
                            val selected = (preset == BitratePreset.AUTO && config.bitrateAuto) ||
                                (!config.bitrateAuto && config.bitrateMbps == preset.mbps)
                            SelectablePillButton(
                                text = preset.label,
                                selected = selected,
                                onClick = {
                                    onUpdateConfig {
                                        if (preset == BitratePreset.AUTO) it.copy(bitrateAuto = true)
                                        else it.copy(bitrateAuto = false, bitrateMbps = preset.mbps)
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                height = 34.dp
                            )
                        }
                    }
                    Slider(
                        value = config.bitrateMbps.toFloat(),
                        onValueChange = { v ->
                            onUpdateConfig { it.copy(bitrateAuto = false, bitrateMbps = v.roundToInt().coerceIn(2, 60)) }
                        },
                        valueRange = 2f..60f,
                        colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent, inactiveTrackColor = Color(0xFF2B312E))
                    )

                    if (config.codec == VideoCodec.HEVC) {
                        Spacer(modifier = Modifier.height(8.dp))
                        val hdrCanEnable = telemetry.hdrSupported && !isScreen
                        SettingsToggleRow(
                            title = "HLG10 HDR (10-bit)",
                            subtitle = telemetry.hdrStatusNote.ifEmpty {
                                if (hdrCanEnable) "Disables local preview while active" else "Unsupported on this device"
                            },
                            checked = config.hdrEnabled && hdrCanEnable,
                            enabled = hdrCanEnable,
                            onCheckedChange = { on -> onUpdateConfig { it.copy(hdrEnabled = on) } }
                        )
                    }
                }
            }
        }

        // 3. Camera-Only: Lens, Resolution (with Custom WxH), High-FPS
        if (!isScreen) {
            BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
                Text("Camera, Resolution & High-FPS", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
                if (telemetry.availableLenses.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("Camera Lens", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
                    Spacer(modifier = Modifier.height(6.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        telemetry.availableLenses.chunked(2).forEach { pair ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                pair.forEach { lens ->
                                    val selected = config.selectedCameraId == lens.id ||
                                        (config.selectedCameraId == "back" && lens.facing == "back" && lens == telemetry.availableLenses.firstOrNull { it.facing == "back" })
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(38.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (selected) palette.accent else Color(0xFF232826))
                                            .border(1.dp, if (selected) palette.accent else palette.border, RoundedCornerShape(10.dp))
                                            .clickable {
                                                onUpdateConfig {
                                                    it.copy(
                                                        selectedCameraId = lens.id,
                                                        useFrontCamera = lens.facing == "front",
                                                        torchEnabled = if (lens.facing == "front") false else it.torchEnabled
                                                    )
                                                }
                                            }
                                            .padding(horizontal = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = lens.displayName,
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
                                            color = if (selected) palette.accentText else palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Text("Resolution Preset", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StreamResolution.entries.forEach { res ->
                        SelectablePillButton(
                            text = res.label,
                            selected = !config.useCustomResolution && config.resolution == res,
                            onClick = {
                                customWDraft = res.width.toString()
                                customHDraft = res.height.toString()
                                onUpdateConfig { it.copy(resolution = res, useCustomResolution = false, customWidth = res.width, customHeight = res.height) }
                            },
                            modifier = Modifier.weight(1f),
                            height = 36.dp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CompactNumField(value = customWDraft, label = "W", onValueChange = { customWDraft = it.filter(Char::isDigit).take(4) }, modifier = Modifier.weight(1f))
                    Text("×", style = MaterialTheme.typography.titleMedium, color = palette.textSecondary)
                    CompactNumField(value = customHDraft, label = "H", onValueChange = { customHDraft = it.filter(Char::isDigit).take(4) }, modifier = Modifier.weight(1f))
                    Box(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.accent)
                            .clickable {
                                val w = StreamResolution.alignTo16(customWDraft.toIntOrNull() ?: 1920, 320, 3840)
                                val h = StreamResolution.alignTo16(customHDraft.toIntOrNull() ?: 1080, 240, 2160)
                                customWDraft = w.toString()
                                customHDraft = h.toString()
                                val match = StreamResolution.fromDimensions(w, h)
                                onUpdateConfig {
                                    if (match != null) it.copy(resolution = match, useCustomResolution = false, customWidth = w, customHeight = h)
                                    else it.copy(useCustomResolution = true, customWidth = w, customHeight = h)
                                }
                                Toast.makeText(context, "Set ${w}x${h} (aligned x16)", Toast.LENGTH_SHORT).show()
                            }
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Apply", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = palette.accentText)
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Target FPS", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
                    Text(
                        text = buildString {
                            append("HW Max: ${telemetry.activeMaxFps}")
                            if (telemetry.highSpeedMaxFps > 60) append(" (HS ${telemetry.highSpeedMaxFps})")
                        },
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = palette.accent
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(30, 60, 120, 240).forEach { fps ->
                        val supported = fps <= telemetry.activeMaxFps.coerceAtLeast(30)
                        SelectablePillButton(
                            text = "$fps",
                            selected = config.targetFps == fps,
                            enabled = supported,
                            onClick = { onUpdateConfig { it.copy(targetFps = fps) } },
                            modifier = Modifier.weight(1f),
                            height = 36.dp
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

            // 4. Pro Camera & Focus (Camera-only)
            BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
                Text("Pro Camera & Focus", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
                Spacer(modifier = Modifier.height(10.dp))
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
                    Spacer(modifier = Modifier.height(10.dp))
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
                }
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
        }

        // 5. Audio
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            Text("Audio", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
            Spacer(modifier = Modifier.height(10.dp))
            SettingsToggleRow(
                title = "Microphone (OFF by default)",
                subtitle = "Streams AAC 44.1 kHz to DroidCam /v2/audio when enabled",
                checked = !config.micMuted,
                onCheckedChange = { on -> onUpdateConfig { it.copy(micMuted = !on) } }
            )
        }

        // 6. Web Control Server (Offline PC-Client Studio UI)
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Web Control Server", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
                CodecBadge(label = if (telemetry.isWebServerRunning) "PORT ${config.webControlPort}" else "OFF")
            }
            Spacer(modifier = Modifier.height(10.dp))
            SettingsToggleRow(
                title = "Enable Offline Studio Web UI",
                subtitle = "Separate port from DroidCam (${config.port}) — zero FPS impact",
                checked = config.webControlEnabled,
                onCheckedChange = { on -> onWebControlChanged(on, config.webControlPort) }
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CompactNumField(
                    value = webPortDraft,
                    label = "Web Port",
                    onValueChange = { webPortDraft = it.filter(Char::isDigit).take(5) },
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .height(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.accent)
                        .clickable {
                            val p = webPortDraft.toIntOrNull()
                            if (p != null && p in 1024..65535 && p != config.port && onWebControlChanged(config.webControlEnabled, p)) {
                                Toast.makeText(context, "Web Control port set to $p", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "Use 1024–65535 (≠ ${config.port})", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Save Port", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = palette.accentText)
                }
            }
        }

        // 7. Appearance (All 10 Synced Themes, Prism Lime Default)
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
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PrismThemeId.entries.chunked(2).forEach { pair ->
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

        // 8. Battery & Safety
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            Text("Battery & Info", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
            Spacer(modifier = Modifier.height(10.dp))
            SettingsToggleRow(
                title = "Thermal / Low-Battery Warning",
                subtitle = "Warns above 42°C or below 10% and suggests OLED Blackout",
                checked = config.thermalWarningEnabled,
                onCheckedChange = { v -> onUpdateConfig { it.copy(thermalWarningEnabled = v) } }
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "PrismCam v4.0 • Native Camera2 + DroidCam v5 • GPL-3.0 (HandyCam protocol attribution)",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary
            )
        }
    }
}

@Composable
private fun CompactNumField(
    value: String,
    label: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPrismColors.current
    Row(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(palette.bg)
            .border(1.dp, palette.border, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            textStyle = MaterialTheme.typography.titleSmall.tabular().copy(color = palette.textPrimary, fontWeight = FontWeight.Bold),
            cursorBrush = SolidColor(palette.accent),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = LocalPrismColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = if (enabled) palette.textPrimary else palette.textSecondary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
        }
        LimeToggleSwitch(
            checked = checked,
            onCheckedChange = { if (enabled) onCheckedChange(it) }
        )
    }
}
