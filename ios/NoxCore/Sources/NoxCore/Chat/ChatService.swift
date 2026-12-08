import Foundation
import Synchronization

/// What happened in the chat, for notifications and banners (the screens also follow `ChatStore.revision`).
public enum ChatEvent: Sendable {
    /// New messages to show and notify, after a batch has been stored and confirmed.
    case messagesReceived([ChatMessage])
    /// The keys of a contact changed (its messages are held), or a pending identity was resolved.
    case identityChanged(String)
    /// A message could not be sent; the error tells why.
    case deliveryFailed(ChatMessage, String)
    /// A message whose header names a sender different from the one known by the server was discarded.
    case messageRejected(String)
}

/// How the keys offered by the server for a new chat relate to the trusted contacts.
public enum RecipientTrust: Sendable {
    /// Never verified (or verified only with the fingerprint of NOX 4.x).
    case firstUse
    /// A trusted contact whose keys changed.
    case keysChanged
    /// Exactly the trusted keys.
    case trusted
}

/// Keys of a person to start a chat with, and the fingerprint V2 to compare (64 hexadecimal characters).
public struct RecipientCheck: Sendable {
    public let bundle: PreKeyBundleResponse
    public let fingerprint: String
    public let trust: RecipientTrust
    public var username: String { bundle.username }
}

/// What "Verify" does in an open conversation.
public enum Verification: Sendable, Equatable {
    /// The keys of a trusted contact changed: compare, then `acceptPendingIdentity`.
    case pendingIdentity(String)
    /// Someone who wrote first: compare, then `acceptUnverifiedIdentity`.
    case firstContact(String)
    /// A trusted contact: compare again, then `markVerified`.
    case trustedContact(String)
    /// No keys of NOX 5.0 to compare yet: the keys come from the server (`checkRecipient`).
    case fromServer
    /// Oneself, or already verified.
    case none
}

/// Multi-subscriber stream of events (like a `SharedFlow` with a buffer).
public final class EventStream<Event: Sendable>: Sendable {
    private let observers = Mutex<[UUID: AsyncStream<Event>.Continuation]>([:])

    public init() {}

    public func emit(_ event: Event) {
        for observer in observers.withLock({ Array($0.values) }) { observer.yield(event) }
    }

    public func events() -> AsyncStream<Event> {
        let id = UUID()
        let (stream, continuation) = AsyncStream.makeStream(of: Event.self, bufferingPolicy: .bufferingNewest(64))
        observers.withLock { $0[id] = continuation }
        continuation.onTermination = { [weak self] _ in _ = self?.observers.withLock { $0.removeValue(forKey: id) } }
        return stream
    }
}

/// End-to-end encrypted 1-to-1 chat, compatible with NOX 5.x on Windows, macOS and Android. Every message is a new
/// PQXDH agreement (no ratchet): the sender takes a fresh bundle with an ML-KEM prekey, seals the padded JSON body and
/// posts it to the server mailbox; the recipient downloads, verifies the sender identity, decrypts, stores the message
/// in the local archive, removes the used one-time prekeys from the vault, saves the vault once per batch and only
/// then confirms. Identities are X25519 + Ed25519 + ML-DSA-65 (fingerprint V2).
///
/// Every function is safe to call from any task: the archive is thread-safe and the vault is changed only inside
/// `VaultSession.edit`. Nothing here runs on the main actor.
public final class ChatService: Sendable {
    public static let maximumTextLength = 16000
    public static let maximumCiphertextBytes = 65536
    public static let pendingBatchSize = 100
    static let cachedBundleLifetime: TimeInterval = 10 * 60
    static let attachmentLifetime: TimeInterval = 24 * 3600
    static let maximumClockSkew: TimeInterval = 5 * 60
    static let thumbnailTimeout: Duration = .seconds(15)

    private let api: ApiClient
    private let vault: VaultSession
    public let store: ChatStore
    private let preKeys: PreKeyManager
    private let transfers: ChatTransfers
    private let thumbnails: (any ThumbnailMaker)?
    private let now: @Sendable () -> Date
    private let state = Mutex(State())
    public let events = EventStream<ChatEvent>()

    private struct State {
        var receiving = false
        var receiveAgain = false
        var receivingTransfers = false
        var bundles: [String: (PreKeyBundleResponse, Date)] = [:]
        var progress: [UUID: TransferProgress] = [:]
        var pendingUploads: [UUID: [OutgoingFile]] = [:]
    }

    public init(api: ApiClient, vault: VaultSession, store: ChatStore, preKeys: PreKeyManager,
                storage: any AttachmentStorage, thumbnails: (any ThumbnailMaker)? = nil,
                now: @escaping @Sendable () -> Date = { Date() }) {
        self.api = api
        self.vault = vault
        self.store = store
        self.preKeys = preKeys
        self.transfers = ChatTransfers(api: api, storage: storage)
        self.thumbnails = thumbnails
        self.now = now
    }

    public var username: String { vault.session.username }

    public func isSelf(_ name: String) -> Bool {
        name.trimmingCharacters(in: .whitespaces).caseInsensitiveCompare(username) == .orderedSame
    }

    /// Progress of the upload or download of the attachment of `localId`, while it runs.
    public func progress(_ localId: UUID) -> TransferProgress? { state.withLock { $0.progress[localId] } }

    // MARK: Conversations

    /// Checks that `name` can receive chat messages and returns its keys (identity and a claimed ML-KEM prekey).
    /// The bundle is kept for the first message, so no key is wasted.
    public func checkRecipient(_ name: String) async throws -> RecipientCheck {
        let bundle = try await TransferKeyExchange.bundle(api, name.trimmingCharacters(in: .whitespaces))
        let time = now()
        state.withLock { $0.bundles[bundle.username.lowercased()] = (bundle, time) }
        let fingerprint = try IdentityKeys.fingerprint(username: bundle.username, x25519: bundle.x25519IdentityPublicKey,
                                                       ed25519: bundle.ed25519IdentityPublicKey,
                                                       mlDsa: bundle.mlDsaIdentityPublicKey!)
        let trust: RecipientTrust = try await vault.edit { keys in
            guard let contact = keys.findContact(bundle.username), contact.mlDsaIdentityPublicKey != nil else { return .firstUse }
            return IdentityKeys.matches(contact, x25519: bundle.x25519IdentityPublicKey, ed25519: bundle.ed25519IdentityPublicKey,
                                        mlDsa: bundle.mlDsaIdentityPublicKey) ? .trusted : .keysChanged
        }
        return RecipientCheck(bundle: bundle, fingerprint: fingerprint, trust: trust)
    }

    /// Opens the chat with the person of `check`. For `.firstUse` and `.keysChanged` call it only after the user
    /// compared the fingerprint: the keys become the trusted ones and the vault is saved.
    @discardableResult
    public func startChat(_ check: RecipientCheck) async throws -> ChatConversation {
        let bundle = check.bundle
        let time = now()
        let existed: Bool = try await vault.edit { keys in
            let contact = keys.findContact(bundle.username)
            if check.trust != .trusted {
                let trusted: TrustedContact
                if let contact, contact.mlDsaIdentityPublicKey != nil {
                    trusted = contact
                } else {
                    if let contact { keys.trustedContacts.removeAll { $0 === contact } }
                    trusted = TrustedContact(username: bundle.username)
                    keys.trustedContacts.append(trusted)
                }
                trusted.x25519IdentityPublicKey = bundle.x25519IdentityPublicKey
                trusted.ed25519IdentityPublicKey = bundle.ed25519IdentityPublicKey
                trusted.mlDsaIdentityPublicKey = bundle.mlDsaIdentityPublicKey
                trusted.fingerprint = check.fingerprint
                trusted.trustedAtUtc = time
                try await self.vault.save()
            }
            return contact != nil
        }
        let existing = store.find(bundle.username)
        let verified = check.trust != .trusted || (existed && existing == nil) || existing?.verified == true
        let conversation = try openConversation(bundle.username, verified: verified)
        if verified { try markVerified(bundle.username) }
        return store.find(conversation.username) ?? conversation
    }

    @discardableResult
    public func openConversation(_ name: String, verified: Bool) throws -> ChatConversation {
        try store.ensureConversation(name, verified: verified || isSelf(name))
    }

    public func markVerified(_ name: String) throws {
        try store.updateConversation(name) { c in
            if c.verified && c.unverifiedIdentity == nil && !c.needsReverification { return }
            c.verified = true
            c.unverifiedIdentity = nil
            c.needsReverification = false
        }
    }

    public func markRead(_ name: String) throws {
        guard let last = store.messages(name).last(where: { $0.isVisible }) else { return }
        try store.markRead(name, lastMessageId: last.localId)
    }

    /// What the "Verify" action of the conversation with `name` has to show.
    public func verification(_ name: String) async throws -> Verification {
        guard let conversation = store.find(name), !isSelf(conversation.username) else { return .none }
        if let pending = conversation.pendingIdentity { return .pendingIdentity(pending.fingerprint) }
        if let unverified = conversation.unverifiedIdentity, !conversation.verified { return .firstContact(unverified.fingerprint) }
        let contact = try await vault.edit { $0.findContact(conversation.username) }
        guard let contact, contact.mlDsaIdentityPublicKey != nil, !conversation.needsReverification else { return .fromServer }
        return .trustedContact(try IdentityKeys.fingerprint(contact))
    }

    // MARK: Sending

    public func sendText(_ name: String, _ text: String) async throws -> ChatMessage {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw NoxError.localized("ChatMessageEmpty") }
        guard text.utf16.count <= Self.maximumTextLength else {
            throw NoxError.localized("ChatMessageTooLong", [String(Self.maximumTextLength)])
        }
        let conversation = try openConversation(name, verified: false)
        let message = ChatMessage(localId: UUID(), conversation: conversation.username, direction: .outgoing, kind: .text,
                                  text: text, sentAtUtc: now(), status: .sending)
        try store.addMessage(message)
        return try await deliver(message.localId)
    }

    /// Sends one or more files as one attachment (one transfer, one bubble).
    public func sendFiles(_ name: String, _ files: [OutgoingFile]) async throws -> ChatMessage {
        guard let first = files.first else { throw NoxError.localized("SelectAtLeastOneFile") }
        let conversation = try openConversation(name, verified: false)
        let message = ChatMessage(
            localId: UUID(), conversation: conversation.username, direction: .outgoing, kind: .file,
            attachment: ChatAttachment(fileName: safeFileName(first.name), size: files.reduce(0) { $0 + max(0, $1.length) },
                                       fileCount: files.count, localPath: first.reference),
            sentAtUtc: now(), status: .sending)
        let total = transfers.totalUploadBytes(files)
        state.withLock {
            $0.pendingUploads[message.localId] = files
            $0.progress[message.localId] = TransferProgress(totalBytes: total)
        }
        try store.addMessage(message)

        // Preview of a photo or video, made on this device before the upload: the bubble shows it at once.
        if let kind = ChatThumbnails.mediaKind(of: first.name), let maker = thumbnails {
            let jpeg = await withTimeout(Self.thumbnailTimeout) { await maker.create(first, mediaKind: kind) }
            if let jpeg, ChatThumbnails.isValid(jpeg) {
                try store.updateMessage(message.localId) { m in
                    m.attachment?.thumbnail = jpeg
                    m.attachment?.mediaKind = kind
                }
            }
        }
        return try await deliver(message.localId)
    }

    @discardableResult
    public func retry(_ localId: UUID) async throws -> ChatMessage? {
        guard let message = store.findMessage(localId) else { return nil }
        guard message.direction == .outgoing, message.status == .failed else { return message }
        try store.updateMessage(localId) { m in
            m.status = .sending
            m.noticeKey = nil
            m.noticeArgument = nil
        }
        return try await deliver(localId)
    }

    /// Messages left in "Sending" by a previous run (the app was closed during the send) become "Failed", so they
    /// can be sent again. Files to upload are no longer known after a restart.
    public func failInterruptedSends() throws {
        let pending = state.withLock { Set($0.pendingUploads.keys) }
        try store.batch {
            for summary in store.conversations() {
                for message in store.messages(summary.conversation.username)
                where message.direction == .outgoing && message.status == .sending && !pending.contains(message.localId) {
                    try store.updateMessage(message.localId) { m in
                        m.status = .failed
                        m.noticeKey = "ChatSendFailed"
                    }
                }
            }
        }
    }

    private func deliver(_ localId: UUID) async throws -> ChatMessage {
        guard var message = store.findMessage(localId) else { throw NoxError.localized("TheRequestedResourceWasNotFound") }
        let conversation = message.conversation
        defer { _ = state.withLock { $0.progress.removeValue(forKey: localId) } }
        do {
            if message.kind == .file && message.attachment?.transferId == Guid.empty {
                message = try await uploadAttachment(message)
            }
            let bundle = try await takeChatBundle(conversation)
            let body = Self.serializeBody(Self.body(for: message))
            let padded = MessagePadding.pad(body)
            let sender = username
            let sealed = try await vault.edit { keys in
                try Pqxdh.seal(sender: TransferKeyExchange.senderIdentity(sender, keys),
                               bundle: TransferKeyExchange.toPqxdhBundle(bundle), plaintext: padded)
            }
            guard sealed.ciphertext.count <= Self.maximumCiphertextBytes else { throw NoxError.localized("ChatMessageTooLarge") }
            let response = try await api.sendChatMessage(SendChatMessageRequest(
                recipientUsername: bundle.username, header: sealed.serializedHeader, ciphertext: sealed.ciphertext))
            _ = state.withLock { $0.pendingUploads.removeValue(forKey: localId) }
            return try store.updateMessage(localId) { m in
                m.status = .sent
                m.serverId = response.messageId
            } ?? message
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            let (key, argument) = Self.failureNotice(error, conversation)
            let failed = try store.updateMessage(localId) { m in
                m.status = .failed
                m.noticeKey = key
                m.noticeArgument = argument
            } ?? message
            events.emit(.deliveryFailed(failed, userFacingError(error)))
            return failed
        }
    }

    private func uploadAttachment(_ message: ChatMessage) async throws -> ChatMessage {
        guard let files = state.withLock({ $0.pendingUploads[message.localId] }) else {
            throw NoxError.localized("ChatAttachmentNoLongerAvailable")
        }
        let counter = state.withLock { s -> TransferProgress in
            if let existing = s.progress[message.localId] { return existing }
            let created = TransferProgress(totalBytes: transfers.totalUploadBytes(files))
            s.progress[message.localId] = created
            return created
        }
        // Attachments use the key agreement of the file transfers: PQXDH with hybrid signatures (header version 3).
        let bundle = try await TransferKeyExchange.bundle(api, message.conversation)
        try await ensureTrustedIdentity(message.conversation, bundle)
        let sender = username
        let secret = try await vault.edit { keys in
            try TransferKeyExchange.createSenderSecret(bundle, senderUsername: sender, vault: keys)
        }
        let created = try await transfers.upload(bundle: bundle, secret: secret, files: files, progress: counter)
        return try store.updateMessage(message.localId) { m in
            m.attachment?.transferId = created.transferId
            m.attachment?.expiresAtUtc = created.expiresAtUtc
        } ?? message
    }

    private func takeChatBundle(_ name: String) async throws -> PreKeyBundleResponse {
        let cached = state.withLock { $0.bundles.removeValue(forKey: name.lowercased()) }
        let bundle: PreKeyBundleResponse
        if let cached, now().timeIntervalSince(cached.1) < Self.cachedBundleLifetime {
            bundle = cached.0
        } else {
            bundle = try await TransferKeyExchange.bundle(api, name)
        }
        try await ensureTrustedIdentity(name, bundle)
        return bundle
    }

    /// Compares the keys from the server with the trusted contact (or with the own vault for oneself). A contact
    /// trusted by NOX 4.x (no ML-DSA key) is not enough: its fingerprint V2 must be compared first.
    private func ensureTrustedIdentity(_ conversation: String, _ bundle: PreKeyBundleResponse) async throws {
        let x25519 = bundle.x25519IdentityPublicKey
        let ed25519 = bundle.ed25519IdentityPublicKey
        let mlDsa = bundle.mlDsaIdentityPublicKey
        if isSelf(bundle.username) {
            let own = try await vault.edit { keys in try Self.isOwnIdentity(keys, x25519, ed25519, mlDsa) }
            guard own else { throw NoxError.localized("ThePublicKeysForYourAccountAlt") }
            return
        }
        let contact = try await vault.edit { $0.findContact(bundle.username) }
        guard let contact, contact.mlDsaIdentityPublicKey != nil else {
            throw NoxError.localized("CheckAndVerifyTheRecipientFirst")
        }
        if IdentityKeys.matches(contact, x25519: x25519, ed25519: ed25519, mlDsa: mlDsa) { return }

        let name = try store.ensureConversation(conversation).username
        if let mlDsa, store.find(name)?.pendingIdentity?.sameKeys(x25519: x25519, ed25519: ed25519, mlDsa: mlDsa) != true {
            let identity = try Self.newIdentity(name, x25519, ed25519, mlDsa)
            try store.updateConversation(name) { $0.pendingIdentity = identity }
            events.emit(.identityChanged(name))
        }
        throw ChatIdentityChangedError(username: name)
    }

    // MARK: Receiving

    /// Downloads the pending messages and processes them in batches of 100: deduplicate by server id → verify the
    /// sender identity → decrypt → write to the local archive; then remove the used one-time prekeys from the vault
    /// and save it once; then confirm to the server (unreadable messages too, after recording them); then refill the
    /// prekeys. Concurrent calls are merged into one run. Returns the number of new messages.
    @discardableResult
    public func receivePending() async throws -> Int {
        let acquired = state.withLock { s -> Bool in
            if s.receiving { s.receiveAgain = true; return false }
            s.receiving = true
            return true
        }
        guard acquired else { return 0 }
        defer { state.withLock { $0.receiving = false } }
        var total = 0
        while true {
            state.withLock { $0.receiveAgain = false }
            let pending = try await api.pendingMessages(limit: Self.pendingBatchSize)
            if pending.isEmpty {
                if state.withLock({ $0.receiveAgain }) { continue }
                break
            }
            let outcome = try await vault.edit { keys -> Outcome in
                var outcome = Outcome()
                try self.store.batch {
                    for item in pending {
                        if try self.process(item, keys, &outcome) { outcome.vaultChanged = true }
                    }
                }
                if outcome.vaultChanged { try await self.vault.save() }
                return outcome
            }
            try await api.acknowledgeMessages(pending.map(\.messageId))
            total += outcome.received.count
            for name in outcome.identityChanges { events.emit(.identityChanged(name)) }
            announce(outcome.received)
            if pending.count < Self.pendingBatchSize && !state.withLock({ $0.receiveAgain }) { break }
        }
        if total > 0 { _ = await refreshPreKeys() }
        return total
    }

    private struct Outcome: Sendable {
        var received: [ChatMessage] = []
        var identityChanges: [String] = []
        var vaultChanged = false

        mutating func identityChanged(_ name: String) {
            if !identityChanges.contains(name) { identityChanges.append(name) }
        }
    }

    /// Files sent with "Send files" (NOX 3.x, or NOX 4.0 before the chat) become file messages of the conversation
    /// with the sender: the transfer stays on the server until it is downloaded from the bubble, as the attachments.
    @discardableResult
    public func receiveTransfers() async throws -> Int {
        let acquired = state.withLock { s -> Bool in
            if s.receivingTransfers { return false }
            s.receivingTransfers = true
            return true
        }
        guard acquired else { return 0 }
        defer { state.withLock { $0.receivingTransfers = false } }
        let inbox = try await api.inbox().filter { !store.hasMessage($0.transferId) }
        var outcome = Outcome()
        for transfer in inbox {
            let detail: TransferDetailResponse
            do {
                detail = try await api.transferDetail(transfer.transferId)
            } catch let error as ApiError where error.isNotFoundOrGone {
                continue
            }
            outcome = try await vault.edit { keys -> Outcome in
                var current = outcome
                try self.store.batch { try self.processTransfer(transfer, detail, keys, &current) }
                return current
            }
        }
        for name in outcome.identityChanges { events.emit(.identityChanged(name)) }
        announce(outcome.received)
        return outcome.received.count
    }

    /// Tops up the prekeys on the server when they run low (also on the PreKeysLow signal).
    @discardableResult
    public func refreshPreKeys() async -> Bool {
        do {
            return try await vault.edit { keys in
                if try await self.preKeys.ensurePreKeys(api: self.api, vault: keys) {
                    try await self.vault.save()
                    return true
                }
                return false
            }
        } catch {
            // A synchronization problem is handled at the next sign-in, where the identity can be restored.
            return false
        }
    }

    private func announce(_ received: [ChatMessage]) {
        let visible = received.filter { $0.isVisible && $0.kind != .notice }
        if !visible.isEmpty { events.emit(.messagesReceived(visible)) }
    }

    /// One pending message. Returns true when the vault changed (prekeys consumed).
    private func process(_ item: PendingChatMessageResponse, _ keys: UserKeyPayload, _ outcome: inout Outcome) throws -> Bool {
        let header = try? Pqxdh.parseHeader(item.header)

        // A repeat after a crash before the confirmation: only the keys are removed again.
        if store.hasServerMessage(item.messageId) { return header.map { consumeOneTimeKeys(keys, $0) } ?? false }

        let sender = item.senderUsername
        guard let header else {
            try addNotice(sender, item, "ChatMessageUnreadable", &outcome)
            return false
        }

        // The server says who sent the message, but only the keys in the header count: a different name is an attack.
        guard header.senderUsername.caseInsensitiveCompare(sender) == .orderedSame else {
            try store.markServerMessageSeen(item.messageId)
            events.emit(.messageRejected(sender))
            return false
        }

        // A message of NOX 4.x (header version 2): without hybrid signatures, the sender must update.
        guard header.version == Pqxdh.mlDsaHeaderVersion, let mlDsa = header.senderMlDsaIdentityPublicKey else {
            try addNotice(sender, item, "ChatSenderMustUpdateNox", &outcome)
            return consumeOneTimeKeys(keys, header)
        }

        let x25519 = header.senderX25519IdentityPublicKey
        let ed25519 = header.senderEd25519IdentityPublicKey
        var blocked = false
        var conversation = store.find(sender)
        switch try classifySender(keys, sender, x25519, ed25519, mlDsa) {
        case .forgedSelf:
            try store.markServerMessageSeen(item.messageId)
            events.emit(.messageRejected(sender))
            return false
        case .unknown:
            // Someone not among the trusted contacts: the chat opens with the messages, but the person is not
            // trusted (nor added to the contacts) until the fingerprint is compared.
            conversation = try noteUnverifiedIdentity(conversation ?? store.ensureConversation(sender, verified: false),
                                                      x25519, ed25519, mlDsa)
        case .changed:
            blocked = true
        case .trusted:
            if conversation == nil { conversation = try store.ensureConversation(sender, verified: true) }
        case .ownIdentity:
            break
        }
        let name = try (conversation ?? store.ensureConversation(sender, verified: isSelf(sender))).username

        guard let recipient = try recipientKeys(keys, header) else {
            try addNotice(name, item, "ChatMessageKeysChanged", &outcome)
            return false
        }

        let body: ChatBody
        do {
            let padded = try Pqxdh.open(keys: recipient, header: header, serializedHeader: item.header, ciphertext: item.ciphertext)
            body = try Self.parseBody(MessagePadding.unpad(padded))
        } catch {
            try addNotice(name, item, "ChatMessageUnreadable", &outcome)
            return consumeOneTimeKeys(keys, header)
        }

        let vaultChanged = consumeOneTimeKeys(keys, header)
        guard let message = toMessage(body, item, name, blocked) else {
            try addNotice(name, item, "ChatMessageUnreadable", &outcome)
            return vaultChanged
        }
        if store.hasMessage(message.localId) {
            // Our own message to ourselves, or a copy already imported: nothing new to show.
            try store.markServerMessageSeen(item.messageId)
            return vaultChanged
        }
        if blocked {
            try setPendingIdentityQuiet(name, x25519, ed25519, mlDsa)
            outcome.identityChanged(name)
        }
        try store.addMessage(message)
        outcome.received.append(store.findMessage(message.localId) ?? message)
        return vaultChanged
    }

    /// One transfer of the inbox as a file message. Nothing is consumed: the keys are removed after the download.
    private func processTransfer(_ transfer: TransferSummaryResponse, _ detail: TransferDetailResponse,
                                 _ keys: UserKeyPayload, _ outcome: inout Outcome) throws {
        let sender = transfer.senderUsername
        let base = ChatMessage(localId: transfer.transferId, direction: .incoming, kind: .file,
                               sentAtUtc: transfer.createdAtUtc, receivedAtUtc: now(), status: .received)
        guard let identity = TransferKeyExchange.readSender(detail.x3dhHeader),
              identity.username.caseInsensitiveCompare(sender) == .orderedSame else {
            try addTransferNotice(base, sender, "ChatMessageUnreadable", &outcome)
            return
        }
        // "Send files" of NOX 3.x/4.x (header 1 or 2): without hybrid signatures, the sender must update.
        guard identity.version == Pqxdh.mlDsaHeaderVersion, let mlDsa = identity.mlDsa else {
            try addTransferNotice(base, sender, "ChatSenderMustUpdateNox", &outcome)
            return
        }
        let trust = try classifySender(keys, sender, identity.x25519, identity.ed25519, mlDsa)
        if trust == .forgedSelf {
            try addTransferNotice(base, sender, "ChatMessageUnreadable", &outcome)
            return
        }
        let blocked = trust == .changed
        var conversation = try store.ensureConversation(sender, verified: isSelf(sender) || (trust != .unknown && !blocked))
        if trust == .unknown { conversation = try noteUnverifiedIdentity(conversation, identity.x25519, identity.ed25519, mlDsa) }

        // Names and sizes are in the encrypted metadata of each file.
        let files: [FileMetadata]
        do {
            let secret = try TransferKeyExchange.createRecipientSecret(detail.x3dhHeader, recipientUsername: username, vault: keys)
            files = try detail.files.sorted { $0.fileIndex < $1.fileIndex }.map { file in
                let fileKeys = try FileKeys.derive(rootKey: secret.rootKey, transferId: secret.contextId, fileIndex: file.fileIndex)
                return try FileMetadata.unprotect(file.fileHeader, metadataKey: fileKeys.metadataKey)
            }
        } catch {
            try addTransferNotice(base, conversation.username, "ChatMessageKeysChanged", &outcome)
            return
        }
        guard let first = files.first else { return }

        var message = base
        message.conversation = conversation.username
        message.status = blocked ? .blocked : .received
        message.attachment = ChatAttachment(transferId: transfer.transferId, fileName: safeFileName(first.originalFileName),
                                            size: files.reduce(0) { $0 + max(0, $1.plaintextLength) },
                                            fileCount: files.count, expiresAtUtc: transfer.expiresAtUtc)
        if blocked {
            try setPendingIdentityQuiet(conversation.username, identity.x25519, identity.ed25519, mlDsa)
            outcome.identityChanged(conversation.username)
        }
        try store.addMessage(message)
        outcome.received.append(store.findMessage(message.localId) ?? message)
    }

    /// How the identity in a message or transfer header relates to the trusted keys.
    private enum SenderTrust {
        /// Own account with the own keys (a message to oneself or from another device).
        case ownIdentity
        /// Own name with keys that are not the own ones: discarded.
        case forgedSelf
        /// Trusted contact with exactly these keys (fingerprint V2 compared).
        case trusted
        /// Not a trusted contact, or trusted only by NOX 4.x (no ML-DSA key): readable, to verify.
        case unknown
        /// Trusted contact with different keys: held until "Verify and accept".
        case changed
    }

    private func classifySender(_ keys: UserKeyPayload, _ sender: String, _ x25519: Data, _ ed25519: Data,
                                _ mlDsa: Data) throws -> SenderTrust {
        if isSelf(sender) { return try Self.isOwnIdentity(keys, x25519, ed25519, mlDsa) ? .ownIdentity : .forgedSelf }
        guard let contact = keys.findContact(sender), contact.mlDsaIdentityPublicKey != nil else { return .unknown }
        return IdentityKeys.matches(contact, x25519: x25519, ed25519: ed25519, mlDsa: mlDsa) ? .trusted : .changed
    }

    private static func isOwnIdentity(_ keys: UserKeyPayload, _ x25519: Data, _ ed25519: Data, _ mlDsa: Data?) throws -> Bool {
        guard let mlDsa else { return false }
        return try x25519 == keys.x25519IdentityPublicKey && ed25519 == keys.ed25519IdentityPublicKey &&
            mlDsa == (try IdentityKeys.mlDsaPublicKey(keys))
    }

    /// The private keys named by the header, or nil when this vault no longer has them.
    private func recipientKeys(_ keys: UserKeyPayload, _ header: PqxdhHeader) throws -> RecipientKeys? {
        guard let signed = TransferKeyExchange.findSignedPreKey(keys, header.recipientSignedPreKeyId) else { return nil }
        var oneTime: OneTimePreKeyState?
        if let id = header.recipientOneTimePreKeyId {
            guard let key = keys.oneTimePreKeys.first(where: { $0.keyId == id }) else { return nil }
            oneTime = key
        }
        guard let kem = TransferKeyExchange.kemPreKey(keys, header.recipientKemPreKeyKind, header.recipientKemPreKeyId) else {
            return nil
        }
        return try TransferKeyExchange.recipientKeys(username, keys, signed, oneTime, kem, header.version)
    }

    /// Removes from the vault the one-time prekeys used by a message (the last-resort key stays).
    private func consumeOneTimeKeys(_ keys: UserKeyPayload, _ header: PqxdhHeader) -> Bool {
        var changed = false
        if let id = header.recipientOneTimePreKeyId, let index = keys.oneTimePreKeys.firstIndex(where: { $0.keyId == id }) {
            let key = keys.oneTimePreKeys.remove(at: index)
            Bytes.wipe(&key.privateKey)
            vault.markOneTimePreKeyConsumed(id)
            changed = true
        }
        if header.recipientKemPreKeyKind == .oneTime,
           let index = keys.kemOneTimePreKeys.firstIndex(where: { $0.keyId == header.recipientKemPreKeyId }) {
            let key = keys.kemOneTimePreKeys.remove(at: index)
            Bytes.wipe(&key.privateKey)
            vault.markKemPreKeyConsumed(key.keyId)
            changed = true
        }
        return changed
    }

    private func addNotice(_ name: String, _ item: PendingChatMessageResponse, _ key: String, _ outcome: inout Outcome) throws {
        let conversation = try store.ensureConversation(name, verified: isSelf(name))
        let notice = ChatMessage(localId: UUID(), serverId: item.messageId, conversation: conversation.username,
                                 direction: .incoming, kind: .notice, sentAtUtc: item.createdAtUtc, receivedAtUtc: now(),
                                 status: .received, noticeKey: key, noticeArgument: conversation.username)
        try store.addMessage(notice)
        outcome.received.append(store.findMessage(notice.localId) ?? notice)
    }

    private func addTransferNotice(_ message: ChatMessage, _ name: String, _ key: String, _ outcome: inout Outcome) throws {
        let conversation = try store.ensureConversation(name, verified: isSelf(name))
        var notice = message
        notice.conversation = conversation.username
        notice.kind = .notice
        notice.noticeKey = key
        notice.noticeArgument = conversation.username
        try store.addMessage(notice)
        outcome.received.append(store.findMessage(notice.localId) ?? notice)
    }

    private func toMessage(_ body: ChatBody, _ item: PendingChatMessageResponse, _ conversation: String,
                           _ blocked: Bool) -> ChatMessage? {
        guard body.v == 1, body.id != Guid.empty else { return nil }
        let time = now()
        var sentAt = item.createdAtUtc
        if let declared = body.sentAtUtc, declared > Date(timeIntervalSince1970: 0),
           declared <= time.addingTimeInterval(Self.maximumClockSkew) { sentAt = declared }
        var message = ChatMessage(localId: body.id, serverId: item.messageId, conversation: conversation,
                                  direction: .incoming, sentAtUtc: sentAt, receivedAtUtc: time,
                                  status: blocked ? .blocked : .received)
        if body.type == "text", let text = body.text, (1...Self.maximumTextLength).contains(text.utf16.count) {
            message.kind = .text
            message.text = text
            return message
        }
        if body.type == "file", let transferId = body.transferId, transferId != Guid.empty {
            let withPreview = (body.media == "image" || body.media == "video") && ChatThumbnails.isValid(body.thumb)
            message.kind = .file
            message.attachment = ChatAttachment(
                transferId: transferId, fileName: safeFileName(body.fileName ?? ""), size: max(0, body.size ?? 0),
                fileCount: max(1, body.fileCount ?? 1), expiresAtUtc: sentAt.addingTimeInterval(Self.attachmentLifetime),
                thumbnail: withPreview ? body.thumb : nil, mediaKind: withPreview ? body.media : nil)
            return message
        }
        return nil
    }

    // MARK: Identity

    private static func newIdentity(_ name: String, _ x25519: Data, _ ed25519: Data, _ mlDsa: Data) throws -> PendingIdentity {
        PendingIdentity(x25519IdentityPublicKey: x25519, ed25519IdentityPublicKey: ed25519, mlDsaIdentityPublicKey: mlDsa,
                        fingerprint: try IdentityKeys.fingerprint(username: name, x25519: x25519, ed25519: ed25519, mlDsa: mlDsa))
    }

    /// Keys of a sender who is not a trusted contact, kept in the conversation (latest ones win).
    private func noteUnverifiedIdentity(_ conversation: ChatConversation, _ x25519: Data, _ ed25519: Data,
                                        _ mlDsa: Data) throws -> ChatConversation {
        if !conversation.verified,
           conversation.unverifiedIdentity?.sameKeys(x25519: x25519, ed25519: ed25519, mlDsa: mlDsa) == true {
            return conversation
        }
        let identity = try Self.newIdentity(conversation.username, x25519, ed25519, mlDsa)
        return try store.updateConversation(conversation.username) { c in
            c.verified = false
            c.unverifiedIdentity = identity
        } ?? conversation
    }

    private func setPendingIdentityQuiet(_ name: String, _ x25519: Data, _ ed25519: Data, _ mlDsa: Data) throws {
        guard let current = store.find(name) else { return }
        if current.pendingIdentity?.sameKeys(x25519: x25519, ed25519: ed25519, mlDsa: mlDsa) == true { return }
        let identity = try Self.newIdentity(current.username, x25519, ed25519, mlDsa)
        try store.updateConversation(name) { $0.pendingIdentity = identity }
    }

    /// "Verify": the user compared the fingerprint of someone who wrote first. Only now the person becomes a trusted
    /// contact and the conversation can be answered.
    public func acceptUnverifiedIdentity(_ name: String) async throws {
        guard let conversation = store.find(name), let identity = conversation.unverifiedIdentity,
              identity.mlDsaIdentityPublicKey != nil else { return }
        try await trust(conversation.username, identity)
        try store.updateConversation(conversation.username) { c in
            c.unverifiedIdentity = nil
            c.needsReverification = false
            c.verified = true
        }
        events.emit(.identityChanged(conversation.username))
    }

    /// "Verify and accept": the new keys become the trusted ones and the held messages are shown. Call it after the
    /// user compared the fingerprint (`PendingIdentity.fingerprint`).
    public func acceptPendingIdentity(_ name: String) async throws {
        guard let conversation = store.find(name), let pending = conversation.pendingIdentity,
              pending.mlDsaIdentityPublicKey != nil else { return }
        try await trust(conversation.username, pending)
        try store.batch {
            try store.updateConversation(conversation.username) { c in
                c.pendingIdentity = nil
                c.needsReverification = false
                c.verified = true
            }
            for message in store.messages(conversation.username) where message.status == .blocked {
                try store.updateMessage(message.localId) { $0.status = .received }
            }
        }
        events.emit(.identityChanged(conversation.username))
    }

    /// "Ignore": the held messages of the unknown identity are discarded; the trusted keys stay.
    public func ignorePendingIdentity(_ name: String) throws {
        guard let conversation = store.find(name), conversation.pendingIdentity != nil else { return }
        try store.batch {
            try store.updateConversation(conversation.username) { $0.pendingIdentity = nil }
            for message in store.messages(conversation.username) where message.status == .blocked {
                try store.deleteMessage(message.localId)
            }
        }
    }

    private func trust(_ name: String, _ identity: PendingIdentity) async throws {
        let time = now()
        try await vault.edit { keys in
            let contact: TrustedContact
            if let existing = keys.findContact(name) {
                contact = existing
            } else {
                contact = TrustedContact(username: name)
                keys.trustedContacts.append(contact)
            }
            contact.x25519IdentityPublicKey = identity.x25519IdentityPublicKey
            contact.ed25519IdentityPublicKey = identity.ed25519IdentityPublicKey
            contact.mlDsaIdentityPublicKey = identity.mlDsaIdentityPublicKey
            contact.fingerprint = identity.fingerprint
            contact.trustedAtUtc = time
            try await self.vault.save()
        }
    }

    /// Removes a trusted contact: the conversation needs the fingerprint check again before replying.
    public func removeContact(_ name: String) async throws {
        let removed: TrustedContact? = try await vault.edit { keys in
            guard let contact = keys.findContact(name) else { return nil }
            keys.trustedContacts.removeAll { $0 === contact }
            try await self.vault.save()
            return contact
        }
        guard let removed, !isSelf(removed.username), store.find(removed.username) != nil else { return }
        let identity = try removed.mlDsaIdentityPublicKey.map {
            try Self.newIdentity(removed.username, removed.x25519IdentityPublicKey, removed.ed25519IdentityPublicKey, $0)
        }
        try store.updateConversation(removed.username) { c in
            c.verified = false
            if let identity { c.unverifiedIdentity = identity } else { c.needsReverification = true }
        }
        events.emit(.identityChanged(removed.username))
    }

    /// The trusted contacts, sorted by name (copies).
    public func contacts() async throws -> [ContactInfo] {
        try await vault.edit { keys in
            try keys.trustedContacts.sorted { $0.username.lowercased() < $1.username.lowercased() }.map {
                ContactInfo(username: $0.username, fingerprint: try IdentityKeys.fingerprint($0),
                            postQuantum: $0.mlDsaIdentityPublicKey != nil, trustedAtUtc: $0.trustedAtUtc)
            }
        }
    }

    /// NOX 5.0: contacts trusted with the fingerprint of NOX 4.x (no ML-DSA key) leave the trusted contacts; their
    /// conversations ask to compare the fingerprint V2 again, with a notice explaining why. And NOX 4.0/4.1 trusted
    /// whoever wrote first automatically: those contacts go back to "to verify". Saves the vault when it changed.
    public func reviewContacts() async throws {
        try await vault.edit { keys in
            let first = try self.reviewContactsWithoutMlDsa(keys)
            let second = try self.reviewAutomaticallyTrustedContacts(keys)
            if first || second { try await self.vault.save() }
        }
    }

    private func reviewContactsWithoutMlDsa(_ keys: UserKeyPayload) throws -> Bool {
        let legacy = keys.trustedContacts.filter { $0.mlDsaIdentityPublicKey == nil && !isSelf($0.username) }
        guard !legacy.isEmpty else { return false }
        let time = now()
        try store.batch {
            for contact in legacy {
                keys.trustedContacts.removeAll { $0 === contact }
                guard let conversation = store.find(contact.username), !conversation.needsReverification else { continue }
                try store.updateConversation(conversation.username) { c in
                    c.verified = false
                    c.needsReverification = c.unverifiedIdentity == nil && c.pendingIdentity == nil
                }
                try store.addMessage(ChatMessage(localId: UUID(), conversation: conversation.username, direction: .incoming,
                                                 kind: .notice, sentAtUtc: time, receivedAtUtc: time, status: .received,
                                                 noticeKey: "ChatReverifyPostQuantum", noticeArgument: conversation.username))
            }
        }
        return true
    }

    private func reviewAutomaticallyTrustedContacts(_ keys: UserKeyPayload) throws -> Bool {
        var changed = false
        try store.batch {
            for summary in store.conversations() {
                let conversation = summary.conversation
                if conversation.verified || conversation.pendingIdentity != nil || isSelf(conversation.username) { continue }
                guard let contact = keys.findContact(conversation.username) else { continue }
                let firstArrival = store.messages(conversation.username).filter { $0.direction == .incoming }
                    .compactMap(\.receivedAtUtc).min()
                if let firstArrival, abs(firstArrival.timeIntervalSince(contact.trustedAtUtc)) < 120 {
                    let identity = try contact.mlDsaIdentityPublicKey.map {
                        try Self.newIdentity(contact.username, contact.x25519IdentityPublicKey, contact.ed25519IdentityPublicKey, $0)
                    }
                    try store.updateConversation(conversation.username) { c in
                        if let identity { c.unverifiedIdentity = identity } else { c.needsReverification = true }
                    }
                    keys.trustedContacts.removeAll { $0 === contact }
                    changed = true
                } else {
                    try store.updateConversation(conversation.username) { $0.verified = true }
                }
            }
        }
        return changed
    }

    // MARK: Attachments

    /// Downloads, verifies and saves the files of an attachment; returns their paths.
    public func downloadAttachment(_ localId: UUID) async throws -> [String] {
        guard let message = store.findMessage(localId), let attachment = message.attachment else {
            throw NoxError.localized("TheRequestedResourceWasNotFound")
        }
        let counter = TransferProgress(totalBytes: max(1, TransferProgress.ciphertextLength(attachment.size)))
        state.withLock { $0.progress[localId] = counter }
        defer { _ = state.withLock { $0.progress.removeValue(forKey: localId) } }
        do {
            let saved = try await transfers.download(transferId: attachment.transferId, username: username, vault: vault,
                                                     progress: counter)
            try await vault.save()
            try store.updateMessage(localId) { m in
                m.status = .downloaded
                m.attachment?.localPath = saved.first
            }
            return saved
        } catch let error as ApiError where error.isNotFoundOrGone {
            try store.updateMessage(localId) { $0.status = .expired }
            throw NoxError.localized("ChatFileExpired")
        }
    }

    /// Marks attachments past their 24 hours as expired ("File expired").
    public func expireOldAttachments() throws {
        let time = now()
        try store.batch {
            for summary in store.conversations() {
                for message in store.messages(summary.conversation.username) {
                    guard let expires = message.attachment?.expiresAtUtc, message.kind == .file,
                          message.direction == .incoming, message.status == .received, expires < time else { continue }
                    try store.updateMessage(message.localId) { $0.status = .expired }
                }
            }
        }
    }

    // MARK: Bodies

    /// JSON of the body: UTF-8, only what JSON requires is escaped (an emoji stays 4 bytes), nulls omitted.
    static func serializeBody(_ body: ChatBody) -> Data { body.json.droppingNulls().serialized() }

    static func parseBody(_ data: Data) throws -> ChatBody {
        guard let object = try JSON.parse(data).objectValue else { throw JSONError("Not an object") }
        return try ChatBody(json: object)
    }

    static func body(for message: ChatMessage) -> ChatBody {
        if message.kind == .file, let attachment = message.attachment {
            return ChatBody(type: "file", id: message.localId, sentAtUtc: message.sentAtUtc,
                            transferId: attachment.transferId, fileName: attachment.fileName, size: attachment.size,
                            fileCount: attachment.fileCount, thumb: attachment.thumbnail,
                            media: attachment.thumbnail == nil ? nil : attachment.mediaKind)
        }
        return ChatBody(type: "text", id: message.localId, sentAtUtc: message.sentAtUtc, text: message.text)
    }

    static let specificFailures: Set<String> = ["ChatMessageTooLarge", "CheckAndVerifyTheRecipientFirst",
                                                "ThePublicKeysForYourAccountAlt", "ChatAttachmentNoLongerAvailable"]

    /// The notice shown under a message that could not be sent.
    static func failureNotice(_ error: Error, _ name: String) -> (String, String?) {
        switch error {
        case let e as ChatUnavailableError: return e.reason == .recipientOutdated ? ("RecipientMustUpdateNox", name)
                                                                                  : ("ServerDoesNotSupportChat", nil)
        case is ChatIdentityChangedError: return ("ChatIdentityChanged", name)
        case let e as ApiError where e.isServerWithoutChat: return ("ServerDoesNotSupportChat", nil)
        case let e as ApiError where e.statusCode == 409 &&
            e.serverMessage.range(of: "mailbox is full", options: .caseInsensitive) != nil: return ("RecipientMailboxFull", nil)
        case let e as ApiError where e.statusCode == 429: return ("TooManyRequestsTryAgainIn", nil)
        case let e as ApiError where e.statusCode == 401: return ("YourSessionHasExpiredOrIs", nil)
        case let e as NoxError:
            if case .network = e { return ("CannotReachTheServerCheckYour", nil) }
            if let key = e.key, specificFailures.contains(key) { return (key, nil) }
            return ("ChatSendFailed", nil)
        case is CocoaError: return ("CouldNotReadOrWriteThe", nil)
        default: return ("ChatSendFailed", nil)
        }
    }
}

/// A trusted contact as the screens show it.
public struct ContactInfo: Sendable, Identifiable, Equatable {
    public let username: String
    public let fingerprint: String
    public let postQuantum: Bool
    public let trustedAtUtc: Date
    public var id: String { username.lowercased() }
}

/// Clear text of a chat message (before padding and encryption), as written by the desktop clients.
struct ChatBody: Sendable {
    var v = 1
    var type = "text"
    var id = Guid.empty
    var sentAtUtc: Date?
    var text: String?
    var transferId: UUID?
    var fileName: String?
    var size: Int64?
    var fileCount: Int?
    /// JPEG preview (Base64 in the JSON).
    var thumb: Data?
    var media: String?

    init(type: String, id: UUID, sentAtUtc: Date?, text: String? = nil, transferId: UUID? = nil, fileName: String? = nil,
         size: Int64? = nil, fileCount: Int? = nil, thumb: Data? = nil, media: String? = nil) {
        self.type = type; self.id = id; self.sentAtUtc = sentAtUtc; self.text = text; self.transferId = transferId
        self.fileName = fileName; self.size = size; self.fileCount = fileCount; self.thumb = thumb; self.media = media
    }

    init(json o: JSONObject) throws {
        v = o.int("v", default: 1)
        type = o.string("type", default: "text")
        id = o.uuid("id") ?? Guid.empty
        sentAtUtc = o.date("sentAtUtc")
        text = o.string("text")
        transferId = o.uuid("transferId")
        fileName = o.string("fileName")
        size = o.int64("size")
        fileCount = o.int("fileCount")
        thumb = try? o.data("thumb")
        media = o.string("media")
    }

    var json: JSON {
        .object(JSONObject([
            ("v", .int(v)), ("type", .string(type)), ("id", .guid(id)), ("sentAtUtc", sentAtUtc.map(JSON.date)),
            ("text", text.map(JSON.string)), ("transferId", transferId.map(JSON.guid)),
            ("fileName", fileName.map(JSON.string)), ("size", size.map(JSON.int64)), ("fileCount", fileCount.map(JSON.int)),
            ("thumb", thumb.map(JSON.data)), ("media", media.map(JSON.string)),
        ]))
    }
}

/// Runs `operation` and returns its result, or nil when it takes longer than `timeout`.
func withTimeout<T: Sendable>(_ timeout: Duration, _ operation: @escaping @Sendable () async -> T?) async -> T? {
    await withTaskGroup(of: T?.self) { group in
        group.addTask { await operation() }
        group.addTask {
            try? await Task.sleep(for: timeout)
            return nil
        }
        let first = await group.next() ?? nil
        group.cancelAll()
        return first
    }
}
