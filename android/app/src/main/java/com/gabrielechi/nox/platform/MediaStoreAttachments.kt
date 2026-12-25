package com.gabrielechi.nox.platform

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.gabrielechi.nox.core.chat.AttachmentStorage
import com.gabrielechi.nox.core.chat.ChatMediaFile
import com.gabrielechi.nox.core.chat.ChatMediaStore
import com.gabrielechi.nox.core.chat.safeFileName
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Attachments are saved in Download/NOX through MediaStore (no storage permission). A file is published only after
 * the core checked every chunk: until then it lives in the private [workDirectory].
 */
class MediaStoreAttachments(private val context: Context) : AttachmentStorage {
    override val workDirectory: File = File(context.noBackupFilesDir, "transfers").apply { mkdirs() }

    override fun publish(staged: File, fileName: String, reserved: MutableSet<String>): String {
        val name = safeFileName(fileName)
        val reference = try {
            save(name) { output -> staged.inputStream().use { it.copyTo(output) } }
        } finally {
            staged.delete()
        }
        reserved += name.lowercase()
        return reference
    }

    /** Creates [fileName] in Download/NOX, visible to the other apps only once [write] has ended. Returns its URI. */
    fun save(fileName: String, write: (OutputStream) -> Unit): String {
        val resolver = context.contentResolver
        val name = safeFileName(fileName)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, FileTypes.mimeType(name))
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw IOException("MediaStore refused $name")
        try {
            resolver.openOutputStream(uri, "w")?.use(write) ?: throw IOException("Cannot write $name")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return uri.toString()
    }

    /** A copy in clear of a photo or video kept by NOX, for the other apps. */
    fun saveCopy(media: ChatMediaStore, file: ChatMediaFile): String = save(file.fileName) { media.copyTo(file, it) }

    override fun exists(reference: String): Boolean {
        if (!reference.startsWith("content:")) return File(reference).isFile
        return runCatching {
            context.contentResolver.query(Uri.parse(reference), arrayOf(MediaStore.MediaColumns._ID), null, null, null)
                ?.use { it.count > 0 } ?: false
        }.getOrDefault(false)
    }

    override fun open(reference: String): InputStream {
        if (!reference.startsWith("content:")) return FileInputStream(reference)
        return try {
            context.contentResolver.openInputStream(Uri.parse(reference))
        } catch (_: SecurityException) {
            null // the permission to read a file chosen by the user ended with the app that lent it
        } ?: throw FileNotFoundException(reference)
    }

    /** Removes what an interrupted transfer left behind (called at start-up, with no session open). */
    fun cleanWorkDirectory() {
        workDirectory.listFiles()?.forEach { it.deleteRecursively() }
    }

    companion object {
        const val FOLDER = "NOX"

        /** The same folder, as told to the user. */
        const val SHOWN_FOLDER = "Download/$FOLDER"
    }
}
