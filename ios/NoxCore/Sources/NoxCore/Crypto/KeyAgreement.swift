import Foundation

/// Kind of an ML-KEM prekey; the numeric value is part of the signed message and of the JSON header.
public enum KemPreKeyKind: Int, Sendable, CaseIterable {
    case oneTime = 1
    case lastResort = 2

    public var name: String { self == .oneTime ? "OneTime" : "LastResort" }

    /// Written as a number, like a .NET enum without a string converter; a name is accepted when reading.
    public static func from(_ json: JSON?) -> KemPreKeyKind? {
        if let code = json?.intValue { return KemPreKeyKind(rawValue: code) }
        if let name = json?.stringValue {
            return allCases.first { $0.name.caseInsensitiveCompare(name) == .orderedSame }
        }
        return nil
    }
}

/// Header of a chat message or file transfer (PQXDH). It travels in clear next to the ciphertext and its exact bytes
/// are authenticated as associated data. Version 2 (NOX 4.x): classical identity of the sender. Version 3 (NOX 5.0):
/// also the ML-DSA-65 identity key of the sender.
public struct PqxdhHeader: Sendable, Equatable {
    public var version: Int
    public var messageId: UUID
    public var senderUsername: String
    public var senderX25519IdentityPublicKey: Data
    public var senderEd25519IdentityPublicKey: Data
    public var senderEphemeralPublicKey: Data
    public var recipientSignedPreKeyId: Int
    public var recipientOneTimePreKeyId: Int?
    public var recipientKemPreKeyId: Int
    public var recipientKemPreKeyKind: KemPreKeyKind
    public var kemCiphertext: Data
    public var senderMlDsaIdentityPublicKey: Data?

    /// Compact JSON in declaration order, `recipientOneTimePreKeyId` written as null when absent,
    /// `senderMlDsaIdentityPublicKey` omitted when absent: the same bytes as Android.
    public func serialize() -> Data {
        var object = JSONObject()
        object["version"] = .int(version)
        object["messageId"] = .guid(messageId)
        object["senderUsername"] = .string(senderUsername)
        object["senderX25519IdentityPublicKey"] = .data(senderX25519IdentityPublicKey)
        object["senderEd25519IdentityPublicKey"] = .data(senderEd25519IdentityPublicKey)
        object["senderEphemeralPublicKey"] = .data(senderEphemeralPublicKey)
        object["recipientSignedPreKeyId"] = .int(recipientSignedPreKeyId)
        object["recipientOneTimePreKeyId"] = .optional(recipientOneTimePreKeyId.map(JSON.int))
        object["recipientKemPreKeyId"] = .int(recipientKemPreKeyId)
        object["recipientKemPreKeyKind"] = .int(recipientKemPreKeyKind.rawValue)
        object["kemCiphertext"] = .data(kemCiphertext)
        if let senderMlDsaIdentityPublicKey { object["senderMlDsaIdentityPublicKey"] = .data(senderMlDsaIdentityPublicKey) }
        return JSON.object(object).serialized()
    }

    static func decode(_ data: Data) throws -> PqxdhHeader {
        guard let o = try JSON.parse(data).objectValue,
              let version = o.int("version"),
              let messageId = o.uuid("messageId"),
              let sender = o.string("senderUsername"),
              let x = try o.data("senderX25519IdentityPublicKey"),
              let ed = try o.data("senderEd25519IdentityPublicKey"),
              let eph = try o.data("senderEphemeralPublicKey"),
              let spk = o.int("recipientSignedPreKeyId"),
              let kemId = o.int("recipientKemPreKeyId"),
              let kind = KemPreKeyKind.from(o["recipientKemPreKeyKind"]),
              let ct = try o.data("kemCiphertext") else { throw JSONError("Invalid PQXDH header.") }
        return PqxdhHeader(version: version, messageId: messageId, senderUsername: sender,
                           senderX25519IdentityPublicKey: x, senderEd25519IdentityPublicKey: ed,
                           senderEphemeralPublicKey: eph, recipientSignedPreKeyId: spk,
                           recipientOneTimePreKeyId: o.int("recipientOneTimePreKeyId"),
                           recipientKemPreKeyId: kemId, recipientKemPreKeyKind: kind, kemCiphertext: ct,
                           senderMlDsaIdentityPublicKey: try o.data("senderMlDsaIdentityPublicKey"))
    }
}

/// Header of the NOX 3.x file transfers (X3DH, version 1): still read, never written.
public struct X3dhHeader: Sendable {
    public var version: Int
    public var transferContextId: UUID
    public var senderUsername: String
    public var senderX25519IdentityPublicKey: Data
    public var senderEd25519IdentityPublicKey: Data
    public var senderEphemeralPublicKey: Data
    public var recipientSignedPreKeyId: Int
    public var recipientOneTimePreKeyId: Int?
}

/// Keys of the recipient for one PQXDH exchange, from its prekey bundle.
public struct PqxdhBundle: Sendable {
    public var recipientUsername: String
    public var x25519IdentityPublicKey: Data
    public var ed25519IdentityPublicKey: Data
    public var signedPreKeyId: Int
    public var signedPreKeyPublicKey: Data
    public var signedPreKeySignature: Data
    public var oneTimePreKeyId: Int?
    public var oneTimePreKeyPublicKey: Data?
    public var kemPreKeyId: Int
    public var kemPreKeyPublicKey: Data
    public var kemPreKeySignature: Data
    public var kemPreKeyKind: KemPreKeyKind
    public var mlDsaIdentityPublicKey: Data?
    public var signedPreKeyMlDsaSignature: Data?
    public var kemPreKeyMlDsaSignature: Data?

    public init(recipientUsername: String, x25519IdentityPublicKey: Data, ed25519IdentityPublicKey: Data,
                signedPreKeyId: Int, signedPreKeyPublicKey: Data, signedPreKeySignature: Data,
                oneTimePreKeyId: Int?, oneTimePreKeyPublicKey: Data?, kemPreKeyId: Int, kemPreKeyPublicKey: Data,
                kemPreKeySignature: Data, kemPreKeyKind: KemPreKeyKind, mlDsaIdentityPublicKey: Data? = nil,
                signedPreKeyMlDsaSignature: Data? = nil, kemPreKeyMlDsaSignature: Data? = nil) {
        self.recipientUsername = recipientUsername
        self.x25519IdentityPublicKey = x25519IdentityPublicKey
        self.ed25519IdentityPublicKey = ed25519IdentityPublicKey
        self.signedPreKeyId = signedPreKeyId
        self.signedPreKeyPublicKey = signedPreKeyPublicKey
        self.signedPreKeySignature = signedPreKeySignature
        self.oneTimePreKeyId = oneTimePreKeyId
        self.oneTimePreKeyPublicKey = oneTimePreKeyPublicKey
        self.kemPreKeyId = kemPreKeyId
        self.kemPreKeyPublicKey = kemPreKeyPublicKey
        self.kemPreKeySignature = kemPreKeySignature
        self.kemPreKeyKind = kemPreKeyKind
        self.mlDsaIdentityPublicKey = mlDsaIdentityPublicKey
        self.signedPreKeyMlDsaSignature = signedPreKeyMlDsaSignature
        self.kemPreKeyMlDsaSignature = kemPreKeyMlDsaSignature
    }
}

/// The identity of the local user as needed to start an exchange.
public struct SenderIdentity: Sendable {
    public var username: String
    public var x25519PrivateKey: Data
    public var x25519PublicKey: Data
    public var ed25519PublicKey: Data
    public var mlDsaPublicKey: Data?

    public init(username: String, x25519PrivateKey: Data, x25519PublicKey: Data, ed25519PublicKey: Data,
                mlDsaPublicKey: Data?) {
        self.username = username
        self.x25519PrivateKey = x25519PrivateKey
        self.x25519PublicKey = x25519PublicKey
        self.ed25519PublicKey = ed25519PublicKey
        self.mlDsaPublicKey = mlDsaPublicKey
    }
}

/// Private keys of the recipient selected by the header of an incoming exchange.
public struct RecipientKeys: Sendable {
    public var username: String
    public var x25519IdentityPrivateKey: Data
    public var x25519IdentityPublicKey: Data
    public var ed25519IdentityPublicKey: Data
    public var mlDsaIdentityPublicKey: Data?
    public var signedPreKeyPrivateKey: Data
    public var oneTimePreKeyPrivateKey: Data?
    public var kemPreKeyPrivateKey: Data?

    public init(username: String, x25519IdentityPrivateKey: Data, x25519IdentityPublicKey: Data,
                ed25519IdentityPublicKey: Data, mlDsaIdentityPublicKey: Data?, signedPreKeyPrivateKey: Data,
                oneTimePreKeyPrivateKey: Data?, kemPreKeyPrivateKey: Data?) {
        self.username = username
        self.x25519IdentityPrivateKey = x25519IdentityPrivateKey
        self.x25519IdentityPublicKey = x25519IdentityPublicKey
        self.ed25519IdentityPublicKey = ed25519IdentityPublicKey
        self.mlDsaIdentityPublicKey = mlDsaIdentityPublicKey
        self.signedPreKeyPrivateKey = signedPreKeyPrivateKey
        self.oneTimePreKeyPrivateKey = oneTimePreKeyPrivateKey
        self.kemPreKeyPrivateKey = kemPreKeyPrivateKey
    }
}

/// Root key SK (32 bytes) and the header that lets the recipient compute it.
public struct SenderSecret: Sendable {
    public let rootKey: Data
    public let header: PqxdhHeader
    public let serializedHeader: Data
}

public struct SealedMessage: Sendable {
    public let header: PqxdhHeader
    public let serializedHeader: Data
    public let ciphertext: Data
}

/// PQXDH as in NOX 4.x/5.x: the four X3DH Diffie-Hellman values plus an ML-KEM-768 shared secret, through HKDF.
/// ```
/// SK = HKDF(DH1 ‖ DH2 ‖ DH3 [‖ DH4] ‖ SS, "NOX-PQXDH-ROOT-V1-WITH-OPK" | "NOX-PQXDH-ROOT-V1-WITHOUT-OPK")
/// MK = HKDF(SK, "NOX-CHAT-MESSAGE-KEY-V1")
/// AD2 = "NOX-CHAT-V1" ‖ IK_A(X) ‖ IK_A(Ed) ‖ IK_B(X) ‖ IK_B(Ed) ‖ header
/// AD3 = "NOX-CHAT-V3" ‖ IK_A(X) ‖ IK_A(Ed) ‖ IK_A(ML-DSA) ‖ IK_B(X) ‖ IK_B(Ed) ‖ IK_B(ML-DSA) ‖ header
/// ```
public enum Pqxdh {
    public static let headerVersion = 2
    public static let mlDsaHeaderVersion = 3

    static let spkSignatureContext = "NOX-X3DH-SPK-SIGNATURE-V1"
    static let kemSignatureContext = "NOX-PQXDH-KEM-SIGNATURE-V1"
    static let rootWithOpk = "NOX-PQXDH-ROOT-V1-WITH-OPK"
    static let rootWithoutOpk = "NOX-PQXDH-ROOT-V1-WITHOUT-OPK"
    static let messageKeyInfo = "NOX-CHAT-MESSAGE-KEY-V1"
    static let adContextV2 = "NOX-CHAT-V1"
    static let adContextV3 = "NOX-CHAT-V3"

    public static func isSupportedVersion(_ version: Int) -> Bool {
        version == headerVersion || version == mlDsaHeaderVersion
    }

    /// "NOX-X3DH-SPK-SIGNATURE-V1" ‖ int32LE(id) ‖ public key.
    public static func signedPreKeyMessage(keyId: Int, publicKey: Data) throws -> Data {
        try require(keyId >= 0, "Signed prekey id must be non-negative.")
        try require(publicKey.count == 32, "Signed prekey public key must be 32 bytes.")
        return Bytes.concat(Data(spkSignatureContext.utf8), Bytes.int32LE(keyId), publicKey)
    }

    /// "NOX-PQXDH-KEM-SIGNATURE-V1" ‖ kind (1 byte) ‖ int32LE(id) ‖ public key.
    public static func kemPreKeyMessage(kind: KemPreKeyKind, keyId: Int, publicKey: Data) throws -> Data {
        try require(keyId >= 0, "ML-KEM prekey id must be non-negative.")
        try require(publicKey.count == MlKem768.publicKeyLength, "ML-KEM public key must be 1184 bytes.")
        return Bytes.concat(Data(kemSignatureContext.utf8), Data([UInt8(kind.rawValue)]), Bytes.int32LE(keyId), publicKey)
    }

    /// Checks every signature of `bundle`; throws `CryptoFailure` if one is wrong.
    public static func verifyBundle(_ bundle: PqxdhBundle) throws {
        try validateBundle(bundle)
        let spk = try signedPreKeyMessage(keyId: bundle.signedPreKeyId, publicKey: bundle.signedPreKeyPublicKey)
        let kem = try kemPreKeyMessage(kind: bundle.kemPreKeyKind, keyId: bundle.kemPreKeyId,
                                       publicKey: bundle.kemPreKeyPublicKey)
        guard Ed25519.verify(spk, signature: bundle.signedPreKeySignature, publicKey: bundle.ed25519IdentityPublicKey) else {
            throw CryptoFailure("Recipient signed prekey signature is invalid.")
        }
        guard Ed25519.verify(kem, signature: bundle.kemPreKeySignature, publicKey: bundle.ed25519IdentityPublicKey) else {
            throw CryptoFailure("Recipient ML-KEM prekey signature is invalid.")
        }
        guard let mlDsa = bundle.mlDsaIdentityPublicKey else { return }
        guard MlDsa65.verify(spk, signature: bundle.signedPreKeyMlDsaSignature ?? Data(), publicKey: mlDsa) else {
            throw CryptoFailure("Recipient signed prekey ML-DSA signature is invalid.")
        }
        guard MlDsa65.verify(kem, signature: bundle.kemPreKeyMlDsaSignature ?? Data(), publicKey: mlDsa) else {
            throw CryptoFailure("Recipient ML-KEM prekey ML-DSA signature is invalid.")
        }
    }

    public static func createSenderSecret(sender: SenderIdentity, bundle: PqxdhBundle) throws -> SenderSecret {
        try validateSender(sender)
        try verifyBundle(bundle)
        let hybrid = bundle.mlDsaIdentityPublicKey != nil
        try require(!hybrid || sender.mlDsaPublicKey?.count == MlDsa65.publicKeyLength,
                    "Sender ML-DSA identity public key must be 1952 bytes.")
        let ephemeral = X25519.generate()
        let dh1 = try X25519.agree(sender.x25519PrivateKey, bundle.signedPreKeyPublicKey)
        let dh2 = try X25519.agree(ephemeral.privateKey, bundle.x25519IdentityPublicKey)
        let dh3 = try X25519.agree(ephemeral.privateKey, bundle.signedPreKeyPublicKey)
        let dh4 = try bundle.oneTimePreKeyPublicKey.map { try X25519.agree(ephemeral.privateKey, $0) }
        let kem = try MlKem768.encapsulate(bundle.kemPreKeyPublicKey)
        let rootKey = deriveRootKey(dh1, dh2, dh3, dh4, kem.sharedSecret)
        let header = PqxdhHeader(
            version: hybrid ? mlDsaHeaderVersion : headerVersion,
            messageId: UUID(),
            senderUsername: sender.username,
            senderX25519IdentityPublicKey: sender.x25519PublicKey,
            senderEd25519IdentityPublicKey: sender.ed25519PublicKey,
            senderEphemeralPublicKey: ephemeral.publicKey,
            recipientSignedPreKeyId: bundle.signedPreKeyId,
            recipientOneTimePreKeyId: bundle.oneTimePreKeyPublicKey == nil ? nil : bundle.oneTimePreKeyId,
            recipientKemPreKeyId: bundle.kemPreKeyId,
            recipientKemPreKeyKind: bundle.kemPreKeyKind,
            kemCiphertext: kem.ciphertext,
            senderMlDsaIdentityPublicKey: hybrid ? sender.mlDsaPublicKey : nil)
        return SenderSecret(rootKey: rootKey, header: header, serializedHeader: header.serialize())
    }

    public static func createRecipientSecret(keys: RecipientKeys, header: PqxdhHeader) throws -> Data {
        try validateHeader(header)
        try require((header.recipientOneTimePreKeyId != nil) == (keys.oneTimePreKeyPrivateKey != nil),
                    "The one-time prekey does not match the message header.")
        guard let kemPrivate = keys.kemPreKeyPrivateKey else {
            throw NoxError.invalidArgument("The ML-KEM prekey of the message is missing.")
        }
        let dh1 = try X25519.agree(keys.signedPreKeyPrivateKey, header.senderX25519IdentityPublicKey)
        let dh2 = try X25519.agree(keys.x25519IdentityPrivateKey, header.senderEphemeralPublicKey)
        let dh3 = try X25519.agree(keys.signedPreKeyPrivateKey, header.senderEphemeralPublicKey)
        let dh4 = try keys.oneTimePreKeyPrivateKey.map { try X25519.agree($0, header.senderEphemeralPublicKey) }
        let shared = try MlKem768.decapsulate(kemPrivate, ciphertext: header.kemCiphertext)
        return deriveRootKey(dh1, dh2, dh3, dh4, shared)
    }

    /// Seals one chat message: a fresh exchange, message key from the root key, header as associated data.
    public static func seal(sender: SenderIdentity, bundle: PqxdhBundle, plaintext: Data) throws -> SealedMessage {
        let secret = try createSenderSecret(sender: sender, bundle: bundle)
        let ad = try associatedData(secret.header, secret.serializedHeader,
                                    recipientX25519: bundle.x25519IdentityPublicKey,
                                    recipientEd25519: bundle.ed25519IdentityPublicKey,
                                    recipientMlDsa: bundle.mlDsaIdentityPublicKey)
        let messageKey = Hkdf.derive(secret.rootKey, info: messageKeyInfo)
        return SealedMessage(header: secret.header, serializedHeader: secret.serializedHeader,
                             ciphertext: try AesGcm.encrypt(plaintext, key: messageKey, associatedData: ad))
    }

    /// Opens a chat message. The associated data uses `serializedHeader` exactly as received.
    public static func open(keys: RecipientKeys, header: PqxdhHeader, serializedHeader: Data,
                            ciphertext: Data) throws -> Data {
        guard try parseHeader(serializedHeader) == header else {
            throw NoxError.invalidArgument("The header does not match its serialized form.")
        }
        let rootKey = try createRecipientSecret(keys: keys, header: header)
        let messageKey = Hkdf.derive(rootKey, info: messageKeyInfo)
        let ad = try associatedData(header, serializedHeader,
                                    recipientX25519: keys.x25519IdentityPublicKey,
                                    recipientEd25519: keys.ed25519IdentityPublicKey,
                                    recipientMlDsa: header.version == mlDsaHeaderVersion ? keys.mlDsaIdentityPublicKey : nil)
        return try AesGcm.decrypt(ciphertext, key: messageKey, associatedData: ad)
    }

    /// Reads and validates a header; throws when it is malformed.
    public static func parseHeader(_ serializedHeader: Data) throws -> PqxdhHeader {
        let header: PqxdhHeader
        do { header = try PqxdhHeader.decode(serializedHeader) } catch {
            throw NoxError.invalidArgument("Invalid PQXDH header.")
        }
        try validateHeader(header)
        return header
    }

    /// Version field of any header (1 = X3DH, 2/3 = PQXDH); 0 when it cannot be read.
    public static func headerVersion(of serializedHeader: Data) -> Int {
        (try? JSON.parse(serializedHeader).objectValue?.int("version")) ?? 0
    }

    public static func validateHeader(_ header: PqxdhHeader) throws {
        try require(isSupportedVersion(header.version), "Unsupported PQXDH header version.")
        if header.version == mlDsaHeaderVersion {
            try require(header.senderMlDsaIdentityPublicKey?.count == MlDsa65.publicKeyLength,
                        "Sender ML-DSA identity public key must be 1952 bytes.")
        } else {
            try require(header.senderMlDsaIdentityPublicKey == nil, "A version 2 header has no ML-DSA key.")
        }
        try require(header.messageId != Guid.empty, "Message id is required.")
        try require(!header.senderUsername.trimmingCharacters(in: .whitespaces).isEmpty, "Sender username is required.")
        try require(header.senderX25519IdentityPublicKey.count == 32, "Sender X25519 identity public key must be 32 bytes.")
        try require(header.senderEd25519IdentityPublicKey.count == 32, "Sender Ed25519 identity public key must be 32 bytes.")
        try require(header.senderEphemeralPublicKey.count == 32, "Sender ephemeral public key must be 32 bytes.")
        try require(header.recipientSignedPreKeyId >= 0 && (header.recipientOneTimePreKeyId ?? 0) >= 0 &&
                    header.recipientKemPreKeyId >= 0, "Prekey ids must be non-negative.")
        try require(header.kemCiphertext.count == MlKem768.ciphertextLength, "ML-KEM ciphertext must be 1088 bytes.")
    }

    private static func associatedData(_ header: PqxdhHeader, _ serializedHeader: Data, recipientX25519: Data,
                                       recipientEd25519: Data, recipientMlDsa: Data?) throws -> Data {
        if header.version == mlDsaHeaderVersion {
            guard let senderMlDsa = header.senderMlDsaIdentityPublicKey else {
                throw NoxError.invalidArgument("Sender ML-DSA identity public key is required.")
            }
            guard let recipientMlDsa else {
                throw NoxError.invalidArgument("The ML-DSA identity of the recipient is required by a version 3 header.")
            }
            return Bytes.concat(Data(adContextV3.utf8), header.senderX25519IdentityPublicKey,
                                header.senderEd25519IdentityPublicKey, senderMlDsa, recipientX25519, recipientEd25519,
                                recipientMlDsa, serializedHeader)
        }
        return Bytes.concat(Data(adContextV2.utf8), header.senderX25519IdentityPublicKey,
                            header.senderEd25519IdentityPublicKey, recipientX25519, recipientEd25519, serializedHeader)
    }

    private static func deriveRootKey(_ dh1: Data, _ dh2: Data, _ dh3: Data, _ dh4: Data?, _ shared: Data) -> Data {
        Hkdf.derive(Bytes.concat(dh1, dh2, dh3, dh4, shared), info: dh4 == nil ? rootWithoutOpk : rootWithOpk)
    }

    private static func validateSender(_ sender: SenderIdentity) throws {
        try require(!sender.username.trimmingCharacters(in: .whitespaces).isEmpty, "Sender username is required.")
        try require(sender.x25519PrivateKey.count == 32, "Sender X25519 identity private key must be 32 bytes.")
        try require(sender.x25519PublicKey.count == 32, "Sender X25519 identity public key must be 32 bytes.")
        try require(sender.ed25519PublicKey.count == 32, "Sender Ed25519 identity public key must be 32 bytes.")
    }

    private static func validateBundle(_ b: PqxdhBundle) throws {
        try require(!b.recipientUsername.trimmingCharacters(in: .whitespaces).isEmpty, "Recipient username is required.")
        try require(b.x25519IdentityPublicKey.count == 32, "Recipient X25519 identity public key must be 32 bytes.")
        try require(b.ed25519IdentityPublicKey.count == 32, "Recipient Ed25519 identity public key must be 32 bytes.")
        try require(b.signedPreKeyId >= 0, "Signed prekey id must be non-negative.")
        try require(b.signedPreKeyPublicKey.count == 32, "Signed prekey public key must be 32 bytes.")
        try require(b.signedPreKeySignature.count == 64, "Signed prekey signature must be 64 bytes.")
        try require((b.oneTimePreKeyId == nil) == (b.oneTimePreKeyPublicKey == nil),
                    "One-time prekey id and public key must be given together.")
        try require((b.oneTimePreKeyId ?? 0) >= 0, "One-time prekey id must be non-negative.")
        try require(b.oneTimePreKeyPublicKey == nil || b.oneTimePreKeyPublicKey!.count == 32,
                    "One-time prekey public key must be 32 bytes.")
        try require(b.kemPreKeyId >= 0, "ML-KEM prekey id must be non-negative.")
        try require(b.kemPreKeyPublicKey.count == MlKem768.publicKeyLength, "ML-KEM prekey public key must be 1184 bytes.")
        try require(b.kemPreKeySignature.count == 64, "ML-KEM prekey signature must be 64 bytes.")
        if let mlDsa = b.mlDsaIdentityPublicKey {
            try require(mlDsa.count == MlDsa65.publicKeyLength, "Recipient ML-DSA identity public key must be 1952 bytes.")
            try require(b.signedPreKeyMlDsaSignature?.count == MlDsa65.signatureLength,
                        "Signed prekey ML-DSA signature must be 3309 bytes.")
            try require(b.kemPreKeyMlDsaSignature?.count == MlDsa65.signatureLength,
                        "ML-KEM prekey ML-DSA signature must be 3309 bytes.")
        }
    }
}

/// X3DH of NOX 3.x transfers (header version 1): only the recipient side, to open old transfers still pending.
public enum X3dh {
    public static let headerVersion = 1
    static let rootWithOpk = "NOX-X3DH-ROOT-V1-WITH-OPK"
    static let rootWithoutOpk = "NOX-X3DH-ROOT-V1-WITHOUT-OPK"

    public static func parseHeader(_ serializedHeader: Data) throws -> X3dhHeader {
        guard let o = try? JSON.parse(serializedHeader).objectValue,
              let version = o.int("version"),
              let id = o.uuid("transferContextId"),
              let sender = o.string("senderUsername"),
              let x = try? o.data("senderX25519IdentityPublicKey"),
              let ed = try? o.data("senderEd25519IdentityPublicKey"),
              let eph = try? o.data("senderEphemeralPublicKey"),
              let spk = o.int("recipientSignedPreKeyId") else {
            throw NoxError.invalidArgument("Invalid X3DH header.")
        }
        try require(version == headerVersion, "Unsupported X3DH header version.")
        try require(id != Guid.empty, "Transfer context id is required.")
        try require(!sender.trimmingCharacters(in: .whitespaces).isEmpty, "Sender username is required.")
        try require(x.count == 32 && ed.count == 32 && eph.count == 32, "Invalid X3DH header keys.")
        return X3dhHeader(version: version, transferContextId: id, senderUsername: sender,
                          senderX25519IdentityPublicKey: x, senderEd25519IdentityPublicKey: ed,
                          senderEphemeralPublicKey: eph, recipientSignedPreKeyId: spk,
                          recipientOneTimePreKeyId: o.int("recipientOneTimePreKeyId"))
    }

    public static func createRecipientSecret(x25519IdentityPrivateKey: Data, signedPreKeyPrivateKey: Data,
                                             oneTimePreKeyPrivateKey: Data?, header: X3dhHeader) throws -> Data {
        try require((header.recipientOneTimePreKeyId != nil) == (oneTimePreKeyPrivateKey != nil),
                    "The one-time prekey does not match the message header.")
        let dh1 = try X25519.agree(signedPreKeyPrivateKey, header.senderX25519IdentityPublicKey)
        let dh2 = try X25519.agree(x25519IdentityPrivateKey, header.senderEphemeralPublicKey)
        let dh3 = try X25519.agree(signedPreKeyPrivateKey, header.senderEphemeralPublicKey)
        let dh4 = try oneTimePreKeyPrivateKey.map { try X25519.agree($0, header.senderEphemeralPublicKey) }
        return Hkdf.derive(Bytes.concat(dh1, dh2, dh3, dh4), info: dh4 == nil ? rootWithoutOpk : rootWithOpk)
    }
}
