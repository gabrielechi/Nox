import CryptoKit
import Foundation
import Network
import Synchronization
@testable import NoxCore

/// One HTTP request received by `LocalHttpServer`.
struct HttpRequest: Sendable {
    var method: String
    var path: String
    var query: [String: String]
    var headers: [String: String] // lowercased names
    var body: Data

    var bearer: String? {
        guard let value = headers["authorization"], value.hasPrefix("Bearer ") else { return nil }
        return String(value.dropFirst("Bearer ".count))
    }
}

struct HttpResponse: Sendable {
    var status: Int
    var contentType: String
    var body: Data

    static func json(_ status: Int, _ text: String) -> HttpResponse {
        HttpResponse(status: status, contentType: "application/json; charset=utf-8", body: Data(text.utf8))
    }

    static func json(_ value: JSON, status: Int = 200) -> HttpResponse {
        HttpResponse(status: status, contentType: "application/json; charset=utf-8", body: value.serialized())
    }

    static func text(_ status: Int, _ text: String) -> HttpResponse {
        HttpResponse(status: status, contentType: "text/plain; charset=utf-8", body: Data(text.utf8))
    }

    static func bytes(_ data: Data) -> HttpResponse {
        HttpResponse(status: 200, contentType: "application/octet-stream", body: data)
    }

    static let ok = json(200, "{}")
}

/// The server side of one WebSocket (RFC 6455): text frames out, text frames in.
final class ServerWebSocket: @unchecked Sendable {
    fileprivate let connection: NWConnection
    fileprivate let queue: DispatchQueue
    var onText: (@Sendable (String) -> Void)?
    var onClose: (@Sendable () -> Void)?

    fileprivate init(connection: NWConnection, queue: DispatchQueue) {
        self.connection = connection
        self.queue = queue
    }

    func send(_ text: String) { sendFrame(opcode: 0x1, payload: Data(text.utf8)) }

    func close() {
        sendFrame(opcode: 0x8, payload: Data([0x03, 0xE8]))
        queue.asyncAfter(deadline: .now() + 0.2) { self.connection.cancel() }
    }

    /// Drops the TCP connection without a close frame (a network failure).
    func drop() { connection.cancel() }

    fileprivate func sendFrame(opcode: UInt8, payload: Data) {
        var frame = Data([0x80 | opcode])
        if payload.count < 126 {
            frame.append(UInt8(payload.count))
        } else if payload.count < 65536 {
            frame.append(126)
            frame.append(UInt8(payload.count >> 8))
            frame.append(UInt8(payload.count & 0xFF))
        } else {
            frame.append(127)
            for shift in stride(from: 56, through: 0, by: -8) { frame.append(UInt8((UInt64(payload.count) >> UInt64(shift)) & 0xFF)) }
        }
        frame.append(payload)
        connection.send(content: frame, completion: .contentProcessed { _ in })
    }

    /// Reads complete client frames (always masked) from `buffer`; false when the socket must close.
    fileprivate func consume(_ buffer: inout Data) -> Bool {
        while buffer.count >= 2 {
            let bytes = [UInt8](buffer.prefix(14))
            let opcode = bytes[0] & 0x0F
            let masked = bytes[1] & 0x80 != 0
            var length = UInt64(bytes[1] & 0x7F)
            var offset = 2
            if length == 126 {
                guard bytes.count >= 4 else { return true }
                length = UInt64(bytes[2]) << 8 | UInt64(bytes[3])
                offset = 4
            } else if length == 127 {
                guard bytes.count >= 10 else { return true }
                length = bytes[2..<10].reduce(0) { $0 << 8 | UInt64($1) }
                offset = 10
            }
            let maskLength = masked ? 4 : 0
            guard buffer.count >= offset + maskLength + Int(length) else { return true }
            let start = buffer.startIndex
            let mask = [UInt8](buffer[(start + offset)..<(start + offset + maskLength)])
            var payload = [UInt8](buffer[(start + offset + maskLength)..<(start + offset + maskLength + Int(length))])
            if masked { for i in payload.indices { payload[i] ^= mask[i % 4] } }
            buffer.removeFirst(offset + maskLength + Int(length))
            switch opcode {
            case 0x1, 0x0: onText?(String(decoding: payload, as: UTF8.self))
            case 0x8:
                sendFrame(opcode: 0x8, payload: Data(payload.prefix(2)))
                onClose?()
                return false
            case 0x9: sendFrame(opcode: 0xA, payload: Data(payload))
            default: break
            }
        }
        return true
    }
}

/// A small HTTP/1.1 server on 127.0.0.1 (Network.framework) for the tests: real sockets, so the client is exercised
/// exactly as with the NOX server (upload of files, downloads, WebSocket upgrade), without anything installed.
final class LocalHttpServer: @unchecked Sendable {
    typealias Handler = @Sendable (HttpRequest) -> HttpResponse
    typealias SocketHandler = @Sendable (HttpRequest, ServerWebSocket) -> Void

    private let listener: NWListener
    private let queue = DispatchQueue(label: "nox.tests.http")
    private let handler: Handler
    private let socketHandler: SocketHandler?
    private let connections = Mutex<[ObjectIdentifier: NWConnection]>([:])
    private(set) var port: UInt16 = 0

    var url: String { "http://127.0.0.1:\(port)" }

    init(handler: @escaping Handler, webSocket: SocketHandler? = nil) async throws {
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
        parameters.allowLocalEndpointReuse = true
        listener = try NWListener(using: parameters)
        self.handler = handler
        socketHandler = webSocket
        listener.newConnectionHandler = { [weak self] connection in self?.accept(connection) }
        let queue = self.queue
        let listener = self.listener
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
            let resumed = Mutex(false)
            listener.stateUpdateHandler = { state in
                let finish: (Result<Void, any Error>) -> Void = { result in
                    if resumed.withLock({ done in defer { done = true }; return done }) { return }
                    continuation.resume(with: result)
                }
                switch state {
                case .ready: finish(.success(()))
                case .failed(let error): finish(.failure(error))
                case .cancelled: finish(.failure(CancellationError()))
                default: break
                }
            }
            listener.start(queue: queue)
        }
        port = listener.port?.rawValue ?? 0
    }

    func stop() {
        listener.cancel()
        for connection in connections.withLock({ Array($0.values) }) { connection.cancel() }
    }

    private func accept(_ connection: NWConnection) {
        let id = ObjectIdentifier(connection)
        connections.withLock { $0[id] = connection }
        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed, .cancelled: _ = self?.connections.withLock { $0.removeValue(forKey: id) }
            default: break
            }
        }
        connection.start(queue: queue)
        receive(connection, buffer: Data(), socket: nil)
    }

    private func receive(_ connection: NWConnection, buffer: Data, socket: ServerWebSocket?) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 1 << 20) { [weak self] data, _, complete, error in
            guard let self else { return }
            var buffer = buffer
            if let data { buffer.append(data) }
            if let socket {
                if !socket.consume(&buffer) || complete || error != nil {
                    socket.onClose?()
                    connection.cancel()
                    return
                }
                self.receive(connection, buffer: buffer, socket: socket)
                return
            }
            while let request = Self.parse(&buffer) {
                if request.headers["upgrade"]?.lowercased() == "websocket", let socketHandler = self.socketHandler {
                    let accept = Self.webSocketAccept(request.headers["sec-websocket-key"] ?? "")
                    let head = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                        "Sec-WebSocket-Accept: \(accept)\r\n\r\n"
                    connection.send(content: Data(head.utf8), completion: .contentProcessed { _ in })
                    let socket = ServerWebSocket(connection: connection, queue: self.queue)
                    socketHandler(request, socket)
                    _ = socket.consume(&buffer)
                    self.receive(connection, buffer: buffer, socket: socket)
                    return
                }
                let response = self.handler(request)
                connection.send(content: Self.serialize(response), completion: .contentProcessed { _ in })
            }
            if complete || error != nil {
                connection.cancel()
                return
            }
            self.receive(connection, buffer: buffer, socket: nil)
        }
    }

    /// Takes one complete request from `buffer` (Content-Length or chunked body), or nil when more bytes are needed.
    static func parse(_ buffer: inout Data) -> HttpRequest? {
        guard let headEnd = buffer.firstRange(of: Data("\r\n\r\n".utf8)) else { return nil }
        let head = String(decoding: buffer[buffer.startIndex..<headEnd.lowerBound], as: UTF8.self)
        var lines = head.components(separatedBy: "\r\n")
        let requestLine = lines.removeFirst().split(separator: " ")
        guard requestLine.count >= 2 else { return nil }
        var headers: [String: String] = [:]
        for line in lines {
            guard let colon = line.firstIndex(of: ":") else { continue }
            headers[line[..<colon].lowercased()] = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
        }
        var bodyStart = headEnd.upperBound
        var body = Data()
        if headers["transfer-encoding"]?.lowercased().contains("chunked") == true {
            var cursor = bodyStart
            while true {
                guard let lineEnd = buffer[cursor...].firstRange(of: Data("\r\n".utf8)) else { return nil }
                let sizeText = String(decoding: buffer[cursor..<lineEnd.lowerBound], as: UTF8.self)
                guard let size = Int(sizeText.split(separator: ";").first ?? "", radix: 16) else { return nil }
                let dataStart = lineEnd.upperBound
                guard buffer.endIndex >= dataStart + size + 2 else { return nil }
                if size == 0 {
                    // Trailer section ends with an empty line.
                    guard let end = buffer[dataStart...].firstRange(of: Data("\r\n".utf8)) else { return nil }
                    bodyStart = end.upperBound
                    break
                }
                body.append(buffer[dataStart..<(dataStart + size)])
                cursor = dataStart + size + 2
            }
        } else {
            let length = Int(headers["content-length"] ?? "0") ?? 0
            guard buffer.endIndex >= bodyStart + length else { return nil }
            body = Data(buffer[bodyStart..<(bodyStart + length)])
            bodyStart += length
        }
        buffer = Data(buffer[bodyStart...])

        let target = String(requestLine[1])
        let components = URLComponents(string: "http://localhost" + target)
        var query: [String: String] = [:]
        for item in components?.queryItems ?? [] { query[item.name] = item.value ?? "" }
        return HttpRequest(method: String(requestLine[0]), path: components?.path ?? target, query: query,
                           headers: headers, body: body)
    }

    static func serialize(_ response: HttpResponse) -> Data {
        let reason = HTTPURLResponse.localizedString(forStatusCode: response.status).capitalized
        var head = "HTTP/1.1 \(response.status) \(reason)\r\n"
        head += "Content-Type: \(response.contentType)\r\nContent-Length: \(response.body.count)\r\n"
        head += "Connection: keep-alive\r\n\r\n"
        return Data(head.utf8) + response.body
    }

    static func webSocketAccept(_ key: String) -> String {
        let digest = Insecure.SHA1.hash(data: Data((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").utf8))
        return Data(digest).base64EncodedString()
    }
}
