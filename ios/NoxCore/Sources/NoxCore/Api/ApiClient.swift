import Foundation
import Synchronization

/// A request refused by the server: localized explanation plus HTTP status and the server's own text.
public struct ApiError: Error, Sendable, CustomStringConvertible {
    public let statusCode: Int
    public let key: String
    public let serverMessage: String

    public var description: String { Texts.t(key, statusCode) }
    public var isUnauthorized: Bool { statusCode == 401 }
    /// 409 on a chat bundle: the recipient has no ML-KEM keys (NOX older than 4.0).
    public var isRecipientWithoutChat: Bool {
        statusCode == 409 && serverMessage.range(of: "does not support chat", options: .caseInsensitive) != nil
    }
    /// The server has no chat API (NOX server older than 4.0).
    public var isServerWithoutChat: Bool {
        statusCode == 404 && serverMessage.range(of: "not found", options: .caseInsensitive) == nil
    }
    public var isNotFoundOrGone: Bool { statusCode == 404 || statusCode == 409 }
}

/// HTTP client of the NOX server API: same routes and error texts as the desktop clients. Every call is async,
/// cancellable, and does its I/O and JSON work off the caller's actor (URLSession and nonisolated code).
public final class ApiClient: Sendable {
    private let session: URLSession
    private let state = Mutex<(serverUrl: String?, jwt: String?)>((nil, nil))

    public init(session: URLSession = ApiClient.defaultSession()) {
        self.session = session
    }

    public static func defaultSession() -> URLSession {
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = 60
        configuration.timeoutIntervalForResource = 2 * 60 * 60
        configuration.waitsForConnectivity = false
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.urlCache = nil
        configuration.httpCookieStorage = nil
        return URLSession(configuration: configuration)
    }

    public var urlSession: URLSession { session }
    public var serverUrl: String? { state.withLock { $0.serverUrl } }
    public var jwt: String? { state.withLock { $0.jwt } }

    /// Expiry of the sign-in token (claim "exp"), nil when unknown.
    public var jwtExpiresAt: Date? { Self.readJwtExpiry(jwt) }

    public func configureServer(_ url: String) throws {
        let normalized = try Self.normalizeServerUrl(url)
        state.withLock { $0.serverUrl = normalized }
    }

    public func clearAuthentication() { state.withLock { $0.jwt = nil } }

    /// Used after a silent renewal of the sign-in.
    public func setJwt(_ token: String) { state.withLock { $0.jwt = token } }

    // MARK: Auth

    public func checkHealth(_ serverUrl: String) async throws {
        try configureServer(serverUrl)
        _ = try await send(request("api/health", auth: false), .connectionCheck)
    }

    public func usernameExists(_ username: String) async throws -> Bool {
        let body = JSON.object(JSONObject([("username", .string(username))]))
        let data = try await send(request("api/auth/username-exists", method: "POST", json: body, auth: false),
                                  .usernameLookup, notFoundKey: "ThisServerDoesNotSupportUsername")
        guard let value = try? JSON.parse(data).boolValue else { throw NoxError.localized("TheServerReturnedInvalidData") }
        return value
    }

    public func login(serverUrl: String, username: String, password: String) async throws -> ClientSession {
        try configureServer(serverUrl)
        let response: LoginResponse = try decode(await send(
            request("api/auth/login", method: "POST", json: LoginRequest(username: username, password: password).json,
                    auth: false), .login))
        guard !response.jwt.trimmingCharacters(in: .whitespaces).isEmpty else {
            throw NoxError.localized("TheServerReturnedAnInvalidSign")
        }
        setJwt(response.jwt)
        return ClientSession(serverUrl: self.serverUrl!, username: username, jwt: response.jwt,
                             payloadSalt: response.payloadSalt, encryptedKeyPayload: response.encryptedKeyPayload,
                             x25519PublicKey: response.x25519PublicKey, ed25519PublicKey: response.ed25519PublicKey,
                             vaultVersion: response.vaultVersion)
    }

    public func register(serverUrl: String, _ body: RegisterRequest) async throws {
        try configureServer(serverUrl)
        _ = try await send(request("api/auth/register", method: "POST", json: body.json, auth: false), .registration)
    }

    public func currentUser() async throws -> CurrentUserResponse {
        try decode(await send(request("api/auth/me"), .currentUser))
    }

    public func updateVault(_ body: UpdateVaultRequest) async throws -> VaultSaveResult {
        let (data, response) = try await perform(request("api/auth/vault", method: "PUT", json: body.json))
        if response.statusCode == 409, body.expectedVaultVersion != nil {
            if let object = try? JSON.parse(data).objectValue,
               let conflict = try? VaultConflictResponse(json: object), !conflict.encryptedKeyPayload.isEmpty {
                return VaultSaveResult(saved: false, vaultVersion: conflict.vaultVersion, conflict: conflict)
            }
            throw error(response.statusCode, data, .vaultUpdate)
        }
        try ensureSuccess(response, data, .vaultUpdate)
        var version: Int64?
        if response.statusCode == 200 { version = (try? JSON.parse(data).objectValue)?.int64("vaultVersion") }
        return VaultSaveResult(saved: true, vaultVersion: version, conflict: nil)
    }

    // MARK: Prekeys

    public func preKeyStatus() async throws -> PreKeyStatusResponse {
        try decode(await send(request("api/prekeys/status"), .preKeyStatus))
    }

    public func uploadSignedPreKey(_ body: UploadSignedPreKeyRequest) async throws {
        _ = try await send(request("api/prekeys/signed", method: "POST", json: body.json), .preKeyUpload)
    }

    public func uploadOneTimePreKeys(_ keys: [OneTimePreKeyDto]) async throws {
        let body = JSON.object(JSONObject([("keys", .array(keys.map(\.json)))]))
        _ = try await send(request("api/prekeys/one-time", method: "POST", json: body), .preKeyUpload)
    }

    public func uploadKemOneTimePreKeys(_ keys: [KemPreKeyDto]) async throws {
        let body = JSON.object(JSONObject([("keys", .array(keys.map(\.json)))]))
        _ = try await send(request("api/prekeys/kem/one-time", method: "POST", json: body), .kemPreKeyUpload)
    }

    public func uploadKemLastResortPreKey(_ key: KemPreKeyDto) async throws {
        _ = try await send(request("api/prekeys/kem/last-resort", method: "PUT", json: key.json), .kemPreKeyUpload)
    }

    public func setMlDsaIdentityKey(_ publicKey: Data) async throws {
        let body = JSON.object(JSONObject([("publicKey", .data(publicKey))]))
        _ = try await send(request("api/prekeys/mldsa-identity", method: "PUT", json: body), .preKeyUpload)
    }

    public func resetKemPreKeys(_ body: ResetKemPreKeysRequest) async throws {
        _ = try await send(request("api/prekeys/kem/reset", method: "PUT", json: body.json), .kemPreKeyUpload)
    }

    public func recoverIdentityBundle(_ body: RecoverIdentityBundleRequest) async throws {
        _ = try await send(request("api/prekeys/recover-bundle", method: "PUT", json: body.json), .identityRecovery)
    }

    /// Bundle of a chat recipient: ML-KEM prekey and ML-DSA signatures included.
    public func preKeyBundle(_ username: String) async throws -> PreKeyBundleResponse {
        let name = username.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else { throw NoxError.localized("EnterTheRecipientSUsernameAlt") }
        let segment = name.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed.subtracting(CharacterSet(charactersIn: "/"))) ?? name
        return try decode(await send(request("api/users/\(segment)/prekey-bundle?pq=true&mldsa=true"), .chatBundleRequest))
    }

    // MARK: Chat

    public func sendChatMessage(_ body: SendChatMessageRequest) async throws -> SendChatMessageResponse {
        try decode(await send(request("api/messages", method: "POST", json: body.json), .messageSend))
    }

    public func pendingMessages(limit: Int = 100) async throws -> [PendingChatMessageResponse] {
        try decodeList(await send(request("api/messages/pending?limit=\(limit)"), .messagePending))
    }

    public func acknowledgeMessages(_ ids: [UUID]) async throws {
        guard !ids.isEmpty else { return }
        let body = JSON.object(JSONObject([("messageIds", .array(ids.map(JSON.guid)))]))
        _ = try await send(request("api/messages/ack", method: "POST", json: body), .messageAck)
    }

    // MARK: Transfers

    public func createTransfer(_ body: CreateTransferRequest) async throws -> CreateTransferResponse {
        try decode(await send(request("api/transfers", method: "POST", json: body.json), .transferCreation))
    }

    /// Uploads the file at `file` (already encrypted) as the content of a transfer file. `onProgress` receives the
    /// total bytes sent so far.
    public func uploadTransferFile(transferId: UUID, fileId: UUID, file: URL,
                                   onProgress: @escaping @Sendable (Int64) -> Void) async throws {
        var request = try request("api/transfers/\(Guid.d(transferId))/files/\(Guid.d(fileId))/content", method: "POST")
        request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        request.timeoutInterval = 5 * 60
        let delegate = UploadProgress(onProgress)
        let (data, response): (Data, URLResponse)
        do {
            (data, response) = try await session.upload(for: request, fromFile: file, delegate: delegate)
        } catch {
            throw Self.translate(error)
        }
        try ensureSuccess(response as! HTTPURLResponse, data, .fileUpload)
    }

    public func inbox() async throws -> [TransferSummaryResponse] {
        try decodeList(await send(request("api/transfers/inbox"), .inbox))
    }

    public func transferDetail(_ transferId: UUID) async throws -> TransferDetailResponse {
        try decode(await send(request("api/transfers/\(Guid.d(transferId))"), .transferDetails))
    }

    /// Streams the content of a transfer file into `destination` (created or truncated), without holding it in memory.
    public func downloadTransferFile(transferId: UUID, fileId: UUID, to destination: URL,
                                     onProgress: @escaping @Sendable (Int64) -> Void) async throws {
        var request = try request("api/transfers/\(Guid.d(transferId))/files/\(Guid.d(fileId))/content")
        request.timeoutInterval = 5 * 60
        let delegate = DownloadProgress(onProgress)
        let (temporary, response): (URL, URLResponse)
        do { (temporary, response) = try await session.download(for: request, delegate: delegate) } catch {
            throw Self.translate(error)
        }
        defer { try? FileManager.default.removeItem(at: temporary) }
        let http = response as! HTTPURLResponse
        if !(200..<300).contains(http.statusCode) {
            let data = (try? FileHandle(forReadingFrom: temporary).read(upToCount: 64 * 1024)) ?? Data()
            throw error(http.statusCode, data, .fileDownload)
        }
        try? FileManager.default.removeItem(at: destination)
        try FileManager.default.moveItem(at: temporary, to: destination)
    }

    public func markTransferDownloaded(_ transferId: UUID) async throws {
        _ = try await send(request("api/transfers/\(Guid.d(transferId))/downloaded", method: "POST"), .transferCompletion)
    }

    public func reportTransferTampered(_ transferId: UUID) async throws {
        _ = try await send(request("api/transfers/\(Guid.d(transferId))/tampered", method: "POST"), .tamperingReport)
    }

    // MARK: Plumbing

    enum Operation {
        case usernameLookup, login, registration, connectionCheck, currentUser, preKeyStatus, preKeyUpload
        case kemPreKeyUpload, identityRecovery, vaultUpdate, chatBundleRequest, messageSend, messagePending, messageAck
        case transferCreation, fileUpload, inbox, transferDetails, fileDownload, transferCompletion, tamperingReport

        var isChat: Bool { [.messageSend, .messagePending, .messageAck, .chatBundleRequest, .kemPreKeyUpload].contains(self) }
        var isBundle: Bool { self == .chatBundleRequest || self == .messageSend }
    }

    private func request(_ path: String, method: String = "GET", json: JSON? = nil, auth: Bool = true) throws -> URLRequest {
        guard let base = serverUrl else { throw NoxError.localized("TheServerAddressIsRequired") }
        guard let url = URL(string: base + "/" + path) else { throw NoxError.localized("InvalidServerAddress") }
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if auth {
            guard let token = jwt, !token.isEmpty else { throw NoxError.localized("YouAreNotSignedInSign") }
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        if let json {
            request.httpBody = json.serialized()
            request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        } else if method == "POST" || method == "PUT" {
            request.httpBody = Data()
        }
        return request
    }

    private func perform(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        do {
            let (data, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse else { throw NoxError.localized("TheServerReturnedInvalidData") }
            return (data, http)
        } catch {
            throw Self.translate(error)
        }
    }

    private func send(_ request: URLRequest, _ operation: Operation, notFoundKey: String? = nil) async throws -> Data {
        let (data, response) = try await perform(request)
        if let notFoundKey, response.statusCode == 404 { throw NoxError.localized(notFoundKey) }
        try ensureSuccess(response, data, operation)
        return data
    }

    private func decode<T: JSONReadable>(_ data: Data) throws -> T {
        do {
            guard let object = try JSON.parse(data).objectValue else { throw JSONError("Not an object") }
            return try T(json: object)
        } catch {
            throw NoxError.localized("TheServerReturnedInvalidData")
        }
    }

    private func decodeList<T: JSONReadable>(_ data: Data) throws -> [T] {
        do {
            guard let array = try JSON.parse(data).arrayValue else { throw JSONError("Not an array") }
            return try array.map { item in
                guard let object = item.objectValue else { throw JSONError("Not an object") }
                return try T(json: object)
            }
        } catch {
            throw NoxError.localized("TheServerReturnedInvalidData")
        }
    }

    private func ensureSuccess(_ response: HTTPURLResponse, _ data: Data, _ operation: Operation) throws {
        guard !(200..<300).contains(response.statusCode) else { return }
        throw error(response.statusCode, data, operation)
    }

    private func error(_ code: Int, _ data: Data, _ operation: Operation) -> ApiError {
        let message = String(decoding: data.prefix(16 * 1024), as: UTF8.self)
        func has(_ text: String) -> Bool { message.range(of: text, options: .caseInsensitive) != nil }
        let key: String
        switch code {
        case 400: key = Self.translateBadRequest(message)
        case 401 where operation == .login: key = "IncorrectUsernameOrPasswordAfterFive"
        case 401: key = "YourSessionHasExpiredOrIs"
        case 403: key = "YouDoNotHavePermissionTo"
        case 404 where operation.isChat && !has("not found"): key = "ServerDoesNotSupportChat"
        case 404 where operation.isBundle: key = "RecipientNotFoundOrMissingThe"
        case 404: key = "TheRequestedResourceWasNotFound"
        case 409 where operation == .registration: key = "ThatUsernameIsAlreadyTaken"
        case 409 where operation == .chatBundleRequest && has("does not support chat"): key = "RecipientMustUpdateNoxGeneric"
        case 409 where operation == .messageSend && has("mailbox is full"): key = "RecipientMailboxFull"
        case 409: key = "ThisOperationCannotBeCompletedIn"
        case 413 where operation == .messageSend: key = "ChatMessageTooLarge"
        case 413: key = "TheFileOrRequestExceedsThe"
        case 429 where operation == .usernameLookup: key = "TooManyUsernameChecksTryAgain"
        case 429: key = "TooManyRequestsTryAgainIn"
        case 500...: key = "TheServerEncounteredAnErrorTry"
        default: key = "OperationFailedHTTPStatus"
        }
        return ApiError(statusCode: code, key: key, serverMessage: message)
    }

    static func translateBadRequest(_ message: String) -> String {
        func has(_ text: String) -> Bool { message.range(of: text, options: .caseInsensitive) != nil }
        if has("Username is required") { return "UsernameIsRequiredAlt" }
        if has("Password is required") { return "PasswordIsRequiredAlt" }
        if has("at least 12") { return "ThePasswordMustContainAtLeast" }
        if has("uppercase") { return "ThePasswordMustIncludeAnUppercase" }
        if has("lowercase") { return "ThePasswordMustIncludeALowercase" }
        if has("number") || has("digit") { return "ThePasswordMustIncludeADigit" }
        if has("special") || has("non alphanumeric") { return "ThePasswordMustIncludeASpecial" }
        return "InvalidRequest"
    }

    /// Network failures become `NoxError.network`; cancellation stays cancellation.
    static func translate(_ error: Error) -> Error {
        if error is CancellationError { return error }
        if let urlError = error as? URLError {
            if urlError.code == .cancelled { return CancellationError() }
            return NoxError.network(timeout: urlError.code == .timedOut)
        }
        return error
    }

    /// "https://host[:port]" (or http) without trailing slash, user info, query or fragment.
    public static func normalizeServerUrl(_ url: String) throws -> String {
        var trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines)
        while trimmed.hasSuffix("/") { trimmed.removeLast() }
        guard !trimmed.isEmpty else { throw NoxError.localized("TheServerAddressIsRequired") }
        guard let components = URLComponents(string: trimmed),
              let scheme = components.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = components.host, !host.isEmpty,
              components.user == nil, components.password == nil, components.query == nil, components.fragment == nil
        else { throw NoxError.localized("InvalidServerAddress") }
        return trimmed
    }

    public static func readJwtExpiry(_ token: String?) -> Date? {
        guard let parts = token?.split(separator: ".", omittingEmptySubsequences: false), parts.count >= 2 else { return nil }
        var payload = parts[1].replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while payload.count % 4 != 0 { payload += "=" }
        guard let data = Data(base64Encoded: payload), let exp = (try? JSON.parse(data))?.objectValue?.int64("exp") else {
            return nil
        }
        return Date(timeIntervalSince1970: TimeInterval(exp))
    }
}

/// Progress of a download, as the bytes of the body arrive.
private final class DownloadProgress: NSObject, URLSessionDownloadDelegate, Sendable {
    let onProgress: @Sendable (Int64) -> Void
    init(_ onProgress: @escaping @Sendable (Int64) -> Void) { self.onProgress = onProgress }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64,
                    totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        onProgress(totalBytesWritten)
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {}
}

/// Progress of an upload, as the bytes of the body are sent.
private final class UploadProgress: NSObject, URLSessionTaskDelegate, Sendable {
    let onProgress: @Sendable (Int64) -> Void
    init(_ onProgress: @escaping @Sendable (Int64) -> Void) { self.onProgress = onProgress }

    func urlSession(_ session: URLSession, task: URLSessionTask, didSendBodyData bytesSent: Int64,
                    totalBytesSent: Int64, totalBytesExpectedToSend: Int64) {
        onProgress(totalBytesSent)
    }
}
