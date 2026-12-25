package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.NoxException
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.api.ApiException
import com.gabrielechi.nox.core.api.CreateTransferFileRequest
import com.gabrielechi.nox.core.api.CreateTransferRequest
import com.gabrielechi.nox.core.api.CreateTransferResponse
import com.gabrielechi.nox.core.api.PreKeyBundleResponse
import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.crypto.CryptoFailure
import com.gabrielechi.nox.core.crypto.FileKeys
import com.gabrielechi.nox.core.crypto.FileMetadata
import com.gabrielechi.nox.core.crypto.KemPreKeyKind
import com.gabrielechi.nox.core.crypto.Pqxdh
import com.gabrielechi.nox.core.crypto.PqxdhBundle
import com.gabrielechi.nox.core.crypto.RecipientKeys
import com.gabrielechi.nox.core.crypto.SenderIdentity
import com.gabrielechi.nox.core.crypto.X3dh
import com.gabrielechi.nox.core.vault.IdentityKeys
import com.gabrielechi.nox.core.vault.KemPreKeyState
import com.gabrielechi.nox.core.vault.OneTimePreKeyState
import com.gabrielechi.nox.core.vault.SignedPreKeyState
import com.gabrielechi.nox.core.vault.UserKeyPayload
import com.gabrielechi.nox.core.vault.VaultSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import com.gabrielechi.nox.core.crypto.Zktf
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import kotlin.coroutines.coroutineContext

enum class ChatUnavailableReason {
    /** The server is older than NOX 5.0. */
    ServerOutdated,

    /** The other person still uses an older NOX (no ML-KEM or ML-DSA keys). */
    RecipientOutdated,
}

class ChatUnavailableException(val reason: ChatUnavailableReason, val username: String) : NoxException(
    if (reason == ChatUnavailableReason.ServerOutdated) "ServerDoesNotSupportChat" else "RecipientMustUpdateNox",
    username,
)

/** The keys of the other person differ from the trusted ones: nothing is sent until they are verified. */
class ChatIdentityChangedException(val username: String) : NoxException("ChatIdentityChanged", username)

/** Root key of a transfer on the sending side, with the header to store on the server. */
class TransferSenderSecret(val rootKey: ByteArray, val contextId: UUID, val serializedHeader: ByteArray)

/** Root key of a received transfer and the one-time prekeys it used (removed after the download). */
class TransferRecipientSecret(
    val rootKey: ByteArray,
    val contextId: UUID,
    val oneTimePreKey: OneTimePreKeyState?,
    val kemOneTimePreKey: KemPreKeyState?,
)

/** Sender written in a transfer header: name, identity keys and header version (1 = X3DH, 2, 3 = PQXDH). */
class TransferSender(val username: String, val x25519: ByteArray, val ed25519: ByteArray, val mlDsa: ByteArray?, val version: Int)

/**
 * Key agreement of chat messages and attachments. NOX 5.0 sends only with PQXDH and hybrid signatures (header
 * version 3): the recipient needs an ML-DSA-65 identity key and both prekeys signed with it. Received transfers stay
 * readable in every version (1 = X3DH of NOX 3.x, 2 = PQXDH of NOX 4.x, 3), so attachments that arrived before an
 * update can still be downloaded; whether to trust an older sender is decided by the chat.
 */
object TransferKeyExchange {
    /**
     * Keys of the recipient: identity, signed prekey, a claimed ML-KEM prekey and the ML-DSA-65 signatures. A
     * recipient without them or a server older than 5.0 gives [ChatUnavailableException].
     */
    suspend fun bundle(api: ApiClient, username: String): PreKeyBundleResponse {
        val bundle = try {
            api.preKeyBundle(username)
        } catch (e: ApiException) {
            if (e.isRecipientWithoutChat) throw ChatUnavailableException(ChatUnavailableReason.RecipientOutdated, username)
            throw e
        }
        // A server older than NOX 5.0 ignores ?mldsa=true and answers without the ML-DSA key and signatures.
        if (!supportsPostQuantum(bundle) || !IdentityKeys.hasMlDsa(bundle))
            throw ChatUnavailableException(ChatUnavailableReason.ServerOutdated, username)
        return bundle
    }

    fun supportsPostQuantum(bundle: PreKeyBundleResponse): Boolean =
        bundle.kemPreKeyId != null && bundle.kemPreKeyPublicKey != null && bundle.kemPreKeySignature != null

    fun toPqxdhBundle(bundle: PreKeyBundleResponse): PqxdhBundle {
        if (!supportsPostQuantum(bundle) || !IdentityKeys.hasMlDsa(bundle))
            throw ChatUnavailableException(ChatUnavailableReason.RecipientOutdated, bundle.username)
        return PqxdhBundle(
            bundle.username, bundle.x25519IdentityPublicKey, bundle.ed25519IdentityPublicKey,
            bundle.signedPreKeyId, bundle.signedPreKeyPublicKey, bundle.signedPreKeySignature,
            bundle.oneTimePreKeyId, bundle.oneTimePreKeyPublicKey,
            bundle.kemPreKeyId!!, bundle.kemPreKeyPublicKey!!, bundle.kemPreKeySignature!!,
            if (bundle.kemPreKeyIsLastResort == true) KemPreKeyKind.LastResort else KemPreKeyKind.OneTime,
            bundle.mlDsaIdentityPublicKey, bundle.signedPreKeyMlDsaSignature, bundle.kemPreKeyMlDsaSignature,
        )
    }

    fun senderIdentity(username: String, vault: UserKeyPayload): SenderIdentity = SenderIdentity(
        username, vault.x25519IdentityPrivateKey, vault.x25519IdentityPublicKey, vault.ed25519IdentityPublicKey,
        IdentityKeys.mlDsaPublicKey(vault),
    )

    fun createSenderSecret(bundle: PreKeyBundleResponse, senderUsername: String, vault: UserKeyPayload): TransferSenderSecret {
        val secret = Pqxdh.createSenderSecret(senderIdentity(senderUsername, vault), toPqxdhBundle(bundle))
        return TransferSenderSecret(secret.rootKey, secret.header.messageId, secret.serializedHeader)
    }

    /** The sender named in a transfer header, or null when the header is unreadable. */
    fun readSender(serializedHeader: ByteArray): TransferSender? = try {
        val version = Pqxdh.headerVersion(serializedHeader)
        if (Pqxdh.isSupportedVersion(version)) {
            val header = Pqxdh.parseHeader(serializedHeader)
            TransferSender(header.senderUsername, header.senderX25519IdentityPublicKey, header.senderEd25519IdentityPublicKey,
                header.senderMlDsaIdentityPublicKey, header.version)
        } else {
            val header = X3dh.parseHeader(serializedHeader)
            TransferSender(header.senderUsername, header.senderX25519IdentityPublicKey, header.senderEd25519IdentityPublicKey, null, X3dh.HEADER_VERSION)
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Root key of a received transfer, from the private keys of the vault named by its header. */
    fun createRecipientSecret(serializedHeader: ByteArray, recipientUsername: String, vault: UserKeyPayload): TransferRecipientSecret {
        if (Pqxdh.isSupportedVersion(Pqxdh.headerVersion(serializedHeader))) {
            val header = Pqxdh.parseHeader(serializedHeader)
            val signed = signedPreKey(vault, header.recipientSignedPreKeyId)
            val oneTime = oneTimePreKey(vault, header.recipientOneTimePreKeyId)
            val kem = kemPreKey(vault, header.recipientKemPreKeyKind, header.recipientKemPreKeyId)
                ?: throw NoxException("TheKemPreKeyUsedForThisTransfer")
            val rootKey = Pqxdh.createRecipientSecret(recipientKeys(recipientUsername, vault, signed, oneTime, kem, header.version), header)
            return TransferRecipientSecret(rootKey, header.messageId, oneTime, kem.takeIf { header.recipientKemPreKeyKind == KemPreKeyKind.OneTime })
        }
        val header = X3dh.parseHeader(serializedHeader)
        val signed = signedPreKey(vault, header.recipientSignedPreKeyId)
        val oneTime = oneTimePreKey(vault, header.recipientOneTimePreKeyId)
        val rootKey = X3dh.createRecipientSecret(vault.x25519IdentityPrivateKey, signed.privateKey, oneTime?.privateKey, header)
        return TransferRecipientSecret(rootKey, header.transferContextId, oneTime, null)
    }

    internal fun recipientKeys(
        username: String,
        vault: UserKeyPayload,
        signed: SignedPreKeyState,
        oneTime: OneTimePreKeyState?,
        kem: KemPreKeyState,
        headerVersion: Int,
    ) = RecipientKeys(
        username, vault.x25519IdentityPrivateKey, vault.x25519IdentityPublicKey, vault.ed25519IdentityPublicKey,
        if (headerVersion == Pqxdh.ML_DSA_HEADER_VERSION) IdentityKeys.mlDsaPublicKey(vault) else null,
        signed.privateKey, oneTime?.privateKey, kem.privateKey,
    )

    internal fun kemPreKey(vault: UserKeyPayload, kind: KemPreKeyKind, keyId: Int): KemPreKeyState? =
        if (kind == KemPreKeyKind.OneTime) vault.kemOneTimePreKeys.firstOrNull { it.keyId == keyId }
        else vault.kemLastResortPreKey?.takeIf { it.keyId == keyId } ?: vault.previousKemLastResortPreKeys.firstOrNull { it.keyId == keyId }

    internal fun findSignedPreKey(vault: UserKeyPayload, keyId: Int): SignedPreKeyState? =
        vault.signedPreKey?.takeIf { it.keyId == keyId } ?: vault.previousSignedPreKeys.firstOrNull { it.keyId == keyId }

    private fun signedPreKey(vault: UserKeyPayload, keyId: Int): SignedPreKeyState =
        findSignedPreKey(vault, keyId) ?: throw NoxException("TheSignedPreKeyUsedFor")

    private fun oneTimePreKey(vault: UserKeyPayload, keyId: Int?): OneTimePreKeyState? =
        keyId?.let { id -> vault.oneTimePreKeys.firstOrNull { it.keyId == id } ?: throw NoxException("TheOneTimePreKeyUsed") }

    /**
     * Removes from the vault the one-time prekeys used by a transfer (after the download, or after reporting it as
     * tampered). The caller saves the vault. Returns true when something was removed.
     */
    fun consumeOneTimeKeys(vault: UserKeyPayload, secret: TransferRecipientSecret, session: VaultSession?): Boolean {
        var changed = false
        secret.oneTimePreKey?.let { key ->
            if (vault.oneTimePreKeys.remove(key)) {
                Bytes.wipe(key.privateKey)
                session?.markOneTimePreKeyConsumed(key.keyId)
                changed = true
            }
        }
        secret.kemOneTimePreKey?.let { key ->
            if (vault.kemOneTimePreKeys.remove(key)) {
                Bytes.wipe(key.privateKey)
                session?.markKemPreKeyConsumed(key.keyId)
                changed = true
            }
        }
        return changed
    }
}

/**
 * Attachments of the chat: encrypted file transfers (PQXDH, ZKTF chunks, 24 h on the server), marked as chat
 * attachments so the inbox of NOX 3.x clients does not list them.
 */
class ChatTransfers(private val api: ApiClient, private val storage: AttachmentStorage) {

    /** Bytes counted while sending: the files read to encrypt them, then the encrypted files uploaded. */
    fun totalUploadBytes(files: List<OutgoingFile>): Long =
        files.sumOf { it.length + TransferProgress.ciphertextLength(it.length) }

    suspend fun upload(
        bundle: PreKeyBundleResponse,
        secret: TransferSenderSecret,
        files: List<OutgoingFile>,
        progress: TransferProgress,
    ): CreateTransferResponse {
        val work = storage.workDirectory.apply { mkdirs() }
        val encrypted = ArrayList<EncryptedFile>(files.size)
        try {
            withContext(Dispatchers.IO) {
                files.forEachIndexed { index, file ->
                    coroutineContext.ensureActive()
                    val keys = FileKeys.derive(secret.rootKey, secret.contextId, index)
                    try {
                        val temporary = File.createTempFile("nox-upload-", ".zktf", work)
                        encrypted += EncryptedFile(index, temporary, ByteArray(0))
                        val plaintextLength = FileOutputStream(temporary).buffered(BUFFER).use { output ->
                            file.open().use { input -> Zktf.encrypt(CountingInputStream(input, progress), output, keys.contentKey) }
                        }
                        val metadata = FileMetadata(safeFileName(file.name), plaintextLength, null, file.lastModifiedUtc)
                            .protect(keys.metadataKey)
                        encrypted[encrypted.lastIndex] = EncryptedFile(index, temporary, metadata)
                    } finally {
                        keys.wipe()
                    }
                }
            }

            val created = api.createTransfer(
                CreateTransferRequest(
                    recipientUsername = bundle.username,
                    x3dhHeader = secret.serializedHeader,
                    files = encrypted.map { CreateTransferFileRequest(it.index, it.header, it.file.length()) },
                    isChatAttachment = true,
                ),
            )
            for (file in encrypted) {
                val serverFile = created.files.single { it.fileIndex == file.index }
                api.uploadTransferFile(created.transferId, serverFile.fileId, file.file.length(), { file.file.inputStream() }) { progress.add(it) }
            }
            return created
        } finally {
            encrypted.forEach { it.file.delete() }
        }
    }

    /**
     * Downloads, decrypts and verifies every file of a transfer, then publishes them in [storage]. The one-time
     * prekeys used by the sender are removed from the vault (the caller saves it). Returns the saved references.
     */
    suspend fun download(transferId: UUID, username: String, vault: VaultSession, progress: TransferProgress): List<String> {
        val staging = File(storage.workDirectory, ".nox-download-${UUID.randomUUID().toString().replace("-", "")}")
        staging.mkdirs()
        try {
            val staged = ArrayList<Pair<File, String>>()
            return receive(
                transferId, username, vault, progress,
                receive = { input, metadata, contentKey ->
                    val target = File(staging, "${staged.size}.plaintext")
                    val length = FileOutputStream(target).buffered(BUFFER).use { output -> Zktf.decrypt(input, output, contentKey) }
                    // An end at a chunk boundary must not turn a truncated file into a valid download.
                    if (length != metadata.plaintextLength) throw CryptoFailure("The file length does not match its metadata.")
                    staged += target to metadata.originalFileName
                },
                complete = {
                    val reserved = HashSet<String>()
                    staged.map { (file, name) -> storage.publish(file, safeFileName(name), reserved) }
                },
            )
        } finally {
            staging.deleteRecursively()
        }
    }

    /**
     * Downloads a photo or video message into NOX's media folder, still encrypted: every file is checked while it
     * arrives, but its clear text never reaches the disk. [stored] records the files (and their keys) before the server
     * is told to delete them; when it returns false, or anything fails before it, they are deleted.
     */
    suspend fun downloadMedia(
        transferId: UUID,
        username: String,
        vault: VaultSession,
        media: ChatMediaStore,
        conversation: String,
        progress: TransferProgress,
        stored: (List<ChatMediaFile>) -> Boolean,
    ) {
        val files = ArrayList<ChatMediaFile>()
        var recorded = false
        try {
            receive(
                transferId, username, vault, progress,
                receive = { input, metadata, contentKey -> files += media.add(conversation, input, contentKey, metadata) },
                complete = { recorded = stored(files.toList()) },
            )
        } finally {
            if (!recorded) media.delete(files)
        }
    }

    /**
     * Receives the files of a transfer one after the other with [receive] (encrypted content, metadata, content key),
     * then [complete] keeps them and the server is told to delete its copy. An altered file is reported to the server,
     * which deletes the transfer.
     */
    private suspend fun <T> receive(
        transferId: UUID,
        username: String,
        vault: VaultSession,
        progress: TransferProgress,
        receive: (InputStream, FileMetadata, ByteArray) -> Unit,
        complete: () -> T,
    ): T {
        val detail = api.transferDetail(transferId)
        val secret = vault.edit { TransferKeyExchange.createRecipientSecret(detail.x3dhHeader, username, it) }
        try {
            try {
                for (file in detail.files.sortedBy { it.fileIndex }) {
                    val keys = FileKeys.derive(secret.rootKey, secret.contextId, file.fileIndex)
                    try {
                        val metadata = FileMetadata.unprotect(file.fileHeader, keys.metadataKey)
                        api.downloadTransferFile(transferId, file.fileId) { input -> receive(CountingInputStream(input, progress), metadata, keys.contentKey) }
                    } finally {
                        keys.wipe()
                    }
                }
            } catch (e: CryptoFailure) {
                runCatching { api.reportTransferTampered(transferId) }
                vault.edit { TransferKeyExchange.consumeOneTimeKeys(it, secret, vault) }
                throw NoxException("TamperedFileDiscardedLocallyAndDeleted", cause = e)
            }

            val result = withContext(Dispatchers.IO) { complete() }
            runCatching { api.markTransferDownloaded(transferId) }
            vault.edit { TransferKeyExchange.consumeOneTimeKeys(it, secret, vault) }
            return result
        } finally {
            Bytes.wipe(secret.rootKey)
        }
    }

    private class EncryptedFile(val index: Int, val file: File, val header: ByteArray)

    private companion object {
        const val BUFFER = 64 * 1024
    }
}
