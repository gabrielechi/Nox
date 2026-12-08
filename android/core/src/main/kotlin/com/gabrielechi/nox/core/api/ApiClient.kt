package com.gabrielechi.nox.core.api

import com.gabrielechi.nox.core.NetworkException
import com.gabrielechi.nox.core.NoxException
import com.gabrielechi.nox.core.json.NoxJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The signed-in account as returned by the server, plus the state that changes during the session. */
class ClientSession(
    val serverUrl: String,
    val username: String,
    @Volatile var jwt: String,
    val payloadSalt: ByteArray,
    @Volatile var encryptedKeyPayload: ByteArray,
    @Volatile var x25519PublicKey: ByteArray,
    @Volatile var ed25519PublicKey: ByteArray,
    @Volatile var vaultVersion: Long?,
)

/** A request refused by the server: localized explanation plus HTTP status and the server's own text. */
class ApiException(val statusCode: Int, key: String, vararg args: Any?, val serverMessage: String) :
    NoxException(key, *args) {
    val isUnauthorized get() = statusCode == 401

    /** 409 on a chat bundle: the recipient has no ML-KEM keys (NOX older than 4.0). */
    val isRecipientWithoutChat get() = statusCode == 409 && serverMessage.contains("does not support chat", ignoreCase = true)

    /** The server has no chat API (NOX server older than 4.0). */
    val isServerWithoutChat get() = statusCode == 404 && !serverMessage.contains("not found", ignoreCase = true)

    val isNotFoundOrGone get() = statusCode == 404 || statusCode == 409
}

/**
 * HTTP client of the NOX server API (same routes and error texts as the desktop clients). Every call is a suspend
 * function, cancellable, and runs its I/O off the caller's thread.
 */
class ApiClient(private val http: OkHttpClient = defaultHttpClient()) {
    @Volatile var serverUrl: String? = null
        private set

    @Volatile var jwt: String? = null
        private set

    private val base: HttpUrl get() = (serverUrl ?: throw NoxException("TheServerAddressIsRequired")).let { "$it/".toHttpUrlOrNull()!! }

    /** Expiry of the sign-in token (claim "exp"), null when unknown. */
    val jwtExpiresAt: Instant? get() = readJwtExpiry(jwt)

    val httpClient: OkHttpClient get() = http

    fun configureServer(url: String) {
        val normalized = normalizeServerUrl(url)
        if (normalized != serverUrl) serverUrl = normalized
    }

    fun clearAuthentication() {
        jwt = null
    }

    /** Used after a silent renewal of the sign-in. */
    fun setJwt(token: String) {
        jwt = token
    }

    // ------------------------------------------------------------ auth

    suspend fun checkHealth(serverUrl: String) {
        configureServer(serverUrl)
        send(get("api/health", auth = false), Operation.ConnectionCheck).discard()
    }

    suspend fun usernameExists(username: String): Boolean {
        val response = send(post("api/auth/username-exists", UsernameLookupRequest.serializer(), UsernameLookupRequest(username), auth = false),
            Operation.UsernameLookup, notFoundKey = "ThisServerDoesNotSupportUsername")
        return read(response, Boolean.serializer())
    }

    suspend fun login(serverUrl: String, username: String, password: String): ClientSession {
        configureServer(serverUrl)
        val response = read(
            send(post("api/auth/login", LoginRequest.serializer(), LoginRequest(username, password), auth = false), Operation.Login),
            LoginResponse.serializer(),
        )
        if (response.jwt.isBlank()) throw NoxException("TheServerReturnedAnInvalidSign")
        jwt = response.jwt
        return ClientSession(
            this.serverUrl!!, username, response.jwt, response.payloadSalt, response.encryptedKeyPayload,
            response.x25519PublicKey, response.ed25519PublicKey, response.vaultVersion,
        )
    }

    suspend fun register(serverUrl: String, request: RegisterRequest) {
        configureServer(serverUrl)
        send(post("api/auth/register", RegisterRequest.serializer(), request, auth = false), Operation.Registration).discard()
    }

    suspend fun currentUser(): CurrentUserResponse =
        read(send(get("api/auth/me"), Operation.CurrentUser), CurrentUserResponse.serializer())

    suspend fun updateVault(request: UpdateVaultRequest): VaultSaveResult = withContext(Dispatchers.IO) {
        await(put("api/auth/vault", UpdateVaultRequest.serializer(), request)).use {
            if (it.code == 409 && request.expectedVaultVersion != null) {
                val text = it.body.string()
                val conflict = runCatching { NoxJson.decodeFromString(VaultConflictResponse.serializer(), text) }.getOrNull()
                if (conflict != null && conflict.encryptedKeyPayload.isNotEmpty())
                    return@withContext VaultSaveResult(false, conflict.vaultVersion, conflict)
                throw error(it.code, text, Operation.VaultUpdate)
            }
            ensureSuccess(it, Operation.VaultUpdate)
            val version = if (it.code == 200) {
                runCatching { NoxJson.decodeFromString(UpdateVaultResponse.serializer(), it.body.string()).vaultVersion }.getOrNull()
            } else {
                null
            }
            VaultSaveResult(true, version, null)
        }
    }

    // ------------------------------------------------------------ prekeys

    suspend fun preKeyStatus(): PreKeyStatusResponse =
        read(send(get("api/prekeys/status"), Operation.PreKeyStatus), PreKeyStatusResponse.serializer())

    suspend fun uploadSignedPreKey(request: UploadSignedPreKeyRequest) =
        send(post("api/prekeys/signed", UploadSignedPreKeyRequest.serializer(), request), Operation.PreKeyUpload).discard()

    suspend fun uploadOneTimePreKeys(request: UploadOneTimePreKeysRequest) =
        send(post("api/prekeys/one-time", UploadOneTimePreKeysRequest.serializer(), request), Operation.PreKeyUpload).discard()

    suspend fun uploadKemOneTimePreKeys(request: UploadKemOneTimePreKeysRequest) =
        send(post("api/prekeys/kem/one-time", UploadKemOneTimePreKeysRequest.serializer(), request), Operation.KemPreKeyUpload).discard()

    suspend fun uploadKemLastResortPreKey(request: KemPreKeyDto) =
        send(put("api/prekeys/kem/last-resort", KemPreKeyDto.serializer(), request), Operation.KemPreKeyUpload).discard()

    suspend fun setMlDsaIdentityKey(publicKey: ByteArray) =
        send(put("api/prekeys/mldsa-identity", SetMlDsaIdentityKeyRequest.serializer(), SetMlDsaIdentityKeyRequest(publicKey)),
            Operation.PreKeyUpload).discard()

    suspend fun resetKemPreKeys(request: ResetKemPreKeysRequest) =
        send(put("api/prekeys/kem/reset", ResetKemPreKeysRequest.serializer(), request), Operation.KemPreKeyUpload).discard()

    suspend fun recoverIdentityBundle(request: RecoverIdentityBundleRequest) =
        send(put("api/prekeys/recover-bundle", RecoverIdentityBundleRequest.serializer(), request), Operation.IdentityRecovery).discard()

    /** Bundle of a chat recipient: ML-KEM prekey and ML-DSA signatures included. */
    suspend fun preKeyBundle(username: String): PreKeyBundleResponse {
        if (username.isBlank()) throw NoxException("EnterTheRecipientSUsernameAlt")
        val url = base.newBuilder().addPathSegments("api/users").addPathSegment(username.trim())
            .addPathSegment("prekey-bundle").addQueryParameter("pq", "true").addQueryParameter("mldsa", "true").build()
        return read(send(request(url).get().build(), Operation.ChatBundleRequest), PreKeyBundleResponse.serializer())
    }

    // ------------------------------------------------------------ chat

    suspend fun sendChatMessage(request: SendChatMessageRequest): SendChatMessageResponse =
        read(send(post("api/messages", SendChatMessageRequest.serializer(), request), Operation.MessageSend),
            SendChatMessageResponse.serializer())

    suspend fun pendingMessages(limit: Int = 100): List<PendingChatMessageResponse> =
        read(send(get("api/messages/pending?limit=$limit"), Operation.MessagePending),
            ListSerializer(PendingChatMessageResponse.serializer()))

    suspend fun acknowledgeMessages(ids: Collection<UUID>) {
        if (ids.isEmpty()) return
        send(post("api/messages/ack", AckChatMessagesRequest.serializer(), AckChatMessagesRequest(ids.toList())),
            Operation.MessageAck).discard()
    }

    // ------------------------------------------------------------ transfers

    suspend fun createTransfer(request: CreateTransferRequest): CreateTransferResponse =
        read(send(post("api/transfers", CreateTransferRequest.serializer(), request), Operation.TransferCreation),
            CreateTransferResponse.serializer())

    /** Uploads [length] bytes read from [open]; [onBytes] receives every chunk size written. */
    suspend fun uploadTransferFile(transferId: UUID, fileId: UUID, length: Long, open: () -> InputStream, onBytes: (Long) -> Unit) {
        val body = StreamingBody(length, open, onBytes)
        val call = longCall(request(base.resolve("api/transfers/$transferId/files/$fileId/content")!!).post(body).build())
        withContext(Dispatchers.IO) { ensureSuccess(await(call), Operation.FileUpload).close() }
    }

    suspend fun inbox(): List<TransferSummaryResponse> =
        read(send(get("api/transfers/inbox"), Operation.Inbox), ListSerializer(TransferSummaryResponse.serializer()))

    suspend fun transferDetail(transferId: UUID): TransferDetailResponse =
        read(send(get("api/transfers/$transferId"), Operation.TransferDetails), TransferDetailResponse.serializer())

    /** Streams the content of a file of a transfer into [process], on an I/O thread. */
    suspend fun <T> downloadTransferFile(transferId: UUID, fileId: UUID, process: (InputStream) -> T): T {
        val call = longCall(request(base.resolve("api/transfers/$transferId/files/$fileId/content")!!).get().build())
        return withContext(Dispatchers.IO) {
            ensureSuccess(await(call), Operation.FileDownload).use {
                try {
                    process(it.body.byteStream())
                } catch (e: IOException) {
                    coroutineContext.ensureActive()
                    if (e is NoxIoMarker) throw e
                    throw NetworkException(e is InterruptedIOException, e)
                }
            }
        }
    }

    suspend fun markTransferDownloaded(transferId: UUID) =
        send(post("api/transfers/$transferId/downloaded"), Operation.TransferCompletion).discard()

    suspend fun reportTransferTampered(transferId: UUID) =
        send(post("api/transfers/$transferId/tampered"), Operation.TamperingReport).discard()

    // ------------------------------------------------------------ plumbing

    private fun requireAuth(): String = jwt?.takeIf { it.isNotBlank() } ?: throw NoxException("YouAreNotSignedInSign")

    private fun request(url: HttpUrl, auth: Boolean = true): Request.Builder {
        val builder = Request.Builder().url(url).header("Accept", "application/json")
        if (auth) builder.header("Authorization", "Bearer ${requireAuth()}")
        return builder
    }

    private fun get(path: String, auth: Boolean = true): Request = request(base.resolve(path)!!, auth).get().build()

    private fun post(path: String): Request = request(base.resolve(path)!!).post(ByteArray(0).toRequestBody(null)).build()

    private fun <T> post(path: String, serializer: KSerializer<T>, value: T, auth: Boolean = true): Request =
        request(base.resolve(path)!!, auth).post(json(serializer, value)).build()

    private fun <T> put(path: String, serializer: KSerializer<T>, value: T): Request =
        request(base.resolve(path)!!).put(json(serializer, value)).build()

    private fun <T> json(serializer: KSerializer<T>, value: T): RequestBody =
        NoxJson.encodeToString(serializer, value).toRequestBody(JSON)

    private fun longCall(request: Request): Call =
        http.newBuilder().readTimeout(5, TimeUnit.MINUTES).writeTimeout(5, TimeUnit.MINUTES)
            .callTimeout(2, TimeUnit.HOURS).build().newCall(request)

    /**
     * Sends [request] and checks the answer. Everything that touches the response (an error body, closing it, which
     * reads what is left from the socket) happens on the I/O dispatcher: the callers can be on the main thread, where
     * Android forbids network reads (NetworkOnMainThreadException).
     */
    private suspend fun send(request: Request, operation: Operation, notFoundKey: String? = null): Response = withContext(Dispatchers.IO) {
        val response = await(http.newCall(request))
        if (notFoundKey != null && response.code == 404) {
            response.close()
            throw NoxException(notFoundKey)
        }
        ensureSuccess(response, operation)
    }

    /** Closes a response whose body is not needed, off the caller's thread (see [send]). */
    private suspend fun Response.discard() = withContext(Dispatchers.IO) { close() }

    private suspend fun await(request: Request): Response = await(http.newCall(request))

    private suspend fun await(call: Call): Response = try {
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    continuation.resume(response) { _, value, _ -> value.close() }
                }
            })
        }
    } catch (e: IOException) {
        if (e is NoxIoMarker) throw e
        throw NetworkException(e is InterruptedIOException, e)
    }

    private suspend fun <T> read(response: Response, serializer: KSerializer<T>): T = withContext(Dispatchers.IO) {
        val text = response.use {
            try {
                it.body.string()
            } catch (e: IOException) {
                throw NetworkException(e is InterruptedIOException, e)
            }
        }
        try {
            NoxJson.decodeFromString(serializer, text)
        } catch (e: SerializationException) {
            throw NoxException("TheServerReturnedInvalidData", cause = e)
        } catch (e: IllegalArgumentException) {
            throw NoxException("TheServerReturnedInvalidData", cause = e)
        }
    }

    private fun ensureSuccess(response: Response, operation: Operation): Response {
        if (response.isSuccessful) return response
        val text = response.use { runCatching { it.body.string() }.getOrDefault("") }
        throw error(response.code, text, operation)
    }

    private fun error(code: Int, serverMessage: String, operation: Operation): ApiException {
        val chat = operation in CHAT_OPERATIONS
        val key = when {
            code == 400 -> translateBadRequest(serverMessage)
            code == 401 && operation == Operation.Login -> "IncorrectUsernameOrPasswordAfterFive"
            code == 401 -> "YourSessionHasExpiredOrIs"
            code == 403 -> "YouDoNotHavePermissionTo"
            code == 404 && chat && !serverMessage.contains("not found", ignoreCase = true) -> "ServerDoesNotSupportChat"
            code == 404 && operation in BUNDLE_OPERATIONS -> "RecipientNotFoundOrMissingThe"
            code == 404 -> "TheRequestedResourceWasNotFound"
            code == 409 && operation == Operation.Registration -> "ThatUsernameIsAlreadyTaken"
            code == 409 && operation == Operation.ChatBundleRequest && serverMessage.contains("does not support chat", true) ->
                "RecipientMustUpdateNoxGeneric"
            code == 409 && operation == Operation.MessageSend && serverMessage.contains("mailbox is full", true) -> "RecipientMailboxFull"
            code == 409 -> "ThisOperationCannotBeCompletedIn"
            code == 413 && operation == Operation.MessageSend -> "ChatMessageTooLarge"
            code == 413 -> "TheFileOrRequestExceedsThe"
            code == 429 && operation == Operation.UsernameLookup -> "TooManyUsernameChecksTryAgain"
            code == 429 -> "TooManyRequestsTryAgainIn"
            code >= 500 -> "TheServerEncounteredAnErrorTry"
            else -> "OperationFailedHTTPStatus"
        }
        return ApiException(code, key, code, serverMessage = serverMessage)
    }

    private fun translateBadRequest(message: String): String = when {
        message.contains("Username is required", true) -> "UsernameIsRequiredAlt"
        message.contains("Password is required", true) -> "PasswordIsRequiredAlt"
        message.contains("at least 12", true) -> "ThePasswordMustContainAtLeast"
        message.contains("uppercase", true) -> "ThePasswordMustIncludeAnUppercase"
        message.contains("lowercase", true) -> "ThePasswordMustIncludeALowercase"
        message.contains("number", true) || message.contains("digit", true) -> "ThePasswordMustIncludeADigit"
        message.contains("special", true) || message.contains("non alphanumeric", true) -> "ThePasswordMustIncludeASpecial"
        else -> "InvalidRequest"
    }

    private enum class Operation {
        UsernameLookup, Login, Registration, ConnectionCheck, CurrentUser, PreKeyStatus, PreKeyUpload, KemPreKeyUpload,
        IdentityRecovery, VaultUpdate, ChatBundleRequest, MessageSend, MessagePending, MessageAck, TransferCreation,
        FileUpload, Inbox, TransferDetails, FileDownload, TransferCompletion, TamperingReport,
    }

    /** Request body read from a stream as it is sent, with progress. */
    private class StreamingBody(
        private val length: Long,
        private val open: () -> InputStream,
        private val onBytes: (Long) -> Unit,
    ) : RequestBody() {
        override fun contentType(): MediaType = OCTET_STREAM
        override fun contentLength(): Long = length
        override fun isOneShot(): Boolean = false
        override fun writeTo(sink: BufferedSink) {
            val buffer = ByteArray(64 * 1024)
            try {
                open().use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        sink.write(buffer, 0, read)
                        onBytes(read.toLong())
                    }
                }
            } catch (e: IOException) {
                // A local read error is not a network error: mark it so it is not reported as one.
                if (e is java.io.FileNotFoundException) throw LocalFileException(e)
                throw e
            }
        }
    }

    companion object {
        private val JSON: MediaType = "application/json; charset=utf-8".toMediaType()
        private val OCTET_STREAM: MediaType = "application/octet-stream".toMediaType()
        private val CHAT_OPERATIONS = setOf(
            Operation.MessageSend, Operation.MessagePending, Operation.MessageAck, Operation.ChatBundleRequest, Operation.KemPreKeyUpload,
        )
        private val BUNDLE_OPERATIONS = setOf(Operation.ChatBundleRequest, Operation.MessageSend)

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        /** "https://host[:port]" without trailing slash. Throws [NoxException] for an unusable address. */
        fun normalizeServerUrl(url: String): String {
            val trimmed = url.trim().trimEnd('/')
            if (trimmed.isEmpty()) throw NoxException("TheServerAddressIsRequired")
            val parsed = trimmed.toHttpUrlOrNull() ?: throw NoxException("InvalidServerAddress")
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty() || parsed.query != null || parsed.fragment != null)
                throw NoxException("InvalidServerAddress")
            return trimmed
        }

        fun readJwtExpiry(token: String?): Instant? {
            val parts = token?.split('.') ?: return null
            if (parts.size < 2) return null
            return try {
                val payload = Base64.getUrlDecoder().decode(parts[1].trimEnd('='))
                val exp = NoxJson.parseToJsonElement(payload.decodeToString()).jsonObject["exp"]?.jsonPrimitive?.longOrNull
                exp?.let(Instant::ofEpochSecond)
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** I/O failures that are about local files, not about the network. */
internal interface NoxIoMarker

internal class LocalFileException(cause: IOException) : IOException(cause.message, cause), NoxIoMarker
