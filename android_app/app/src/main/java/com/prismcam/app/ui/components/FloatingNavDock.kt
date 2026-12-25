package com.prismcam.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.prismcam.app.model.AppTab
import com.prismcam.app.ui.theme.BentoBorder
import com.prismcam.app.ui.theme.GlassBorder
import com.prismcam.app.ui.theme.GlassOverlayHeavy
import com.prismcam.app.ui.theme.LimeAccent
import com.prismcam.app.ui.theme.TextPrimary
import com.prismcam.app.ui.theme.TextSecondary

@Composable
fun FloatingNavDock(
    selectedTab: AppTab,
    onTabSelected: (AppTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(32.dp),
        color = GlassOverlayHeavy,
        border = BorderStroke(1.dp, GlassBorder),
        shadowElevation = 14.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DockItem(
                icon = Icons.Rounded.Videocam,
                contentDescription = "Camera",
                selected = selectedTab == AppTab.CAMERA,
                onClick = { onTabSelected(AppTab.CAMERA) }
            )
            DockItem(
                icon = Icons.Rounded.Hub,
                contentDescription = "Hub",
                selected = selectedTab == AppTab.HUB,
                onClick = { onTabSelected(AppTab.HUB) }
            )
            DockItem(
                icon = Icons.Rounded.Settings,
                contentDescription = "Settings",
                selected = selectedTab == AppTab.SETTINGS,
                onClick = { onTabSelected(AppTab.SETTINGS) }
            )
        }
    }
}

@Composable
private fun DockItem(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bgColor by animateColorAsState(
        targetValue = if (selected) Color(0xFF282E2B) else Color.Transparent,
        label = "dockBg"
    )
    val tint by animateColorAsState(
        targetValue = if (selected) TextPrimary else TextSecondary,
        label = "dockTint"
    )
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .width(64.dp)
            .height(48.dp)
            .clip(CircleShape)
            .background(bgColor)
            .then(
                if (selected) Modifier.border(1.dp, BentoBorder, CircleShape) else Modifier
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.height(3.dp))
            Box(
                modifier = Modifier
                    .size(width = if (selected) 14.dp else 4.dp, height = 3.dp)
                    .clip(CircleShape)
                    .background(if (selected) LimeAccent else Color.Transparent)
            )
        }
    }
}
