import Foundation
import Synchronization

/// The signed-in account as returned by the server, plus the state that changes during the session.
public final class ClientSession: Sendable {
    public let serverUrl: String
    public let username: String
    public let payloadSalt: Data
    private let state: Mutex<State>

    struct State {
        var jwt: String
        var encryptedKeyPayload: Data
        var x25519PublicKey: Data
        var ed25519PublicKey: Data
        var vaultVersion: Int64?
    }

    public init(serverUrl: String, username: String, jwt: String, payloadSalt: Data, encryptedKeyPayload: Data,
                x25519PublicKey: Data, ed25519PublicKey: Data, vaultVersion: Int64?) {
        self.serverUrl = serverUrl
        self.username = username
        self.payloadSalt = payloadSalt
        state = Mutex(State(jwt: jwt, encryptedKeyPayload: encryptedKeyPayload, x25519PublicKey: x25519PublicKey,
                            ed25519PublicKey: ed25519PublicKey, vaultVersion: vaultVersion))
    }

    public var jwt: String {
        get { state.withLock { $0.jwt } }
        set { state.withLock { $0.jwt = newValue } }
    }
    public var encryptedKeyPayload: Data {
        get { state.withLock { $0.encryptedKeyPayload } }
        set { state.withLock { $0.encryptedKeyPayload = newValue } }
    }
    public var x25519PublicKey: Data {
        get { state.withLock { $0.x25519PublicKey } }
        set { state.withLock { $0.x25519PublicKey = newValue } }
    }
    public var ed25519PublicKey: Data {
        get { state.withLock { $0.ed25519PublicKey } }
        set { state.withLock { $0.ed25519PublicKey = newValue } }
    }
    public var vaultVersion: Int64? {
        get { state.withLock { $0.vaultVersion } }
        set { state.withLock { $0.vaultVersion = newValue } }
    }
}

/// The decrypted vault of the signed-in user and its Argon2id key, derived once at sign-in. Saves carry the vault
/// version: if another device saved first (409), the two vaults are merged (`VaultMerger`) and saved again.
///
/// Every read or change that spans a suspension goes through `edit`, which runs one block at a time. Nested calls
/// from the same task (and its child tasks) do not wait for themselves: the owner is a task-local value, as the
/// coroutine-context element of Android.
public final class VaultSession: @unchecked Sendable {
    private let api: ApiClient
    public let session: ClientSession
    public let vault: UserKeyPayload
    private let lock = AsyncLock()
    private let mutable: Mutex<Mutable>

    private struct Mutable {
        var key: Data
        var version: Int64?
        var consumedOneTime: Set<Int> = []
        var consumedKem: Set<Int> = []
        var onIdentityReplaced: (@Sendable () -> Void)?
    }

    @TaskLocal private static var owner: ObjectIdentifier?

    static let maximumMergeAttempts = 5

    public init(api: ApiClient, session: ClientSession, vault: UserKeyPayload, payloadKey: Data) {
        self.api = api
        self.session = session
        self.vault = vault
        mutable = Mutex(Mutable(key: payloadKey, version: session.vaultVersion))
    }

    /// Version on the server, nil when the server does not track versions (older than NOX 4.0).
    public var version: Int64? { mutable.withLock { $0.version } }

    /// Copy of the Argon2id vault key, for keys derived from it (local chat archive).
    public var payloadKey: Data { mutable.withLock { $0.key } }

    /// Called when another device had replaced the identity: the local vault took the server's one.
    public var onIdentityReplaced: (@Sendable () -> Void)? {
        get { mutable.withLock { $0.onIdentityReplaced } }
        set { mutable.withLock { $0.onIdentityReplaced = newValue } }
    }

    public func setServerVersion(_ value: Int64?) {
        mutable.withLock { $0.version = value }
        session.vaultVersion = value
    }

    /// A one-time prekey used here: a merge must not bring it back from the other device's vault.
    public func markOneTimePreKeyConsumed(_ keyId: Int) { mutable.withLock { _ = $0.consumedOneTime.insert(keyId) } }
    public func markKemPreKeyConsumed(_ keyId: Int) { mutable.withLock { _ = $0.consumedKem.insert(keyId) } }

    /// Runs `block` with exclusive access to the vault; re-entrant within the same task tree.
    public func edit<T: Sendable>(isolation: isolated (any Actor)? = #isolation,
                                  _ block: (UserKeyPayload) async throws -> T) async throws -> T {
        if Self.owner == ObjectIdentifier(self) { return try await block(vault) }
        await lock.lock()
        defer { lock.unlock() }
        return try await Self.$owner.withValue(ObjectIdentifier(self)) { try await block(vault) }
    }

    /// The vault encrypted with the key of the sign-in (call inside `edit`).
    public func encryptVault() throws -> Data { try VaultCodec.encrypt(payloadKey: payloadKey, payload: vault) }

    /// Encrypts the vault and saves it on the server, merging on a 409.
    public func save() async throws {
        try await edit { _ in try await self.saveLocked() }
    }

    private func saveLocked() async throws {
        for _ in 0..<Self.maximumMergeAttempts {
            let key = payloadKey
            let encrypted = try VaultCodec.encrypt(payloadKey: key, payload: vault)
            let result = try await api.updateVault(UpdateVaultRequest(encryptedKeyPayload: encrypted,
                                                                      expectedVaultVersion: version))
            if result.saved {
                session.encryptedKeyPayload = encrypted
                let newVersion = result.vaultVersion ?? version.map { $0 + 1 }
                mutable.withLock {
                    $0.version = newVersion
                    $0.consumedOneTime.removeAll()
                    $0.consumedKem.removeAll()
                }
                session.vaultVersion = newVersion
                return
            }
            guard let conflict = result.conflict else { throw NoxError.localized("TheVaultChangedOnAnotherDevice") }
            let remote = try VaultCodec.decrypt(payloadKey: key, encrypted: conflict.encryptedKeyPayload)
            let (oneTime, kem) = mutable.withLock { ($0.consumedOneTime, $0.consumedKem) }
            let replaced = VaultMerger.merge(into: vault, remote: remote, consumedOneTime: oneTime, consumedKem: kem)
            mutable.withLock { $0.version = conflict.vaultVersion }
            session.vaultVersion = conflict.vaultVersion
            if replaced {
                // Nothing of ours belongs to the new identity: the server's vault is already current.
                session.encryptedKeyPayload = conflict.encryptedKeyPayload
                session.x25519PublicKey = vault.x25519IdentityPublicKey
                session.ed25519PublicKey = vault.ed25519IdentityPublicKey
                onIdentityReplaced?()
                return
            }
        }
        throw NoxError.localized("TheVaultChangedOnAnotherDevice")
    }

    public func close() {
        mutable.withLock { Bytes.wipe(&$0.key); $0.key = Data() }
    }
}

/// Merge of two copies of the same vault saved by two devices of the same account.
public enum VaultMerger {
    /// Adds to `local` what only `remote` has: contacts (by username, the most recently trusted wins), prekeys still
    /// valid on either side except those consumed locally, and the highest id counters. When the identity differs
    /// the remote vault replaces the local one: returns true.
    @discardableResult
    public static func merge(into local: UserKeyPayload, remote: UserKeyPayload, consumedOneTime: Set<Int>,
                             consumedKem: Set<Int>, now: Date = Date()) -> Bool {
        let sameIdentity = local.x25519IdentityPublicKey == remote.x25519IdentityPublicKey &&
            local.ed25519IdentityPublicKey == remote.ed25519IdentityPublicKey
        if !sameIdentity {
            local.copy(from: remote)
            return true
        }
        for contact in remote.trustedContacts {
            if let index = local.trustedContacts.firstIndex(where: {
                $0.username.caseInsensitiveCompare(contact.username) == .orderedSame
            }) {
                if contact.trustedAtUtc > local.trustedContacts[index].trustedAtUtc { local.trustedContacts[index] = contact }
            } else {
                local.trustedContacts.append(contact)
            }
        }

        let signed = distinct([local.signedPreKey, remote.signedPreKey].compactMap { $0 } + local.previousSignedPreKeys +
                              remote.previousSignedPreKeys, by: \.keyId)
        let current = [local.signedPreKey, remote.signedPreKey].compactMap { $0 }.max { $0.keyId < $1.keyId }
        local.signedPreKey = current.flatMap { c in signed.first { $0.keyId == c.keyId } }
        local.previousSignedPreKeys = signed.filter { $0.keyId != current?.keyId }
        for key in local.previousSignedPreKeys where key.retiredAtUtc == nil { key.retiredAtUtc = now }
        local.nextSignedPreKeyId = max(local.nextSignedPreKeyId, remote.nextSignedPreKeyId)

        local.oneTimePreKeys = distinct(local.oneTimePreKeys + remote.oneTimePreKeys, by: \.keyId)
            .filter { !consumedOneTime.contains($0.keyId) }
        local.nextOneTimePreKeyId = max(local.nextOneTimePreKeyId, remote.nextOneTimePreKeyId)

        local.kemOneTimePreKeys = distinct(local.kemOneTimePreKeys + remote.kemOneTimePreKeys, by: \.keyId)
            .filter { !consumedKem.contains($0.keyId) }
        let lastResorts = distinct([local.kemLastResortPreKey, remote.kemLastResortPreKey].compactMap { $0 } +
                                   local.previousKemLastResortPreKeys + remote.previousKemLastResortPreKeys, by: \.keyId)
        let currentLastResort = [local.kemLastResortPreKey, remote.kemLastResortPreKey].compactMap { $0 }
            .max { $0.keyId < $1.keyId }
        local.kemLastResortPreKey = currentLastResort.flatMap { c in lastResorts.first { $0.keyId == c.keyId } }
        local.kemLastResortPreKey?.retiredAtUtc = nil
        local.previousKemLastResortPreKeys = lastResorts.filter { $0.keyId != currentLastResort?.keyId }
        for key in local.previousKemLastResortPreKeys where key.retiredAtUtc == nil { key.retiredAtUtc = now }
        local.nextKemPreKeyId = max(local.nextKemPreKeyId, remote.nextKemPreKeyId)
        return false
    }

    /// First element for each key, in order (Kotlin's `distinctBy`).
    private static func distinct<T, K: Hashable>(_ items: [T], by key: (T) -> K) -> [T] {
        var seen = Set<K>()
        return items.filter { seen.insert(key($0)).inserted }
    }
}
