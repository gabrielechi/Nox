import Foundation

/// Safety numbers of an identity, as shown to users to verify each other.
///
/// `SHA-256(context ‖ int32LE(len(u)) ‖ u ‖ X25519 ‖ Ed25519 [‖ ML-DSA])`, `u` = trimmed, lower-cased username in
/// UTF-8. Version 1 ("NOX-FINGERPRINT-V1") covers the classical keys, version 2 ("NOX-FINGERPRINT-V2", NOX 5.0) also
/// the ML-DSA-65 key.
public enum Fingerprints {
    public static func v1(username: String, x25519: Data, ed25519: Data) throws -> Data {
        try compute("NOX-FINGERPRINT-V1", username, x25519, ed25519, nil)
    }

    public static func v2(username: String, x25519: Data, ed25519: Data, mlDsa: Data) throws -> Data {
        try compute("NOX-FINGERPRINT-V2", username, x25519, ed25519, mlDsa)
    }

    public static func of(username: String, x25519: Data, ed25519: Data, mlDsa: Data?) throws -> Data {
        if let mlDsa { return try v2(username: username, x25519: x25519, ed25519: ed25519, mlDsa: mlDsa) }
        return try v1(username: username, x25519: x25519, ed25519: ed25519)
    }

    /// Upper-case hex in groups of four digits: "CD56 EA49 …", first `bytesToShow` bytes.
    public static func format(_ fingerprint: Data, bytesToShow: Int = 16) -> String {
        let hex = Array(Bytes.toHex(fingerprint.prefix(bytesToShow)))
        return stride(from: 0, to: hex.count, by: 4).map { String(hex[$0..<min($0 + 4, hex.count)]) }
            .joined(separator: " ")
    }

    /// Trimmed and lower-cased with invariant rules (`Locale.ROOT` / `ToLowerInvariant`).
    public static func normalizeUsername(_ username: String) -> String {
        username.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    private static func compute(_ context: String, _ username: String, _ x25519: Data, _ ed25519: Data,
                                _ mlDsa: Data?) throws -> Data {
        try require(!username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, "Username is required.")
        try require(x25519.count == 32, "X25519 identity public key must be 32 bytes.")
        try require(ed25519.count == 32, "Ed25519 identity public key must be 32 bytes.")
        try require(mlDsa == nil || mlDsa!.count == MlDsa65.publicKeyLength,
                    "ML-DSA identity public key must be 1952 bytes.")
        let name = Data(normalizeUsername(username).utf8)
        return Bytes.sha256(Data(context.utf8), Bytes.int32LE(name.count), name, x25519, ed25519, mlDsa ?? Data())
    }
}
