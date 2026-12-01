namespace Client.Core.Models
{
    public class UserKeyPayload
    {
        public int Version { get; set; } = 1;
        public byte[] X25519IdentityPublicKey { get; set; } = [];
        public byte[] X25519IdentityPrivateKey { get; set; } = [];
        public byte[] Ed25519IdentityPublicKey { get; set; } = [];
        public byte[] Ed25519IdentityPrivateKey { get; set; } = [];
        public ClientSignedPreKeyState? SignedPreKey { get; set; }
        public List<ClientSignedPreKeyState> PreviousSignedPreKeys { get; set; } = [];
        public int NextSignedPreKeyId { get; set; } = 1;
        public List<ClientOneTimePreKeyState> OneTimePreKeys { get; set; } = [];
        public int NextOneTimePreKeyId { get; set; } = 1;
        public List<TrustedContact> TrustedContacts { get; set; } = [];

        // ML-KEM-768 prekeys of the chat (NOX 4.0). A NOX 3.x client does not know these fields and drops
        // them when it saves the vault: the 4.0 client notices and regenerates only the KEM keys.
        public List<ClientKemPreKeyState> KemOneTimePreKeys { get; set; } = [];
        public ClientKemPreKeyState? KemLastResortPreKey { get; set; }
        public List<ClientKemPreKeyState> PreviousKemLastResortPreKeys { get; set; } = [];
        public int NextKemPreKeyId { get; set; } = 1;
    }

    /// <summary>
    /// ML-KEM-768 prekey kept in the vault. Only the 64-byte seed is stored: public key and signature are
    /// rebuilt from it when needed (Ed25519 signatures are deterministic), so the vault stays small.
    /// </summary>
    public class ClientKemPreKeyState
    {
        public int KeyId { get; set; }
        public byte[] PrivateKey { get; set; } = [];
        public DateTime CreatedAtUtc { get; set; }
        /// <summary>Set when the key is no longer offered (rotated last-resort, or replaced after a reset).</summary>
        public DateTime? RetiredAtUtc { get; set; }
    }
}
