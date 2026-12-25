package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.api.LocalFileException
import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.crypto.CryptoFailure
import com.gabrielechi.nox.core.crypto.FileMetadata
import com.gabrielechi.nox.core.crypto.Hkdf
import com.gabrielechi.nox.core.crypto.Zktf
import com.gabrielechi.nox.core.crypto.ZktfReader
import com.gabrielechi.nox.core.json.toNString
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The photos and videos received in the chat, kept by NOX on this device in
 * `<directory>/<conversation>/<file>.noxmedia`, where the directory is the one of the account ([defaultDirectory]).
 *
 * The files stay encrypted as they came from the server (ZKTF, AES-256-GCM); the key of each one is only in the chat
 * archive, itself encrypted. Every conversation has its own folder, whose name is an HMAC of the username: the folders
 * do not tell who the user writes to, nor what was received. Photos are decrypted in memory and videos while they are
 * played ([reader]): the clear text never reaches the disk, unless the user saves a copy.
 *
 * Files sent from this device stay where the user has them: they are read through [userFiles], never copied.
 */
class ChatMediaStore(val directory: File, folderKey: ByteArray, private val userFiles: AttachmentStorage) {
    private val folderKey = folderKey.copyOf()

    /** Name of the folder of a conversation (usernames are case-insensitive). */
    fun folderName(conversation: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(folderKey, "HmacSHA256")) }
        return Bytes.toHex(mac.doFinal(conversation.trim().lowercase(Locale.ROOT).encodeToByteArray())).lowercase(Locale.ROOT).take(NAME_LENGTH)
    }

    /**
     * Keeps a file that arrives encrypted from the server. The content is written as it is, and decrypted meanwhile
     * only to check it: a file changed on the way is refused ([CryptoFailure]).
     */
    fun add(conversation: String, encrypted: InputStream, contentKey: ByteArray, metadata: FileMetadata): ChatMediaFile {
        val folder = File(directory, folderName(conversation))
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) throw LocalFileException(IOException("Cannot create the media folder."))
        val name = UUID.randomUUID().toNString() + FILE_EXTENSION
        val file = File(folder, name)
        val partial = File(folder, name + PARTIAL_EXTENSION)
        try {
            FileOutputStream(partial).use { output ->
                val length = Zktf.decrypt(CopyingInputStream(encrypted, output), Discard, contentKey)
                // An end at a chunk boundary must not turn a truncated file into a valid one.
                if (length != metadata.plaintextLength) throw CryptoFailure("The file length does not match its metadata.")
                local { output.fd.sync() }
            }
            if (!partial.renameTo(file)) throw LocalFileException(IOException("Cannot keep the file."))
        } catch (e: Throwable) {
            partial.delete()
            throw e
        }
        return ChatMediaFile(
            fileName = safeFileName(metadata.originalFileName),
            size = metadata.plaintextLength,
            storedName = "${folder.name}/$name",
            key = contentKey.copyOf(),
        )
    }

    /** The file is on this device (the user may have moved a sent one, or the archive comes from another device). */
    fun exists(file: ChatMediaFile): Boolean = when {
        file.storedName != null -> storedFile(file)?.isFile == true
        file.localPath != null -> userFiles.exists(file.localPath)
        else -> false
    }

    /** The whole file in clear, in memory: for photos. */
    fun read(file: ChatMediaFile): ByteArray =
        ByteArrayOutputStream(file.size.coerceIn(0, Int.MAX_VALUE.toLong() / 2).toInt()).also { copyTo(file, it) }.toByteArray()

    /** Writes the file in clear to [output]. */
    fun copyTo(file: ChatMediaFile, output: OutputStream) {
        val stored = if (file.storedName != null) storedFile(file) ?: throw FileNotFoundException() else null
        if (stored == null) {
            userFiles.open(file.localPath ?: throw FileNotFoundException()).use { it.copyTo(output) }
            return
        }
        val length = FileInputStream(stored).buffered(BUFFER).use { Zktf.decrypt(it, output, file.key!!) }
        if (length != file.size) throw CryptoFailure("The stored file was cut.")
    }

    /** Any part of a file kept by NOX, decrypted on request: for the player of videos. Null for the user's own files. */
    fun reader(file: ChatMediaFile): ZktfReader? {
        if (file.storedName == null) return null
        return ZktfReader(storedFile(file) ?: throw FileNotFoundException(), file.key!!, file.size)
    }

    /** Removes the downloads cut short by a crash. */
    fun deleteLeftovers() {
        directory.walk().maxDepth(2).filter { it.isFile && it.name.endsWith(FILE_EXTENSION + PARTIAL_EXTENSION) }.forEach { it.delete() }
    }

    /** Deletes copies kept by NOX; the user's own files are never touched. */
    fun delete(files: Iterable<ChatMediaFile>) {
        val folders = HashSet<File>()
        for (file in files) {
            val stored = storedFile(file) ?: continue
            stored.delete()
            stored.parentFile?.let(folders::add)
        }
        // A folder still in use is not empty, and stays.
        folders.forEach { it.delete() }
    }

    class Usage(val files: Int, val bytes: Long)

    /** Files kept for this account and the space they take. */
    fun usage(): Usage {
        var files = 0
        var bytes = 0L
        directory.walk().maxDepth(2).filter { it.isFile && it.name.endsWith(FILE_EXTENSION) }.forEach {
            files++
            bytes += it.length()
        }
        return Usage(files, bytes)
    }

    /** There is space for a file of this size, and [FREE_SPACE_RESERVE] more: asked by the automatic downloads. */
    fun hasRoomFor(size: Long): Boolean {
        directory.mkdirs()
        return directory.usableSpace - FREE_SPACE_RESERVE > size
    }

    /** Path of a copy kept by NOX; null for the user's files, or for a name this class did not make. */
    private fun storedFile(file: ChatMediaFile): File? {
        val name = file.storedName ?: return null
        if (file.key == null || !STORED_NAME.matches(name)) return null
        return File(File(directory, name.substringBefore('/')), name.substringAfter('/'))
    }

    /** Writes to a file everything that is read through it. */
    private class CopyingInputStream(private val inner: InputStream, private val copy: OutputStream) : InputStream() {
        override fun read(): Int = inner.read().also { if (it >= 0) local { copy.write(it) } }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            inner.read(b, off, len).also { if (it > 0) local { copy.write(b, off, it) } }
    }

    private object Discard : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    companion object {
        const val FOLDER_KEY_INFO = "NOX-LOCAL-MEDIA-FOLDERS-V1"
        const val FILE_EXTENSION = ".noxmedia"

        /** Automatic downloads leave at least this much space on the device. */
        const val FREE_SPACE_RESERVE = 1024L * 1024 * 1024

        private const val PARTIAL_EXTENSION = ".part"
        private const val NAME_LENGTH = 32
        private const val BUFFER = 64 * 1024
        private val STORED_NAME = Regex("[0-9a-f]{32}/[0-9a-f]{32}\\.noxmedia")

        fun deriveFolderKey(payloadKey: ByteArray): ByteArray = Hkdf.derive(payloadKey, FOLDER_KEY_INFO, 32)

        /** Folder of [username] on [serverUrl] inside [directory], named as its chat archive: `<host[_port]>/<username>`. */
        fun defaultDirectory(directory: File, serverUrl: String, username: String): File =
            ChatStore.defaultFile(directory, serverUrl, username).let { File(it.parentFile, it.name.removeSuffix(ChatStore.FILE_EXTENSION)) }

        /** An error of the disk of this device, not to be taken for one of the network the file comes from. */
        private inline fun <T> local(action: () -> T): T = try {
            action()
        } catch (e: IOException) {
            throw LocalFileException(e)
        }
    }
}
