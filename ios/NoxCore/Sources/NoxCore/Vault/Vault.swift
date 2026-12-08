import Foundation

// The decrypted vault (UserKeyPayload of the desktop clients). Reference types, as on Android: the vault is one
// mutable object shared by the chat, the prekey refresh and the screens, and every change goes through
// `VaultSession.edit`, which serializes access. Hence `@unchecked Sendable`: the lock of the session is the guard.

@usableFromInline let epoch = Date(timeIntervalSince1970: 0)

/// X25519 signed prekey kept in the vault.
public final class SignedPreKeyState: @unchecked Sendable {
    public var keyId: Int
    public var publicKey: Data
    public var privateKey: Data
    public var signature: Data
    public var createdAtUtc: Date
    public var retiredAtUtc: Date?

    public init(keyId: Int = 0, publicKey: Data = Data(), privateKey: Data = Data(), signature: Data = Data(),
                createdAtUtc: Date = epoch, retiredAtUtc: Date? = nil) {
        self.keyId = keyId; self.publicKey = publicKey; self.privateKey = privateKey; self.signature = signature
        self.createdAtUtc = createdAtUtc; self.retiredAtUtc = retiredAtUtc
    }

    convenience init(json o: JSONObject) throws {
        self.init(keyId: o.int("keyId", default: 0), publicKey: try o.data("publicKey", default: Data()),
                  privateKey: try o.data("privateKey", default: Data()), signature: try o.data("signature", default: Data()),
                  createdAtUtc: o.date("createdAtUtc") ?? epoch, retiredAtUtc: o.date("retiredAtUtc"))
    }

    var json: JSON {
        .object(JSONObject([("keyId", .int(keyId)), ("publicKey", .data(publicKey)), ("privateKey", .data(privateKey)),
                            ("signature", .data(signature)), ("createdAtUtc", .date(createdAtUtc)),
                            ("retiredAtUtc", .optional(retiredAtUtc.map(JSON.date)))]))
    }
}

/// X25519 one-time prekey kept in the vault.
public final class OneTimePreKeyState: @unchecked Sendable {
    public var keyId: Int
    public var publicKey: Data
    public var privateKey: Data
    public var isUploaded: Bool
    public var isUsed: Bool
    public var createdAtUtc: Date
    public var retiredAtUtc: Date?

    public init(keyId: Int = 0, publicKey: Data = Data(), privateKey: Data = Data(), isUploaded: Bool = false,
                isUsed: Bool = false, createdAtUtc: Date = epoch, retiredAtUtc: Date? = nil) {
        self.keyId = keyId; self.publicKey = publicKey; self.privateKey = privateKey; self.isUploaded = isUploaded
        self.isUsed = isUsed; self.createdAtUtc = createdAtUtc; self.retiredAtUtc = retiredAtUtc
    }

    convenience init(json o: JSONObject) throws {
        self.init(keyId: o.int("keyId", default: 0), publicKey: try o.data("publicKey", default: Data()),
                  privateKey: try o.data("privateKey", default: Data()), isUploaded: o.bool("isUploaded"),
                  isUsed: o.bool("isUsed"), createdAtUtc: o.date("createdAtUtc") ?? epoch,
                  retiredAtUtc: o.date("retiredAtUtc"))
    }

    var json: JSON {
        .object(JSONObject([("keyId", .int(keyId)), ("publicKey", .data(publicKey)), ("privateKey", .data(privateKey)),
                            ("isUploaded", .bool(isUploaded)), ("isUsed", .bool(isUsed)),
                            ("createdAtUtc", .date(createdAtUtc)),
                            ("retiredAtUtc", .optional(retiredAtUtc.map(JSON.date)))]))
    }
}

/// ML-KEM-768 prekey kept in the vault: only the 64-byte seed. The public key and the signatures are rebuilt from it
/// when needed, so the vault stays small.
public final class KemPreKeyState: @unchecked Sendable {
    public var keyId: Int
    public var privateKey: Data
    public var createdAtUtc: Date
    public var retiredAtUtc: Date?

    public init(keyId: Int = 0, privateKey: Data = Data(), createdAtUtc: Date = epoch, retiredAtUtc: Date? = nil) {
        self.keyId = keyId; self.privateKey = privateKey; self.createdAtUtc = createdAtUtc; self.retiredAtUtc = retiredAtUtc
    }

    convenience init(json o: JSONObject) throws {
        self.init(keyId: o.int("keyId", default: 0), privateKey: try o.data("privateKey", default: Data()),
                  createdAtUtc: o.date("createdAtUtc") ?? epoch, retiredAtUtc: o.date("retiredAtUtc"))
    }

    var json: JSON {
        .object(JSONObject([("keyId", .int(keyId)), ("privateKey", .data(privateKey)),
                            ("createdAtUtc", .date(createdAtUtc)),
                            ("retiredAtUtc", .optional(retiredAtUtc.map(JSON.date)))]))
    }
}

/// Someone whose fingerprint was compared. `mlDsaIdentityPublicKey` is nil for a contact trusted by NOX 4.x: it is
/// not trusted any more until its new fingerprint (V2) is compared.
public final class TrustedContact: @unchecked Sendable {
    public var username: String
    public var x25519IdentityPublicKey: Data
    public var ed25519IdentityPublicKey: Data
    public var mlDsaIdentityPublicKey: Data?
    public var fingerprint: String
    public var trustedAtUtc: Date

    public init(username: String = "", x25519IdentityPublicKey: Data = Data(), ed25519IdentityPublicKey: Data = Data(),
                mlDsaIdentityPublicKey: Data? = nil, fingerprint: String = "", trustedAtUtc: Date = epoch) {
        self.username = username; self.x25519IdentityPublicKey = x25519IdentityPublicKey
        self.ed25519IdentityPublicKey = ed25519IdentityPublicKey; self.mlDsaIdentityPublicKey = mlDsaIdentityPublicKey
        self.fingerprint = fingerprint; self.trustedAtUtc = trustedAtUtc
    }

    convenience init(json o: JSONObject) throws {
        self.init(username: o.string("username", default: ""),
                  x25519IdentityPublicKey: try o.data("x25519IdentityPublicKey", default: Data()),
                  ed25519IdentityPublicKey: try o.data("ed25519IdentityPublicKey", default: Data()),
                  mlDsaIdentityPublicKey: try o.data("mlDsaIdentityPublicKey"),
                  fingerprint: o.string("fingerprint", default: ""), trustedAtUtc: o.date("trustedAtUtc") ?? epoch)
    }

    var json: JSON {
        .object(JSONObject([("username", .string(username)), ("x25519IdentityPublicKey", .data(x25519IdentityPublicKey)),
                            ("ed25519IdentityPublicKey", .data(ed25519IdentityPublicKey)),
                            ("mlDsaIdentityPublicKey", .optional(mlDsaIdentityPublicKey.map(JSON.data))),
                            ("fingerprint", .string(fingerprint)), ("trustedAtUtc", .date(trustedAtUtc))]))
    }
}

/// The decrypted vault of an account: identity keys, prekeys and trusted contacts. Members written by a newer client
/// that this one does not know are kept in `extra` and written back unchanged.
public final class UserKeyPayload: @unchecked Sendable {
    public var version = 1
    public var x25519IdentityPublicKey = Data()
    public var x25519IdentityPrivateKey = Data()
    public var ed25519IdentityPublicKey = Data()
    public var ed25519IdentityPrivateKey = Data()
    public var signedPreKey: SignedPreKeyState?
    public var previousSignedPreKeys: [SignedPreKeyState] = []
    public var nextSignedPreKeyId = 1
    public var oneTimePreKeys: [OneTimePreKeyState] = []
    public var nextOneTimePreKeyId = 1
    public var trustedContacts: [TrustedContact] = []
    public var kemOneTimePreKeys: [KemPreKeyState] = []
    public var kemLastResortPreKey: KemPreKeyState?
    public var previousKemLastResortPreKeys: [KemPreKeyState] = []
    public var nextKemPreKeyId = 1
    var extra = JSONObject()

    public init() {}

    static let knownFields: Set<String> = [
        "version", "x25519IdentityPublicKey", "x25519IdentityPrivateKey", "ed25519IdentityPublicKey",
        "ed25519IdentityPrivateKey", "signedPreKey", "previousSignedPreKeys", "nextSignedPreKeyId", "oneTimePreKeys",
        "nextOneTimePreKeyId", "trustedContacts", "kemOneTimePreKeys", "kemLastResortPreKey",
        "previousKemLastResortPreKeys", "nextKemPreKeyId",
    ]

    public func findContact(_ username: String) -> TrustedContact? {
        let name = username.trimmingCharacters(in: .whitespaces)
        return trustedContacts.first { $0.username.caseInsensitiveCompare(name) == .orderedSame }
    }

    /// Overwrites every field with the ones of `other` (the vault of another device with another identity).
    public func copy(from other: UserKeyPayload) {
        version = other.version
        x25519IdentityPublicKey = other.x25519IdentityPublicKey
        x25519IdentityPrivateKey = other.x25519IdentityPrivateKey
        ed25519IdentityPublicKey = other.ed25519IdentityPublicKey
        ed25519IdentityPrivateKey = other.ed25519IdentityPrivateKey
        signedPreKey = other.signedPreKey
        previousSignedPreKeys = other.previousSignedPreKeys
        nextSignedPreKeyId = other.nextSignedPreKeyId
        oneTimePreKeys = other.oneTimePreKeys
        nextOneTimePreKeyId = other.nextOneTimePreKeyId
        trustedContacts = other.trustedContacts
        kemOneTimePreKeys = other.kemOneTimePreKeys
        kemLastResortPreKey = other.kemLastResortPreKey
        previousKemLastResortPreKeys = other.previousKemLastResortPreKeys
        nextKemPreKeyId = other.nextKemPreKeyId
        extra = other.extra
    }

    /// Erases the private keys held in memory (sign-out). Best effort: `Data` is a value type.
    public func wipe() {
        Bytes.wipe(&x25519IdentityPrivateKey)
        Bytes.wipe(&ed25519IdentityPrivateKey)
        signedPreKey.map { Bytes.wipe(&$0.privateKey) }
        kemLastResortPreKey.map { Bytes.wipe(&$0.privateKey) }
        for key in previousSignedPreKeys { Bytes.wipe(&key.privateKey) }
        for key in oneTimePreKeys { Bytes.wipe(&key.privateKey) }
        for key in kemOneTimePreKeys { Bytes.wipe(&key.privateKey) }
        for key in previousKemLastResortPreKeys { Bytes.wipe(&key.privateKey) }
    }

    public convenience init(json o: JSONObject) throws {
        self.init()
        version = o.int("version", default: 1)
        x25519IdentityPublicKey = try o.data("x25519IdentityPublicKey", default: Data())
        x25519IdentityPrivateKey = try o.data("x25519IdentityPrivateKey", default: Data())
        ed25519IdentityPublicKey = try o.data("ed25519IdentityPublicKey", default: Data())
        ed25519IdentityPrivateKey = try o.data("ed25519IdentityPrivateKey", default: Data())
        signedPreKey = try o.object("signedPreKey").map(SignedPreKeyState.init(json:))
        previousSignedPreKeys = try o.array("previousSignedPreKeys").compactMap(\.objectValue).map(SignedPreKeyState.init(json:))
        nextSignedPreKeyId = o.int("nextSignedPreKeyId", default: 1)
        oneTimePreKeys = try o.array("oneTimePreKeys").compactMap(\.objectValue).map(OneTimePreKeyState.init(json:))
        nextOneTimePreKeyId = o.int("nextOneTimePreKeyId", default: 1)
        trustedContacts = try o.array("trustedContacts").compactMap(\.objectValue).map(TrustedContact.init(json:))
        kemOneTimePreKeys = try o.array("kemOneTimePreKeys").compactMap(\.objectValue).map(KemPreKeyState.init(json:))
        kemLastResortPreKey = try o.object("kemLastResortPreKey").map(KemPreKeyState.init(json:))
        previousKemLastResortPreKeys = try o.array("previousKemLastResortPreKeys").compactMap(\.objectValue)
            .map(KemPreKeyState.init(json:))
        nextKemPreKeyId = o.int("nextKemPreKeyId", default: 1)
        for (key, value) in o.members where !Self.knownFields.contains(key) { extra[key] = value }
    }

    public var json: JSON {
        var o = JSONObject([
            ("version", .int(version)),
            ("x25519IdentityPublicKey", .data(x25519IdentityPublicKey)),
            ("x25519IdentityPrivateKey", .data(x25519IdentityPrivateKey)),
            ("ed25519IdentityPublicKey", .data(ed25519IdentityPublicKey)),
            ("ed25519IdentityPrivateKey", .data(ed25519IdentityPrivateKey)),
            ("signedPreKey", signedPreKey?.json ?? .null),
            ("previousSignedPreKeys", .array(previousSignedPreKeys.map(\.json))),
            ("nextSignedPreKeyId", .int(nextSignedPreKeyId)),
            ("oneTimePreKeys", .array(oneTimePreKeys.map(\.json))),
            ("nextOneTimePreKeyId", .int(nextOneTimePreKeyId)),
            ("trustedContacts", .array(trustedContacts.map(\.json))),
            ("kemOneTimePreKeys", .array(kemOneTimePreKeys.map(\.json))),
            ("kemLastResortPreKey", kemLastResortPreKey?.json ?? .null),
            ("previousKemLastResortPreKeys", .array(previousKemLastResortPreKeys.map(\.json))),
            ("nextKemPreKeyId", .int(nextKemPreKeyId)),
        ])
        for (key, value) in extra.members where o[key] == nil { o[key] = value }
        return .object(o)
    }
}

/// Encryption of the vault: AES-256-GCM with the Argon2id key of the password, JSON inside (camelCase).
public enum VaultCodec {
    public static func deriveKey(password: String, salt: Data) throws -> Data {
        try Argon2id.deriveKey(password: password, salt: salt)
    }

    public static func decrypt(payloadKey: Data, encrypted: Data) throws -> UserKeyPayload {
        let plaintext: Data
        do { plaintext = try AesGcm.decrypt(encrypted, key: payloadKey) } catch {
            throw NoxError.localized("CryptographicVerificationFailed")
        }
        return try parse(plaintext)
    }

    public static func encrypt(payloadKey: Data, payload: UserKeyPayload) throws -> Data {
        try AesGcm.encrypt(serialize(payload), key: payloadKey)
    }

    public static func parse(_ json: Data) throws -> UserKeyPayload {
        do {
            guard let object = try JSON.parse(json).objectValue else { throw JSONError("Not an object") }
            return try UserKeyPayload(json: object)
        } catch {
            throw NoxError.localized("TheEncryptedVaultContentIsInvalid")
        }
    }

    public static func serialize(_ payload: UserKeyPayload) -> Data { payload.json.serialized() }
}
