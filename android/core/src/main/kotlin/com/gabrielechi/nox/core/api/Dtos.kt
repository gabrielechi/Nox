package com.gabrielechi.nox.core.api

import com.gabrielechi.nox.core.json.Base64Serializer
import com.gabrielechi.nox.core.json.InstantSerializer
import com.gabrielechi.nox.core.json.UuidSerializer
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID

// Requests and responses of the NOX server (Shared/DTO), with the camelCase names of ASP.NET Core.
// Response fields all have defaults: a field missing in an older server becomes its default instead of an error.

private typealias B64 = @Serializable(Base64Serializer::class) ByteArray
private typealias Guid = @Serializable(UuidSerializer::class) UUID
private typealias Time = @Serializable(InstantSerializer::class) Instant

private val EMPTY = ByteArray(0)
private val NO_ID = UUID(0, 0)
private val EPOCH: Instant = Instant.EPOCH

@Serializable
data class LoginRequest(val username: String, val password: String)

@Serializable
class LoginResponse(
    val jwt: String = "",
    val payloadSalt: B64 = EMPTY,
    val encryptedKeyPayload: B64 = EMPTY,
    val x25519PublicKey: B64 = EMPTY,
    val ed25519PublicKey: B64 = EMPTY,
    val vaultVersion: Long? = null,
)

@Serializable
class CurrentUserResponse(
    val username: String = "",
    val payloadSalt: B64 = EMPTY,
    val encryptedKeyPayload: B64 = EMPTY,
    val x25519PublicKey: B64 = EMPTY,
    val ed25519PublicKey: B64 = EMPTY,
    val vaultVersion: Long? = null,
)

@Serializable
class RegisterRequest(
    val username: String,
    val password: String,
    val payloadSalt: B64,
    val encryptedKeyPayload: B64,
    val x25519PublicKey: B64,
    val ed25519PublicKey: B64,
    val mlDsaPublicKey: B64? = null,
)

@Serializable
data class UsernameLookupRequest(val username: String)

@Serializable
class UpdateVaultRequest(val encryptedKeyPayload: B64, val expectedVaultVersion: Long?)

@Serializable
class UpdateVaultResponse(val vaultVersion: Long = 0)

@Serializable
class VaultConflictResponse(val vaultVersion: Long = 0, val encryptedKeyPayload: B64 = EMPTY)

/** Outcome of a vault save: [saved] false means another device saved first, see [conflict]. */
class VaultSaveResult(val saved: Boolean, val vaultVersion: Long?, val conflict: VaultConflictResponse?)

// ---------------------------------------------------------------- prekeys

@Serializable
class OneTimePreKeyDto(val keyId: Int = 0, val publicKey: B64 = EMPTY)

@Serializable
class KemPreKeyDto(
    val keyId: Int = 0,
    val publicKey: B64 = EMPTY,
    val signature: B64 = EMPTY,
    val mlDsaSignature: B64? = null,
)

@Serializable
class UploadSignedPreKeyRequest(val keyId: Int, val publicKey: B64, val signature: B64, val mlDsaSignature: B64? = null)

@Serializable
class UploadOneTimePreKeysRequest(val keys: List<OneTimePreKeyDto>)

@Serializable
class UploadKemOneTimePreKeysRequest(val keys: List<KemPreKeyDto>)

@Serializable
class ResetKemPreKeysRequest(val lastResort: KemPreKeyDto, val oneTimeKeys: List<KemPreKeyDto>)

@Serializable
class SetMlDsaIdentityKeyRequest(val publicKey: B64)

@Serializable
class RecoverIdentityBundleRequest(
    val password: String,
    val encryptedKeyPayload: B64,
    val x25519IdentityPublicKey: B64,
    val ed25519IdentityPublicKey: B64,
    val signedPreKeyId: Int,
    val signedPreKeyPublicKey: B64,
    val signedPreKeySignature: B64,
    val oneTimePreKeys: List<OneTimePreKeyDto>,
    val kemLastResortPreKey: KemPreKeyDto? = null,
    val kemOneTimePreKeys: List<KemPreKeyDto>? = null,
    val mlDsaIdentityPublicKey: B64? = null,
    val signedPreKeyMlDsaSignature: B64? = null,
)

@Serializable
class PreKeyStatusResponse(
    val hasSignedPreKey: Boolean = false,
    val signedPreKeyId: Int? = null,
    val signedPreKeyCreatedAtUtc: Time? = null,
    val signedPreKeyExpiresAtUtc: Time? = null,
    val availableOneTimePreKeys: Int = 0,
    val availableOneTimePreKeyDetails: List<OneTimePreKeyDto> = emptyList(),
    val availableKemOneTimePreKeys: Int? = null,
    val availableKemOneTimePreKeyIds: List<Int>? = null,
    val hasLastResortKemPreKey: Boolean? = null,
    val lastResortKemPreKeyId: Int? = null,
    val supportsMlDsa: Boolean? = null,
    val mlDsaIdentityPublicKey: B64? = null,
    val signedPreKeyHasMlDsaSignature: Boolean? = null,
    val kemPreKeysWithoutMlDsaSignature: Int? = null,
)

@Serializable
class PreKeyBundleResponse(
    val userId: Guid = NO_ID,
    val username: String = "",
    val x25519IdentityPublicKey: B64 = EMPTY,
    val ed25519IdentityPublicKey: B64 = EMPTY,
    val signedPreKeyId: Int = 0,
    val signedPreKeyPublicKey: B64 = EMPTY,
    val signedPreKeySignature: B64 = EMPTY,
    val oneTimePreKeyId: Int? = null,
    val oneTimePreKeyPublicKey: B64? = null,
    val kemPreKeyId: Int? = null,
    val kemPreKeyPublicKey: B64? = null,
    val kemPreKeySignature: B64? = null,
    val kemPreKeyIsLastResort: Boolean? = null,
    val mlDsaIdentityPublicKey: B64? = null,
    val signedPreKeyMlDsaSignature: B64? = null,
    val kemPreKeyMlDsaSignature: B64? = null,
)

// ---------------------------------------------------------------- chat

@Serializable
class SendChatMessageRequest(val recipientUsername: String, val header: B64, val ciphertext: B64)

@Serializable
class SendChatMessageResponse(val messageId: Guid = NO_ID, val createdAtUtc: Time = EPOCH)

@Serializable
class PendingChatMessageResponse(
    val messageId: Guid = NO_ID,
    val senderUsername: String = "",
    val header: B64 = EMPTY,
    val ciphertext: B64 = EMPTY,
    val createdAtUtc: Time = EPOCH,
)

@Serializable
class AckChatMessagesRequest(val messageIds: List<Guid>)

// ---------------------------------------------------------------- transfers

@Serializable
class CreateTransferFileRequest(val fileIndex: Int, val fileHeader: B64, val ciphertextLength: Long)

@Serializable
class CreateTransferRequest(
    val recipientUsername: String,
    val x3dhHeader: B64,
    val files: List<CreateTransferFileRequest>,
    val isChatAttachment: Boolean,
)

@Serializable
class CreateTransferFileResponse(val fileId: Guid = NO_ID, val fileIndex: Int = 0, val uploadPath: String = "")

@Serializable
class CreateTransferResponse(
    val transferId: Guid = NO_ID,
    val expiresAtUtc: Time = EPOCH,
    val files: List<CreateTransferFileResponse> = emptyList(),
)

@Serializable
class TransferSummaryResponse(
    val transferId: Guid = NO_ID,
    val senderUsername: String = "",
    val createdAtUtc: Time = EPOCH,
    val expiresAtUtc: Time = EPOCH,
    val fileCount: Int = 0,
)

@Serializable
class TransferFileResponse(
    val fileId: Guid = NO_ID,
    val fileIndex: Int = 0,
    val fileHeader: B64 = EMPTY,
    val ciphertextLength: Long = 0,
    val isUploaded: Boolean = false,
    val downloadPath: String = "",
)

@Serializable
class TransferDetailResponse(
    val transferId: Guid = NO_ID,
    val senderUsername: String = "",
    val senderX25519PublicKey: B64 = EMPTY,
    val senderEd25519PublicKey: B64 = EMPTY,
    val x3dhHeader: B64 = EMPTY,
    val createdAtUtc: Time = EPOCH,
    val expiresAtUtc: Time = EPOCH,
    val files: List<TransferFileResponse> = emptyList(),
)
