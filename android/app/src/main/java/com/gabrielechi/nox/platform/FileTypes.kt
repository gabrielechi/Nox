package com.gabrielechi.nox.platform

import android.webkit.MimeTypeMap
import java.util.Locale

object FileTypes {
    fun mimeType(fileName: String): String {
        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }
}
