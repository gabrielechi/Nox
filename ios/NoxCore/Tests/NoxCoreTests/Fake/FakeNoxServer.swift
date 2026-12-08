import Foundation
import Synchronization
@testable import NoxCore

/// An in-memory NOX server with the routes and the rules the client relies on (claims of one-time prekeys, last-resort
/// ML-KEM key, vault versions, mailbox, transfers, SignalR notifications). Enough to run two real clients against each
/// other in a test. Port of the FakeNoxServer of the Android tests, on a real local socket.
final class FakeNoxServer: Sendable {
    static let recipientWithoutChat = "Recipient does not support chat yet."

    private final class User {
        let id = UUID()
        let name: String
        let password: String
        let salt: Data
        var vault: Data
        var x25519: Data
        var ed25519: Data
        var mlDsa: Data?
        var vaultVersion: Int64 = 1
        var signed: Signed?
        var oneTime: [OneTime] = []
        var kem: [Kem] = []

        init(name: String, password: String, salt: Data, vault: Data, x25519: Data, ed25519: Data, mlDsa: Data?) {
            self.name = name
            self.password = password
            self.salt = salt
            self.vault = vault
            self.x25519 = x25519
            self.ed25519 = ed25519
            self.mlDsa = mlDsa
        }
    }

    private struct Signed {
        var keyId: Int
        var publicKey: Data
        var signature: Data
        var mlDsaSignature: Data?
        var createdAt: Date
    }

    private final class OneTime {
        let keyId: Int
        let publicKey: Data
        var claimed = false
        init(keyId: Int, publicKey: Data) { self.keyId = keyId; self.publicKey = publicKey }
    }

    private final class Kem {
        let dto: JSONObject
        let lastResort: Bool
        var claimed = false
        init(_ dto: JSONObject, lastResort: Bool) { self.dto = dto; self.lastResort = lastResort }
        var keyId: Int { dto.int("keyId") ?? 0 }
        var hasMlDsa: Bool { !(dto["mlDsaSignature"]?.isNull ?? true) }
    }

    private struct Message {
        var id: UUID
        var recipient: String
        var sender: String
        var header: Data
        var ciphertext: Data
        var createdAt: Date
    }

    private final class TransferFile {
        let id = UUID()
        let index: Int
        let header: Data
        let length: Int64
        var content: Data?
        init(index: Int, header: Data, length: Int64) { self.index = index; self.header = header; self.length = length }
    }

    private final class Transfer {
        let id = UUID()
        let sender: String
        let recipient: String
        let header: Data
        let files: [TransferFile]
        let chat: Bool
        let createdAt = Date()
        var downloaded = false
        var expiresAt: Date { createdAt.addingTimeInterval(24 * 3600) }
        init(sender: String, recipient: String, header: Data, files: [TransferFile], chat: Bool) {
            self.sender = sender
            self.recipient = recipient
            self.header = header
            self.files = files
            self.chat = chat
        }
    }

    private struct State {
        var users: [String: User] = [:]
        var tokens: [String: String] = [:]
        var messages: [Message] = []
        var transfers: [UUID: Transfer] = [:]
        var sockets: [UUID: (user: String, socket: ServerWebSocket)] = [:]
        var failNextAck = false
        var tokenLifetime: TimeInterval = 3600
        var refuseLogins = false
    }

    private let state = Locked(State())
    private let http = Mutex<LocalHttpServer?>(nil)

    private init() {}

    static func start() async throws -> FakeNoxServer {
        let server = FakeNoxServer()
        let http = try await LocalHttpServer(
            handler: { [weak server] request in
                guard let server else { return .text(503, "Stopped") }
                return server.state.withLock { state in
                    do { return try server.route(request, &state) } catch {
                        return .text(500, "Server error: \(error)")
                    }
                }
            },
            webSocket: { [weak server] request, socket in server?.openSocket(request, socket) })
        server.http.withLock { $0 = http }
        return server
    }

    var url: String { http.withLock { $0?.url ?? "" } }

    func stop() {
        http.withLock { $0?.stop() }
    }

    // MARK: Test helpers

    func pendingCount(_ username: String) -> Int {
        state.withLock { s in s.messages.count { $0.recipient.lowercased() == username.lowercased() } }
    }

    func availableOneTimePreKeys(_ username: String) -> Int {
        state.withLock { s in s.users[username.lowercased()]!.oneTime.count { !$0.claimed } }
    }

    func availableKemPreKeys(_ username: String) -> Int {
        state.withLock { s in s.users[username.lowercased()]!.kem.count { !$0.lastResort && !$0.claimed } }
    }

    func vaultVersion(_ username: String) -> Int64 { state.withLock { $0.users[username.lowercased()]!.vaultVersion } }

    func failNextAck() { state.withLock { $0.failNextAck = true } }

    /// Tokens issued from now on expire after `seconds`.
    func setTokenLifetime(_ seconds: TimeInterval) { state.withLock { $0.tokenLifetime = seconds } }

    /// Every token issued so far stops working (401), as after a restart of the server with a new signing key.
    func revokeTokens() { state.withLock { $0.tokens.removeAll() } }

    /// Flips one byte of every stored file of `transferId`.
    func corruptTransfer(_ transferId: UUID) {
        state.withLock { s in
            for file in s.transfers[transferId]?.files ?? [] {
                guard var content = file.content, !content.isEmpty else { continue }
                let middle = content.startIndex + content.count / 2
                content[middle] ^= 1
                file.content = content
            }
        }
    }

    /// An attacker (or a broken server) publishes other identity keys for `username`.
    func replacePublishedKeys(_ username: String, x25519: Data, ed25519: Data) {
        state.withLock { s in
            s.users[username.lowercased()]!.x25519 = x25519
            s.users[username.lowercased()]!.ed25519 = ed25519
        }
    }

    func hasTransfer(_ transferId: UUID) -> Bool { state.withLock { $0.transfers[transferId] != nil } }

    var openSockets: Int { state.withLock { $0.sockets.count } }

    /// Closes every notification socket from the server side.
    func dropSockets() {
        let sockets = state.withLock { s in
            defer { s.sockets.removeAll() }
            return s.sockets.values.map(\.socket)
        }
        for socket in sockets { socket.drop() }
    }

    /// Sends a raw SignalR message to every socket of `username`.
    func notify(_ username: String, target: String, argument: JSON) {
        let message = JSON.object(JSONObject([("type", .int(1)), ("target", .string(target)),
                                              ("arguments", .array([argument]))])).serializedString() + "\u{1E}"
        let sockets = state.withLock { s in s.sockets.values.filter { $0.user == username.lowercased() }.map(\.socket) }
        for socket in sockets { socket.send(message) }
    }

    // MARK: Routing

    private func route(_ request: HttpRequest, _ s: inout State) throws -> HttpResponse {
        let path = request.path.hasSuffix("/") ? String(request.path.dropLast()) : request.path
        let segments = path.split(separator: "/").map(String.init)
        let method = request.method
        // File contents are not JSON: only JSON bodies are parsed.
        let body = (try? JSON.parse(request.body))?.objectValue ?? JSONObject()

        if path == "/api/health" { return .ok }
        if path == "/api/auth/username-exists" && method == "POST" {
            let name = body.string("username") ?? ""
            return .json(.bool(s.users[name.lowercased()] != nil))
        }
        if path == "/api/auth/register" && method == "POST" { return try register(body, &s) }
        if path == "/api/auth/login" && method == "POST" { return try login(body, &s) }

        guard let token = request.bearer, let name = s.tokens[token], let user = s.users[name] else {
            return .text(401, "Unauthorized")
        }
        if path == "/hubs/notifications/negotiate" && method == "POST" {
            return .json(200, #"{"negotiateVersion":1,"connectionId":"c1","connectionToken":"t1","availableTransports":[{"transport":"WebSockets","transferFormats":["Text","Binary"]}]}"#)
        }
        switch true {
        case path == "/api/auth/me":
            return .json(.object(JSONObject([
                ("username", .string(user.name)), ("payloadSalt", .data(user.salt)),
                ("encryptedKeyPayload", .data(user.vault)), ("x25519PublicKey", .data(user.x25519)),
                ("ed25519PublicKey", .data(user.ed25519)), ("vaultVersion", .int64(user.vaultVersion)),
            ])))
        case path == "/api/auth/vault" && method == "PUT":
            if let expected = body.int64("expectedVaultVersion"), expected != user.vaultVersion {
                return .json(.object(JSONObject([("vaultVersion", .int64(user.vaultVersion)),
                                                 ("encryptedKeyPayload", .data(user.vault))])), status: 409)
            }
            user.vault = try body.data("encryptedKeyPayload") ?? Data()
            user.vaultVersion += 1
            return .json(.object(JSONObject([("vaultVersion", .int64(user.vaultVersion))])))
        case path == "/api/prekeys/status":
            return .json(status(user))
        case path == "/api/prekeys/signed":
            user.signed = Signed(keyId: body.int("keyId") ?? 0, publicKey: try body.data("publicKey") ?? Data(),
                                 signature: try body.data("signature") ?? Data(),
                                 mlDsaSignature: try body.data("mlDsaSignature"), createdAt: Date())
            return .ok
        case path == "/api/prekeys/one-time":
            let keys = body.array("keys").compactMap(\.objectValue)
            guard (25...100).contains(keys.count) else { return .text(400, "At least 25 one-time prekeys are required.") }
            for key in keys { user.oneTime.append(OneTime(keyId: key.int("keyId") ?? 0, publicKey: try key.data("publicKey") ?? Data())) }
            return .ok
        case path == "/api/prekeys/kem/one-time":
            for key in body.array("keys").compactMap(\.objectValue) { user.kem.append(Kem(key, lastResort: false)) }
            return .ok
        case path == "/api/prekeys/kem/last-resort":
            user.kem.removeAll { $0.lastResort }
            user.kem.append(Kem(body, lastResort: true))
            return .ok
        case path == "/api/prekeys/mldsa-identity":
            let key = try body.data("publicKey") ?? Data()
            if let existing = user.mlDsa, existing != key {
                return .text(409, "A different ML-DSA identity key is already set.")
            }
            user.mlDsa = key
            return .ok
        case path == "/api/prekeys/kem/reset":
            user.kem.removeAll()
            if let last = body.object("lastResort") { user.kem.append(Kem(last, lastResort: true)) }
            for key in body.array("oneTimeKeys").compactMap(\.objectValue) { user.kem.append(Kem(key, lastResort: false)) }
            return .ok
        case path == "/api/prekeys/recover-bundle":
            return try recover(user, body)
        case segments.count == 4 && segments[1] == "users" && segments[3] == "prekey-bundle":
            return bundle(segments[2].removingPercentEncoding ?? segments[2], mlDsa: request.query["mldsa"] == "true", &s)
        case path == "/api/messages" && method == "POST":
            guard let recipient = s.users[(body.string("recipientUsername") ?? "").lowercased()] else {
                return .text(404, "Recipient not found.")
            }
            let ciphertext = try body.data("ciphertext") ?? Data()
            if ciphertext.count > 65536 { return .text(413, "Message too large.") }
            let message = Message(id: UUID(), recipient: recipient.name, sender: user.name,
                                  header: try body.data("header") ?? Data(), ciphertext: ciphertext, createdAt: Date())
            s.messages.append(message)
            notifyLocked(recipient.name, target: "MessageReceived",
                         argument: .object(JSONObject([("messageId", .guid(message.id))])), &s)
            return .json(.object(JSONObject([("messageId", .guid(message.id)),
                                             ("createdAtUtc", .date(message.createdAt))])))
        case path == "/api/messages/pending":
            let limit = Int(request.query["limit"] ?? "") ?? 100
            let list = s.messages.filter { $0.recipient == user.name }.prefix(limit).map { m -> JSON in
                .object(JSONObject([("messageId", .guid(m.id)), ("senderUsername", .string(m.sender)),
                                    ("header", .data(m.header)), ("ciphertext", .data(m.ciphertext)),
                                    ("createdAtUtc", .date(m.createdAt))]))
            }
            return .json(.array(list))
        case path == "/api/messages/ack":
            if s.failNextAck {
                s.failNextAck = false
                return .text(500, "Simulated failure")
            }
            let ids = Set(body.array("messageIds").compactMap { $0.stringValue.flatMap(Guid.parse) })
            s.messages.removeAll { $0.recipient == user.name && ids.contains($0.id) }
            return .ok
        case path == "/api/transfers" && method == "POST":
            return try createTransfer(user, body, &s)
        case path == "/api/transfers/inbox":
            let list = s.transfers.values.filter { $0.recipient == user.name && !$0.chat && !$0.downloaded }
                .sorted { $0.createdAt < $1.createdAt }
                .map { t -> JSON in
                    .object(JSONObject([("transferId", .guid(t.id)), ("senderUsername", .string(t.sender)),
                                        ("createdAtUtc", .date(t.createdAt)), ("expiresAtUtc", .date(t.expiresAt)),
                                        ("fileCount", .int(t.files.count))]))
                }
            return .json(.array(list))
        case segments.count >= 3 && segments[1] == "transfers":
            return transfer(user, segments, method, request, &s)
        default:
            return .text(404, "Not found")
        }
    }

    private func register(_ body: JSONObject, _ s: inout State) throws -> HttpResponse {
        let name = body.string("username") ?? ""
        guard s.users[name.lowercased()] == nil else { return .text(409, "Username already exists.") }
        s.users[name.lowercased()] = User(
            name: name, password: body.string("password") ?? "", salt: try body.data("payloadSalt") ?? Data(),
            vault: try body.data("encryptedKeyPayload") ?? Data(), x25519: try body.data("x25519PublicKey") ?? Data(),
            ed25519: try body.data("ed25519PublicKey") ?? Data(), mlDsa: try body.data("mlDsaPublicKey"))
        return .ok
    }

    private func login(_ body: JSONObject, _ s: inout State) throws -> HttpResponse {
        guard let user = s.users[(body.string("username") ?? "").lowercased()],
              user.password == body.string("password") else {
            return .text(401, "Invalid username or password.")
        }
        let token = Self.jwt(user.name, lifetime: s.tokenLifetime)
        s.tokens[token] = user.name.lowercased()
        return .json(.object(JSONObject([
            ("jwt", .string(token)), ("payloadSalt", .data(user.salt)), ("encryptedKeyPayload", .data(user.vault)),
            ("x25519PublicKey", .data(user.x25519)), ("ed25519PublicKey", .data(user.ed25519)),
            ("vaultVersion", .int64(user.vaultVersion)),
        ])))
    }

    private func status(_ user: User) -> JSON {
        let oneTime = user.oneTime.filter { !$0.claimed }.sorted { $0.keyId < $1.keyId }
        let kem = user.kem.filter { !$0.lastResort && !$0.claimed }.sorted { $0.keyId < $1.keyId }
        let lastResort = user.kem.first { $0.lastResort }
        let signed = user.signed
        return .object(JSONObject([
            ("hasSignedPreKey", .bool(signed != nil)),
            ("signedPreKeyId", signed.map { .int($0.keyId) } ?? .null),
            ("signedPreKeyCreatedAtUtc", signed.map { .date($0.createdAt) } ?? .null),
            ("signedPreKeyExpiresAtUtc", signed.map { .date($0.createdAt.addingTimeInterval(30 * 86400)) } ?? .null),
            ("availableOneTimePreKeys", .int(oneTime.count)),
            ("availableOneTimePreKeyDetails", .array(oneTime.map {
                .object(JSONObject([("keyId", .int($0.keyId)), ("publicKey", .data($0.publicKey))]))
            })),
            ("availableKemOneTimePreKeys", .int(kem.count)),
            ("availableKemOneTimePreKeyIds", .array(kem.map { .int($0.keyId) })),
            ("hasLastResortKemPreKey", .bool(lastResort != nil)),
            ("lastResortKemPreKeyId", lastResort.map { .int($0.keyId) } ?? .null),
            ("supportsMlDsa", .bool(true)),
            ("mlDsaIdentityPublicKey", user.mlDsa.map(JSON.data) ?? .null),
            ("signedPreKeyHasMlDsaSignature", .bool(signed?.mlDsaSignature != nil)),
            ("kemPreKeysWithoutMlDsaSignature", .int(user.kem.count { ($0.lastResort || !$0.claimed) && !$0.hasMlDsa })),
        ]))
    }

    private func recover(_ user: User, _ body: JSONObject) throws -> HttpResponse {
        guard body.string("password") == user.password else { return .text(401, "Invalid password.") }
        user.x25519 = try body.data("x25519IdentityPublicKey") ?? Data()
        user.ed25519 = try body.data("ed25519IdentityPublicKey") ?? Data()
        user.mlDsa = try body.data("mlDsaIdentityPublicKey")
        user.vault = try body.data("encryptedKeyPayload") ?? Data()
        user.vaultVersion += 1
        user.signed = Signed(keyId: body.int("signedPreKeyId") ?? 0,
                             publicKey: try body.data("signedPreKeyPublicKey") ?? Data(),
                             signature: try body.data("signedPreKeySignature") ?? Data(),
                             mlDsaSignature: try body.data("signedPreKeyMlDsaSignature"), createdAt: Date())
        user.oneTime = try body.array("oneTimePreKeys").compactMap(\.objectValue).map {
            OneTime(keyId: $0.int("keyId") ?? 0, publicKey: try $0.data("publicKey") ?? Data())
        }
        user.kem.removeAll()
        if let last = body.object("kemLastResortPreKey") { user.kem.append(Kem(last, lastResort: true)) }
        for key in body.array("kemOneTimePreKeys").compactMap(\.objectValue) { user.kem.append(Kem(key, lastResort: false)) }
        return .ok
    }

    private func bundle(_ name: String, mlDsa: Bool, _ s: inout State) -> HttpResponse {
        guard let recipient = s.users[name.lowercased()] else { return .text(404, "User not found.") }
        guard let signed = recipient.signed else { return .text(409, "Recipient has no signed prekey.") }
        if mlDsa && (recipient.mlDsa == nil || signed.mlDsaSignature == nil) { return .text(409, Self.recipientWithoutChat) }
        let kem: Kem
        if let fresh = recipient.kem.first(where: { !$0.lastResort && !$0.claimed && (!mlDsa || $0.hasMlDsa) }) {
            fresh.claimed = true
            kem = fresh
        } else if let last = recipient.kem.last(where: { $0.lastResort && (!mlDsa || $0.hasMlDsa) }) {
            kem = last
        } else {
            return .text(409, Self.recipientWithoutChat)
        }
        let oneTime = recipient.oneTime.first { !$0.claimed }
        oneTime?.claimed = true
        return .json(.object(JSONObject([
            ("userId", .guid(recipient.id)), ("username", .string(recipient.name)),
            ("x25519IdentityPublicKey", .data(recipient.x25519)), ("ed25519IdentityPublicKey", .data(recipient.ed25519)),
            ("signedPreKeyId", .int(signed.keyId)), ("signedPreKeyPublicKey", .data(signed.publicKey)),
            ("signedPreKeySignature", .data(signed.signature)),
            ("oneTimePreKeyId", oneTime.map { .int($0.keyId) } ?? .null),
            ("oneTimePreKeyPublicKey", oneTime.map { .data($0.publicKey) } ?? .null),
            ("kemPreKeyId", .int(kem.keyId)), ("kemPreKeyPublicKey", kem.dto["publicKey"] ?? .null),
            ("kemPreKeySignature", kem.dto["signature"] ?? .null), ("kemPreKeyIsLastResort", .bool(kem.lastResort)),
            ("mlDsaIdentityPublicKey", recipient.mlDsa.map(JSON.data) ?? .null),
            ("signedPreKeyMlDsaSignature", signed.mlDsaSignature.map(JSON.data) ?? .null),
            ("kemPreKeyMlDsaSignature", kem.dto["mlDsaSignature"] ?? .null),
        ])))
    }

    private func createTransfer(_ user: User, _ body: JSONObject, _ s: inout State) throws -> HttpResponse {
        guard let recipient = s.users[(body.string("recipientUsername") ?? "").lowercased()] else {
            return .text(404, "Recipient not found.")
        }
        let files = try body.array("files").compactMap(\.objectValue).map {
            TransferFile(index: $0.int("fileIndex") ?? 0, header: try $0.data("fileHeader") ?? Data(),
                         length: $0.int64("ciphertextLength") ?? 0)
        }
        let transfer = Transfer(sender: user.name, recipient: recipient.name, header: try body.data("x3dhHeader") ?? Data(),
                                files: files, chat: body.bool("isChatAttachment"))
        s.transfers[transfer.id] = transfer
        if !transfer.chat {
            notifyLocked(recipient.name, target: "TransferReceived",
                         argument: .object(JSONObject([("transferId", .guid(transfer.id))])), &s)
        }
        return .json(.object(JSONObject([
            ("transferId", .guid(transfer.id)), ("expiresAtUtc", .date(transfer.expiresAt)),
            ("files", .array(files.map {
                .object(JSONObject([("fileId", .guid($0.id)), ("fileIndex", .int($0.index)),
                                    ("uploadPath", .string("/api/transfers/\(Guid.d(transfer.id))/files/\(Guid.d($0.id))/content"))]))
            })),
        ])))
    }

    private func transfer(_ user: User, _ segments: [String], _ method: String, _ request: HttpRequest,
                          _ s: inout State) -> HttpResponse {
        guard let id = Guid.parse(segments[2]), let transfer = s.transfers[id],
              user.name == transfer.recipient || user.name == transfer.sender else {
            return .text(404, "Transfer not found.")
        }
        switch segments.count {
        case 3:
            let sender = s.users[transfer.sender.lowercased()]!
            return .json(.object(JSONObject([
                ("transferId", .guid(transfer.id)), ("senderUsername", .string(transfer.sender)),
                ("senderX25519PublicKey", .data(sender.x25519)), ("senderEd25519PublicKey", .data(sender.ed25519)),
                ("x3dhHeader", .data(transfer.header)), ("createdAtUtc", .date(transfer.createdAt)),
                ("expiresAtUtc", .date(transfer.expiresAt)),
                ("files", .array(transfer.files.map {
                    .object(JSONObject([("fileId", .guid($0.id)), ("fileIndex", .int($0.index)),
                                        ("fileHeader", .data($0.header)), ("ciphertextLength", .int64($0.length)),
                                        ("isUploaded", .bool($0.content != nil)), ("downloadPath", .string(""))]))
                })),
            ])))
        case 4 where segments[3] == "downloaded":
            transfer.downloaded = true
            return .ok
        case 4 where segments[3] == "tampered":
            s.transfers.removeValue(forKey: id)
            return .ok
        case 6 where segments[3] == "files" && segments[5] == "content":
            guard let file = transfer.files.first(where: { Guid.d($0.id) == segments[4].lowercased() }) else {
                return .text(404, "File not found.")
            }
            if method == "POST" {
                guard Int64(request.body.count) == file.length else { return .text(400, "Length mismatch.") }
                file.content = request.body
                return .ok
            }
            guard let content = file.content else { return .text(409, "Not uploaded.") }
            return .bytes(content)
        default:
            return .text(404, "Not found")
        }
    }

    // MARK: Notifications (SignalR JSON protocol)

    private func openSocket(_ request: HttpRequest, _ socket: ServerWebSocket) {
        let id = UUID()
        let accepted = state.withLock { s -> Bool in
            guard let token = request.query["access_token"], let name = s.tokens[token] else { return false }
            s.sockets[id] = (name, socket)
            return true
        }
        guard accepted else {
            socket.close()
            return
        }
        let handshakeDone = Mutex(false)
        socket.onText = { text in
            // The first message is the handshake; afterwards only pings arrive.
            if !handshakeDone.withLock({ done in defer { done = true }; return done }) {
                socket.send("{}\u{1E}")
            }
        }
        socket.onClose = { [weak self] in _ = self?.state.withLock { $0.sockets.removeValue(forKey: id) } }
    }

    private func notifyLocked(_ username: String, target: String, argument: JSON, _ s: inout State) {
        let message = JSON.object(JSONObject([("type", .int(1)), ("target", .string(target)),
                                              ("arguments", .array([argument]))])).serializedString() + "\u{1E}"
        for entry in s.sockets.values where entry.user == username.lowercased() { entry.socket.send(message) }
    }

    static func jwt(_ name: String, lifetime: TimeInterval) -> String {
        func encode(_ text: String) -> String {
            Data(text.utf8).base64EncodedString().replacingOccurrences(of: "+", with: "-")
                .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        }
        let exp = Int64(Date().addingTimeInterval(lifetime).timeIntervalSince1970)
        return encode(#"{"alg":"none"}"#) + "." + encode(#"{"sub":"\#(name)","exp":\#(exp),"n":"\#(UUID().uuidString)"}"#) + ".signature"
    }
}
