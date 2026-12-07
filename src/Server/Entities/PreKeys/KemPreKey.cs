namespace Server.Entities.PreKeys
{
    /// <summary>
    /// ML-KEM-768 prekey of the chat (PQXDH). One-time keys are claimed once; the last-resort key is used
    /// when they run out and is never marked as claimed. The signature is verified by the sender's client.
    /// </summary>
    public class KemPreKey
    {
        public Guid Id { get; set; }
        public Guid UserId { get; set; }
        public ApplicationUser User { get; set; } = default!;
        public int KeyId { get; set; }
        public byte[] PublicKey { get; set; } = Array.Empty<byte>();
        public byte[] Signature { get; set; } = Array.Empty<byte>();
        /// <summary>NOX 5.0: second signature with the ML-DSA-65 identity key; null for keys of older clients.</summary>
        public byte[]? MlDsaSignature { get; set; }
        public bool IsLastResort { get; set; }
        public bool IsClaimed { get; set; }
        public DateTime CreatedAtUtc { get; set; }
        public DateTime? ClaimedAtUtc { get; set; }
    }
}
