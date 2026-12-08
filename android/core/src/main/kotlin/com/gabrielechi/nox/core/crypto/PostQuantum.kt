package com.gabrielechi.nox.core.crypto

import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import org.bouncycastle.crypto.params.ParametersWithContext
import org.bouncycastle.crypto.signers.MLDSASigner

/** Result of an ML-KEM encapsulation: the ciphertext for the key owner and the shared secret (erase it after use). */
class KemEncapsulation(val ciphertext: ByteArray, val sharedSecret: ByteArray)

/**
 * ML-KEM-768 (FIPS 203). As in the desktop clients, a private key is kept as its 64-byte seed `d ‖ z`; the
 * 2400-byte expanded encoding is accepted too.
 */
object MlKem768 {
    const val PUBLIC_KEY_LENGTH = 1184
    const val PRIVATE_KEY_ENCODING_LENGTH = 2400
    const val SEED_LENGTH = 64
    const val CIPHERTEXT_LENGTH = 1088
    const val SHARED_SECRET_LENGTH = 32

    private val parameters: MLKEMParameters = MLKEMParameters.ml_kem_768

    /** New key pair: [KeyPair.privateKey] is the 64-byte seed. */
    fun generate(): KeyPair {
        val generator = MLKEMKeyPairGenerator()
        generator.init(MLKEMKeyGenerationParameters(Bytes.random, parameters))
        val pair = generator.generateKeyPair()
        val private = pair.private as MLKEMPrivateKeyParameters
        val seed = private.seed ?: error("ML-KEM key generation did not return a seed.")
        return KeyPair((pair.public as MLKEMPublicKeyParameters).encoded, seed)
    }

    fun publicKey(privateKey: ByteArray): ByteArray = decodePrivate(privateKey).publicKey

    fun encapsulate(publicKey: ByteArray): KemEncapsulation {
        require(publicKey.size == PUBLIC_KEY_LENGTH) { "ML-KEM public key must be $PUBLIC_KEY_LENGTH bytes." }
        val result = MLKEMGenerator(Bytes.random).generateEncapsulated(MLKEMPublicKeyParameters(parameters, publicKey))
        return KemEncapsulation(result.encapsulation, result.secret)
    }

    /** Deterministic encapsulation with the 32-byte message [m] (FIPS 203 ML-KEM.Encaps_internal): tests only. */
    internal fun encapsulate(publicKey: ByteArray, m: ByteArray): KemEncapsulation {
        val result = MLKEMGenerator.internalGenerateEncapsulated(MLKEMPublicKeyParameters(parameters, publicKey), m)
        return KemEncapsulation(result.encapsulation, result.secret)
    }

    fun decapsulate(privateKey: ByteArray, ciphertext: ByteArray): ByteArray {
        require(ciphertext.size == CIPHERTEXT_LENGTH) { "ML-KEM ciphertext must be $CIPHERTEXT_LENGTH bytes." }
        return MLKEMExtractor(decodePrivate(privateKey)).extractSecret(ciphertext)
    }

    private fun decodePrivate(privateKey: ByteArray): MLKEMPrivateKeyParameters {
        require(privateKey.size == SEED_LENGTH || privateKey.size == PRIVATE_KEY_ENCODING_LENGTH) {
            "ML-KEM private key must be a $SEED_LENGTH-byte seed or a $PRIVATE_KEY_ENCODING_LENGTH-byte encoding."
        }
        return MLKEMPrivateKeyParameters(parameters, privateKey)
    }
}

/**
 * ML-DSA-65 (FIPS 204), deterministic variant, with the context string "NOX-MLDSA-V1" on every signature.
 *
 * The identity key of an account is derived from its Ed25519 seed ([deriveIdentitySeed]), so every device computes
 * the same key from the vault and nothing new has to be stored.
 */
object MlDsa65 {
    const val PUBLIC_KEY_LENGTH = 1952
    const val SIGNATURE_LENGTH = 3309
    const val SEED_LENGTH = 32

    private val parameters: MLDSAParameters = MLDSAParameters.ml_dsa_65
    private val context = "NOX-MLDSA-V1".encodeToByteArray()
    private const val IDENTITY_SEED_INFO = "NOX-MLDSA-IDENTITY-SEED-V1"

    fun publicKey(seed: ByteArray): ByteArray = fromSeed(seed).publicKey

    fun sign(message: ByteArray, seed: ByteArray): ByteArray {
        val signer = MLDSASigner()
        // No SecureRandom: BouncyCastle then uses the all-zero rnd of the deterministic variant.
        signer.init(true, ParametersWithContext(fromSeed(seed), context))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun verify(message: ByteArray, signature: ByteArray, publicKey: ByteArray): Boolean {
        if (signature.size != SIGNATURE_LENGTH || publicKey.size != PUBLIC_KEY_LENGTH) return false
        return try {
            val verifier = MLDSASigner()
            verifier.init(false, ParametersWithContext(MLDSAPublicKeyParameters(parameters, publicKey), context))
            verifier.update(message, 0, message.size)
            verifier.verifySignature(signature)
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    /** Seed of the identity key: HKDF-SHA256(Ed25519 seed, info "NOX-MLDSA-IDENTITY-SEED-V1", 32 bytes). */
    fun deriveIdentitySeed(ed25519PrivateKey: ByteArray): ByteArray {
        require(ed25519PrivateKey.size == Ed25519.PRIVATE_KEY_LENGTH || ed25519PrivateKey.size == Ed25519.SEED_LENGTH) {
            "Ed25519 private key must be ${Ed25519.PRIVATE_KEY_LENGTH} bytes."
        }
        val seed = ed25519PrivateKey.copyOfRange(0, Ed25519.SEED_LENGTH)
        try {
            return Hkdf.derive(seed, IDENTITY_SEED_INFO, SEED_LENGTH)
        } finally {
            Bytes.wipe(seed)
        }
    }

    private fun fromSeed(seed: ByteArray): MLDSAPrivateKeyParameters {
        require(seed.size == SEED_LENGTH) { "ML-DSA seed must be $SEED_LENGTH bytes." }
        return MLDSAPrivateKeyParameters(parameters, seed)
    }
}
