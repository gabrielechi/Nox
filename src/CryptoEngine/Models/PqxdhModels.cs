using System.Text.Json.Serialization;

namespace CryptoEngine.Models
{
    /// <summary>
    /// Keys of the recipient for one PQXDH message: X3DH bundle plus a signed ML-KEM prekey
    /// (one-time when available, otherwise the last-resort one). The KEM prekey is mandatory.
    /// With the ML-DSA-65 identity key (NOX 5.0) both prekeys carry a second, post-quantum signature and the
    /// message uses header version 3; without it (NOX 4.x) only the Ed25519 signatures exist (version 2).
    /// </summary>
    public record PqxdhPreKeyBundle(
        string RecipientUsername,
        byte[] RecipientX25519IdentityPublicKey,
        byte[] RecipientEd25519IdentityPublicKey,
        int SignedPreKeyId,
        byte[] SignedPreKeyPublicKey,
        byte[] SignedPreKeySignature,
        int? OneTimePreKeyId,
        byte[]? OneTimePreKeyPublicKey,
        int KemPreKeyId,
        byte[] KemPreKeyPublicKey,
        byte[] KemPreKeySignature,
        KemPreKeyKind KemPreKeyKind,
        byte[]? RecipientMlDsaIdentityPublicKey = null,
        byte[]? SignedPreKeyMlDsaSignature = null,
        byte[]? KemPreKeyMlDsaSignature = null
    );

    /// <summary>
    /// Header of a chat message or file transfer. It travels in clear text next to the ciphertext and is
    /// authenticated as associated data. Version 2 (NOX 4.x): X25519 and Ed25519 identity of the sender. Version 3
    /// (NOX 5.0): also the ML-DSA-65 identity key of the sender, so the recipient checks the whole identity.
    /// </summary>
    public record PqxdhMessageHeader(
        int Version,
        Guid MessageId,
        string SenderUsername,
        byte[] SenderX25519IdentityPublicKey,
        byte[] SenderEd25519IdentityPublicKey,
        byte[] SenderEphemeralPublicKey,
        int RecipientSignedPreKeyId,
        int? RecipientOneTimePreKeyId,
        int RecipientKemPreKeyId,
        KemPreKeyKind RecipientKemPreKeyKind,
        byte[] KemCiphertext,
        [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
        byte[]? SenderMlDsaIdentityPublicKey = null
    );

    public record PqxdhSenderSecretInput(
        string SenderUsername,
        byte[] SenderX25519IdentityPrivateKey,
        byte[] SenderX25519IdentityPublicKey,
        byte[] SenderEd25519IdentityPublicKey,
        PqxdhPreKeyBundle RecipientBundle,
        byte[]? SenderMlDsaIdentityPublicKey = null
    );

    public record PqxdhRecipientSecretInput(
        string RecipientUsername,
        byte[] RecipientX25519IdentityPrivateKey,
        byte[] RecipientX25519IdentityPublicKey,
        byte[] RecipientEd25519IdentityPublicKey,
        byte[] SignedPreKeyPrivateKey,
        int SignedPreKeyId,
        byte[]? OneTimePreKeyPrivateKey,
        int? OneTimePreKeyId,
        byte[] KemPreKeyPrivateKey,
        int KemPreKeyId,
        KemPreKeyKind KemPreKeyKind,
        PqxdhMessageHeader Header,
        byte[]? RecipientMlDsaIdentityPublicKey = null
    );

    /// <param name="RootKey">SK: 32 bytes, erase it after use.</param>
    public record PqxdhSecretResult(byte[] RootKey, PqxdhMessageHeader Header);

    /// <summary>A sealed chat message: serialized header (associated data) and AES-256-GCM ciphertext.</summary>
    public record PqxdhSealedMessage(PqxdhMessageHeader Header, byte[] SerializedHeader, byte[] Ciphertext);
}
