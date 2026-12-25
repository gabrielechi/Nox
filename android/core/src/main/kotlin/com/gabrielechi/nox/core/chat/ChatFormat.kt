package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.i18n.Texts
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** How the chat shows times, sizes, names and previews: the same rules as the desktop clients. */
object ChatFormat {
    /** Avatar colours, picked from the fingerprint (or the name) so a contact keeps its colour on every device. */
    val avatarColors: List<Long> = listOf(
        0xFF2F7D62, 0xFF3D6FB6, 0xFF8A5CC2, 0xFFB4693A, 0xFFA8486A, 0xFF3C8A99, 0xFF7A8B33, 0xFF5967C9,
    )

    private val clock = DateTimeFormatter.ofPattern("HH:mm")
    private val shortDate = DateTimeFormatter.ofPattern("dd/MM/yy")

    /** Time of a bubble: "14:05". */
    fun time(utc: Instant, zone: ZoneId = ZoneId.systemDefault()): String = clock.format(utc.atZone(zone))

    /** Date of the conversation list: the time today, "Ieri", the weekday this week, otherwise the date. */
    fun shortDate(utc: Instant, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): String {
        val local = utc.atZone(zone)
        val day = local.toLocalDate()
        return when {
            day == today -> clock.format(local)
            day == today.minusDays(1) -> Texts.t("ChatYesterday")
            day > today.minusDays(7) -> capitalize(local.dayOfWeek.getDisplayName(TextStyle.SHORT, Texts.locale).trimEnd('.'))
            else -> shortDate.format(local)
        }
    }

    /** Day separator of a conversation: "Oggi", "Ieri", "Lunedì 12 novembre" (with the year when not this year). */
    fun day(utc: Instant, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): String {
        val day = utc.atZone(zone).toLocalDate()
        return when (day) {
            today -> Texts.t("ChatToday")
            today.minusDays(1) -> Texts.t("ChatYesterday")
            else -> {
                val pattern = if (day.year == today.year) "EEEE d MMMM" else "EEEE d MMMM yyyy"
                capitalize(DateTimeFormatter.ofPattern(pattern, Texts.locale).format(day))
            }
        }
    }

    fun localDay(utc: Instant, zone: ZoneId = ZoneId.systemDefault()): LocalDate = utc.atZone(zone).toLocalDate()

    fun fileSize(bytes: Long): String {
        val units = listOf(Texts.t("Bytes"), "KB", "MB", "GB", "TB")
        var size = bytes.toDouble()
        var unit = 0
        while (size >= 1024 && unit < units.size - 1) {
            size /= 1024
            unit++
        }
        if (unit == 0) return "$bytes ${units[0]}"
        val rounded = String.format(Texts.locale, "%.1f", size).removeSuffix(",0").removeSuffix(".0")
        return "$rounded ${units[unit]}"
    }

    fun initials(username: String): String {
        val parts = username.split('.', '_', '-', ' ', '@').filter { it.isNotEmpty() }
        val initials = when {
            parts.size >= 2 -> "${parts[0][0].uppercaseChar()}${parts[1][0].uppercaseChar()}"
            username.length >= 2 -> "${username[0].uppercaseChar()}${username.substring(1, 2).lowercase(Locale.ROOT)}"
            else -> username.uppercase(Locale.ROOT)
        }
        return initials.ifEmpty { "?" }
    }

    /** ARGB colour of the avatar of [username] (same choice as the desktop clients). */
    fun avatarColor(username: String, fingerprint: String?): Long {
        val hash = Bytes.sha256(((fingerprint ?: "") + "|" + username.lowercase(Locale.ROOT)).encodeToByteArray())
        return avatarColors[(hash[0].toInt() and 0xFF) % avatarColors.size]
    }

    /** Icon of a file by extension: pdf, image, video, music, archive, table, code, text or file. */
    fun fileIconKey(fileName: String): String = when (splitExtension(fileName).second.lowercase(Locale.ROOT)) {
        ".pdf" -> "pdf"
        ".jpg", ".jpeg", ".png", ".webp", ".gif", ".svg", ".bmp", ".ico", ".heic" -> "image"
        ".mp4", ".mov", ".mkv", ".avi", ".webm" -> "video"
        ".mp3", ".wav", ".ogg", ".flac", ".m4a" -> "music"
        ".zip", ".rar", ".7z", ".gz", ".tar" -> "archive"
        ".csv", ".xlsx", ".xls", ".ods", ".numbers" -> "table"
        ".cs", ".js", ".py", ".html", ".json", ".xml", ".kt" -> "code"
        ".txt", ".md", ".doc", ".docx", ".odt", ".rtf", ".pages" -> "text"
        else -> "file"
    }

    /** One line of preview for the list of chats. */
    fun preview(message: ChatMessage?): String {
        if (message == null) return Texts.t("ChatNoMessagesYet")
        var text = when (message.kind) {
            ChatMessageKind.File -> "📎 " + (message.attachment?.let(::attachmentTitle) ?: "")
            ChatMessageKind.Notice -> notice(message)
            ChatMessageKind.Text -> message.text ?: ""
        }
        text = text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
        if (message.direction == ChatDirection.Outgoing && message.kind != ChatMessageKind.Notice)
            text = Texts.t("ChatYouPrefix", text)
        return if (text.length > 120) text.take(120) else text
    }

    /** "photo.jpg", or "photo.jpg +2" for an attachment of three files. */
    fun attachmentTitle(attachment: ChatAttachment): String = fileNames(attachment.fileName, attachment.fileCount)

    private fun fileNames(first: String, count: Int): String = if (count > 1) "$first +${count - 1}" else first

    /** Who wrote the quoted message: "You" or the other person of the conversation. */
    fun quoteAuthor(quote: ChatQuote, conversation: String): String = if (quote.fromMe) Texts.t("ChatYou") else conversation

    fun quoteText(quote: ChatQuote): String = if (quote.kind == ChatQuote.TEXT) quote.text else fileNames(quote.text, quote.fileCount)

    /** Icon of a quoted file (see [fileIconKey]), null for a text. */
    fun quoteIconKey(quote: ChatQuote): String? = when (quote.kind) {
        ChatQuote.TEXT -> null
        ChatQuote.FILE -> fileIconKey(quote.text)
        else -> quote.kind
    }

    fun notice(message: ChatMessage): String {
        val key = message.noticeKey ?: return ""
        return if (message.noticeArgument == null) Texts.t(key) else Texts.t(key, message.noticeArgument)
    }

    /** Fingerprint in rows of [groupsPerRow] groups ("ABCD EF01 …"), for a monospaced block. */
    fun fingerprintRows(fingerprint: String, groupsPerRow: Int = 4): List<String> =
        fingerprint.split(' ').filter { it.isNotEmpty() }.chunked(groupsPerRow).map { it.joinToString("  ") }

    /** The fingerprint with its last 4 characters hidden, and those characters (to be typed by the user). */
    fun maskFingerprint(fingerprint: String): Pair<String, String> {
        val compact = fingerprint.replace(" ", "")
        require(compact.length >= 4) { "Fingerprint too short." }
        return fingerprint.dropLast(4) + "••••" to compact.takeLast(4)
    }

    private fun capitalize(value: String): String =
        value.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Texts.locale) else it.toString() }
}
