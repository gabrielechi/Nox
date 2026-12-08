import Foundation
import Synchronization

/// What happened to the session itself (sign-in, server).
public enum SessionEvent: Sendable {
    /// The token was renewed silently: the screens keep working.
    case signInRenewed
    /// The token could not be renewed (password changed, account removed…): the sign-in screen is needed.
    case signInExpired(any Error)
    /// The chat is not available on this server (older than NOX 5.0).
    case serverWithoutChat
    /// The server, earlier without chat, now has it (it was updated while NOX was open).
    case serverChatAvailable
}

/// Everything the chat needs while the user is signed in: the local archive, the chat service, the real-time
/// connection, the fallback polling (every 30 s while the connection is down), the key check (every 30 minutes) and
/// the silent renewal of the sign-in token before it expires (or after a 401). Work runs in tasks owned by the
/// session, which outlives the screens: a message being sent is not lost when the user leaves the conversation.
public final class ChatSession: Sendable {
    public static let fallbackPollingInterval: Duration = .seconds(30)
    public static let keyCheckInterval: Duration = .seconds(30 * 60)
    static let renewBeforeExpiry: TimeInterval = 5 * 60
    static let minimumRenewalDelay: TimeInterval = 20
    static let retryRenewal: TimeInterval = 60

    private struct State {
        var closed = false
        var renewing = false
        var tasks: [UUID: Task<Void, Never>] = [:]
        var renewTask: Task<Void, Never>?
    }

    private let api: ApiClient
    public let vault: VaultSession
    private let password: String
    public let service: ChatService
    public let realtime: RealtimeClient
    private let state = Mutex(State())
    private let chatAvailable = Broadcast(true)

    public let events = EventStream<SessionEvent>()
    public var store: ChatStore { service.store }
    public var realtimeConnected: Broadcast<Bool> { realtime.connected }
    public var serverSupportsChat: Broadcast<Bool> { chatAvailable }
    public var isClosed: Bool { state.withLock { $0.closed } }

    private init(api: ApiClient, vault: VaultSession, password: String, service: ChatService) {
        self.api = api
        self.vault = vault
        self.password = password
        self.service = service
        realtime = RealtimeClient(api: api)
    }

    /// Runs `block` in the session (not tied to a screen); errors are left to `block`. The task ends when the
    /// session closes.
    @discardableResult
    public func launch(_ block: @escaping @Sendable () async -> Void) -> Task<Void, Never> {
        let id = UUID()
        let task = Task.detached { [weak self] in
            await block()
            _ = self?.state.withLock { $0.tasks.removeValue(forKey: id) }
        }
        let closed = state.withLock { s -> Bool in
            if s.closed { return true }
            s.tasks[id] = task
            return false
        }
        if closed { task.cancel() }
        return task
    }

    private func begin() {
        try? service.failInterruptedSends()
        try? service.expireOldAttachments()

        let signals = realtime.signals.events()
        launch { [weak self] in
            for await signal in signals {
                guard let self else { return }
                switch signal {
                case .messageReceived: self.launch { _ = await self.receive() }
                case .transferReceived: self.launch { _ = await self.receiveTransfers() }
                case .preKeysLow: self.launch { _ = await self.service.refreshPreKeys() }
                }
            }
        }
        let connections = realtime.connected.values()
        launch { [weak self] in
            var first = true
            for await connected in connections {
                // The first value is the current one (like `drop(1)` of the Android client).
                if first { first = false; continue }
                guard connected, let self else { continue }
                // The notifications exist only on a server with the chat: one updated while NOX was open gets the
                // chat keys now, without signing in again.
                if !self.chatAvailable.value {
                    self.chatAvailable.send(true)
                    self.events.emit(.serverChatAvailable)
                }
                await self.catchUp()
            }
        }
        launch { [weak self] in
            while !Task.isCancelled {
                do { try await Task.sleep(for: Self.fallbackPollingInterval) } catch { return }
                guard let self else { return }
                if !self.realtime.connected.value { _ = await self.receive() }
                else if !self.chatAvailable.value { _ = await self.receiveTransfers() }
                try? self.service.expireOldAttachments()
            }
        }
        launch { [weak self] in
            while !Task.isCancelled {
                do { try await Task.sleep(for: Self.keyCheckInterval) } catch { return }
                guard let self else { return }
                _ = await self.checkChatKeys()
            }
        }
        scheduleRenewal()
        realtime.start()
        launch { [weak self] in
            guard let self else { return }
            // NOX 5.0 first: contacts of NOX 4.x (no ML-DSA key) are compared again with the fingerprint V2.
            try? await self.service.reviewContacts()
            _ = await self.receive()
        }
    }

    /// Fetches pending messages and the files received with "Send files"; renews the sign-in once on 401.
    @discardableResult
    public func receive() async -> Int {
        let transfers = await receiveTransfers()
        return transfers + (await receiveMessages())
    }

    /// Files of the inbox shown in the chat (also with a server without chat).
    @discardableResult
    public func receiveTransfers() async -> Int {
        if isClosed { return 0 }
        do {
            return try await service.receiveTransfers()
        } catch let error as ApiError where error.isUnauthorized {
            guard await renewSignIn() else { return 0 }
            return (try? await service.receiveTransfers()) ?? 0
        } catch {
            return 0 // network errors: the next signal or the fallback polling tries again
        }
    }

    private func receiveMessages() async -> Int {
        if isClosed || !chatAvailable.value { return 0 }
        do {
            return try await service.receivePending()
        } catch let error as ApiError {
            if error.isUnauthorized {
                guard await renewSignIn() else { return 0 }
                return (try? await service.receivePending()) ?? 0
            }
            if error.isServerWithoutChat {
                chatAvailable.send(false)
                events.emit(.serverWithoutChat)
            }
            return 0
        } catch {
            return 0
        }
    }

    /// Signs in again with the credentials of this session and reconnects the notifications.
    @discardableResult
    public func renewSignIn() async -> Bool {
        let started = state.withLock { s -> Bool in
            if s.closed || s.renewing { return false }
            s.renewing = true
            return true
        }
        guard started else { return false }
        defer { state.withLock { $0.renewing = false } }
        do {
            let renewed = try await api.login(serverUrl: vault.session.serverUrl, username: vault.session.username,
                                              password: password)
            vault.session.jwt = renewed.jwt
            realtime.restart()
            scheduleRenewal()
            events.emit(.signInRenewed)
            return true
        } catch let error as ApiError where error.statusCode == 401 || error.statusCode == 403 {
            events.emit(.signInExpired(error))
            return false
        } catch {
            // Offline or server unreachable: try again soon, the token may still be valid.
            scheduleRenewal(after: Self.retryRenewal)
            return false
        }
    }

    /// The wait before renewing a token that expires at `expiry`: 5 minutes before, or half of the life of a short
    /// token (tests), never less than 20 seconds.
    static func renewalDelay(expiry: Date, now: Date) -> TimeInterval {
        let lifetime = expiry.timeIntervalSince(now)
        let wait = lifetime < renewBeforeExpiry * 2 ? lifetime / 2 : lifetime - renewBeforeExpiry
        return max(wait, minimumRenewalDelay)
    }

    private func scheduleRenewal(after: TimeInterval? = nil) {
        let delay: TimeInterval
        if let after {
            delay = after
        } else {
            guard let expiry = api.jwtExpiresAt else { return }
            delay = Self.renewalDelay(expiry: expiry, now: Date())
        }
        let task = Task.detached { [weak self] in
            do { try await Task.sleep(for: .milliseconds(Int64(delay * 1000))) } catch { return }
            _ = await self?.renewSignIn()
        }
        let previous = state.withLock { s -> Task<Void, Never>? in
            if s.closed {
                task.cancel()
                return nil
            }
            let previous = s.renewTask
            s.renewTask = task
            return previous
        }
        previous?.cancel()
    }

    /// After a (re)connection: the prekeys first (so others can write right away), then what arrived meanwhile.
    private func catchUp() async {
        _ = await service.refreshPreKeys()
        _ = await receive()
    }

    /// A server without chat is asked again (it may have been updated) and the prekeys are topped up, ML-KEM ones
    /// included. Returns true when the chat is available.
    @discardableResult
    public func checkChatKeys() async -> Bool {
        if isClosed { return false }
        if !chatAvailable.value {
            do { _ = try await api.pendingMessages(limit: 1) } catch { return false }
            chatAvailable.send(true)
            events.emit(.serverChatAvailable)
            await catchUp()
            return true
        }
        _ = await service.refreshPreKeys()
        return true
    }

    public func close() {
        let tasks = state.withLock { s -> [Task<Void, Never>]? in
            if s.closed { return nil }
            s.closed = true
            var all = Array(s.tasks.values)
            if let renew = s.renewTask { all.append(renew) }
            s.tasks.removeAll()
            s.renewTask = nil
            return all
        }
        guard let tasks else { return }
        realtime.stop()
        for task in tasks { task.cancel() }
        store.close()
    }

    /// The archive of the signed-in account under `directory`.
    public static func archiveFile(directory: URL, vault: VaultSession) -> URL {
        ChatStore.defaultFile(directory: directory, serverUrl: vault.session.serverUrl, username: vault.session.username)
    }

    /// Opens the archive of this account (creating it on first use) and starts the session. The store key is derived
    /// from the Argon2id vault key kept by `vault`. Throws when the archive belongs to another account (see
    /// `ChatStore.setAside`).
    public static func start(api: ApiClient, vault: VaultSession, password: String, archiveDirectory: URL,
                             storage: any AttachmentStorage, thumbnails: (any ThumbnailMaker)? = nil,
                             preKeys: PreKeyManager = PreKeyManager()) throws -> ChatSession {
        var payloadKey = vault.payloadKey
        var storeKey = ChatStore.deriveStoreKey(payloadKey: payloadKey)
        Bytes.wipe(&payloadKey)
        defer { Bytes.wipe(&storeKey) }
        let file = archiveFile(directory: archiveDirectory, vault: vault)
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        let store = try ChatStore.open(file, storeKey: storeKey)
        let service = ChatService(api: api, vault: vault, store: store, preKeys: preKeys, storage: storage,
                                  thumbnails: thumbnails)
        let session = ChatSession(api: api, vault: vault, password: password, service: service)
        session.begin()
        return session
    }
}
