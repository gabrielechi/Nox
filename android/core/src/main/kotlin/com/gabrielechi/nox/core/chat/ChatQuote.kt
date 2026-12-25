package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.json.UuidSerializer
import kotlinx.serialization.Serializable
import java.text.BreakIterator
import java.util.UUID

/**
 * The message a reply answers. The id chosen by the sender's client is the same on every device, so it finds the
 * original wherever it is; the extract is for the devices that do not have it (the history is local: another device of
 * the same account, or a conversation cleared meanwhile). It travels inside the encrypted message.
 */
@Serializable
data class ChatQuote(
    /** [ChatMessage.localId] of the original. */
    @Serializable(UuidSerializer::class) val messageId: UUID,
    /** The original was written by this account. */
    val fromMe: Boolean = false,
    /** [TEXT], [FILE], [IMAGE] or [VIDEO]. */
    val kind: String = TEXT,
    /** Beginning of the text on one line, or the file name. */
    val text: String = "",
    val fileCount: Int = 1,
) {
    companion object {
        /** Longest extract, in characters: a line or two in the bubble. */
        const val MAXIMUM_TEXT_LENGTH = 200

        const val TEXT = "text"
        const val FILE = "file"
        const val IMAGE = "image"
        const val VIDEO = "video"

        /**
         * Both sides have the message, so a reply to it can be found on the other device: not a notice of NOX, not held
         * until its identity is accepted, not still to be sent.
         */
        fun canQuote(message: ChatMessage): Boolean =
            message.isVisible && message.kind != ChatMessageKind.Notice &&
                message.status != ChatMessageStatus.Sending && message.status != ChatMessageStatus.Failed

        /** [self]: conversation with oneself, where everything was written by this account. */
        fun of(message: ChatMessage, self: Boolean): ChatQuote {
            val fromMe = self || message.direction == ChatDirection.Outgoing
            val attachment = message.attachment ?: return create(message.localId, fromMe, TEXT, message.text, 1)
            val kind = if (attachment.thumbnail == null) FILE else attachment.mediaKind
            return create(message.localId, fromMe, kind, attachment.fileName, attachment.fileCount)
        }

        /** A quote with every field brought within its limits (they may come from another client). */
        fun create(messageId: UUID, fromMe: Boolean, kind: String?, text: String?, fileCount: Int): ChatQuote = ChatQuote(
            messageId = messageId,
            fromMe = fromMe,
            kind = if (kind == FILE || kind == IMAGE || kind == VIDEO) kind else TEXT,
            text = extract(text),
            fileCount = maxOf(1, fileCount),
        )

        /**
         * The beginning of [text] on one line: spaces and line breaks become one space, other control characters go
         * away, and the cut never splits a character made of several code units (emoji, accents).
         */
        fun extract(text: String?): String {
            if (text.isNullOrEmpty()) return ""
            val line = StringBuilder(MAXIMUM_TEXT_LENGTH + 1)
            val characters = BreakIterator.getCharacterInstance().apply { setText(text) }
            var space = false
            var start = characters.first()
            var end = characters.next()
            while (end != BreakIterator.DONE) {
                if (text[start].isWhitespace()) {
                    space = line.isNotEmpty()
                } else if (!text[start].isISOControl()) {
                    if (line.length + (if (space) 1 else 0) + (end - start) > MAXIMUM_TEXT_LENGTH - 1) return line.append('…').toString()
                    if (space) line.append(' ')
                    line.append(text, start, end)
                    space = false
                }
                start = end
                end = characters.next()
            }
            return line.toString()
        }
    }
}
