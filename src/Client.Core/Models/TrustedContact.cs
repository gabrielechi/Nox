namespace Client.Core.Models
{
    public class TrustedContact
    {
        public string Username { get; set; } = string.Empty;
        public byte[] X25519IdentityPublicKey { get; set; } = [];
        public byte[] Ed25519IdentityPublicKey { get; set; } = [];
        /// <summary>
        /// ML-DSA-65 identity key (NOX 5.0), covered by the fingerprint V2. Null for a contact trusted by NOX 4.x: it is
        /// not trusted any more until its new fingerprint is compared.
        /// </summary>
        public byte[]? MlDsaIdentityPublicKey { get; set; }
        public string Fingerprint { get; set; } = string.Empty;
        public DateTime TrustedAtUtc { get; set; }
    }
}