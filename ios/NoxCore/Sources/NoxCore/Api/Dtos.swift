import Foundation

// Requests and responses of the NOX server (Shared/DTO), with the camelCase names of ASP.NET Core.
// Response fields all have defaults: a field missing in an older server becomes its default instead of an error.
// Requests write every member, nulls included, as Android does.

/// A value read from or written to the server as JSON.
public protocol JSONReadable { init(json: JSONObject) throws }
public protocol JSONWritable { var json: JSON { get } }

private func opt(_ value: Data?) -> JSON { value.map(JSON.data) ?? .null }
private func opt(_ value: Int?) -> JSON { value.map(JSON.int) ?? .null }
private func opt(_ value: Int64?) -> JSON { value.map(JSON.int64) ?? .null }

public struct LoginRequest: JSONWritable {
    public var username: String
    public var password: String
    public var json: JSON { .object(JSONObject([("username", .string(username)), ("password", .string(password))])) }
}

public struct LoginResponse: JSONReadable {
    public var jwt: String
    public var payloadSalt: Data
    public var encryptedKeyPayload: Data
    public var x25519PublicKey: Data
    public var ed25519PublicKey: Data
    public var vaultVersion: Int64?

    public init(json o: JSONObject) throws {
        jwt = o.string("jwt", default: "")
        payloadSalt = try o.data("payloadSalt", default: Data())
        encryptedKeyPayload = try o.data("encryptedKeyPayload", default: Data())
        x25519PublicKey = try o.data("x25519PublicKey", default: Data())
        ed25519PublicKey = try o.data("ed25519PublicKey", default: Data())
        vaultVersion = o.int64("vaultVersion")
    }
}

public struct CurrentUserResponse: JSONReadable, Sendable {
    public var username: String
    public var payloadSalt: Data
    public var encryptedKeyPayload: Data
    public var x25519PublicKey: Data
    public var ed25519PublicKey: Data
    public var vaultVersion: Int64?

    public init(json o: JSONObject) throws {
        username = o.string("username", default: "")
        payloadSalt = try o.data("payloadSalt", default: Data())
        encryptedKeyPayload = try o.data("encryptedKeyPayload", default: Data())
        x25519PublicKey = try o.data("x25519PublicKey", default: Data())
        ed25519PublicKey = try o.data("ed25519PublicKey", default: Data())
        vaultVersion = o.int64("vaultVersion")
    }
}

public struct RegisterRequest: JSONWritable, Sendable {
    public var username: String
    public var password: String
    public var payloadSalt: Data
    public var encryptedKeyPayload: Data
    public var x25519PublicKey: Data
    public var ed25519PublicKey: Data
    public var mlDsaPublicKey: Data?

    public init(username: String, password: String, payloadSalt: Data, encryptedKeyPayload: Data,
                x25519PublicKey: Data, ed25519PublicKey: Data, mlDsaPublicKey: Data?) {
        self.username = username
        self.password = password
        self.payloadSalt = payloadSalt
        self.encryptedKeyPayload = encryptedKeyPayload
        self.x25519PublicKey = x25519PublicKey
        self.ed25519PublicKey = ed25519PublicKey
        self.mlDsaPublicKey = mlDsaPublicKey
    }

    public var json: JSON {
        .object(JSONObject([
            ("username", .string(username)), ("password", .string(password)), ("payloadSalt", .data(payloadSalt)),
            ("encryptedKeyPayload", .data(encryptedKeyPayload)), ("x25519PublicKey", .data(x25519PublicKey)),
            ("ed25519PublicKey", .data(ed25519PublicKey)), ("mlDsaPublicKey", opt(mlDsaPublicKey)),
        ]))
    }
}

public struct UpdateVaultRequest: JSONWritable, Sendable {
    public var encryptedKeyPayload: Data
    public var expectedVaultVersion: Int64?
    public var json: JSON {
        .object(JSONObject([("encryptedKeyPayload", .data(encryptedKeyPayload)),
                            ("expectedVaultVersion", opt(expectedVaultVersion))]))
    }
}

public struct VaultConflictResponse: JSONReadable, Sendable {
    public var vaultVersion: Int64
    public var encryptedKeyPayload: Data
    public init(json o: JSONObject) throws {
        vaultVersion = o.int64("vaultVersion") ?? 0
        encryptedKeyPayload = try o.data("encryptedKeyPayload", default: Data())
    }
}

/// Outcome of a vault save: `saved` false means another device saved first, see `conflict`.
public struct VaultSaveResult: Sendable {
    public var saved: Bool
    public var vaultVersion: Int64?
    public var conflict: VaultConflictResponse?
}

// MARK: Prekeys

public struct OneTimePreKeyDto: JSONReadable, JSONWritable, Sendable {
    public var keyId: Int
    public var publicKey: Data
    public init(keyId: Int, publicKey: Data) { self.keyId = keyId; self.publicKey = publicKey }
    public init(json o: JSONObject) throws {
        keyId = o.int("keyId", default: 0)
        publicKey = try o.data("publicKey", default: Data())
    }
    public var json: JSON { .object(JSONObject([("keyId", .int(keyId)), ("publicKey", .data(publicKey))])) }
}

public struct KemPreKeyDto: JSONReadable, JSONWritable, Sendable {
    public var keyId: Int
    public var publicKey: Data
    public var signature: Data
    public var mlDsaSignature: Data?
    public init(keyId: Int, publicKey: Data, signature: Data, mlDsaSignature: Data?) {
        self.keyId = keyId; self.publicKey = publicKey; self.signature = signature; self.mlDsaSignature = mlDsaSignature
    }
    public init(json o: JSONObject) throws {
        keyId = o.int("keyId", default: 0)
        publicKey = try o.data("publicKey", default: Data())
        signature = try o.data("signature", default: Data())
        mlDsaSignature = try o.data("mlDsaSignature")
    }
    public var json: JSON {
        .object(JSONObject([("keyId", .int(keyId)), ("publicKey", .data(publicKey)), ("signature", .data(signature)),
                            ("mlDsaSignature", opt(mlDsaSignature))]))
    }
}

public struct UploadSignedPreKeyRequest: JSONWritable, Sendable {
    public var keyId: Int
    public var publicKey: Data
    public var signature: Data
    public var mlDsaSignature: Data?
    public var json: JSON {
        .object(JSONObject([("keyId", .int(keyId)), ("publicKey", .data(publicKey)), ("signature", .data(signature)),
                            ("mlDsaSignature", opt(mlDsaSignature))]))
    }
}

public struct ResetKemPreKeysRequest: JSONWritable, Sendable {
    public var lastResort: KemPreKeyDto
    public var oneTimeKeys: [KemPreKeyDto]
    public var json: JSON {
        .object(JSONObject([("lastResort", lastResort.json), ("oneTimeKeys", .array(oneTimeKeys.map(\.json)))]))
    }
}

public struct RecoverIdentityBundleRequest: JSONWritable, Sendable {
    public var password: String
    public var encryptedKeyPayload: Data
    public var x25519IdentityPublicKey: Data
    public var ed25519IdentityPublicKey: Data
    public var signedPreKeyId: Int
    public var signedPreKeyPublicKey: Data
    public var signedPreKeySignature: Data
    public var oneTimePreKeys: [OneTimePreKeyDto]
    public var kemLastResortPreKey: KemPreKeyDto?
    public var kemOneTimePreKeys: [KemPreKeyDto]?
    public var mlDsaIdentityPublicKey: Data?
    public var signedPreKeyMlDsaSignature: Data?
    public var json: JSON {
        .object(JSONObject([
            ("password", .string(password)), ("encryptedKeyPayload", .data(encryptedKeyPayload)),
            ("x25519IdentityPublicKey", .data(x25519IdentityPublicKey)),
            ("ed25519IdentityPublicKey", .data(ed25519IdentityPublicKey)),
            ("signedPreKeyId", .int(signedPreKeyId)), ("signedPreKeyPublicKey", .data(signedPreKeyPublicKey)),
            ("signedPreKeySignature", .data(signedPreKeySignature)),
            ("oneTimePreKeys", .array(oneTimePreKeys.map(\.json))),
            ("kemLastResortPreKey", kemLastResortPreKey?.json ?? .null),
            ("kemOneTimePreKeys", kemOneTimePreKeys.map { .array($0.map(\.json)) } ?? .null),
            ("mlDsaIdentityPublicKey", opt(mlDsaIdentityPublicKey)),
            ("signedPreKeyMlDsaSignature", opt(signedPreKeyMlDsaSignature)),
        ]))
    }
}

public struct PreKeyStatusResponse: JSONReadable, Sendable {
    public var hasSignedPreKey: Bool
    public var signedPreKeyId: Int?
    public var signedPreKeyCreatedAtUtc: Date?
    public var signedPreKeyExpiresAtUtc: Date?
    public var availableOneTimePreKeys: Int
    public var availableOneTimePreKeyDetails: [OneTimePreKeyDto]
    public var availableKemOneTimePreKeys: Int?
    public var availableKemOneTimePreKeyIds: [Int]?
    public var hasLastResortKemPreKey: Bool?
    public var lastResortKemPreKeyId: Int?
    public var supportsMlDsa: Bool?
    public var mlDsaIdentityPublicKey: Data?
    public var signedPreKeyHasMlDsaSignature: Bool?
    public var kemPreKeysWithoutMlDsaSignature: Int?

    public init(json o: JSONObject) throws {
        hasSignedPreKey = o.bool("hasSignedPreKey")
        signedPreKeyId = o.int("signedPreKeyId")
        signedPreKeyCreatedAtUtc = o.date("signedPreKeyCreatedAtUtc")
        signedPreKeyExpiresAtUtc = o.date("signedPreKeyExpiresAtUtc")
        availableOneTimePreKeys = o.int("availableOneTimePreKeys", default: 0)
        availableOneTimePreKeyDetails = try o.array("availableOneTimePreKeyDetails").compactMap(\.objectValue)
            .map(OneTimePreKeyDto.init(json:))
        availableKemOneTimePreKeys = o.int("availableKemOneTimePreKeys")
        availableKemOneTimePreKeyIds = o["availableKemOneTimePreKeyIds"]?.arrayValue?.compactMap(\.intValue)
        hasLastResortKemPreKey = o[ "hasLastResortKemPreKey"]?.boolValue
        lastResortKemPreKeyId = o.int("lastResortKemPreKeyId")
        supportsMlDsa = o["supportsMlDsa"]?.boolValue
        mlDsaIdentityPublicKey = try o.data("mlDsaIdentityPublicKey")
        signedPreKeyHasMlDsaSignature = o["signedPreKeyHasMlDsaSignature"]?.boolValue
        kemPreKeysWithoutMlDsaSignature = o.int("kemPreKeysWithoutMlDsaSignature")
    }
}

public struct PreKeyBundleResponse: JSONReadable, Sendable {
    public var userId: UUID
    public var username: String
    public var x25519IdentityPublicKey: Data
    public var ed25519IdentityPublicKey: Data
    public var signedPreKeyId: Int
    public var signedPreKeyPublicKey: Data
    public var signedPreKeySignature: Data
    public var oneTimePreKeyId: Int?
    public var oneTimePreKeyPublicKey: Data?
    public var kemPreKeyId: Int?
    public var kemPreKeyPublicKey: Data?
    public var kemPreKeySignature: Data?
    public var kemPreKeyIsLastResort: Bool?
    public var mlDsaIdentityPublicKey: Data?
    public var signedPreKeyMlDsaSignature: Data?
    public var kemPreKeyMlDsaSignature: Data?

    public init(json o: JSONObject) throws {
        userId = o.uuid("userId") ?? Guid.empty
        username = o.string("username", default: "")
        x25519IdentityPublicKey = try o.data("x25519IdentityPublicKey", default: Data())
        ed25519IdentityPublicKey = try o.data("ed25519IdentityPublicKey", default: Data())
        signedPreKeyId = o.int("signedPreKeyId", default: 0)
        signedPreKeyPublicKey = try o.data("signedPreKeyPublicKey", default: Data())
        signedPreKeySignature = try o.data("signedPreKeySignature", default: Data())
        oneTimePreKeyId = o.int("oneTimePreKeyId")
        oneTimePreKeyPublicKey = try o.data("oneTimePreKeyPublicKey")
        kemPreKeyId = o.int("kemPreKeyId")
        kemPreKeyPublicKey = try o.data("kemPreKeyPublicKey")
        kemPreKeySignature = try o.data("kemPreKeySignature")
        kemPreKeyIsLastResort = o["kemPreKeyIsLastResort"]?.boolValue
        mlDsaIdentityPublicKey = try o.data("mlDsaIdentityPublicKey")
        signedPreKeyMlDsaSignature = try o.data("signedPreKeyMlDsaSignature")
        kemPreKeyMlDsaSignature = try o.data("kemPreKeyMlDsaSignature")
    }
}

// MARK: Chat

public struct SendChatMessageRequest: JSONWritable, Sendable {
    public var recipientUsername: String
    public var header: Data
    public var ciphertext: Data
    public var json: JSON {
        .object(JSONObject([("recipientUsername", .string(recipientUsername)), ("header", .data(header)),
                            ("ciphertext", .data(ciphertext))]))
    }
}

public struct SendChatMessageResponse: JSONReadable, Sendable {
    public var messageId: UUID
    public var createdAtUtc: Date
    public init(json o: JSONObject) throws {
        messageId = o.uuid("messageId") ?? Guid.empty
        createdAtUtc = o.date("createdAtUtc") ?? Date(timeIntervalSince1970: 0)
    }
}

public struct PendingChatMessageResponse: JSONReadable, Sendable {
    public var messageId: UUID
    public var senderUsername: String
    public var header: Data
    public var ciphertext: Data
    public var createdAtUtc: Date
    public init(json o: JSONObject) throws {
        messageId = o.uuid("messageId") ?? Guid.empty
        senderUsername = o.string("senderUsername", default: "")
        header = try o.data("header", default: Data())
        ciphertext = try o.data("ciphertext", default: Data())
        createdAtUtc = o.date("createdAtUtc") ?? Date(timeIntervalSince1970: 0)
    }
}

// MARK: Transfers

public struct CreateTransferFileRequest: JSONWritable, Sendable {
    public var fileIndex: Int
    public var fileHeader: Data
    public var ciphertextLength: Int64
    public var json: JSON {
        .object(JSONObject([("fileIndex", .int(fileIndex)), ("fileHeader", .data(fileHeader)),
                            ("ciphertextLength", .int64(ciphertextLength))]))
    }
}

public struct CreateTransferRequest: JSONWritable, Sendable {
    public var recipientUsername: String
    public var x3dhHeader: Data
    public var files: [CreateTransferFileRequest]
    public var isChatAttachment: Bool
    public var json: JSON {
        .object(JSONObject([("recipientUsername", .string(recipientUsername)), ("x3dhHeader", .data(x3dhHeader)),
                            ("files", .array(files.map(\.json))), ("isChatAttachment", .bool(isChatAttachment))]))
    }
}

public struct CreateTransferFileResponse: JSONReadable, Sendable {
    public var fileId: UUID
    public var fileIndex: Int
    public var uploadPath: String
    public init(json o: JSONObject) throws {
        fileId = o.uuid("fileId") ?? Guid.empty
        fileIndex = o.int("fileIndex", default: 0)
        uploadPath = o.string("uploadPath", default: "")
    }
}

public struct CreateTransferResponse: JSONReadable, Sendable {
    public var transferId: UUID
    public var expiresAtUtc: Date
    public var files: [CreateTransferFileResponse]
    public init(json o: JSONObject) throws {
        transferId = o.uuid("transferId") ?? Guid.empty
        expiresAtUtc = o.date("expiresAtUtc") ?? Date(timeIntervalSince1970: 0)
        files = try o.array("files").compactMap(\.objectValue).map(CreateTransferFileResponse.init(json:))
    }
}

public struct TransferSummaryResponse: JSONReadable, Sendable {
    public var transferId: UUID
    public var senderUsername: String
    public var createdAtUtc: Date
    public var expiresAtUtc: Date
    public var fileCount: Int
    public init(json o: JSONObject) throws {
        transferId = o.uuid("transferId") ?? Guid.empty
        senderUsername = o.string("senderUsername", default: "")
        createdAtUtc = o.date("createdAtUtc") ?? Date(timeIntervalSince1970: 0)
        expiresAtUtc = o.date("expiresAtUtc") ?? Date(timeIntervalSince1970: 0)
        fileCount = o.int("fileCount", default: 0)
    }
}

public struct TransferFileResponse: JSONReadable, Sendable {
    public var fileId: UUID
    public var fileIndex: Int
    public var fileHeader: Data
    public var ciphertextLength: Int64
    public var isUploaded: Bool
    public var downloadPath: String
    public init(json o: JSONObject) throws {
        fileId = o.uuid("fileId") ?? Guid.empty
        fileIndex = o.int("fileIndex", default: 0)
        fileHeader = try o.data("fileHeader", default: Data())
        ciphertextLength = o.int64("ciphertextLength") ?? 0
        isUploaded = o.bool("isUploaded")
        downloadPath = o.string("downloadPath", default: "")
    }
}

public struct TransferDetailResponse: JSONReadable, Sendable {
    public var transferId: UUID
    public var senderUsername: String
    public var senderX25519PublicKey: Data
    public var senderEd25519PublicKey: Data
    public var x3dhHeader: Data
    public var createdAtUtc: Date
    public var expiresAtUtc: Date
    public var files: [TransferFileResponse]
    public init(json o: JSONObject) throws {
        transferId = o.uuid("transferId") ?? Guid.empty
        senderUsername = o.string("senderUsername", default: "")
        senderX25519PublicKey = try o.data("senderX25519PublicKey", default: Data())
        senderEd25519PublicKey = try o.data("senderEd25519PublicKey", default: Data())
        x3dhHeader = try o.data("x3dhHeader", default: Data())
        createdAtUtc = o.date("createdAtUtc") ?? Date(timeIntervalSince1970: 0)
        expiresAtUtc = o.date("expiresAtUtc") ?? Date(timeIntervalSince1970: 0)
        files = try o.array("files").compactMap(\.objectValue).map(TransferFileResponse.init(json:))
    }
}
