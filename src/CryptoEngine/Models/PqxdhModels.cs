namespace CryptoEngine.Models
{
    /// <summary>
    /// Keys of the recipient for one PQXDH message: X3DH bundle plus a signed ML-KEM prekey
    /// (one-time when available, otherwise the last-resort one). The KEM prekey is mandatory.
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
        KemPreKeyKind KemPreKeyKind
    );

    /// <summary>
    /// Header of a chat message (version 2). It travels in clear text next to the ciphertext and is
    /// authenticated as associated data. The version field leaves room for a future ratchet.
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
        byte[] KemCiphertext
    );

    public record PqxdhSenderSecretInput(
        string SenderUsername,
        byte[] SenderX25519IdentityPrivateKey,
        byte[] SenderX25519IdentityPublicKey,
        byte[] SenderEd25519IdentityPublicKey,
        PqxdhPreKeyBundle RecipientBundle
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
        PqxdhMessageHeader Header
    );

    /// <param name="RootKey">SK: 32 bytes, erase it after use.</param>
    public record PqxdhSecretResult(byte[] RootKey, PqxdhMessageHeader Header);

    /// <summary>A sealed chat message: serialized header (associated data) and AES-256-GCM ciphertext.</summary>
    public record PqxdhSealedMessage(PqxdhMessageHeader Header, byte[] SerializedHeader, byte[] Ciphertext);
}
