package com.gabrielechi.nox.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ThumbnailUtils
import android.util.Size
import com.gabrielechi.nox.core.chat.ChatThumbnails
import com.gabrielechi.nox.core.chat.OutgoingFile
import com.gabrielechi.nox.core.chat.ThumbnailMaker
import java.io.ByteArrayOutputStream

/**
 * Small JPEG preview of a photo or video sent in the chat (at most 320 px, at most 24 KB), made on this device and
 * sent inside the encrypted message, as the desktop clients do.
 */
class AndroidThumbnails(private val context: Context) : ThumbnailMaker {
    override fun create(file: OutgoingFile, mediaKind: String): ByteArray? = runCatching {
        val side = ChatThumbnails.MAXIMUM_SIDE
        val bitmap = when {
            file is UriOutgoingFile -> context.contentResolver.loadThumbnail(file.uri, Size(side, side), null)
            mediaKind == "image" -> decodeImage(file, side)
            else -> null
        } ?: return null
        encode(scaled(bitmap, side))
    }.getOrNull()

    private fun decodeImage(file: OutgoingFile, side: Int): Bitmap? {
        val bytes = file.open().use { it.readBytes() }
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { decoder, info, _ ->
            val scale = minOf(1f, side.toFloat() / maxOf(info.size.width, info.size.height))
            decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
        }
    }

    private fun scaled(bitmap: Bitmap, side: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= side) return bitmap
        val scale = side.toFloat() / longest
        return ThumbnailUtils.extractThumbnail(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt())
    }

    private fun encode(bitmap: Bitmap): ByteArray? {
        var quality = 82
        var current = bitmap
        repeat(8) {
            val output = ByteArrayOutputStream()
            current.compress(Bitmap.CompressFormat.JPEG, quality, output)
            val bytes = output.toByteArray()
            if (bytes.size <= ChatThumbnails.MAXIMUM_BYTES) return bytes
            if (quality > 45) {
                quality -= 12
            } else {
                current = Bitmap.createScaledBitmap(current, (current.width * 0.8f).toInt().coerceAtLeast(1), (current.height * 0.8f).toInt().coerceAtLeast(1), true)
            }
        }
        return null
    }

    companion object {
        /** Decodes a thumbnail received in a message (always a small JPEG). */
        fun decode(bytes: ByteArray?): Bitmap? =
            if (ChatThumbnails.isValid(bytes)) runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes!!.size) }.getOrNull() else null
    }
}
