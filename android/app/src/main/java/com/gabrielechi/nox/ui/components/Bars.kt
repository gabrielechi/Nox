package com.gabrielechi.nox.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr

/** Top bar of a pushed screen: back, a title block and actions, over a fade from the background. */
@Composable
fun NoxTopBar(
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    title: @Composable RowScope.() -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val colors = NoxTheme.colors
    Box(
        modifier
            .fillMaxWidth()
            .background(colors.background.copy(alpha = BAR_ALPHA))
            .statusBarsPadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconCircleButton(NoxIcons.ArrowLeft, tr("AndroidBack"), onBack)
                Spacer(Modifier.width(4.dp))
            }
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, content = title)
            actions()
        }
    }
}

/** Big title of a home tab, with an optional line below and actions on the right. */
@Composable
fun LargeHeader(title: String, modifier: Modifier = Modifier, subtitle: (@Composable () -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineLarge, color = NoxTheme.colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Spacer(Modifier.height(4.dp))
                subtitle()
            }
        }
        actions()
    }
}

/** Opacity of the bars that float over scrolling content. */
const val BAR_ALPHA = 0.95f

/**
 * A soft fade from the background colour to nothing, placed under or over a floating bar so that the content
 * scrolling behind it dissolves instead of being cut. [towardsBottom] puts the solid end at the bottom.
 */
@Composable
fun EdgeFade(modifier: Modifier = Modifier, towardsBottom: Boolean = false) {
    val background = NoxTheme.colors.background
    val stops = arrayOf(
        0f to background.copy(alpha = BAR_ALPHA),
        0.55f to background.copy(alpha = BAR_ALPHA * 0.55f),
        1f to background.copy(alpha = 0f),
    )
    val brush = if (towardsBottom) Brush.verticalGradient(*stops.map { (1f - it.first) to it.second }.reversed().toTypedArray())
    else Brush.verticalGradient(*stops)
    Box(modifier.fillMaxWidth().background(brush))
}

class NavItem(val key: String, val label: String, val icon: ImageVector, val badge: Int = 0)

/**
 * The floating navigation of the home: a pill of glass; the selected item grows to show its label, with a spring.
 */
@Composable
fun PillNavigationBar(items: List<NavItem>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = NoxTheme.colors
    val haptics = LocalHapticFeedback.current
    Row(
        modifier
            .shadow(24.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.5f), spotColor = Color.Black.copy(alpha = 0.5f))
            .clip(CircleShape)
            .background(if (colors.isDark) colors.surfaceContainerHigh.copy(alpha = 0.96f) else colors.surface.copy(alpha = 0.98f))
            .border(1.dp, colors.outline.copy(alpha = 0.7f), CircleShape)
            .padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (item in items) {
            val active = item.key == selected
            val interaction = remember { MutableInteractionSource() }
            val background by animateColorAsState(if (active) colors.primary.copy(alpha = if (colors.isDark) 0.16f else 0.14f) else Color.Transparent, label = "nav-bg")
            val tint by animateColorAsState(if (active) colors.primary else colors.onSurfaceVariant, label = "nav-tint")
            Row(
                Modifier
                    .pressScale(interaction, 0.92f)
                    .height(48.dp)
                    .clip(CircleShape)
                    .background(background)
                    .clickable(interactionSource = interaction, indication = null, role = Role.Tab) {
                        if (!active) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onSelect(item.key)
                    }
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    Icon(item.icon, contentDescription = item.label, tint = tint, modifier = Modifier.size(22.dp))
                    if (item.badge > 0) {
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(start = 12.dp).size(9.dp).clip(CircleShape).background(colors.error)
                                .border(1.5.dp, colors.surfaceContainerHigh, CircleShape),
                        )
                    }
                }
                AnimatedVisibility(
                    visible = active,
                    enter = fadeIn(NoxMotion.enter(220)) + expandHorizontally(NoxMotion.size, expandFrom = Alignment.Start),
                    exit = fadeOut(NoxMotion.exit(120)) + shrinkHorizontally(NoxMotion.size, shrinkTowards = Alignment.Start),
                ) {
                    Text(item.label, style = MaterialTheme.typography.labelLarge, color = tint, modifier = Modifier.padding(start = 10.dp), maxLines = 1)
                }
            }
        }
    }
}

/** A dot and a short text: state of the real-time connection. */
@Composable
fun ConnectionLine(connected: Boolean, text: String) {
    val colors = NoxTheme.colors
    val dot by animateColorAsState(if (connected) colors.primary else colors.tertiary, label = "connection-dot")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}
