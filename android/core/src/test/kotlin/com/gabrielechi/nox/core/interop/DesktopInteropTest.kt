package com.gabrielechi.nox.core.interop

import com.gabrielechi.nox.core.account.AccountService
import com.gabrielechi.nox.core.account.IdentityChoice
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.chat.ChatMedia
import com.gabrielechi.nox.core.chat.ChatMessageKind
import com.gabrielechi.nox.core.chat.ChatMessageStatus
import com.gabrielechi.nox.core.chat.ChatQuote
import com.gabrielechi.nox.core.chat.ChatService
import com.gabrielechi.nox.core.chat.LocalOutgoingFile
import com.gabrielechi.nox.core.chat.Verification
import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.fake.openChat
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.core.vault.VaultSession
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Android and the desktop client (Windows/macOS share src/Client.Core) chatting through the real NOX server: the
 * desktop side is android/interop/DesktopPeer, a command line around Client.Core. Proves that a phone user and a PC
 * user read each other's messages, attachments and fingerprints.
 *
 * Runs only with `-Dnox.server=http://…` and `-Dnox.desktopPeer="dotnet /path/DesktopPeer.dll"`.
 */
class DesktopInteropTest {
    @get:Rule val folder = TemporaryFolder()

    private val serverUrl = System.getProperty("nox.server").orEmpty()
    private val peerCommand = System.getProperty("nox.desktopPeer").orEmpty()
    private val run = Bytes.random(4).joinToString("") { "%02x".format(it) }
    private val closing = ArrayList<AutoCloseable>()

    @Before
    fun setUp() {
        assumeTrue("no -Dnox.server / -Dnox.desktopPeer: interop with the desktop client skipped", serverUrl.isNotBlank() && peerCommand.isNotBlank())
        Texts.apply(Texts.ENGLISH)
    }

    @After
    fun tearDown() = closing.forEach { it.close() }

    /** The desktop user: each call is one run of DesktopPeer, which prints one JSON line. */
    private inner class Desktop(role: String) {
        val name = "desktop-$role-$run"
        private val directory = folder.newFolder(name)

        fun call(command: String, vararg arguments: String): JsonObject {
            val process = ProcessBuilder(peerCommand.split(' ') + listOf(command, serverUrl, name, directory.absolutePath) + arguments)
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start()
            val output = process.inputStream.bufferedReader().readText()
            assertTrue(process.waitFor(120, TimeUnit.SECONDS), "DesktopPeer $command timed out")
            assertEquals(0, process.exitValue(), "DesktopPeer $command failed: $output")
            return Json.parseToJsonElement(output.trim().lines().last()).jsonObject
        }
    }

    private inner class Phone(role: String) {
        val name = "android-$role-$run"
        private val password = "Interop-Pass-42!"
        val api = ApiClient()
        lateinit var vault: VaultSession
        lateinit var chat: ChatService
        val directory: File = folder.newFolder(name)

        suspend fun join(): Phone {
            val account = AccountService(api)
            // The app's first run: connection check and username check without a sign-in, then registration.
            account.connect(serverUrl)
            assertFalse(account.usernameExists(name))
            account.register(serverUrl, name, password)
            vault = account.signIn(serverUrl, name, password) { IdentityChoice.Cancel }.vault
            chat = openChat(api, vault, directory, serverUrl, name)
            closing += AutoCloseable { chat.store.close() }
            return this
        }
    }

    private fun JsonObject.text(name: String) = this[name]!!.jsonPrimitive.content

    /** Command line arguments go through the platform encoding: text travels as Base64 of its UTF-8 bytes. */
    private fun b64(text: String) = "b64:" + java.util.Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    private fun sha256(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02X".format(it) }

    @Test
    fun phoneWritesFirstAndTheDesktopAnswers() = runBlocking<Unit> {
        val desktop = Desktop("pc")
        val desktopFingerprint = desktop.call("register").text("fingerprint")
        val phone = Phone("phone").join()

        // The same fingerprint on both platforms: this is what two people compare aloud.
        val check = phone.chat.checkRecipient(desktop.name)
        assertEquals(desktopFingerprint, check.fingerprint)
        phone.chat.startChat(check)

        val text = "Ciao dal telefono 👋 — “virgolette” \\ e\nuna seconda riga"
        assertEquals(ChatMessageStatus.Sent, phone.chat.sendText(desktop.name, text).status)

        val inbox = desktop.call("receive", phone.name)
        assertEquals(1, inbox["received"]!!.jsonPrimitive.int)
        assertTrue(inbox["awaitsVerification"]!!.jsonPrimitive.boolean, "a first contact waits for the fingerprint check")
        assertEquals(text, inbox["messages"]!!.jsonArray.single().jsonObject.text("text"))

        desktop.call("accept", phone.name)
        assertEquals("Sent", desktop.call("send-text", phone.name, b64("Risposta dal PC ✓")).text("status"))
        assertEquals(1, phone.chat.receivePending())
        assertEquals("Risposta dal PC ✓", phone.chat.store.messages(desktop.name).last().text)
    }

    @Test
    fun desktopWritesFirstAndThePhoneAnswers() = runBlocking<Unit> {
        val desktop = Desktop("pc")
        desktop.call("register")
        val phone = Phone("phone").join()

        val phoneFingerprint = desktop.call("trust", phone.name).text("fingerprint")
        desktop.call("send-text", phone.name, b64("Prima il PC 🖥️"))

        assertEquals(1, phone.chat.receivePending())
        assertEquals("Prima il PC 🖥️", phone.chat.store.messages(desktop.name).single().text)
        assertTrue(phone.chat.store.find(desktop.name)!!.awaitsVerification)
        val verification = phone.chat.verification(desktop.name)
        assertTrue(verification is Verification.FirstContact)
        phone.chat.acceptUnverifiedIdentity(desktop.name)
        assertEquals(ChatMessageStatus.Sent, phone.chat.sendText(desktop.name, "Ricevuto dal telefono").status)

        val inbox = desktop.call("receive", phone.name)
        assertEquals("Ricevuto dal telefono", inbox["messages"]!!.jsonArray.last().jsonObject.text("text"))
        // The desktop's fingerprint of the phone is the one the phone shows in its own settings.
        assertEquals(phoneFingerprint, com.gabrielechi.nox.core.vault.IdentityKeys.fingerprint(phone.name, phone.vault.vault))
    }

    /** A quote names the same message on both sides, whoever wrote it. */
    @Test
    fun repliesFindTheirOriginalOnPhoneAndDesktop() = runBlocking<Unit> {
        val desktop = Desktop("pc")
        desktop.call("register")
        val phone = Phone("phone").join()
        phone.chat.startChat(phone.chat.checkRecipient(desktop.name))
        val question = phone.chat.sendText(desktop.name, "Prima riga\n\tseconda riga 👨‍👩‍👧")
        val asked = desktop.call("receive", phone.name)["messages"]!!.jsonArray.single().jsonObject
        assertEquals(question.localId.toString(), asked.text("localId"))

        // Desktop → phone.
        desktop.call("accept", phone.name)
        val sent = desktop.call("send-text", phone.name, b64("Sì ✓"), question.localId.toString())
        assertFalse(sent["replyTo"]!!.jsonObject["fromMe"]!!.jsonPrimitive.boolean)
        phone.chat.receivePending()
        val answer = phone.chat.store.messages(desktop.name).last()
        assertEquals(ChatQuote(question.localId, fromMe = true, text = "Prima riga seconda riga 👨‍👩‍👧"), answer.replyTo)
        assertEquals(question.localId, phone.chat.findQuoted(answer)?.localId)

        // Phone → desktop: an answer to the answer, then a file that answers the first message.
        phone.chat.sendText(desktop.name, "Bene", answer.localId)
        val note = File(folder.root, "nota.txt").apply { writeText("nota") }
        phone.chat.sendFiles(desktop.name, listOf(LocalOutgoingFile(note)), question.localId)
        val inbox = desktop.call("receive", phone.name)["messages"]!!.jsonArray.map { it.jsonObject }
        val quotes = inbox.takeLast(2).map { it["replyTo"]!!.jsonObject }
        assertEquals(listOf(answer.localId.toString(), question.localId.toString()), quotes.map { it.text("messageId") })
        assertEquals(listOf(true, false), quotes.map { it["fromMe"]!!.jsonPrimitive.boolean })
        assertEquals(listOf("Sì ✓", "Prima riga seconda riga 👨‍👩‍👧"), quotes.map { it.text("text") })
    }

    /** The files each side keeps in its own encrypted folder are those the other one sent. */
    @Test
    fun photosAndVideosAreKeptByPhoneAndDesktop() = runBlocking<Unit> {
        val desktop = Desktop("pc")
        desktop.call("register")
        val phone = Phone("phone").join()
        phone.chat.startChat(phone.chat.checkRecipient(desktop.name))
        val photo = File(folder.root, "mare.jpg").apply { writeBytes(Bytes.random(2 * 1024 * 1024 + 99)) }
        phone.chat.sendFiles(desktop.name, listOf(LocalOutgoingFile(photo)))
        val received = desktop.call("receive", phone.name)["messages"]!!.jsonArray.single().jsonObject
        assertEquals(sha256(photo), desktop.call("keep", received.text("localId"))["files"]!!.jsonArray.single().jsonObject.text("sha256"))

        desktop.call("accept", phone.name)
        val video = File(folder.root, "onde.mp4").apply { writeBytes(Bytes.random(3 * 1024 * 1024)) }
        desktop.call("send-file", phone.name, video.absolutePath, received.text("localId"))
        phone.chat.autoDownloadMedia = true
        phone.chat.receivePending()
        phone.chat.downloadPendingMedia()
        val incoming = phone.chat.store.messages(desktop.name).last()
        assertEquals(ChatMessageStatus.Downloaded, incoming.status)
        assertEquals(ChatQuote.create(incoming.replyTo!!.messageId, fromMe = true, ChatQuote.FILE, "mare.jpg", 1), incoming.replyTo)
        assertContentEquals(video.readBytes(), phone.chat.media.read(ChatMedia.filesOf(incoming).single()))
    }

    @Test
    fun attachmentsTravelBetweenPhoneAndDesktop() = runBlocking<Unit> {
        val desktop = Desktop("pc")
        desktop.call("register")
        val phone = Phone("phone").join()
        phone.chat.startChat(phone.chat.checkRecipient(desktop.name))

        // Phone → desktop: two files in one message.
        val photo = File(folder.root, "foto vacanze.jpg").apply { writeBytes(Bytes.random(2 * 1024 * 1024 + 4321)) }
        val note = File(folder.root, "nota.txt").apply { writeText("seconda") }
        assertEquals(ChatMessageStatus.Sent, phone.chat.sendFiles(desktop.name, listOf(LocalOutgoingFile(photo), LocalOutgoingFile(note))).status)
        val message = desktop.call("receive", phone.name)["messages"]!!.jsonArray.single().jsonObject
        assertEquals("File", message.text("kind"))
        assertEquals("foto vacanze.jpg", message.text("fileName"))
        assertEquals(2, message["fileCount"]!!.jsonPrimitive.int)
        val saved = desktop.call("download", message.text("localId"), folder.newFolder("pc-downloads").absolutePath)["files"]!!.jsonArray
        assertEquals(listOf(sha256(photo), sha256(note)), saved.map { it.jsonObject.text("sha256") })

        // Desktop → phone.
        desktop.call("accept", phone.name)
        val report = File(folder.root, "report.pdf").apply { writeBytes(Bytes.random(700_000)) }
        desktop.call("send-file", phone.name, report.absolutePath)
        assertEquals(1, phone.chat.receivePending())
        val incoming = phone.chat.store.messages(desktop.name).last()
        assertEquals(ChatMessageKind.File, incoming.kind)
        val files = phone.chat.downloadAttachment(incoming.localId)
        assertEquals(sha256(report), sha256(File(files.single())))
    }
}
