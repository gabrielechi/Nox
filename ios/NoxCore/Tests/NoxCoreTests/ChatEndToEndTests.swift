import Foundation
import Testing
@testable import NoxCore

/// A real client (keys, vault, archive) of the end-to-end tests.
final class TestClient: @unchecked Sendable {
    let name: String
    let password: String
    let serverUrl: String
    let api = ApiClient()
    let account: AccountService
    let directory: URL
    var vault: VaultSession!
    var chat: ChatService!

    var downloads: URL { directory.appendingPathComponent("downloads", isDirectory: true) }

    init(_ name: String, serverUrl: String, root: URL, password: String = "Correct-Horse-42!") throws {
        self.name = name
        self.password = password
        self.serverUrl = serverUrl
        account = AccountService(api: api)
        directory = root.appendingPathComponent("\(name)-\(UUID().uuidString.prefix(8))", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    /// As the app's first run does: connection check and username check (both before signing in), then registration.
    func register() async throws {
        _ = try await account.connect(serverUrl)
        #expect(try await !account.usernameExists(name), "\(name) is new")
        try await account.register(serverUrl: serverUrl, username: name, password: password)
        #expect(try await account.usernameExists(name))
    }

    @discardableResult
    func signIn(choice: IdentityChoice = .cancel) async throws -> TestClient {
        try api.configureServer(serverUrl)
        let signedIn = try await account.signIn(serverUrl: serverUrl, username: name, password: password) { _ in choice }
        vault = signedIn.vault
        try openChat()
        return self
    }

    func openChat() throws {
        var storeKey = ChatStore.deriveStoreKey(payloadKey: vault.payloadKey)
        defer { Bytes.wipe(&storeKey) }
        let file = ChatStore.defaultFile(directory: directory, serverUrl: serverUrl, username: name)
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        let store = try ChatStore.open(file, storeKey: storeKey)
        chat = ChatService(api: api, vault: vault, store: store, preKeys: PreKeyManager(),
                           storage: DirectoryAttachmentStorage(directory: downloads,
                                                               workDirectory: directory.appendingPathComponent("work")))
    }

    @discardableResult
    func startVerifiedChat(_ other: String) async throws -> ChatConversation {
        let check = try await chat.checkRecipient(other)
        return try await chat.startChat(check)
    }

    func close() { chat?.store.close() }
}

func temporaryDirectory() throws -> URL {
    let url = FileManager.default.temporaryDirectory.appendingPathComponent("nox-tests-\(UUID().uuidString)", isDirectory: true)
    try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    return url
}

/// Two real clients talking through an in-memory NOX server (port of ChatEndToEndTest of Android).
@Suite(.serialized) final class ChatEndToEndTests {
    let server: FakeNoxServer
    let root: URL
    var clients: [TestClient] = []

    init() async throws {
        server = try await FakeNoxServer.start()
        root = try temporaryDirectory()
    }

    deinit {
        clients.forEach { $0.close() }
        server.stop()
        try? FileManager.default.removeItem(at: root)
    }

    func client(_ name: String) throws -> TestClient {
        let client = try TestClient(name, serverUrl: server.url, root: root)
        clients.append(client)
        return client
    }

    func pair() async throws -> (TestClient, TestClient) {
        let alice = try client("alice")
        try await alice.register()
        try await alice.signIn()
        let bob = try client("bob")
        try await bob.register()
        try await bob.signIn()
        return (alice, bob)
    }

    @Test func registrationAndSignInPublishEveryKey() async throws {
        let (alice, _) = try await pair()
        #expect(server.availableOneTimePreKeys("alice") == PreKeyManager.target)
        #expect(server.availableKemPreKeys("alice") == PreKeyManager.target)
        #expect(alice.vault.vault.oneTimePreKeys.count >= PreKeyManager.target)
        #expect(alice.vault.vault.kemLastResortPreKey != nil)
        // A second sign-in finds everything in place and changes nothing on the server.
        let again = try await client("alice").signIn()
        #expect(server.availableOneTimePreKeys("alice") == PreKeyManager.target)
        #expect(alice.vault.vault.signedPreKey?.keyId == again.vault.vault.signedPreKey?.keyId)
    }

    @Test func wrongPasswordIsRefused() async throws {
        try await client("carol").register()
        let error = await #expect(throws: ApiError.self) {
            _ = try await AccountService(api: ApiClient()).signIn(serverUrl: self.server.url, username: "carol",
                                                                  password: "Wrong-password-1!") { _ in .cancel }
        }
        #expect(error?.key == "IncorrectUsernameOrPasswordAfterFive")
    }

    @Test func firstMessageReachesAnUnverifiedConversationUntilTheFingerprintIsCompared() async throws {
        let (alice, bob) = try await pair()
        let conversation = try await alice.startVerifiedChat("bob")
        #expect(conversation.verified)

        let text = "Ciao Bob 👋 — “quotes” \\ and\nnew line"
        let sent = try await alice.chat.sendText("bob", text)
        #expect(sent.status == .sent)
        #expect(sent.serverId != nil)

        let kemBefore = bob.vault.vault.kemOneTimePreKeys.count
        #expect(try await bob.chat.receivePending() == 1)
        #expect(server.pendingCount("bob") == 0)
        #expect(bob.vault.vault.kemOneTimePreKeys.count == kemBefore - 1, "the one-time ML-KEM key is consumed")

        let received = try #require(bob.chat.store.messages("alice").first)
        #expect(bob.chat.store.messages("alice").count == 1)
        #expect(received.text == text)
        #expect(received.localId == sent.localId)
        #expect(received.status == .received)
        let bobView = try #require(bob.chat.store.find("alice"))
        #expect(!bobView.verified)
        #expect(bobView.unverifiedIdentity != nil)
        #expect(bobView.awaitsVerification)

        // Replying needs the fingerprint check first.
        let refused = try await bob.chat.sendText("alice", "Hi")
        #expect(refused.status == .failed)
        #expect(refused.noticeKey == "CheckAndVerifyTheRecipientFirst")

        let verification = try await bob.chat.verification("alice")
        let expected = try IdentityKeys.fingerprint(username: "alice", vault: alice.vault.vault)
        #expect(verification == .firstContact(expected))
        try await bob.chat.acceptUnverifiedIdentity("alice")
        #expect(bob.chat.store.find("alice")?.verified == true)

        let retried = try #require(try await bob.chat.retry(refused.localId))
        #expect(retried.status == .sent)
        #expect(try await alice.chat.receivePending() == 1)
        #expect(alice.chat.store.messages("bob").last?.text == "Hi")
        #expect(alice.chat.store.find("bob")?.verified == true)
    }

    @Test func attachmentsTravelEncryptedAndAreVerifiedBeforeSaving() async throws {
        let (alice, bob) = try await pair()
        try await alice.startVerifiedChat("bob")
        try await bob.startVerifiedChat("alice")

        let original = root.appendingPathComponent("holiday photo.bin")
        let originalBytes = Bytes.random(2 * 1024 * 1024 + 12345)
        try originalBytes.write(to: original)
        let second = root.appendingPathComponent("notes.txt")
        try Data("Second file".utf8).write(to: second)
        let sent = try await alice.chat.sendFiles("bob", [OutgoingFile(url: original), OutgoingFile(url: second)])
        #expect(sent.status == .sent, "notice: \(sent.noticeKey ?? "none")")
        #expect(sent.attachment?.fileCount == 2)

        #expect(try await bob.chat.receivePending() == 1)
        let message = try #require(bob.chat.store.messages("alice").first)
        #expect(message.kind == .file)
        #expect(message.attachment?.fileName == "holiday photo.bin")
        #expect(message.attachment?.size == Int64(originalBytes.count + 11))

        let saved = try await bob.chat.downloadAttachment(message.localId)
        #expect(saved.count == 2)
        #expect(try Data(contentsOf: URL(fileURLWithPath: saved[0])) == originalBytes)
        #expect(try String(contentsOf: URL(fileURLWithPath: saved[1]), encoding: .utf8) == "Second file")
        let downloaded = try #require(bob.chat.store.findMessage(message.localId))
        #expect(downloaded.status == .downloaded)
        #expect(downloaded.attachment?.localPath == saved[0])
        #expect(bob.chat.progress(message.localId) == nil)

        // A second download of the same name does not overwrite the first file.
        let again = try await alice.chat.sendFiles("bob", [OutgoingFile(url: second)])
        _ = try await bob.chat.receivePending()
        let copy = try await bob.chat.downloadAttachment(again.localId)
        #expect(copy.count == 1)
        #expect(URL(fileURLWithPath: copy[0]).lastPathComponent == "notes (1).txt")
    }

    @Test func alteredAttachmentIsDiscardedAndReported() async throws {
        let (alice, bob) = try await pair()
        try await alice.startVerifiedChat("bob")
        let file = root.appendingPathComponent("contract.pdf")
        try Bytes.random(300_000).write(to: file)
        let sent = try await alice.chat.sendFiles("bob", [OutgoingFile(url: file)])
        #expect(sent.status == .sent, "notice: \(sent.noticeKey ?? "none")")
        _ = try await bob.chat.receivePending()
        let transferId = try #require(sent.attachment?.transferId)
        server.corruptTransfer(transferId)

        let error = await #expect(throws: NoxError.self) { _ = try await bob.chat.downloadAttachment(sent.localId) }
        #expect(error?.key == "TamperedFileDiscardedLocallyAndDeleted")
        #expect(!server.hasTransfer(transferId), "the transfer is reported and deleted")
        let left = (try? FileManager.default.contentsOfDirectory(atPath: bob.downloads.path)) ?? []
        #expect(left.isEmpty, "nothing reaches the downloads")
    }

    @Test func aRepeatedDeliveryAfterACrashIsNotShownTwice() async throws {
        let (alice, bob) = try await pair()
        try await alice.startVerifiedChat("bob")
        _ = try await alice.chat.sendText("bob", "once")
        server.failNextAck()
        await #expect(throws: (any Error).self) { _ = try await bob.chat.receivePending() }
        #expect(server.pendingCount("bob") == 1)

        #expect(try await bob.chat.receivePending() == 0)
        #expect(server.pendingCount("bob") == 0)
        #expect(bob.chat.store.messages("alice").count == 1)
    }

    @Test func changedKeysHoldMessagesUntilAccepted() async throws {
        let (alice, bob) = try await pair()
        try await alice.startVerifiedChat("bob")
        try await bob.startVerifiedChat("alice")
        _ = try await alice.chat.sendText("bob", "before")
        _ = try await bob.chat.receivePending()

        // Bob replaces his identity (e.g. lost device): his new keys are not the trusted ones.
        bob.chat.store.close()
        let newBob = try await client("bob").signIn()
        try await newBob.account.recoverIdentity(newBob.vault, password: newBob.password, createNew: true)
        newBob.chat.store.close()
        try newBob.openChat()

        let blockedSend = try await alice.chat.sendText("bob", "are you still you?")
        #expect(blockedSend.status == .failed)
        #expect(blockedSend.noticeKey == "ChatIdentityChanged")
        #expect(alice.chat.store.find("bob")?.pendingIdentity != nil)

        // A message from the new identity is held, not shown.
        try await newBob.startVerifiedChat("alice")
        _ = try await newBob.chat.sendText("alice", "new phone")
        _ = try await alice.chat.receivePending()
        let held = try #require(alice.chat.store.messages("bob").last)
        #expect(held.status == .blocked)
        #expect(!held.isVisible)

        let verification = try await alice.chat.verification("bob")
        guard case .pendingIdentity = verification else {
            Issue.record("Expected a pending identity, got \(verification)")
            return
        }
        try await alice.chat.acceptPendingIdentity("bob")
        #expect(alice.chat.store.findMessage(held.localId)?.status == .received)
        #expect(try await alice.chat.retry(blockedSend.localId)?.status == .sent)
    }

    @Test func ownIdentityMismatchAsksAndCanBeRestoredFromTheVault() async throws {
        let alice = try client("alice")
        try await alice.register()
        try await alice.signIn()
        let vaultFingerprint = try AccountService.mismatch(alice.vault.session, alice.vault.vault).vaultFingerprint
        // Someone replaces the published keys on the server.
        server.replacePublishedKeys("alice", x25519: Bytes.random(32), ed25519: Bytes.random(32))

        let asked = Locked<IdentityMismatch?>(nil)
        let cancelled = await #expect(throws: NoxError.self) {
            _ = try await AccountService(api: ApiClient()).signIn(serverUrl: self.server.url, username: "alice",
                                                                  password: alice.password) { mismatch in
                asked.withLock { $0 = mismatch }
                return .cancel
            }
        }
        #expect(cancelled?.key == "SignInCancelledCryptographicIdentityNot")
        let mismatch = try #require(asked.withLock { $0 })
        #expect(mismatch.vaultFingerprint == vaultFingerprint)
        #expect(mismatch.serverFingerprint != mismatch.vaultFingerprint)

        let restored = try await AccountService(api: ApiClient()).signIn(serverUrl: server.url, username: "alice",
                                                                         password: alice.password) { _ in .restoreFromVault }
        #expect(restored.recovery == .restoreFromVault)
        #expect(restored.vault.vault.x25519IdentityPublicKey == alice.vault.vault.x25519IdentityPublicKey)
        restored.vault.close()

        // Now the server publishes the vault identity again: no question at the next sign-in.
        let calm = try await AccountService(api: ApiClient()).signIn(serverUrl: server.url, username: "alice",
                                                                     password: alice.password) { _ in
            Issue.record("no mismatch expected")
            return .cancel
        }
        calm.vault.close()
    }

    @Test func theArchiveSurvivesARestart() async throws {
        let (alice, bob) = try await pair()
        try await alice.startVerifiedChat("bob")
        for i in 0..<3 { _ = try await alice.chat.sendText("bob", "message \(i)") }
        _ = try await bob.chat.receivePending()
        bob.chat.store.close()
        try bob.openChat()
        #expect(bob.chat.store.messages("alice").map(\.text) == ["message 0", "message 1", "message 2"])
    }

    @Test func vaultSavesFromTwoDevicesAreMerged() async throws {
        let alice = try client("alice")
        try await alice.register()
        try await alice.signIn()
        let tablet = try await client("alice").signIn()
        let bob = try client("bob")
        try await bob.register()
        try await bob.signIn()
        try await bob.startVerifiedChat("alice")
        try await tablet.startVerifiedChat("bob")          // the tablet trusts bob and saves
        _ = try await bob.chat.sendText("alice", "to both")
        _ = try await alice.chat.receivePending()           // the phone consumes keys and saves over a newer version
        #expect(alice.chat.store.messages("bob").count == 1)
        // The phone's save met the tablet's newer vault: merged, so the contact trusted on the tablet is here too.
        #expect(alice.vault.vault.findContact("bob") != nil)
        #expect(alice.vault.version == server.vaultVersion("alice"))
        try await tablet.vault.save()
        #expect(tablet.vault.version == server.vaultVersion("alice"))
        #expect(tablet.vault.vault.findContact("bob") != nil)
    }
}
