import CryptoKit
import Foundation

/// Result of an ML-KEM encapsulation: the ciphertext for the key owner and the shared secret.
public struct KemEncapsulation: Sendable {
    public let ciphertext: Data
    public let sharedSecret: Data
}

/// ML-KEM-768 (FIPS 203) through CryptoKit (iOS 26). As in the desktop clients, a private key is kept as its 64-byte
/// seed `d ‖ z`; the 2400-byte expanded encoding is not producible here and is rejected.
public enum MlKem768 {
    public static let publicKeyLength = 1184
    public static let privateKeyEncodingLength = 2400
    public static let seedLength = 64
    public static let ciphertextLength = 1088
    public static let sharedSecretLength = 32

    /// New key pair: `privateKey` is the 64-byte seed.
    public static func generate() throws -> KeyPair {
        let key = try MLKEM768.PrivateKey()
        return KeyPair(publicKey: key.publicKey.rawRepresentation, privateKey: key.seedRepresentation)
    }

    public static func publicKey(_ privateKey: Data) throws -> Data {
        try decodePrivate(privateKey).publicKey.rawRepresentation
    }

    public static func encapsulate(_ publicKey: Data) throws -> KemEncapsulation {
        try require(publicKey.count == publicKeyLength, "ML-KEM public key must be 1184 bytes.")
        let key: MLKEM768.PublicKey
        do { key = try MLKEM768.PublicKey(rawRepresentation: publicKey) } catch {
            throw CryptoFailure("Invalid ML-KEM public key.")
        }
        let result = try key.encapsulate()
        return KemEncapsulation(ciphertext: result.encapsulated,
                                sharedSecret: result.sharedSecret.withUnsafeBytes { Data($0) })
    }

    public static func decapsulate(_ privateKey: Data, ciphertext: Data) throws -> Data {
        try require(ciphertext.count == ciphertextLength, "ML-KEM ciphertext must be 1088 bytes.")
        let key = try decodePrivate(privateKey)
        do {
            return try key.decapsulate(ciphertext).withUnsafeBytes { Data($0) }
        } catch {
            throw CryptoFailure("ML-KEM decapsulation failed.")
        }
    }

    private static func decodePrivate(_ privateKey: Data) throws -> MLKEM768.PrivateKey {
        try require(privateKey.count == seedLength, "ML-KEM private key must be a 64-byte seed.")
        do {
            return try MLKEM768.PrivateKey(seedRepresentation: privateKey, publicKey: nil)
        } catch {
            throw CryptoFailure("Invalid ML-KEM private key.")
        }
    }
}

/// ML-DSA-65 (FIPS 204) through CryptoKit, with the context string "NOX-MLDSA-V1" on every signature.
///
/// The identity key of an account is derived from its Ed25519 seed (`deriveIdentitySeed`), so every device computes
/// the same key from the vault. The desktop and Android sign deterministically; CryptoKit may add randomness
/// ("hedged" signing). Peers only verify signatures, never compare them, so both are valid everywhere.
public enum MlDsa65 {
    public static let publicKeyLength = 1952
    public static let signatureLength = 3309
    public static let seedLength = 32

    static let context = Data("NOX-MLDSA-V1".utf8)
    private static let identitySeedInfo = "NOX-MLDSA-IDENTITY-SEED-V1"

    public static func publicKey(seed: Data) throws -> Data {
        try fromSeed(seed).publicKey.rawRepresentation
    }

    public static func sign(_ message: Data, seed: Data) throws -> Data {
        try fromSeed(seed).signature(for: message, context: context)
    }

    public static func verify(_ message: Data, signature: Data, publicKey: Data) -> Bool {
        guard signature.count == signatureLength, publicKey.count == publicKeyLength,
              let key = try? MLDSA65.PublicKey(rawRepresentation: publicKey) else { return false }
        return key.isValidSignature(signature, for: message, context: context)
    }

    /// Seed of the identity key: HKDF-SHA256(Ed25519 seed, "NOX-MLDSA-IDENTITY-SEED-V1", 32 bytes).
    public static func deriveIdentitySeed(ed25519PrivateKey: Data) throws -> Data {
        Hkdf.derive(try Ed25519.seed(of: ed25519PrivateKey), info: identitySeedInfo, count: seedLength)
    }

    private static func fromSeed(_ seed: Data) throws -> MLDSA65.PrivateKey {
        try require(seed.count == seedLength, "ML-DSA seed must be 32 bytes.")
        return try MLDSA65.PrivateKey(seedRepresentation: seed, publicKey: nil)
    }
}
