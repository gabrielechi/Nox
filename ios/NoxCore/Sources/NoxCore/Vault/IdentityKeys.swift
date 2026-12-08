import Foundation
import Synchronization

/// The ML-DSA-65 identity key of NOX 5.0 and the fingerprints. The private key is never stored: it is derived from
/// the Ed25519 identity of the vault, so every device of the account has the same key.
public enum IdentityKeys {
    private static let cache = Mutex<[Data: Data]>([:])

    /// ML-DSA-65 public key (1952 bytes) of the identity whose Ed25519 private key is given. Cached: keygen is slow.
    public static func mlDsaPublicKey(ed25519PrivateKey: Data) throws -> Data {
        let cacheKey = Bytes.sha256(ed25519PrivateKey)
        if let cached = cache.withLock({ $0[cacheKey] }) { return cached }
        let publicKey = try MlDsa65.publicKey(seed: MlDsa65.deriveIdentitySeed(ed25519PrivateKey: ed25519PrivateKey))
        cache.withLock { $0[cacheKey] = publicKey }
        return publicKey
    }

    public static func mlDsaPublicKey(_ vault: UserKeyPayload) throws -> Data {
        try mlDsaPublicKey(ed25519PrivateKey: vault.ed25519IdentityPrivateKey)
    }

    /// ML-DSA-65 signature of `message` with the identity of `vault`, context "NOX-MLDSA-V1".
    public static func signWithMlDsa(_ vault: UserKeyPayload, _ message: Data) throws -> Data {
        try MlDsa65.sign(message, seed: MlDsa65.deriveIdentitySeed(ed25519PrivateKey: vault.ed25519IdentityPrivateKey))
    }

    /// Fingerprint V2, 16 groups of 4 hexadecimal characters.
    public static func fingerprint(username: String, x25519: Data, ed25519: Data, mlDsa: Data) throws -> String {
        let hash = try Fingerprints.v2(username: username, x25519: x25519, ed25519: ed25519, mlDsa: mlDsa)
        return Fingerprints.format(hash, bytesToShow: hash.count)
    }

    public static func fingerprint(username: String, vault: UserKeyPayload) throws -> String {
        try fingerprint(username: username, x25519: vault.x25519IdentityPublicKey, ed25519: vault.ed25519IdentityPublicKey,
                        mlDsa: mlDsaPublicKey(vault))
    }

    /// Fingerprint of a trusted contact: V2, or the NOX 4.x one for a contact without ML-DSA key.
    public static func fingerprint(_ contact: TrustedContact) throws -> String {
        if let mlDsa = contact.mlDsaIdentityPublicKey {
            return try fingerprint(username: contact.username, x25519: contact.x25519IdentityPublicKey,
                                   ed25519: contact.ed25519IdentityPublicKey, mlDsa: mlDsa)
        }
        let hash = try Fingerprints.v1(username: contact.username, x25519: contact.x25519IdentityPublicKey,
                                       ed25519: contact.ed25519IdentityPublicKey)
        return Fingerprints.format(hash, bytesToShow: hash.count)
    }

    /// The trusted keys of `contact` are exactly these, ML-DSA key included.
    public static func matches(_ contact: TrustedContact, x25519: Data, ed25519: Data, mlDsa: Data?) -> Bool {
        guard let trusted = contact.mlDsaIdentityPublicKey, let mlDsa else { return false }
        return contact.x25519IdentityPublicKey == x25519 && contact.ed25519IdentityPublicKey == ed25519 && trusted == mlDsa
    }

    /// A bundle of NOX 5.0: ML-DSA identity key and both ML-DSA prekey signatures.
    public static func hasMlDsa(_ bundle: PreKeyBundleResponse) -> Bool {
        bundle.mlDsaIdentityPublicKey?.count == MlDsa65.publicKeyLength &&
            bundle.signedPreKeyMlDsaSignature?.count == MlDsa65.signatureLength &&
            bundle.kemPreKeyMlDsaSignature?.count == MlDsa65.signatureLength
    }
}
