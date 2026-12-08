package com.gabrielechi.nox.core.crypto

import java.util.Locale

/**
 * Safety numbers of an identity, as shown to users to verify each other.
 *
 * `SHA-256(context ‖ int32LE(len(u)) ‖ u ‖ X25519 ‖ Ed25519 [‖ ML-DSA])` where `u` is the trimmed, lower-cased
 * username in UTF-8. Version 1 ("NOX-FINGERPRINT-V1") covers the classical keys, version 2 ("NOX-FINGERPRINT-V2",
 * NOX 5.0) also the ML-DSA-65 key.
 */
object Fingerprints {
    private const val CONTEXT_V1 = "NOX-FINGERPRINT-V1"
    private const val CONTEXT_V2 = "NOX-FINGERPRINT-V2"

    fun v1(username: String, x25519: ByteArray, ed25519: ByteArray): ByteArray =
        compute(CONTEXT_V1, username, x25519, ed25519, null)

    fun v2(username: String, x25519: ByteArray, ed25519: ByteArray, mlDsa: ByteArray): ByteArray =
        compute(CONTEXT_V2, username, x25519, ed25519, mlDsa)

    /** The fingerprint of the identity: version 2 when the ML-DSA key is known, else version 1. */
    fun of(username: String, x25519: ByteArray, ed25519: ByteArray, mlDsa: ByteArray?): ByteArray =
        if (mlDsa != null) v2(username, x25519, ed25519, mlDsa) else v1(username, x25519, ed25519)

    /** Upper-case hex in groups of four digits: "CD56 EA49 …", first [bytesToShow] bytes. */
    fun format(fingerprint: ByteArray, bytesToShow: Int = 16): String {
        require(bytesToShow in 1..fingerprint.size)
        return Bytes.toHex(fingerprint.copyOfRange(0, bytesToShow)).chunked(4).joinToString(" ")
    }

    fun normalizeUsername(username: String): String = username.trim().lowercase(Locale.ROOT)

    private fun compute(context: String, username: String, x25519: ByteArray, ed25519: ByteArray, mlDsa: ByteArray?): ByteArray {
        require(username.isNotBlank()) { "Username is required." }
        require(x25519.size == X25519.KEY_LENGTH) { "X25519 identity public key must be 32 bytes." }
        require(ed25519.size == Ed25519.PUBLIC_KEY_LENGTH) { "Ed25519 identity public key must be 32 bytes." }
        require(mlDsa == null || mlDsa.size == MlDsa65.PUBLIC_KEY_LENGTH) { "ML-DSA identity public key must be 1952 bytes." }
        val name = normalizeUsername(username).encodeToByteArray()
        return Bytes.sha256(
            context.encodeToByteArray(), Bytes.int32Le(name.size), name, x25519, ed25519, mlDsa ?: ByteArray(0),
        )
    }
}
