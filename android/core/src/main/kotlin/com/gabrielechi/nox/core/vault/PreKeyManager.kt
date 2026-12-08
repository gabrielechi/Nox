package com.gabrielechi.nox.core.vault

import com.gabrielechi.nox.core.NoxException
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.api.KemPreKeyDto
import com.gabrielechi.nox.core.api.OneTimePreKeyDto
import com.gabrielechi.nox.core.api.PreKeyStatusResponse
import com.gabrielechi.nox.core.api.ResetKemPreKeysRequest
import com.gabrielechi.nox.core.api.UploadKemOneTimePreKeysRequest
import com.gabrielechi.nox.core.api.UploadOneTimePreKeysRequest
import com.gabrielechi.nox.core.api.UploadSignedPreKeyRequest
import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.crypto.Ed25519
import com.gabrielechi.nox.core.crypto.KemPreKeyKind
import com.gabrielechi.nox.core.crypto.MlKem768
import com.gabrielechi.nox.core.crypto.Pqxdh
import com.gabrielechi.nox.core.crypto.X25519
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant

/** The prekeys on the server and the vault disagree in a way only an identity recovery can fix. */
class PreKeySynchronizationException : NoxException("TheServerSOneTimePre")

/**
 * Keeps the prekeys on the server in line with the vault: signed prekey (rotated every 48 h), X25519 one-time prekeys
 * and the ML-KEM-768 one-time and last-resort prekeys of the chat, all topped up to [TARGET] when [REFILL_THRESHOLD]
 * or fewer are left. The signed prekey and every ML-KEM prekey carry an Ed25519 and an ML-DSA-65 signature.
 */
class PreKeyManager(private val now: () -> Instant = Instant::now) {
    /** True when the last check had to replace the ML-KEM keys (vault saved by an old client). */
    var lastCheckResetKemPreKeys = false
        private set

    /** Brings the server in line with [vault]. Returns true when the vault changed (the caller saves it). */
    suspend fun ensurePreKeys(api: ApiClient, vault: UserKeyPayload): Boolean {
        val status = api.preKeyStatus()
        var changed = pruneExpiredKeyMaterial(vault)
        lastCheckResetKemPreKeys = false
        if (!serverOneTimePreKeysMatchVault(status, vault)) throw PreKeySynchronizationException()

        val mlDsa = status.supportsMlDsa == true
        if (mlDsa) {
            val identity = withContext(Dispatchers.Default) { IdentityKeys.mlDsaPublicKey(vault) }
            val published = status.mlDsaIdentityPublicKey
            if (published == null) api.setMlDsaIdentityKey(identity)
            else if (!published.contentEquals(identity)) throw PreKeySynchronizationException()
        }
        val signed = vault.signedPreKey
        val mustRotate = (mlDsa && status.signedPreKeyHasMlDsaSignature != true) ||
            !status.hasSignedPreKey || signed == null || status.signedPreKeyId != signed.keyId ||
            Duration.between(signed.createdAtUtc, now()) >= SIGNED_PRE_KEY_LIFETIME ||
            status.signedPreKeyExpiresAtUtc?.let { it <= now() } == true
        if (mustRotate) {
            createAndUploadSignedPreKey(api, vault)
            changed = true
        }
        if (status.availableOneTimePreKeys <= REFILL_THRESHOLD) {
            val count = (TARGET - status.availableOneTimePreKeys).coerceIn(MINIMUM_X25519_UPLOAD, MAXIMUM_UPLOAD)
            val keys = generateOneTimePreKeys(vault, count, isUploaded = false)
            api.uploadOneTimePreKeys(UploadOneTimePreKeysRequest(keys.map { OneTimePreKeyDto(it.keyId, it.publicKey) }))
            keys.forEach { it.isUploaded = true }
            vault.oneTimePreKeys += keys
            changed = true
        }
        // A server older than NOX 4.0 does not report ML-KEM keys: the chat is not available there.
        status.availableKemOneTimePreKeys?.let { changed = ensureKemPreKeys(api, vault, status, it) || changed }
        return changed
    }

    private suspend fun ensureKemPreKeys(api: ApiClient, vault: UserKeyPayload, status: PreKeyStatusResponse, available: Int): Boolean {
        if (!serverKemPreKeysMatchVault(status, vault) || (status.kemPreKeysWithoutMlDsaSignature ?: 0) > 0) {
            resetKemPreKeys(api, vault)
            lastCheckResetKemPreKeys = true
            return true
        }
        var changed = false
        val time = now()
        val lastResort = vault.kemLastResortPreKey
        if (lastResort == null || status.hasLastResortKemPreKey != true ||
            Duration.between(lastResort.createdAtUtc, time) >= KEM_LAST_RESORT_LIFETIME
        ) {
            val fresh = generateKemPreKey(vault, time)
            api.uploadKemLastResortPreKey(withContext(Dispatchers.Default) { toDto(vault, fresh, KemPreKeyKind.LastResort) })
            retireLastResort(vault, time)
            vault.kemLastResortPreKey = fresh
            changed = true
        }
        if (available <= REFILL_THRESHOLD) {
            val count = minOf(TARGET - available, MAXIMUM_UPLOAD)
            val keys = List(count) { generateKemPreKey(vault, time) }
            val dtos = withContext(Dispatchers.Default) { keys.map { toDto(vault, it, KemPreKeyKind.OneTime) } }
            api.uploadKemOneTimePreKeys(UploadKemOneTimePreKeysRequest(dtos))
            vault.kemOneTimePreKeys += keys
            changed = true
        }
        return changed
    }

    /** Replaces every ML-KEM key on the server with a fresh last-resort key and [TARGET] one-time keys. */
    suspend fun resetKemPreKeys(api: ApiClient, vault: UserKeyPayload) {
        val time = now()
        // Old ids may still be named by messages on their way: new keys start from a random high id.
        vault.nextKemPreKeyId = maxOf(vault.nextKemPreKeyId, 1_000_000 + Bytes.random.nextInt(999_000_000))
        val lastResort = generateKemPreKey(vault, time)
        val oneTime = List(TARGET) { generateKemPreKey(vault, time) }
        val request = withContext(Dispatchers.Default) {
            ResetKemPreKeysRequest(toDto(vault, lastResort, KemPreKeyKind.LastResort), oneTime.map { toDto(vault, it, KemPreKeyKind.OneTime) })
        }
        api.resetKemPreKeys(request)
        vault.kemOneTimePreKeys.filter { it.retiredAtUtc == null }.forEach { it.retiredAtUtc = time }
        retireLastResort(vault, time)
        vault.kemLastResortPreKey = lastResort
        vault.kemOneTimePreKeys += oneTime
    }

    /**
     * Fresh prekeys for an identity recovery: the old decryption keys are kept (retired) when the identity stays,
     * dropped when it is replaced.
     */
    suspend fun prepareFreshRecoveryBundle(vault: UserKeyPayload, preservePreviousDecryptionKeys: Boolean) {
        val time = now()
        if (preservePreviousDecryptionKeys) {
            archiveCurrentSignedPreKey(vault, time)
            vault.oneTimePreKeys.forEach { it.isUsed = true; it.isUploaded = false; it.retiredAtUtc = time }
            vault.kemOneTimePreKeys.filter { it.retiredAtUtc == null }.forEach { it.retiredAtUtc = time }
            retireLastResort(vault, time)
        } else {
            vault.signedPreKey = null
            vault.previousSignedPreKeys.clear()
            vault.oneTimePreKeys.clear()
            vault.kemOneTimePreKeys.clear()
            vault.kemLastResortPreKey = null
            vault.previousKemLastResortPreKeys.clear()
        }
        withContext(Dispatchers.Default) {
            vault.signedPreKey = generateSignedPreKey(vault, time)
            vault.oneTimePreKeys += generateOneTimePreKeys(vault, TARGET, isUploaded = true)
            vault.kemLastResortPreKey = generateKemPreKey(vault, time)
            vault.kemOneTimePreKeys += List(TARGET) { generateKemPreKey(vault, time) }
        }
        pruneExpiredKeyMaterial(vault)
    }

    /** ML-KEM keys of a recovery bundle prepared by [prepareFreshRecoveryBundle], signed with the vault identity. */
    suspend fun buildKemRecoveryKeys(vault: UserKeyPayload): Pair<KemPreKeyDto, List<KemPreKeyDto>> = withContext(Dispatchers.Default) {
        val lastResort = vault.kemLastResortPreKey ?: throw NoxException("CouldNotGenerateASignedPre")
        toDto(vault, lastResort, KemPreKeyKind.LastResort) to
            vault.kemOneTimePreKeys.filter { it.retiredAtUtc == null }.map { toDto(vault, it, KemPreKeyKind.OneTime) }
    }

    private suspend fun createAndUploadSignedPreKey(api: ApiClient, vault: UserKeyPayload) {
        val time = now()
        val (key, mlDsaSignature) = withContext(Dispatchers.Default) {
            val key = generateSignedPreKey(vault, time)
            key to signedPreKeyMlDsaSignature(vault, key)
        }
        api.uploadSignedPreKey(UploadSignedPreKeyRequest(key.keyId, key.publicKey, key.signature, mlDsaSignature))
        archiveCurrentSignedPreKey(vault, time)
        vault.signedPreKey = key
    }

    private fun generateSignedPreKey(vault: UserKeyPayload, createdAt: Instant): SignedPreKeyState {
        val pair = X25519.generate()
        val keyId = maxOf(vault.nextSignedPreKeyId, (vault.signedPreKey?.keyId ?: 0) + 1, 1)
        vault.nextSignedPreKeyId = Math.addExact(keyId, 1)
        val signature = Ed25519.sign(Pqxdh.signedPreKeyMessage(keyId, pair.publicKey), vault.ed25519IdentityPrivateKey)
        return SignedPreKeyState(keyId, pair.publicKey, pair.privateKey, signature, createdAt)
    }

    private fun generateOneTimePreKeys(vault: UserKeyPayload, count: Int, isUploaded: Boolean): List<OneTimePreKeyState> {
        val time = now()
        return List(count) {
            val pair = X25519.generate()
            val keyId = maxOf(vault.nextOneTimePreKeyId, 1)
            vault.nextOneTimePreKeyId = Math.addExact(keyId, 1)
            OneTimePreKeyState(keyId, pair.publicKey, pair.privateKey, isUploaded, isUsed = false, createdAtUtc = time)
        }
    }

    private fun generateKemPreKey(vault: UserKeyPayload, createdAt: Instant): KemPreKeyState {
        val keyId = maxOf(vault.nextKemPreKeyId, 1)
        vault.nextKemPreKeyId = Math.addExact(keyId, 1)
        return KemPreKeyState(keyId, MlKem768.generate().privateKey, createdAt)
    }

    /** Public key rebuilt from the seed, with its Ed25519 and ML-DSA-65 signatures by the vault identity. */
    private fun toDto(vault: UserKeyPayload, key: KemPreKeyState, kind: KemPreKeyKind): KemPreKeyDto {
        val publicKey = MlKem768.publicKey(key.privateKey)
        val message = Pqxdh.kemPreKeyMessage(kind, key.keyId, publicKey)
        return KemPreKeyDto(key.keyId, publicKey, Ed25519.sign(message, vault.ed25519IdentityPrivateKey), IdentityKeys.signWithMlDsa(vault, message))
    }

    private fun pruneExpiredKeyMaterial(vault: UserKeyPayload): Boolean {
        var changed = false
        val cutoff = now() - PREVIOUS_SIGNED_PRE_KEY_RETENTION
        vault.previousSignedPreKeys.filter { it.retiredAtUtc?.isBefore(cutoff) == true }.forEach {
            Bytes.wipe(it.privateKey); vault.previousSignedPreKeys.remove(it); changed = true
        }
        vault.oneTimePreKeys.filter { it.isUsed && (it.retiredAtUtc == null || it.retiredAtUtc!!.isBefore(cutoff)) }.forEach {
            Bytes.wipe(it.privateKey); vault.oneTimePreKeys.remove(it); changed = true
        }
        val kemCutoff = now() - RETIRED_KEM_PRE_KEY_RETENTION
        vault.previousKemLastResortPreKeys.filter { it.retiredAtUtc?.isBefore(kemCutoff) == true }.forEach {
            Bytes.wipe(it.privateKey); vault.previousKemLastResortPreKeys.remove(it); changed = true
        }
        vault.kemOneTimePreKeys.filter { it.retiredAtUtc?.isBefore(kemCutoff) == true }.forEach {
            Bytes.wipe(it.privateKey); vault.kemOneTimePreKeys.remove(it); changed = true
        }
        return changed
    }

    companion object {
        const val TARGET = 50
        const val REFILL_THRESHOLD = 25
        private const val MINIMUM_X25519_UPLOAD = 25
        private const val MAXIMUM_UPLOAD = 100
        private val SIGNED_PRE_KEY_LIFETIME: Duration = Duration.ofHours(48)
        private val PREVIOUS_SIGNED_PRE_KEY_RETENTION: Duration = Duration.ofHours(25)
        private val KEM_LAST_RESORT_LIFETIME: Duration = Duration.ofHours(48)
        private val RETIRED_KEM_PRE_KEY_RETENTION: Duration = Duration.ofDays(7)

        /** ML-DSA-65 signature of a signed prekey (same message as the Ed25519 one), rebuilt when needed. */
        fun signedPreKeyMlDsaSignature(vault: UserKeyPayload, key: SignedPreKeyState): ByteArray =
            IdentityKeys.signWithMlDsa(vault, Pqxdh.signedPreKeyMessage(key.keyId, key.publicKey))

        private fun retireLastResort(vault: UserKeyPayload, time: Instant) {
            val current = vault.kemLastResortPreKey ?: return
            current.retiredAtUtc = time
            vault.previousKemLastResortPreKeys.removeAll { it.keyId == current.keyId }
            vault.previousKemLastResortPreKeys += current
            vault.kemLastResortPreKey = null
        }

        private fun archiveCurrentSignedPreKey(vault: UserKeyPayload, time: Instant) {
            val current = vault.signedPreKey ?: return
            current.retiredAtUtc = time
            vault.previousSignedPreKeys.removeAll { it.keyId == current.keyId }
            vault.previousSignedPreKeys += current
        }

        private fun serverOneTimePreKeysMatchVault(status: PreKeyStatusResponse, vault: UserKeyPayload): Boolean {
            if (status.availableOneTimePreKeyDetails.size != status.availableOneTimePreKeys) return false
            val local = vault.oneTimePreKeys.filter { !it.isUsed }.groupBy { it.keyId }
            if (local.values.any { it.size > 1 }) return false
            return status.availableOneTimePreKeyDetails.all { server ->
                local[server.keyId]?.single()?.publicKey?.contentEquals(server.publicKey) == true
            }
        }

        /** Every ML-KEM key offered by the server must have its private key in the vault, and vice versa. */
        fun serverKemPreKeysMatchVault(status: PreKeyStatusResponse, vault: UserKeyPayload): Boolean {
            val localOneTime = vault.kemOneTimePreKeys.filter { it.retiredAtUtc == null }.map { it.keyId }.toSet()
            val serverOneTime = status.availableKemOneTimePreKeyIds ?: emptyList()
            if (serverOneTime.any { it !in localOneTime }) return false
            if (status.hasLastResortKemPreKey == true) return vault.kemLastResortPreKey?.keyId == status.lastResortKemPreKeyId
            return serverOneTime.isNotEmpty() || (localOneTime.isEmpty() && vault.kemLastResortPreKey == null)
        }
    }
}
