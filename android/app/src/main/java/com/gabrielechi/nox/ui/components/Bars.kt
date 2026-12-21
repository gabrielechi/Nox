package com.gabrielechi.nox.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import kotlinx.coroutines.launch

/** Top bar of a conversation: back, a title block and actions, on the plain page, closed by a thin line. */
@Composable
fun NoxTopBar(
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    title: @Composable RowScope.() -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val colors = NoxTheme.colors
    Column(modifier.fillMaxWidth().background(colors.background).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().height(60.dp).padding(start = if (onBack != null) 6.dp else 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconCircleButton(NoxIcons.ArrowLeft, tr("AndroidBack"), onBack)
                Spacer(Modifier.width(2.dp))
            }
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, content = title)
            actions()
        }
        HorizontalDivider(thickness = 1.dp, color = colors.outlineVariant)
    }
}

/** Big title of a page, with an optional line below and actions on the right. */
@Composable
fun LargeHeader(title: String, modifier: Modifier = Modifier, subtitle: (@Composable () -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineLarge, color = NoxTheme.colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Spacer(Modifier.height(3.dp))
                subtitle()
            }
        }
        actions()
    }
}

/**
 * A soft fade from the background colour to nothing, under a bar, so that the content scrolling behind it dissolves
 * instead of being cut. [towardsBottom] puts the solid end at the bottom.
 */
@Composable
fun EdgeFade(modifier: Modifier = Modifier, towardsBottom: Boolean = false) {
    val background = NoxTheme.colors.background
    val stops = listOf(background, background.copy(alpha = 0.55f), background.copy(alpha = 0f))
    Box(modifier.fillMaxWidth().background(Brush.verticalGradient(if (towardsBottom) stops.reversed() else stops)))
}

class NavItem(val key: String, val label: String, val icon: ImageVector, val badge: Int = 0)

/** Where the items of a navigation stand along its ruler: the centre of each and the length of the cursor on it. */
private class RulerPlaces(private val vertical: Boolean, private val share: Float) {
    private val items = mutableStateMapOf<String, Pair<Float, Float>>()
    private var origin = 0f

    operator fun get(key: String) = items[key]

    private fun along(position: Offset) = if (vertical) position.y else position.x

    /** On the element that draws the ruler: it is placed before the items inside it. */
    fun container(modifier: Modifier) = modifier.onPlaced { origin = along(it.positionInRoot()) }

    fun item(key: String, modifier: Modifier) = modifier.onPlaced {
        val size = if (vertical) it.size.height else it.size.width
        items[key] = along(it.positionInRoot()) - origin + size / 2f to size * share
    }
}

/** Centre and length of the mint cursor of a navigation ruler, animated from one item to the next. */
@Composable
private fun rulerCursor(selected: String, places: RulerPlaces): () -> Pair<Float, Float> {
    val center = remember { Animatable(0f) }
    val length = remember { Animatable(0f) }
    val target = places[selected]
    LaunchedEffect(target) {
        val (to, size) = target ?: return@LaunchedEffect
        if (length.value == 0f) {
            center.snapTo(to)
            length.animateTo(size, NoxMotion.bouncy())
        } else {
            launch { center.animateTo(to, NoxMotion.bouncy()) }
            length.animateTo(size, NoxMotion.bouncy())
        }
    }
    return { center.value to length.value }
}

/** Navigation of the phone: a millimetre ruler across the bottom, with a mint cursor that slides to the current page. */
@Composable
fun RulerNavigationBar(items: List<NavItem>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = NoxTheme.colors
    val places = remember { RulerPlaces(vertical = false, share = 0.46f) }
    Box(
        places.container(modifier)
            .fillMaxWidth()
            .background(colors.surfaceContainerLow)
            .ruler(RulerEdge.Top, rulerCursor(selected, places), cursorThickness = 4.dp)
            .navigationBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().height(66.dp)) {
            for (item in items) {
                NavigationItem(
                    item, item.key == selected, onSelect,
                    places.item(item.key, Modifier.weight(1f).fillMaxHeight().padding(top = 6.dp)),
                )
            }
        }
    }
}

/** Navigation of tablets and of a phone held sideways: the same ruler, standing on the left. */
@Composable
fun RulerNavigationRail(
    items: List<NavItem>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    header: @Composable ColumnScope.() -> Unit = {},
    footer: @Composable ColumnScope.() -> Unit = {},
) {
    val colors = NoxTheme.colors
    val places = remember { RulerPlaces(vertical = true, share = 0.62f) }
    Column(
        places.container(modifier)
            .fillMaxHeight()
            .background(colors.surfaceContainerLow)
            .ruler(RulerEdge.End, rulerCursor(selected, places), cursorThickness = 4.dp)
            // Not the keyboard: it slides over the navigation, which stays where it is.
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
            .width(88.dp)
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        header()
        Spacer(Modifier.weight(1f))
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (item in items) {
                NavigationItem(item, item.key == selected, onSelect, places.item(item.key, Modifier.fillMaxWidth().height(64.dp)))
            }
        }
        Spacer(Modifier.weight(1f))
        footer()
    }
}

@Composable
private fun NavigationItem(item: NavItem, active: Boolean, onSelect: (String) -> Unit, modifier: Modifier) {
    val colors = NoxTheme.colors
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val tint by animateColorAsState(if (active) colors.primary else colors.onSurfaceVariant, label = "nav-tint")
    val lift by animateFloatAsState(if (active) 1f else 0f, NoxMotion.bouncy(), label = "nav-lift")
    Column(
        modifier
            .pressScale(interaction, 0.92f)
            .clickable(interactionSource = interaction, indication = null, role = Role.Tab) {
                if (!active) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                onSelect(item.key)
            }
            .semantics { selected = active },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.graphicsLayer { translationY = -lift * 1.5.dp.toPx() }) {
            Icon(item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(23.dp))
            androidx.compose.animation.AnimatedVisibility(
                item.badge > 0,
                enter = scaleIn(NoxMotion.bouncy()) + fadeIn(),
                exit = scaleOut() + fadeOut(),
                modifier = Modifier.align(Alignment.TopEnd).graphicsLayer { translationX = 9.dp.toPx(); translationY = -6.dp.toPx() },
            ) {
                CountBadge(item.badge)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(item.label, style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** How many unread messages: mint, with dark digits. */
@Composable
fun CountBadge(count: Int, modifier: Modifier = Modifier) {
    val colors = NoxTheme.colors
    Box(
        modifier.heightIn(min = 18.dp).widthIn(min = 18.dp).clip(RoundedCornerShape(9.dp)).background(colors.mint).padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (count > 99) "99+" else count.toString(), style = MaterialTheme.typography.labelSmall, color = colors.onMint, maxLines = 1)
    }
}

/** A dot and a short text: state of the real-time connection. */
@Composable
fun ConnectionLine(connected: Boolean, text: String) {
    val colors = NoxTheme.colors
    val dot by animateColorAsState(if (connected) colors.primary else colors.tertiary, label = "connection-dot")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(7.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}
