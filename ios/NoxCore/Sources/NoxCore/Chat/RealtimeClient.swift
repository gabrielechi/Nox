import Foundation
import Synchronization

/// A signal of the server. Signals never carry content: the data is fetched through the normal API.
public enum RealtimeSignal: Sendable, Equatable {
    case messageReceived(UUID?)
    case transferReceived(UUID?)
    case preKeysLow(x25519Available: Int, kemAvailable: Int)
}

/// Real-time signals of the server on the SignalR hub `/hubs/notifications`: new chat message, new incoming files,
/// prekeys running low. A small client of the SignalR JSON protocol over a WebSocket (negotiate, handshake,
/// invocations, pings): the hub only sends, so nothing else is needed. Reconnects by itself after 0, 2, 5, 10 and then
/// every 30 seconds, reading the sign-in token again at every attempt.
///
/// SignalR framing: every message is a JSON text followed by the record separator 0x1E. One WebSocket frame can hold
/// several messages, or a part of one, so frames are joined in a buffer and split at the separator.
public final class RealtimeClient: Sendable {
    public static let hubPath = "hubs/notifications"
    static let separator: Character = "\u{1E}"
    static let handshake = "{\"protocol\":\"json\",\"version\":1}\u{1E}"
    static let ping = "{\"type\":6}\u{1E}"
    static let invocation = 1
    static let close = 7
    static let connectTimeout: Duration = .seconds(20)
    static let pingInterval: Duration = .seconds(15)
    static let serverTimeout: Duration = .seconds(35)
    static let delaysSeconds: [Int] = [0, 2, 5, 10, 30]

    private let api: ApiClient
    private let session: URLSession
    private let loop = Mutex<Task<Void, Never>?>(nil)
    private let socket = Mutex<URLSessionWebSocketTask?>(nil)

    public let connected = Broadcast(false)
    public let signals = EventStream<RealtimeSignal>()

    public init(api: ApiClient, session: URLSession? = nil) {
        self.api = api
        self.session = session ?? api.urlSession
    }

    /// Starts connecting in the background; returns at once.
    public func start() {
        loop.withLock { loop in
            if let loop, !loop.isCancelled { return }
            loop = Task.detached { [weak self] in await self?.run() }
        }
    }

    /// Drops the connection: the loop connects again at once (with a renewed token).
    public func restart() {
        socket.withLock { $0 }?.cancel(with: .normalClosure, reason: Data("restart".utf8))
    }

    public func stop() {
        loop.withLock { loop in
            loop?.cancel()
            loop = nil
        }
        socket.withLock { socket in
            socket?.cancel(with: .normalClosure, reason: nil)
            socket = nil
        }
        connected.send(false)
    }

    private func run() async {
        var attempt = 0
        while !Task.isCancelled {
            let wasConnected = (try? await connectOnce()) ?? false
            connected.send(false)
            socket.withLock { socket in
                socket?.cancel(with: .goingAway, reason: nil)
                socket = nil
            }
            if wasConnected { attempt = 0 }
            let wait = Self.delaysSeconds[min(attempt, Self.delaysSeconds.count - 1)]
            attempt += 1
            do {
                try await Task.sleep(for: wait == 0 ? .milliseconds(500) : .seconds(wait))
            } catch {
                return
            }
        }
    }

    /// One connection, until it closes. Returns true when the handshake succeeded.
    private func connectOnce() async throws -> Bool {
        guard let server = api.serverUrl, let token = api.jwt, !token.isEmpty else { return false }
        let hub = server + "/" + Self.hubPath
        let connectionToken = try await negotiate(hub: hub, token: token)
        guard let url = Self.socketUrl(hub: hub, connectionToken: connectionToken, token: token) else { return false }

        let task = session.webSocketTask(with: url)
        socket.withLock { $0 = task }
        if Task.isCancelled { return false }
        task.resume()
        // `send` completes once the socket is open: it is the "opened" event of OkHttp.
        let opened = await withTimeout(Self.connectTimeout) { () -> Bool? in
            do {
                try await task.send(.string(Self.handshake))
                return true
            } catch {
                return false
            }
        }
        guard opened == true else { return false }

        let state = ConnectionState()
        return await withTaskGroup(of: Void.self) { group in
            // Reader: joins the frames and handles every complete message.
            group.addTask { [weak self] in
                var buffer = ""
                while !Task.isCancelled {
                    let message: URLSessionWebSocketTask.Message
                    do { message = try await task.receive() } catch { return }
                    state.received()
                    switch message {
                    case .string(let text): buffer += text
                    case .data(let data): buffer += String(decoding: data, as: UTF8.self)
                    @unknown default: continue
                    }
                    while let end = buffer.firstIndex(of: Self.separator) {
                        let text = String(buffer[..<end])
                        buffer.removeSubrange(...end)
                        if !state.handshakeDone {
                            // The handshake answer is `{}` or `{"error":"…"}`.
                            if (try? JSON.parse(text))?.objectValue?.string("error") != nil { return }
                            state.completeHandshake()
                            self?.connected.send(true)
                            continue
                        }
                        guard let self, self.handle(text) else { return }
                    }
                }
            }
            // Keep-alive: the server closes a client silent for 30 s, so a ping every 15 s; a server silent for 35 s
            // is gone (it pings every 15 s too).
            group.addTask {
                while !Task.isCancelled {
                    do { try await Task.sleep(for: Self.pingInterval) } catch { return }
                    if state.silence >= Self.serverTimeout { return }
                    do { try await task.send(.string(Self.ping)) } catch { return }
                }
            }
            await group.next()
            group.cancelAll()
            // A pending `receive` or `send` ends only when the socket does.
            task.cancel(with: .normalClosure, reason: nil)
            await group.waitForAll()
            return state.handshakeDone
        }
    }

    /// Handles one message of the hub; false when the server closes the connection.
    func handle(_ message: String) -> Bool {
        guard let json = (try? JSON.parse(message))?.objectValue else { return true }
        switch json.int("type") {
        case Self.invocation:
            let argument = json.array("arguments").first?.objectValue
            switch json.string("target") {
            case "MessageReceived": signals.emit(.messageReceived(argument?.uuid("messageId")))
            case "TransferReceived": signals.emit(.transferReceived(argument?.uuid("transferId")))
            case "PreKeysLow":
                signals.emit(.preKeysLow(x25519Available: argument?.int("x25519Available") ?? 0,
                                         kemAvailable: argument?.int("kemAvailable") ?? 0))
            default: break
            }
        case Self.close:
            return false
        default: break
        }
        return true
    }

    private func negotiate(hub: String, token: String) async throws -> String {
        guard var components = URLComponents(string: hub + "/negotiate") else { throw URLError(.badURL) }
        components.queryItems = [URLQueryItem(name: "negotiateVersion", value: "1")]
        guard let url = components.url else { throw URLError(.badURL) }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = Data()
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
            throw URLError(.badServerResponse)
        }
        return try Self.connectionToken(fromNegotiate: data)
    }

    static func connectionToken(fromNegotiate data: Data) throws -> String {
        guard let json = (try? JSON.parse(data))?.objectValue, json.string("error") == nil else {
            throw URLError(.badServerResponse)
        }
        let transports = json.array("availableTransports").compactMap { $0.objectValue?.string("transport") }
        if !transports.isEmpty && !transports.contains("WebSockets") { throw URLError(.unsupportedURL) }
        guard let id = json.string("connectionToken") ?? json.string("connectionId") else {
            throw URLError(.badServerResponse)
        }
        return id
    }

    /// `http(s)://host/hubs/notifications` becomes `ws(s)://host/hubs/notifications?id=…&access_token=…`.
    static func socketUrl(hub: String, connectionToken: String, token: String) -> URL? {
        guard var components = URLComponents(string: hub) else { return nil }
        switch components.scheme?.lowercased() {
        case "https": components.scheme = "wss"
        case "http": components.scheme = "ws"
        default: return nil
        }
        components.queryItems = [URLQueryItem(name: "id", value: connectionToken),
                                 URLQueryItem(name: "access_token", value: token)]
        // URLComponents leaves '+' and '/' as they are in a query; a JWT is base64url, but the token of the
        // connection may not be: encode both strictly.
        components.percentEncodedQuery = components.queryItems?
            .map { "\($0.name)=\(Self.encodeQueryValue($0.value ?? ""))" }
            .joined(separator: "&")
        return components.url
    }

    private static func encodeQueryValue(_ value: String) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
    }
}

/// What the reader and the keep-alive of one connection share.
private final class ConnectionState: Sendable {
    private struct State {
        var lastReceived = ContinuousClock.now
        var handshakeDone = false
    }

    private let state = Mutex(State())

    func received() { state.withLock { $0.lastReceived = .now } }
    func completeHandshake() { state.withLock { $0.handshakeDone = true } }
    var handshakeDone: Bool { state.withLock { $0.handshakeDone } }
    var silence: Duration { state.withLock { ContinuousClock.now - $0.lastReceived } }
}
