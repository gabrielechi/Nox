import Foundation

public enum ChatUnavailableReason: Sendable {
    /// The server is older than NOX 5.0.
    case serverOutdated
    /// The other person still uses an older NOX (no ML-KEM or ML-DSA keys).
    case recipientOutdated
}

public struct ChatUnavailableError: Error, Sendable, CustomStringConvertible {
    public let reason: ChatUnavailableReason
    public let username: String
    public var key: String { reason == .serverOutdated ? "ServerDoesNotSupportChat" : "RecipientMustUpdateNox" }
    public var description: String { Texts.t(key, username) }
}

/// The keys of the other person differ from the trusted ones: nothing is sent until they are verified.
public struct ChatIdentityChangedError: Error, Sendable, CustomStringConvertible {
    public let username: String
    public var description: String { Texts.t("ChatIdentityChanged", username) }
}

/// Root key of a transfer on the sending side, with the header to store on the server.
public struct TransferSenderSecret: Sendable {
    public let rootKey: Data
    public let contextId: UUID
    public let serializedHeader: Data
}

/// Root key of a received transfer and the one-time prekeys it used (removed after the download).
public struct TransferRecipientSecret: @unchecked Sendable {
    public let rootKey: Data
    public let contextId: UUID
    public let oneTimePreKey: OneTimePreKeyState?
    public let kemOneTimePreKey: KemPreKeyState?
}

/// Sender written in a transfer header: name, identity keys and header version (1 = X3DH, 2, 3 = PQXDH).
public struct TransferSender: Sendable {
    public let username: String
    public let x25519: Data
    public let ed25519: Data
    public let mlDsa: Data?
    public let version: Int
}

/// Key agreement of chat messages and attachments. NOX 5.0 sends only with PQXDH and hybrid signatures (header
/// version 3): the recipient needs an ML-DSA-65 identity key and both prekeys signed with it. Received transfers stay
/// readable in every version (1 = X3DH of NOX 3.x, 2 = PQXDH of NOX 4.x, 3).
public enum TransferKeyExchange {
    /// Keys of the recipient: identity, signed prekey, a claimed ML-KEM prekey and the ML-DSA-65 signatures.
    public static func bundle(_ api: ApiClient, _ username: String) async throws -> PreKeyBundleResponse {
        let bundle: PreKeyBundleResponse
        do {
            bundle = try await api.preKeyBundle(username)
        } catch let error as ApiError where error.isRecipientWithoutChat {
            throw ChatUnavailableError(reason: .recipientOutdated, username: username)
        }
        // A server older than NOX 5.0 ignores ?mldsa=true and answers without the ML-DSA key and signatures.
        guard supportsPostQuantum(bundle), IdentityKeys.hasMlDsa(bundle) else {
            throw ChatUnavailableError(reason: .serverOutdated, username: username)
        }
        return bundle
    }

    public static func supportsPostQuantum(_ bundle: PreKeyBundleResponse) -> Bool {
        bundle.kemPreKeyId != nil && bundle.kemPreKeyPublicKey != nil && bundle.kemPreKeySignature != nil
    }

    public static func toPqxdhBundle(_ bundle: PreKeyBundleResponse) throws -> PqxdhBundle {
        guard supportsPostQuantum(bundle), IdentityKeys.hasMlDsa(bundle),
              let kemId = bundle.kemPreKeyId, let kemPublic = bundle.kemPreKeyPublicKey,
              let kemSignature = bundle.kemPreKeySignature else {
            throw ChatUnavailableError(reason: .recipientOutdated, username: bundle.username)
        }
        return PqxdhBundle(
            recipientUsername: bundle.username, x25519IdentityPublicKey: bundle.x25519IdentityPublicKey,
            ed25519IdentityPublicKey: bundle.ed25519IdentityPublicKey, signedPreKeyId: bundle.signedPreKeyId,
            signedPreKeyPublicKey: bundle.signedPreKeyPublicKey, signedPreKeySignature: bundle.signedPreKeySignature,
            oneTimePreKeyId: bundle.oneTimePreKeyId, oneTimePreKeyPublicKey: bundle.oneTimePreKeyPublicKey,
            kemPreKeyId: kemId, kemPreKeyPublicKey: kemPublic, kemPreKeySignature: kemSignature,
            kemPreKeyKind: bundle.kemPreKeyIsLastResort == true ? .lastResort : .oneTime,
            mlDsaIdentityPublicKey: bundle.mlDsaIdentityPublicKey,
            signedPreKeyMlDsaSignature: bundle.signedPreKeyMlDsaSignature,
            kemPreKeyMlDsaSignature: bundle.kemPreKeyMlDsaSignature)
    }

    public static func senderIdentity(_ username: String, _ vault: UserKeyPayload) throws -> SenderIdentity {
        SenderIdentity(username: username, x25519PrivateKey: vault.x25519IdentityPrivateKey,
                       x25519PublicKey: vault.x25519IdentityPublicKey, ed25519PublicKey: vault.ed25519IdentityPublicKey,
                       mlDsaPublicKey: try IdentityKeys.mlDsaPublicKey(vault))
    }

    public static func createSenderSecret(_ bundle: PreKeyBundleResponse, senderUsername: String,
                                          vault: UserKeyPayload) throws -> TransferSenderSecret {
        let secret = try Pqxdh.createSenderSecret(sender: senderIdentity(senderUsername, vault), bundle: toPqxdhBundle(bundle))
        return TransferSenderSecret(rootKey: secret.rootKey, contextId: secret.header.messageId,
                                    serializedHeader: secret.serializedHeader)
    }

    /// The sender named in a transfer header, or nil when the header is unreadable.
    public static func readSender(_ serializedHeader: Data) -> TransferSender? {
        let version = Pqxdh.headerVersion(of: serializedHeader)
        if Pqxdh.isSupportedVersion(version) {
            guard let header = try? Pqxdh.parseHeader(serializedHeader) else { return nil }
            return TransferSender(username: header.senderUsername, x25519: header.senderX25519IdentityPublicKey,
                                  ed25519: header.senderEd25519IdentityPublicKey,
                                  mlDsa: header.senderMlDsaIdentityPublicKey, version: header.version)
        }
        guard let header = try? X3dh.parseHeader(serializedHeader) else { return nil }
        return TransferSender(username: header.senderUsername, x25519: header.senderX25519IdentityPublicKey,
                              ed25519: header.senderEd25519IdentityPublicKey, mlDsa: nil, version: X3dh.headerVersion)
    }

    /// Root key of a received transfer, from the private keys of the vault named by its header.
    public static func createRecipientSecret(_ serializedHeader: Data, recipientUsername: String,
                                             vault: UserKeyPayload) throws -> TransferRecipientSecret {
        if Pqxdh.isSupportedVersion(Pqxdh.headerVersion(of: serializedHeader)) {
            let header = try Pqxdh.parseHeader(serializedHeader)
            let signed = try signedPreKey(vault, header.recipientSignedPreKeyId)
            let oneTime = try oneTimePreKey(vault, header.recipientOneTimePreKeyId)
            guard let kem = kemPreKey(vault, header.recipientKemPreKeyKind, header.recipientKemPreKeyId) else {
                throw NoxError.localized("TheKemPreKeyUsedForThisTransfer")
            }
            let rootKey = try Pqxdh.createRecipientSecret(
                keys: recipientKeys(recipientUsername, vault, signed, oneTime, kem, header.version), header: header)
            return TransferRecipientSecret(rootKey: rootKey, contextId: header.messageId, oneTimePreKey: oneTime,
                                           kemOneTimePreKey: header.recipientKemPreKeyKind == .oneTime ? kem : nil)
        }
        let header = try X3dh.parseHeader(serializedHeader)
        let signed = try signedPreKey(vault, header.recipientSignedPreKeyId)
        let oneTime = try oneTimePreKey(vault, header.recipientOneTimePreKeyId)
        let rootKey = try X3dh.createRecipientSecret(x25519IdentityPrivateKey: vault.x25519IdentityPrivateKey,
                                                     signedPreKeyPrivateKey: signed.privateKey,
                                                     oneTimePreKeyPrivateKey: oneTime?.privateKey, header: header)
        return TransferRecipientSecret(rootKey: rootKey, contextId: header.transferContextId, oneTimePreKey: oneTime,
                                       kemOneTimePreKey: nil)
    }

    static func recipientKeys(_ username: String, _ vault: UserKeyPayload, _ signed: SignedPreKeyState,
                              _ oneTime: OneTimePreKeyState?, _ kem: KemPreKeyState,
                              _ headerVersion: Int) throws -> RecipientKeys {
        RecipientKeys(username: username, x25519IdentityPrivateKey: vault.x25519IdentityPrivateKey,
                      x25519IdentityPublicKey: vault.x25519IdentityPublicKey,
                      ed25519IdentityPublicKey: vault.ed25519IdentityPublicKey,
                      mlDsaIdentityPublicKey: headerVersion == Pqxdh.mlDsaHeaderVersion ? try IdentityKeys.mlDsaPublicKey(vault) : nil,
                      signedPreKeyPrivateKey: signed.privateKey, oneTimePreKeyPrivateKey: oneTime?.privateKey,
                      kemPreKeyPrivateKey: kem.privateKey)
    }

    static func kemPreKey(_ vault: UserKeyPayload, _ kind: KemPreKeyKind, _ keyId: Int) -> KemPreKeyState? {
        if kind == .oneTime { return vault.kemOneTimePreKeys.first { $0.keyId == keyId } }
        if let current = vault.kemLastResortPreKey, current.keyId == keyId { return current }
        return vault.previousKemLastResortPreKeys.first { $0.keyId == keyId }
    }

    static func findSignedPreKey(_ vault: UserKeyPayload, _ keyId: Int) -> SignedPreKeyState? {
        if let current = vault.signedPreKey, current.keyId == keyId { return current }
        return vault.previousSignedPreKeys.first { $0.keyId == keyId }
    }

    private static func signedPreKey(_ vault: UserKeyPayload, _ keyId: Int) throws -> SignedPreKeyState {
        guard let key = findSignedPreKey(vault, keyId) else { throw NoxError.localized("TheSignedPreKeyUsedFor") }
        return key
    }

    private static func oneTimePreKey(_ vault: UserKeyPayload, _ keyId: Int?) throws -> OneTimePreKeyState? {
        guard let keyId else { return nil }
        guard let key = vault.oneTimePreKeys.first(where: { $0.keyId == keyId }) else {
            throw NoxError.localized("TheOneTimePreKeyUsed")
        }
        return key
    }

    /// Removes from the vault the one-time prekeys used by a transfer (after the download, or after reporting it as
    /// tampered). The caller saves the vault. Returns true when something was removed.
    @discardableResult
    public static func consumeOneTimeKeys(_ vault: UserKeyPayload, _ secret: TransferRecipientSecret,
                                          _ session: VaultSession?) -> Bool {
        var changed = false
        if let key = secret.oneTimePreKey, let index = vault.oneTimePreKeys.firstIndex(where: { $0 === key }) {
            vault.oneTimePreKeys.remove(at: index)
            Bytes.wipe(&key.privateKey)
            session?.markOneTimePreKeyConsumed(key.keyId)
            changed = true
        }
        if let key = secret.kemOneTimePreKey, let index = vault.kemOneTimePreKeys.firstIndex(where: { $0 === key }) {
            vault.kemOneTimePreKeys.remove(at: index)
            Bytes.wipe(&key.privateKey)
            session?.markKemPreKeyConsumed(key.keyId)
            changed = true
        }
        return changed
    }
}

/// Attachments of the chat: encrypted file transfers (PQXDH, ZKTF chunks, 24 h on the server), marked as chat
/// attachments so the inbox of NOX 3.x clients does not list them.
public final class ChatTransfers: Sendable {
    private let api: ApiClient
    private let storage: any AttachmentStorage

    public init(api: ApiClient, storage: any AttachmentStorage) {
        self.api = api
        self.storage = storage
    }

    /// Bytes counted while sending: the files read to encrypt them, then the encrypted files uploaded.
    public func totalUploadBytes(_ files: [OutgoingFile]) -> Int64 {
        files.reduce(0) { $0 + $1.length + TransferProgress.ciphertextLength($1.length) }
    }

    public func upload(bundle: PreKeyBundleResponse, secret: TransferSenderSecret, files: [OutgoingFile],
                       progress: TransferProgress) async throws -> CreateTransferResponse {
        let work = storage.workDirectory
        try FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)
        var encrypted: [(index: Int, file: URL, header: Data, length: Int64)] = []
        defer { for item in encrypted { try? FileManager.default.removeItem(at: item.file) } }
        for (index, file) in files.enumerated() {
            try Task.checkCancellation()
            let keys = try FileKeys.derive(rootKey: secret.rootKey, transferId: secret.contextId, fileIndex: index)
            let temporary = work.appendingPathComponent("nox-upload-\(Guid.n(UUID())).zktf")
            FileManager.default.createFile(atPath: temporary.path, contents: nil)
            encrypted.append((index, temporary, Data(), 0))
            let input: FileHandle
            do { input = try FileHandle(forReadingFrom: file.url) } catch {
                throw NoxError.localized("ChatAttachmentNoLongerAvailable")
            }
            let output = try FileHandle(forWritingTo: temporary)
            var last: Int64 = 0
            let plaintextLength: Int64
            do {
                plaintextLength = try Zktf.encrypt(from: input, to: output, contentKey: keys.contentKey) { done in
                    progress.add(done - last)
                    last = done
                }
                try input.close()
                try output.close()
            } catch {
                try? input.close()
                try? output.close()
                throw error
            }
            let metadata = try FileMetadata(originalFileName: safeFileName(file.name), plaintextLength: plaintextLength,
                                            contentType: nil, lastModifiedUtc: file.lastModifiedUtc)
                .protect(metadataKey: keys.metadataKey)
            let size = fileLength(temporary)
            encrypted[encrypted.count - 1] = (index, temporary, metadata, size)
        }

        let created = try await api.createTransfer(CreateTransferRequest(
            recipientUsername: bundle.username, x3dhHeader: secret.serializedHeader,
            files: encrypted.map { CreateTransferFileRequest(fileIndex: $0.index, fileHeader: $0.header, ciphertextLength: $0.length) },
            isChatAttachment: true))
        for file in encrypted {
            guard let serverFile = created.files.first(where: { $0.fileIndex == file.index }) else {
                throw NoxError.localized("TheServerReturnedInvalidData")
            }
            let sent = Counter()
            try await api.uploadTransferFile(transferId: created.transferId, fileId: serverFile.fileId, file: file.file) { total in
                progress.add(sent.advance(to: total))
            }
        }
        return created
    }

    /// Downloads, decrypts and verifies every file of a transfer, then publishes them in `storage`. The one-time
    /// prekeys used by the sender are removed from the vault (the caller saves it). Returns the saved references.
    public func download(transferId: UUID, username: String, vault: VaultSession,
                         progress: TransferProgress) async throws -> [String] {
        let detail = try await api.transferDetail(transferId)
        let secret = try await vault.edit { keys in
            try TransferKeyExchange.createRecipientSecret(detail.x3dhHeader, recipientUsername: username, vault: keys)
        }
        let staging = storage.workDirectory.appendingPathComponent(".nox-download-\(Guid.n(UUID()))", isDirectory: true)
        try FileManager.default.createDirectory(at: staging, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: staging) }
        var staged: [(URL, String)] = []
        do {
            for file in detail.files.sorted(by: { $0.fileIndex < $1.fileIndex }) {
                let keys = try FileKeys.derive(rootKey: secret.rootKey, transferId: secret.contextId, fileIndex: file.fileIndex)
                let metadata = try FileMetadata.unprotect(file.fileHeader, metadataKey: keys.metadataKey)
                let encrypted = staging.appendingPathComponent("\(Guid.n(file.fileId)).zktf")
                let target = staging.appendingPathComponent("\(Guid.n(file.fileId)).plaintext")
                let received = Counter()
                try await api.downloadTransferFile(transferId: transferId, fileId: file.fileId, to: encrypted) { total in
                    progress.add(received.advance(to: total))
                }
                FileManager.default.createFile(atPath: target.path, contents: nil)
                let input = try FileHandle(forReadingFrom: encrypted)
                let output = try FileHandle(forWritingTo: target)
                let length: Int64
                do {
                    length = try Zktf.decrypt(from: input, to: output, contentKey: keys.contentKey)
                    try input.close()
                    try output.close()
                } catch {
                    try? input.close()
                    try? output.close()
                    throw error
                }
                try? FileManager.default.removeItem(at: encrypted)
                // An end at a chunk boundary must not turn a truncated file into a valid download.
                guard length == metadata.plaintextLength else {
                    throw CryptoFailure("The file length does not match its metadata.")
                }
                staged.append((target, metadata.originalFileName))
            }
        } catch is CryptoFailure {
            try? await api.reportTransferTampered(transferId)
            _ = try await vault.edit { keys in TransferKeyExchange.consumeOneTimeKeys(keys, secret, vault) }
            throw NoxError.localized("TamperedFileDiscardedLocallyAndDeleted")
        }
        var reserved = Set<String>()
        var saved: [String] = []
        for (file, name) in staged {
            saved.append(try storage.publish(staged: file, fileName: safeFileName(name), reserved: &reserved))
        }
        try? await api.markTransferDownloaded(transferId)
        _ = try await vault.edit { keys in TransferKeyExchange.consumeOneTimeKeys(keys, secret, vault) }
        return saved
    }
}

/// Turns the running totals of URLSession into increments.
final class Counter: @unchecked Sendable {
    private let lock = NSLock()
    private var last: Int64 = 0

    func advance(to total: Int64) -> Int64 {
        lock.lock()
        defer { lock.unlock() }
        let delta = max(0, total - last)
        last = max(last, total)
        return delta
    }
}

/// Size of a file on disk, 0 when it cannot be read.
func fileLength(_ url: URL) -> Int64 {
    let attributes = try? FileManager.default.attributesOfItem(atPath: url.path)
    return (attributes?[.size] as? NSNumber)?.int64Value ?? 0
}
