package com.prismcam.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prismcam.app.ui.theme.LocalPrismColors
import com.prismcam.app.ui.theme.tabular
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Tactile, pro-camera interactive horizontal ruler slider used for BOTH Zoom and Exposure (EV).
 *
 * Uses rememberUpdatedState inside pointerInput so horizontal drags & taps NEVER freeze on stale
 * values, and sits cleanly above preview gestures in the Compose z-order.
 */
@Composable
fun ProRulerSlider(
    value: Float,
    minValue: Float,
    maxValue: Float,
    defaultValue: Float,
    formattedValue: String,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    logarithmic: Boolean = false,
    bipolarOrigin: Float? = null,
    majorStops: List<Float> = emptyList(),
    leadingLabel: (@Composable () -> Unit)? = null,
    trailingLabel: (@Composable () -> Unit)? = null,
    tickCount: Int = 32
) {
    val palette = LocalPrismColors.current
    val haptic = LocalHapticFeedback.current
    val safeMin = minValue
    val safeMax = maxValue.coerceAtLeast(safeMin + 0.05f)

    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentDefault by rememberUpdatedState(defaultValue.coerceIn(safeMin, safeMax))
    var trackWidthPx by remember { mutableFloatStateOf(1f) }
    var lastHapticTick by remember { mutableIntStateOf(-1) }
    var lastMajorHit by remember { mutableIntStateOf(-1) }

    fun valueToNorm(v: Float): Float {
        val clamped = v.coerceIn(safeMin, safeMax)
        return if (logarithmic && safeMin > 0f) {
            val logRange = ln(safeMax / safeMin).coerceAtLeast(0.001f)
            (ln(clamped / safeMin) / logRange).coerceIn(0f, 1f)
        } else {
            ((clamped - safeMin) / (safeMax - safeMin)).coerceIn(0f, 1f)
        }
    }

    fun normToValue(norm: Float): Float {
        val n = norm.coerceIn(0f, 1f)
        return if (logarithmic && safeMin > 0f) {
            safeMin * (safeMax / safeMin).toDouble().pow(n.toDouble()).toFloat()
        } else {
            safeMin + n * (safeMax - safeMin)
        }
    }

    fun updateFromX(xPx: Float) {
        val fraction = (xPx / trackWidthPx).coerceIn(0f, 1f)
        val raw = normToValue(fraction)
        val snapped = if (logarithmic) {
            (raw * 100f).roundToInt() / 100f
        } else {
            (raw * 10f).roundToInt() / 10f
        }.coerceIn(safeMin, safeMax)

        val majorIdx = majorStops.indexOfFirst { abs(snapped - it) <= (if (logarithmic) 0.06f else 0.05f) }
        if (majorIdx >= 0 && majorIdx != lastMajorHit) {
            lastMajorHit = majorIdx
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        } else {
            if (majorIdx < 0) lastMajorHit = -1
            val bucket = (fraction * 24f).roundToInt()
            if (bucket != lastHapticTick) {
                lastHapticTick = bucket
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
        currentOnValueChange(snapped)
    }

    val normalized = valueToNorm(value)
    val isAtDefault = abs(value - currentDefault) < (if (logarithmic) 0.05f else 0.04f)

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                leadingLabel?.invoke()
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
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
                        .border(1.dp, palette.accent.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 11.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = formattedValue,
                        style = MaterialTheme.typography.labelMedium.tabular().copy(fontWeight = FontWeight.Bold),
                        color = palette.accentText
                    )
                }

                if (!isAtDefault) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0xFF232826))
                            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnValueChange(currentDefault)
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Reset",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                            color = palette.textPrimary
                        )
                    }
                }
            }

            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                trailingLabel?.invoke()
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xCC0D100F))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                .padding(horizontal = 10.dp)
                .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(safeMin, safeMax, logarithmic) {
                    detectTapGestures(
                        onTap = { offset -> updateFromX(offset.x) },
                        onDoubleTap = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnValueChange(currentDefault)
                        }
                    )
                }
                .pointerInput(safeMin, safeMax, logarithmic) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset -> updateFromX(offset.x) },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            updateFromX(change.position.x)
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxWidth().height(28.dp)) {
                val centerY = size.height / 2f
                val activeX = normalized * size.width
                val barHeight = 6.dp.toPx()
                val originNorm = bipolarOrigin?.let { valueToNorm(it) } ?: 0f
                val originX = originNorm * size.width

                // Subtle rounded base track
                drawRoundRect(
                    color = Color(0x33FFFFFF),
                    topLeft = Offset(0f, centerY - barHeight / 2f),
                    size = Size(size.width, barHeight),
                    cornerRadius = CornerRadius(barHeight / 2f, barHeight / 2f)
                )

                // Active fill bar (from origin for bipolar EV, or from left edge for Zoom)
                val fillLeft = minOf(originX, activeX)
                val fillWidth = abs(activeX - originX)
                if (fillWidth > 1f) {
                    drawRoundRect(
                        color = palette.accent.copy(alpha = 0.45f),
                        topLeft = Offset(fillLeft, centerY - barHeight / 2f),
                        size = Size(fillWidth, barHeight),
                        cornerRadius = CornerRadius(barHeight / 2f, barHeight / 2f)
                    )
                }

                // Graduated tick marks
                val step = size.width / tickCount
                for (i in 0..tickCount) {
                    val x = i * step
                    val isMajor = i % 4 == 0
                    val isOrigin = bipolarOrigin != null && abs(x - originX) < step * 0.4f
                    val tickHeight = when {
                        isOrigin -> 22.dp.toPx()
                        isMajor -> 15.dp.toPx()
                        else -> 8.dp.toPx()
                    }
                    val tickColor = when {
                        abs(x - activeX) < step * 0.85f -> palette.accent
                        isOrigin -> Color.White.copy(alpha = 0.9f)
                        isMajor -> Color(0x99F8FAFC)
                        else -> Color(0x5594A3B8)
                    }
                    drawLine(
                        color = tickColor,
                        start = Offset(x, centerY - tickHeight / 2f),
                        end = Offset(x, centerY + tickHeight / 2f),
                        strokeWidth = if (isMajor || isOrigin) 2.dp.toPx() else 1.2.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }

                // Glowing vertical indicator needle / thumb bar
                drawLine(
                    color = palette.accent.copy(alpha = 0.35f),
                    start = Offset(activeX, 0f),
                    end = Offset(activeX, size.height),
                    strokeWidth = 7.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = palette.accent,
                    start = Offset(activeX, 1.dp.toPx()),
                    end = Offset(activeX, size.height - 1.dp.toPx()),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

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
    val formattedEv = remember(valueEv) {
        val rounded = (valueEv * 10f).roundToInt() / 10f
        when {
            abs(rounded) < 0.05f -> "0.0 EV"
            rounded > 0f -> String.format("+%.1f EV", rounded)
            else -> String.format("%.1f EV", rounded)
        }
    }
    ProRulerSlider(
        value = valueEv,
        minValue = safeMin,
        maxValue = safeMax,
        defaultValue = 0f,
        formattedValue = formattedEv,
        onValueChange = onValueChange,
        bipolarOrigin = 0f,
        majorStops = listOf(-2f, -1f, 0f, 1f, 2f),
        leadingLabel = {
            Icon(Icons.Rounded.DarkMode, contentDescription = "Darker exposure", tint = palette.textSecondary, modifier = Modifier.size(16.dp))
        },
        trailingLabel = {
            Icon(Icons.Rounded.WbSunny, contentDescription = "Brighter exposure", tint = palette.textSecondary, modifier = Modifier.size(16.dp))
        },
        tickCount = 24,
        modifier = modifier
    )
}
