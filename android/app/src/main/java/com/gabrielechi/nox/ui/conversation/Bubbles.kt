package com.gabrielechi.nox.ui.conversation

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.core.chat.ChatAttachment
import com.gabrielechi.nox.core.chat.ChatFormat
import com.gabrielechi.nox.core.chat.ChatMessageKind
import com.gabrielechi.nox.core.chat.ChatMessageStatus
import com.gabrielechi.nox.core.chat.ChatQuote
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.platform.AndroidThumbnails
import com.gabrielechi.nox.ui.components.Chip
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.BubbleShapes
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import kotlin.math.roundToInt

/** What a bubble can ask (the screen decides how). */
interface BubbleActions {
    fun onLongPress(item: ChatItem.Bubble)
    fun onRetry(item: ChatItem.Bubble)
    fun onDownload(item: ChatItem.Bubble)
    fun onOpen(item: ChatItem.Bubble)

    /** Answers a message that both sides have ([ChatQuote.canQuote]). */
    fun onReply(item: ChatItem.Bubble)
}

/**
 * A message: mint bubble on the right for the user, grey on the left for the other person, as on the desktop.
 * [onQuote] leads to the message it answers; [light], from 0 to 1, lights it up when a quote led here.
 */
@Composable
fun MessageBubble(
    item: ChatItem.Bubble,
    progress: Float?,
    maxWidth: Dp,
    actions: BubbleActions,
    modifier: Modifier = Modifier,
    onQuote: () -> Unit = {},
    light: () -> Float = { 0f },
) {
    val colors = NoxTheme.colors
    val outgoing = item.outgoing
    val message = item.message
    val shape = if (outgoing) BubbleShapes.outgoing(item.first, item.last) else BubbleShapes.incoming(item.first, item.last)
    val content = if (outgoing) colors.onOutgoing else colors.onIncoming
    val meta = if (outgoing) colors.outgoingMeta else colors.onSurfaceVariant
    val failed = message.status == ChatMessageStatus.Failed
    val quote = item.quote

    Column(
        modifier
            .fillMaxWidth()
            .padding(start = if (outgoing) 56.dp else 12.dp, end = if (outgoing) 12.dp else 56.dp, top = if (item.first) 6.dp else 2.dp),
        horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start,
    ) {
        Box(
            Modifier
                .widthIn(max = maxWidth)
                .clip(shape)
                .background(if (outgoing) colors.outgoing else colors.incoming)
                .drawWithContent {
                    drawContent()
                    val alpha = light() * LIGHT
                    if (alpha > 0f) drawRect(colors.primary, alpha = alpha)
                }
                .combinedClickable(
                    onClick = { if (message.kind == ChatMessageKind.File) actions.onOpen(item) },
                    onLongClick = { actions.onLongPress(item) },
                ),
        ) {
            val file = message.kind == ChatMessageKind.File
            // As wide as the wider of the quote and the message.
            Column(if (file) Modifier.width(ATTACHMENT_WIDTH) else if (quote != null) Modifier.width(IntrinsicSize.Max) else Modifier) {
                if (quote != null) {
                    QuoteBlock(
                        item, quote, content, meta,
                        onClick = onQuote,
                        onLongClick = { actions.onLongPress(item) },
                        modifier = Modifier.fillMaxWidth().padding(start = 5.dp, end = 5.dp, top = 5.dp),
                    )
                }
                if (file) AttachmentContent(item, progress, content, meta, actions)
                else TextContent(message.text.orEmpty(), item, content, meta, if (quote != null) Modifier.fillMaxWidth() else Modifier)
            }
        }
        AnimatedVisibility(failed) {
            Row(Modifier.padding(top = 6.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(NoxIcons.Alert, contentDescription = null, tint = colors.error, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    message.noticeKey?.let { key -> message.noticeArgument?.let { Texts.t(key, it) } ?: Texts.t(key) } ?: tr("ChatSendFailed"),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.error,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(8.dp))
                Box(Modifier.clip(CircleShape).clickable { actions.onRetry(item) }) {
                    Chip(tr("ChatRetry"), icon = NoxIcons.Retry, color = colors.error)
                }
            }
        }
    }
}

/** How strongly a message is lit up at first. */
private const val LIGHT = 0.28f

private val ATTACHMENT_WIDTH = 264.dp

/** Text with the time on its last line when it fits, otherwise on a line of its own. */
@Composable
private fun TextContent(text: String, item: ChatItem.Bubble, content: Color, meta: Color, modifier: Modifier = Modifier) {
    val layout = remember { mutableStateOf<TextLayoutResult?>(null) }
    Layout(
        content = {
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                color = content,
                onTextLayout = { layout.value = it },
            )
            Meta(item, meta)
        },
        modifier = modifier.padding(start = 14.dp, end = 12.dp, top = 9.dp, bottom = 7.dp),
    ) { measurables, constraints ->
        val gap = 8.dp.roundToPx()
        val textPlaceable = measurables[0].measure(constraints.copy(minWidth = 0))
        val metaPlaceable = measurables[1].measure(Constraints())
        val result = layout.value
        val lastLineWidth = if (result != null && result.lineCount > 0) {
            val line = result.lineCount - 1
            (result.getLineRight(line) - result.getLineLeft(line)).roundToInt()
        } else {
            textPlaceable.width
        }
        val singleLine = (result?.lineCount ?: 1) <= 1
        val inline = lastLineWidth + gap + metaPlaceable.width <= constraints.maxWidth
        val needed: Int
        val height: Int
        if (inline) {
            needed = if (singleLine) textPlaceable.width + gap + metaPlaceable.width else maxOf(textPlaceable.width, lastLineWidth + gap + metaPlaceable.width)
            height = maxOf(textPlaceable.height, metaPlaceable.height)
        } else {
            needed = maxOf(textPlaceable.width, metaPlaceable.width)
            height = textPlaceable.height + metaPlaceable.height
        }
        val width = needed.coerceIn(constraints.minWidth, constraints.maxWidth)
        layout(width, height) {
            textPlaceable.place(0, 0)
            metaPlaceable.place(width - metaPlaceable.width, height - metaPlaceable.height)
        }
    }
}

@Composable
private fun Meta(item: ChatItem.Bubble, color: Color) {
    val colors = NoxTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(item.time, style = MaterialTheme.typography.labelSmall, color = color)
        if (item.outgoing) {
            Spacer(Modifier.width(4.dp))
            AnimatedContent(
                targetState = item.message.status,
                transitionSpec = { scaleIn(NoxMotion.bouncy(), initialScale = 0.4f) + fadeIn() togetherWith scaleOut() + fadeOut() },
                label = "status",
            ) { status ->
                val (icon, tint) = when (status) {
                    ChatMessageStatus.Sending -> NoxIcons.Clock to color
                    ChatMessageStatus.Failed -> NoxIcons.Alert to colors.error
                    else -> NoxIcons.Check to color
                }
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
            }
        }
    }
}

fun fileIcon(fileName: String): ImageVector = when (ChatFormat.fileIconKey(fileName)) {
    "pdf" -> NoxIcons.Pdf
    "image" -> NoxIcons.Image
    "video" -> NoxIcons.Video
    "music" -> NoxIcons.Music
    "archive" -> NoxIcons.Archive
    "table" -> NoxIcons.Table
    "code" -> NoxIcons.Code
    "text" -> NoxIcons.FileText
    else -> NoxIcons.File
}

@Composable
private fun AttachmentContent(item: ChatItem.Bubble, progress: Float?, content: Color, meta: Color, actions: BubbleActions) {
    val attachment = item.message.attachment ?: ChatAttachment()
    val preview = remember(attachment.thumbnail) { AndroidThumbnails.decode(attachment.thumbnail) }
    Column {
        if (preview != null) {
            MediaPreview(preview, video = attachment.mediaKind == "video", progress = progress)
        }
        FileRow(item, attachment, progress, content, meta, actions, compact = preview != null)
    }
}

@Composable
private fun MediaPreview(bitmap: Bitmap, video: Boolean, progress: Float?) {
    val ratio = (bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)).coerceIn(0.6f, 1.8f)
    Box(
        Modifier.padding(4.dp).fillMaxWidth().aspectRatio(ratio).heightIn(max = 300.dp).clip(RoundedCornerShape(13.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Image(bitmap.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        if (video || progress != null) {
            Box(Modifier.size(52.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                if (progress != null) {
                    val animated by animateFloatAsState(progress, NoxMotion.gentle(), label = "media-progress")
                    CircularProgressIndicator(progress = { animated }, color = Color.White, trackColor = Color.White.copy(alpha = 0.25f), strokeWidth = 3.dp, strokeCap = StrokeCap.Round, modifier = Modifier.size(44.dp))
                } else {
                    Icon(NoxIcons.Play, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                }
            }
        }
    }
}

@Composable
private fun FileRow(
    item: ChatItem.Bubble,
    attachment: ChatAttachment,
    progress: Float?,
    content: Color,
    meta: Color,
    actions: BubbleActions,
    compact: Boolean,
) {
    val colors = NoxTheme.colors
    val message = item.message
    val status = message.status
    Row(
        Modifier.fillMaxWidth().padding(start = 10.dp, end = 12.dp, top = if (compact) 2.dp else 10.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!compact) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(46.dp)) {
                Box(
                    Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)).background(content.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(fileIcon(attachment.fileName), contentDescription = null, tint = content, modifier = Modifier.size(22.dp))
                }
                if (progress != null) {
                    val animated by animateFloatAsState(progress, NoxMotion.gentle(), label = "file-progress")
                    CircularProgressIndicator(
                        progress = { animated },
                        color = content,
                        trackColor = content.copy(alpha = 0.15f),
                        strokeWidth = 2.5.dp,
                        strokeCap = StrokeCap.Round,
                        modifier = Modifier.size(54.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                ChatFormat.attachmentTitle(attachment),
                style = MaterialTheme.typography.titleSmall,
                color = content,
                maxLines = 2,
                overflow = TextOverflow.MiddleEllipsis,
            )
            Spacer(Modifier.height(2.dp))
            val detail = when {
                progress != null && item.outgoing -> tr("AndroidSendingProgress", (progress * 100).roundToInt())
                progress != null -> tr("AndroidDownloadingProgress", (progress * 100).roundToInt())
                status == ChatMessageStatus.Expired -> tr("ChatFileExpired")
                else -> ChatFormat.fileSize(attachment.size)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(detail, style = MaterialTheme.typography.labelSmall, color = meta, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(8.dp))
                Meta(item, meta)
            }
        }
        val incomingReady = !item.outgoing && status == ChatMessageStatus.Received && progress == null
        if (incomingReady) {
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(colors.mint).clickable { actions.onDownload(item) },
                contentAlignment = Alignment.Center,
            ) { Icon(NoxIcons.Download, contentDescription = tr("Download"), tint = colors.onMint, modifier = Modifier.size(20.dp)) }
        }
    }
}

/** A message of NOX itself, centered. */
@Composable
fun NoticeRow(item: ChatItem.Notice) {
    val colors = NoxTheme.colors
    Box(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).background(colors.tertiaryContainer).padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(NoxIcons.Info, contentDescription = null, tint = colors.tertiary, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(8.dp))
            Text(item.text, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
fun DayRow(item: ChatItem.Day) {
    val colors = NoxTheme.colors
    Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
        Text(
            item.label,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(colors.surface)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(8.dp))
                .padding(horizontal = 11.dp, vertical = 5.dp),
        )
    }
}

@Composable
fun UnreadRow(item: ChatItem.UnreadMarker) {
    val colors = NoxTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(1.dp).background(colors.primary.copy(alpha = 0.5f)))
        Text(
            tr("ChatNewMessages") + " · " + item.count,
            style = MaterialTheme.typography.labelMedium,
            color = colors.primary,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        Box(Modifier.weight(1f).height(1.dp).background(colors.primary.copy(alpha = 0.5f)))
    }
}
