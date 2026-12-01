namespace Shared.DTO.Chat
{
    /// <summary>An end-to-end encrypted chat message: the server stores header and ciphertext without reading them.</summary>
    public class SendChatMessageRequest
    {
        public string RecipientUsername { get; set; } = string.Empty;
        public byte[] Header { get; set; } = [];
        public byte[] Ciphertext { get; set; } = [];
    }

    public class SendChatMessageResponse
    {
        public Guid MessageId { get; set; }
        public DateTime CreatedAtUtc { get; set; }
    }

    public class PendingChatMessageResponse
    {
        public Guid MessageId { get; set; }
        /// <summary>As known by the server: the client trusts only the identity keys inside the header.</summary>
        public string SenderUsername { get; set; } = string.Empty;
        public byte[] Header { get; set; } = [];
        public byte[] Ciphertext { get; set; } = [];
        public DateTime CreatedAtUtc { get; set; }
    }

    public class AckChatMessagesRequest
    {
        public List<Guid> MessageIds { get; set; } = [];
    }
}
