import Foundation
import Testing
@testable import NoxCore

/// Waits for the first value of `stream` that passes `test`, at most `timeout`.
func first<T: Sendable>(_ stream: AsyncStream<T>, within timeout: Duration = .seconds(10),
                        where test: @escaping @Sendable (T) -> Bool = { _ in true }) async -> T? {
    await withTimeout(timeout) {
        for await value in stream where test(value) { return value }
        return nil
    }
}

/// Polls `condition` every 50 ms until it holds, at most `timeout`.
func eventually(within timeout: Duration = .seconds(10), _ condition: @escaping @Sendable () -> Bool) async -> Bool {
    let deadline = ContinuousClock.now + timeout
    while ContinuousClock.now < deadline {
        if condition() { return true }
        try? await Task.sleep(for: .milliseconds(50))
    }
    return condition()
}

/// The hand-written SignalR client against a hub that speaks the JSON protocol as ASP.NET Core does.
@Suite struct RealtimeClientTests {
    @Test func negotiatesHandshakesAndDeliversSignals() async throws {
        let messageId = UUID()
        let log = Locked<[String]>([])
        let server = try await LocalHttpServer(
            handler: { request in
                guard request.path.hasSuffix("/negotiate") else { return .text(404, "") }
                log.withLock { $0.append("negotiate:" + (request.headers["authorization"] ?? "")) }
                return .json(200, #"{"negotiateVersion":1,"connectionId":"c1","connectionToken":"token-1","availableTransports":[{"transport":"WebSockets","transferFormats":["Text","Binary"]}]}"#)
            },
            webSocket: { request, socket in
                log.withLock { $0.append("ws:\(request.path):\(request.query["id"] ?? ""):\(request.query["access_token"] ?? "")") }
                socket.onText = { text in
                    log.withLock { $0.append("text:" + text) }
                    if text.hasPrefix("{\"protocol\"") {
                        socket.send("{}\u{1E}")
                        // Two messages in one frame, as SignalR may batch them.
                        socket.send("{\"type\":6}\u{1E}{\"type\":1,\"target\":\"MessageReceived\",\"arguments\":[{\"messageId\":\"\(Guid.d(messageId))\"}]}\u{1E}")
                    }
                }
            })
        defer { server.stop() }

        let api = ApiClient()
        try api.configureServer(server.url)
        api.setJwt("jwt-1")
        let client = RealtimeClient(api: api)
        let signals = client.signals.events()
        let connected = client.connected.values()
        client.start()

        #expect(await first(connected, where: { $0 }) == true)
        #expect(await first(signals) == .messageReceived(messageId))
        #expect(log.withLock { $0.prefix(2) } == ["negotiate:Bearer jwt-1", "ws:/hubs/notifications:token-1:jwt-1"])
        #expect(log.withLock { $0.dropFirst(2).first } == "text:{\"protocol\":\"json\",\"version\":1}\u{1E}")
        client.stop()
        #expect(client.connected.value == false)
    }

    @Test func reconnectsAfterTheServerDropsTheSocket() async throws {
        let sockets = Locked<[ServerWebSocket]>([])
        let server = try await LocalHttpServer(
            handler: { _ in .json(200, #"{"connectionId":"c1"}"#) },
            webSocket: { _, socket in
                sockets.withLock { $0.append(socket) }
                socket.onText = { text in if text.hasPrefix("{\"protocol\"") { socket.send("{}\u{1E}") } }
            })
        defer { server.stop() }
        let api = ApiClient()
        try api.configureServer(server.url)
        api.setJwt("jwt")
        let client = RealtimeClient(api: api)
        defer { client.stop() }
        let states = client.connected.values()
        client.start()
        #expect(await first(states, where: { $0 }) == true)
        sockets.withLock { $0.first }?.drop()
        #expect(await first(states, where: { !$0 }) == false)
        // First retry after half a second.
        #expect(await first(states, where: { $0 }) == true)
        #expect(sockets.withLock { $0.count } == 2)
    }

    @Test func hubMessages() throws {
        let client = RealtimeClient(api: ApiClient())
        #expect(client.handle("{\"type\":7,\"error\":\"bye\"}") == false)
        #expect(client.handle("{\"type\":6}"))
        #expect(client.handle("not json"))
        #expect(throws: (any Error).self) {
            _ = try RealtimeClient.connectionToken(fromNegotiate: Data(#"{"availableTransports":[{"transport":"LongPolling"}],"connectionId":"x"}"#.utf8))
        }
        #expect(try RealtimeClient.connectionToken(fromNegotiate: Data(#"{"connectionId":"only-id"}"#.utf8)) == "only-id")
        #expect(RealtimeClient.socketUrl(hub: "https://nox.example.org/base/hubs/notifications", connectionToken: "a+b/c",
                                         token: "x.y.z")?.absoluteString
                == "wss://nox.example.org/base/hubs/notifications?id=a%2Bb%2Fc&access_token=x.y.z")
        #expect(RealtimeClient.socketUrl(hub: "http://127.0.0.1:5080/hubs/notifications", connectionToken: "t", token: "j")?
            .absoluteString == "ws://127.0.0.1:5080/hubs/notifications?id=t&access_token=j")
    }
}

/// The whole session: real-time delivery, polling, silent renewal of the sign-in.
@Suite(.serialized) final class ChatSessionTests {
    let server: FakeNoxServer
    let root: URL
    var clients: [TestClient] = []
    var sessions: [ChatSession] = []

    init() async throws {
        server = try await FakeNoxServer.start()
        root = try temporaryDirectory()
    }

    deinit {
        sessions.forEach { $0.close() }
        clients.forEach { $0.close() }
        server.stop()
        try? FileManager.default.removeItem(at: root)
    }

    func registered(_ name: String) async throws -> TestClient {
        let client = try TestClient(name, serverUrl: server.url, root: root)
        clients.append(client)
        try await client.register()
        try await client.signIn()
        return client
    }

    func session(for client: TestClient) throws -> ChatSession {
        client.chat.store.close()
        let session = try ChatSession.start(
            api: client.api, vault: client.vault, password: client.password, archiveDirectory: client.directory,
            storage: DirectoryAttachmentStorage(directory: client.downloads,
                                                workDirectory: client.directory.appendingPathComponent("work")))
        sessions.append(session)
        return session
    }

    @Test func messagesArriveThroughTheNotificationHub() async throws {
        let alice = try await registered("alice")
        let bob = try await registered("bob")
        let bobSession = try session(for: bob)
        #expect(await first(bobSession.realtimeConnected.values(), where: { $0 }) == true)

        let revisions = bobSession.store.revision.values()
        try await alice.startVerifiedChat("bob")
        _ = try await alice.chat.sendText("bob", "live")
        // No polling within 10 s (it runs every 30 s): the signal of the hub brings the message.
        _ = await first(revisions, where: { _ in bobSession.store.messages("alice").count == 1 })
        #expect(bobSession.store.messages("alice").map(\.text) == ["live"])
        // The confirmation follows the save of archive and vault.
        let fake = server
        #expect(await eventually { fake.pendingCount("bob") == 0 })
    }

    @Test func anExpiredTokenIsRenewedSilently() async throws {
        let alice = try await registered("alice")
        let bob = try await registered("bob")
        let bobSession = try session(for: bob)
        _ = await first(bobSession.realtimeConnected.values(), where: { $0 })
        let events = bobSession.events.events()
        let oldToken = bob.api.jwt

        // The server forgets every token (a restart with a new signing key); Alice signs in again by hand.
        server.revokeTokens()
        _ = try await alice.api.login(serverUrl: server.url, username: "alice", password: alice.password)
        let revisions = bobSession.store.revision.values()
        try await alice.startVerifiedChat("bob")
        _ = try await alice.chat.sendText("bob", "after restart")
        // The signal of the hub makes Bob's session fetch the message: 401, silent sign-in, second attempt.
        let renewed = await first(events, where: { if case .signInRenewed = $0 { true } else { false } })
        #expect(renewed != nil)
        _ = await first(revisions, where: { _ in bobSession.store.messages("alice").count == 1 })
        #expect(bob.api.jwt != oldToken)
        #expect(bob.vault.session.jwt == bob.api.jwt)
        #expect(bobSession.store.messages("alice").map(\.text) == ["after restart"])
    }

    @Test func closingStopsEverything() async throws {
        let bob = try await registered("bob")
        let bobSession = try session(for: bob)
        _ = await first(bobSession.realtimeConnected.values(), where: { $0 })
        bobSession.close()
        #expect(bobSession.isClosed)
        #expect(bobSession.realtimeConnected.value == false)
        #expect(await bobSession.receive() == 0)
        try await Task.sleep(for: .seconds(1))
        #expect(server.openSockets == 0)
    }
}
