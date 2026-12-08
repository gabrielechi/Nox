import Foundation

// The chat history as stored in the local archive. Names and JSON shape are those of the desktop clients and of
// Android, so an archive exported on another platform opens here and the other way round. Enums by name.

private let epoch = Date(timeIntervalSince1970: 0)

public enum ChatDirection: String, Sendable, CaseIterable { case incoming = "Incoming", outgoing = "Outgoing" }

public enum ChatMessageKind: String, Sendable, CaseIterable {
    case text = "Text", file = "File"
    /// Message of NOX itself in the conversation ("a message could not be decrypted"…).
    case notice = "Notice"
}

public enum ChatMessageStatus: String, Sendable, CaseIterable {
    /// Outgoing, not yet accepted by the server.
    case sending = "Sending"
    /// Outgoing, stored by the server for the recipient.
    case sent = "Sent"
    /// Outgoing, not sent ("Retry").
    case failed = "Failed"
    case received = "Received"
    /// Incoming from an identity that differs from the trusted one: hidden until accepted.
    case blocked = "Blocked"
    /// Attachment saved on this device.
    case downloaded = "Downloaded"
    /// Attachment no longer on the server (24 h).
    case expired = "Expired"
}

extension RawRepresentable where RawValue == String, Self: CaseIterable {
    /// By name, ignoring case, as System.Text.Json with a string enum converter.
    static func named(_ value: String?) -> Self? {
        guard let value else { return nil }
        return allCases.first { $0.rawValue.caseInsensitiveCompare(value) == .orderedSame }
    }
}

public struct ChatAttachment: Sendable, Equatable {
    public var transferId: UUID = Guid.empty
    public var fileName: String = ""
    public var size: Int64 = 0
    public var fileCount: Int = 1
    /// Downloaded (incoming) or original (outgoing) file on this device: a path.
    public var localPath: String?
    public var expiresAtUtc: Date?
    /// Small JPEG preview of a photo or video, made by the sender and sent inside the encrypted message.
    public var thumbnail: Data?
    /// "image" or "video" when `thumbnail` is set.
    public var mediaKind: String?

    public init(transferId: UUID = Guid.empty, fileName: String = "", size: Int64 = 0, fileCount: Int = 1,
                localPath: String? = nil, expiresAtUtc: Date? = nil, thumbnail: Data? = nil, mediaKind: String? = nil) {
        self.transferId = transferId; self.fileName = fileName; self.size = size; self.fileCount = fileCount
        self.localPath = localPath; self.expiresAtUtc = expiresAtUtc; self.thumbnail = thumbnail; self.mediaKind = mediaKind
    }

    init(json o: JSONObject) throws {
        transferId = o.uuid("transferId") ?? Guid.empty
        fileName = o.string("fileName", default: "")
        size = o.int64("size") ?? 0
        fileCount = o.int("fileCount", default: 1)
        localPath = o.string("localPath")
        expiresAtUtc = o.date("expiresAtUtc")
        thumbnail = try? o.data("thumbnail")
        mediaKind = o.string("mediaKind")
    }

    var json: JSON {
        .object(JSONObject([
            ("transferId", .guid(transferId)), ("fileName", .string(fileName)), ("size", .int64(size)),
            ("fileCount", .int(fileCount)), ("localPath", .optional(localPath.map(JSON.string))),
            ("expiresAtUtc", .optional(expiresAtUtc.map(JSON.date))), ("thumbnail", .optional(thumbnail.map(JSON.data))),
            ("mediaKind", .optional(mediaKind.map(JSON.string))),
        ]))
    }
}

public struct ChatMessage: Sendable, Equatable, Identifiable {
    /// Chosen by the sender's client: the same on both sides (deduplication, import).
    public var localId: UUID
    /// Id of the server mailbox (incoming messages, outgoing ones once sent).
    public var serverId: UUID?
    public var conversation: String = ""
    public var direction: ChatDirection = .incoming
    public var kind: ChatMessageKind = .text
    public var text: String?
    public var attachment: ChatAttachment?
    /// Time of sending, by the sender's clock: shown, never used for ordering.
    public var sentAtUtc: Date = epoch
    /// When this device received the message (incoming only), by this device's clock.
    public var receivedAtUtc: Date?
    public var status: ChatMessageStatus = .received
    /// Key of a localized text explaining a failure or a notice.
    public var noticeKey: String?
    public var noticeArgument: String?

    public var id: UUID { localId }

    public init(localId: UUID, serverId: UUID? = nil, conversation: String = "", direction: ChatDirection = .incoming,
                kind: ChatMessageKind = .text, text: String? = nil, attachment: ChatAttachment? = nil,
                sentAtUtc: Date = Date(timeIntervalSince1970: 0), receivedAtUtc: Date? = nil,
                status: ChatMessageStatus = .received, noticeKey: String? = nil, noticeArgument: String? = nil) {
        self.localId = localId; self.serverId = serverId; self.conversation = conversation; self.direction = direction
        self.kind = kind; self.text = text; self.attachment = attachment; self.sentAtUtc = sentAtUtc
        self.receivedAtUtc = receivedAtUtc; self.status = status; self.noticeKey = noticeKey
        self.noticeArgument = noticeArgument
    }

    /// Position in the conversation, always by this device's clock (creation or arrival).
    public var orderUtc: Date {
        if direction == .incoming, let receivedAtUtc { return receivedAtUtc }
        return sentAtUtc
    }

    /// Time shown in the bubble: the sending time, never later than the arrival on this device.
    public var shownAtUtc: Date {
        if direction == .incoming, let receivedAtUtc, sentAtUtc > receivedAtUtc { return receivedAtUtc }
        return sentAtUtc
    }

    public var isVisible: Bool { status != .blocked }

    init(json o: JSONObject) throws {
        guard let id = o.uuid("localId") else { throw JSONError("Message without id") }
        self.init(localId: id)
        serverId = o.uuid("serverId")
        conversation = o.string("conversation", default: "")
        direction = ChatDirection.named(o.string("direction")) ?? .incoming
        kind = ChatMessageKind.named(o.string("kind")) ?? .text
        text = o.string("text")
        attachment = try o.object("attachment").map(ChatAttachment.init(json:))
        sentAtUtc = o.date("sentAtUtc") ?? Date(timeIntervalSince1970: 0)
        receivedAtUtc = o.date("receivedAtUtc")
        status = ChatMessageStatus.named(o.string("status")) ?? .received
        noticeKey = o.string("noticeKey")
        noticeArgument = o.string("noticeArgument")
    }

    var json: JSON {
        .object(JSONObject([
            ("localId", .guid(localId)), ("serverId", .optional(serverId.map(JSON.guid))),
            ("conversation", .string(conversation)), ("direction", .string(direction.rawValue)),
            ("kind", .string(kind.rawValue)), ("text", .optional(text.map(JSON.string))),
            ("attachment", attachment?.json ?? .null), ("sentAtUtc", .date(sentAtUtc)),
            ("receivedAtUtc", .optional(receivedAtUtc.map(JSON.date))), ("status", .string(status.rawValue)),
            ("noticeKey", .optional(noticeKey.map(JSON.string))),
            ("noticeArgument", .optional(noticeArgument.map(JSON.string))),
        ]))
    }
}

/// Identity keys seen in a message, waiting for the fingerprint check.
public struct PendingIdentity: Sendable, Equatable {
    public var x25519IdentityPublicKey = Data()
    public var ed25519IdentityPublicKey = Data()
    /// ML-DSA-65 identity key (NOX 5.0); nil only in archives written by NOX 4.x.
    public var mlDsaIdentityPublicKey: Data?
    public var fingerprint = ""

    public init(x25519IdentityPublicKey: Data, ed25519IdentityPublicKey: Data, mlDsaIdentityPublicKey: Data?,
                fingerprint: String) {
        self.x25519IdentityPublicKey = x25519IdentityPublicKey; self.ed25519IdentityPublicKey = ed25519IdentityPublicKey
        self.mlDsaIdentityPublicKey = mlDsaIdentityPublicKey; self.fingerprint = fingerprint
    }

    public func sameKeys(x25519: Data, ed25519: Data, mlDsa: Data) -> Bool {
        x25519IdentityPublicKey == x25519 && ed25519IdentityPublicKey == ed25519 && mlDsaIdentityPublicKey == mlDsa
    }

    init(json o: JSONObject) throws {
        x25519IdentityPublicKey = try o.data("x25519IdentityPublicKey", default: Data())
        ed25519IdentityPublicKey = try o.data("ed25519IdentityPublicKey", default: Data())
        mlDsaIdentityPublicKey = try o.data("mlDsaIdentityPublicKey")
        fingerprint = o.string("fingerprint", default: "")
    }

    var json: JSON {
        .object(JSONObject([
            ("x25519IdentityPublicKey", .data(x25519IdentityPublicKey)),
            ("ed25519IdentityPublicKey", .data(ed25519IdentityPublicKey)),
            ("mlDsaIdentityPublicKey", .optional(mlDsaIdentityPublicKey.map(JSON.data))),
            ("fingerprint", .string(fingerprint)),
        ]))
    }
}

public struct ChatConversation: Sendable, Equatable {
    /// Username of the other person, as the server spells it. Lookups ignore case.
    public var username: String
    public var displayName: String
    public var createdAtUtc: Date = epoch
    public var archived = false
    /// True once the fingerprint was compared.
    public var verified = false
    /// Keys of a trusted contact that changed: its messages are held until "Verify and accept".
    public var pendingIdentity: PendingIdentity?
    /// Keys of someone who wrote first and is not trusted yet: readable, replying needs the fingerprint check.
    public var unverifiedIdentity: PendingIdentity?
    public var lastReadMessageId: UUID?
    /// Trusted with the fingerprint of NOX 4.x (no ML-DSA key): the new fingerprint must be compared.
    public var needsReverification = false

    public init(username: String, displayName: String? = nil, createdAtUtc: Date = Date(timeIntervalSince1970: 0),
                archived: Bool = false, verified: Bool = false, pendingIdentity: PendingIdentity? = nil,
                unverifiedIdentity: PendingIdentity? = nil, lastReadMessageId: UUID? = nil,
                needsReverification: Bool = false) {
        self.username = username; self.displayName = displayName ?? username; self.createdAtUtc = createdAtUtc
        self.archived = archived; self.verified = verified; self.pendingIdentity = pendingIdentity
        self.unverifiedIdentity = unverifiedIdentity; self.lastReadMessageId = lastReadMessageId
        self.needsReverification = needsReverification
    }

    /// The composer is off until the fingerprint is compared.
    public var awaitsVerification: Bool { (unverifiedIdentity != nil || needsReverification) && !verified }

    init(json o: JSONObject) throws {
        guard let username = o.string("username") else { throw JSONError("Conversation without username") }
        self.init(username: username, displayName: o.string("displayName") ?? username,
                  createdAtUtc: o.date("createdAtUtc") ?? Date(timeIntervalSince1970: 0), archived: o.bool("archived"),
                  verified: o.bool("verified"), pendingIdentity: try o.object("pendingIdentity").map(PendingIdentity.init(json:)),
                  unverifiedIdentity: try o.object("unverifiedIdentity").map(PendingIdentity.init(json:)),
                  lastReadMessageId: o.uuid("lastReadMessageId"), needsReverification: o.bool("needsReverification"))
    }

    var json: JSON {
        .object(JSONObject([
            ("username", .string(username)), ("displayName", .string(displayName)), ("createdAtUtc", .date(createdAtUtc)),
            ("archived", .bool(archived)), ("verified", .bool(verified)),
            ("pendingIdentity", pendingIdentity?.json ?? .null), ("unverifiedIdentity", unverifiedIdentity?.json ?? .null),
            ("lastReadMessageId", .optional(lastReadMessageId.map(JSON.guid))),
            ("needsReverification", .bool(needsReverification)),
        ]))
    }
}

/// A conversation with what the list of chats shows about it.
public struct ConversationSummary: Sendable, Equatable, Identifiable {
    public var conversation: ChatConversation
    public var lastMessage: ChatMessage?
    public var unreadCount: Int
    public var lastActivityUtc: Date
    public var id: String { conversation.username.lowercased() }

    public init(conversation: ChatConversation, lastMessage: ChatMessage?, unreadCount: Int, lastActivityUtc: Date) {
        self.conversation = conversation; self.lastMessage = lastMessage; self.unreadCount = unreadCount
        self.lastActivityUtc = lastActivityUtc
    }
}
