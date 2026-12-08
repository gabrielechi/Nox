import Foundation
import Testing
@testable import NoxCore

/// Formats, bodies and notices shared with the desktop clients (port of ChatFormatsTest of Android). The texts are
/// Italian, the default language: no test changes the global language.
@Suite struct ChatFormatTests {
    @Test func bodyKeepsTextAsUtf8AndOmitsNulls() throws {
        let message = ChatMessage(localId: Guid.parse("3f2504e0-4f89-11d3-9a0c-0305e82c3301")!, kind: .text,
                                  text: "ciao 👋 \"tu\"\n\\", sentAtUtc: NoxDate.parse("2026-12-08T10:15:30.123Z")!)
        let json = String(decoding: ChatService.serializeBody(ChatService.body(for: message)), as: UTF8.self)
        #expect(json == #"{"v":1,"type":"text","id":"3f2504e0-4f89-11d3-9a0c-0305e82c3301","sentAtUtc":"2026-12-08T10:15:30.123Z","text":"ciao 👋 \"tu\"\n\\"}"#)
        // 16,000 UTF-16 units of emoji still fit in a message.
        var long = message
        long.text = String(repeating: "😀", count: ChatService.maximumTextLength / 2)
        #expect(ChatService.serializeBody(ChatService.body(for: long)).count < 40_000)
    }

    @Test func bodyWrittenByTheDesktopClientsIsRead() throws {
        let body = try ChatService.parseBody(Data((#"{"v":1,"type":"file","id":"3f2504e0-4f89-11d3-9a0c-0305e82c3301","sentAtUtc":"2026-12-08T10:15:30.1234567Z","#
            + #""transferId":"6f9619ff-8b86-d011-b42d-00c04fc964ff","fileName":"foto.jpg","size":12345,"fileCount":2,"#
            + #""thumb":"/9j/4AAQ","media":"image","future":"ignored"}"#).utf8))
        #expect(body.type == "file")
        #expect(body.transferId == Guid.parse("6f9619ff-8b86-d011-b42d-00c04fc964ff"))
        #expect(body.sentAtUtc == NoxDate.parse("2026-12-08T10:15:30.123Z"))
        #expect(body.size == 12345)
        #expect(body.fileCount == 2)
        #expect(body.thumb?.first == 0xFF)
        #expect(body.text == nil)
    }

    @Test func failuresBecomeTheNoticesOfTheDesktopClients() {
        #expect(ChatService.failureNotice(ChatUnavailableError(reason: .recipientOutdated, username: "bob"), "bob") == ("RecipientMustUpdateNox", "bob"))
        #expect(ChatService.failureNotice(ChatIdentityChangedError(username: "bob"), "bob") == ("ChatIdentityChanged", "bob"))
        #expect(ChatService.failureNotice(ApiError(statusCode: 409, key: "x", serverMessage: "Recipient mailbox is full."), "bob") == ("RecipientMailboxFull", nil))
        #expect(ChatService.failureNotice(NoxError.network(timeout: false), "bob") == ("CannotReachTheServerCheckYour", nil))
        #expect(ChatService.failureNotice(CancellationError(), "bob").0 == "ChatSendFailed")
    }

    @Test func formats() throws {
        let utc = TimeZone(identifier: "UTC")!
        #expect(ChatFormat.fileSize(512) == "512 \(Texts.t("Bytes"))")
        #expect(ChatFormat.fileSize(1536) == "1,5 KB")
        #expect(ChatFormat.fileSize(2 * 1024 * 1024) == "2 MB")
        #expect(ChatFormat.initials("mario.rossi") == "MR")
        #expect(ChatFormat.initials("alice") == "Al")
        #expect(ChatFormat.avatarColor("Alice", fingerprint: "AB") == ChatFormat.avatarColor("alice", fingerprint: "AB"))
        #expect(ChatFormat.fileIconKey("IMG_001.HEIC") == "image")
        #expect(ChatFormat.fileIconKey("contratto.pdf") == "pdf")
        let (masked, last) = try ChatFormat.maskFingerprint("ABCD 1234 EF56 7890")
        #expect(masked == "ABCD 1234 EF56 ••••")
        #expect(last == "7890")

        let now = NoxDate.parse("2026-12-08T18:00:00Z")!
        #expect(ChatFormat.day(NoxDate.parse("2026-12-08T09:00:00Z")!, now: now, zone: utc) == "Oggi")
        #expect(ChatFormat.day(NoxDate.parse("2026-12-07T09:00:00Z")!, now: now, zone: utc) == "Ieri")
        #expect(ChatFormat.day(NoxDate.parse("2026-12-04T09:00:00Z")!, now: now, zone: utc) == "Venerdì 4 dicembre")
        #expect(ChatFormat.shortDate(NoxDate.parse("2026-12-08T09:00:00Z")!, now: now, zone: utc) == "09:00")
        #expect(ChatFormat.shortDate(NoxDate.parse("2025-03-12T09:00:00Z")!, now: now, zone: utc) == "12/03/25")
        let file = ChatMessage(localId: UUID(), direction: .outgoing, kind: .file,
                               attachment: ChatAttachment(fileName: "foto.jpg", fileCount: 2))
        #expect(ChatFormat.preview(file) == "Tu: 📎 foto.jpg +1")
    }

    @Test func textsUseDotNetPlaceholders() {
        #expect(Texts.t("ChatMessageTooLong", 16000) == "Il messaggio supera i 16000 caratteri.")
        #expect(Texts.format("a {{b}} {0}", [1]) == "a {b} 1")
    }

    @Test func passwordRules() {
        #expect(!PasswordRules.isValid("short"))
        #expect(PasswordRules.missing("").count == 5)
        #expect(PasswordRules.isValid("Correct-Horse-42!"))
        #expect(PasswordRules.missing("CorrectHorse42") == [Texts.t("ASpecialCharacter")])
    }
}

@Suite struct VaultFormatTests {
    /// A vault written by a newer client keeps the members this one does not know, after them in the same order.
    @Test func unknownMembersSurviveARoundTrip() throws {
        let source = #"{"version":1,"x25519IdentityPublicKey":"AQI=","x25519IdentityPrivateKey":"AwQ=","ed25519IdentityPublicKey":"BQY=","ed25519IdentityPrivateKey":"Bwg=","signedPreKey":null,"previousSignedPreKeys":[],"nextSignedPreKeyId":3,"oneTimePreKeys":[],"nextOneTimePreKeyId":7,"trustedContacts":[],"kemOneTimePreKeys":[],"kemLastResortPreKey":null,"previousKemLastResortPreKeys":[],"nextKemPreKeyId":9,"futureFeature":{"a":[1,2]},"zeta":"z"}"#
        let payload = try UserKeyPayload(json: JSON.parse(source).objectValue!)
        #expect(payload.nextSignedPreKeyId == 3)
        #expect(payload.x25519IdentityPublicKey == Data([1, 2]))
        let written = payload.json.serializedString()
        #expect(written.hasSuffix(#""futureFeature":{"a":[1,2]},"zeta":"z"}"#))
        #expect(written.contains(#""signedPreKey":null"#), "the vault writes nulls, as the desktop clients")
        #expect(try UserKeyPayload(json: JSON.parse(written).objectValue!).json.serializedString() == written)
    }

    @Test func encryptedVaultOpensWithTheSameKey() throws {
        let payload = UserKeyPayload()
        payload.x25519IdentityPublicKey = Bytes.random(32)
        payload.nextKemPreKeyId = 42
        let key = Bytes.random(32)
        let encrypted = try VaultCodec.encrypt(payloadKey: key, payload: payload)
        let opened = try VaultCodec.decrypt(payloadKey: key, encrypted: encrypted)
        #expect(opened.x25519IdentityPublicKey == payload.x25519IdentityPublicKey)
        #expect(opened.nextKemPreKeyId == 42)
        #expect(throws: (any Error).self) { _ = try VaultCodec.decrypt(payloadKey: Bytes.random(32), encrypted: encrypted) }
    }
}

@Suite struct ChatStoreTests {
    @Test func journalIsReplayedAndProtectedByTheKey() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let file = root.appendingPathComponent("a.noxchat")
        let key = Bytes.random(32)
        var ids: [UUID] = []
        do {
            let store = try ChatStore.open(file, storeKey: key)
            _ = try store.ensureConversation("Bob", verified: true)
            for i in 0..<5 {
                let message = ChatMessage(localId: UUID(), conversation: "Bob", direction: .outgoing, text: "m\(i)",
                                          sentAtUtc: Date(timeIntervalSince1970: TimeInterval(1_800_000_000 + i)),
                                          status: .sent)
                ids.append(message.localId)
                try store.addMessage(message)
            }
            _ = try store.updateMessage(ids[1]) { $0.text = "edited" }
            try store.deleteMessage(ids[2])
            store.close()
        }
        let reopened = try ChatStore.open(file, storeKey: key)
        defer { reopened.close() }
        #expect(reopened.messages("bob").map(\.text) == ["m0", "edited", "m3", "m4"])
        #expect(reopened.find("BOB")?.verified == true)
        #expect(throws: (any Error).self) { _ = try ChatStore.open(file, storeKey: Bytes.random(32)) }
    }

    @Test func archiveFileIsPerServerAndAccount() {
        let directory = URL(fileURLWithPath: "/tmp/nox")
        let file = ChatStore.defaultFile(directory: directory, serverUrl: "https://nox.example.org:8443", username: " Alice ")
        #expect(file.path == "/tmp/nox/nox.example.org_8443/alice.noxchat")
    }
}

@Suite struct SessionTimingTests {
    @Test func tokensAreRenewedFiveMinutesBeforeExpiry() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        #expect(ChatSession.renewalDelay(expiry: now.addingTimeInterval(3600), now: now) == 3300)
        // Short tokens (tests): at half of their life, never sooner than 20 seconds.
        #expect(ChatSession.renewalDelay(expiry: now.addingTimeInterval(400), now: now) == 200)
        #expect(ChatSession.renewalDelay(expiry: now.addingTimeInterval(10), now: now) == 20)
    }

    @Test func jwtExpiryIsRead() {
        let token = FakeNoxServer.jwt("alice", lifetime: 3600)
        let expiry = ApiClient.readJwtExpiry(token)
        #expect(expiry != nil)
        #expect(abs((expiry?.timeIntervalSinceNow ?? 0) - 3600) < 5)
    }
}
