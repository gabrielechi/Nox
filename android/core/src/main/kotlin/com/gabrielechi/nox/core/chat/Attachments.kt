package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.crypto.Zktf
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

/**
 * A file chosen to be sent. On a desktop it is a path; on Android a content URI that the system lets the app read,
 * so the core never assumes a file system path.
 */
interface OutgoingFile {
    /** Name shown to the recipient (no folders). */
    val name: String

    /** Size announced before reading, used for progress only: the exact length is counted while encrypting. */
    val length: Long

    val lastModifiedUtc: Instant?

    /** What [ChatAttachment.localPath] keeps for the sender's bubble (path or URI). */
    val reference: String

    fun open(): InputStream
}

/** An [OutgoingFile] on the local file system. */
class LocalOutgoingFile(private val file: File) : OutgoingFile {
    override val name: String get() = file.name
    override val length: Long get() = file.length()
    override val lastModifiedUtc: Instant? get() = file.lastModified().takeIf { it > 0 }?.let(Instant::ofEpochMilli)
    override val reference: String get() = file.absolutePath
    override fun open(): InputStream = FileInputStream(file)
}

/**
 * Where attachments live on this device. Downloads are decrypted into [workDirectory], checked (every chunk
 * authenticated and the length equal to the encrypted metadata) and only then published: a damaged or altered
 * file never reaches the user's folders.
 */
interface AttachmentStorage {
    /** Private folder for temporary files: encrypted copies being uploaded and decrypted files being checked. */
    val workDirectory: File

    /**
     * Moves a verified file to its final place, under [fileName] or a free variant of it ("name (1).ext");
     * [reserved] holds the names already taken by this download. Returns the reference stored in the message.
     */
    fun publish(staged: File, fileName: String, reserved: MutableSet<String>): String

    /** True while the file at [reference] still exists (the user may have deleted it). */
    fun exists(reference: String): Boolean

    /** Reads the file at [reference], or fails with [java.io.IOException] when it is gone. */
    fun open(reference: String): InputStream
}

/** Downloads saved in a folder of the file system (desktop preview, tests). */
class DirectoryAttachmentStorage(private val directory: File, override val workDirectory: File) : AttachmentStorage {
    override fun publish(staged: File, fileName: String, reserved: MutableSet<String>): String {
        directory.mkdirs()
        val target = availableFile(directory, safeFileName(fileName), reserved)
        reserved += target.name.lowercase()
        if (!staged.renameTo(target)) {
            staged.copyTo(target, overwrite = false)
            staged.delete()
        }
        return target.absolutePath
    }

    override fun exists(reference: String): Boolean = File(reference).isFile

    override fun open(reference: String): InputStream = FileInputStream(reference)

    companion object {
        /** [name] if free, otherwise "name (1).ext", "name (2).ext"… */
        fun availableFile(directory: File, name: String, reserved: Set<String> = emptySet()): File {
            val first = File(directory, name)
            if (!first.exists() && name.lowercase() !in reserved) return first
            val (stem, extension) = splitExtension(name)
            var counter = 1
            while (true) {
                val candidate = File(directory, "$stem ($counter)$extension")
                if (!candidate.exists() && candidate.name.lowercase() !in reserved) return candidate
                counter++
            }
        }
    }
}

/** The file name without folders or characters that file systems refuse; "file" when nothing is left. */
fun safeFileName(name: String): String {
    val base = name.replace('\\', '/').substringAfterLast('/')
    val cleaned = base.filter { it >= ' ' && it !in "<>:\"|?*" }.trim().trimEnd('.')
    return cleaned.ifEmpty { "file" }.take(MAXIMUM_FILE_NAME_LENGTH)
}

/** "photo.jpeg" → ("photo", ".jpeg"); a leading dot is part of the name. */
fun splitExtension(name: String): Pair<String, String> {
    val dot = name.lastIndexOf('.')
    return if (dot <= 0) name to "" else name.substring(0, dot) to name.substring(dot)
}

private const val MAXIMUM_FILE_NAME_LENGTH = 200

/** Makes the JPEG preview of a photo or video, with the tools of the platform. */
fun interface ThumbnailMaker {
    /** JPEG of at most [ChatThumbnails.MAXIMUM_SIDE] pixels on the longest side, or null. */
    fun create(file: OutgoingFile, mediaKind: String): ByteArray?
}

/**
 * Previews of the photos and videos sent in the chat. The picture is made by the sender's device and travels inside
 * the encrypted message: the server never sees it. The recipient only accepts small JPEG files.
 */
object ChatThumbnails {
    const val MAXIMUM_SIDE = 320
    const val MAXIMUM_BYTES = 24 * 1024

    /** "image" or "video" for the files that get a preview, from the extension. */
    fun mediaKindOf(fileName: String): String? = when (ChatFormat.fileIconKey(fileName)) {
        "image" -> "image"
        "video" -> "video"
        else -> null
    }

    fun isValid(jpeg: ByteArray?): Boolean =
        jpeg != null && jpeg.size in 4..MAXIMUM_BYTES &&
            jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte() && jpeg[2] == 0xFF.toByte()
}

/**
 * Byte counter of a send or a download. Worker threads add bytes; the interface reads [fraction] from a frame
 * clock, so large files show steady progress without flooding the UI with events.
 */
class TransferProgress(totalBytes: Long) {
    val total: Long = maxOf(0L, totalBytes)
    private val done = AtomicLong()

    val completed: Long get() = minOf(done.get(), total)
    val fraction: Float get() = if (total == 0L) 1f else completed.toFloat() / total
    val percent: Int get() = if (total == 0L) 100 else (completed * 100 / total).toInt()

    fun add(bytes: Long) {
        if (bytes > 0) done.addAndGet(bytes)
    }

    companion object {
        /** Exact size of a file encrypted in the ZKTF format. */
        fun ciphertextLength(plaintextLength: Long): Long = Zktf.encryptedLength(plaintextLength)
    }
}

/** Reports every byte read to [progress]. */
internal class CountingInputStream(private val inner: InputStream, private val progress: TransferProgress) : InputStream() {
    override fun read(): Int = inner.read().also { if (it >= 0) progress.add(1) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len).also { progress.add(it.toLong()) }
    override fun available(): Int = inner.available()
    override fun close() = inner.close()
}
