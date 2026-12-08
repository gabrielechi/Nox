package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.NetworkException
import com.gabrielechi.nox.core.account.PasswordRules
import com.gabrielechi.nox.core.account.PasswordStrength
import com.gabrielechi.nox.core.api.ApiException
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.core.json.parseGuid
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatFormatsTest {
    @Before
    fun italian() = Texts.apply(Texts.ITALIAN)

    @Test
    fun bodyKeepsTextAsUtf8AndOmitsNulls() {
        val message = ChatMessage(
            localId = UUID.fromString("3f2504e0-4f89-11d3-9a0c-0305e82c3301"),
            kind = ChatMessageKind.Text,
            text = "ciao 👋 \"tu\"\n\\",
            sentAtUtc = Instant.parse("2026-12-08T10:15:30.123Z"),
        )
        val json = ChatService.serializeBody(ChatService.bodyFor(message)).decodeToString()
        assertEquals(
            """{"v":1,"type":"text","id":"3f2504e0-4f89-11d3-9a0c-0305e82c3301","sentAtUtc":"2026-12-08T10:15:30.123Z","text":"ciao 👋 \"tu\"\n\\"}""",
            json,
        )
        // 16,000 emoji (as UTF-16, 8,000 characters each counted twice) still fit in a message.
        val long = message.copy(text = "😀".repeat(ChatService.MAXIMUM_TEXT_LENGTH / 2))
        assertTrue(ChatService.serializeBody(ChatService.bodyFor(long)).size < 40_000)
    }

    @Test
    fun bodyWrittenByTheDesktopClientsIsRead() {
        val body = ChatService.parseBody(
            """{"v":1,"type":"file","id":"3f2504e0-4f89-11d3-9a0c-0305e82c3301","sentAtUtc":"2026-12-08T10:15:30.1234567Z",""" +
                """"transferId":"6f9619ff-8b86-d011-b42d-00c04fc964ff","fileName":"foto.jpg","size":12345,"fileCount":2,""" +
                """"thumb":"/9j/4AAQ","media":"image","future":"ignored"}""",
        )
        assertEquals("file", body.type)
        assertEquals(parseGuid("6f9619ff-8b86-d011-b42d-00c04fc964ff"), body.transferId)
        assertEquals(Instant.parse("2026-12-08T10:15:30.1234567Z"), body.sentAtUtc)
        assertEquals(12345L, body.size)
        assertEquals(2, body.fileCount)
        assertEquals(0xFF.toByte(), body.thumb!![0])
        assertNull(body.text)
    }

    @Test
    fun failuresBecomeTheNoticesOfTheDesktopClients() {
        assertEquals("RecipientMustUpdateNox" to "bob", ChatService.failureNotice(ChatUnavailableException(ChatUnavailableReason.RecipientOutdated, "bob"), "bob"))
        assertEquals("ChatIdentityChanged" to "bob", ChatService.failureNotice(ChatIdentityChangedException("bob"), "bob"))
        assertEquals("RecipientMailboxFull" to null, ChatService.failureNotice(ApiException(409, "x", serverMessage = "Recipient mailbox is full."), "bob"))
        assertEquals("CannotReachTheServerCheckYour" to null, ChatService.failureNotice(NetworkException(false, IOException()), "bob"))
        assertEquals("ChatSendFailed" to null, ChatService.failureNotice(IllegalStateException(), "bob"))
    }

    @Test
    fun formats() {
        assertEquals("512 ${Texts.t("Bytes")}", ChatFormat.fileSize(512))
        assertEquals("1,5 KB", ChatFormat.fileSize(1536))
        assertEquals("2 MB", ChatFormat.fileSize(2L * 1024 * 1024))
        assertEquals("MR", ChatFormat.initials("mario.rossi"))
        assertEquals("Al", ChatFormat.initials("alice"))
        assertEquals(ChatFormat.avatarColor("Alice", "AB"), ChatFormat.avatarColor("alice", "AB"))
        assertEquals("image", ChatFormat.fileIconKey("IMG_001.HEIC"))
        assertEquals("pdf", ChatFormat.fileIconKey("contratto.pdf"))
        val (masked, last) = ChatFormat.maskFingerprint("ABCD 1234 EF56 7890")
        assertEquals("ABCD 1234 EF56 ••••", masked)
        assertEquals("7890", last)

        val today = LocalDate.of(2026, 12, 8)
        assertEquals("Oggi", ChatFormat.day(Instant.parse("2026-12-08T09:00:00Z"), today, ZoneOffset.UTC))
        assertEquals("Ieri", ChatFormat.day(Instant.parse("2026-12-07T09:00:00Z"), today, ZoneOffset.UTC))
        assertEquals("Venerdì 4 dicembre", ChatFormat.day(Instant.parse("2026-12-04T09:00:00Z"), today, ZoneOffset.UTC))
        assertEquals("09:00", ChatFormat.shortDate(Instant.parse("2026-12-08T09:00:00Z"), today, ZoneOffset.UTC))
        assertEquals("12/03/25", ChatFormat.shortDate(Instant.parse("2025-03-12T09:00:00Z"), today, ZoneOffset.UTC))
        assertEquals("Tu: 📎 foto.jpg +1", ChatFormat.preview(
            ChatMessage(UUID.randomUUID(), direction = ChatDirection.Outgoing, kind = ChatMessageKind.File,
                attachment = ChatAttachment(fileName = "foto.jpg", fileCount = 2)),
        ))
    }

    @Test
    fun textsUseDotNetPlaceholders() {
        assertEquals("Il messaggio supera i 16000 caratteri.", Texts.t("ChatMessageTooLong", 16000))
        Texts.apply(Texts.ENGLISH)
        assertTrue(Texts.t("ChatMessageTooLong", 5).contains("5"))
        assertEquals("a {b} 1", Texts.format("a {{b}} {0}", arrayOf(1)))
    }

    @Test
    fun passwordRules() {
        assertFalse(PasswordRules.isValid("short"))
        assertEquals(5, PasswordRules.missing("").size)
        assertTrue(PasswordRules.isValid("Correct-Horse-42!"))
        assertEquals(listOf(Texts.t("ASpecialCharacter")), PasswordRules.missing("CorrectHorse42"))
        assertEquals(0, PasswordStrength.level("", "alice"))
        assertTrue(PasswordStrength.level("alice12345678", "alice") <= 2)
        assertEquals(4, PasswordStrength.level("vY7#qL!m2@pZ9\$tR", "alice"))
    }
}
