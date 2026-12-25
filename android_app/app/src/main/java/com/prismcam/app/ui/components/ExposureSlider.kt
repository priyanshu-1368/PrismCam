package com.prismcam.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.prismcam.app.ui.theme.LocalPrismColors
import com.prismcam.app.ui.theme.tabular
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun ExposureSlider(
    valueEv: Float,
    minEv: Float,
    maxEv: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPrismColors.current
    val safeMin = minEv.coerceAtMost(-0.5f)
    val safeMax = maxEv.coerceAtLeast(0.5f)
    val range = (safeMax - safeMin).coerceAtLeast(0.1f)
    val normalized = ((valueEv - safeMin) / range).coerceIn(0f, 1f)

    val haptic = LocalHapticFeedback.current
    var trackWidthPx by remember { mutableFloatStateOf(1f) }
    var lastHapticTick by remember { mutableIntStateOf(-1) }

    val formattedEv = remember(valueEv) {
        val rounded = (valueEv * 10f).roundToInt() / 10f
        when {
            abs(rounded) < 0.05f -> "0.0 EV"
            rounded > 0f -> String.format("+%.1f EV", rounded)
            else -> String.format("%.1f EV", rounded)
        }
    }

    fun updateFromX(xPx: Float) {
        val fraction = (xPx / trackWidthPx).coerceIn(0f, 1f)
        val rawEv = safeMin + (fraction * range)
        val snapped = (rawEv * 10f).roundToInt() / 10f
        val tick = (fraction * 20f).roundToInt()
        if (tick != lastHapticTick) {
            lastHapticTick = tick
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        onValueChange(snapped.coerceIn(safeMin, safeMax))
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Moon icon + Glowing Lime Value Pill + Sun icon
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Icon(
                imageVector = Icons.Rounded.DarkMode,
                contentDescription = "Darker exposure",
                tint = palette.textSecondary,
                modifier = Modifier.size(16.dp)
            )

            Box(
                modifier = Modifier
                    .shadow(
                        elevation = 8.dp,
                        shape = RoundedCornerShape(10.dp),
                        ambientColor = palette.accent.copy(alpha = 0.35f),
                        spotColor = palette.accent.copy(alpha = 0.35f)
                    )
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.accent)
                    .border(1.dp, palette.accent.copy(alpha = 0.8f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 3.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = formattedEv,
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = palette.accentText
                )
            }

            Icon(
                imageVector = Icons.Rounded.WbSunny,
                contentDescription = "Brighter exposure",
                tint = palette.textSecondary,
                modifier = Modifier.size(16.dp)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Tactile Tick-Mark Ruler
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(safeMin, safeMax) {
                    detectTapGestures { offset ->
                        updateFromX(offset.x)
                    }
                }
                .pointerInput(safeMin, safeMax) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        updateFromX(change.position.x)
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxWidth().height(28.dp)) {
                val tickCount = 24
                val step = size.width / tickCount
                val centerY = size.height / 2f
                val activeX = normalized * size.width

                for (i in 0..tickCount) {
                    val x = i * step
                    val isMajor = i % 4 == 0
                    val isCenter = i == tickCount / 2
                    val tickHeight = when {
                        isCenter -> 22.dp.toPx()
                        isMajor -> 16.dp.toPx()
                        else -> 9.dp.toPx()
                    }
                    val distance = abs(x - activeX)
                    val tickColor = when {
                        distance < step * 0.9f -> palette.accent
                        isMajor -> Color(0x99F8FAFC)
                        else -> Color(0x5594A3B8)
                    }
                    drawLine(
                        color = tickColor,
                        start = Offset(x, centerY - tickHeight / 2f),
                        end = Offset(x, centerY + tickHeight / 2f),
                        strokeWidth = if (isMajor || isCenter) 2.2.dp.toPx() else 1.4.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }

                // Active needle indicator
                drawLine(
                    color = palette.accent,
                    start = Offset(activeX, 0f),
                    end = Offset(activeX, size.height),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }
    }
}
