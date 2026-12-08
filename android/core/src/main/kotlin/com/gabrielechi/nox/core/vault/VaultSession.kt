package com.gabrielechi.nox.core.vault

import com.gabrielechi.nox.core.NoxException
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.api.ClientSession
import com.gabrielechi.nox.core.api.UpdateVaultRequest
import com.gabrielechi.nox.core.crypto.Bytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * The decrypted vault of the signed-in user and its Argon2id key, derived once at sign-in. Saves carry the vault
 * version: if another device saved first (409), the two vaults are merged ([VaultMerger]) and saved again.
 *
 * The vault is a mutable object shared by the chat, the prekey refresh and the screens: every read or change that
 * spans a suspension goes through [edit], which runs one block at a time (re-entrant within the same coroutine).
 */
class VaultSession(
    private val api: ApiClient,
    val session: ClientSession,
    val vault: UserKeyPayload,
    payloadKey: ByteArray,
) {
    private val keys = Mutex()
    private val consumedOneTime = mutableSetOf<Int>()
    private val consumedKem = mutableSetOf<Int>()
    private var key: ByteArray = payloadKey.copyOf()

    /** Version on the server, null when the server does not track versions (older than NOX 4.0). */
    var version: Long? = session.vaultVersion
        private set

    /** Copy of the Argon2id vault key, for keys derived from it (local chat archive). */
    val payloadKey: ByteArray get() = key.copyOf()

    /** Called when another device had replaced the identity: the local vault took the server's one. */
    var onIdentityReplaced: (() -> Unit)? = null

    fun setServerVersion(value: Long?) {
        version = value
        session.vaultVersion = value
    }

    /** A one-time prekey used here: a merge must not bring it back from the other device's vault. */
    fun markOneTimePreKeyConsumed(keyId: Int) {
        synchronized(consumedOneTime) { consumedOneTime += keyId }
    }

    fun markKemPreKeyConsumed(keyId: Int) {
        synchronized(consumedKem) { consumedKem += keyId }
    }

    /**
     * Runs [block] with exclusive access to the vault. Nested calls from the same coroutine (and its children
     * started inside the block) do not wait for themselves.
     */
    suspend fun <T> edit(block: suspend (UserKeyPayload) -> T): T {
        if (coroutineContext[Owner]?.session === this) return block(vault)
        return keys.withLock { withContext(Owner(this)) { block(vault) } }
    }

    /** The vault encrypted with the key of the sign-in (call inside [edit]). */
    fun encryptVault(): ByteArray = VaultCodec.encrypt(key, vault)

    /** Encrypts the vault with the key of the sign-in and saves it on the server (merging on a 409). */
    suspend fun save() = edit { saveLocked() }

    private suspend fun saveLocked() {
        repeat(MAXIMUM_MERGE_ATTEMPTS) {
            val encrypted = VaultCodec.encrypt(key, vault)
            val result = api.updateVault(UpdateVaultRequest(encrypted, version))
            if (result.saved) {
                session.encryptedKeyPayload = encrypted
                version = result.vaultVersion ?: version?.plus(1)
                session.vaultVersion = version
                synchronized(consumedOneTime) { consumedOneTime.clear() }
                synchronized(consumedKem) { consumedKem.clear() }
                return
            }
            val conflict = result.conflict!!
            val remote = withContext(Dispatchers.Default) { VaultCodec.decrypt(key, conflict.encryptedKeyPayload) }
            val oneTime = synchronized(consumedOneTime) { consumedOneTime.toSet() }
            val kem = synchronized(consumedKem) { consumedKem.toSet() }
            val replaced = VaultMerger.mergeInto(vault, remote, oneTime, kem)
            version = conflict.vaultVersion
            session.vaultVersion = version
            if (replaced) {
                // Nothing of ours belongs to the new identity: the server's vault is already current.
                session.encryptedKeyPayload = conflict.encryptedKeyPayload
                session.x25519PublicKey = vault.x25519IdentityPublicKey
                session.ed25519PublicKey = vault.ed25519IdentityPublicKey
                onIdentityReplaced?.invoke()
                return
            }
        }
        throw NoxException("TheVaultChangedOnAnotherDevice")
    }

    fun close() {
        Bytes.wipe(key)
        key = ByteArray(0)
    }

    private class Owner(val session: VaultSession) : AbstractCoroutineContextElement(Owner) {
        companion object Key : CoroutineContext.Key<Owner>
    }

    private companion object {
        const val MAXIMUM_MERGE_ATTEMPTS = 5
    }
}

/** Merge of two copies of the same vault saved by two devices of the same account. */
object VaultMerger {
    /**
     * Adds to [local] what only [remote] has: contacts (by username, the most recently trusted wins), prekeys still
     * valid on either side except those consumed locally, and the highest id counters. When the identity differs the
     * remote vault replaces the local one: returns true.
     */
    fun mergeInto(local: UserKeyPayload, remote: UserKeyPayload, consumedOneTime: Set<Int>, consumedKem: Set<Int>): Boolean {
        val sameIdentity = local.x25519IdentityPublicKey.contentEquals(remote.x25519IdentityPublicKey) &&
            local.ed25519IdentityPublicKey.contentEquals(remote.ed25519IdentityPublicKey)
        if (!sameIdentity) {
            local.copyFrom(remote)
            return true
        }
        for (contact in remote.trustedContacts) {
            val index = local.trustedContacts.indexOfFirst { it.username.equals(contact.username, ignoreCase = true) }
            if (index < 0) local.trustedContacts += contact
            else if (contact.trustedAtUtc > local.trustedContacts[index].trustedAtUtc) local.trustedContacts[index] = contact
        }
        val now = Instant.now()

        val signed = (listOfNotNull(local.signedPreKey, remote.signedPreKey) + local.previousSignedPreKeys + remote.previousSignedPreKeys)
            .distinctBy { it.keyId }
        val current = listOfNotNull(local.signedPreKey, remote.signedPreKey).maxByOrNull { it.keyId }
        local.signedPreKey = current?.let { c -> signed.first { it.keyId == c.keyId } }
        local.previousSignedPreKeys = signed.filter { it.keyId != current?.keyId }.toMutableList()
        local.previousSignedPreKeys.forEach { if (it.retiredAtUtc == null) it.retiredAtUtc = now }
        local.nextSignedPreKeyId = maxOf(local.nextSignedPreKeyId, remote.nextSignedPreKeyId)

        local.oneTimePreKeys = (local.oneTimePreKeys + remote.oneTimePreKeys).distinctBy { it.keyId }
            .filter { it.keyId !in consumedOneTime }.toMutableList()
        local.nextOneTimePreKeyId = maxOf(local.nextOneTimePreKeyId, remote.nextOneTimePreKeyId)

        local.kemOneTimePreKeys = (local.kemOneTimePreKeys + remote.kemOneTimePreKeys).distinctBy { it.keyId }
            .filter { it.keyId !in consumedKem }.toMutableList()
        val lastResorts = (listOfNotNull(local.kemLastResortPreKey, remote.kemLastResortPreKey) +
            local.previousKemLastResortPreKeys + remote.previousKemLastResortPreKeys).distinctBy { it.keyId }
        val currentLastResort = listOfNotNull(local.kemLastResortPreKey, remote.kemLastResortPreKey).maxByOrNull { it.keyId }
        local.kemLastResortPreKey = currentLastResort?.let { c -> lastResorts.first { it.keyId == c.keyId } }
        local.kemLastResortPreKey?.retiredAtUtc = null
        local.previousKemLastResortPreKeys = lastResorts.filter { it.keyId != currentLastResort?.keyId }.toMutableList()
        local.previousKemLastResortPreKeys.forEach { if (it.retiredAtUtc == null) it.retiredAtUtc = now }
        local.nextKemPreKeyId = maxOf(local.nextKemPreKeyId, remote.nextKemPreKeyId)
        return false
    }
}
