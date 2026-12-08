package com.gabrielechi.nox.core.crypto

import com.gabrielechi.nox.core.json.parseGuid
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Compatibility with the desktop clients. `zk-e2ee-v3.json` holds values produced by the .NET CryptoEngine
 * (libsodium, BouncyCastle C#, .NET AES-GCM/HKDF); `fips-reference.json` holds ML-KEM/ML-DSA values computed with
 * independent pure-Python implementations of FIPS 203/204 (kyber-py, dilithium-py).
 */
class CryptoVectorsTest {
    private val v = load("/vectors/zk-e2ee-v3.json")
    private val pq = load("/vectors/fips-reference.json")

    private fun load(path: String): JsonObject =
        Json.parseToJsonElement(javaClass.getResource(path)!!.readText()).jsonObject

    private fun JsonObject.hex(key: String) = Bytes.fromHex(this[key]!!.jsonPrimitive.content)
    private fun JsonObject.str(key: String) = this[key]!!.jsonPrimitive.content
    private fun JsonObject.obj(key: String) = this[key]!!.jsonObject

    @Test
    fun x25519MatchesLibsodium() {
        val x = v.obj("x25519")
        assertContentEquals(x.hex("pubA"), X25519.publicKey(x.hex("privA")))
        assertContentEquals(x.hex("pubB"), X25519.publicKey(x.hex("privB")))
        assertContentEquals(x.hex("shared"), X25519.agree(x.hex("privA"), x.hex("pubB")))
        assertContentEquals(x.hex("shared"), X25519.agree(x.hex("privB"), x.hex("pubA")))
    }

    @Test
    fun x25519RejectsLowOrderPoint() {
        assertFailsWith<CryptoFailure> { X25519.agree(X25519.generate().privateKey, ByteArray(32)) }
    }

    @Test
    fun ed25519SignaturesAreIdenticalToLibsodium() {
        val e = v.obj("ed25519")
        val private = e.hex("priv64")
        assertContentEquals(e.hex("pub"), Ed25519.publicKey(private))
        assertContentEquals(private, Ed25519.fromSeed(private.copyOf(32)).privateKey)
        assertContentEquals(e.hex("signature"), Ed25519.sign(e.hex("message"), private))
        assertTrue(Ed25519.verify(e.hex("message"), e.hex("signature"), e.hex("pub")))
        val tampered = e.hex("message").also { it[0] = (it[0] + 1).toByte() }
        assertTrue(!Ed25519.verify(tampered, e.hex("signature"), e.hex("pub")))
    }

    @Test
    fun argon2idUsesTheInteractiveStrengthOfSodiumCore() {
        val a = v.obj("argon2id")
        assertContentEquals(a.hex("key"), Argon2id.deriveKey(a.str("password"), a.hex("salt")))
    }

    @Test
    fun aesGcmReadsTheDesktopLayout() {
        val a = v.obj("aesgcm")
        assertContentEquals(a.hex("plaintext"), AesGcm.decrypt(a.hex("blob"), a.hex("key")))
        val blob = a.hex("blob").also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertFailsWith<CryptoFailure> { AesGcm.decrypt(blob, a.hex("key")) }
    }

    @Test
    fun aesGcmRoundTripWithAssociatedData() {
        val key = AesGcm.newKey()
        val sealed = AesGcm.encrypt("ciao".encodeToByteArray(), key, "ad".encodeToByteArray())
        assertEquals(4 + AesGcm.OVERHEAD, sealed.size)
        assertEquals("ciao", AesGcm.decrypt(sealed, key, "ad".encodeToByteArray()).decodeToString())
        assertFailsWith<CryptoFailure> { AesGcm.decrypt(sealed, key, "AD".encodeToByteArray()) }
    }

    @Test
    fun hkdfAndFileKeys() {
        val h = v.obj("hkdf")
        assertContentEquals(h.hex("okm"), Hkdf.derive(h.hex("ikm"), h.str("info")))
        val f = v.obj("fileKeys")
        val keys = FileKeys.derive(f.hex("root"), parseGuid(f.str("transferId")), f["fileIndex"]!!.jsonPrimitive.int)
        assertContentEquals(f.hex("fileKey"), keys.contentKey)
        assertContentEquals(f.hex("metadataKey"), keys.metadataKey)
    }

    @Test
    fun fingerprintV1() {
        val f = v.obj("fingerprint")
        val fp = Fingerprints.v1(f.str("username"), f.hex("x25519Pub"), f.hex("ed25519Pub"))
        assertContentEquals(f.hex("fingerprint"), fp)
        assertEquals(f.str("formatted32"), Fingerprints.format(fp, 32))
        assertEquals(f.str("formatted16"), Fingerprints.format(fp))
    }

    @Test
    fun fileMetadataFromDesktop() {
        val m = v.obj("metadata")
        val metadata = FileMetadata.unprotect(m.hex("blob"), m.hex("key"))
        assertEquals(m.str("originalFileName"), metadata.originalFileName)
        assertEquals(m["plaintextLength"]!!.jsonPrimitive.content.toLong(), metadata.plaintextLength)
        assertEquals(Instant.parse("2026-11-08T18:30:05Z"), metadata.lastModifiedUtc)
        val again = FileMetadata.unprotect(metadata.protect(m.hex("key")), m.hex("key"))
        assertEquals(metadata, again)
    }

    @Test
    fun x3dhRecipientSecretOfNox3Transfers() {
        for (name in listOf("x3dhWithOpk", "x3dhWithoutOpk")) {
            val x = v.obj(name)
            val header = X3dh.parseHeader(Bytes.fromBase64(x.str("header")))
            val opk = x["oneTimePreKeyPriv"]?.jsonPrimitive?.takeIf { it.isString }?.content?.let(Bytes::fromHex)
            val root = X3dh.createRecipientSecret(x.hex("recipientIdentityPriv"), x.hex("signedPreKeyPriv"), opk, header)
            assertContentEquals(x.hex("rootKey"), root, name)
            assertEquals(X3dh.HEADER_VERSION, Pqxdh.headerVersion(Bytes.fromBase64(x.str("header"))))
        }
    }

    @Test
    fun vaultOfDesktopClientDecrypts() {
        val vault = v.obj("vault")
        val key = Argon2id.deriveKey(vault.str("password"), vault.hex("salt"))
        val json = AesGcm.decrypt(Bytes.fromBase64(vault.str("blob")), key).decodeToString()
        assertEquals(vault.str("json"), json)
    }

    @Test
    fun mlDsaIdentityMatchesFips204Reference() {
        val m = pq.obj("mldsa")
        val seed = MlDsa65.deriveIdentitySeed(m.hex("ed25519Priv64"))
        assertContentEquals(m.hex("seed"), seed)
        val public = MlDsa65.publicKey(seed)
        assertEquals(MlDsa65.PUBLIC_KEY_LENGTH, public.size)
        assertEquals(m.str("publicKeySha256"), Bytes.sha256(public).hex())
        val signature = MlDsa65.sign(m.hex("message"), seed)
        assertEquals(MlDsa65.SIGNATURE_LENGTH, signature.size)
        assertEquals(m.str("signatureSha256"), Bytes.sha256(signature).hex(), "deterministic signature with context")
        assertTrue(MlDsa65.verify(m.hex("message"), signature, public))
        assertTrue(!MlDsa65.verify(m.hex("message").copyOf(10), signature, public))
    }

    @Test
    fun mlKemMatchesFips203Reference() {
        val k = pq.obj("mlkem")
        val public = MlKem768.publicKey(k.hex("seed"))
        assertEquals(k.str("publicKeySha256"), Bytes.sha256(public).hex())
        val encapsulation = MlKem768.encapsulate(public, k.hex("m"))
        assertContentEquals(k.hex("ciphertext"), encapsulation.ciphertext)
        assertContentEquals(k.hex("sharedSecret"), encapsulation.sharedSecret)
        assertContentEquals(k.hex("sharedSecret"), MlKem768.decapsulate(k.hex("seed"), k.hex("ciphertext")))
    }

    @Test
    fun mlKemGeneratedSeedRoundTrip() {
        val pair = MlKem768.generate()
        assertEquals(MlKem768.SEED_LENGTH, pair.privateKey.size)
        assertContentEquals(pair.publicKey, MlKem768.publicKey(pair.privateKey))
        val encapsulation = MlKem768.encapsulate(pair.publicKey)
        assertContentEquals(encapsulation.sharedSecret, MlKem768.decapsulate(pair.privateKey, encapsulation.ciphertext))
    }

    @Test
    fun paddingRoundTrip() {
        for (size in listOf(0, 1, 255, 256, 1000)) {
            val data = Bytes.random(size)
            val padded = MessagePadding.pad(data)
            assertEquals(0, padded.size % 256)
            assertContentEquals(data, MessagePadding.unpad(padded))
        }
        assertFailsWith<CryptoFailure> { MessagePadding.unpad(ByteArray(256)) }
    }
}
