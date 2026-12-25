package com.gabrielechi.nox.ui.conversation

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.core.chat.ChatFormat
import com.gabrielechi.nox.core.chat.ChatQuote
import com.gabrielechi.nox.platform.AndroidThumbnails
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** The message a bubble answers, above its text: a tap leads to the original. */
@Composable
fun QuoteBlock(
    item: ChatItem.Bubble,
    quote: ChatQuote,
    content: Color,
    meta: Color,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val author = ChatFormat.quoteAuthor(quote, item.message.conversation)
    QuoteContent(
        title = if (item.quoted != null) author else author + " · " + tr("ChatQuoteNotHere"),
        quote = quote,
        thumbnail = item.quoted?.attachment?.thumbnail,
        content = content.copy(alpha = 0.85f),
        icon = meta,
        lines = 2,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(NoxTheme.colors.quote)
            .combinedClickable(onClickLabel = tr("ChatQuoteOpen"), role = Role.Button, onClick = onClick, onLongClick = onLongClick),
    )
}

/** Accent bar, a title, the beginning of a message; the preview of a photo or video. */
@Composable
internal fun QuoteContent(
    title: String,
    quote: ChatQuote,
    thumbnail: ByteArray?,
    content: Color,
    icon: Color,
    lines: Int,
    modifier: Modifier = Modifier,
) {
    val colors = NoxTheme.colors
    val preview = remember(thumbnail) { AndroidThumbnails.decode(thumbnail)?.asImageBitmap() }
    Row(modifier.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(colors.primary))
        Column(Modifier.weight(1f).padding(start = 9.dp, end = 10.dp, top = 5.dp, bottom = 6.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (ChatFormat.quoteIconKey(quote) != null) {
                    Icon(quoteIcon(quote), contentDescription = null, tint = icon, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    ChatFormat.quoteText(quote),
                    style = MaterialTheme.typography.bodySmall,
                    color = content,
                    maxLines = if (quote.kind == ChatQuote.TEXT) lines else 1,
                    overflow = if (quote.kind == ChatQuote.TEXT) TextOverflow.Ellipsis else TextOverflow.MiddleEllipsis,
                )
            }
        }
        if (preview != null) {
            Image(
                preview,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.padding(end = 6.dp, top = 5.dp, bottom = 5.dp).size(38.dp).clip(RoundedCornerShape(6.dp)),
            )
        }
    }
}

private fun quoteIcon(quote: ChatQuote) = when (quote.kind) {
    ChatQuote.IMAGE -> NoxIcons.Image
    ChatQuote.VIDEO -> NoxIcons.Video
    else -> fileIcon(quote.text)
}

/** Drags the message to the right to answer it: past a threshold, felt under the finger, the release does it. */
@Composable
fun SwipeToReply(enabled: Boolean, onReply: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = NoxTheme.colors
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val reply by rememberUpdatedState(onReply)
    val threshold = with(density) { 56.dp.toPx() }
    val limit = with(density) { 76.dp.toPx() }
    val position = remember { Animatable(0f) }
    var dragged by remember { mutableFloatStateOf(0f) }
    var ready by remember { mutableStateOf(false) }
    val label = tr("ChatReply")
    Box(
        modifier
            .then(if (enabled) Modifier.semantics { customActions = listOf(CustomAccessibilityAction(label) { reply(); true }) } else Modifier)
            .draggable(
                orientation = Orientation.Horizontal,
                enabled = enabled,
                state = rememberDraggableState { delta ->
                    dragged = (dragged + delta).coerceIn(0f, limit)
                    if (ready != dragged >= threshold) {
                        ready = !ready
                        haptics.performHapticFeedback(if (ready) HapticFeedbackType.GestureThresholdActivate else HapticFeedbackType.GestureEnd)
                    }
                    scope.launch { position.snapTo(dragged) }
                },
                onDragStopped = {
                    if (ready) reply()
                    ready = false
                    dragged = 0f
                    position.animateTo(0f, NoxMotion.smooth())
                },
            ),
    ) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .padding(start = 14.dp)
                .graphicsLayer {
                    val shown = (position.value / threshold).coerceIn(0f, 1f)
                    alpha = shown
                    scaleX = 0.6f + 0.4f * shown
                    scaleY = scaleX
                }
                .size(34.dp)
                .clip(CircleShape)
                .background(if (ready) colors.mint else colors.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(NoxIcons.Reply, contentDescription = null, tint = if (ready) colors.onMint else colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
        Box(Modifier.fillMaxWidth().offset { IntOffset(position.value.roundToInt(), 0) }) { content() }
    }
}
