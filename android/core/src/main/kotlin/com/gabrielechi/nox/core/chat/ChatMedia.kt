package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.i18n.Texts
import java.util.Locale

/**
 * Photos and videos of the chat: the files NOX keeps in its media folder ([ChatMediaStore]) and shows in its viewer.
 * Every other file is saved among the downloads of the device.
 */
object ChatMedia {
    const val IMAGE = "image"
    const val VIDEO = "video"

    /** [IMAGE] or [VIDEO] for the files the viewer is for, from the extension; null for the others. */
    fun kindOf(fileName: String): String? = when (splitExtension(fileName).second.lowercase(Locale.ROOT)) {
        ".svg", ".ico" -> null // drawings and icons, not photos: the image decoders do not read them
        ".m4v" -> VIDEO
        else -> ChatThumbnails.mediaKindOf(fileName)
    }

    /** A photo or video message: decided by its first file, the only name known before the download. */
    fun isMedia(message: ChatMessage): Boolean =
        message.kind == ChatMessageKind.File && message.attachment != null && kindOf(message.attachment.fileName) != null

    /** The files of a photo or video message on this device, saved by any version of NOX. */
    fun filesOf(message: ChatMessage): List<ChatMediaFile> {
        val attachment = message.attachment
        if (attachment == null || !isMedia(message)) return emptyList()
        if (!attachment.media.isNullOrEmpty()) return attachment.media
        val path = attachment.localPath ?: return emptyList()
        return listOf(ChatMediaFile(attachment.fileName, if (attachment.fileCount == 1) attachment.size else 0, localPath = path))
    }

    /**
     * What the viewer goes through in a conversation, oldest first: every file, still on this device, of the photo and
     * video messages.
     */
    fun gallery(messages: List<ChatMessage>, store: ChatMediaStore): List<ChatMediaItem> =
        messages.filter { it.isVisible }
            .flatMap { message -> filesOf(message).map { ChatMediaItem(message, it) } }
            .filter { store.exists(it.file) }
}

/** One photo, video (or other file sent along with them) shown by the viewer. */
data class ChatMediaItem(val message: ChatMessage, val file: ChatMediaFile) {
    /** [ChatMedia.IMAGE], [ChatMedia.VIDEO], or null: the viewer shows only its name. */
    val kind: String? get() = ChatMedia.kindOf(file.fileName)

    /** "You · Today, 14:05 · 2.3 MB". */
    val details: String
        get() {
            val author = if (message.direction == ChatDirection.Outgoing) Texts.t("ChatYou") else message.conversation
            val text = "$author · ${ChatFormat.day(message.shownAtUtc)}, ${ChatFormat.time(message.shownAtUtc)}"
            return if (file.size > 0) "$text · ${ChatFormat.fileSize(file.size)}" else text
        }
}

/**
 * Zoom and position of the photo in the viewer. The photo is centred; at [zoom] 1 it fits the screen (a small one keeps
 * its size). [x] and [y] move its centre, never past its edges.
 */
class ViewerZoom {
    private var viewWidth = 1f
    private var viewHeight = 1f
    private var width = 1f
    private var height = 1f

    var zoom = 1f
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    val isZoomed: Boolean get() = zoom > 1.001f

    /** [width] and [height]: size of the photo when it fits the view. */
    fun setSizes(viewWidth: Float, viewHeight: Float, width: Float, height: Float) {
        this.viewWidth = maxOf(1f, viewWidth)
        this.viewHeight = maxOf(1f, viewHeight)
        this.width = maxOf(1f, width)
        this.height = maxOf(1f, height)
        clamp()
    }

    /** Double tap: closer on that point (from the centre of the view), or back to the whole photo. */
    fun toggle(pointX: Float, pointY: Float) = zoomTo(if (isZoomed) 1f else DOUBLE_TAP, pointX, pointY)

    /** The point (from the centre of the view) stays still. */
    fun zoomTo(zoom: Float, pointX: Float = 0f, pointY: Float = 0f) {
        val wanted = zoom.coerceIn(1f, MAXIMUM)
        val ratio = wanted / this.zoom
        x = pointX - (pointX - x) * ratio
        y = pointY - (pointY - y) * ratio
        this.zoom = wanted
        clamp()
    }

    fun moveBy(x: Float, y: Float) {
        this.x += x
        this.y += y
        clamp()
    }

    private fun clamp() {
        val spareX = maxOf(0f, (width * zoom - viewWidth) / 2)
        val spareY = maxOf(0f, (height * zoom - viewHeight) / 2)
        x = x.coerceIn(-spareX, spareX)
        y = y.coerceIn(-spareY, spareY)
    }

    companion object {
        const val MAXIMUM = 8f
        const val DOUBLE_TAP = 2.5f
    }
}
