package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.api.ApiClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The hand-written SignalR client against a hub that speaks the JSON protocol as ASP.NET Core does. */
class RealtimeClientTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val messageId = UUID.randomUUID()
    private val received = CopyOnWriteArrayList<String>()
    private val queries = CopyOnWriteArrayList<String>()

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
    }

    @Test
    fun negotiatesHandshakesAndDeliversSignals() = runBlocking<Unit> {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                return when {
                    path.endsWith("/negotiate") -> {
                        queries += "negotiate:" + request.headers["Authorization"]
                        MockResponse.Builder().code(200).body(
                            """{"negotiateVersion":1,"connectionId":"c1","connectionToken":"token-1",""" +
                                """"availableTransports":[{"transport":"WebSockets","transferFormats":["Text","Binary"]}]}""",
                        ).build()
                    }
                    path.endsWith("/hubs/notifications") -> {
                        queries += "ws:" + request.url.queryParameter("id") + ":" + request.url.queryParameter("access_token")
                        MockResponse.Builder().webSocketUpgrade(hub()).build()
                    }
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()

        val api = ApiClient().apply {
            configureServer(server.url("/").toString())
            setJwt("jwt-1")
        }
        val client = RealtimeClient(api, scope)
        val first = scope.async(start = CoroutineStart.UNDISPATCHED) { client.signals.first() }
        client.start()

        withTimeout(10_000) { client.connected.first { it } }
        val signal = withTimeout(10_000) { first.await() }
        assertTrue(signal is RealtimeSignal.MessageReceived)
        assertEquals(messageId, signal.messageId)
        assertEquals(listOf("negotiate:Bearer jwt-1", "ws:token-1:jwt-1"), queries.toList())
        assertEquals("""{"protocol":"json","version":1}""" + "\u001e", received.first())
        client.stop()
        assertEquals(false, client.connected.value)
    }

    private fun hub() = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            received += text
            if (text.startsWith("{\"protocol\"")) {
                webSocket.send("{}\u001e")
                // Two messages in one frame, as SignalR may batch them.
                webSocket.send(
                    """{"type":6}""" + "\u001e" +
                        """{"type":1,"target":"MessageReceived","arguments":[{"messageId":"$messageId"}]}""" + "\u001e",
                )
            }
        }

        override fun onOpen(webSocket: WebSocket, response: Response) = Unit
    }
}
