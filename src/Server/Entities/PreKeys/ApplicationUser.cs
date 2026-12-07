using Microsoft.AspNetCore.Identity;
using Server.Entities.Chat;
using Server.Entities.PreKeys;
using Server.Entities.Transfers;

namespace Server.Entities.PreKeys
{
    public class ApplicationUser : IdentityUser<Guid>
    {
        public byte[] PayloadSalt { get; set; } = Array.Empty<byte>();
        public byte[] EncryptedKeyPayload { get; set; } = Array.Empty<byte>();
        public byte[] X25519PublicKey { get; set; } = Array.Empty<byte>();
        public byte[] Ed25519PublicKey { get; set; } = Array.Empty<byte>();
        /// <summary>ML-DSA-65 identity key (NOX 5.0), null for an account that never used NOX 5.0.</summary>
        public byte[]? MlDsaPublicKey { get; set; }
        public DateTime CreatedAtUtc { get; set; }
        public DateTime? LastLoginAtUtc { get; set; }

        /// <summary>Incremented at every save of <see cref="EncryptedKeyPayload"/> (optimistic concurrency between devices).</summary>
        public long VaultVersion { get; set; }

        public List<SignedPreKey> SignedPreKeys { get; set; } = new List<SignedPreKey>();
        public List<OneTimePreKey> OneTimePreKeys { get; set; } = new List<OneTimePreKey>();
        public List<KemPreKey> KemPreKeys { get; set; } = [];

        public List<FileTransfer> SentTransfers { get; set; } = [];
        public List<FileTransfer> ReceivedTransfers { get; set; } = [];

        public List<ChatMessage> SentChatMessages { get; set; } = [];
        public List<ChatMessage> ReceivedChatMessages { get; set; } = [];
    }
}
