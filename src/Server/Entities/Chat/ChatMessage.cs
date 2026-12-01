using Server.Entities.PreKeys;

namespace Server.Entities.Chat
{
    /// <summary>
    /// A chat message waiting to be delivered. The server only stores the end-to-end encrypted header and
    /// ciphertext; the recipient deletes it with an acknowledgement, the cleanup removes it after the retention.
    /// </summary>
    public class ChatMessage
    {
        public Guid Id { get; set; }
        public Guid SenderId { get; set; }
        public ApplicationUser Sender { get; set; } = default!;
        public Guid RecipientId { get; set; }
        public ApplicationUser Recipient { get; set; } = default!;
        public byte[] Header { get; set; } = Array.Empty<byte>();
        public byte[] Ciphertext { get; set; } = Array.Empty<byte>();
        public DateTime CreatedAtUtc { get; set; }
        public DateTime ExpiresAtUtc { get; set; }
    }
}
