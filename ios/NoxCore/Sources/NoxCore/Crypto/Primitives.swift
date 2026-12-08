import Clibsodium
import CryptoKit
import Foundation

/// Authenticated decryption or a signature check failed: the data was altered or the key is wrong.
public struct CryptoFailure: Error, CustomStringConvertible, Sendable {
    public let description: String
    public init(_ description: String) { self.description = description }
}

/// A public/private key pair. `privateKey` is secret.
public struct KeyPair: Sendable {
    public var publicKey: Data
    public var privateKey: Data
    public init(publicKey: Data, privateKey: Data) {
        self.publicKey = publicKey
        self.privateKey = privateKey
    }
}

enum Sodium {
    /// `sodium_init` is idempotent and thread-safe; the static makes it run once.
    static let ready: Bool = sodium_init() >= 0

    static func ensure() {
        precondition(ready, "libsodium could not be initialized")
    }
}

func require(_ condition: Bool, _ message: @autoclosure () -> String) throws {
    if !condition { throw NoxError.invalidArgument(message()) }
}

/// X25519 (RFC 7748), the same function as libsodium `crypto_scalarmult`: raw 32-byte private scalars.
public enum X25519 {
    public static let keyLength = 32

    public static func generate() -> KeyPair {
        let key = Curve25519.KeyAgreement.PrivateKey()
        return KeyPair(publicKey: key.publicKey.rawRepresentation, privateKey: key.rawRepresentation)
    }

    public static func publicKey(_ privateKey: Data) throws -> Data {
        try require(privateKey.count == keyLength, "X25519 private key must be 32 bytes.")
        return try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: privateKey).publicKey.rawRepresentation
    }

    /// Diffie-Hellman value. Fails on a low-order public key (all-zero result), like libsodium.
    public static func agree(_ privateKey: Data, _ publicKey: Data) throws -> Data {
        try require(privateKey.count == keyLength, "X25519 private key must be 32 bytes.")
        try require(publicKey.count == keyLength, "X25519 public key must be 32 bytes.")
        let shared: Data
        do {
            let key = try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: privateKey)
            let secret = try key.sharedSecretFromKeyAgreement(
                with: Curve25519.KeyAgreement.PublicKey(rawRepresentation: publicKey))
            shared = secret.withUnsafeBytes { Data($0) }
        } catch {
            throw CryptoFailure("X25519 agreement produced an invalid value.")
        }
        if shared.allSatisfy({ $0 == 0 }) { throw CryptoFailure("X25519 agreement produced an invalid value.") }
        return shared
    }
}

/// Ed25519 (RFC 8032) through libsodium: 64-byte private key `seed (32) ‖ public (32)`, deterministic signatures
/// byte-identical to the desktop clients.
public enum Ed25519 {
    public static let publicKeyLength = 32
    public static let seedLength = 32
    public static let privateKeyLength = 64
    public static let signatureLength = 64

    public static func generate() -> KeyPair { try! fromSeed(Bytes.random(seedLength)) }

    public static func fromSeed(_ seed: Data) throws -> KeyPair {
        try require(seed.count == seedLength, "Ed25519 seed must be 32 bytes.")
        Sodium.ensure()
        var publicKey = [UInt8](repeating: 0, count: publicKeyLength)
        var secretKey = [UInt8](repeating: 0, count: privateKeyLength)
        let seedBytes = [UInt8](seed)
        guard crypto_sign_seed_keypair(&publicKey, &secretKey, seedBytes) == 0 else {
            throw CryptoFailure("Ed25519 key generation failed.")
        }
        defer { sodium_memzero(&secretKey, secretKey.count) }
        return KeyPair(publicKey: Data(publicKey), privateKey: Data(secretKey))
    }

    public static func publicKey(_ privateKey: Data) throws -> Data {
        try fromSeed(seed(of: privateKey)).publicKey
    }

    public static func sign(_ message: Data, privateKey: Data) throws -> Data {
        let full = privateKey.count == privateKeyLength ? privateKey : try fromSeed(seed(of: privateKey)).privateKey
        Sodium.ensure()
        var signature = [UInt8](repeating: 0, count: signatureLength)
        var secretKey = [UInt8](full)
        defer { sodium_memzero(&secretKey, secretKey.count) }
        let messageBytes = [UInt8](message)
        guard crypto_sign_detached(&signature, nil, messageBytes, UInt64(messageBytes.count), secretKey) == 0 else {
            throw CryptoFailure("Ed25519 signature failed.")
        }
        return Data(signature)
    }

    public static func verify(_ message: Data, signature: Data, publicKey: Data) -> Bool {
        guard signature.count == signatureLength, publicKey.count == publicKeyLength else { return false }
        Sodium.ensure()
        let messageBytes = [UInt8](message)
        return crypto_sign_verify_detached([UInt8](signature), messageBytes, UInt64(messageBytes.count),
                                           [UInt8](publicKey)) == 0
    }

    static func seed(of privateKey: Data) throws -> Data {
        try require(privateKey.count == privateKeyLength || privateKey.count == seedLength,
                    "Ed25519 private key must be 64 bytes.")
        return Data(privateKey.prefix(seedLength))
    }
}

/// HKDF-SHA256 (RFC 5869) without salt, as `HKDF.DeriveKey(SHA256, ikm, length, salt: null, info)` in .NET. An empty
/// salt equals the 32 zero bytes of .NET and BouncyCastle: HMAC pads a short key with zeros (RFC 2104).
public enum Hkdf {
    public static func derive(_ ikm: Data, info: String, count: Int = 32) -> Data {
        derive(ikm, info: Data(info.utf8), count: count)
    }

    public static func derive(_ ikm: Data, info: Data, count: Int = 32) -> Data {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: ikm), salt: Data(), info: info,
                               outputByteCount: count)
            .withUnsafeBytes { Data($0) }
    }
}

/// AES-256-GCM, random 96-bit nonce, 128-bit tag. Layout of the Windows and macOS clients:
/// `nonce (12) ‖ tag (16) ‖ ciphertext` (not CryptoKit's `combined`, which puts the tag last).
public enum AesGcm {
    public static let keyLength = 32
    public static let nonceLength = 12
    public static let tagLength = 16
    public static let overhead = nonceLength + tagLength

    public static func newKey() -> Data { Bytes.random(keyLength) }

    public static func encrypt(_ plaintext: Data, key: Data, associatedData: Data? = nil) throws -> Data {
        try require(key.count == keyLength, "AES-256 key must be 32 bytes.")
        let symmetric = SymmetricKey(data: key)
        let box = if let associatedData {
            try AES.GCM.seal(plaintext, using: symmetric, authenticating: associatedData)
        } else {
            try AES.GCM.seal(plaintext, using: symmetric)
        }
        var out = Data(capacity: overhead + plaintext.count)
        out.append(contentsOf: box.nonce)
        out.append(box.tag)
        out.append(box.ciphertext)
        return out
    }

    public static func decrypt(_ blob: Data, key: Data, associatedData: Data? = nil) throws -> Data {
        try require(key.count == keyLength, "AES-256 key must be 32 bytes.")
        let b = blob.rebased
        guard b.count > overhead else { throw CryptoFailure("Ciphertext is too short.") }
        do {
            let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: b[0..<nonceLength]),
                                            ciphertext: b[overhead...], tag: b[nonceLength..<overhead])
            let symmetric = SymmetricKey(data: key)
            if let associatedData {
                return try AES.GCM.open(box, using: symmetric, authenticating: associatedData)
            }
            return try AES.GCM.open(box, using: symmetric)
        } catch {
            throw CryptoFailure("Authenticated decryption failed.")
        }
    }
}

/// Argon2id key of the vault: the "interactive" strength of Sodium.Core (.NET), which uses the Argon2i limits of
/// libsodium: 4 passes, 32 MiB, one lane, 32-byte output, 16-byte salt, password in UTF-8. The Argon2id
/// constants of libsodium (2 passes, 64 MiB) would give another key.
public enum Argon2id {
    public static let saltLength = 16
    public static let keyLength = 32
    public static let iterations: UInt64 = 4
    public static let memoryBytes = 32 * 1024 * 1024

    public static func newSalt() -> Data { Bytes.random(saltLength) }

    public static func deriveKey(password: String, salt: Data) throws -> Data {
        try require(salt.count == saltLength, "Argon2id salt must be 16 bytes.")
        Sodium.ensure()
        var passwordBytes = [CChar](password.utf8CString.dropLast())
        defer { sodium_memzero(&passwordBytes, passwordBytes.count) }
        var key = [UInt8](repeating: 0, count: keyLength)
        let result = crypto_pwhash(&key, UInt64(keyLength), passwordBytes, UInt64(passwordBytes.count),
                                   [UInt8](salt), iterations, memoryBytes, crypto_pwhash_alg_argon2id13())
        guard result == 0 else { throw CryptoFailure("Argon2id failed (out of memory).") }
        defer { sodium_memzero(&key, key.count) }
        return Data(key)
    }
}

/// ISO/IEC 7816-4 padding to a multiple of 256 bytes: hides the exact length of a chat message.
public enum MessagePadding {
    public static let defaultBlock = 256

    public static func pad(_ data: Data, blockSize: Int = defaultBlock) -> Data {
        var padded = Data(count: (data.count / blockSize + 1) * blockSize)
        padded.replaceSubrange(0..<data.count, with: data)
        padded[data.count] = 0x80
        return padded
    }

    public static func unpad(_ padded: Data) throws -> Data {
        let p = padded.rebased
        var index = p.count - 1
        while index >= 0 && p[index] == 0 { index -= 1 }
        guard index >= 0, p[index] == 0x80 else { throw CryptoFailure("Invalid message padding.") }
        return p.prefix(index)
    }
}
