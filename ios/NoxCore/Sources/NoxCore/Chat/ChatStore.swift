import Foundation
import Synchronization

public struct ChatImportResult: Sendable {
    public let conversations: Int
    public let messages: Int
    public let backupPath: String
}

/// Local, encrypted chat history of one account on one device, never uploaded. Same file format as the desktop
/// clients and Android (".noxchat"), so an exported archive opens on every platform with the same account and password.
///
/// Append-only journal, robust to crashes. Header: "NOXCHAT1", version (1 byte), random StoreId (16 bytes),
/// int32 length ‖ key check AES-GCM(StoreKey, "NOX-CHAT-KEYCHECK", AD = StoreId). Each record: int32 length ‖
/// AES-GCM(StoreKey, JSON, AD = StoreId ‖ int64 sequence). A truncated last record is dropped; when most records are
/// obsolete the file is rewritten (compaction) and replaced atomically.
/// StoreKey = HKDF(Argon2 vault key, "NOX-LOCAL-CHAT-STORE-V1").
///
/// Thread-safe; `revision` changes after every change of the history.
public final class ChatStore: Sendable {
    public static let storeKeyInfo = "NOX-LOCAL-CHAT-STORE-V1"
    public static let fileExtension = "noxchat"
    static let magic = Data("NOXCHAT1".utf8)
    static let keyCheck = Data("NOX-CHAT-KEYCHECK".utf8)
    static let formatVersion: UInt8 = 1
    static let storeIdLength = 16
    static let maximumRecordLength = 16 * 1024 * 1024
    static let minimumRecordsBeforeCompaction = 500
    static let startupGarbageLimit: Double = 5 * 1024 * 1024
    static let seenRetention: TimeInterval = 60 * 24 * 3600

    public let file: URL
    private let readOnly: Bool
    private let state: Locked<State>
    /// Incremented after every change (once per batch).
    public let revision = Broadcast(0)

    private final class Conversation {
        var info: ChatConversation
        var messages: [ChatMessage] = []
        init(_ info: ChatConversation) { self.info = info }
    }

    private struct State: ~Copyable {
        var key: Data
        var conversations: [String: Conversation] = [:]
        var order: [String] = []
        var messagesById: [UUID: ChatMessage] = [:]
        var seenServerIds: [UUID: Date] = [:]
        var handle: FileHandle?
        var storeId = Data()
        var sequence: Int64 = 0
        var recordCount: Int64 = 0
        var batchDepth = 0
        var batchDirty = false
    }

    private init(file: URL, storeKey: Data, readOnly: Bool) {
        self.file = file
        self.readOnly = readOnly
        state = Locked(State(key: storeKey))
    }

    public static func deriveStoreKey(payloadKey: Data) -> Data { Hkdf.derive(payloadKey, info: storeKeyInfo) }

    /// Opens (or creates) the archive. Throws `ChatArchiveWrongKey` with another key.
    public static func open(_ file: URL, storeKey: Data) throws -> ChatStore {
        let store = ChatStore(file: file, storeKey: storeKey, readOnly: false)
        do {
            try store.state.withLock { try store.load(&$0) }
            return store
        } catch {
            store.close()
            throw error
        }
    }

    /// Path of the archive of `username` on `serverUrl` inside `directory`: `<host[_port]>/<username>.noxchat`.
    public static func defaultFile(directory: URL, serverUrl: String, username: String) -> URL {
        var host = serverUrl
        if let components = URLComponents(string: serverUrl), let h = components.host {
            host = components.port.map { "\(h)_\($0)" } ?? h
        }
        return directory.appendingPathComponent(safeName(host), isDirectory: true)
            .appendingPathComponent(safeName(username.trimmingCharacters(in: .whitespaces).lowercased()) + "." + fileExtension)
    }

    /// Moves an archive that cannot be opened to `<name>.old-<UTC time>.noxchat`; returns its new path.
    @discardableResult
    public static func setAside(_ file: URL, now: Date = Date()) throws -> URL {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(identifier: "UTC")
        formatter.dateFormat = "yyyyMMdd-HHmmss"
        let stamp = formatter.string(from: now)
        let name = file.deletingPathExtension().lastPathComponent
        let directory = file.deletingLastPathComponent()
        var target = directory.appendingPathComponent("\(name).old-\(stamp).\(fileExtension)")
        var copy = 2
        while FileManager.default.fileExists(atPath: target.path) {
            target = directory.appendingPathComponent("\(name).old-\(stamp)-\(copy).\(fileExtension)")
            copy += 1
        }
        try FileManager.default.moveItem(at: file, to: target)
        return target
    }

    // MARK: Queries

    public func conversations() -> [ConversationSummary] {
        state.withLock { s in
            s.order.compactMap { s.conversations[$0] }.map(Self.summary).sorted { $0.lastActivityUtc > $1.lastActivityUtc }
        }
    }

    public func summary(_ username: String) -> ConversationSummary? {
        state.withLock { $0.conversations[Self.keyOf(username)].map(Self.summary) }
    }

    public func find(_ username: String) -> ChatConversation? {
        state.withLock { $0.conversations[Self.keyOf(username)]?.info }
    }

    public func messages(_ username: String) -> [ChatMessage] {
        state.withLock { $0.conversations[Self.keyOf(username)]?.messages ?? [] }
    }

    public func findMessage(_ localId: UUID) -> ChatMessage? { state.withLock { $0.messagesById[localId] } }
    public func hasMessage(_ localId: UUID) -> Bool { state.withLock { $0.messagesById[localId] != nil } }

    /// True when a message with this server id was already processed (shown, or recorded as unreadable).
    public func hasServerMessage(_ serverId: UUID) -> Bool { state.withLock { $0.seenServerIds[serverId] != nil } }

    public var messageCount: Int { state.withLock { $0.messagesById.count } }

    public var fileSize: Int64 {
        ((try? FileManager.default.attributesOfItem(atPath: file.path)[.size]) as? NSNumber)?.int64Value ?? 0
    }

    // MARK: Changes

    @discardableResult
    public func ensureConversation(_ username: String, verified: Bool = false) throws -> ChatConversation {
        try mutate { s in
            let name = username.trimmingCharacters(in: .whitespaces)
            if let existing = s.conversations[Self.keyOf(name)] {
                if existing.info.archived || (verified && !existing.info.verified) {
                    var info = existing.info
                    info.archived = false
                    info.verified = info.verified || verified
                    try append(&s, Record(t: "conv", conversation: info))
                }
                return s.conversations[Self.keyOf(name)]!.info
            }
            try append(&s, Record(t: "conv", conversation: ChatConversation(username: name, displayName: name,
                                                                             createdAtUtc: Date(), verified: verified)))
            return s.conversations[Self.keyOf(name)]!.info
        }
    }

    public func saveConversation(_ conversation: ChatConversation) throws {
        try mutate { try append(&$0, Record(t: "conv", conversation: conversation)) }
    }

    /// Applies `change` to the stored conversation of `username` and saves it; returns the new value.
    @discardableResult
    public func updateConversation(_ username: String,
                                   _ change: (inout ChatConversation) -> Void) throws -> ChatConversation? {
        try mutate { s in
            guard let current = s.conversations[Self.keyOf(username)]?.info else { return nil }
            var updated = current
            change(&updated)
            if updated != current { try append(&s, Record(t: "conv", conversation: updated)) }
            return s.conversations[Self.keyOf(username)]?.info
        }
    }

    public func deleteConversation(_ username: String) throws {
        try mutate { s in
            if let info = s.conversations[Self.keyOf(username)]?.info {
                try append(&s, Record(t: "conv", conversation: info, deleted: true))
            }
        }
    }

    public func clearConversation(_ username: String) throws {
        try mutate { s in
            if let info = s.conversations[Self.keyOf(username)]?.info { try append(&s, Record(t: "clear", conv: info.username)) }
        }
    }

    public func addMessage(_ message: ChatMessage) throws {
        try mutate { s in
            if s.messagesById[message.localId] == nil { try append(&s, Record(t: "msg", message: message)) }
        }
    }

    /// Stores the current state of a message already in the archive (status, server id, local file…).
    public func updateMessage(_ message: ChatMessage) throws {
        try mutate { s in
            if s.messagesById[message.localId] != nil { try append(&s, Record(t: "status", message: message)) }
        }
    }

    /// Applies `change` to a stored message and saves it; returns the new value.
    @discardableResult
    public func updateMessage(_ localId: UUID, _ change: (inout ChatMessage) -> Void) throws -> ChatMessage? {
        try mutate { s in
            guard let current = s.messagesById[localId] else { return nil }
            var updated = current
            change(&updated)
            if updated != current { try append(&s, Record(t: "status", message: updated)) }
            return s.messagesById[localId]
        }
    }

    public func deleteMessage(_ localId: UUID) throws {
        try mutate { s in
            if let message = s.messagesById[localId] { try append(&s, Record(t: "del", conv: message.conversation, id: localId)) }
        }
    }

    public func markRead(_ username: String, lastMessageId: UUID) throws {
        try mutate { s in
            guard let conversation = s.conversations[Self.keyOf(username)] else { return }
            if conversation.info.lastReadMessageId != lastMessageId {
                try append(&s, Record(t: "read", conv: conversation.info.username, id: lastMessageId))
            }
        }
    }

    /// Remembers a server message that produced no visible message: it is not processed twice.
    public func markServerMessageSeen(_ serverId: UUID) throws {
        try mutate { s in
            if s.seenServerIds[serverId] == nil { try append(&s, Record(t: "seen", id: serverId, at: Date())) }
        }
    }

    /// Groups several changes into one write to disk (one flush) and one `revision` change.
    public func batch<T>(_ changes: () throws -> T) throws -> T {
        state.withLock { $0.batchDepth += 1 }
        var result: Result<T, Error>
        do { result = .success(try changes()) } catch { result = .failure(error) }
        let notify = try state.withLock { s -> Bool in
            s.batchDepth -= 1
            guard s.batchDepth == 0, s.batchDirty else { return false }
            s.batchDirty = false
            try s.handle?.synchronize()
            try compactIfWasteful(&s, startup: false)
            return true
        }
        if notify { revision.update { $0 += 1 } }
        return try result.get()
    }

    /// Copies the encrypted archive: it opens only with the same account and password.
    public func export(to destination: URL) throws {
        try state.withLock { s in
            try s.handle?.synchronize()
            if FileManager.default.fileExists(atPath: destination.path) { try FileManager.default.removeItem(at: destination) }
            try FileManager.default.copyItem(at: file, to: destination)
        }
    }

    /// Merges another archive of the same account (exported here or on another device). The current file is first
    /// copied to ".bak". Messages already present (same id) are skipped.
    public func importArchive(from source: URL) throws -> ChatImportResult {
        guard source.standardizedFileURL.resolvingSymlinksInPath() != file.standardizedFileURL.resolvingSymlinksInPath()
        else { throw NoxError.localized("ChatArchiveInvalidFile") }
        let key = state.withLock { $0.key }
        let other = ChatStore(file: source, storeKey: key, readOnly: true)
        defer { other.close() }
        try other.state.withLock { try other.load(&$0) }
        let backup = URL(fileURLWithPath: file.path + ".bak")
        try export(to: backup)
        var conversationsAdded = 0
        var messagesAdded = 0
        try batch {
            for summary in other.conversations() {
                let imported = summary.conversation
                if find(imported.username) == nil {
                    try ensureConversation(imported.username, verified: imported.verified)
                    conversationsAdded += 1
                }
                var local = find(imported.username)!
                if !local.verified && local.unverifiedIdentity == nil, let identity = imported.unverifiedIdentity {
                    local.unverifiedIdentity = identity
                    try saveConversation(local)
                }
                local = find(imported.username)!
                if !local.verified && !local.needsReverification && imported.needsReverification {
                    local.needsReverification = true
                    try saveConversation(local)
                }
                for message in other.messages(imported.username) {
                    if hasMessage(message.localId) || (message.serverId.map(hasServerMessage) ?? false) { continue }
                    var copy = message
                    copy.conversation = local.username
                    try addMessage(copy)
                    messagesAdded += 1
                }
            }
            let otherSeen = other.state.withLock { $0.seenServerIds }
            try mutate { s in
                for (id, at) in otherSeen where s.seenServerIds[id] == nil {
                    try append(&s, Record(t: "seen", id: id, at: at))
                }
            }
        }
        return ChatImportResult(conversations: conversationsAdded, messages: messagesAdded, backupPath: backup.path)
    }

    public func compact() throws { try state.withLock { try compactCore(&$0) } }

    public func close() {
        state.withLock { s in
            try? s.handle?.synchronize()
            try? s.handle?.close()
            s.handle = nil
            Bytes.wipe(&s.key)
        }
    }

    // MARK: File

    /// Runs a change and publishes the new revision when it is not inside a batch.
    private func mutate<T>(_ body: (inout State) throws -> T) throws -> T {
        let (result, notify) = try state.withLock { s -> (T, Bool) in
            let before = s.sequence
            let result = try body(&s)
            let changed = s.sequence != before
            if changed && s.batchDepth == 0 {
                try s.handle?.synchronize()
                try compactIfWasteful(&s, startup: false)
                return (result, true)
            }
            return (result, false)
        }
        if notify { revision.update { $0 += 1 } }
        return result
    }

    private func load(_ s: inout State) throws {
        let fm = FileManager.default
        if !readOnly {
            try fm.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        }
        if !fm.fileExists(atPath: file.path) {
            if readOnly { throw NoxError.localized("ChatArchiveInvalidFile") }
            fm.createFile(atPath: file.path, contents: nil)
        }
        let handle = readOnly ? try FileHandle(forReadingFrom: file) : try FileHandle(forUpdating: file)
        s.handle = handle
        let length = try handle.seekToEnd()
        if length == 0 {
            if readOnly { throw NoxError.localized("ChatArchiveInvalidFile") }
            try writeHeader(handle, id: Bytes.random(Self.storeIdLength), key: s.key)
            s.storeId = try readHeader(handle, key: s.key)
            return
        }
        s.storeId = try readHeader(handle, key: s.key)
        var lastGood = try handle.offset()
        while true {
            guard let lengthBytes = try readExactly(handle, 4) else { break }
            let recordLength = Int(Bytes.readInt32LE(lengthBytes))
            if recordLength <= AesGcm.overhead || recordLength > Self.maximumRecordLength { break }
            guard let blob = try readExactly(handle, recordLength) else { break }
            guard let json = try? AesGcm.decrypt(blob, key: s.key, associatedData: Bytes.concat(s.storeId, Bytes.int64LE(s.sequence + 1))),
                  let object = try? JSON.parse(json).objectValue,
                  let record = try? Record(json: object) else { break }
            s.sequence += 1
            s.recordCount += 1
            Self.apply(&s, record)
            lastGood = try handle.offset()
        }
        if readOnly { return }
        // A record cut by a crash is dropped, so new records follow the last complete one.
        if lastGood != length { try handle.truncate(atOffset: lastGood) }
        try handle.seek(toOffset: lastGood)
        try compactIfWasteful(&s, startup: true)
        Self.applyFileProtection(file)
    }

    /// Excluded from iCloud backup; readable after the first unlock, so a background refresh can write to it.
    static func applyFileProtection(_ url: URL) {
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var target = url
        try? target.setResourceValues(values)
        #if os(iOS)
        try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
                                               ofItemAtPath: url.path)
        #endif
    }

    private func writeHeader(_ handle: FileHandle, id: Data, key: Data) throws {
        let check = try AesGcm.encrypt(Self.keyCheck, key: key, associatedData: id)
        try handle.write(contentsOf: Bytes.concat(Self.magic, Data([Self.formatVersion]), id, Bytes.int32LE(check.count), check))
    }

    private func readHeader(_ handle: FileHandle, key: Data) throws -> Data {
        try handle.seek(toOffset: 0)
        guard let magic = try readExactly(handle, Self.magic.count), magic == Self.magic,
              let version = try readExactly(handle, 1), version.first == Self.formatVersion,
              let id = try readExactly(handle, Self.storeIdLength),
              let lengthBytes = try readExactly(handle, 4) else { throw NoxError.localized("ChatArchiveInvalidFile") }
        let checkLength = Int(Bytes.readInt32LE(lengthBytes))
        guard checkLength >= 29, checkLength <= 1024, let check = try readExactly(handle, checkLength) else {
            throw NoxError.localized("ChatArchiveInvalidFile")
        }
        guard let plain = try? AesGcm.decrypt(check, key: key, associatedData: id), plain == Self.keyCheck else {
            throw NoxError.localized("ChatArchiveWrongKey")
        }
        return id
    }

    private func append(_ s: inout State, _ record: Record) throws {
        guard !readOnly else { throw NoxError.invalidState("Read-only chat archive.") }
        guard let handle = s.handle else { throw NoxError.invalidState("The chat archive is closed.") }
        s.sequence += 1
        try writeRecord(handle, record, sequence: s.sequence, storeId: s.storeId, key: s.key)
        s.recordCount += 1
        Self.apply(&s, record)
        if s.batchDepth > 0 { s.batchDirty = true }
    }

    private func writeRecord(_ handle: FileHandle, _ record: Record, sequence: Int64, storeId: Data, key: Data) throws {
        let json = record.json.serialized()
        let blob = try AesGcm.encrypt(json, key: key, associatedData: Bytes.concat(storeId, Bytes.int64LE(sequence)))
        try handle.write(contentsOf: Bytes.concat(Bytes.int32LE(blob.count), blob))
    }

    private static func liveRecordCount(_ s: borrowing State) -> Int64 {
        Int64(s.conversations.count + s.messagesById.count + s.seenServerIds.count +
              s.conversations.values.filter { $0.info.lastReadMessageId != nil }.count)
    }

    private func compactIfWasteful(_ s: inout State, startup: Bool) throws {
        let live = Self.liveRecordCount(s)
        var wasteful = s.recordCount >= Int64(Self.minimumRecordsBeforeCompaction) && s.recordCount > 2 * live
        if !wasteful && startup && s.recordCount > 0 {
            let garbageShare = 1 - Double(live) / Double(s.recordCount)
            let size = Double((try? s.handle?.seekToEnd()) ?? 0)
            wasteful = size * garbageShare > Self.startupGarbageLimit
        }
        if wasteful { try compactCore(&s) }
    }

    private func compactCore(_ s: inout State) throws {
        guard !readOnly, let current = s.handle else { return }
        let temporary = URL(fileURLWithPath: file.path + ".tmp")
        let newId = Bytes.random(Self.storeIdLength)
        var count: Int64 = 0
        let cutoff = Date().addingTimeInterval(-Self.seenRetention)
        let messageServerIds = Set(s.messagesById.values.compactMap(\.serverId))
        s.seenServerIds = s.seenServerIds.filter { $0.value >= cutoff || messageServerIds.contains($0.key) }
        try? FileManager.default.removeItem(at: temporary)
        FileManager.default.createFile(atPath: temporary.path, contents: nil)
        do {
            let output = try FileHandle(forWritingTo: temporary)
            defer { try? output.close() }
            try writeHeader(output, id: newId, key: s.key)
            for key in s.order {
                guard let conversation = s.conversations[key] else { continue }
                count += 1
                try writeRecord(output, Record(t: "conv", conversation: conversation.info), sequence: count, storeId: newId, key: s.key)
                for message in conversation.messages {
                    count += 1
                    try writeRecord(output, Record(t: "msg", message: message), sequence: count, storeId: newId, key: s.key)
                }
                if let read = conversation.info.lastReadMessageId {
                    count += 1
                    try writeRecord(output, Record(t: "read", conv: conversation.info.username, id: read),
                                    sequence: count, storeId: newId, key: s.key)
                }
            }
            let incoming = Set(s.messagesById.values.filter { $0.direction == .incoming }.compactMap(\.serverId))
            for (id, at) in s.seenServerIds where !incoming.contains(id) {
                count += 1
                try writeRecord(output, Record(t: "seen", id: id, at: at), sequence: count, storeId: newId, key: s.key)
            }
            try output.synchronize()
        } catch {
            try? FileManager.default.removeItem(at: temporary)
            throw error
        }
        try current.close()
        s.handle = nil
        if rename(temporary.path, file.path) != 0 {
            s.handle = try FileHandle(forUpdating: file)
            _ = try s.handle?.seekToEnd()
            try? FileManager.default.removeItem(at: temporary)
            throw CocoaError(.fileWriteUnknown)
        }
        let handle = try FileHandle(forUpdating: file)
        _ = try handle.seekToEnd()
        s.handle = handle
        s.storeId = newId
        s.sequence = count
        s.recordCount = count
        Self.applyFileProtection(file)
    }

    // MARK: State

    private static func apply(_ s: inout State, _ record: Record) {
        switch record.t {
        case "conv":
            guard let data = record.conversation else { return }
            let key = keyOf(data.username)
            if record.deleted {
                if let removed = s.conversations.removeValue(forKey: key) {
                    for message in removed.messages { s.messagesById.removeValue(forKey: message.localId) }
                    s.order.removeAll { $0 == key }
                }
                return
            }
            if let existing = s.conversations[key] {
                existing.info.displayName = data.displayName
                existing.info.archived = data.archived
                existing.info.verified = data.verified
                existing.info.pendingIdentity = data.pendingIdentity
                existing.info.unverifiedIdentity = data.unverifiedIdentity
                existing.info.needsReverification = data.needsReverification
            } else {
                s.conversations[key] = Conversation(data)
                s.order.append(key)
            }
        case "msg":
            guard var message = record.message, s.messagesById[message.localId] == nil else { return }
            let key = keyOf(message.conversation)
            let conversation: Conversation
            if let existing = s.conversations[key] {
                conversation = existing
            } else {
                conversation = Conversation(ChatConversation(username: message.conversation,
                                                             displayName: message.conversation,
                                                             createdAtUtc: message.sentAtUtc))
                s.conversations[key] = conversation
                s.order.append(key)
            }
            message.conversation = conversation.info.username
            insertOrdered(&conversation.messages, message)
            s.messagesById[message.localId] = message
            // Only incoming ids: the copy of a message sent to oneself must still be processed.
            if message.direction == .incoming, let serverId = message.serverId {
                s.seenServerIds[serverId] = message.receivedAtUtc ?? message.sentAtUtc
            }
        case "status":
            guard let update = record.message, var message = s.messagesById[update.localId] else { return }
            message.status = update.status
            message.serverId = update.serverId
            message.text = update.text
            message.attachment = update.attachment
            message.noticeKey = update.noticeKey
            message.noticeArgument = update.noticeArgument
            message.receivedAtUtc = update.receivedAtUtc
            s.messagesById[message.localId] = message
            if let conversation = s.conversations[keyOf(message.conversation)],
               let index = conversation.messages.firstIndex(where: { $0.localId == message.localId }) {
                conversation.messages[index] = message
            }
            if message.direction == .incoming, let serverId = message.serverId {
                s.seenServerIds[serverId] = message.receivedAtUtc ?? message.sentAtUtc
            }
        case "read":
            guard let conv = record.conv, let id = record.id else { return }
            s.conversations[keyOf(conv)]?.info.lastReadMessageId = id
        case "del":
            guard let id = record.id, let deleted = s.messagesById.removeValue(forKey: id) else { return }
            s.conversations[keyOf(deleted.conversation)]?.messages.removeAll { $0.localId == id }
        case "clear":
            guard let conv = record.conv, let conversation = s.conversations[keyOf(conv)] else { return }
            for message in conversation.messages { s.messagesById.removeValue(forKey: message.localId) }
            conversation.messages.removeAll()
            conversation.info.lastReadMessageId = nil
        case "seen":
            guard let id = record.id else { return }
            s.seenServerIds[id] = record.at ?? Date()
        default:
            break
        }
    }

    private static func summary(_ conversation: Conversation) -> ConversationSummary {
        let last = conversation.messages.last { $0.isVisible }
        var start = 0
        if let read = conversation.info.lastReadMessageId {
            start = (conversation.messages.lastIndex { $0.localId == read } ?? -1) + 1
        }
        let unread = conversation.messages[start...].filter { $0.direction == .incoming && $0.isVisible }.count
        return ConversationSummary(conversation: conversation.info, lastMessage: last, unreadCount: unread,
                                   lastActivityUtc: last?.orderUtc ?? conversation.info.createdAtUtc)
    }

    /// A record of the journal. Same JSON as the desktop archive: camelCase, enums by name, null members omitted.
    struct Record {
        /// conv, msg, status, read, del, clear, seen.
        var t: String
        var conversation: ChatConversation?
        var deleted = false
        var message: ChatMessage?
        var conv: String?
        var id: UUID?
        var at: Date?

        init(t: String, conversation: ChatConversation? = nil, deleted: Bool = false, message: ChatMessage? = nil,
             conv: String? = nil, id: UUID? = nil, at: Date? = nil) {
            self.t = t; self.conversation = conversation; self.deleted = deleted; self.message = message
            self.conv = conv; self.id = id; self.at = at
        }

        init(json o: JSONObject) throws {
            t = o.string("t", default: "")
            conversation = try o.object("conversation").map(ChatConversation.init(json:))
            deleted = o.bool("deleted")
            message = try o.object("message").map(ChatMessage.init(json:))
            conv = o.string("conv")
            id = o.uuid("id")
            at = o.date("at")
        }

        var json: JSON {
            JSON.object(JSONObject([
                ("t", .string(t)), ("conversation", conversation?.json), ("deleted", .bool(deleted)),
                ("message", message?.json), ("conv", conv.map(JSON.string)), ("id", id.map(JSON.guid)),
                ("at", at.map(JSON.date)),
            ])).droppingNulls()
        }
    }

    static func keyOf(_ username: String) -> String { username.trimmingCharacters(in: .whitespaces).lowercased() }

    private static func insertOrdered(_ messages: inout [ChatMessage], _ message: ChatMessage) {
        var index = messages.count
        while index > 0 && messages[index - 1].orderUtc > message.orderUtc { index -= 1 }
        messages.insert(message, at: index)
    }

    private func readExactly(_ handle: FileHandle, _ count: Int) throws -> Data? {
        var data = Data()
        while data.count < count {
            guard let part = try handle.read(upToCount: count - data.count), !part.isEmpty else { return nil }
            data.append(part)
        }
        return data
    }

    private static func safeName(_ value: String) -> String {
        let cleaned = String(value.map { "<>:\"/\\|?*".contains($0) || ($0.asciiValue ?? 32) < 32 ? "_" : $0 })
            .trimmingCharacters(in: CharacterSet(charactersIn: ". "))
        return cleaned.isEmpty ? "_" : cleaned
    }
}
