package com.gabrielechi.nox.core.vault

import com.gabrielechi.nox.core.api.PreKeyBundleResponse
import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.crypto.Fingerprints
import com.gabrielechi.nox.core.crypto.MlDsa65

/**
 * The ML-DSA-65 identity key of NOX 5.0 and the fingerprints. The private key is never stored: it is derived from the
 * Ed25519 identity of the vault, so every device of the account has the same key.
 */
object IdentityKeys {
    private val publicKeys = HashMap<String, ByteArray>()

    /** ML-DSA-65 public key (1952 bytes) of the identity whose Ed25519 private key is given. Cached: keygen is slow. */
    fun mlDsaPublicKey(ed25519PrivateKey: ByteArray): ByteArray {
        val cacheKey = Bytes.toBase64(Bytes.sha256(ed25519PrivateKey))
        synchronized(publicKeys) { publicKeys[cacheKey]?.let { return it.copyOf() } }
        val seed = MlDsa65.deriveIdentitySeed(ed25519PrivateKey)
        try {
            val public = MlDsa65.publicKey(seed)
            synchronized(publicKeys) { publicKeys[cacheKey] = public }
            return public.copyOf()
        } finally {
            Bytes.wipe(seed)
        }
    }

    fun mlDsaPublicKey(vault: UserKeyPayload): ByteArray = mlDsaPublicKey(vault.ed25519IdentityPrivateKey)

    /** Deterministic ML-DSA-65 signature of [message] with the identity of [vault]. */
    fun signWithMlDsa(vault: UserKeyPayload, message: ByteArray): ByteArray {
        val seed = MlDsa65.deriveIdentitySeed(vault.ed25519IdentityPrivateKey)
        try {
            return MlDsa65.sign(message, seed)
        } finally {
            Bytes.wipe(seed)
        }
    }

    /** Fingerprint V2, 16 groups of 4 hexadecimal characters. */
    fun fingerprint(username: String, x25519: ByteArray, ed25519: ByteArray, mlDsa: ByteArray): String =
        Fingerprints.v2(username, x25519, ed25519, mlDsa).let { Fingerprints.format(it, it.size) }

    fun fingerprint(username: String, vault: UserKeyPayload): String =
        fingerprint(username, vault.x25519IdentityPublicKey, vault.ed25519IdentityPublicKey, mlDsaPublicKey(vault))

    /** Fingerprint of a trusted contact: V2, or the NOX 4.x one for a contact without ML-DSA key. */
    fun fingerprint(contact: TrustedContact): String {
        contact.mlDsaIdentityPublicKey?.let {
            return fingerprint(contact.username, contact.x25519IdentityPublicKey, contact.ed25519IdentityPublicKey, it)
        }
        val hash = Fingerprints.v1(contact.username, contact.x25519IdentityPublicKey, contact.ed25519IdentityPublicKey)
        return Fingerprints.format(hash, hash.size)
    }

    /** The trusted keys of [contact] are exactly these, ML-DSA key included. */
    fun matches(contact: TrustedContact, x25519: ByteArray, ed25519: ByteArray, mlDsa: ByteArray?): Boolean =
        contact.mlDsaIdentityPublicKey != null && mlDsa != null &&
            contact.x25519IdentityPublicKey.contentEquals(x25519) &&
            contact.ed25519IdentityPublicKey.contentEquals(ed25519) &&
            contact.mlDsaIdentityPublicKey!!.contentEquals(mlDsa)

    /** A bundle of NOX 5.0: ML-DSA identity key and both ML-DSA prekey signatures. */
    fun hasMlDsa(bundle: PreKeyBundleResponse): Boolean =
        bundle.mlDsaIdentityPublicKey?.size == MlDsa65.PUBLIC_KEY_LENGTH &&
            bundle.signedPreKeyMlDsaSignature?.size == MlDsa65.SIGNATURE_LENGTH &&
            bundle.kemPreKeyMlDsaSignature?.size == MlDsa65.SIGNATURE_LENGTH
}
