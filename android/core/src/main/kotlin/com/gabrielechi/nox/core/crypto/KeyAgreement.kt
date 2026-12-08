package com.gabrielechi.nox.core.crypto

import com.gabrielechi.nox.core.json.Base64Serializer
import com.gabrielechi.nox.core.json.EMPTY_GUID
import com.gabrielechi.nox.core.json.NoxJson
import com.gabrielechi.nox.core.json.NoxJsonSparse
import com.gabrielechi.nox.core.json.UuidSerializer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

/** Kind of an ML-KEM prekey; the numeric value is part of the signed message and of the JSON header. */
@Serializable(with = KemPreKeyKindSerializer::class)
enum class KemPreKeyKind(val code: Int) {
    OneTime(1),
    LastResort(2);

    companion object {
        fun of(code: Int): KemPreKeyKind = entries.firstOrNull { it.code == code }
            ?: throw IllegalArgumentException("Unknown ML-KEM prekey kind $code.")
    }
}

/** Written as a number, like a .NET enum without a string converter; a name is accepted when reading. */
object KemPreKeyKindSerializer : KSerializer<KemPreKeyKind> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("nox.KemPreKeyKind", PrimitiveKind.INT)
    override fun serialize(encoder: Encoder, value: KemPreKeyKind) = encoder.encodeInt(value.code)
    override fun deserialize(decoder: Decoder): KemPreKeyKind {
        if (decoder is JsonDecoder) {
            val primitive = decoder.decodeJsonElement() as? JsonPrimitive
                ?: throw SerializationException("Invalid ML-KEM prekey kind.")
            primitive.intOrNull?.let { return KemPreKeyKind.of(it) }
            return KemPreKeyKind.entries.firstOrNull { it.name.equals(primitive.content, ignoreCase = true) }
                ?: throw SerializationException("Invalid ML-KEM prekey kind.")
        }
        return KemPreKeyKind.of(decoder.decodeInt())
    }
}

/**
 * Header of a chat message or file transfer (PQXDH). It travels in clear next to the ciphertext and its exact bytes
 * are authenticated as associated data. Version 2 (NOX 4.x): classical identity of the sender. Version 3 (NOX 5.0):
 * also the ML-DSA-65 identity key of the sender.
 */
@Serializable
class PqxdhHeader(
    val version: Int,
    @Serializable(UuidSerializer::class) val messageId: UUID,
    val senderUsername: String,
    @Serializable(Base64Serializer::class) val senderX25519IdentityPublicKey: ByteArray,
    @Serializable(Base64Serializer::class) val senderEd25519IdentityPublicKey: ByteArray,
    @Serializable(Base64Serializer::class) val senderEphemeralPublicKey: ByteArray,
    val recipientSignedPreKeyId: Int,
    val recipientOneTimePreKeyId: Int?,
    val recipientKemPreKeyId: Int,
    val recipientKemPreKeyKind: KemPreKeyKind,
    @Serializable(Base64Serializer::class) val kemCiphertext: ByteArray,
    @Serializable(Base64Serializer::class) val senderMlDsaIdentityPublicKey: ByteArray? = null,
) {
    fun serialize(): ByteArray = NoxJsonSparse.encodeToString(serializer(), this).encodeToByteArray()

    internal fun sameAs(other: PqxdhHeader): Boolean =
        version == other.version && messageId == other.messageId && senderUsername == other.senderUsername &&
            senderX25519IdentityPublicKey.contentEquals(other.senderX25519IdentityPublicKey) &&
            senderEd25519IdentityPublicKey.contentEquals(other.senderEd25519IdentityPublicKey) &&
            senderEphemeralPublicKey.contentEquals(other.senderEphemeralPublicKey) &&
            recipientSignedPreKeyId == other.recipientSignedPreKeyId &&
            recipientOneTimePreKeyId == other.recipientOneTimePreKeyId &&
            recipientKemPreKeyId == other.recipientKemPreKeyId &&
            recipientKemPreKeyKind == other.recipientKemPreKeyKind &&
            kemCiphertext.contentEquals(other.kemCiphertext) &&
            (senderMlDsaIdentityPublicKey == null) == (other.senderMlDsaIdentityPublicKey == null) &&
            (senderMlDsaIdentityPublicKey ?: ByteArray(0)).contentEquals(other.senderMlDsaIdentityPublicKey ?: ByteArray(0))
}

/** Header of the NOX 3.x file transfers (X3DH, version 1): still read, never written. */
@Serializable
class X3dhHeader(
    val version: Int,
    @Serializable(UuidSerializer::class) val transferContextId: UUID,
    val senderUsername: String,
    @Serializable(Base64Serializer::class) val senderX25519IdentityPublicKey: ByteArray,
    @Serializable(Base64Serializer::class) val senderEd25519IdentityPublicKey: ByteArray,
    @Serializable(Base64Serializer::class) val senderEphemeralPublicKey: ByteArray,
    val recipientSignedPreKeyId: Int,
    val recipientOneTimePreKeyId: Int? = null,
)

/** Keys of the recipient for one PQXDH exchange, from its prekey bundle. */
class PqxdhBundle(
    val recipientUsername: String,
    val x25519IdentityPublicKey: ByteArray,
    val ed25519IdentityPublicKey: ByteArray,
    val signedPreKeyId: Int,
    val signedPreKeyPublicKey: ByteArray,
    val signedPreKeySignature: ByteArray,
    val oneTimePreKeyId: Int?,
    val oneTimePreKeyPublicKey: ByteArray?,
    val kemPreKeyId: Int,
    val kemPreKeyPublicKey: ByteArray,
    val kemPreKeySignature: ByteArray,
    val kemPreKeyKind: KemPreKeyKind,
    val mlDsaIdentityPublicKey: ByteArray? = null,
    val signedPreKeyMlDsaSignature: ByteArray? = null,
    val kemPreKeyMlDsaSignature: ByteArray? = null,
)

/** The identity of the local user as needed to start an exchange. */
class SenderIdentity(
    val username: String,
    val x25519PrivateKey: ByteArray,
    val x25519PublicKey: ByteArray,
    val ed25519PublicKey: ByteArray,
    val mlDsaPublicKey: ByteArray?,
)

/** Private keys of the recipient selected by the header of an incoming exchange. */
class RecipientKeys(
    val username: String,
    val x25519IdentityPrivateKey: ByteArray,
    val x25519IdentityPublicKey: ByteArray,
    val ed25519IdentityPublicKey: ByteArray,
    val mlDsaIdentityPublicKey: ByteArray?,
    val signedPreKeyPrivateKey: ByteArray,
    val oneTimePreKeyPrivateKey: ByteArray?,
    val kemPreKeyPrivateKey: ByteArray?,
)

/** Root key SK (32 bytes, erase after use) and the header that lets the recipient compute it. */
class SenderSecret(val rootKey: ByteArray, val header: PqxdhHeader, val serializedHeader: ByteArray)

class SealedMessage(val header: PqxdhHeader, val serializedHeader: ByteArray, val ciphertext: ByteArray)

/**
 * PQXDH as in NOX 4.x/5.x: the four X3DH Diffie-Hellman values plus an ML-KEM-768 shared secret, through HKDF.
 * ```
 * SK = HKDF(DH1 ‖ DH2 ‖ DH3 [‖ DH4] ‖ SS, "NOX-PQXDH-ROOT-V1-WITH-OPK" | "NOX-PQXDH-ROOT-V1-WITHOUT-OPK")
 * MK = HKDF(SK, "NOX-CHAT-MESSAGE-KEY-V1")
 * AD2 = "NOX-CHAT-V1" ‖ IK_A(X) ‖ IK_A(Ed) ‖ IK_B(X) ‖ IK_B(Ed) ‖ header
 * AD3 = "NOX-CHAT-V3" ‖ IK_A(X) ‖ IK_A(Ed) ‖ IK_A(ML-DSA) ‖ IK_B(X) ‖ IK_B(Ed) ‖ IK_B(ML-DSA) ‖ header
 * ```
 * Both prekeys are signed with Ed25519 and, from version 3, also with ML-DSA-65: a sender checks every signature
 * before it uses a bundle.
 */
object Pqxdh {
    const val HEADER_VERSION = 2
    const val ML_DSA_HEADER_VERSION = 3

    private const val SPK_SIGNATURE_CONTEXT = "NOX-X3DH-SPK-SIGNATURE-V1"
    private const val KEM_SIGNATURE_CONTEXT = "NOX-PQXDH-KEM-SIGNATURE-V1"
    private const val ROOT_WITH_OPK = "NOX-PQXDH-ROOT-V1-WITH-OPK"
    private const val ROOT_WITHOUT_OPK = "NOX-PQXDH-ROOT-V1-WITHOUT-OPK"
    private const val MESSAGE_KEY_INFO = "NOX-CHAT-MESSAGE-KEY-V1"
    private const val AD_CONTEXT_V2 = "NOX-CHAT-V1"
    private const val AD_CONTEXT_V3 = "NOX-CHAT-V3"

    fun isSupportedVersion(version: Int) = version == HEADER_VERSION || version == ML_DSA_HEADER_VERSION

    /** "NOX-X3DH-SPK-SIGNATURE-V1" ‖ int32LE(id) ‖ public key: signed by the owner of a signed prekey. */
    fun signedPreKeyMessage(keyId: Int, publicKey: ByteArray): ByteArray {
        require(keyId >= 0) { "Signed prekey id must be non-negative." }
        require(publicKey.size == X25519.KEY_LENGTH) { "Signed prekey public key must be 32 bytes." }
        return Bytes.concat(SPK_SIGNATURE_CONTEXT.encodeToByteArray(), Bytes.int32Le(keyId), publicKey)
    }

    /** "NOX-PQXDH-KEM-SIGNATURE-V1" ‖ kind (1 byte) ‖ int32LE(id) ‖ public key: signed by the owner of a KEM prekey. */
    fun kemPreKeyMessage(kind: KemPreKeyKind, keyId: Int, publicKey: ByteArray): ByteArray {
        require(keyId >= 0) { "ML-KEM prekey id must be non-negative." }
        require(publicKey.size == MlKem768.PUBLIC_KEY_LENGTH) { "ML-KEM public key must be 1184 bytes." }
        return Bytes.concat(
            KEM_SIGNATURE_CONTEXT.encodeToByteArray(), byteArrayOf(kind.code.toByte()), Bytes.int32Le(keyId), publicKey,
        )
    }

    /** Checks every signature of [bundle]; throws [CryptoFailure] if one is wrong. */
    fun verifyBundle(bundle: PqxdhBundle) {
        validateBundle(bundle)
        val spkMessage = signedPreKeyMessage(bundle.signedPreKeyId, bundle.signedPreKeyPublicKey)
        val kemMessage = kemPreKeyMessage(bundle.kemPreKeyKind, bundle.kemPreKeyId, bundle.kemPreKeyPublicKey)
        if (!Ed25519.verify(spkMessage, bundle.signedPreKeySignature, bundle.ed25519IdentityPublicKey))
            throw CryptoFailure("Recipient signed prekey signature is invalid.")
        if (!Ed25519.verify(kemMessage, bundle.kemPreKeySignature, bundle.ed25519IdentityPublicKey))
            throw CryptoFailure("Recipient ML-KEM prekey signature is invalid.")
        val mlDsa = bundle.mlDsaIdentityPublicKey ?: return
        if (!MlDsa65.verify(spkMessage, bundle.signedPreKeyMlDsaSignature!!, mlDsa))
            throw CryptoFailure("Recipient signed prekey ML-DSA signature is invalid.")
        if (!MlDsa65.verify(kemMessage, bundle.kemPreKeyMlDsaSignature!!, mlDsa))
            throw CryptoFailure("Recipient ML-KEM prekey ML-DSA signature is invalid.")
    }

    fun createSenderSecret(sender: SenderIdentity, bundle: PqxdhBundle): SenderSecret {
        validateSender(sender)
        verifyBundle(bundle)
        val hybrid = bundle.mlDsaIdentityPublicKey != null
        require(!hybrid || sender.mlDsaPublicKey?.size == MlDsa65.PUBLIC_KEY_LENGTH) {
            "Sender ML-DSA identity public key must be ${MlDsa65.PUBLIC_KEY_LENGTH} bytes."
        }
        val ephemeral = X25519.generate()
        var dh1: ByteArray? = null
        var dh2: ByteArray? = null
        var dh3: ByteArray? = null
        var dh4: ByteArray? = null
        var kem: KemEncapsulation? = null
        try {
            dh1 = X25519.agree(sender.x25519PrivateKey, bundle.signedPreKeyPublicKey)
            dh2 = X25519.agree(ephemeral.privateKey, bundle.x25519IdentityPublicKey)
            dh3 = X25519.agree(ephemeral.privateKey, bundle.signedPreKeyPublicKey)
            bundle.oneTimePreKeyPublicKey?.let { dh4 = X25519.agree(ephemeral.privateKey, it) }
            kem = MlKem768.encapsulate(bundle.kemPreKeyPublicKey)
            val rootKey = deriveRootKey(dh1, dh2, dh3, dh4, kem.sharedSecret)
            val header = PqxdhHeader(
                version = if (hybrid) ML_DSA_HEADER_VERSION else HEADER_VERSION,
                messageId = UUID.randomUUID(),
                senderUsername = sender.username,
                senderX25519IdentityPublicKey = sender.x25519PublicKey,
                senderEd25519IdentityPublicKey = sender.ed25519PublicKey,
                senderEphemeralPublicKey = ephemeral.publicKey,
                recipientSignedPreKeyId = bundle.signedPreKeyId,
                recipientOneTimePreKeyId = if (bundle.oneTimePreKeyPublicKey == null) null else bundle.oneTimePreKeyId,
                recipientKemPreKeyId = bundle.kemPreKeyId,
                recipientKemPreKeyKind = bundle.kemPreKeyKind,
                kemCiphertext = kem.ciphertext,
                senderMlDsaIdentityPublicKey = if (hybrid) sender.mlDsaPublicKey else null,
            )
            return SenderSecret(rootKey, header, header.serialize())
        } finally {
            ephemeral.wipe()
            Bytes.wipe(dh1, dh2, dh3, dh4, kem?.sharedSecret)
        }
    }

    fun createRecipientSecret(keys: RecipientKeys, header: PqxdhHeader): ByteArray {
        validateHeader(header)
        require((header.recipientOneTimePreKeyId != null) == (keys.oneTimePreKeyPrivateKey != null)) {
            "The one-time prekey does not match the message header."
        }
        val kemPrivate = requireNotNull(keys.kemPreKeyPrivateKey) { "The ML-KEM prekey of the message is missing." }
        var dh1: ByteArray? = null
        var dh2: ByteArray? = null
        var dh3: ByteArray? = null
        var dh4: ByteArray? = null
        var shared: ByteArray? = null
        try {
            dh1 = X25519.agree(keys.signedPreKeyPrivateKey, header.senderX25519IdentityPublicKey)
            dh2 = X25519.agree(keys.x25519IdentityPrivateKey, header.senderEphemeralPublicKey)
            dh3 = X25519.agree(keys.signedPreKeyPrivateKey, header.senderEphemeralPublicKey)
            keys.oneTimePreKeyPrivateKey?.let { dh4 = X25519.agree(it, header.senderEphemeralPublicKey) }
            shared = MlKem768.decapsulate(kemPrivate, header.kemCiphertext)
            return deriveRootKey(dh1, dh2, dh3, dh4, shared)
        } finally {
            Bytes.wipe(dh1, dh2, dh3, dh4, shared)
        }
    }

    /** Seals one chat message: a fresh exchange, message key from the root key, header as associated data. */
    fun seal(sender: SenderIdentity, bundle: PqxdhBundle, plaintext: ByteArray): SealedMessage {
        val secret = createSenderSecret(sender, bundle)
        var messageKey: ByteArray? = null
        try {
            val ad = associatedData(
                secret.header, secret.serializedHeader,
                recipientX25519 = bundle.x25519IdentityPublicKey,
                recipientEd25519 = bundle.ed25519IdentityPublicKey,
                recipientMlDsa = bundle.mlDsaIdentityPublicKey,
            )
            messageKey = Hkdf.derive(secret.rootKey, MESSAGE_KEY_INFO, 32)
            return SealedMessage(secret.header, secret.serializedHeader, AesGcm.encrypt(plaintext, messageKey, ad))
        } finally {
            Bytes.wipe(secret.rootKey, messageKey)
        }
    }

    /** Opens a chat message; [header] must be the parse of [serializedHeader] (see [parseHeader]). */
    fun open(keys: RecipientKeys, header: PqxdhHeader, serializedHeader: ByteArray, ciphertext: ByteArray): ByteArray {
        if (!parseHeader(serializedHeader).sameAs(header))
            throw IllegalArgumentException("The header does not match its serialized form.")
        var rootKey: ByteArray? = null
        var messageKey: ByteArray? = null
        try {
            rootKey = createRecipientSecret(keys, header)
            messageKey = Hkdf.derive(rootKey, MESSAGE_KEY_INFO, 32)
            val ad = associatedData(
                header, serializedHeader,
                recipientX25519 = keys.x25519IdentityPublicKey,
                recipientEd25519 = keys.ed25519IdentityPublicKey,
                recipientMlDsa = if (header.version == ML_DSA_HEADER_VERSION) keys.mlDsaIdentityPublicKey else null,
            )
            return AesGcm.decrypt(ciphertext, messageKey, ad)
        } finally {
            Bytes.wipe(rootKey, messageKey)
        }
    }

    /** Reads and validates a header; throws [IllegalArgumentException] when it is malformed. */
    fun parseHeader(serializedHeader: ByteArray): PqxdhHeader {
        val header = try {
            NoxJson.decodeFromString(PqxdhHeader.serializer(), serializedHeader.decodeToString())
        } catch (e: SerializationException) {
            throw IllegalArgumentException("Invalid PQXDH header.", e)
        }
        validateHeader(header)
        return header
    }

    /** Version field of any header (1 = X3DH, 2/3 = PQXDH); 0 when it cannot be read. */
    fun headerVersion(serializedHeader: ByteArray): Int = try {
        NoxJson.parseToJsonElement(serializedHeader.decodeToString()).jsonObject["version"]?.jsonPrimitive?.intOrNull ?: 0
    } catch (_: Exception) {
        0
    }

    fun validateHeader(header: PqxdhHeader) {
        require(isSupportedVersion(header.version)) { "Unsupported PQXDH header version." }
        if (header.version == ML_DSA_HEADER_VERSION) {
            require(header.senderMlDsaIdentityPublicKey?.size == MlDsa65.PUBLIC_KEY_LENGTH) {
                "Sender ML-DSA identity public key must be ${MlDsa65.PUBLIC_KEY_LENGTH} bytes."
            }
        } else {
            require(header.senderMlDsaIdentityPublicKey == null) { "A version 2 header has no ML-DSA key." }
        }
        require(header.messageId != EMPTY_GUID) { "Message id is required." }
        require(header.senderUsername.isNotBlank()) { "Sender username is required." }
        require(header.senderX25519IdentityPublicKey.size == 32) { "Sender X25519 identity public key must be 32 bytes." }
        require(header.senderEd25519IdentityPublicKey.size == 32) { "Sender Ed25519 identity public key must be 32 bytes." }
        require(header.senderEphemeralPublicKey.size == 32) { "Sender ephemeral public key must be 32 bytes." }
        require(header.recipientSignedPreKeyId >= 0 && (header.recipientOneTimePreKeyId ?: 0) >= 0 && header.recipientKemPreKeyId >= 0) {
            "Prekey ids must be non-negative."
        }
        require(header.kemCiphertext.size == MlKem768.CIPHERTEXT_LENGTH) { "ML-KEM ciphertext must be 1088 bytes." }
    }

    private fun associatedData(
        header: PqxdhHeader,
        serializedHeader: ByteArray,
        recipientX25519: ByteArray,
        recipientEd25519: ByteArray,
        recipientMlDsa: ByteArray?,
    ): ByteArray = if (header.version == ML_DSA_HEADER_VERSION) {
        Bytes.concat(
            AD_CONTEXT_V3.encodeToByteArray(),
            header.senderX25519IdentityPublicKey, header.senderEd25519IdentityPublicKey,
            requireNotNull(header.senderMlDsaIdentityPublicKey),
            recipientX25519, recipientEd25519,
            requireNotNull(recipientMlDsa) { "The ML-DSA identity of the recipient is required by a version 3 header." },
            serializedHeader,
        )
    } else {
        Bytes.concat(
            AD_CONTEXT_V2.encodeToByteArray(),
            header.senderX25519IdentityPublicKey, header.senderEd25519IdentityPublicKey,
            recipientX25519, recipientEd25519,
            serializedHeader,
        )
    }

    private fun deriveRootKey(dh1: ByteArray, dh2: ByteArray, dh3: ByteArray, dh4: ByteArray?, shared: ByteArray): ByteArray {
        val ikm = if (dh4 == null) Bytes.concat(dh1, dh2, dh3, shared) else Bytes.concat(dh1, dh2, dh3, dh4, shared)
        try {
            return Hkdf.derive(ikm, if (dh4 == null) ROOT_WITHOUT_OPK else ROOT_WITH_OPK, 32)
        } finally {
            Bytes.wipe(ikm)
        }
    }

    private fun validateSender(sender: SenderIdentity) {
        require(sender.username.isNotBlank()) { "Sender username is required." }
        require(sender.x25519PrivateKey.size == 32) { "Sender X25519 identity private key must be 32 bytes." }
        require(sender.x25519PublicKey.size == 32) { "Sender X25519 identity public key must be 32 bytes." }
        require(sender.ed25519PublicKey.size == 32) { "Sender Ed25519 identity public key must be 32 bytes." }
    }

    private fun validateBundle(bundle: PqxdhBundle) {
        require(bundle.recipientUsername.isNotBlank()) { "Recipient username is required." }
        require(bundle.x25519IdentityPublicKey.size == 32) { "Recipient X25519 identity public key must be 32 bytes." }
        require(bundle.ed25519IdentityPublicKey.size == 32) { "Recipient Ed25519 identity public key must be 32 bytes." }
        require(bundle.signedPreKeyId >= 0) { "Signed prekey id must be non-negative." }
        require(bundle.signedPreKeyPublicKey.size == 32) { "Signed prekey public key must be 32 bytes." }
        require(bundle.signedPreKeySignature.size == 64) { "Signed prekey signature must be 64 bytes." }
        require((bundle.oneTimePreKeyId == null) == (bundle.oneTimePreKeyPublicKey == null)) {
            "One-time prekey id and public key must be given together."
        }
        require((bundle.oneTimePreKeyId ?: 0) >= 0) { "One-time prekey id must be non-negative." }
        require(bundle.oneTimePreKeyPublicKey == null || bundle.oneTimePreKeyPublicKey.size == 32) {
            "One-time prekey public key must be 32 bytes."
        }
        require(bundle.kemPreKeyId >= 0) { "ML-KEM prekey id must be non-negative." }
        require(bundle.kemPreKeyPublicKey.size == MlKem768.PUBLIC_KEY_LENGTH) { "ML-KEM prekey public key must be 1184 bytes." }
        require(bundle.kemPreKeySignature.size == 64) { "ML-KEM prekey signature must be 64 bytes." }
        if (bundle.mlDsaIdentityPublicKey != null) {
            require(bundle.mlDsaIdentityPublicKey.size == MlDsa65.PUBLIC_KEY_LENGTH) { "Recipient ML-DSA identity public key must be 1952 bytes." }
            require(bundle.signedPreKeyMlDsaSignature?.size == MlDsa65.SIGNATURE_LENGTH) { "Signed prekey ML-DSA signature must be 3309 bytes." }
            require(bundle.kemPreKeyMlDsaSignature?.size == MlDsa65.SIGNATURE_LENGTH) { "ML-KEM prekey ML-DSA signature must be 3309 bytes." }
        }
    }
}

/** X3DH of NOX 3.x transfers (header version 1): only the recipient side, to open old transfers still pending. */
object X3dh {
    const val HEADER_VERSION = 1
    private const val ROOT_WITH_OPK = "NOX-X3DH-ROOT-V1-WITH-OPK"
    private const val ROOT_WITHOUT_OPK = "NOX-X3DH-ROOT-V1-WITHOUT-OPK"

    fun parseHeader(serializedHeader: ByteArray): X3dhHeader {
        val header = try {
            NoxJson.decodeFromString(X3dhHeader.serializer(), serializedHeader.decodeToString())
        } catch (e: SerializationException) {
            throw IllegalArgumentException("Invalid X3DH header.", e)
        }
        require(header.version == HEADER_VERSION) { "Unsupported X3DH header version." }
        require(header.transferContextId != EMPTY_GUID) { "Transfer context id is required." }
        require(header.senderUsername.isNotBlank()) { "Sender username is required." }
        require(header.senderX25519IdentityPublicKey.size == 32 && header.senderEd25519IdentityPublicKey.size == 32 &&
            header.senderEphemeralPublicKey.size == 32) { "Invalid X3DH header keys." }
        return header
    }

    fun createRecipientSecret(
        x25519IdentityPrivateKey: ByteArray,
        signedPreKeyPrivateKey: ByteArray,
        oneTimePreKeyPrivateKey: ByteArray?,
        header: X3dhHeader,
    ): ByteArray {
        require((header.recipientOneTimePreKeyId != null) == (oneTimePreKeyPrivateKey != null)) {
            "The one-time prekey does not match the message header."
        }
        val dh1 = X25519.agree(signedPreKeyPrivateKey, header.senderX25519IdentityPublicKey)
        val dh2 = X25519.agree(x25519IdentityPrivateKey, header.senderEphemeralPublicKey)
        val dh3 = X25519.agree(signedPreKeyPrivateKey, header.senderEphemeralPublicKey)
        val dh4 = oneTimePreKeyPrivateKey?.let { X25519.agree(it, header.senderEphemeralPublicKey) }
        val ikm = if (dh4 == null) Bytes.concat(dh1, dh2, dh3) else Bytes.concat(dh1, dh2, dh3, dh4)
        try {
            return Hkdf.derive(ikm, if (dh4 == null) ROOT_WITHOUT_OPK else ROOT_WITH_OPK, 32)
        } finally {
            Bytes.wipe(ikm, dh1, dh2, dh3, dh4)
        }
    }
}
