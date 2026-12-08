package com.gabrielechi.nox.core.vault

import com.gabrielechi.nox.core.NoxException
import com.gabrielechi.nox.core.crypto.AesGcm
import com.gabrielechi.nox.core.crypto.Argon2id
import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.crypto.CryptoFailure
import com.gabrielechi.nox.core.json.Base64Serializer
import com.gabrielechi.nox.core.json.InstantSerializer
import com.gabrielechi.nox.core.json.NoxJson
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.Instant

private typealias B64 = @Serializable(Base64Serializer::class) ByteArray
private typealias Time = @Serializable(InstantSerializer::class) Instant

private val EMPTY = ByteArray(0)

/** X25519 signed prekey kept in the vault. */
@Serializable
class SignedPreKeyState(
    var keyId: Int = 0,
    var publicKey: B64 = EMPTY,
    var privateKey: B64 = EMPTY,
    var signature: B64 = EMPTY,
    var createdAtUtc: Time = Instant.EPOCH,
    var retiredAtUtc: Time? = null,
)

/** X25519 one-time prekey kept in the vault. */
@Serializable
class OneTimePreKeyState(
    var keyId: Int = 0,
    var publicKey: B64 = EMPTY,
    var privateKey: B64 = EMPTY,
    var isUploaded: Boolean = false,
    var isUsed: Boolean = false,
    var createdAtUtc: Time = Instant.EPOCH,
    var retiredAtUtc: Time? = null,
)

/**
 * ML-KEM-768 prekey kept in the vault: only the 64-byte seed. Public key and signatures are rebuilt from it when
 * needed (both signatures are deterministic), so the vault stays small.
 */
@Serializable
class KemPreKeyState(
    var keyId: Int = 0,
    var privateKey: B64 = EMPTY,
    var createdAtUtc: Time = Instant.EPOCH,
    var retiredAtUtc: Time? = null,
)

/**
 * Someone whose fingerprint was compared. [mlDsaIdentityPublicKey] is null for a contact trusted by NOX 4.x: it is not
 * trusted any more until its new fingerprint (V2) is compared.
 */
@Serializable
class TrustedContact(
    var username: String = "",
    var x25519IdentityPublicKey: B64 = EMPTY,
    var ed25519IdentityPublicKey: B64 = EMPTY,
    var mlDsaIdentityPublicKey: B64? = null,
    var fingerprint: String = "",
    var trustedAtUtc: Time = Instant.EPOCH,
)

/**
 * The decrypted vault of an account (UserKeyPayload of the desktop clients): identity keys, prekeys and trusted
 * contacts. Fields written by a newer client that this one does not know are kept in [extra] and written back
 * unchanged, so saving the vault from Android never drops them.
 */
@Serializable
class UserKeyPayload(
    var version: Int = 1,
    var x25519IdentityPublicKey: B64 = EMPTY,
    var x25519IdentityPrivateKey: B64 = EMPTY,
    var ed25519IdentityPublicKey: B64 = EMPTY,
    var ed25519IdentityPrivateKey: B64 = EMPTY,
    var signedPreKey: SignedPreKeyState? = null,
    var previousSignedPreKeys: MutableList<SignedPreKeyState> = mutableListOf(),
    var nextSignedPreKeyId: Int = 1,
    var oneTimePreKeys: MutableList<OneTimePreKeyState> = mutableListOf(),
    var nextOneTimePreKeyId: Int = 1,
    var trustedContacts: MutableList<TrustedContact> = mutableListOf(),
    var kemOneTimePreKeys: MutableList<KemPreKeyState> = mutableListOf(),
    var kemLastResortPreKey: KemPreKeyState? = null,
    var previousKemLastResortPreKeys: MutableList<KemPreKeyState> = mutableListOf(),
    var nextKemPreKeyId: Int = 1,
) {
    @Transient
    internal var extra: JsonObject = JsonObject(emptyMap())

    fun findContact(username: String): TrustedContact? =
        trustedContacts.firstOrNull { it.username.equals(username.trim(), ignoreCase = true) }

    /** Overwrites every field with the ones of [other] (the vault of another device with another identity). */
    fun copyFrom(other: UserKeyPayload) {
        version = other.version
        x25519IdentityPublicKey = other.x25519IdentityPublicKey
        x25519IdentityPrivateKey = other.x25519IdentityPrivateKey
        ed25519IdentityPublicKey = other.ed25519IdentityPublicKey
        ed25519IdentityPrivateKey = other.ed25519IdentityPrivateKey
        signedPreKey = other.signedPreKey
        previousSignedPreKeys = other.previousSignedPreKeys
        nextSignedPreKeyId = other.nextSignedPreKeyId
        oneTimePreKeys = other.oneTimePreKeys
        nextOneTimePreKeyId = other.nextOneTimePreKeyId
        trustedContacts = other.trustedContacts
        kemOneTimePreKeys = other.kemOneTimePreKeys
        kemLastResortPreKey = other.kemLastResortPreKey
        previousKemLastResortPreKeys = other.previousKemLastResortPreKeys
        nextKemPreKeyId = other.nextKemPreKeyId
        extra = other.extra
    }

    /** Erases every private key held in memory (sign-out). */
    fun wipe() {
        Bytes.wipe(x25519IdentityPrivateKey, ed25519IdentityPrivateKey, signedPreKey?.privateKey, kemLastResortPreKey?.privateKey)
        previousSignedPreKeys.forEach { Bytes.wipe(it.privateKey) }
        oneTimePreKeys.forEach { Bytes.wipe(it.privateKey) }
        kemOneTimePreKeys.forEach { Bytes.wipe(it.privateKey) }
        previousKemLastResortPreKeys.forEach { Bytes.wipe(it.privateKey) }
    }
}

/** Encryption of the vault: AES-256-GCM with the Argon2id key of the password, JSON inside (camelCase). */
object VaultCodec {
    fun deriveKey(password: String, salt: ByteArray): ByteArray = Argon2id.deriveKey(password, salt)

    fun decrypt(payloadKey: ByteArray, encrypted: ByteArray): UserKeyPayload {
        val plaintext = try {
            AesGcm.decrypt(encrypted, payloadKey)
        } catch (e: CryptoFailure) {
            throw NoxException("CryptographicVerificationFailed", cause = e)
        }
        try {
            return parse(plaintext.decodeToString())
        } finally {
            Bytes.wipe(plaintext)
        }
    }

    fun encrypt(payloadKey: ByteArray, payload: UserKeyPayload): ByteArray {
        val plaintext = serialize(payload).encodeToByteArray()
        try {
            return AesGcm.encrypt(plaintext, payloadKey)
        } finally {
            Bytes.wipe(plaintext)
        }
    }

    fun parse(json: String): UserKeyPayload = try {
        val raw = NoxJson.parseToJsonElement(json).jsonObject
        NoxJson.decodeFromJsonElement(UserKeyPayload.serializer(), raw).also { payload ->
            payload.extra = JsonObject(raw.filterKeys { it !in KNOWN_FIELDS })
        }
    } catch (e: SerializationException) {
        throw NoxException("TheEncryptedVaultContentIsInvalid", cause = e)
    } catch (e: IllegalArgumentException) {
        throw NoxException("TheEncryptedVaultContentIsInvalid", cause = e)
    }

    fun serialize(payload: UserKeyPayload): String {
        val known = NoxJson.encodeToJsonElement(UserKeyPayload.serializer(), payload).jsonObject
        return NoxJson.encodeToString(JsonObject.serializer(), JsonObject(known + payload.extra.filterKeys { it !in known }))
    }

    private val KNOWN_FIELDS: Set<String> = UserKeyPayload.serializer().descriptor.let { descriptor ->
        (0 until descriptor.elementsCount).map(descriptor::getElementName).toSet()
    }
}
