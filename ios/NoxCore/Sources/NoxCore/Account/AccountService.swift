import Foundation

/// The public keys on the server differ from those in the vault: the user decides what to do.
public struct IdentityMismatch: Sendable {
    public let vaultFingerprint: String
    public let serverFingerprint: String
}

public enum IdentityChoice: Sendable {
    /// Stop signing in: nothing changes on the server.
    case cancel
    /// Publish again the identity kept in the vault (with fresh prekeys).
    case restoreFromVault
    /// Delete the old identity and create a new one: contacts must compare the fingerprint again.
    case createNewIdentity
}

/// A completed sign-in: the open vault, the server's view of the account and what was repaired on the way.
public struct SignedIn: Sendable {
    public let vault: VaultSession
    public let user: CurrentUserResponse
    /// Set when the identity on the server was restored or replaced during this sign-in.
    public let recovery: IdentityChoice?
}

/// Sign-in and registration, as on the desktop clients: health check → username check → login → Argon2id (once) →
/// vault decrypted → own identity compared with the server's → prekeys brought in line → vault saved.
public final class AccountService: Sendable {
    private let api: ApiClient
    private let preKeys: PreKeyManager

    public init(api: ApiClient, preKeys: PreKeyManager = PreKeyManager()) {
        self.api = api
        self.preKeys = preKeys
    }

    /// Checks that a NOX server answers at `serverUrl`; returns the normalized address.
    public func connect(_ serverUrl: String) async throws -> String {
        let normalized = try ApiClient.normalizeServerUrl(serverUrl)
        try await api.checkHealth(normalized)
        return normalized
    }

    public func usernameExists(_ username: String) async throws -> Bool {
        try await api.usernameExists(username.trimmingCharacters(in: .whitespaces))
    }

    /// Signs in. `resolveMismatch` is asked when the identity published on the server is not the one of the vault
    /// (possible attack, or another device created a new identity).
    public func signIn(serverUrl: String, username: String, password: String,
                       resolveMismatch: @Sendable (IdentityMismatch) async -> IdentityChoice) async throws -> SignedIn {
        let session = try await api.login(serverUrl: serverUrl, username: username.trimmingCharacters(in: .whitespaces),
                                          password: password)
        // Argon2id once per sign-in: the same key saves the vault and opens the chat archive.
        let payloadKey = try VaultCodec.deriveKey(password: password, salt: session.payloadSalt)
        let keys: UserKeyPayload
        do {
            keys = try VaultCodec.decrypt(payloadKey: payloadKey, encrypted: session.encryptedKeyPayload)
        } catch {
            api.clearAuthentication()
            throw NoxError.localized("SignedInButTheVaultCould", [userFacingError(error)])
        }
        let vault = VaultSession(api: api, session: session, vault: keys, payloadKey: payloadKey)
        do {
            var recovery: IdentityChoice?
            if Self.identityDiffers(session, keys) {
                let choice = await resolveMismatch(try Self.mismatch(session, keys))
                if choice == .cancel {
                    api.clearAuthentication()
                    throw NoxError.localized("SignInCancelledCryptographicIdentityNot")
                }
                try await recoverIdentity(vault, password: password, createNew: choice == .createNewIdentity)
                recovery = choice
            }
            do {
                _ = try await vault.edit { keys in try await self.preKeys.ensurePreKeys(api: self.api, vault: keys) }
            } catch is PreKeySynchronizationError {
                // The server lost or replaced the prekeys of this vault: publish them again, silently.
                try await recoverIdentity(vault, password: password, createNew: false)
            }
            try await vault.save()
            let user = try await api.currentUser()
            return SignedIn(vault: vault, user: user, recovery: recovery)
        } catch {
            vault.close()
            throw error
        }
    }

    /// Creates an account with a fresh identity; the user then signs in.
    public func register(serverUrl: String, username: String, password: String) async throws {
        let x25519 = X25519.generate()
        let ed25519 = Ed25519.generate()
        let salt = Argon2id.newSalt()
        let payload = UserKeyPayload()
        payload.version = 1
        payload.x25519IdentityPublicKey = x25519.publicKey
        payload.x25519IdentityPrivateKey = x25519.privateKey
        payload.ed25519IdentityPublicKey = ed25519.publicKey
        payload.ed25519IdentityPrivateKey = ed25519.privateKey
        payload.nextOneTimePreKeyId = 1
        defer { payload.wipe() }
        let key = try VaultCodec.deriveKey(password: password, salt: salt)
        let encrypted = try VaultCodec.encrypt(payloadKey: key, payload: payload)
        let mlDsa = try IdentityKeys.mlDsaPublicKey(ed25519PrivateKey: ed25519.privateKey)
        try await api.register(serverUrl: serverUrl, RegisterRequest(
            username: username.trimmingCharacters(in: .whitespaces), password: password, payloadSalt: salt,
            encryptedKeyPayload: encrypted, x25519PublicKey: x25519.publicKey, ed25519PublicKey: ed25519.publicKey,
            mlDsaPublicKey: mlDsa))
    }

    /// Publishes the identity of the vault again (or a new one) with fresh prekeys. The old decryption keys stay in
    /// the vault when the identity is kept, so messages already on their way can still be read.
    public func recoverIdentity(_ vault: VaultSession, password: String, createNew: Bool) async throws {
        try await vault.edit { keys in
            if createNew {
                keys.wipe()
                let x25519 = X25519.generate()
                let ed25519 = Ed25519.generate()
                keys.x25519IdentityPublicKey = x25519.publicKey
                keys.x25519IdentityPrivateKey = x25519.privateKey
                keys.ed25519IdentityPublicKey = ed25519.publicKey
                keys.ed25519IdentityPrivateKey = ed25519.privateKey
            }
            try self.preKeys.prepareFreshRecoveryBundle(keys, preservePreviousDecryptionKeys: !createNew)
            guard let signed = keys.signedPreKey else { throw NoxError.localized("CouldNotGenerateASignedPre") }
            let (kemLastResort, kemOneTime) = try self.preKeys.buildKemRecoveryKeys(keys)
            let mlDsaKey = try IdentityKeys.mlDsaPublicKey(keys)
            let mlDsaSignature = try PreKeyManager.signedPreKeyMlDsaSignature(keys, signed)
            let encrypted = try vault.encryptVault()
            try await self.api.recoverIdentityBundle(RecoverIdentityBundleRequest(
                password: password, encryptedKeyPayload: encrypted,
                x25519IdentityPublicKey: keys.x25519IdentityPublicKey,
                ed25519IdentityPublicKey: keys.ed25519IdentityPublicKey,
                signedPreKeyId: signed.keyId, signedPreKeyPublicKey: signed.publicKey,
                signedPreKeySignature: signed.signature,
                oneTimePreKeys: keys.oneTimePreKeys.filter { !$0.isUsed }.map { OneTimePreKeyDto(keyId: $0.keyId, publicKey: $0.publicKey) },
                kemLastResortPreKey: kemLastResort, kemOneTimePreKeys: kemOneTime,
                mlDsaIdentityPublicKey: mlDsaKey, signedPreKeyMlDsaSignature: mlDsaSignature))
            vault.setServerVersion(try? await self.api.currentUser().vaultVersion)
            vault.session.x25519PublicKey = keys.x25519IdentityPublicKey
            vault.session.ed25519PublicKey = keys.ed25519IdentityPublicKey
            vault.session.encryptedKeyPayload = encrypted
        }
    }

    public static func identityDiffers(_ session: ClientSession, _ vault: UserKeyPayload) -> Bool {
        session.x25519PublicKey != vault.x25519IdentityPublicKey || session.ed25519PublicKey != vault.ed25519IdentityPublicKey
    }

    /// Fingerprints (32 bytes shown) of the identity in the vault and of the one on the server.
    public static func mismatch(_ session: ClientSession, _ vault: UserKeyPayload) throws -> IdentityMismatch {
        IdentityMismatch(
            vaultFingerprint: Fingerprints.format(try Fingerprints.v1(username: session.username,
                x25519: vault.x25519IdentityPublicKey, ed25519: vault.ed25519IdentityPublicKey), bytesToShow: 32),
            serverFingerprint: Fingerprints.format(try Fingerprints.v1(username: session.username,
                x25519: session.x25519PublicKey, ed25519: session.ed25519PublicKey), bytesToShow: 32))
    }
}

/// The password rules of the NOX server (ASP.NET Identity options): at least 12 characters, a-z, A-Z, 0-9, a symbol.
public enum PasswordRules {
    public static let minimumLength = 12

    /// What is still missing, localized, in the order the desktop clients show it; empty when the password is valid.
    public static func missing(_ password: String) -> [String] {
        var result: [String] = []
        let length = password.utf16.count
        let remaining = minimumLength - length
        if remaining > 0 {
            result.append(remaining == 1 ? Texts.t("1MoreCharacterToReach12") : Texts.t("MoreCharactersToReach12", remaining))
        }
        let scalars = password.unicodeScalars
        if !scalars.contains(where: { ("A"..."Z").contains($0) }) { result.append(Texts.t("AnUppercaseLetterAZ")) }
        if !scalars.contains(where: { ("a"..."z").contains($0) }) { result.append(Texts.t("ALowercaseLetterAZ")) }
        if !scalars.contains(where: { ("0"..."9").contains($0) }) { result.append(Texts.t("ADigit09")) }
        if password.allSatisfy({ $0.isLetter || $0.isNumber }) { result.append(Texts.t("ASpecialCharacter")) }
        return result
    }

    public static func isValid(_ password: String) -> Bool { missing(password).isEmpty }
}
