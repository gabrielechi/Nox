package com.gabrielechi.nox.core.api

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Test
import java.io.FilterInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.net.SocketFactory
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Android throws NetworkOnMainThreadException when the main thread reads from a socket. The app calls the API from
 * the main thread (in coroutines), so no read may happen on the caller's thread: not the answer, not an error body,
 * not the rest of a body discarded by close(). Here a "main" thread is watched at the socket level.
 */
class MainThreadSafetyTest {
    private val server = MockWebServer()
    private val main = Executors.newSingleThreadExecutor { Thread(it, MAIN) }
    private val violations = CopyOnWriteArrayList<String>()

    @After
    fun tearDown() {
        main.shutdownNow()
        server.close()
    }

    private val watchingSockets = object : SocketFactory() {
        override fun createSocket(): Socket = object : Socket() {
            override fun getInputStream(): InputStream = object : FilterInputStream(super.getInputStream()) {
                override fun read(): Int = check().let { super.read() }
                override fun read(b: ByteArray, off: Int, len: Int): Int = check().let { super.read(b, off, len) }
            }
        }
        override fun createSocket(host: String, port: Int) = unsupported()
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int) = unsupported()
        override fun createSocket(host: InetAddress, port: Int) = unsupported()
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int) = unsupported()
        private fun unsupported(): Socket = throw UnsupportedOperationException()
    }

    private fun check() {
        if (Thread.currentThread().name.startsWith(MAIN)) violations += Throwable().stackTrace.take(12).joinToString("\n  ")
    }

    @Test
    fun noSocketReadHappensOnTheCallersThread() = runBlocking<Unit> {
        // Bodies bigger than the socket buffers: closing an unread answer must read the rest.
        val big = "x".repeat(512 * 1024)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                "/api/health" -> MockResponse.Builder().code(200).body(big).build()
                "/api/auth/username-exists" -> MockResponse.Builder().code(200).body("true").build()
                "/api/auth/register" -> MockResponse.Builder().code(409).body("""{"message":"taken"}$big""").build()
                else -> MockResponse.Builder().code(404).build()
            }
        }
        server.start()
        val api = ApiClient(OkHttpClient.Builder().socketFactory(watchingSockets).build())

        withContext(main.asCoroutineDispatcher()) {
            assertTrue(Thread.currentThread().name.startsWith(MAIN))
            api.checkHealth(server.url("/").toString())
            assertTrue(api.usernameExists("someone"))
            val error = assertFailsWith<ApiException> {
                api.register(server.url("/").toString(), RegisterRequest("someone", "Password-1234!", ByteArray(16), ByteArray(48), ByteArray(32), ByteArray(32), null))
            }
            assertEquals("ThatUsernameIsAlreadyTaken", error.key)
        }
        assertTrue(violations.isEmpty(), "socket reads on the caller's thread:\n" + violations.joinToString("\n\n"))
    }

    private companion object {
        const val MAIN = "nox-test-main"
    }
}
