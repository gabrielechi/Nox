package com.gabrielechi.nox.core.crypto

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Thrown when authenticated decryption or a signature check fails: the data was altered or the key is wrong. */
class CryptoFailure(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A public/private key pair. [privateKey] is secret: wipe it when it is no longer needed. */
class KeyPair(val publicKey: ByteArray, val privateKey: ByteArray) {
    fun wipe() = Bytes.wipe(privateKey)
}

/**
 * X25519 (RFC 7748), the same function as libsodium `crypto_scalarmult`: 32-byte private scalars, clamped when
 * used, and 32-byte public keys.
 */
object X25519 {
    const val KEY_LENGTH = 32

    fun generate(): KeyPair {
        val private = X25519PrivateKeyParameters(Bytes.random)
        return KeyPair(private.generatePublicKey().encoded, private.encoded)
    }

    fun publicKey(privateKey: ByteArray): ByteArray {
        require(privateKey.size == KEY_LENGTH) { "X25519 private key must be $KEY_LENGTH bytes." }
        return X25519PrivateKeyParameters(privateKey, 0).generatePublicKey().encoded
    }

    /** Diffie-Hellman value. Fails on a low-order public key (all-zero result), like libsodium. */
    fun agree(privateKey: ByteArray, publicKey: ByteArray): ByteArray {
        require(privateKey.size == KEY_LENGTH) { "X25519 private key must be $KEY_LENGTH bytes." }
        require(publicKey.size == KEY_LENGTH) { "X25519 public key must be $KEY_LENGTH bytes." }
        val agreement = X25519Agreement()
        agreement.init(X25519PrivateKeyParameters(privateKey, 0))
        val shared = ByteArray(agreement.agreementSize)
        try {
            agreement.calculateAgreement(X25519PublicKeyParameters(publicKey, 0), shared, 0)
        } catch (e: IllegalStateException) {
            throw CryptoFailure("X25519 agreement produced an invalid value.", e)
        }
        return shared
    }
}

/**
 * Ed25519 (RFC 8032) with the libsodium key layout: the private key is 64 bytes, seed (32) followed by the public
 * key (32). Signatures are deterministic, so they are byte-identical to the ones of libsodium.
 */
object Ed25519 {
    const val PUBLIC_KEY_LENGTH = 32
    const val SEED_LENGTH = 32
    const val PRIVATE_KEY_LENGTH = 64
    const val SIGNATURE_LENGTH = 64

    fun generate(): KeyPair = fromSeed(Bytes.random(SEED_LENGTH))

    fun fromSeed(seed: ByteArray): KeyPair {
        require(seed.size == SEED_LENGTH) { "Ed25519 seed must be $SEED_LENGTH bytes." }
        val public = Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded
        return KeyPair(public, Bytes.concat(seed, public))
    }

    fun publicKey(privateKey: ByteArray): ByteArray =
        Ed25519PrivateKeyParameters(seedOf(privateKey), 0).generatePublicKey().encoded

    fun sign(message: ByteArray, privateKey: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(seedOf(privateKey), 0))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun verify(message: ByteArray, signature: ByteArray, publicKey: ByteArray): Boolean {
        if (signature.size != SIGNATURE_LENGTH || publicKey.size != PUBLIC_KEY_LENGTH) return false
        return try {
            val verifier = Ed25519Signer()
            verifier.init(false, Ed25519PublicKeyParameters(publicKey, 0))
            verifier.update(message, 0, message.size)
            verifier.verifySignature(signature)
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private fun seedOf(privateKey: ByteArray): ByteArray {
        require(privateKey.size == PRIVATE_KEY_LENGTH || privateKey.size == SEED_LENGTH) {
            "Ed25519 private key must be $PRIVATE_KEY_LENGTH bytes."
        }
        return privateKey.copyOfRange(0, SEED_LENGTH)
    }
}

/** HKDF-SHA256 (RFC 5869) without salt, as `HKDF.DeriveKey(SHA256, ikm, length, salt: null, info)` in .NET. */
object Hkdf {
    fun derive(ikm: ByteArray, info: String, length: Int = 32): ByteArray = derive(ikm, info.encodeToByteArray(), length)

    fun derive(ikm: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        val generator = HKDFBytesGenerator(SHA256Digest())
        generator.init(HKDFParameters(ikm, null, info))
        val out = ByteArray(length)
        generator.generateBytes(out, 0, length)
        return out
    }
}

/**
 * AES-256-GCM with a random 96-bit nonce and a 128-bit tag. The layout matches the Windows and macOS clients:
 * `nonce (12) ‖ tag (16) ‖ ciphertext`.
 */
object AesGcm {
    const val KEY_LENGTH = 32
    const val NONCE_LENGTH = 12
    const val TAG_LENGTH = 16
    const val OVERHEAD = NONCE_LENGTH + TAG_LENGTH

    fun newKey(): ByteArray = Bytes.random(KEY_LENGTH)

    fun encrypt(plaintext: ByteArray, key: ByteArray, associatedData: ByteArray? = null): ByteArray {
        require(key.size == KEY_LENGTH) { "AES-256 key must be $KEY_LENGTH bytes." }
        val nonce = Bytes.random(NONCE_LENGTH)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_LENGTH * 8, nonce))
        if (associatedData != null) cipher.updateAAD(associatedData)
        val sealed = cipher.doFinal(plaintext) // ciphertext ‖ tag
        val ctLength = sealed.size - TAG_LENGTH
        val out = ByteArray(OVERHEAD + ctLength)
        System.arraycopy(nonce, 0, out, 0, NONCE_LENGTH)
        System.arraycopy(sealed, ctLength, out, NONCE_LENGTH, TAG_LENGTH)
        System.arraycopy(sealed, 0, out, OVERHEAD, ctLength)
        return out
    }

    fun decrypt(blob: ByteArray, key: ByteArray, associatedData: ByteArray? = null): ByteArray {
        require(key.size == KEY_LENGTH) { "AES-256 key must be $KEY_LENGTH bytes." }
        if (blob.size <= OVERHEAD) throw CryptoFailure("Ciphertext is too short.")
        val ctLength = blob.size - OVERHEAD
        val sealed = ByteArray(ctLength + TAG_LENGTH)
        System.arraycopy(blob, OVERHEAD, sealed, 0, ctLength)
        System.arraycopy(blob, NONCE_LENGTH, sealed, ctLength, TAG_LENGTH)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_LENGTH * 8, blob, 0, NONCE_LENGTH),
            )
            if (associatedData != null) cipher.updateAAD(associatedData)
            cipher.doFinal(sealed)
        } catch (e: GeneralSecurityException) {
            throw CryptoFailure("Authenticated decryption failed.", e)
        }
    }
}

/**
 * Argon2id key of the vault: the "interactive" strength of libsodium as exposed by Sodium.Core
 * (4 passes, 32 MiB, one lane), 32-byte output, 16-byte salt, password encoded as UTF-8.
 */
object Argon2id {
    const val SALT_LENGTH = 16
    const val KEY_LENGTH = 32
    const val ITERATIONS = 4
    const val MEMORY_KIB = 32 * 1024
    const val PARALLELISM = 1

    fun newSalt(): ByteArray = Bytes.random(SALT_LENGTH)

    fun deriveKey(password: String, salt: ByteArray): ByteArray {
        require(salt.size == SALT_LENGTH) { "Argon2id salt must be $SALT_LENGTH bytes." }
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(ITERATIONS)
            .withMemoryAsKB(MEMORY_KIB)
            .withParallelism(PARALLELISM)
            .withSalt(salt)
            .build()
        val generator = Argon2BytesGenerator()
        generator.init(parameters)
        val passwordBytes = password.encodeToByteArray()
        val key = ByteArray(KEY_LENGTH)
        try {
            generator.generateBytes(passwordBytes, key)
        } finally {
            Bytes.wipe(passwordBytes)
        }
        return key
    }
}

/** ISO/IEC 7816-4 padding to a multiple of [DEFAULT_BLOCK] bytes: hides the exact length of a chat message. */
object MessagePadding {
    const val DEFAULT_BLOCK = 256

    fun pad(data: ByteArray, blockSize: Int = DEFAULT_BLOCK): ByteArray {
        require(blockSize > 0)
        val padded = ByteArray((data.size / blockSize + 1) * blockSize)
        System.arraycopy(data, 0, padded, 0, data.size)
        padded[data.size] = 0x80.toByte()
        return padded
    }

    fun unpad(padded: ByteArray): ByteArray {
        var index = padded.size - 1
        while (index >= 0 && padded[index] == 0.toByte()) index--
        if (index < 0 || padded[index] != 0x80.toByte()) throw CryptoFailure("Invalid message padding.")
        return padded.copyOfRange(0, index)
    }
}
