package com.prismcam.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamResolution
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.model.WhiteBalancePreset
import com.prismcam.app.ui.theme.BentoBorder
import com.prismcam.app.ui.theme.BentoSurface
import com.prismcam.app.ui.theme.LimeAccent
import com.prismcam.app.ui.theme.ObsidianBg
import com.prismcam.app.ui.theme.TextPrimary
import com.prismcam.app.ui.theme.TextSecondary
import com.prismcam.app.ui.theme.tabular

@Composable
fun ProControlsSheet(
    config: StreamConfig,
    telemetry: StreamTelemetry,
    onDismiss: () -> Unit,
    onResolutionSelected: (StreamResolution) -> Unit,
    onTargetFpsSelected: (Int) -> Unit,
    onWhiteBalanceSelected: (WhiteBalancePreset) -> Unit,
    onFocusLockChanged: (Boolean) -> Unit,
    onExposureLockChanged: (Boolean) -> Unit,
    onMicMutedChanged: (Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ObsidianBg,
        contentColor = TextPrimary,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 8.dp)
                    .width(42.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF333936))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Top Metadata Card (3-column live telemetry)
            BentoCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Stream Telemetry",
                        style = MaterialTheme.typography.titleMedium
                    )
                    CodecBadge(label = if (telemetry.isStreaming) "ACTIVE" else "STANDBY")
                }
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    MetadataMetric(
                        label = "Resolution",
                        value = config.resolution.label,
                        modifier = Modifier.weight(1f)
                    )
                    MetadataMetric(
                        label = "FPS",
                        value = if (telemetry.isStreaming) "${telemetry.activeFps}" else "${config.targetFps}",
                        modifier = Modifier.weight(1f)
                    )
                    MetadataMetric(
                        label = "Bitrate / Lat",
                        value = if (telemetry.isStreaming) {
                            "${String.format("%.1f", telemetry.bitrateMbps)}M • ${telemetry.latencyMs}ms"
                        } else {
                            "0.0M • --"
                        },
                        modifier = Modifier.weight(1.3f)
                    )
                }
            }

            // 2x2 Bento Grid Row 1: Resolution + FPS & Codec
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                BentoCard(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Text(
                        text = "Resolution",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StreamResolution.entries.forEach { res ->
                            SelectablePillButton(
                                text = res.label,
                                selected = config.resolution == res,
                                onClick = { onResolutionSelected(res) },
                                modifier = Modifier.weight(1f),
                                height = 38.dp
                            )
                        }
                    }
                }

                BentoCard(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "FPS & Codec",
                            style = MaterialTheme.typography.titleSmall
                        )
                        CodecBadge(label = "MJPEG")
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SelectablePillButton(
                            text = "30 FPS",
                            selected = config.targetFps == 30,
                            onClick = { onTargetFpsSelected(30) },
                            modifier = Modifier.weight(1f),
                            height = 38.dp
                        )
                        SelectablePillButton(
                            text = "60 FPS",
                            selected = config.targetFps == 60,
                            onClick = { onTargetFpsSelected(60) },
                            modifier = Modifier.weight(1f),
                            height = 38.dp
                        )
                    }
                }
            }

            // 2x2 Bento Grid Row 2: White Balance + Focus/Exposure Lock
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                BentoCard(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Text(
                        text = "White Balance",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    val presets = WhiteBalancePreset.entries
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SelectablePillButton(
                                text = presets[0].label,
                                selected = config.whiteBalance == presets[0],
                                onClick = { onWhiteBalanceSelected(presets[0]) },
                                modifier = Modifier.weight(1f),
                                height = 34.dp
                            )
                            SelectablePillButton(
                                text = presets[1].label,
                                selected = config.whiteBalance == presets[1],
                                onClick = { onWhiteBalanceSelected(presets[1]) },
                                modifier = Modifier.weight(1f),
                                height = 34.dp
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SelectablePillButton(
                                text = presets[2].label,
                                selected = config.whiteBalance == presets[2],
                                onClick = { onWhiteBalanceSelected(presets[2]) },
                                modifier = Modifier.weight(1f),
                                height = 34.dp
                            )
                            SelectablePillButton(
                                text = presets[3].label,
                                selected = config.whiteBalance == presets[3],
                                onClick = { onWhiteBalanceSelected(presets[3]) },
                                modifier = Modifier.weight(1f),
                                height = 34.dp
                            )
                        }
                    }
                }

                BentoCard(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Text(
                        text = "Locks",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    LockToggleRow(
                        label = "Focus Lock",
                        checked = config.focusLocked,
                        onCheckedChange = onFocusLockChanged
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    LockToggleRow(
                        label = "AE Lock",
                        checked = config.exposureLocked,
                        onCheckedChange = onExposureLockChanged
                    )
                }
            }

            // Bottom Audio & Mic Monitor Card
            BentoCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(16.dp)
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
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(if (config.micMuted) Color(0xFF2B312E) else Color(0x26A3E635))
                                .border(
                                    1.dp,
                                    if (config.micMuted) BentoBorder else Color(0x55A3E635),
                                    CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (config.micMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                contentDescription = null,
                                tint = if (config.micMuted) TextSecondary else LimeAccent,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "Audio & Mic Monitor",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = if (config.micMuted) "Muted" else "Live RMS • 16 kHz",
                                style = MaterialTheme.typography.bodySmall.tabular()
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val dbText = if (config.micMuted || telemetry.audioLevel < 0.08f) {
                            "-60 dB"
                        } else {
                            val approxDb = (-48f + (telemetry.audioLevel * 44f)).toInt().coerceIn(-48, 0)
                            "$approxDb dB"
                        }
                        Text(
                            text = dbText,
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            color = if (config.micMuted) TextSecondary else LimeAccent
                        )
                        LimeToggleSwitch(
                            checked = !config.micMuted,
                            onCheckedChange = { enabled -> onMicMutedChanged(!enabled) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Animated Waveform Bars
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF101312))
                        .border(1.dp, BentoBorder, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    telemetry.waveformBars.forEachIndexed { idx, amplitude ->
                        val targetFraction = if (config.micMuted) 0.14f else amplitude.coerceIn(0.12f, 1.0f)
                        val animatedHeight by animateFloatAsState(
                            targetValue = targetFraction,
                            animationSpec = tween(durationMillis = 80),
                            label = "waveBar$idx"
                        )
                        val barColor = when {
                            config.micMuted -> Color(0xFF333936)
                            animatedHeight > 0.72f -> LimeAccent
                            animatedHeight > 0.35f -> Color(0xCC8CC62E)
                            else -> Color(0x66A3E635)
                        }
                        Box(
                            modifier = Modifier
                                .width(4.dp)
                                .height((24f * animatedHeight).dp)
                                .clip(CircleShape)
                                .background(barColor)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetadataMetric(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.tabular().copy(
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            ),
            color = TextPrimary,
            maxLines = 1
        )
    }
}

@Composable
private fun LockToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = TextPrimary
        )
        LimeToggleSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}
