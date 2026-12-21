package com.gabrielechi.nox.core.update

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UpdateCheckTest {
    private val server = MockWebServer()
    private val check = UpdateCheck(installedVersionCode = 5060002)

    @After
    fun tearDown() = server.close()

    private fun manifest(
        code: Any = 5060003,
        name: String = "5.6.3",
        url: String = "https://gabrielechi.github.io/Nox/NOX-Android.apk",
    ) = """{"versionCode": $code, "versionName": "$name", "url": "$url", "sha256": "00", "commit": "abc"}"""

    @Test
    fun offersANewerVersion() =
        assertEquals(AvailableUpdate(5060003, "5.6.3", "https://gabrielechi.github.io/Nox/NOX-Android.apk"), check.parse(manifest()))

    @Test
    fun ignoresTheInstalledVersionAndOlderOnes() {
        assertNull(check.parse(manifest(code = 5060002)))
        assertNull(check.parse(manifest(code = 50201)))
    }

    @Test
    fun ignoresDownloadsFromAnywhereElse() {
        assertNull(check.parse(manifest(url = "https://example.com/NOX-Android.apk")))
        assertNull(check.parse(manifest(url = "http://gabrielechi.github.io/Nox/NOX-Android.apk")))
        assertNull(check.parse(manifest(url = "https://gabrielechi.github.io.example.com/Nox/NOX-Android.apk")))
        assertNull(check.parse(manifest(url = "https://gabrielechi.github.io/Nox/../Other/NOX-Android.apk")))
    }

    @Test
    fun ignoresAMalformedFile() {
        for (text in listOf("", "<html></html>", "{}", "[]", manifest(code = "\"new\""), manifest(name = "update now!"))) assertNull(check.parse(text), text)
    }

    @Test
    fun readsTheFileFromTheServer() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().code(200).body(manifest()).build())
        server.enqueue(MockResponse.Builder().code(404).body("not published yet").build())
        server.enqueue(MockResponse.Builder().code(200).body(" ".repeat(100_000) + manifest()).build())
        server.start()
        val remote = UpdateCheck(installedVersionCode = 5060002, manifestUrl = server.url("/android.json").toString())
        assertEquals("5.6.3", remote.latest()?.versionName)
        assertNull(remote.latest(), "404")
        assertNull(remote.latest(), "too large")
        server.close()
        assertNull(remote.latest(), "no connection")
    }
}
