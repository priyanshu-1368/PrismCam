package com.prismcam.app.ui.components

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.prismcam.app.ui.theme.GlassBorder
import com.prismcam.app.ui.theme.GlassOverlay
import com.prismcam.app.ui.theme.LocalPrismColors

/**
 * Ambient frosted-glass backdrop for Hub & Settings screens.
 * Applies GPU blur ONLY to static ambient orbs on API 31+ (NEVER on live camera PreviewView).
 */
@Composable
fun AmbientGlassBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val palette = LocalPrismColors.current
    val orbModifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Modifier.blur(78.dp)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bg)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        palette.bg,
                        palette.surface.copy(alpha = 0.55f),
                        palette.bg
                    )
                )
            )
    ) {
        // Static soft ambient theme orbs behind frosted cards
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(orbModifier)
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 70.dp, y = (-50).dp)
                    .size(260.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                palette.accent.copy(alpha = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0.22f else 0.11f),
                                Color.Transparent
                            )
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset(x = (-80).dp, y = 40.dp)
                    .size(280.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                palette.sectionAccent.copy(alpha = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0.16f else 0.08f),
                                Color.Transparent
                            )
                        )
                    )
            )
        }
        content()
    }
}

@Composable
fun BentoCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    containerColor: Color = LocalPrismColors.current.surface,
    borderColor: Color = LocalPrismColors.current.border,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val glassRimBrush = Brush.verticalGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.14f),
            borderColor.copy(alpha = 0.65f),
            Color.White.copy(alpha = 0.04f)
        )
    )
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
        border = BorderStroke(1.dp, glassRimBrush)
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content
        )
    }
}

@Composable
fun GlassPill(
    modifier: Modifier = Modifier,
    containerColor: Color = GlassOverlay,
    borderColor: Color = GlassBorder,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    content: @Composable () -> Unit
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Box(
            modifier = Modifier.padding(contentPadding),
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

@Composable
fun SelectablePillButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 36.dp
) {
    val palette = LocalPrismColors.current
    val bgColor by animateColorAsState(
        targetValue = if (selected && enabled) palette.accent else Color(0x99232826),
        label = "pillBg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected && enabled) palette.accentText else palette.textSecondary,
        label = "pillFg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected && enabled) palette.accent else Color.White.copy(alpha = 0.10f),
        label = "pillBorder"
    )

    Box(
        modifier = modifier
            .height(height)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            maxLines = 1
        )
    }
}

@Composable
fun LimeToggleSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    usePowerIcon: Boolean = false
) {
    val palette = LocalPrismColors.current
    val trackColor by animateColorAsState(
        targetValue = if (checked) palette.accent else Color(0xAA2B312E),
        label = "switchTrack"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 22.dp else 2.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 500f),
        label = "switchThumb"
    )

    Box(
        modifier = modifier
            .width(48.dp)
            .height(28.dp)
            .clip(CircleShape)
            .background(trackColor)
            .border(1.dp, if (checked) palette.accent else Color.White.copy(alpha = 0.12f), CircleShape)
            .clickable { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(24.dp)
                .clip(CircleShape)
                .background(if (checked) palette.accentText else Color(0xFF535D59)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (usePowerIcon) Icons.Rounded.PowerSettingsNew else Icons.Rounded.Check,
                contentDescription = null,
                tint = if (checked) palette.accent else Color.Transparent,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
fun StatusBadgeDot(
    color: Color,
    size: Dp = 8.dp
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(color)
        )
    }
}

@Composable
fun CodecBadge(
    label: String,
    modifier: Modifier = Modifier
) {
    val palette = LocalPrismColors.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(palette.accent.copy(alpha = 0.16f))
            .border(1.dp, palette.accent.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = palette.accent
        )
    }
}
