import Foundation
import Synchronization

/// Keeps the prekeys on the server in line with the vault: signed prekey (rotated every 48 h), X25519 one-time
/// prekeys and the ML-KEM-768 one-time and last-resort prekeys of the chat, all topped up to `target` when
/// `refillThreshold` or fewer are left. The signed prekey and every ML-KEM prekey carry an Ed25519 and an ML-DSA-65
/// signature.
public final class PreKeyManager: Sendable {
    public static let target = 50
    public static let refillThreshold = 25
    static let minimumX25519Upload = 25
    static let maximumUpload = 100
    static let signedPreKeyLifetime: TimeInterval = 48 * 3600
    static let previousSignedPreKeyRetention: TimeInterval = 25 * 3600
    static let kemLastResortLifetime: TimeInterval = 48 * 3600
    static let retiredKemPreKeyRetention: TimeInterval = 7 * 24 * 3600

    private let now: @Sendable () -> Date
    private let resetFlag = Mutex(false)

    public init(now: @escaping @Sendable () -> Date = { Date() }) { self.now = now }

    /// True when the last check had to replace the ML-KEM keys (vault saved by an old client).
    public var lastCheckResetKemPreKeys: Bool { resetFlag.withLock { $0 } }

    /// Brings the server in line with `vault` (call inside `VaultSession.edit`). Returns true when the vault changed
    /// (the caller saves it). Throws `PreKeySynchronization` when only an identity recovery can fix the server.
    public func ensurePreKeys(api: ApiClient, vault: UserKeyPayload) async throws -> Bool {
        let status = try await api.preKeyStatus()
        var changed = pruneExpiredKeyMaterial(vault)
        resetFlag.withLock { $0 = false }
        guard Self.serverOneTimePreKeysMatchVault(status, vault) else { throw PreKeySynchronizationError() }

        let mlDsa = status.supportsMlDsa == true
        if mlDsa {
            let identity = try IdentityKeys.mlDsaPublicKey(vault)
            if let published = status.mlDsaIdentityPublicKey {
                guard published == identity else { throw PreKeySynchronizationError() }
            } else {
                try await api.setMlDsaIdentityKey(identity)
            }
        }
        let signed = vault.signedPreKey
        var mustRotate = (mlDsa && status.signedPreKeyHasMlDsaSignature != true) || !status.hasSignedPreKey ||
            signed == nil || status.signedPreKeyId != signed?.keyId
        if let signed, now().timeIntervalSince(signed.createdAtUtc) >= Self.signedPreKeyLifetime { mustRotate = true }
        if let expires = status.signedPreKeyExpiresAtUtc, expires <= now() { mustRotate = true }
        if mustRotate {
            try await createAndUploadSignedPreKey(api: api, vault: vault)
            changed = true
        }
        if status.availableOneTimePreKeys <= Self.refillThreshold {
            let count = min(max(Self.target - status.availableOneTimePreKeys, Self.minimumX25519Upload), Self.maximumUpload)
            let keys = generateOneTimePreKeys(vault, count: count, isUploaded: false)
            try await api.uploadOneTimePreKeys(keys.map { OneTimePreKeyDto(keyId: $0.keyId, publicKey: $0.publicKey) })
            for key in keys { key.isUploaded = true }
            vault.oneTimePreKeys += keys
            changed = true
        }
        // A server older than NOX 4.0 does not report ML-KEM keys: the chat is not available there.
        if let available = status.availableKemOneTimePreKeys {
            if try await ensureKemPreKeys(api: api, vault: vault, status: status, available: available) { changed = true }
        }
        return changed
    }

    private func ensureKemPreKeys(api: ApiClient, vault: UserKeyPayload, status: PreKeyStatusResponse,
                                  available: Int) async throws -> Bool {
        if !Self.serverKemPreKeysMatchVault(status, vault) || (status.kemPreKeysWithoutMlDsaSignature ?? 0) > 0 {
            try await resetKemPreKeys(api: api, vault: vault)
            resetFlag.withLock { $0 = true }
            return true
        }
        var changed = false
        let time = now()
        if vault.kemLastResortPreKey == nil || status.hasLastResortKemPreKey != true ||
            time.timeIntervalSince(vault.kemLastResortPreKey!.createdAtUtc) >= Self.kemLastResortLifetime {
            let fresh = try generateKemPreKey(vault, createdAt: time)
            try await api.uploadKemLastResortPreKey(toDto(vault, fresh, .lastResort))
            Self.retireLastResort(vault, time)
            vault.kemLastResortPreKey = fresh
            changed = true
        }
        if available <= Self.refillThreshold {
            let count = min(Self.target - available, Self.maximumUpload)
            let keys = try (0..<count).map { _ in try generateKemPreKey(vault, createdAt: time) }
            try await api.uploadKemOneTimePreKeys(try keys.map { try toDto(vault, $0, .oneTime) })
            vault.kemOneTimePreKeys += keys
            changed = true
        }
        return changed
    }

    /// Replaces every ML-KEM key on the server with a fresh last-resort key and `target` one-time keys.
    public func resetKemPreKeys(api: ApiClient, vault: UserKeyPayload) async throws {
        let time = now()
        // Old ids may still be named by messages on their way: new keys start from a random high id.
        vault.nextKemPreKeyId = max(vault.nextKemPreKeyId, 1_000_000 + Int.random(in: 0..<999_000_000))
        let lastResort = try generateKemPreKey(vault, createdAt: time)
        let oneTime = try (0..<Self.target).map { _ in try generateKemPreKey(vault, createdAt: time) }
        let request = ResetKemPreKeysRequest(lastResort: try toDto(vault, lastResort, .lastResort),
                                             oneTimeKeys: try oneTime.map { try toDto(vault, $0, .oneTime) })
        try await api.resetKemPreKeys(request)
        for key in vault.kemOneTimePreKeys where key.retiredAtUtc == nil { key.retiredAtUtc = time }
        Self.retireLastResort(vault, time)
        vault.kemLastResortPreKey = lastResort
        vault.kemOneTimePreKeys += oneTime
    }

    /// Fresh prekeys for an identity recovery: the old decryption keys are kept (retired) when the identity stays,
    /// dropped when it is replaced.
    public func prepareFreshRecoveryBundle(_ vault: UserKeyPayload, preservePreviousDecryptionKeys: Bool) throws {
        let time = now()
        if preservePreviousDecryptionKeys {
            Self.archiveCurrentSignedPreKey(vault, time)
            for key in vault.oneTimePreKeys { key.isUsed = true; key.isUploaded = false; key.retiredAtUtc = time }
            for key in vault.kemOneTimePreKeys where key.retiredAtUtc == nil { key.retiredAtUtc = time }
            Self.retireLastResort(vault, time)
        } else {
            vault.signedPreKey = nil
            vault.previousSignedPreKeys.removeAll()
            vault.oneTimePreKeys.removeAll()
            vault.kemOneTimePreKeys.removeAll()
            vault.kemLastResortPreKey = nil
            vault.previousKemLastResortPreKeys.removeAll()
        }
        vault.signedPreKey = try generateSignedPreKey(vault, createdAt: time)
        vault.oneTimePreKeys += generateOneTimePreKeys(vault, count: Self.target, isUploaded: true)
        vault.kemLastResortPreKey = try generateKemPreKey(vault, createdAt: time)
        vault.kemOneTimePreKeys += try (0..<Self.target).map { _ in try generateKemPreKey(vault, createdAt: time) }
        _ = pruneExpiredKeyMaterial(vault)
    }

    /// ML-KEM keys of a recovery bundle prepared by `prepareFreshRecoveryBundle`, signed with the vault identity.
    public func buildKemRecoveryKeys(_ vault: UserKeyPayload) throws -> (KemPreKeyDto, [KemPreKeyDto]) {
        guard let lastResort = vault.kemLastResortPreKey else { throw NoxError.localized("CouldNotGenerateASignedPre") }
        return (try toDto(vault, lastResort, .lastResort),
                try vault.kemOneTimePreKeys.filter { $0.retiredAtUtc == nil }.map { try toDto(vault, $0, .oneTime) })
    }

    /// ML-DSA-65 signature of a signed prekey (same message as the Ed25519 one), rebuilt when needed.
    public static func signedPreKeyMlDsaSignature(_ vault: UserKeyPayload, _ key: SignedPreKeyState) throws -> Data {
        try IdentityKeys.signWithMlDsa(vault, Pqxdh.signedPreKeyMessage(keyId: key.keyId, publicKey: key.publicKey))
    }

    private func createAndUploadSignedPreKey(api: ApiClient, vault: UserKeyPayload) async throws {
        let time = now()
        let key = try generateSignedPreKey(vault, createdAt: time)
        let mlDsaSignature = try Self.signedPreKeyMlDsaSignature(vault, key)
        try await api.uploadSignedPreKey(UploadSignedPreKeyRequest(keyId: key.keyId, publicKey: key.publicKey,
                                                                   signature: key.signature, mlDsaSignature: mlDsaSignature))
        Self.archiveCurrentSignedPreKey(vault, time)
        vault.signedPreKey = key
    }

    private func generateSignedPreKey(_ vault: UserKeyPayload, createdAt: Date) throws -> SignedPreKeyState {
        let pair = X25519.generate()
        let keyId = max(vault.nextSignedPreKeyId, (vault.signedPreKey?.keyId ?? 0) + 1, 1)
        vault.nextSignedPreKeyId = keyId + 1
        let signature = try Ed25519.sign(Pqxdh.signedPreKeyMessage(keyId: keyId, publicKey: pair.publicKey),
                                         privateKey: vault.ed25519IdentityPrivateKey)
        return SignedPreKeyState(keyId: keyId, publicKey: pair.publicKey, privateKey: pair.privateKey,
                                 signature: signature, createdAtUtc: createdAt)
    }

    private func generateOneTimePreKeys(_ vault: UserKeyPayload, count: Int, isUploaded: Bool) -> [OneTimePreKeyState] {
        let time = now()
        return (0..<count).map { _ in
            let pair = X25519.generate()
            let keyId = max(vault.nextOneTimePreKeyId, 1)
            vault.nextOneTimePreKeyId = keyId + 1
            return OneTimePreKeyState(keyId: keyId, publicKey: pair.publicKey, privateKey: pair.privateKey,
                                      isUploaded: isUploaded, isUsed: false, createdAtUtc: time)
        }
    }

    private func generateKemPreKey(_ vault: UserKeyPayload, createdAt: Date) throws -> KemPreKeyState {
        let keyId = max(vault.nextKemPreKeyId, 1)
        vault.nextKemPreKeyId = keyId + 1
        return KemPreKeyState(keyId: keyId, privateKey: try MlKem768.generate().privateKey, createdAtUtc: createdAt)
    }

    /// Public key rebuilt from the seed, with its Ed25519 and ML-DSA-65 signatures by the vault identity.
    private func toDto(_ vault: UserKeyPayload, _ key: KemPreKeyState, _ kind: KemPreKeyKind) throws -> KemPreKeyDto {
        let publicKey = try MlKem768.publicKey(key.privateKey)
        let message = try Pqxdh.kemPreKeyMessage(kind: kind, keyId: key.keyId, publicKey: publicKey)
        return KemPreKeyDto(keyId: key.keyId, publicKey: publicKey,
                            signature: try Ed25519.sign(message, privateKey: vault.ed25519IdentityPrivateKey),
                            mlDsaSignature: try IdentityKeys.signWithMlDsa(vault, message))
    }

    private func pruneExpiredKeyMaterial(_ vault: UserKeyPayload) -> Bool {
        var changed = false
        let cutoff = now().addingTimeInterval(-Self.previousSignedPreKeyRetention)
        let before = (vault.previousSignedPreKeys.count, vault.oneTimePreKeys.count, vault.previousKemLastResortPreKeys.count,
                      vault.kemOneTimePreKeys.count)
        vault.previousSignedPreKeys.removeAll { ($0.retiredAtUtc.map { $0 < cutoff }) ?? false }
        vault.oneTimePreKeys.removeAll { $0.isUsed && ($0.retiredAtUtc == nil || $0.retiredAtUtc! < cutoff) }
        let kemCutoff = now().addingTimeInterval(-Self.retiredKemPreKeyRetention)
        vault.previousKemLastResortPreKeys.removeAll { ($0.retiredAtUtc.map { $0 < kemCutoff }) ?? false }
        vault.kemOneTimePreKeys.removeAll { ($0.retiredAtUtc.map { $0 < kemCutoff }) ?? false }
        let after = (vault.previousSignedPreKeys.count, vault.oneTimePreKeys.count, vault.previousKemLastResortPreKeys.count,
                     vault.kemOneTimePreKeys.count)
        if before != after { changed = true }
        return changed
    }

    static func retireLastResort(_ vault: UserKeyPayload, _ time: Date) {
        guard let current = vault.kemLastResortPreKey else { return }
        current.retiredAtUtc = time
        vault.previousKemLastResortPreKeys.removeAll { $0.keyId == current.keyId }
        vault.previousKemLastResortPreKeys.append(current)
        vault.kemLastResortPreKey = nil
    }

    static func archiveCurrentSignedPreKey(_ vault: UserKeyPayload, _ time: Date) {
        guard let current = vault.signedPreKey else { return }
        current.retiredAtUtc = time
        vault.previousSignedPreKeys.removeAll { $0.keyId == current.keyId }
        vault.previousSignedPreKeys.append(current)
    }

    static func serverOneTimePreKeysMatchVault(_ status: PreKeyStatusResponse, _ vault: UserKeyPayload) -> Bool {
        if status.availableOneTimePreKeyDetails.count != status.availableOneTimePreKeys { return false }
        let local = Dictionary(grouping: vault.oneTimePreKeys.filter { !$0.isUsed }, by: \.keyId)
        if local.values.contains(where: { $0.count > 1 }) { return false }
        return status.availableOneTimePreKeyDetails.allSatisfy { server in
            local[server.keyId]?.first?.publicKey == server.publicKey
        }
    }

    /// Every ML-KEM key offered by the server must have its private key in the vault, and vice versa.
    public static func serverKemPreKeysMatchVault(_ status: PreKeyStatusResponse, _ vault: UserKeyPayload) -> Bool {
        let localOneTime = Set(vault.kemOneTimePreKeys.filter { $0.retiredAtUtc == nil }.map(\.keyId))
        let serverOneTime = status.availableKemOneTimePreKeyIds ?? []
        if serverOneTime.contains(where: { !localOneTime.contains($0) }) { return false }
        if status.hasLastResortKemPreKey == true { return vault.kemLastResortPreKey?.keyId == status.lastResortKemPreKeyId }
        return !serverOneTime.isEmpty || (localOneTime.isEmpty && vault.kemLastResortPreKey == nil)
    }
}

/// The prekeys on the server and the vault disagree in a way only an identity recovery can fix.
public struct PreKeySynchronizationError: Error, Sendable, CustomStringConvertible {
    public var description: String { Texts.t("TheServerSOneTimePre") }
}
