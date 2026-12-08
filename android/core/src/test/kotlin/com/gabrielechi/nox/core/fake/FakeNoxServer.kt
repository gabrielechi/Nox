package com.gabrielechi.nox.core.fake

import com.gabrielechi.nox.core.api.AckChatMessagesRequest
import com.gabrielechi.nox.core.api.CreateTransferFileResponse
import com.gabrielechi.nox.core.api.CreateTransferRequest
import com.gabrielechi.nox.core.api.CreateTransferResponse
import com.gabrielechi.nox.core.api.CurrentUserResponse
import com.gabrielechi.nox.core.api.KemPreKeyDto
import com.gabrielechi.nox.core.api.LoginRequest
import com.gabrielechi.nox.core.api.LoginResponse
import com.gabrielechi.nox.core.api.OneTimePreKeyDto
import com.gabrielechi.nox.core.api.PendingChatMessageResponse
import com.gabrielechi.nox.core.api.PreKeyBundleResponse
import com.gabrielechi.nox.core.api.PreKeyStatusResponse
import com.gabrielechi.nox.core.api.RecoverIdentityBundleRequest
import com.gabrielechi.nox.core.api.RegisterRequest
import com.gabrielechi.nox.core.api.ResetKemPreKeysRequest
import com.gabrielechi.nox.core.api.SendChatMessageRequest
import com.gabrielechi.nox.core.api.SendChatMessageResponse
import com.gabrielechi.nox.core.api.SetMlDsaIdentityKeyRequest
import com.gabrielechi.nox.core.api.TransferDetailResponse
import com.gabrielechi.nox.core.api.TransferFileResponse
import com.gabrielechi.nox.core.api.TransferSummaryResponse
import com.gabrielechi.nox.core.api.UpdateVaultRequest
import com.gabrielechi.nox.core.api.UpdateVaultResponse
import com.gabrielechi.nox.core.api.UploadKemOneTimePreKeysRequest
import com.gabrielechi.nox.core.api.UploadOneTimePreKeysRequest
import com.gabrielechi.nox.core.api.UploadSignedPreKeyRequest
import com.gabrielechi.nox.core.api.UsernameLookupRequest
import com.gabrielechi.nox.core.api.VaultConflictResponse
import com.gabrielechi.nox.core.json.NoxJson
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * An in-memory NOX server with the routes and the rules the client relies on (claims of one-time prekeys, last-resort
 * ML-KEM key, vault versions, mailbox, transfers). Enough to run two real clients against each other in a test.
 */
class FakeNoxServer : AutoCloseable {
    private val server = MockWebServer()
    private val lock = Any()
    private val users = LinkedHashMap<String, User>()
    private val tokens = HashMap<String, String>()
    private val messages = ArrayList<Message>()
    private val transfers = LinkedHashMap<UUID, Transfer>()

    /** The next acknowledgement fails with 500 (a crash between storing and confirming). */
    @Volatile var failNextAck = false

    val url: String get() = server.url("/").toString().trimEnd('/')

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = try {
                synchronized(lock) { route(request) }
            } catch (e: Exception) {
                text(500, "Server error: ${e.message}")
            }
        }
        server.start()
    }

    override fun close() = server.close()

    // ------------------------------------------------------------------ test helpers

    fun pendingCount(username: String): Int = synchronized(lock) { messages.count { it.recipient.equals(username, true) } }

    fun availableOneTimePreKeys(username: String): Int = synchronized(lock) { user(username).oneTime.count { !it.claimed } }

    fun availableKemPreKeys(username: String): Int = synchronized(lock) { user(username).kem.count { !it.lastResort && !it.claimed } }

    fun vaultVersion(username: String): Long = synchronized(lock) { user(username).vaultVersion }

    /** Flips one byte of every stored file of [transferId]. */
    fun corruptTransfer(transferId: UUID) = synchronized(lock) {
        transfers.getValue(transferId).files.forEach { file -> file.content?.let { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() } }
    }

    /** An attacker (or a broken server) publishes other identity keys for [username]. */
    fun replacePublishedKeys(username: String, x25519: ByteArray, ed25519: ByteArray) = synchronized(lock) {
        user(username).x25519 = x25519
        user(username).ed25519 = ed25519
    }

    fun hasTransfer(transferId: UUID): Boolean = synchronized(lock) { transferId in transfers }

    // ------------------------------------------------------------------ routing

    private fun route(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath.trimEnd('/')
        val segments = path.split('/').filter { it.isNotEmpty() }
        val method = request.method
        if (path == "/api/health") return json(200, "{}")
        if (path == "/api/auth/username-exists" && method == "POST") {
            val name = read(request, UsernameLookupRequest.serializer()).username
            return json(200, NoxJson.encodeToString(Boolean.serializer(), users.containsKey(name.lowercase())))
        }
        if (path == "/api/auth/register" && method == "POST") return register(read(request, RegisterRequest.serializer()))
        if (path == "/api/auth/login" && method == "POST") return login(read(request, LoginRequest.serializer()))

        val user = authenticate(request) ?: return text(401, "Unauthorized")
        return when {
            path == "/api/auth/me" -> json(CurrentUserResponse.serializer(), CurrentUserResponse(user.name, user.salt, user.vault, user.x25519, user.ed25519, user.vaultVersion))
            path == "/api/auth/vault" && method == "PUT" -> updateVault(user, read(request, UpdateVaultRequest.serializer()))
            path == "/api/prekeys/status" -> json(PreKeyStatusResponse.serializer(), status(user))
            path == "/api/prekeys/signed" -> read(request, UploadSignedPreKeyRequest.serializer()).let {
                user.signed = Signed(it.keyId, it.publicKey, it.signature, it.mlDsaSignature, Instant.now())
                ok()
            }
            path == "/api/prekeys/one-time" -> read(request, UploadOneTimePreKeysRequest.serializer()).let { upload ->
                if (upload.keys.size !in 25..100) return text(400, "At least 25 one-time prekeys are required.")
                upload.keys.forEach { user.oneTime += OneTime(it.keyId, it.publicKey) }
                ok()
            }
            path == "/api/prekeys/kem/one-time" -> read(request, UploadKemOneTimePreKeysRequest.serializer()).let { upload ->
                upload.keys.forEach { user.kem += Kem(it, lastResort = false) }
                ok()
            }
            path == "/api/prekeys/kem/last-resort" -> read(request, KemPreKeyDto.serializer()).let {
                user.kem.removeAll { key -> key.lastResort }
                user.kem += Kem(it, lastResort = true)
                ok()
            }
            path == "/api/prekeys/mldsa-identity" -> read(request, SetMlDsaIdentityKeyRequest.serializer()).let {
                if (user.mlDsa != null && !user.mlDsa.contentEquals(it.publicKey)) return text(409, "A different ML-DSA identity key is already set.")
                user.mlDsa = it.publicKey
                ok()
            }
            path == "/api/prekeys/kem/reset" -> read(request, ResetKemPreKeysRequest.serializer()).let { reset ->
                user.kem.clear()
                user.kem += Kem(reset.lastResort, lastResort = true)
                reset.oneTimeKeys.forEach { user.kem += Kem(it, lastResort = false) }
                ok()
            }
            path == "/api/prekeys/recover-bundle" -> recover(user, read(request, RecoverIdentityBundleRequest.serializer()))
            segments.size == 4 && segments[1] == "users" && segments[3] == "prekey-bundle" ->
                bundle(segments[2], request.url.queryParameter("mldsa") == "true")
            path == "/api/messages" && method == "POST" -> send(user, read(request, SendChatMessageRequest.serializer()))
            path == "/api/messages/pending" -> {
                val limit = request.url.queryParameter("limit")?.toIntOrNull() ?: 100
                val list = messages.filter { it.recipient == user.name }.take(limit)
                    .map { PendingChatMessageResponse(it.id, it.sender, it.header, it.ciphertext, it.createdAt) }
                json(ListSerializer(PendingChatMessageResponse.serializer()), list)
            }
            path == "/api/messages/ack" -> {
                if (failNextAck) {
                    failNextAck = false
                    return text(500, "Simulated failure")
                }
                val ids = read(request, AckChatMessagesRequest.serializer()).messageIds.toSet()
                messages.removeAll { it.recipient == user.name && it.id in ids }
                ok()
            }
            path == "/api/transfers" && method == "POST" -> createTransfer(user, read(request, CreateTransferRequest.serializer()))
            path == "/api/transfers/inbox" -> json(
                ListSerializer(TransferSummaryResponse.serializer()),
                transfers.values.filter { it.recipient == user.name && !it.chat && !it.downloaded }
                    .map { TransferSummaryResponse(it.id, it.sender, it.createdAt, it.expiresAt, it.files.size) },
            )
            segments.size >= 3 && segments[1] == "transfers" -> transfer(user, segments, method, request)
            else -> text(404, "Not found")
        }
    }

    private fun register(request: RegisterRequest): MockResponse {
        val key = request.username.lowercase()
        if (users.containsKey(key)) return text(409, "Username already exists.")
        users[key] = User(request.username, request.password, request.payloadSalt, request.encryptedKeyPayload, request.x25519PublicKey, request.ed25519PublicKey, request.mlDsaPublicKey)
        return ok()
    }

    private fun login(request: LoginRequest): MockResponse {
        val user = users[request.username.lowercase()]
        if (user == null || user.password != request.password) return text(401, "Invalid username or password.")
        val token = jwt(user.name)
        tokens[token] = user.name.lowercase()
        return json(LoginResponse.serializer(), LoginResponse(token, user.salt, user.vault, user.x25519, user.ed25519, user.vaultVersion))
    }

    private fun authenticate(request: RecordedRequest): User? {
        val token = request.headers["Authorization"]?.removePrefix("Bearer ") ?: return null
        return tokens[token]?.let(users::get)
    }

    private fun updateVault(user: User, request: UpdateVaultRequest): MockResponse {
        val expected = request.expectedVaultVersion
        if (expected != null && expected != user.vaultVersion)
            return json(409, NoxJson.encodeToString(VaultConflictResponse.serializer(), VaultConflictResponse(user.vaultVersion, user.vault)))
        user.vault = request.encryptedKeyPayload
        user.vaultVersion++
        return json(UpdateVaultResponse.serializer(), UpdateVaultResponse(user.vaultVersion))
    }

    private fun status(user: User): PreKeyStatusResponse {
        val oneTime = user.oneTime.filter { !it.claimed }.sortedBy { it.keyId }
        val kem = user.kem.filter { !it.lastResort && !it.claimed }.sortedBy { it.dto.keyId }
        val lastResort = user.kem.firstOrNull { it.lastResort }
        return PreKeyStatusResponse(
            hasSignedPreKey = user.signed != null,
            signedPreKeyId = user.signed?.keyId,
            signedPreKeyCreatedAtUtc = user.signed?.createdAt,
            signedPreKeyExpiresAtUtc = user.signed?.createdAt?.plus(Duration.ofDays(30)),
            availableOneTimePreKeys = oneTime.size,
            availableOneTimePreKeyDetails = oneTime.map { OneTimePreKeyDto(it.keyId, it.publicKey) },
            availableKemOneTimePreKeys = kem.size,
            availableKemOneTimePreKeyIds = kem.map { it.dto.keyId },
            hasLastResortKemPreKey = lastResort != null,
            lastResortKemPreKeyId = lastResort?.dto?.keyId,
            supportsMlDsa = true,
            mlDsaIdentityPublicKey = user.mlDsa,
            signedPreKeyHasMlDsaSignature = user.signed?.mlDsaSignature != null,
            kemPreKeysWithoutMlDsaSignature = user.kem.count { (it.lastResort || !it.claimed) && it.dto.mlDsaSignature == null },
        )
    }

    private fun recover(user: User, request: RecoverIdentityBundleRequest): MockResponse {
        if (request.password != user.password) return text(401, "Invalid password.")
        user.x25519 = request.x25519IdentityPublicKey
        user.ed25519 = request.ed25519IdentityPublicKey
        user.mlDsa = request.mlDsaIdentityPublicKey
        user.vault = request.encryptedKeyPayload
        user.vaultVersion++
        user.signed = Signed(request.signedPreKeyId, request.signedPreKeyPublicKey, request.signedPreKeySignature, request.signedPreKeyMlDsaSignature, Instant.now())
        user.oneTime.clear()
        request.oneTimePreKeys.forEach { user.oneTime += OneTime(it.keyId, it.publicKey) }
        user.kem.clear()
        request.kemLastResortPreKey?.let { user.kem += Kem(it, lastResort = true) }
        request.kemOneTimePreKeys?.forEach { user.kem += Kem(it, lastResort = false) }
        return ok()
    }

    private fun bundle(name: String, mlDsa: Boolean): MockResponse {
        val recipient = users[name.lowercase()] ?: return text(404, "User not found.")
        val signed = recipient.signed ?: return text(409, "Recipient has no signed prekey.")
        if (mlDsa && (recipient.mlDsa == null || signed.mlDsaSignature == null)) return text(409, RECIPIENT_WITHOUT_CHAT)
        val kem = recipient.kem.firstOrNull { !it.lastResort && !it.claimed && (!mlDsa || it.dto.mlDsaSignature != null) }?.also { it.claimed = true }
            ?: recipient.kem.lastOrNull { it.lastResort && (!mlDsa || it.dto.mlDsaSignature != null) }
            ?: return text(409, RECIPIENT_WITHOUT_CHAT)
        val oneTime = recipient.oneTime.firstOrNull { !it.claimed }?.also { it.claimed = true }
        return json(
            PreKeyBundleResponse.serializer(),
            PreKeyBundleResponse(
                recipient.id, recipient.name, recipient.x25519, recipient.ed25519,
                signed.keyId, signed.publicKey, signed.signature,
                oneTime?.keyId, oneTime?.publicKey,
                kem.dto.keyId, kem.dto.publicKey, kem.dto.signature, kem.lastResort,
                recipient.mlDsa, signed.mlDsaSignature, kem.dto.mlDsaSignature,
            ),
        )
    }

    private fun send(user: User, request: SendChatMessageRequest): MockResponse {
        val recipient = users[request.recipientUsername.lowercase()] ?: return text(404, "Recipient not found.")
        if (request.ciphertext.size > 65536) return text(413, "Message too large.")
        val message = Message(UUID.randomUUID(), recipient.name, user.name, request.header, request.ciphertext, Instant.now())
        messages += message
        return json(SendChatMessageResponse.serializer(), SendChatMessageResponse(message.id, message.createdAt))
    }

    private fun createTransfer(user: User, request: CreateTransferRequest): MockResponse {
        val recipient = users[request.recipientUsername.lowercase()] ?: return text(404, "Recipient not found.")
        val id = UUID.randomUUID()
        val files = request.files.map { TransferFile(UUID.randomUUID(), it.fileIndex, it.fileHeader, it.ciphertextLength) }
        val now = Instant.now()
        transfers[id] = Transfer(id, user.name, recipient.name, request.x3dhHeader, files, request.isChatAttachment, now, now + Duration.ofHours(24))
        return json(
            CreateTransferResponse.serializer(),
            CreateTransferResponse(id, now + Duration.ofHours(24), files.map { CreateTransferFileResponse(it.id, it.index, "/api/transfers/$id/files/${it.id}/content") }),
        )
    }

    private fun transfer(user: User, segments: List<String>, method: String, request: RecordedRequest): MockResponse {
        val id = runCatching { UUID.fromString(segments[2]) }.getOrNull() ?: return text(404, "Transfer not found.")
        val transfer = transfers[id] ?: return text(404, "Transfer not found.")
        if (user.name != transfer.recipient && user.name != transfer.sender) return text(404, "Transfer not found.")
        return when {
            segments.size == 3 -> json(
                TransferDetailResponse.serializer(),
                TransferDetailResponse(
                    transfer.id, transfer.sender, users.getValue(transfer.sender.lowercase()).x25519, users.getValue(transfer.sender.lowercase()).ed25519,
                    transfer.header, transfer.createdAt, transfer.expiresAt,
                    transfer.files.map { TransferFileResponse(it.id, it.index, it.header, it.length, it.content != null, "") },
                ),
            )
            segments.size == 4 && segments[3] == "downloaded" -> {
                transfer.downloaded = true
                ok()
            }
            segments.size == 4 && segments[3] == "tampered" -> {
                transfers.remove(id)
                ok()
            }
            segments.size == 6 && segments[3] == "files" && segments[5] == "content" -> {
                val file = transfer.files.firstOrNull { it.id.toString() == segments[4] } ?: return text(404, "File not found.")
                if (method == "POST") {
                    val bytes = request.body?.toByteArray() ?: ByteArray(0)
                    if (bytes.size.toLong() != file.length) return text(400, "Length mismatch.")
                    file.content = bytes
                    ok()
                } else {
                    val content = file.content ?: return text(409, "Not uploaded.")
                    MockResponse.Builder().code(200).setHeader("Content-Type", "application/octet-stream").body(Buffer().write(content)).build()
                }
            }
            else -> text(404, "Not found")
        }
    }

    // ------------------------------------------------------------------ plumbing

    private fun <T> read(request: RecordedRequest, serializer: KSerializer<T>): T =
        NoxJson.decodeFromString(serializer, request.body?.utf8() ?: "")

    private fun <T> json(serializer: KSerializer<T>, value: T): MockResponse = json(200, NoxJson.encodeToString(serializer, value))

    private fun json(code: Int, body: String) =
        MockResponse.Builder().code(code).setHeader("Content-Type", "application/json").body(body).build()

    private fun text(code: Int, body: String) =
        MockResponse.Builder().code(code).setHeader("Content-Type", "text/plain").body(body).build()

    private fun ok() = json(200, "{}")

    private fun user(name: String) = users.getValue(name.lowercase())

    private fun jwt(name: String): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val header = encoder.encodeToString("""{"alg":"none"}""".toByteArray())
        val payload = encoder.encodeToString("""{"sub":"$name","exp":${Instant.now().plus(Duration.ofHours(1)).epochSecond},"n":"${UUID.randomUUID()}"}""".toByteArray())
        return "$header.$payload.signature"
    }

    private class User(
        val name: String,
        val password: String,
        val salt: ByteArray,
        var vault: ByteArray,
        var x25519: ByteArray,
        var ed25519: ByteArray,
        var mlDsa: ByteArray?,
    ) {
        val id: UUID = UUID.randomUUID()
        var vaultVersion = 1L
        var signed: Signed? = null
        val oneTime = ArrayList<OneTime>()
        val kem = ArrayList<Kem>()
    }

    private class Signed(val keyId: Int, val publicKey: ByteArray, val signature: ByteArray, val mlDsaSignature: ByteArray?, val createdAt: Instant)

    private class OneTime(val keyId: Int, val publicKey: ByteArray, var claimed: Boolean = false)

    private class Kem(val dto: KemPreKeyDto, val lastResort: Boolean, var claimed: Boolean = false)

    private class Message(val id: UUID, val recipient: String, val sender: String, val header: ByteArray, val ciphertext: ByteArray, val createdAt: Instant)

    private class Transfer(
        val id: UUID,
        val sender: String,
        val recipient: String,
        val header: ByteArray,
        val files: List<TransferFile>,
        val chat: Boolean,
        val createdAt: Instant,
        val expiresAt: Instant,
        var downloaded: Boolean = false,
    )

    private class TransferFile(val id: UUID, val index: Int, val header: ByteArray, val length: Long, var content: ByteArray? = null)

    private companion object {
        const val RECIPIENT_WITHOUT_CHAT = "Recipient does not support chat yet."
    }
}
