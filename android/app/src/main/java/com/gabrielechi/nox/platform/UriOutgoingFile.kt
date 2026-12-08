package com.gabrielechi.nox.platform

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.gabrielechi.nox.core.chat.OutgoingFile
import java.io.FileNotFoundException
import java.io.InputStream
import java.time.Instant

/** A file chosen with the system picker or shared by another app: read through its content URI, never copied. */
class UriOutgoingFile private constructor(
    private val resolver: ContentResolver,
    val uri: Uri,
    override val name: String,
    override val length: Long,
) : OutgoingFile {
    override val lastModifiedUtc: Instant? get() = null
    override val reference: String get() = uri.toString()
    override fun open(): InputStream = resolver.openInputStream(uri) ?: throw FileNotFoundException(name)

    companion object {
        fun from(context: Context, uri: Uri): UriOutgoingFile {
            val resolver = context.contentResolver
            // Keep reading the original after a restart, to open it again from the bubble (not always granted).
            runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            var name: String? = null
            var size = -1L
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                        if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                    }
                }
            }
            if (size < 0) {
                size = runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
            }
            val fallback = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "file"
            return UriOutgoingFile(resolver, uri, name?.takeIf { it.isNotBlank() } ?: fallback, maxOf(0L, size))
        }
    }
}
