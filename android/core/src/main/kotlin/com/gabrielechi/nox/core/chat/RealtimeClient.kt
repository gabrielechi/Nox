package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.json.NoxJson
import com.gabrielechi.nox.core.json.parseGuid
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A signal of the server. Signals never carry content: the data is fetched through the normal API. */
sealed interface RealtimeSignal {
    class MessageReceived(val messageId: UUID?) : RealtimeSignal
    class TransferReceived(val transferId: UUID?) : RealtimeSignal
    class PreKeysLow(val x25519Available: Int, val kemAvailable: Int) : RealtimeSignal
}

/**
 * Real-time signals of the server on the SignalR hub `/hubs/notifications`: new chat message, new incoming files,
 * prekeys running low. A small client of the SignalR JSON protocol over a WebSocket (negotiate, handshake,
 * invocations, pings): the hub only sends, so nothing else is needed. Reconnects by itself after 0, 2, 5, 10 and then
 * every 30 seconds, reading the sign-in token again at every attempt.
 */
class RealtimeClient(private val api: ApiClient, private val scope: CoroutineScope) {
    private val connectedFlow = MutableStateFlow(false)
    private val signalFlow = MutableSharedFlow<RealtimeSignal>(extraBufferCapacity = 64)
    private val socketClient by lazy {
        api.httpClient.newBuilder().pingInterval(0, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build()
    }
    private var loop: Job? = null

    @Volatile private var socket: WebSocket? = null

    val connected: StateFlow<Boolean> = connectedFlow.asStateFlow()
    val signals: SharedFlow<RealtimeSignal> = signalFlow.asSharedFlow()

    /** Starts connecting in the background; returns at once. */
    @Synchronized
    fun start() {
        if (loop?.isActive == true) return
        loop = scope.launch { run() }
    }

    /** Drops the connection: the loop connects again at once (with a renewed token). */
    fun restart() {
        socket?.close(NORMAL_CLOSURE, "restart")
    }

    @Synchronized
    fun stop() {
        loop?.cancel()
        loop = null
        socket?.cancel()
        socket = null
        connectedFlow.value = false
    }

    private suspend fun run() {
        var attempt = 0
        while (scope.isActive) {
            val wasConnected = try {
                connectOnce()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            } finally {
                connectedFlow.value = false
                socket?.cancel()
                socket = null
            }
            if (wasConnected) attempt = 0
            val wait = DELAYS_SECONDS[minOf(attempt++, DELAYS_SECONDS.lastIndex)]
            delay(if (wait == 0L) 500 else wait * 1000)
        }
    }

    /** One connection, until it closes. Returns true when the handshake succeeded. */
    private suspend fun connectOnce(): Boolean {
        val server = api.serverUrl ?: return false
        val token = api.jwt ?: return false
        val hub = "$server/$HUB_PATH".toHttpUrl()
        val connectionToken = negotiate(hub, token)

        // OkHttp upgrades an http(s) URL to a WebSocket by itself.
        val url = hub.newBuilder()
            .addQueryParameter("id", connectionToken)
            .addQueryParameter("access_token", token)
            .build()
        val frames = Channel<String>(Channel.UNLIMITED)
        val opened = CompletableDeferred<Unit>()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                frames.trySend(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(NORMAL_CLOSURE, null)
                frames.close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                frames.close()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                opened.completeExceptionally(t)
                frames.close(t)
            }
        }
        val webSocket = socketClient.newWebSocket(Request.Builder().url(url).build(), listener)
        socket = webSocket
        withTimeout(CONNECT_TIMEOUT_MS) { opened.await() }
        webSocket.send(HANDSHAKE)

        val buffer = StringBuilder()
        var handshakeDone = false
        var lastSent = System.currentTimeMillis()
        var lastReceived = lastSent
        while (true) {
            val wait = (lastSent + PING_INTERVAL_MS - System.currentTimeMillis()).coerceAtLeast(1)
            val result = withTimeoutOrNull(wait) { frames.receiveCatching() }
            val time = System.currentTimeMillis()
            // The server closes a client silent for 30 s: a ping every 15 s, whatever arrives.
            if (time - lastSent >= PING_INTERVAL_MS) {
                webSocket.send(PING)
                lastSent = time
            }
            if (result == null) {
                if (time - lastReceived >= SERVER_TIMEOUT_MS) return handshakeDone
                continue
            }
            val frame = result.getOrNull() ?: return handshakeDone
            lastReceived = time
            buffer.append(frame)
            while (true) {
                val end = buffer.indexOf(SEPARATOR)
                if (end < 0) break
                val message = buffer.substring(0, end)
                buffer.delete(0, end + 1)
                if (!handshakeDone) {
                    val error = runCatching { NoxJson.parseToJsonElement(message).jsonObject["error"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                    if (error != null) return false
                    handshakeDone = true
                    connectedFlow.value = true
                    continue
                }
                if (!handle(message)) return true
            }
        }
    }

    /** Handles one message of the hub; false when the server closes the connection. */
    private fun handle(message: String): Boolean {
        val json = runCatching { NoxJson.parseToJsonElement(message).jsonObject }.getOrNull() ?: return true
        when (json["type"]?.jsonPrimitive?.intOrNull) {
            INVOCATION -> {
                val argument = json["arguments"]?.jsonArray?.firstOrNull() as? JsonObject
                when (json["target"]?.jsonPrimitive?.contentOrNull) {
                    "MessageReceived" -> signalFlow.tryEmit(RealtimeSignal.MessageReceived(guid(argument, "messageId")))
                    "TransferReceived" -> signalFlow.tryEmit(RealtimeSignal.TransferReceived(guid(argument, "transferId")))
                    "PreKeysLow" -> signalFlow.tryEmit(
                        RealtimeSignal.PreKeysLow(
                            argument?.get("x25519Available")?.jsonPrimitive?.intOrNull ?: 0,
                            argument?.get("kemAvailable")?.jsonPrimitive?.intOrNull ?: 0,
                        ),
                    )
                }
            }
            CLOSE -> return false
        }
        return true
    }

    private fun guid(argument: JsonObject?, name: String): UUID? =
        argument?.get(name)?.jsonPrimitive?.contentOrNull?.let { runCatching { parseGuid(it) }.getOrNull() }

    private suspend fun negotiate(hub: HttpUrl, token: String): String {
        val url = hub.newBuilder().addPathSegment("negotiate").addQueryParameter("negotiateVersion", "1").build()
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer $token")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        val response = api.httpClient.newCall(request).await()
        // Reading and closing the body touch the socket: never on the caller's thread, which can be the main one.
        return withContext(Dispatchers.IO) { response.use {
            if (!it.isSuccessful) throw IOException("Negotiate failed: ${it.code}")
            val json = NoxJson.parseToJsonElement(it.body.string()).jsonObject
            json["error"]?.jsonPrimitive?.contentOrNull?.let { error -> throw IOException(error) }
            val transports = json["availableTransports"]?.jsonArray?.mapNotNull { transport ->
                transport.jsonObject["transport"]?.jsonPrimitive?.contentOrNull
            }.orEmpty()
            if (transports.isNotEmpty() && "WebSockets" !in transports) throw IOException("WebSockets not available.")
            json["connectionToken"]?.jsonPrimitive?.contentOrNull
                ?: json["connectionId"]?.jsonPrimitive?.contentOrNull
                ?: throw IOException("Negotiate without connection id.")
        } }
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response)
            }
        })
    }

    companion object {
        const val HUB_PATH = "hubs/notifications"
        private const val SEPARATOR = '\u001e'
        private const val HANDSHAKE = "{\"protocol\":\"json\",\"version\":1}\u001e"
        private const val PING = "{\"type\":6}\u001e"
        private const val INVOCATION = 1
        private const val CLOSE = 7
        private const val NORMAL_CLOSURE = 1000
        private const val CONNECT_TIMEOUT_MS = 20_000L
        private const val PING_INTERVAL_MS = 15_000L
        private const val SERVER_TIMEOUT_MS = 35_000L
        private val DELAYS_SECONDS = longArrayOf(0, 2, 5, 10, 30)
    }
}
