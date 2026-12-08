package com.gabrielechi.nox.core.crypto

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** End-to-end behaviour of PQXDH and ZKTF between two local identities. */
class PqxdhTest {
    private class Party(val name: String, hybrid: Boolean = true) {
        val x = X25519.generate()
        val ed = Ed25519.generate()
        val mlDsaSeed = MlDsa65.deriveIdentitySeed(ed.privateKey)
        val mlDsa: ByteArray? = if (hybrid) MlDsa65.publicKey(mlDsaSeed) else null
        val spk = X25519.generate()
        val opk = X25519.generate()
        val kem = MlKem768.generate()

        fun identity() = SenderIdentity(name, x.privateKey, x.publicKey, ed.publicKey, MlDsa65.publicKey(mlDsaSeed))

        fun bundle(withOpk: Boolean = true, kind: KemPreKeyKind = KemPreKeyKind.OneTime): PqxdhBundle {
            val spkMessage = Pqxdh.signedPreKeyMessage(5, spk.publicKey)
            val kemMessage = Pqxdh.kemPreKeyMessage(kind, 9, kem.publicKey)
            return PqxdhBundle(
                name, x.publicKey, ed.publicKey, 5, spk.publicKey, Ed25519.sign(spkMessage, ed.privateKey),
                if (withOpk) 11 else null, if (withOpk) opk.publicKey else null,
                9, kem.publicKey, Ed25519.sign(kemMessage, ed.privateKey), kind,
                mlDsa,
                mlDsa?.let { MlDsa65.sign(spkMessage, mlDsaSeed) },
                mlDsa?.let { MlDsa65.sign(kemMessage, mlDsaSeed) },
            )
        }

        fun keys(header: PqxdhHeader) = RecipientKeys(
            name, x.privateKey, x.publicKey, ed.publicKey, mlDsa,
            spk.privateKey, if (header.recipientOneTimePreKeyId != null) opk.privateKey else null, kem.privateKey,
        )
    }

    @Test
    fun hybridMessageRoundTrip() {
        val alice = Party("alice")
        val bob = Party("bob")
        val sealed = Pqxdh.seal(alice.identity(), bob.bundle(), "ciao Bob".encodeToByteArray())
        assertEquals(Pqxdh.ML_DSA_HEADER_VERSION, sealed.header.version)
        val header = Pqxdh.parseHeader(sealed.serializedHeader)
        val plain = Pqxdh.open(bob.keys(header), header, sealed.serializedHeader, sealed.ciphertext)
        assertEquals("ciao Bob", plain.decodeToString())
    }

    @Test
    fun classicalRecipientGetsVersion2WithoutOneTimePreKey() {
        val alice = Party("alice")
        val bob = Party("bob", hybrid = false)
        val sealed = Pqxdh.seal(alice.identity(), bob.bundle(withOpk = false, KemPreKeyKind.LastResort), byteArrayOf(1, 2, 3))
        assertEquals(Pqxdh.HEADER_VERSION, sealed.header.version)
        assertNull(sealed.header.senderMlDsaIdentityPublicKey)
        assertTrue("senderMlDsaIdentityPublicKey" !in sealed.serializedHeader.decodeToString())
        assertTrue("\"recipientOneTimePreKeyId\":null" in sealed.serializedHeader.decodeToString())
        val header = Pqxdh.parseHeader(sealed.serializedHeader)
        assertContentEquals(byteArrayOf(1, 2, 3), Pqxdh.open(bob.keys(header), header, sealed.serializedHeader, sealed.ciphertext))
    }

    @Test
    fun forgedMlDsaSignatureIsRejected() {
        val alice = Party("alice")
        val bob = Party("bob")
        val mallory = Party("mallory")
        val good = bob.bundle()
        val forged = PqxdhBundle(
            good.recipientUsername, good.x25519IdentityPublicKey, good.ed25519IdentityPublicKey, good.signedPreKeyId,
            good.signedPreKeyPublicKey, good.signedPreKeySignature, good.oneTimePreKeyId, good.oneTimePreKeyPublicKey,
            good.kemPreKeyId, good.kemPreKeyPublicKey, good.kemPreKeySignature, good.kemPreKeyKind,
            good.mlDsaIdentityPublicKey, good.signedPreKeyMlDsaSignature,
            MlDsa65.sign(Pqxdh.kemPreKeyMessage(good.kemPreKeyKind, good.kemPreKeyId, good.kemPreKeyPublicKey), mallory.mlDsaSeed),
        )
        assertFailsWith<CryptoFailure> { Pqxdh.seal(alice.identity(), forged, byteArrayOf(0)) }
    }

    @Test
    fun alteredHeaderFailsAuthentication() {
        val alice = Party("alice")
        val bob = Party("bob")
        val sealed = Pqxdh.seal(alice.identity(), bob.bundle(), "x".encodeToByteArray())
        val text = sealed.serializedHeader.decodeToString().replace("\"senderUsername\":\"alice\"", "\"senderUsername\":\"alicf\"")
        val header = Pqxdh.parseHeader(text.encodeToByteArray())
        assertFailsWith<CryptoFailure> { Pqxdh.open(bob.keys(header), header, text.encodeToByteArray(), sealed.ciphertext) }
    }

    @Test
    fun transferRootKeyAgreesOnBothSides() {
        val alice = Party("alice")
        val bob = Party("bob")
        val secret = Pqxdh.createSenderSecret(alice.identity(), bob.bundle())
        val header = Pqxdh.parseHeader(secret.serializedHeader)
        assertContentEquals(secret.rootKey, Pqxdh.createRecipientSecret(bob.keys(header), header))
    }

    @Test
    fun zktfRoundTripAndTamperDetection() {
        val key = AesGcm.newKey()
        for (size in listOf(0, 10, Zktf.CHUNK_SIZE, Zktf.CHUNK_SIZE * 2 + 17)) {
            val data = Bytes.random(size)
            val encrypted = ByteArrayOutputStream()
            assertEquals(size.toLong(), Zktf.encrypt(ByteArrayInputStream(data), encrypted, key))
            assertEquals(Zktf.encryptedLength(size.toLong()), encrypted.size().toLong())
            val decrypted = ByteArrayOutputStream()
            Zktf.decrypt(ByteArrayInputStream(encrypted.toByteArray()), decrypted, key)
            assertContentEquals(data, decrypted.toByteArray())
        }
        val encrypted = ByteArrayOutputStream().also { Zktf.encrypt(ByteArrayInputStream(Bytes.random(100)), it, key) }.toByteArray()
        encrypted[50] = (encrypted[50].toInt() xor 0x01).toByte()
        assertFailsWith<CryptoFailure> { Zktf.decrypt(ByteArrayInputStream(encrypted), ByteArrayOutputStream(), key) }
    }
}
