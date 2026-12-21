package com.gabrielechi.nox.platform

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.gabrielechi.nox.core.i18n.Texts

/** Opens or shares a file of a bubble with another app. Returns an error to show, or null. */
object FileActions {
    fun open(context: Context, reference: String, fileName: String): String? {
        val uri = uriOf(reference) ?: return Texts.t("ChatFileNoLongerOnDevice")
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, context.contentResolver.getType(uri) ?: FileTypes.mimeType(fileName))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(Intent.createChooser(intent, Texts.t("AndroidOpenWith")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            null
        } catch (_: ActivityNotFoundException) {
            Texts.t("AndroidNoAppToOpen")
        } catch (_: SecurityException) {
            Texts.t("ChatFileNoLongerOnDevice")
        }
    }

    fun share(context: Context, reference: String, fileName: String): String? {
        val uri = uriOf(reference) ?: return Texts.t("ChatFileNoLongerOnDevice")
        val intent = Intent(Intent.ACTION_SEND)
            .setType(FileTypes.mimeType(fileName))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri(fileName, uri)
        return try {
            context.startActivity(Intent.createChooser(intent, Texts.t("AndroidShare")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            null
        } catch (_: ActivityNotFoundException) {
            Texts.t("AndroidNoAppToOpen")
        }
    }

    /** Opens a web address in the browser. */
    fun browse(context: Context, url: String): String? = try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        null
    } catch (_: ActivityNotFoundException) {
        Texts.t("AndroidNoAppToOpenLink")
    }

    /** Only content URIs can be handed to other apps (an archive imported from a desktop holds paths). */
    private fun uriOf(reference: String): Uri? = reference.takeIf { it.startsWith("content:") }?.let(Uri::parse)
}
