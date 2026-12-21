package com.gabrielechi.nox.core.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** A version of NOX for Android newer than the installed one. */
data class AvailableUpdate(val versionCode: Int, val versionName: String, val url: String)

/**
 * Looks for a newer APK, as the desktop clients do with the GitHub releases (Android has none: its APK is published on
 * its own, with a small JSON file next to it). Best effort: any network or format problem simply means "no update".
 * The APK is downloaded by the browser; Android installs it over NOX only if it is signed with the same key.
 */
class UpdateCheck(
    private val installedVersionCode: Int,
    private val manifestUrl: String = MANIFEST_URL,
    private val downloadPrefix: String = DOWNLOAD_PREFIX,
    private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build(),
) {
    suspend fun latest(): AvailableUpdate? = try {
        runInterruptible(Dispatchers.IO) {
            http.newCall(Request.Builder().url(manifestUrl).build()).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val source = response.body.source()
                // The manifest is a few hundred bytes: anything larger is something else.
                if (source.request(MAXIMUM_SIZE + 1)) null else parse(source.readUtf8())
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    internal fun parse(text: String): AvailableUpdate? {
        val manifest = runCatching { json.decodeFromString(Manifest.serializer(), text) }.getOrNull() ?: return null
        if (manifest.versionCode <= installedVersionCode) return null
        if (!versionName.matches(manifest.versionName)) return null
        // The download is only offered from where NOX publishes it, whatever the file says.
        if (!manifest.url.startsWith(downloadPrefix) || ".." in manifest.url) return null
        return AvailableUpdate(manifest.versionCode, manifest.versionName, manifest.url)
    }

    @Serializable
    private class Manifest(val versionCode: Int, val versionName: String, val url: String)

    companion object {
        const val DOWNLOAD_PREFIX = "https://gabrielechi.github.io/Nox/"
        const val MANIFEST_URL = DOWNLOAD_PREFIX + "android.json"
        private const val MAXIMUM_SIZE = 64L * 1024
        private val versionName = Regex("""\d+(\.\d+){1,3}""")
        private val json = Json { ignoreUnknownKeys = true }
    }
}
