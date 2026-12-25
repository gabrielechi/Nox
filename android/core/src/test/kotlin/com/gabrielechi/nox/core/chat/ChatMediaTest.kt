package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.NoxException
import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.crypto.CryptoFailure
import com.gabrielechi.nox.core.crypto.Zktf
import com.gabrielechi.nox.core.crypto.ZktfReader
import com.gabrielechi.nox.core.fake.FakeNoxServer
import com.gabrielechi.nox.core.fake.TestUser
import com.gabrielechi.nox.core.i18n.Texts
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Photos and videos of the chat: NOX's encrypted media folder, the automatic download, the viewer's gallery. */
class ChatMediaTest {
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

    private suspend fun user(name: String) = TestUser.register(server.url, name, folder.newFolder(name)).also { users += it }

    private suspend fun pair(verified: Boolean = true): Pair<TestUser, TestUser> {
        val alice = user("alice")
        val bob = user("bob")
        alice.trust(bob)
        if (verified) bob.trust(alice)
        return alice to bob
    }

    private fun file(name: String, size: Int = 3000): File = File(folder.newFolder(), name).apply { writeBytes(Bytes.random(size)) }

    /** Sent by [from] and received by [to], not downloaded yet. */
    private suspend fun send(from: TestUser, to: TestUser, vararg files: File): ChatMessage {
        from.chat.sendFiles(to.name, files.map(::LocalOutgoingFile))
        to.chat.receivePending()
        return to.last(from)
    }

    private fun storedFiles(user: TestUser): List<File> = user.mediaDirectory.walk().filter { it.isFile }.toList()

    private fun gallery(user: TestUser, other: TestUser) = ChatMedia.gallery(user.messages(other), user.chat.media)

    @Test
    fun aPhotoIsKeptEncryptedInTheFolderOfItsConversation() = runBlocking<Unit> {
        val (alice, bob) = pair()
        val photo = file("vacanze.jpg", 2_500_000) // three chunks
        val content = photo.readBytes()
        val id = send(alice, bob, photo).localId
        bob.chat.downloadMedia(id)

        val message = bob.last(alice)
        assertEquals(ChatMessageStatus.Downloaded, message.status)
        assertNull(message.attachment!!.localPath)
        assertTrue(message.attachment.isOnDevice)
        val kept = message.attachment.media!!.single()
        assertEquals("vacanze.jpg", kept.fileName)
        assertEquals(photo.length(), kept.size)

        val stored = storedFiles(bob).single()
        assertEquals(bob.chat.media.folderName("alice"), stored.parentFile.name)
        val path = stored.relativeTo(bob.mediaDirectory).path
        assertFalse("alice" in path || "vacanze" in path, path)
        assertFalse(contains(stored.readBytes(), content.copyOfRange(1000, 1064)), "clear text on the disk")
        assertFalse(File(bob.directory, "downloads").exists(), "nothing goes to the downloads")
        assertContentEquals(content, bob.chat.media.read(kept))
        assertEquals(1, bob.chat.media.usage().files)
        assertEquals(stored.length(), bob.chat.media.usage().bytes)
        assertNull(bob.chat.progress(id))
        assertTrue(bob.chat.downloading.value.isEmpty())
        // The one-time keys are used up: the server has nothing left to give.
        assertFailsWith<NoxException> { bob.chat.downloadMedia(id) }
    }

    private fun contains(bytes: ByteArray, part: ByteArray): Boolean =
        (0..bytes.size - part.size).any { start -> part.indices.all { bytes[start + it] == part[it] } }

    @Test
    fun theArchiveFindsTheFilesAgainAfterARestart() = runBlocking<Unit> {
        val (alice, bob) = pair()
        val photo = file("a.png", 5000)
        val video = file("b.mp4", 70_000)
        bob.chat.downloadMedia(send(alice, bob, photo, video).localId)
        bob.chat.store.compact()
        bob.close()
        users -= bob

        val again = TestUser.signIn(server.url, "bob", bob.directory).also { users += it }
        val items = gallery(again, alice)
        assertEquals(listOf("a.png", "b.mp4"), items.map { it.file.fileName })
        assertEquals(listOf(ChatMedia.IMAGE, ChatMedia.VIDEO), items.map { it.kind })
        assertContentEquals(photo.readBytes(), again.chat.media.read(items[0].file))
        assertContentEquals(video.readBytes(), again.chat.media.read(items[1].file))
        assertTrue(items[0].details.startsWith("alice · Oggi, ") && items[0].details.endsWith(" · 4,9 KB"), items[0].details)
    }

    @Test
    fun automaticDownloadTakesOnlyPhotosAndVideosAndOnlyWhenOn() = runBlocking<Unit> {
        val (alice, bob) = pair()
        for (name in listOf("uno.jpg", "contratto.pdf", "due.mov")) send(alice, bob, file(name))
        bob.chat.downloadPendingMedia()
        assertTrue(bob.messages(alice).all { it.status == ChatMessageStatus.Received })

        bob.chat.autoDownloadMedia = true
        bob.chat.downloadPendingMedia()
        assertEquals(
            listOf(ChatMessageStatus.Downloaded, ChatMessageStatus.Received, ChatMessageStatus.Downloaded),
            bob.messages(alice).map { it.status },
        )
        assertEquals(2, storedFiles(bob).size)
    }

    @Test
    fun filesOfSomeoneNotVerifiedWaitForTheFingerprintCheck() = runBlocking<Unit> {
        val (alice, bob) = pair(verified = false)
        bob.chat.autoDownloadMedia = true
        send(alice, bob, file("sconosciuto.jpg"))
        bob.chat.downloadPendingMedia()
        assertEquals(ChatMessageStatus.Received, bob.last(alice).status)
        assertTrue(storedFiles(bob).isEmpty())

        // Accepting the identity announces it: the session answers by looking for what waited.
        val announced = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { bob.chat.events.first { it is ChatEvent.IdentityChanged } }
        bob.chat.acceptUnverifiedIdentity("alice")
        announced.await()
        bob.chat.downloadPendingMedia()
        assertEquals(ChatMessageStatus.Downloaded, bob.last(alice).status)
    }

    @Test
    fun aDownloadThatKeepsFailingIsNotRepeatedForever() = runBlocking<Unit> {
        val (alice, bob) = pair()
        val message = send(alice, bob, file("foto.jpg"))
        // The media folder cannot be created: a file has its name.
        val blocked = bob.mediaDirectory.apply { parentFile.mkdirs(); writeText("not a folder") }
        bob.chat.autoDownloadMedia = true
        repeat(5) { bob.chat.downloadPendingMedia() }
        assertEquals(ChatMessageStatus.Received, bob.last(alice).status)
        assertTrue(server.hasTransfer(message.attachment!!.transferId))

        // A tap still tries, and tells why it fails.
        assertFailsWith<IOException> { bob.chat.downloadMedia(message.localId) }
        blocked.delete()
        bob.chat.downloadPendingMedia()
        assertEquals(ChatMessageStatus.Received, bob.last(alice).status, "no fourth attempt")
        bob.chat.downloadMedia(message.localId)
        assertEquals(ChatMessageStatus.Downloaded, bob.last(alice).status)
    }

    @Test
    fun forgettingAConversationOrAMessageDeletesWhatNoxKeptButNotTheUsersFiles() = runBlocking<Unit> {
        val (alice, bob) = pair()
        val mine = file("mia.jpg")
        bob.chat.sendFiles("alice", listOf(LocalOutgoingFile(mine)))
        bob.chat.downloadMedia(send(alice, bob, file("sua.jpg")).localId)
        assertEquals(listOf("mia.jpg", "sua.jpg"), gallery(bob, alice).map { it.file.fileName })

        bob.chat.clearConversation("alice")
        assertTrue(storedFiles(bob).isEmpty())
        assertFalse(File(bob.mediaDirectory, bob.chat.media.folderName("alice")).exists())
        assertTrue(mine.exists())

        bob.chat.downloadMedia(send(alice, bob, file("prima.jpg")).localId)
        val second = send(alice, bob, file("seconda.jpg"))
        bob.chat.downloadMedia(second.localId)
        bob.chat.deleteMessage(second.localId)
        assertEquals(listOf("prima.jpg"), gallery(bob, alice).map { it.file.fileName })
        assertEquals(1, storedFiles(bob).size)

        bob.chat.deleteConversation("alice")
        assertNull(bob.chat.store.find("alice"))
        assertTrue(storedFiles(bob).isEmpty())
    }

    @Test
    fun aConversationClearedDuringTheDownloadLeavesNoFile() = runBlocking<Unit> {
        val (alice, bob) = pair()
        val message = send(alice, bob, file("lenta.jpg", 3_000_000))
        val download = async(Dispatchers.IO) { bob.chat.downloadMedia(message.localId) }
        bob.chat.downloading.first { message.localId in it }
        assertFailsWith<NoxException> { bob.chat.downloadMedia(message.localId) }
        bob.chat.clearConversation("alice")
        download.await()
        assertTrue(storedFiles(bob).isEmpty())
        assertTrue(bob.messages(alice).isEmpty())
    }

    @Test
    fun aFileChangedOnTheServerIsRefusedAndLeavesNothing() = runBlocking<Unit> {
        val (alice, bob) = pair()
        val message = send(alice, bob, file("foto.jpg", 50_000))
        server.corruptTransfer(message.attachment!!.transferId)
        val refused = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { bob.chat.events.first { it is ChatEvent.TamperedMediaRefused } }
        bob.chat.autoDownloadMedia = true
        bob.chat.downloadPendingMedia()
        assertEquals(message.localId, (refused.await() as ChatEvent.TamperedMediaRefused).message.localId)
        assertNull(bob.last(alice).attachment!!.media)
        assertTrue(storedFiles(bob).isEmpty())
        assertFalse(server.hasTransfer(message.attachment.transferId), "the transfer is reported and deleted")
    }

    @Test
    fun anExpiredFileSaysSo() = runBlocking<Unit> {
        val (alice, bob) = pair()
        val message = send(alice, bob, file("foto.jpg"))
        alice.api.reportTransferTampered(message.attachment!!.transferId) // the server no longer has it
        assertEquals("ChatFileExpired", assertFailsWith<NoxException> { bob.chat.downloadMedia(message.localId) }.key)
        assertEquals(ChatMessageStatus.Expired, bob.last(alice).status)
    }

    @Test
    fun aVideoIsReadFromAnyPointWithoutWritingItInClear() = runBlocking<Unit> {
        val (alice, bob) = pair()
        val video = file("clip.MP4", 5 * Zktf.CHUNK_SIZE + 4321)
        val content = video.readBytes()
        bob.chat.downloadMedia(send(alice, bob, video).localId)
        val kept = bob.last(alice).attachment!!.media!!.single()
        bob.chat.media.reader(kept)!!.use { reader ->
            assertEquals(content.size.toLong(), reader.length)
            val random = Random(7)
            repeat(200) {
                val position = random.nextInt(content.size)
                val size = random.nextInt(1, 300_000)
                val buffer = ByteArray(size + 10)
                val read = reader.read(position.toLong(), buffer, 10, size)
                assertEquals(minOf(size, content.size - position), read)
                assertContentEquals(content.copyOfRange(position, position + read), buffer.copyOfRange(10, 10 + read))
            }
            assertEquals(-1, reader.read(content.size.toLong(), ByteArray(1), 0, 1))
        }
        assertEquals(1, storedFiles(bob).size)
        // What the user sent stays where it is: the player opens it from there.
        assertNull(alice.chat.media.reader(alice.last(bob).attachment!!.media!!.single()))
    }

    @Test
    fun aContainerCutOrChangedIsNotPlayed() {
        val key = Bytes.random(32)
        val content = Bytes.random(2 * Zktf.CHUNK_SIZE + 100)
        val sealed = ByteArrayOutputStream().also { Zktf.encrypt(content.inputStream(), it, key) }.toByteArray()
        val whole = folder.newFile().apply { writeBytes(sealed) }
        val cut = folder.newFile().apply { writeBytes(sealed.copyOf(sealed.size - 144)) } // without the last chunk
        val changed = folder.newFile().apply { writeBytes(sealed.copyOf().also { it[Zktf.CHUNK_SIZE + 5000] = (it[Zktf.CHUNK_SIZE + 5000] + 1).toByte() }) }
        assertFailsWith<CryptoFailure> { ZktfReader(cut, key, content.size.toLong()) }
        ZktfReader(whole, key, content.size.toLong()).use { assertEquals(10, it.read(Zktf.CHUNK_SIZE.toLong() - 5, ByteArray(10), 0, 10)) }
        ZktfReader(changed, key, content.size.toLong()).use { reader ->
            assertEquals(10, reader.read(0, ByteArray(10), 0, 10))
            assertFailsWith<CryptoFailure> { reader.read(Zktf.CHUNK_SIZE + 10L, ByteArray(10), 0, 10) }
        }
    }

    @Test
    fun aCopyIsInClearWhereTheUserWantsIt() = runBlocking<Unit> {
        val (alice, bob) = pair()
        val original = file("foto.jpg", 9000)
        bob.chat.downloadMedia(send(alice, bob, original).localId)
        fun copy(user: TestUser, other: TestUser) =
            ByteArrayOutputStream().also { user.chat.media.copyTo(user.last(other).attachment!!.media!!.single(), it) }.toByteArray()
        assertContentEquals(original.readBytes(), copy(bob, alice))
        assertContentEquals(original.readBytes(), copy(alice, bob))
        assertEquals(original.absolutePath, alice.last(bob).attachment!!.media!!.single().localPath)
        original.delete()
        assertFailsWith<IOException> { copy(alice, bob) }
        assertTrue(gallery(alice, bob).isEmpty())
    }

    @Test
    fun leftoversOfACrashAreRemoved() = runBlocking<Unit> {
        val (alice, bob) = pair()
        bob.chat.downloadMedia(send(alice, bob, file("foto.jpg")).localId)
        val stored = storedFiles(bob).single()
        File(stored.parentFile, "x.noxmedia.part").writeText("half")
        bob.chat.media.deleteLeftovers()
        assertEquals(listOf(stored), storedFiles(bob))
    }

    @Test
    fun storedNamesNeverLeadOutOfTheMediaFolder() {
        val storage = DirectoryAttachmentStorage(folder.newFolder(), folder.newFolder())
        val store = ChatMediaStore(folder.newFolder(), ByteArray(32), storage)
        val outside = File(store.directory.parentFile, "x.noxmedia").apply { writeText("x") }
        for (name in listOf("../x.noxmedia", outside.path, "a".repeat(32) + "/../../x.noxmedia", "")) {
            val file = ChatMediaFile("x.jpg", storedName = name, key = ByteArray(32))
            assertFalse(store.exists(file), name)
            store.delete(listOf(file))
        }
        assertTrue(outside.exists())
        assertEquals(store.folderName("Alice"), store.folderName(" alice "))
        assertFalse(store.folderName("alice") == ChatMediaStore(folder.newFolder(), Bytes.random(32), storage).folderName("alice"))
    }

    @Test
    fun filesSavedByAnEarlierVersionOpenInTheViewer() {
        val old = file("vecchia.jpg", 100)
        val store = ChatMediaStore(folder.newFolder(), ByteArray(32), DirectoryAttachmentStorage(folder.newFolder(), folder.newFolder()))
        fun message(name: String, path: String?) = ChatMessage(
            localId = UUID.randomUUID(), conversation = "carla", kind = ChatMessageKind.File, status = ChatMessageStatus.Downloaded,
            attachment = ChatAttachment(fileName = name, localPath = path, size = 100),
        )
        val messages = listOf(
            message("vecchia.jpg", old.path), message("sparita.jpg", old.path + ".gone"), message("documento.pdf", old.path), message("mai scaricata.jpg", null),
        )
        assertEquals(old.path, ChatMedia.gallery(messages, store).single().file.localPath)
    }

    @Test
    fun kinds() {
        assertEquals("image", ChatMedia.kindOf("a.JPG"))
        assertEquals("image", ChatMedia.kindOf("a.heic"))
        assertEquals("video", ChatMedia.kindOf("a.m4v"))
        assertEquals("video", ChatMedia.kindOf("a.mkv"))
        for (name in listOf("a.svg", "a.ico", "a.pdf", "jpg")) assertNull(ChatMedia.kindOf(name), name)
    }

    @Test
    fun theZoomKeepsThePointUnderTheFingersAndThePhotoInView() {
        val zoom = ViewerZoom()
        zoom.setSizes(1000f, 600f, 800f, 600f)
        zoom.moveBy(50f, 50f)
        assertEquals(0f, zoom.x, 0.01f) // nothing to move to
        assertEquals(0f, zoom.y, 0.01f)
        zoom.zoomTo(4f, 100f, 50f)
        assertEquals(-300f, zoom.x, 0.01f) // the point at (100, 50) is still there: 100 = x + 4 * 100
        assertEquals(-150f, zoom.y, 0.01f)
        zoom.moveBy(-10000f, 0f)
        assertEquals(-(800 * 4 - 1000) / 2f, zoom.x, 0.01f)
        zoom.zoomTo(100f)
        assertEquals(ViewerZoom.MAXIMUM, zoom.zoom)
        zoom.toggle(0f, 0f)
        assertFalse(zoom.isZoomed)
        assertEquals(0f, zoom.x, 0.01f)
        assertEquals(0f, zoom.y, 0.01f)
    }
}
