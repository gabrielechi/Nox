package com.gabrielechi.nox.ui.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.gabrielechi.nox.core.chat.ChatMedia
import com.gabrielechi.nox.core.chat.ChatMediaItem
import com.gabrielechi.nox.core.chat.ChatMediaStore
import com.gabrielechi.nox.platform.findActivity
import com.gabrielechi.nox.ui.components.IconCircleButton
import com.gabrielechi.nox.ui.conversation.fileIcon
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The photos and videos of a conversation, oldest first, and the one to begin from. */
@Immutable
class Gallery(val items: List<ChatMediaItem>, val start: Int)

/** The viewer is dark on both themes, as on the desktop: nothing takes the eye from the photo. */
internal object ViewerColors {
    val background = Color(0xFF0A0D11)
    val bars = Color(0xB30A0D11)
    val text = Color(0xFFF2F5F4)
    val muted = Color(0xFFA9B4B8)
}

/**
 * The photos and videos of a conversation over the whole window: one at a time, swiping to the others, zoom with two
 * fingers or a double tap, and the arrow that saves a copy. Closed by the cross, by back or by dragging the photo away.
 * It belongs to the page, not to a window of its own, so the app lock covers it too.
 */
@Composable
fun MediaViewer(
    store: ChatMediaStore,
    gallery: Gallery,
    onSave: (ChatMediaItem) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    saving: Boolean = false,
) {
    val items = gallery.items
    val pager = rememberPagerState(gallery.start) { items.size }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var bars by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    val drop = remember { Animatable(0f) }
    val away = with(density) { 120.dp.toPx() }
    val title = tr("MediaTitle")

    BackHandler(onBack = onClose)
    LightSystemIcons()

    Box(
        modifier
            .fillMaxSize()
            .semantics { paneTitle = title }
            .drawBehind { drawRect(ViewerColors.background, alpha = 1f - 0.6f * (abs(drop.value) / (away * 2)).coerceAtMost(1f)) },
    ) {
        HorizontalPager(
            state = pager,
            userScrollEnabled = !zoomed,
            key = { index -> items[index].let { "${it.message.localId}/${it.file.storedName ?: it.file.localPath}/$index" } },
            modifier = Modifier
                .fillMaxSize()
                .draggable(
                    orientation = Orientation.Vertical,
                    enabled = !zoomed,
                    state = rememberDraggableState { delta -> scope.launch { drop.snapTo(drop.value + delta) } },
                    onDragStopped = { velocity ->
                        if (abs(drop.value) > away || abs(velocity) > FLING && velocity * drop.value > 0) onClose()
                        else drop.animateTo(0f, NoxMotion.smooth())
                    },
                )
                .graphicsLayer { translationY = drop.value },
        ) { page ->
            val item = items[page]
            val current = pager.settledPage == page
            when (item.kind) {
                ChatMedia.IMAGE -> PhotoPage(store, item, current, onTap = { bars = !bars }, onZoomed = { if (current) zoomed = it })
                ChatMedia.VIDEO -> VideoPage(store, item, current, start = page == gallery.start, bars, onBars = { bars = it })
                else -> ViewerMessage(tr("MediaCannotShow"), item)
            }
        }

        AnimatedVisibility(bars, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            val item = items[pager.currentPage]
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(ViewerColors.bars)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconCircleButton(NoxIcons.Close, tr("Close"), onClose, tint = ViewerColors.text)
                Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    Text(item.file.fileName, style = MaterialTheme.typography.titleSmall, color = ViewerColors.text, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    Text(item.details, style = MaterialTheme.typography.bodySmall, color = ViewerColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (items.size > 1) {
                    Text("${pager.currentPage + 1} / ${items.size}", style = MaterialTheme.typography.labelMedium, color = ViewerColors.muted)
                    Spacer(Modifier.width(4.dp))
                }
                if (saving) {
                    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = ViewerColors.text, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                    }
                } else {
                    IconCircleButton(NoxIcons.Download, tr("MediaSaveCopy"), { onSave(item) }, tint = ViewerColors.text)
                }
            }
        }
    }
}

/** Speed, in pixels a second, that throws the photo away. */
private const val FLING = 2500f

/** What the viewer says in place of a file: it is being opened, it is gone, or this device cannot show it. */
@Composable
internal fun ViewerMessage(text: String, item: ChatMediaItem?, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (item != null) {
            Icon(fileIcon(item.file.fileName), contentDescription = null, tint = ViewerColors.muted, modifier = Modifier.size(44.dp))
            Spacer(Modifier.height(14.dp))
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = ViewerColors.text, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 420.dp))
    }
}

/** "Opening…", only for the files that take a moment. */
@Composable
internal fun OpeningMessage() {
    val late by produceState(false) {
        delay(300)
        value = true
    }
    if (late) ViewerMessage(tr("MediaOpening"), null)
}

/** The icons of the system bars stay light while the viewer is open, also on the light theme. */
@Composable
private fun LightSystemIcons() {
    val view = LocalView.current
    val window = LocalContext.current.findActivity()?.window ?: return
    val dark = NoxTheme.colors.isDark
    DisposableEffect(window, dark) {
        val icons = WindowCompat.getInsetsController(window, view)
        icons.isAppearanceLightStatusBars = false
        icons.isAppearanceLightNavigationBars = false
        onDispose {
            icons.isAppearanceLightStatusBars = !dark
            icons.isAppearanceLightNavigationBars = !dark
        }
    }
}
