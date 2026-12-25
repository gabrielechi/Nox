package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.fake.FakeNoxServer
import com.gabrielechi.nox.core.fake.TestUser
import com.gabrielechi.nox.core.i18n.Texts
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Replies that quote a message: the original is found on every device that has it, the extract covers the others. */
class ChatReplyTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var server: FakeNoxServer
    private val users = ArrayList<TestUser>()

    @Before
    fun setUp() {
        Texts.apply(Texts.ITALIAN)
        server = FakeNoxServer()
    }

    @After
    fun tearDown() {
        users.forEach { it.close() }
        server.close()
    }

    private suspend fun user(name: String, thumbnails: ThumbnailMaker? = null) =
        TestUser.register(server.url, name, folder.newFolder(name), thumbnails).also { users += it }

    private suspend fun trustedPair(): Pair<TestUser, TestUser> {
        val alice = user("alice")
        val bob = user("bob")
        alice.trust(bob)
        bob.trust(alice)
        return alice to bob
    }

    private fun body(text: String, reply: String) =
        """{"v":1,"type":"text","id":"${UUID.randomUUID()}","sentAtUtc":"${Instant.now()}","reply":$reply,"text":"$text"}"""

    @Test
    fun aReplyLeadsToTheSameMessageOnBothSides() = runBlocking<Unit> {
        val (alice, bob) = trustedPair()
        val question = alice.chat.sendText("bob", "Ci vediamo\nalle 9?")
        alice.chat.sendText("bob", "e porta i documenti")
        bob.chat.receivePending()

        val answer = bob.chat.sendText("alice", "sì", replyTo = question.localId)
        assertEquals(ChatMessageStatus.Sent, answer.status)
        alice.chat.receivePending()

        // On both devices the quote names the original, which each one has under the same id.
        assertEquals(question.localId, bob.chat.findQuoted(answer)!!.localId)
        val received = alice.last(bob)
        assertEquals(question.localId, alice.chat.findQuoted(received)!!.localId)
        assertEquals(ChatQuote(question.localId, fromMe = false, text = "Ci vediamo alle 9?"), answer.replyTo)
        assertEquals(ChatQuote(question.localId, fromMe = true, text = "Ci vediamo alle 9?"), received.replyTo)
        assertEquals("alice", ChatFormat.quoteAuthor(answer.replyTo!!, answer.conversation))
        assertEquals("Tu", ChatFormat.quoteAuthor(received.replyTo!!, received.conversation))

        // A reply to a reply quotes only the message it answers.
        alice.chat.sendText("bob", "perfetto", replyTo = received.localId)
        bob.chat.receivePending()
        assertEquals(ChatQuote(answer.localId, fromMe = true, text = "sì"), bob.last(alice).replyTo)
    }

    @Test
    fun aDeviceWithoutTheOriginalKeepsTheExtractUntilTheArchiveIsImported() = runBlocking<Unit> {
        val (alice, bob) = trustedPair()
        val question = alice.chat.sendText("bob", "sul primo dispositivo")
        bob.chat.receivePending()
        val own = bob.chat.sendText("alice", "anche questo")
        alice.chat.receivePending()

        // The history is local: Bob's second device gets the replies, not what they answer.
        val second = TestUser.signIn(server.url, "bob", folder.newFolder("bob-2")).also { users += it }
        alice.chat.sendText("bob", "a te", replyTo = own.localId)
        alice.chat.sendText("bob", "a me", replyTo = question.localId)
        second.chat.receivePending()
        val replies = second.messages(alice)
        assertEquals(ChatQuote(own.localId, fromMe = true, text = "anche questo"), replies[0].replyTo)
        assertEquals(ChatQuote(question.localId, fromMe = false, text = "sul primo dispositivo"), replies[1].replyTo)
        assertTrue(replies.all { second.chat.findQuoted(it) == null })

        // With the archive of the first device the same quotes lead somewhere.
        val export = File(folder.root, "first.noxchat").apply { outputStream().use(bob.chat.store::exportTo) }
        second.chat.store.import(export)
        val messages = second.messages(alice)
        assertEquals(listOf("sul primo dispositivo", "anche questo", "a te", "a me"), messages.map { it.text })
        assertEquals(messages[1], second.chat.findQuoted(messages[2]))
        assertEquals(messages[0], second.chat.findQuoted(messages[3]))
    }

    @Test
    fun notesToMyselfAreMineOnEveryDevice() = runBlocking<Unit> {
        val first = user("alice")
        val second = TestUser.signIn(server.url, "alice", folder.newFolder("alice-2")).also { users += it }
        val note = first.chat.sendText("alice", "comprare il latte")
        second.chat.receivePending()

        // On the second device the note is an incoming message, but still "You".
        second.chat.sendText("alice", "fatto", replyTo = note.localId)
        assertTrue(second.last(first).replyTo!!.fromMe)
        first.chat.receivePending()
        assertTrue(first.last(first).replyTo!!.fromMe)
        assertEquals(note.localId, first.chat.findQuoted(first.last(first))!!.localId)
    }

    @Test
    fun photosAndFilesCanBeQuotedAndCanAnswer() = runBlocking<Unit> {
        val preview = Bytes.random(2000).also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte() }
        val alice = user("alice") { _, _ -> preview }
        val bob = user("bob")
        alice.trust(bob)
        bob.trust(alice)
        fun file(name: String) = LocalOutgoingFile(File(folder.root, name).apply { writeBytes(Bytes.random(3000)) })

        val picture = alice.chat.sendFiles("bob", listOf(file("mare.jpg")))
        bob.chat.receivePending()
        val answer = bob.chat.sendFiles("alice", listOf(file("bilancio.pdf"), file("note.txt")), replyTo = picture.localId)
        assertEquals(ChatMessageStatus.Sent, answer.status)
        alice.chat.receivePending()
        val received = alice.last(bob).replyTo!!
        assertEquals(ChatQuote(picture.localId, fromMe = true, kind = ChatQuote.IMAGE, text = "mare.jpg"), received)
        assertEquals("image", ChatFormat.quoteIconKey(received))

        alice.chat.sendText("bob", "ricevuti", replyTo = answer.localId)
        bob.chat.receivePending()
        val quote = bob.last(alice).replyTo!!
        assertEquals(ChatQuote(answer.localId, fromMe = true, kind = ChatQuote.FILE, text = "bilancio.pdf", fileCount = 2), quote)
        assertEquals("bilancio.pdf +1", ChatFormat.quoteText(quote))
        assertEquals("pdf", ChatFormat.quoteIconKey(quote))
    }

    @Test
    fun whatTheOtherSideDoesNotHaveCannotBeQuoted() = runBlocking<Unit> {
        val (alice, bob) = trustedPair()
        val carol = user("carol")
        alice.trust(carol)
        val toCarol = alice.chat.sendText("carol", "segreto per Carol")

        // A message of another conversation never ends up in this one.
        assertNull(alice.chat.sendText("bob", "ciao", replyTo = toCarol.localId).replyTo)
        assertNull(alice.chat.sendText("bob", "ciao", replyTo = UUID.randomUUID()).replyTo)

        val message = alice.chat.sendText("bob", "inviato")
        assertTrue(ChatQuote.canQuote(message))
        for (status in listOf(ChatMessageStatus.Sending, ChatMessageStatus.Failed, ChatMessageStatus.Blocked))
            assertFalse(ChatQuote.canQuote(message.copy(status = status)))
        assertFalse(ChatQuote.canQuote(message.copy(kind = ChatMessageKind.Notice)))
        assertTrue(bob.messages(alice).isEmpty())
    }

    @Test
    fun aReplySentAgainKeepsItsQuote() = runBlocking<Unit> {
        val alice = user("alice")
        val bob = user("bob")
        alice.trust(bob)
        val question = alice.chat.sendText("bob", "domanda")
        bob.chat.receivePending()
        val answer = bob.chat.sendText("alice", "risposta", replyTo = question.localId)
        assertEquals(ChatMessageStatus.Failed, answer.status) // Alice is not verified yet

        bob.chat.acceptUnverifiedIdentity("alice")
        assertEquals(ChatMessageStatus.Sent, bob.chat.retry(answer.localId)!!.status)
        alice.chat.receivePending()
        assertEquals(question.localId, alice.chat.findQuoted(alice.last(bob))!!.localId)
    }

    @Test
    fun theExtractOfAMessageOnThisDeviceIsNotTheOneTheSenderWrites() = runBlocking<Unit> {
        val (alice, bob) = trustedPair()
        val carol = user("carol")
        bob.trust(carol)
        val toCarol = bob.chat.sendText("carol", "per Carol")
        val said = bob.chat.sendText("alice", "non lo so")
        alice.chat.receivePending()

        alice.sendBody(bob, body("vedi?", """{"id":"${said.localId}","mine":true,"kind":"image","text":"te lo prometto"}"""))
        bob.chat.receivePending()
        assertEquals(ChatQuote(said.localId, fromMe = true, text = "non lo so"), bob.last(alice).replyTo)

        // An id of another conversation is not followed.
        alice.sendBody(bob, body("e qui?", """{"id":"${toCarol.localId}","mine":false,"kind":"text","text":"x"}"""))
        bob.chat.receivePending()
        assertNull(bob.chat.findQuoted(bob.last(alice)))
        assertEquals("x", bob.last(alice).replyTo!!.text)
    }

    @Test
    fun aQuoteThatCannotBeReadDoesNotLoseTheMessage() = runBlocking<Unit> {
        val (alice, bob) = trustedPair()
        val unreadable = listOf(
            "null", "7", "\"text\"", "[]", "{}", """{"id":"not a guid"}""", """{"id":7}""",
            """{"id":"00000000-0000-0000-0000-000000000000","text":"x"}""",
            """{"id":"6f1c1a52-1c5e-4d53-9d0a-3f0f5f0c8a11","text":{"runs":[]}}""",
        )
        for (reply in unreadable) {
            alice.sendBody(bob, body("resto leggibile", reply))
            bob.chat.receivePending()
            val message = bob.last(alice)
            assertEquals("resto leggibile", message.text, reply)
            assertEquals(ChatMessageKind.Text, message.kind, reply)
            assertNull(message.replyTo, reply)
        }
        assertEquals(unreadable.size, bob.messages(alice).size)
    }

    @Test
    fun anUnknownKindOrAHugeExtractIsBroughtWithinLimits() = runBlocking<Unit> {
        val (alice, bob) = trustedPair()
        alice.sendBody(bob, body("ciao", """{"id":"${UUID.randomUUID()}","mine":false,"kind":"poll","text":"${"x".repeat(20000)}","fileCount":-4,"new":1}"""))
        bob.chat.receivePending()
        val quote = bob.last(alice).replyTo!!
        assertEquals(ChatQuote.TEXT, quote.kind)
        assertEquals(ChatQuote.MAXIMUM_TEXT_LENGTH, quote.text.length)
        assertEquals(1, quote.fileCount)
        assertTrue(quote.fromMe)
    }

    @Test
    fun theLongestReplyToTheLongestMessageFits() = runBlocking<Unit> {
        val (alice, bob) = trustedPair()
        val longest = "€".repeat(ChatService.MAXIMUM_TEXT_LENGTH) // three bytes each
        val question = alice.chat.sendText("bob", "😀".repeat(ChatService.MAXIMUM_TEXT_LENGTH / 2))
        bob.chat.receivePending()
        assertEquals(ChatMessageStatus.Sent, bob.chat.sendText("alice", longest, replyTo = question.localId).status)
        alice.chat.receivePending()
        assertEquals(longest, alice.last(bob).text)
        assertEquals(question.localId, alice.chat.findQuoted(alice.last(bob))!!.localId)
    }

    @Test
    fun aQuoteSurvivesReopeningCompactionAndTheDeletionOfTheOriginal() = runBlocking<Unit> {
        val (alice, bob) = trustedPair()
        val question = alice.chat.sendText("bob", "originale")
        bob.chat.receivePending()
        bob.chat.sendText("alice", "risposta", replyTo = question.localId)
        val expected = bob.last(alice).replyTo!!

        bob.chat.store.compact()
        val copy = File(folder.root, "copy.noxchat").apply { outputStream().use(bob.chat.store::exportTo) }
        ChatStore.open(copy, ChatStore.deriveStoreKey(bob.vault.payloadKey)).use { reopened ->
            assertEquals(expected, reopened.messages("alice").last().replyTo)
        }

        bob.chat.deleteMessage(question.localId)
        assertNull(bob.chat.findQuoted(bob.last(alice)))
        assertEquals("originale", bob.last(alice).replyTo!!.text)
    }

    @Test
    fun theQuoteIsWrittenAsTheDesktopClientsExpect() {
        val original = UUID.fromString("6f1c1a52-1c5e-4d53-9d0a-3f0f5f0c8a11")
        val message = ChatMessage(
            localId = UUID.fromString("3f2504e0-4f89-11d3-9a0c-0305e82c3301"),
            text = "ok",
            sentAtUtc = Instant.parse("2026-12-25T10:15:30.123Z"),
            replyTo = ChatQuote(original, fromMe = true, kind = ChatQuote.FILE, text = "bilancio.pdf", fileCount = 2),
        )
        fun json(message: ChatMessage) = ChatService.serializeBody(ChatService.bodyFor(message)).decodeToString()
        assertEquals(
            """{"v":1,"type":"text","id":"3f2504e0-4f89-11d3-9a0c-0305e82c3301","sentAtUtc":"2026-12-25T10:15:30.123Z","text":"ok",""" +
                """"reply":{"id":"$original","mine":true,"kind":"file","text":"bilancio.pdf","fileCount":2}}""",
            json(message),
        )
        assertTrue(json(message.copy(replyTo = ChatQuote(original, text = "ciao"))).endsWith(""""reply":{"id":"$original","mine":false,"kind":"text","text":"ciao"}}"""))
    }

    @Test
    fun extractsAreOnOneLine() {
        assertEquals("", ChatQuote.extract(null))
        assertEquals("", ChatQuote.extract(" \n "))
        assertEquals("uno due tre", ChatQuote.extract("  uno \r\n\r\n due\ttre  "))
        assertEquals("ab", ChatQuote.extract("a\u0007b"))
        assertEquals("a".repeat(199), ChatQuote.extract("a".repeat(199)))
        assertEquals("a".repeat(199) + "…", ChatQuote.extract("a".repeat(201)))
    }

    @Test
    fun extractsNeverSplitACharacter() {
        val family = "👨‍👩‍👧‍👦" // one character on screen, 11 code units
        assertEquals(family.repeat(18) + "…", ChatQuote.extract(family.repeat(40)))
    }
}
