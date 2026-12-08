package com.gabrielechi.nox.core.interop

import com.gabrielechi.nox.core.account.AccountService
import com.gabrielechi.nox.core.account.IdentityChoice
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.chat.ChatMessageKind
import com.gabrielechi.nox.core.chat.ChatMessageStatus
import com.gabrielechi.nox.core.chat.ChatService
import com.gabrielechi.nox.core.chat.ChatStore
import com.gabrielechi.nox.core.chat.DirectoryAttachmentStorage
import com.gabrielechi.nox.core.chat.LocalOutgoingFile
import com.gabrielechi.nox.core.chat.RealtimeClient
import com.gabrielechi.nox.core.chat.RealtimeSignal
import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.core.vault.PreKeyManager
import com.gabrielechi.nox.core.vault.VaultSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Android protocol layer against the real NOX server (ASP.NET Core, the one in src/Server), not the in-memory
 * fake: registration, sign-in, PQXDH messages both ways, encrypted attachments and the SignalR hub.
 *
 * Runs only when a server is given: `./gradlew :core:test -Dnox.server=http://127.0.0.1:5080` (the Android
 * workflow starts one). Every run uses new usernames, so the same server can be used again.
 */
class RealServerInteropTest {
    @get:Rule val folder = TemporaryFolder()

    private val serverUrl = System.getProperty("nox.server").orEmpty()
    private val run = Bytes.random(4).joinToString("") { "%02x".format(it) }
    private val clients = ArrayList<Client>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before
    fun setUp() {
        assumeTrue("no -Dnox.server: interop with the real server skipped", serverUrl.isNotBlank())
        Texts.apply(Texts.ENGLISH)
    }

    @After
    fun tearDown() {
        clients.forEach { it.close() }
        scope.cancel()
    }

    private inner class Client(role: String) : AutoCloseable {
        val name = "android-$role-$run"
        val password = "Interop-Pass-42!"
        val api = ApiClient()
        val account = AccountService(api)
        lateinit var vault: VaultSession
        lateinit var chat: ChatService
        val directory: File = folder.newFolder(name)

        suspend fun join(): Client {
            // The app's first run: connection check and username check without a sign-in, then registration.
            account.connect(serverUrl)
            assertFalse(account.usernameExists(name))
            account.register(serverUrl, name, password)
            vault = account.signIn(serverUrl, name, password) { IdentityChoice.Cancel }.vault
            val storeKey = ChatStore.deriveStoreKey(vault.payloadKey)
            val store = ChatStore.open(ChatStore.defaultFile(directory, serverUrl, name), storeKey)
            Bytes.wipe(storeKey)
            chat = ChatService(api, vault, store, PreKeyManager(), DirectoryAttachmentStorage(File(directory, "downloads"), File(directory, "work")))
            return this
        }

        override fun close() {
            if (::chat.isInitialized) chat.store.close()
        }
    }

    private suspend fun pair(): Pair<Client, Client> {
        val alice = Client("alice").also { clients += it }.join()
        val bob = Client("bob").also { clients += it }.join()
        return alice to bob
    }

    @Test
    fun messagesTravelBothWaysThroughTheRealServer() = runBlocking<Unit> {
        val (alice, bob) = pair()
        assertTrue(alice.chat.startChat(alice.chat.checkRecipient(bob.name)).verified)

        val text = "Ciao dal telefono 👋 — “ML-KEM-768” \\ e\nuna nuova riga"
        assertEquals(ChatMessageStatus.Sent, alice.chat.sendText(bob.name, text).status)
        assertEquals(1, bob.chat.receivePending())
        assertEquals(text, bob.chat.store.messages(alice.name).single().text)

        bob.chat.acceptUnverifiedIdentity(alice.name)
        assertEquals(ChatMessageStatus.Sent, bob.chat.sendText(alice.name, "Ricevuto").status)
        assertEquals(1, alice.chat.receivePending())
        assertEquals("Ricevuto", alice.chat.store.messages(bob.name).last().text)
        assertEquals(0, bob.chat.receivePending(), "nothing is delivered twice")
    }

    @Test
    fun attachmentsAreUploadedDownloadedAndVerified() = runBlocking<Unit> {
        val (alice, bob) = pair()
        alice.chat.startChat(alice.chat.checkRecipient(bob.name))
        val photo = File(folder.root, "foto.jpg").apply { writeBytes(Bytes.random(3 * 1024 * 1024 + 777)) }
        val note = File(folder.root, "nota.txt").apply { writeText("seconda") }
        val sent = alice.chat.sendFiles(bob.name, listOf(LocalOutgoingFile(photo), LocalOutgoingFile(note)))
        assertEquals(ChatMessageStatus.Sent, sent.status)

        assertEquals(1, bob.chat.receivePending())
        val message = bob.chat.store.messages(alice.name).single()
        assertEquals(ChatMessageKind.File, message.kind)
        val saved = bob.chat.downloadAttachment(message.localId)
        assertTrue(File(saved[0]).readBytes().contentEquals(photo.readBytes()))
        assertEquals("seconda", File(saved[1]).readText())
    }

    @Test
    fun theHubSignalsANewMessage() = runBlocking<Unit> {
        val (alice, bob) = pair()
        val realtime = RealtimeClient(bob.api, scope)
        val signal = scope.async(start = CoroutineStart.UNDISPATCHED) { realtime.signals.first { it is RealtimeSignal.MessageReceived } }
        realtime.start()
        withTimeout(20_000) { realtime.connected.first { it } }

        alice.chat.startChat(alice.chat.checkRecipient(bob.name))
        alice.chat.sendText(bob.name, "in tempo reale")
        withTimeout(20_000) { signal.await() }
        assertEquals(1, bob.chat.receivePending())
        realtime.stop()
    }
}
