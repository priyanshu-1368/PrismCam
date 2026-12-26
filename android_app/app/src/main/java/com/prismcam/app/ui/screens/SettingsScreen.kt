package com.prismcam.app.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.prismcam.app.engine.WireDiagnostics
import com.prismcam.app.model.AntiBandingMode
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

enum class SettingsCategory(val title: String) {
    SOURCE_CAMERA("Source & Camera"),
    VIDEO_FORMAT("Video Format & Quality"),
    NETWORK_WEB("Network & Web Control"),
    AUDIO("Audio"),
    APPEARANCE("Appearance & Controls"),
    DIAGNOSTICS("Diagnostics & Logs")
}

@Composable
fun SettingsScreen(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    selectedCategory: SettingsCategory?,
    hasScreenProjectionConsent: Boolean,
    onSelectCategory: (SettingsCategory?) -> Unit,
    onBack: () -> Unit,
    onSourceChanged: (StreamSource) -> Unit,
    onDroidCamPortChanged: (Int) -> Boolean,
    onMdnsChanged: (Boolean) -> Unit,
    onWebControlChanged: (Boolean, Int, Boolean) -> Boolean,
    onRegenerateWebPin: () -> String,
    onSetCustomWebPin: (String) -> Boolean,
    onRevokeWebSessions: () -> Unit,
    onThemeSelected: (PrismThemeId) -> Unit,
    onResetSettings: () -> Unit,
    onUpdateConfig: ((StreamConfig) -> StreamConfig) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPrismColors.current

    // 100% opaque base background prevents any visual bleed-through across all 10 themes.
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bg)
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp)
    ) {
        // Unified Top Navigation Bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(palette.surface)
                    .border(1.dp, palette.border, CircleShape)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = selectedCategory?.title ?: "Settings",
                    style = MaterialTheme.typography.headlineSmall,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (selectedCategory == null) "PrismCam v4.3 • Tap a category to configure" else "Settings / ${selectedCategory.title}",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        AnimatedContent(
            targetState = selectedCategory,
            transitionSpec = {
                if (targetState != null && initialState == null) {
                    (slideInHorizontally(tween(220)) { it / 4 } + fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(tween(180)) { -it / 6 } + fadeOut(tween(140)))
                } else {
                    (slideInHorizontally(tween(200)) { -it / 6 } + fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(tween(200)) { it / 4 } + fadeOut(tween(140)))
                }
            },
            label = "settingsDrillDown",
            modifier = Modifier.weight(1f).background(palette.bg)
        ) { category ->
            when (category) {
                null -> SettingsCategoryMenu(
                    config = config,
                    telemetry = telemetry,
                    onSelectCategory = onSelectCategory,
                    onResetSettings = onResetSettings
                )
                SettingsCategory.SOURCE_CAMERA -> SourceCameraSubScreen(
                    config = config,
                    telemetry = telemetry,
                    hasScreenProjectionConsent = hasScreenProjectionConsent,
                    onSourceChanged = onSourceChanged,
                    onUpdateConfig = onUpdateConfig
                )
                SettingsCategory.VIDEO_FORMAT -> VideoFormatSubScreen(
                    config = config,
                    telemetry = telemetry,
                    onUpdateConfig = onUpdateConfig
                )
                SettingsCategory.NETWORK_WEB -> NetworkWebSubScreen(
                    config = config,
                    telemetry = telemetry,
                    onDroidCamPortChanged = onDroidCamPortChanged,
                    onMdnsChanged = onMdnsChanged,
                    onWebControlChanged = onWebControlChanged,
                    onRegenerateWebPin = onRegenerateWebPin,
                    onSetCustomWebPin = onSetCustomWebPin,
                    onRevokeWebSessions = onRevokeWebSessions
                )
                SettingsCategory.AUDIO -> AudioSubScreen(
                    config = config,
                    onUpdateConfig = onUpdateConfig
                )
                SettingsCategory.APPEARANCE -> AppearanceControlsSubScreen(
                    config = config,
                    onThemeSelected = onThemeSelected,
                    onUpdateConfig = onUpdateConfig
                )
                SettingsCategory.DIAGNOSTICS -> DiagnosticsSubScreen()
            }
        }
    }
}

@Composable
private fun SettingsCategoryMenu(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onSelectCategory: (SettingsCategory) -> Unit,
    onResetSettings: () -> Unit
) {
    val palette = LocalPrismColors.current
    val diagLogs by WireDiagnostics.logs.collectAsState()
    var showResetDialog by remember { mutableStateOf(false) }

    val lensName = remember(config.selectedCameraId, config.useFrontCamera, telemetry.availableLenses) {
        telemetry.availableLenses.firstOrNull { it.id == config.selectedCameraId }?.displayName
            ?: if (config.useFrontCamera) "Front" else "Back Main"
    }
    val orientationLabel = if (config.landscapeLock) "Landscape" else "Auto"
    val formatSummary = when (config.codec) {
        VideoCodec.MJPEG -> "MJPEG • ${config.resolutionLabel} • ${config.targetFps} FPS • Q${config.jpegQuality}%"
        VideoCodec.H264 -> "H.264 (AVC) • ${config.resolutionLabel} • ${config.targetFps} FPS • ${if (config.bitrateAuto) "Auto" else "${config.bitrateMbps} Mbps"}"
        VideoCodec.HEVC -> "HEVC • ${config.resolutionLabel} • ${config.targetFps} FPS • ${if (config.bitrateAuto) "Auto" else "${config.bitrateMbps} Mbps"}${if (config.hdrEnabled && telemetry.hdrSupported) " • HDR" else ""}"
    }
    val netSummary = if (config.webControlEnabled) {
        val bindTag = if (config.webLocalhostOnly) "Localhost" else ":${config.webControlPort}"
        "Port ${config.port} • Web UI $bindTag (ON)"
    } else {
        "Port ${config.port} • Web Control OFF"
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            containerColor = palette.surface,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            title = { Text("Reset Settings?") },
            text = {
                Text(
                    "Restores camera, video (H.264 1080p60 28 Mbps), network (DroidCam :4747, Web Control OFF, new PIN), and audio (Mic OFF) back to defaults.\n\nYour current theme (${config.theme.displayName}) will be preserved."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showResetDialog = false
                    onResetSettings()
                }) {
                    Text("Reset", color = palette.liveRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text("Cancel", color = palette.accent)
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SettingsCategoryRow(
            icon = Icons.Rounded.Videocam,
            title = SettingsCategory.SOURCE_CAMERA.title,
            subtitle = if (config.source == StreamSource.SCREEN) {
                "Screen Share • ${telemetry.screenWidth}x${telemetry.screenHeight}"
            } else {
                "Camera ($lensName) • $orientationLabel"
            },
            onClick = { onSelectCategory(SettingsCategory.SOURCE_CAMERA) }
        )
        SettingsCategoryRow(
            icon = Icons.Rounded.Tune,
            title = SettingsCategory.VIDEO_FORMAT.title,
            subtitle = formatSummary,
            onClick = { onSelectCategory(SettingsCategory.VIDEO_FORMAT) }
        )
        SettingsCategoryRow(
            icon = Icons.Rounded.Lan,
            title = SettingsCategory.NETWORK_WEB.title,
            subtitle = netSummary,
            onClick = { onSelectCategory(SettingsCategory.NETWORK_WEB) }
        )
        SettingsCategoryRow(
            icon = Icons.Rounded.GraphicEq,
            title = SettingsCategory.AUDIO.title,
            subtitle = if (config.micMuted) "Microphone OFF" else "Microphone ON • AAC 44.1 kHz",
            onClick = { onSelectCategory(SettingsCategory.AUDIO) }
        )
        SettingsCategoryRow(
            icon = Icons.Rounded.Palette,
            title = SettingsCategory.APPEARANCE.title,
            subtitle = "${config.theme.displayName} • Always-Visible HUD",
            onClick = { onSelectCategory(SettingsCategory.APPEARANCE) }
        )
        SettingsCategoryRow(
            icon = Icons.Rounded.BugReport,
            title = SettingsCategory.DIAGNOSTICS.title,
            subtitle = if (diagLogs.isEmpty()) {
                "Live DroidCam Handshake & Hardware FPS"
            } else {
                "${diagLogs.size} events • Live DroidCam Handshake & FPS"
            },
            onClick = { onSelectCategory(SettingsCategory.DIAGNOSTICS) }
        )

        Spacer(modifier = Modifier.height(6.dp))

        // Reset Settings card (preserves selected theme!)
        BentoCard(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showResetDialog = true },
            cornerRadius = 20.dp,
            containerColor = palette.surface,
            borderColor = palette.liveRed.copy(alpha = 0.55f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.liveRed.copy(alpha = 0.14f))
                        .border(1.dp, palette.liveRed.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = null, tint = palette.liveRed, modifier = Modifier.size(22.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Reset Settings", style = MaterialTheme.typography.titleMedium, color = palette.liveRed)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Restore all camera, video, network & audio defaults (keeps your theme)",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "PrismCam v4.3 • Native Camera2 + HandyCam DroidCam Protocol (GPL-3.0)",
            style = MaterialTheme.typography.bodySmall,
            color = palette.textSecondary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

@Composable
private fun SettingsCategoryRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val palette = LocalPrismColors.current
    BentoCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        cornerRadius = 20.dp,
        containerColor = palette.surface,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.accent.copy(alpha = 0.14f))
                    .border(1.dp, palette.accent.copy(alpha = 0.32f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = palette.accent, modifier = Modifier.size(22.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun SourceCameraSubScreen(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    hasScreenProjectionConsent: Boolean,
    onSourceChanged: (StreamSource) -> Unit,
    onUpdateConfig: ((StreamConfig) -> StreamConfig) -> Unit
) {
    val palette = LocalPrismColors.current
    val isScreen = config.source == StreamSource.SCREEN
    val supportsManualFocus = telemetry.minFocusDistance > 0f

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BentoCard(modifier = Modifier.fillMaxWidth(), containerColor = palette.surface, contentPadding = PaddingValues(18.dp)) {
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
        }

        if (isScreen) {
            BentoCard(modifier = Modifier.fillMaxWidth(), containerColor = palette.surface, contentPadding = PaddingValues(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("MediaProjection Status", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
                    CodecBadge(label = if (hasScreenProjectionConsent) "GRANTED" else "NEEDED")
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Display resolution: ${telemetry.screenWidth}x${telemetry.screenHeight}. Camera-only lens, focus, mirror, and EIS options are hidden while Screen Share is active.",
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = palette.textSecondary
                )
                Spacer(modifier = Modifier.height(12.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.accent)
                            .clickable { onSourceChanged(StreamSource.SCREEN) },
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.ScreenShare, contentDescription = null, tint = palette.accentText, modifier = Modifier.size(16.dp))
                            Text(
                                text = if (hasScreenProjectionConsent) "Restart Capture" else "Grant Permission",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = palette.accentText
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF232826))
                            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                            .clickable { onSourceChanged(StreamSource.CAMERA) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Switch to Camera", style = MaterialTheme.typography.labelMedium, color = palette.textPrimary)
                    }
                }
            }
        } else {
            BentoCard(modifier = Modifier.fillMaxWidth(), containerColor = palette.surface, contentPadding = PaddingValues(18.dp)) {
                Text("Camera Lens & Orientation", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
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
                SettingsToggleRow(
                    title = "Default Mirror",
                    subtitle = "Horizontally mirrors the viewfinder preview",
                    checked = config.mirrorEnabled,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(mirrorEnabled = v) } }
                )

                Spacer(modifier = Modifier.height(12.dp))
                SettingsToggleRow(
                    title = "Landscape Orientation Lock",
                    subtitle = "Locks phone UI to landscape for desk/tripod mounting",
                    checked = config.landscapeLock,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(landscapeLock = v) } }
                )

                Spacer(modifier = Modifier.height(14.dp))
                Text("Anti-Banding (Flicker Reduction)", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AntiBandingMode.entries.forEach { ab ->
                        SelectablePillButton(
                            text = ab.label,
                            selected = config.antiBanding == ab,
                            onClick = { onUpdateConfig { it.copy(antiBanding = ab) } },
                            modifier = Modifier.weight(1f),
                            height = 34.dp
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "50 Hz (default) locks shutter speed to eliminate LED/tubelight flicker in India/EU/UK.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.bg)
                        .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.Info, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                    Text(
                        text = "Camera2 EIS is OFF to prevent sensor crop, latency lag, and frame-rate throttling.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
            }

            BentoCard(modifier = Modifier.fillMaxWidth(), containerColor = palette.surface, contentPadding = PaddingValues(18.dp)) {
                Text("Pro Focus & Exposure", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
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
                    Text(String.format("%.1f EV", config.exposureEv), style = MaterialTheme.typography.bodySmall.tabular(), color = palette.accent)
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
    }
}

@Composable
private fun VideoFormatSubScreen(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onUpdateConfig: ((StreamConfig) -> StreamConfig) -> Unit
) {
    val palette = LocalPrismColors.current
    val context = LocalContext.current
    val isScreen = config.source == StreamSource.SCREEN
    var customExpanded by remember(config.useCustomResolution) { mutableStateOf(config.useCustomResolution) }
    var customWDraft by remember(config.activeWidth) { mutableStateOf(config.activeWidth.toString()) }
    var customHDraft by remember(config.activeHeight) { mutableStateOf(config.activeHeight.toString()) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Dynamic Format & Encoding Controls (MJPEG / AVC / HEVC+HDR)
        BentoCard(modifier = Modifier.fillMaxWidth(), containerColor = palette.surface, contentPadding = PaddingValues(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Video Format", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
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

            when (config.codec) {
                VideoCodec.MJPEG -> {
                    Spacer(modifier = Modifier.height(16.dp))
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
                    Spacer(modifier = Modifier.height(16.dp))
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

        // 2. Exact Resolution Presets + Collapsible Custom Size + Hardware-Bounded Target FPS
        BentoCard(modifier = Modifier.fillMaxWidth(), containerColor = palette.surface, contentPadding = PaddingValues(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Resolution & Target FPS", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
                CodecBadge(
                    label = buildString {
                        append("MAX ${telemetry.activeMaxFps}")
                        if (telemetry.highSpeedMaxFps > 60) append(" HS")
                    }
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Resolution", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
                Text(
                    text = "${config.activeWidth}×${config.activeHeight}",
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = palette.accent
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StreamResolution.entries.forEach { res ->
                    SelectablePillButton(
                        text = res.label,
                        selected = !customExpanded && !config.useCustomResolution && config.resolution == res,
                        onClick = {
                            customExpanded = false
                            customWDraft = res.width.toString()
                            customHDraft = res.height.toString()
                            onUpdateConfig {
                                it.copy(
                                    resolution = res,
                                    useCustomResolution = false,
                                    customWidth = res.width,
                                    customHeight = res.height
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                        height = 36.dp
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            SelectablePillButton(
                text = if (config.useCustomResolution) "Custom (${config.activeWidth}×${config.activeHeight})" else "Custom",
                selected = customExpanded || config.useCustomResolution,
                onClick = {
                    if (!customExpanded) {
                        customWDraft = config.activeWidth.toString()
                        customHDraft = config.activeHeight.toString()
                    }
                    customExpanded = !customExpanded
                },
                modifier = Modifier.fillMaxWidth(),
                height = 36.dp
            )

            AnimatedVisibility(
                visible = customExpanded,
                enter = expandVertically(tween(180)) + fadeIn(tween(150)),
                exit = shrinkVertically(tween(160)) + fadeOut(tween(120))
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CompactNumField(customWDraft, "W", { customWDraft = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f))
                    Text("×", style = MaterialTheme.typography.titleMedium, color = palette.textSecondary)
                    CompactNumField(customHDraft, "H", { customHDraft = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f))
                    Box(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.accent)
                            .clickable {
                                val rawW = customWDraft.toIntOrNull() ?: 1920
                                val rawH = customHDraft.toIntOrNull() ?: 1080
                                val w = StreamResolution.alignToEven(maxOf(rawW, rawH), 320, 3840)
                                val h = StreamResolution.alignToEven(minOf(rawW, rawH), 240, 2160)
                                customWDraft = w.toString()
                                customHDraft = h.toString()
                                val match = StreamResolution.fromDimensions(w, h)
                                onUpdateConfig {
                                    if (match != null) {
                                        it.copy(resolution = match, useCustomResolution = false, customWidth = w, customHeight = h)
                                    } else {
                                        it.copy(useCustomResolution = true, customWidth = w, customHeight = h)
                                    }
                                }
                                if (match != null) customExpanded = false
                                Toast.makeText(context, "Set ${w}×${h}", Toast.LENGTH_SHORT).show()
                            }
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Apply", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = palette.accentText)
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Target FPS", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
                Text(
                    text = buildString {
                        append("Regular: ${telemetry.regularMaxFps}")
                        if (telemetry.highSpeedMaxFps > 60) append(" • HS: ${telemetry.highSpeedMaxFps}")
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
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Note: >60 FPS uses high-speed sensor mode and requires bright/DC flicker-free lighting.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary
            )
            if (isScreen) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Screen Share streams at your display resolution (${telemetry.screenWidth}x${telemetry.screenHeight}).",
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = palette.textSecondary
                )
            }
        }
    }
}

@Composable
private fun NetworkWebSubScreen(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onDroidCamPortChanged: (Int) -> Boolean,
    onMdnsChanged: (Boolean) -> Unit,
    onWebControlChanged: (Boolean, Int, Boolean) -> Boolean,
    onRegenerateWebPin: () -> String,
    onSetCustomWebPin: (String) -> Boolean,
    onRevokeWebSessions: () -> Unit
) {
    val palette = LocalPrismColors.current
    val context = LocalContext.current
    var droidPortDraft by remember(config.port) { mutableStateOf(config.port.toString()) }
    var webPortDraft by remember(config.webControlPort) { mutableStateOf(config.webControlPort.toString()) }
    var revealPin by remember { mutableStateOf(false) }
    var customPinDraft by remember { mutableStateOf("") }
    val webUrl = remember(telemetry.localIp, config.webControlPort, config.connectionMode, config.webLocalhostOnly) {
        telemetry.webControlUrl(config.webControlPort, config.connectionMode, config.webLocalhostOnly)
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BentoCard(modifier = Modifier.fillMaxWidth(), containerColor = palette.surface, contentPadding = PaddingValues(18.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("DroidCam Server", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
                CodecBadge(
                    label = when {
                        telemetry.isServerPaused -> "PAUSED"
                        telemetry.isServerRunning -> "PORT ${config.port}"
                        else -> "STOPPED"
                    }
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Current Wi-Fi IP (Auto)", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                    Text(telemetry.localIp, style = MaterialTheme.typography.titleMedium.tabular(), color = palette.accent)
                }
                CopyChip("Copy IP") { copyText(context, "PrismCam IP", telemetry.localIp) }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CompactNumField(droidPortDraft, "Port", { droidPortDraft = it.filter(Char::isDigit).take(5) }, Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .height(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.accent)
                        .clickable {
                            val p = droidPortDraft.toIntOrNull()
                            if (p != null && p in 1024..65535 && p != config.webControlPort && onDroidCamPortChanged(p)) {
                                Toast.makeText(context, "DroidCam listening on port $p", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "Use 1024–65535 (≠ ${config.webControlPort})", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Save Port", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = palette.accentText)
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            SettingsToggleRow(
                title = "mDNS / Auto-Discovery",
                subtitle = "Advertises _droidcamobs._tcp.local. so DroidCam OBS finds your phone automatically",
                checked = config.mdnsEnabled,
                onCheckedChange = onMdnsChanged
            )
        }

        BentoCard(modifier = Modifier.fillMaxWidth(), containerColor = palette.surface, contentPadding = PaddingValues(18.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Web Control Server", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
                CodecBadge(label = if (config.webControlEnabled && telemetry.isWebServerRunning) "PORT ${config.webControlPort}" else "OFF")
            }
            Spacer(modifier = Modifier.height(10.dp))
            SettingsToggleRow(
                title = "Enable Offline Studio Web UI",
                subtitle = if (config.webControlEnabled) {
                    "Protected by PIN + session auth • 5-try 60s lockout"
                } else {
                    "OFF by default — port ${config.webControlPort} is closed with zero overhead"
                },
                checked = config.webControlEnabled,
                onCheckedChange = { on -> onWebControlChanged(on, config.webControlPort, config.webLocalhostOnly) }
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingsToggleRow(
                title = "USB / Localhost Only (127.0.0.1)",
                subtitle = "Blocks Wi-Fi access completely; use adb forward tcp:${config.webControlPort} tcp:${config.webControlPort}",
                checked = config.webLocalhostOnly,
                onCheckedChange = { localOnly ->
                    onWebControlChanged(config.webControlEnabled, config.webControlPort, localOnly)
                }
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CompactNumField(webPortDraft, "Web Port", { webPortDraft = it.filter(Char::isDigit).take(5) }, Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .height(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.accent)
                        .clickable {
                            val p = webPortDraft.toIntOrNull()
                            if (p != null && p in 1024..65535 && p != config.port &&
                                onWebControlChanged(config.webControlEnabled, p, config.webLocalhostOnly)
                            ) {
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

            if (config.webControlEnabled) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.bg)
                        .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = webUrl,
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = palette.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    CopyChip("Copy URL") { copyText(context, "PrismCam Web URL", webUrl) }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Text("Access PIN & Sessions", style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.bg)
                        .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (revealPin) telemetry.webPin else "••••••",
                        style = MaterialTheme.typography.titleMedium.tabular().copy(letterSpacing = 2.sp, fontWeight = FontWeight.Bold),
                        color = palette.accent
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF232826))
                                .clickable { revealPin = !revealPin },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (revealPin) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Toggle PIN visibility",
                                tint = palette.textPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        CopyChip("Copy PIN") { copyText(context, "PrismCam Web PIN", telemetry.webPin) }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CompactTextField(
                        value = customPinDraft,
                        label = "PIN",
                        placeholder = "4–16 chars",
                        onValueChange = { customPinDraft = it.take(16) },
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF232826))
                            .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                            .clickable {
                                if (onSetCustomWebPin(customPinDraft)) {
                                    customPinDraft = ""
                                    revealPin = true
                                    Toast.makeText(context, "Custom PIN set • Sessions revoked", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "PIN must be 4–16 characters", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Set", style = MaterialTheme.typography.labelMedium, color = palette.textPrimary)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF232826))
                            .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                            .clickable {
                                onRegenerateWebPin()
                                revealPin = true
                                Toast.makeText(context, "New PIN generated • Sessions revoked", Toast.LENGTH_SHORT).show()
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, tint = palette.accent, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.size(5.dp))
                        Text("Regenerate PIN", style = MaterialTheme.typography.labelSmall, color = palette.textPrimary, maxLines = 1)
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.liveRed.copy(alpha = 0.14f))
                            .border(1.dp, palette.liveRed.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .clickable {
                                onRevokeWebSessions()
                                Toast.makeText(context, "All browser sessions revoked", Toast.LENGTH_SHORT).show()
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "Revoke (${telemetry.webActiveSessions})",
                            style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
                            color = palette.liveRed,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioSubScreen(
    config: StreamConfig,
    onUpdateConfig: ((StreamConfig) -> StreamConfig) -> Unit
) {
    val palette = LocalPrismColors.current
    val context = LocalContext.current
    val hasMicPerm = remember {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BentoCard(modifier = Modifier.fillMaxWidth(), containerColor = palette.surface, contentPadding = PaddingValues(18.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Microphone", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
                CodecBadge(label = if (hasMicPerm) "PERM OK" else "DENIED")
            }
            Spacer(modifier = Modifier.height(12.dp))
            SettingsToggleRow(
                title = "Enable Microphone",
                subtitle = "OFF by default • Streams AAC 44.1 kHz to DroidCam /v2/audio when ON",
                checked = !config.micMuted,
                onCheckedChange = { on -> onUpdateConfig { it.copy(micMuted = !on) } }
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "For privacy and battery efficiency, PrismCam always starts with Microphone OFF on every app launch.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary
            )
        }
    }
}

@Composable
private fun AppearanceControlsSubScreen(
    config: StreamConfig,
    onThemeSelected: (PrismThemeId) -> Unit,
    onUpdateConfig: ((StreamConfig) -> StreamConfig) -> Unit
) {
    val palette = LocalPrismColors.current

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BentoCard(modifier = Modifier.fillMaxWidth(), containerColor = palette.surface, contentPadding = PaddingValues(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Theme (Synced to Web UI)", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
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
                                    .clickable { onThemeSelected(t) }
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

        BentoCard(modifier = Modifier.fillMaxWidth(), containerColor = palette.surface, contentPadding = PaddingValues(18.dp)) {
            Text("Viewfinder & Safety", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
            Spacer(modifier = Modifier.height(10.dp))
            SettingsToggleRow(
                title = "Tap-to-Focus Reticle",
                subtitle = "Show animated focus brackets when tapping the viewfinder",
                checked = config.tapFocusReticleEnabled,
                onCheckedChange = { v -> onUpdateConfig { it.copy(tapFocusReticleEnabled = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingsToggleRow(
                title = "Thermal / Low-Battery Warning",
                subtitle = "Warns above 42°C or below 10% and suggests OLED Blackout",
                checked = config.thermalWarningEnabled,
                onCheckedChange = { v -> onUpdateConfig { it.copy(thermalWarningEnabled = v) } }
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "OLED Blackout fills the viewfinder with pure #000000 while keeping the stream live. Tap anywhere on the dark screen to wake the preview.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary
            )
        }
    }
}

@Composable
private fun DiagnosticsSubScreen() {
    val palette = LocalPrismColors.current
    val context = LocalContext.current
    val hwReport by WireDiagnostics.hardwareReport.collectAsState()
    val encInfo by WireDiagnostics.activeEncoderInfo.collectAsState()
    val logs by WireDiagnostics.logs.collectAsState()

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BentoCard(modifier = Modifier.fillMaxWidth(), containerColor = palette.surface, contentPadding = PaddingValues(16.dp)) {
            Text("Camera2 Hardware Report", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = hwReport,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, lineHeight = 17.sp),
                color = palette.textPrimary
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Active Encoder: $encInfo",
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = palette.accent
            )
        }

        BentoCard(modifier = Modifier.fillMaxWidth(), containerColor = palette.surface, contentPadding = PaddingValues(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Live Wire Log (${logs.size}/100)", style = MaterialTheme.typography.titleMedium, color = palette.sectionAccent)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .height(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.accent)
                            .clickable { copyText(context, "PrismCam Wire Diagnostics", WireDiagnostics.dumpText()) }
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy Log", tint = palette.accentText, modifier = Modifier.size(14.dp))
                        Text("Copy Log", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = palette.accentText)
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF232826))
                            .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                            .clickable { WireDiagnostics.clear() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear Logs", tint = palette.textPrimary, modifier = Modifier.size(16.dp))
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.bg)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(10.dp)
            ) {
                if (logs.isEmpty()) {
                    Text(
                        text = "No wire events yet. Connect DroidCam PC Client to inspect live requests, MediaCodec tier, first frame, and disconnect reasons.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                } else {
                    Text(
                        text = logs.asReversed().joinToString("\n"),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        ),
                        color = palette.textPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun CopyChip(label: String, onClick: () -> Unit) {
    val palette = LocalPrismColors.current
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF232826))
            .border(1.dp, palette.border, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(Icons.Rounded.ContentCopy, contentDescription = label, tint = palette.accent, modifier = Modifier.size(13.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = palette.textPrimary)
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
private fun CompactTextField(
    value: String,
    label: String,
    placeholder: String,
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
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(placeholder, style = MaterialTheme.typography.bodySmall, color = palette.textSecondary.copy(alpha = 0.7f))
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.titleSmall.tabular().copy(color = palette.textPrimary, fontWeight = FontWeight.Bold),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier.fillMaxWidth()
            )
        }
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

private fun copyText(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
}
