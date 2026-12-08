package com.gabrielechi.nox.core.account

import com.gabrielechi.nox.core.NoxException
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.api.ClientSession
import com.gabrielechi.nox.core.api.CurrentUserResponse
import com.gabrielechi.nox.core.api.OneTimePreKeyDto
import com.gabrielechi.nox.core.api.RecoverIdentityBundleRequest
import com.gabrielechi.nox.core.api.RegisterRequest
import com.gabrielechi.nox.core.crypto.Argon2id
import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.crypto.Ed25519
import com.gabrielechi.nox.core.crypto.Fingerprints
import com.gabrielechi.nox.core.crypto.X25519
import com.gabrielechi.nox.core.userFacingError
import com.gabrielechi.nox.core.vault.IdentityKeys
import com.gabrielechi.nox.core.vault.PreKeyManager
import com.gabrielechi.nox.core.vault.PreKeySynchronizationException
import com.gabrielechi.nox.core.vault.UserKeyPayload
import com.gabrielechi.nox.core.vault.VaultCodec
import com.gabrielechi.nox.core.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The public keys on the server differ from those in the vault: the user decides what to do. */
class IdentityMismatch(val vaultFingerprint: String, val serverFingerprint: String)

enum class IdentityChoice {
    /** Stop signing in: nothing changes on the server. */
    Cancel,

    /** Publish again the identity kept in the vault (with fresh prekeys). */
    RestoreFromVault,

    /** Delete the old identity and create a new one: contacts must compare the fingerprint again. */
    CreateNewIdentity,
}

/** A completed sign-in: the open vault, the server's view of the account and what was repaired on the way. */
class SignedIn(
    val vault: VaultSession,
    val user: CurrentUserResponse,
    /** Set when the identity on the server was restored or replaced during this sign-in. */
    val recovery: IdentityChoice?,
)

/**
 * Sign-in and registration, as on the desktop clients: health check → username check → login → Argon2id (once) →
 * vault decrypted → own identity compared with the server's → prekeys brought in line → vault saved.
 */
class AccountService(private val api: ApiClient, private val preKeys: PreKeyManager = PreKeyManager()) {

    /** Checks that a NOX server answers at [serverUrl]; returns the normalized address. */
    suspend fun connect(serverUrl: String): String {
        val normalized = ApiClient.normalizeServerUrl(serverUrl)
        api.checkHealth(normalized)
        api.configureServer(normalized)
        return normalized
    }

    suspend fun usernameExists(username: String): Boolean = api.usernameExists(username.trim())

    /**
     * Signs in. [resolveMismatch] is asked when the identity published on the server is not the one of the vault
     * (possible attack, or another device created a new identity).
     */
    suspend fun signIn(
        serverUrl: String,
        username: String,
        password: String,
        resolveMismatch: suspend (IdentityMismatch) -> IdentityChoice,
    ): SignedIn {
        val session = api.login(serverUrl, username.trim(), password)
        // Argon2id once per sign-in: the same key saves the vault and opens the chat archive.
        val payloadKey = withContext(Dispatchers.Default) { VaultCodec.deriveKey(password, session.payloadSalt) }
        val keys = try {
            withContext(Dispatchers.Default) { VaultCodec.decrypt(payloadKey, session.encryptedKeyPayload) }
        } catch (e: CancellationException) {
            Bytes.wipe(payloadKey)
            throw e
        } catch (e: Exception) {
            Bytes.wipe(payloadKey)
            api.clearAuthentication()
            throw NoxException("SignedInButTheVaultCould", userFacingError(e), cause = e)
        }
        val vault = VaultSession(api, session, keys, payloadKey)
        Bytes.wipe(payloadKey)
        try {
            var recovery: IdentityChoice? = null
            if (identityDiffers(session, keys)) {
                val choice = resolveMismatch(mismatch(session, keys))
                if (choice == IdentityChoice.Cancel) {
                    api.clearAuthentication()
                    throw NoxException("SignInCancelledCryptographicIdentityNot")
                }
                recoverIdentity(vault, password, createNew = choice == IdentityChoice.CreateNewIdentity)
                recovery = choice
            }
            try {
                vault.edit { preKeys.ensurePreKeys(api, it) }
            } catch (_: PreKeySynchronizationException) {
                // The server lost or replaced the prekeys of this vault: publish them again, silently.
                recoverIdentity(vault, password, createNew = false)
            }
            vault.save()
            val user = api.currentUser()
            return SignedIn(vault, user, recovery)
        } catch (e: Throwable) {
            vault.close()
            throw e
        }
    }

    /** Creates an account with a fresh identity; the user then signs in. */
    suspend fun register(serverUrl: String, username: String, password: String) {
        val x25519 = X25519.generate()
        val ed25519 = Ed25519.generate()
        val salt = Argon2id.newSalt()
        val payload = UserKeyPayload(
            version = 1,
            x25519IdentityPublicKey = x25519.publicKey,
            x25519IdentityPrivateKey = x25519.privateKey,
            ed25519IdentityPublicKey = ed25519.publicKey,
            ed25519IdentityPrivateKey = ed25519.privateKey,
            nextOneTimePreKeyId = 1,
        )
        try {
            val (encrypted, mlDsa) = withContext(Dispatchers.Default) {
                val key = VaultCodec.deriveKey(password, salt)
                try {
                    VaultCodec.encrypt(key, payload) to IdentityKeys.mlDsaPublicKey(ed25519.privateKey)
                } finally {
                    Bytes.wipe(key)
                }
            }
            api.register(
                serverUrl,
                RegisterRequest(username.trim(), password, salt, encrypted, x25519.publicKey, ed25519.publicKey, mlDsa),
            )
        } finally {
            payload.wipe()
        }
    }

    /**
     * Publishes the identity of the vault again (or a new one) with fresh prekeys. The old decryption keys stay in the
     * vault when the identity is kept, so messages already on their way can still be read.
     */
    suspend fun recoverIdentity(vault: VaultSession, password: String, createNew: Boolean) = vault.edit { keys ->
        if (createNew) {
            destroyPrivateIdentity(keys)
            val x25519 = X25519.generate()
            val ed25519 = Ed25519.generate()
            keys.x25519IdentityPublicKey = x25519.publicKey
            keys.x25519IdentityPrivateKey = x25519.privateKey
            keys.ed25519IdentityPublicKey = ed25519.publicKey
            keys.ed25519IdentityPrivateKey = ed25519.privateKey
        }
        preKeys.prepareFreshRecoveryBundle(keys, preservePreviousDecryptionKeys = !createNew)
        val signed = keys.signedPreKey ?: throw NoxException("CouldNotGenerateASignedPre")
        val (kemLastResort, kemOneTime) = preKeys.buildKemRecoveryKeys(keys)
        val (mlDsaKey, mlDsaSignature) = withContext(Dispatchers.Default) {
            IdentityKeys.mlDsaPublicKey(keys) to PreKeyManager.signedPreKeyMlDsaSignature(keys, signed)
        }
        val encrypted = vault.encryptVault()
        api.recoverIdentityBundle(
            RecoverIdentityBundleRequest(
                password = password,
                encryptedKeyPayload = encrypted,
                x25519IdentityPublicKey = keys.x25519IdentityPublicKey,
                ed25519IdentityPublicKey = keys.ed25519IdentityPublicKey,
                signedPreKeyId = signed.keyId,
                signedPreKeyPublicKey = signed.publicKey,
                signedPreKeySignature = signed.signature,
                oneTimePreKeys = keys.oneTimePreKeys.filter { !it.isUsed }.map { OneTimePreKeyDto(it.keyId, it.publicKey) },
                kemLastResortPreKey = kemLastResort,
                kemOneTimePreKeys = kemOneTime,
                mlDsaIdentityPublicKey = mlDsaKey,
                signedPreKeyMlDsaSignature = mlDsaSignature,
            ),
        )
        vault.setServerVersion(runCatching { api.currentUser().vaultVersion }.getOrNull())
        vault.session.x25519PublicKey = keys.x25519IdentityPublicKey
        vault.session.ed25519PublicKey = keys.ed25519IdentityPublicKey
        vault.session.encryptedKeyPayload = encrypted
    }

    companion object {
        fun identityDiffers(session: ClientSession, vault: UserKeyPayload): Boolean =
            !session.x25519PublicKey.contentEquals(vault.x25519IdentityPublicKey) ||
                !session.ed25519PublicKey.contentEquals(vault.ed25519IdentityPublicKey)

        /** Fingerprints (32 bytes shown) of the identity in the vault and of the one on the server. */
        fun mismatch(session: ClientSession, vault: UserKeyPayload) = IdentityMismatch(
            vaultFingerprint = Fingerprints.format(Fingerprints.v1(session.username, vault.x25519IdentityPublicKey, vault.ed25519IdentityPublicKey), 32),
            serverFingerprint = Fingerprints.format(Fingerprints.v1(session.username, session.x25519PublicKey, session.ed25519PublicKey), 32),
        )

        private fun destroyPrivateIdentity(vault: UserKeyPayload) {
            Bytes.wipe(vault.x25519IdentityPrivateKey, vault.ed25519IdentityPrivateKey, vault.signedPreKey?.privateKey)
            vault.previousSignedPreKeys.forEach { Bytes.wipe(it.privateKey) }
            vault.oneTimePreKeys.forEach { Bytes.wipe(it.privateKey) }
        }
    }
}
