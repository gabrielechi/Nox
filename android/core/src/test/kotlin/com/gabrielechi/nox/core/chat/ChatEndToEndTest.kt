package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.NoxException
import com.gabrielechi.nox.core.account.AccountService
import com.gabrielechi.nox.core.account.IdentityChoice
import com.gabrielechi.nox.core.account.IdentityMismatch
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.fake.FakeNoxServer
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.core.vault.IdentityKeys
import com.gabrielechi.nox.core.vault.PreKeyManager
import com.gabrielechi.nox.core.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Two real clients (keys, vaults, archives) talking through an in-memory NOX server. */
class ChatEndToEndTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var server: FakeNoxServer
    private val clients = ArrayList<Client>()

    @Before
    fun setUp() {
        Texts.apply(Texts.ENGLISH)
        server = FakeNoxServer()
    }

    @After
    fun tearDown() {
        clients.forEach { it.close() }
        server.close()
    }

    private inner class Client(val name: String, val password: String = "Correct-Horse-42!") : AutoCloseable {
        val api = ApiClient()
        val account = AccountService(api)
        lateinit var vault: VaultSession
        lateinit var chat: ChatService
        val directory: File = folder.newFolder("$name-${clients.size}")
        val downloads = File(directory, "downloads")

        /** As the app's first run does: connection check and username check (both before signing in), then registration. */
        suspend fun register() {
            account.connect(server.url)
            assertFalse(account.usernameExists(name), "$name is new")
            account.register(server.url, name, password)
            assertTrue(account.usernameExists(name))
        }

        suspend fun signIn(choice: IdentityChoice = IdentityChoice.Cancel): Client {
            api.configureServer(server.url)
            val signedIn = account.signIn(server.url, name, password) { choice }
            vault = signedIn.vault
            openChat()
            return this
        }

        fun openChat() {
            val storeKey = ChatStore.deriveStoreKey(vault.payloadKey)
            val store = ChatStore.open(ChatStore.defaultFile(directory, server.url, name), storeKey)
            Bytes.wipe(storeKey)
            chat = ChatService(api, vault, store, PreKeyManager(), DirectoryAttachmentStorage(downloads, File(directory, "work")))
        }

        suspend fun startVerifiedChat(other: String): ChatConversation {
            val check = chat.checkRecipient(other)
            return chat.startChat(check)
        }

        override fun close() {
            if (::chat.isInitialized) chat.store.close()
        }
    }

    private fun client(name: String) = Client(name).also { clients += it }

    private suspend fun pair(): Pair<Client, Client> {
        val alice = client("alice").apply { register() }.signIn()
        val bob = client("bob").apply { register() }.signIn()
        return alice to bob
    }

    @Test
    fun registrationAndSignInPublishEveryKey() = runBlocking<Unit> {
        val (alice, _) = pair()
        assertEquals(PreKeyManager.TARGET, server.availableOneTimePreKeys("alice"))
        assertEquals(PreKeyManager.TARGET, server.availableKemPreKeys("alice"))
        assertTrue(alice.vault.vault.oneTimePreKeys.size >= PreKeyManager.TARGET)
        assertNotNull(alice.vault.vault.kemLastResortPreKey)
        // A second sign-in finds everything in place and changes nothing on the server.
        val again = client("alice").signIn()
        assertEquals(PreKeyManager.TARGET, server.availableOneTimePreKeys("alice"))
        assertEquals(alice.vault.vault.signedPreKey!!.keyId, again.vault.vault.signedPreKey!!.keyId)
    }

    @Test
    fun wrongPasswordIsRefused() = runBlocking<Unit> {
        client("carol").register()
        val error = assertFailsWith<NoxException> {
            AccountService(ApiClient()).signIn(server.url, "carol", "Wrong-password-1!") { IdentityChoice.Cancel }
        }
        assertEquals("IncorrectUsernameOrPasswordAfterFive", error.key)
    }

    @Test
    fun firstMessageReachesAnUnverifiedConversationUntilTheFingerprintIsCompared() = runBlocking<Unit> {
        val (alice, bob) = pair()
        val conversation = alice.startVerifiedChat("bob")
        assertTrue(conversation.verified)

        val text = "Ciao Bob 👋 — “quotes” \\ and\nnew line"
        val sent = alice.chat.sendText("bob", text)
        assertEquals(ChatMessageStatus.Sent, sent.status)
        assertNotNull(sent.serverId)

        val kemBefore = bob.vault.vault.kemOneTimePreKeys.size
        assertEquals(1, bob.chat.receivePending())
        assertEquals(0, server.pendingCount("bob"))
        assertEquals(kemBefore - 1, bob.vault.vault.kemOneTimePreKeys.size, "the one-time ML-KEM key is consumed")

        val received = bob.chat.store.messages("alice").single()
        assertEquals(text, received.text)
        assertEquals(sent.localId, received.localId)
        assertEquals(ChatMessageStatus.Received, received.status)
        val bobView = bob.chat.store.find("alice")!!
        assertFalse(bobView.verified)
        assertNotNull(bobView.unverifiedIdentity)
        assertTrue(bobView.awaitsVerification)

        // Replying needs the fingerprint check first.
        val refused = bob.chat.sendText("alice", "Hi")
        assertEquals(ChatMessageStatus.Failed, refused.status)
        assertEquals("CheckAndVerifyTheRecipientFirst", refused.noticeKey)

        val verification = bob.chat.verification("alice")
        assertTrue(verification is Verification.FirstContact)
        assertEquals(IdentityKeys.fingerprint("alice", alice.vault.vault), verification.fingerprint)
        bob.chat.acceptUnverifiedIdentity("alice")
        assertTrue(bob.chat.store.find("alice")!!.verified)

        val retried = bob.chat.retry(refused.localId)!!
        assertEquals(ChatMessageStatus.Sent, retried.status)
        assertEquals(1, alice.chat.receivePending())
        assertEquals("Hi", alice.chat.store.messages("bob").last().text)
        assertTrue(alice.chat.store.find("bob")!!.verified)
    }

    @Test
    fun attachmentsTravelEncryptedAndAreVerifiedBeforeSaving() = runBlocking<Unit> {
        val (alice, bob) = pair()
        alice.startVerifiedChat("bob")
        bob.startVerifiedChat("alice")

        val original = File(folder.root, "holiday photo.bin").apply { writeBytes(Bytes.random(2 * 1024 * 1024 + 12345)) }
        val second = File(folder.root, "notes.txt").apply { writeText("Second file") }
        val sent = alice.chat.sendFiles("bob", listOf(LocalOutgoingFile(original), LocalOutgoingFile(second)))
        assertEquals(ChatMessageStatus.Sent, sent.status)
        assertEquals(2, sent.attachment!!.fileCount)

        assertEquals(1, bob.chat.receivePending())
        val message = bob.chat.store.messages("alice").single()
        assertEquals(ChatMessageKind.File, message.kind)
        assertEquals("holiday photo.bin", message.attachment!!.fileName)
        assertEquals(original.length() + second.length(), message.attachment.size)

        val saved = bob.chat.downloadAttachment(message.localId)
        assertEquals(2, saved.size)
        assertTrue(File(saved[0]).readBytes().contentEquals(original.readBytes()))
        assertEquals("Second file", File(saved[1]).readText())
        val downloaded = bob.chat.store.findMessage(message.localId)!!
        assertEquals(ChatMessageStatus.Downloaded, downloaded.status)
        assertEquals(saved[0], downloaded.attachment!!.localPath)
        assertNull(bob.chat.progress(message.localId))

        // A second download of the same name does not overwrite the first file.
        val again = alice.chat.sendFiles("bob", listOf(LocalOutgoingFile(second)))
        bob.chat.receivePending()
        val copy = bob.chat.downloadAttachment(again.localId)
        assertEquals("notes (1).txt", File(copy.single()).name)
    }

    @Test
    fun alteredAttachmentIsDiscardedAndReported() = runBlocking<Unit> {
        val (alice, bob) = pair()
        alice.startVerifiedChat("bob")
        val file = File(folder.root, "contract.pdf").apply { writeBytes(Bytes.random(300_000)) }
        val sent = alice.chat.sendFiles("bob", listOf(LocalOutgoingFile(file)))
        bob.chat.receivePending()
        server.corruptTransfer(sent.attachment!!.transferId)

        val error = assertFailsWith<NoxException> { bob.chat.downloadAttachment(sent.localId) }
        assertEquals("TamperedFileDiscardedLocallyAndDeleted", error.key)
        assertFalse(server.hasTransfer(sent.attachment.transferId), "the transfer is reported and deleted")
        assertTrue(bob.downloads.listFiles().orEmpty().isEmpty(), "nothing reaches the downloads")
    }

    @Test
    fun aRepeatedDeliveryAfterACrashIsNotShownTwice() = runBlocking<Unit> {
        val (alice, bob) = pair()
        alice.startVerifiedChat("bob")
        alice.chat.sendText("bob", "once")
        server.failNextAck = true
        assertFailsWith<Exception> { bob.chat.receivePending() }
        assertEquals(1, server.pendingCount("bob"))

        assertEquals(0, bob.chat.receivePending())
        assertEquals(0, server.pendingCount("bob"))
        assertEquals(1, bob.chat.store.messages("alice").size)
    }

    @Test
    fun changedKeysHoldMessagesUntilAccepted() = runBlocking<Unit> {
        val (alice, bob) = pair()
        alice.startVerifiedChat("bob")
        bob.startVerifiedChat("alice")
        alice.chat.sendText("bob", "before")
        bob.chat.receivePending()

        // Bob replaces his identity (e.g. lost device): his new keys are not the trusted ones.
        bob.chat.store.close()
        val newBob = client("bob").signIn()
        newBob.account.recoverIdentity(newBob.vault, newBob.password, createNew = true)
        newBob.openChat()

        val blockedSend = alice.chat.sendText("bob", "are you still you?")
        assertEquals(ChatMessageStatus.Failed, blockedSend.status)
        assertEquals("ChatIdentityChanged", blockedSend.noticeKey)
        assertNotNull(alice.chat.store.find("bob")!!.pendingIdentity)

        // A message from the new identity is held, not shown.
        newBob.startVerifiedChat("alice")
        newBob.chat.sendText("alice", "new phone")
        alice.chat.receivePending()
        val held = alice.chat.store.messages("bob").last()
        assertEquals(ChatMessageStatus.Blocked, held.status)
        assertFalse(held.isVisible)

        val verification = alice.chat.verification("bob")
        assertTrue(verification is Verification.PendingIdentity)
        alice.chat.acceptPendingIdentity("bob")
        assertEquals(ChatMessageStatus.Received, alice.chat.store.findMessage(held.localId)!!.status)
        assertEquals(ChatMessageStatus.Sent, alice.chat.retry(blockedSend.localId)!!.status)
    }

    @Test
    fun ownIdentityMismatchAsksAndCanBeRestoredFromTheVault() = runBlocking<Unit> {
        val alice = client("alice").apply { register() }.signIn()
        val vaultFingerprint = AccountService.mismatch(alice.vault.session, alice.vault.vault).vaultFingerprint
        // Someone replaces the published keys on the server.
        server.replacePublishedKeys("alice", Bytes.random(32), Bytes.random(32))

        var asked: IdentityMismatch? = null
        val cancelled = assertFailsWith<NoxException> {
            AccountService(ApiClient()).signIn(server.url, "alice", alice.password) { asked = it; IdentityChoice.Cancel }
        }
        assertEquals("SignInCancelledCryptographicIdentityNot", cancelled.key)
        assertEquals(vaultFingerprint, asked!!.vaultFingerprint)
        assertTrue(asked!!.serverFingerprint != asked!!.vaultFingerprint)

        val restored = AccountService(ApiClient()).signIn(server.url, "alice", alice.password) { IdentityChoice.RestoreFromVault }
        assertEquals(IdentityChoice.RestoreFromVault, restored.recovery)
        assertTrue(restored.vault.vault.x25519IdentityPublicKey.contentEquals(alice.vault.vault.x25519IdentityPublicKey))
        restored.vault.close()

        // Now the server publishes the vault identity again: no question at the next sign-in.
        AccountService(ApiClient()).signIn(server.url, "alice", alice.password) { error("no mismatch expected") }.vault.close()
    }

    @Test
    fun theArchiveSurvivesARestart() = runBlocking<Unit> {
        val (alice, bob) = pair()
        alice.startVerifiedChat("bob")
        repeat(3) { alice.chat.sendText("bob", "message $it") }
        bob.chat.receivePending()
        bob.chat.store.close()
        bob.openChat()
        assertEquals(listOf("message 0", "message 1", "message 2"), bob.chat.store.messages("alice").map { it.text })
    }

    @Test
    fun vaultSavesFromTwoDevicesAreMerged() = runBlocking<Unit> {
        val alice = client("alice").apply { register() }.signIn()
        val tablet = client("alice").signIn()
        val bob = client("bob").apply { register() }.signIn()
        bob.startVerifiedChat("alice")
        tablet.startVerifiedChat("bob")          // the tablet trusts bob and saves
        bob.chat.sendText("alice", "to both")
        alice.chat.receivePending()               // the phone consumes keys and saves over a newer version
        assertEquals(1, alice.chat.store.messages("bob").size)
        // The phone's save met the tablet's newer vault: merged, so the contact trusted on the tablet is here too.
        assertNotNull(alice.vault.vault.findContact("bob"))
        assertEquals(alice.vault.version, server.vaultVersion("alice"))
        tablet.vault.save()
        assertEquals(tablet.vault.version, server.vaultVersion("alice"))
        assertNotNull(tablet.vault.vault.findContact("bob"))
    }
}
