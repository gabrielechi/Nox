package com.gabrielechi.nox.platform

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.nio.ByteBuffer

/** Photos of the viewer: decoded from memory, upright, no larger than what a zoomed screen can show. */
object PhotoDecoder {
    /** Photos larger than this are not read: they would fill the memory of the app. */
    const val MAXIMUM_BYTES = 128L * 1024 * 1024

    private const val MAXIMUM_SIDE = 4096

    fun decode(bytes: ByteArray): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val scale = MAXIMUM_SIDE.toFloat() / maxOf(info.size.width, info.size.height)
            if (scale < 1f) decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
            // A photo cut short is shown up to where it arrives.
            decoder.setOnPartialImageListener { true }
        }
}
