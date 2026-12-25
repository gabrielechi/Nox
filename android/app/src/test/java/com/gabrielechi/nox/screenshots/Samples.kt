package com.gabrielechi.nox.screenshots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import com.gabrielechi.nox.core.chat.ChatAttachment
import com.gabrielechi.nox.core.chat.ChatDirection
import com.gabrielechi.nox.core.chat.ChatMessage
import com.gabrielechi.nox.core.chat.ChatMessageKind
import com.gabrielechi.nox.core.chat.ChatMessageStatus
import com.gabrielechi.nox.core.chat.ChatQuote
import com.gabrielechi.nox.data.AppSettings
import com.gabrielechi.nox.ui.chats.ConversationRow
import com.gabrielechi.nox.ui.contacts.ContactRow
import com.gabrielechi.nox.ui.settings.SettingsUiState
import com.gabrielechi.nox.ui.theme.ThemeMode
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** Realistic data for the screenshots (no server, no keys). */
object Samples {
    const val FINGERPRINT = "3F9A C21E 77B0 5D4E A1C8 09F3 6E2B D45A 8C17 F0E9 2B6D 93A4 5E08 C7D1 4FA2 B9E6"
    const val OWN_FINGERPRINT = "C04D 19E8 A7F2 63B5 0E9C D84A 2F71 B6C3 59AE 07D2 E31B 8F46 A90C 5D27 6BE1 F348"

    private val zone = ZoneId.systemDefault()
    private val today: LocalDate = LocalDate.now(zone)

    fun at(daysAgo: Long, hour: Int, minute: Int): Instant = today.minusDays(daysAgo).atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant()

    val rows = listOf(
        ConversationRow("giulia", "giulia", "Perfetto, ci vediamo alle 19 al solito posto 🌙", "21:14", 2, verified = true, attention = false, isSelf = false, fingerprint = "A1"),
        ConversationRow("marco.rossi", "marco.rossi", "📎 Contratto_firmato.pdf", "18:02", 0, verified = true, attention = false, isSelf = false, fingerprint = "B2"),
        ConversationRow("gabriele", "gabriele", "Tu: Password del Wi-Fi dell'ufficio", "Ieri", 0, verified = false, attention = false, isSelf = true, fingerprint = null),
        ConversationRow("elena_b", "elena_b", "Ti ho mandato le foto della gita!", "Lun", 5, verified = false, attention = true, isSelf = false, fingerprint = "C3"),
        ConversationRow("team-ops", "team-ops", "Tu: Il deploy di stasera è confermato", "Dom", 0, verified = true, attention = false, isSelf = false, fingerprint = "D4"),
        ConversationRow("lucab", "lucab", "Grazie mille, davvero 🙏", "02/12/26", 0, verified = true, attention = false, isSelf = false, fingerprint = "E5"),
    )

    val contacts = listOf(
        ContactRow("giulia", FINGERPRINT, Instant.parse("2026-10-02T10:00:00Z"), true),
        ContactRow("lucab", OWN_FINGERPRINT, Instant.parse("2026-11-12T10:00:00Z"), true),
        ContactRow("marco.rossi", "A4C1 0E9B 77D2 5F10 C3A8 E4B6 1D09 F27C", Instant.parse("2025-03-02T10:00:00Z"), false),
        ContactRow("team-ops", "9B2E 4C7A D1F0 63E8 B5A2 0C9D 7E41 F8B3 26AD 5C0E 91F7 B3D4 E8A6 2C15 7F09 D4B1", Instant.parse("2026-12-01T10:00:00Z"), true),
    )

    fun settings(theme: ThemeMode) = SettingsUiState(
        username = "gabriele",
        server = "nox.example.com",
        fingerprint = OWN_FINGERPRINT,
        settings = AppSettings(theme = theme, backgroundConnection = true, appLock = true),
        version = "5.6.0",
        archiveStats = "1,2 MB · 6 conversazioni · 418 messaggi",
        mediaStats = "186,4 MB · 73 file",
        hasSavedPassword = true,
        newVersion = "5.6.3",
    )

    /** The landscape as a preview of a message, and as a photo. */
    fun thumbnail(): ByteArray = landscape(1)
    fun photo(): ByteArray = landscape(6)

    private fun landscape(scale: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(320 * scale, 220 * scale, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(scale.toFloat(), scale.toFloat())
        val sky = Paint().apply { shader = LinearGradient(0f, 0f, 0f, 220f, 0xFF1E3A8A.toInt(), 0xFFF59E0B.toInt(), Shader.TileMode.CLAMP) }
        canvas.drawRect(0f, 0f, 320f, 220f, sky)
        val sun = Paint().apply { shader = RadialGradient(220f, 150f, 60f, 0xFFFDE68A.toInt(), 0x00FDE68A, Shader.TileMode.CLAMP) }
        canvas.drawCircle(220f, 150f, 60f, sun)
        val hills = Paint().apply { color = 0xFF0F172A.toInt(); isAntiAlias = true }
        canvas.drawCircle(60f, 260f, 120f, hills)
        canvas.drawCircle(260f, 290f, 140f, hills)
        val output = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, output)
        return output.toByteArray()
    }

    private fun message(
        direction: ChatDirection,
        text: String?,
        time: Instant,
        status: ChatMessageStatus = if (direction == ChatDirection.Outgoing) ChatMessageStatus.Sent else ChatMessageStatus.Received,
        attachment: ChatAttachment? = null,
        kind: ChatMessageKind = if (attachment != null) ChatMessageKind.File else ChatMessageKind.Text,
        noticeKey: String? = null,
        replyTo: ChatQuote? = null,
        id: UUID = UUID.nameUUIDFromBytes((text + time + direction).toByteArray()),
    ) = ChatMessage(
        localId = id,
        conversation = "giulia",
        direction = direction,
        kind = kind,
        text = text,
        attachment = attachment,
        sentAtUtc = time,
        receivedAtUtc = if (direction == ChatDirection.Incoming) time else null,
        status = status,
        noticeKey = noticeKey,
        replyTo = replyTo,
    )

    val unreadId: UUID = UUID.nameUUIDFromBytes("unread".toByteArray())

    fun conversation(): List<ChatMessage> = listOf(
        message(ChatDirection.Incoming, "Ciao! Hai visto il nuovo NOX per Android? 👀", at(1, 20, 41)),
        message(ChatDirection.Outgoing, "Sì, l'ho appena installato", at(1, 20, 43)),
        message(ChatDirection.Outgoing, "E il fingerprint corrisponde a quello del Mac ✅", at(1, 20, 43).plusSeconds(20)),
        message(
            ChatDirection.Incoming, null, at(1, 20, 50),
            attachment = ChatAttachment(fileName = "tramonto_lago.jpg", size = 2_480_000, thumbnail = thumbnail(), mediaKind = "image", localPath = "content://media/1"),
            status = ChatMessageStatus.Downloaded,
        ),
        message(ChatDirection.Incoming, "Guarda che tramonto ieri sera", at(1, 20, 50).plusSeconds(5)),
        message(ChatDirection.Outgoing, null, at(0, 9, 12), attachment = ChatAttachment(fileName = "Preventivo_2027.pdf", size = 842_000, localPath = "content://docs/2")),
        message(ChatDirection.Outgoing, "Ecco il preventivo, fammi sapere se va bene così", at(0, 9, 12).plusSeconds(30)),
        message(ChatDirection.Incoming, "Lo leggo in pausa pranzo", at(0, 12, 30), id = unreadId),
        message(ChatDirection.Incoming, null, at(0, 12, 31), attachment = ChatAttachment(fileName = "Note riunione.docx", size = 48_200, fileCount = 2)),
        message(ChatDirection.Incoming, "Perfetto, ci vediamo alle 19 al solito posto 🌙", at(0, 21, 14)),
        message(ChatDirection.Outgoing, "Arrivo! Porto io il vino", at(0, 21, 15), status = ChatMessageStatus.Failed),
    )

    /** Replies to a text, to a photo, to an own message and to one that is not on this device; the last is the one being answered. */
    fun replies(): List<ChatMessage> {
        val photo = message(
            ChatDirection.Incoming, null, at(0, 18, 40), status = ChatMessageStatus.Downloaded,
            attachment = ChatAttachment(fileName = "tramonto_lago.jpg", size = 2_480_000, thumbnail = thumbnail(), mediaKind = "image", localPath = "content://media/1"),
        )
        val question = message(
            ChatDirection.Incoming,
            "Per sabato: partiamo alle 8 dal parcheggio del municipio, pranzo al rifugio e rientro per le 18. Porti tu la corda e i moschettoni?",
            at(0, 18, 31),
        )
        val answer = message(ChatDirection.Outgoing, "Sì, porto tutto io", at(0, 18, 33), replyTo = ChatQuote.of(question, self = false))
        val gone = ChatQuote.create(UUID.randomUUID(), fromMe = true, ChatQuote.TEXT, "Chi guida?", 1)
        return listOf(
            question,
            answer,
            message(ChatDirection.Incoming, "Guido io", at(0, 18, 35), replyTo = gone),
            message(ChatDirection.Incoming, "Perfetto, grazie!", at(0, 18, 36), replyTo = ChatQuote.of(answer, self = false)),
            photo,
            message(ChatDirection.Outgoing, "Che spettacolo! Dove l'hai scattata?", at(0, 18, 52), replyTo = ChatQuote.of(photo, self = false)),
            message(ChatDirection.Incoming, "Al lago, ieri sera. Ci torniamo domenica?", at(0, 18, 55)),
        )
    }

    /** Without its preview: what is on screen is the photo itself. */
    fun photoMessage(): ChatMessage = replies().first { it.attachment != null }.let { it.copy(attachment = it.attachment!!.copy(thumbnail = null)) }

    fun video(): ChatMessage = message(
        ChatDirection.Incoming, null, at(0, 19, 5), status = ChatMessageStatus.Downloaded,
        attachment = ChatAttachment(fileName = "VID_20261224_190455.mp4", size = 48_300_000, thumbnail = thumbnail(), mediaKind = "video"),
    )

    fun ago(minutes: Long): Instant = Instant.now() - Duration.ofMinutes(minutes)
}
