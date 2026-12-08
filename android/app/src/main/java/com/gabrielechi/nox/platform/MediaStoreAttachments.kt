package com.gabrielechi.nox.platform

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.gabrielechi.nox.core.chat.AttachmentStorage
import com.gabrielechi.nox.core.chat.safeFileName
import java.io.File
import java.io.IOException

/**
 * Attachments are saved in Download/NOX through MediaStore (no storage permission). A file is published only after
 * the core checked every chunk: until then it lives in the private [workDirectory].
 */
class MediaStoreAttachments(private val context: Context) : AttachmentStorage {
    override val workDirectory: File = File(context.noBackupFilesDir, "transfers").apply { mkdirs() }

    override fun publish(staged: File, fileName: String, reserved: MutableSet<String>): String {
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
            resolver.openOutputStream(uri, "w")?.use { output -> staged.inputStream().use { it.copyTo(output) } }
                ?: throw IOException("Cannot write $name")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        } finally {
            staged.delete()
        }
        reserved += name.lowercase()
        return uri.toString()
    }

    override fun exists(reference: String): Boolean {
        if (!reference.startsWith("content:")) return File(reference).isFile
        return runCatching {
            context.contentResolver.query(Uri.parse(reference), arrayOf(MediaStore.MediaColumns._ID), null, null, null)
                ?.use { it.count > 0 } ?: false
        }.getOrDefault(false)
    }

    /** Removes what an interrupted transfer left behind (called at start-up, with no session open). */
    fun cleanWorkDirectory() {
        workDirectory.listFiles()?.forEach { it.deleteRecursively() }
    }

    companion object {
        const val FOLDER = "NOX"
    }
}
