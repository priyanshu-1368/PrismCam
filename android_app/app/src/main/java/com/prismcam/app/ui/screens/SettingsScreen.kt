package com.prismcam.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamResolution
import com.prismcam.app.ui.components.BentoCard
import com.prismcam.app.ui.components.CodecBadge
import com.prismcam.app.ui.components.LimeToggleSwitch
import com.prismcam.app.ui.components.SelectablePillButton
import com.prismcam.app.ui.theme.BentoControlInactive
import com.prismcam.app.ui.theme.LimeAccent
import com.prismcam.app.ui.theme.ObsidianBg
import com.prismcam.app.ui.theme.TextPrimary
import com.prismcam.app.ui.theme.TextSecondary
import com.prismcam.app.ui.theme.tabular
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    config: StreamConfig,
    onJpegQualityChanged: (Int) -> Unit,
    onResolutionSelected: (StreamResolution) -> Unit,
    onAutoHideDockChanged: (Boolean) -> Unit,
    onMirrorChanged: (Boolean) -> Unit,
    onGridChanged: (Boolean) -> Unit,
    onOledSaverChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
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
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.headlineSmall
        )
        Text(
            text = "Encoding, Display & Stream Behavior",
            style = MaterialTheme.typography.bodySmall
        )

        Spacer(modifier = Modifier.height(2.dp))

        // Encoding Card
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
                    text = "JPEG Compression Quality",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = "${config.jpegQuality}%",
                    style = MaterialTheme.typography.titleMedium.tabular(),
                    color = LimeAccent
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Lower values reduce Wi-Fi latency; higher values improve sharpness.",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(modifier = Modifier.height(8.dp))
            Slider(
                value = config.jpegQuality.toFloat(),
                onValueChange = { onJpegQualityChanged(it.roundToInt()) },
                valueRange = 45f..92f,
                colors = SliderDefaults.colors(
                    thumbColor = LimeAccent,
                    activeTrackColor = LimeAccent,
                    inactiveTrackColor = BentoControlInactive
                )
            )
        }

        // Default Resolution Card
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
                    text = "Output Resolution",
                    style = MaterialTheme.typography.titleMedium
                )
                CodecBadge(label = "MJPEG • ${config.targetFps} FPS")
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StreamResolution.entries.forEach { res ->
                    SelectablePillButton(
                        text = res.label,
                        selected = config.resolution == res,
                        onClick = { onResolutionSelected(res) },
                        modifier = Modifier.weight(1f),
                        height = 40.dp
                    )
                }
            }
        }

        // Behavior Toggles Card
        BentoCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(18.dp)
        ) {
            Text(
                text = "Interface & Power",
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(14.dp))
            SettingsToggleRow(
                title = "Auto-Hide Dock While Streaming",
                subtitle = "Maximizes viewfinder canvas during active broadcast",
                checked = config.autoHideDockOnStream,
                onCheckedChange = onAutoHideDockChanged
            )
            Spacer(modifier = Modifier.height(14.dp))
            SettingsToggleRow(
                title = "Mirror Video Output",
                subtitle = "Flips both preview and MJPEG stream horizontally",
                checked = config.mirrorEnabled,
                onCheckedChange = onMirrorChanged
            )
            Spacer(modifier = Modifier.height(14.dp))
            SettingsToggleRow(
                title = "Rule-of-Thirds Grid",
                subtitle = "Shows framing grid and center crosshair reticle",
                checked = config.gridEnabled,
                onCheckedChange = onGridChanged
            )
            Spacer(modifier = Modifier.height(14.dp))
            SettingsToggleRow(
                title = "OLED Battery Saver",
                subtitle = "Dims display while keeping camera stream awake",
                checked = config.oledSaverEnabled,
                onCheckedChange = onOledSaverChanged
            )
        }

        // About / Protocol Card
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
                    text = "PrismCam Engine",
                    style = MaterialTheme.typography.titleMedium
                )
                CodecBadge(label = "v1.0.0")
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Zero-watermark, ultra-low-latency MJPEG over HTTP on port ${config.port}. Runs locally over Wi-Fi LAN or USB ADB with no cloud relay.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                InfoChip(label = "Endpoint", value = "/video")
                InfoChip(label = "Snapshot", value = "/snapshot")
                InfoChip(label = "Telemetry", value = "/status")
            }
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
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = TextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }
        LimeToggleSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun InfoChip(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.tabular(),
            color = LimeAccent
        )
    }
}
