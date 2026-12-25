using System.Text.Json.Serialization;

namespace Client.Core.Chat
{
    public enum ChatDirection
    {
        Incoming = 0,
        Outgoing = 1
    }

    public enum ChatMessageKind
    {
        Text = 0,
        File = 1,
        /// <summary>Message of NOX itself in the conversation (e.g. "a message could not be decrypted").</summary>
        Notice = 2
    }

    public enum ChatMessageStatus
    {
        /// <summary>Outgoing, not yet accepted by the server (clock icon).</summary>
        Sending = 0,
        /// <summary>Outgoing, stored by the server for the recipient (tick).</summary>
        Sent = 1,
        /// <summary>Outgoing, not sent (red exclamation mark, "Retry").</summary>
        Failed = 2,
        Received = 3,
        /// <summary>Incoming from an identity that differs from the trusted one: not shown until accepted.</summary>
        Blocked = 4,
        /// <summary>Attachment saved on this device.</summary>
        Downloaded = 5,
        /// <summary>Attachment no longer on the server (24 h).</summary>
        Expired = 6
    }

    public sealed class ChatAttachment
    {
        public Guid TransferId { get; set; }
        public string FileName { get; set; } = string.Empty;
        public long Size { get; set; }
        public int FileCount { get; set; } = 1;
        /// <summary>Downloaded (incoming) or original (outgoing) file on this device.</summary>
        public string? LocalPath { get; set; }
        public DateTime? ExpiresAtUtc { get; set; }
        /// <summary>
        /// Small JPEG preview of an image or video (at most <see cref="ChatThumbnails.MaximumBytes"/>), made by the
        /// sender's device and sent inside the encrypted message, so the recipient sees it before downloading.
        /// </summary>
        public byte[]? Thumbnail { get; set; }
        /// <summary>"image" or "video" when <see cref="Thumbnail"/> is set.</summary>
        public string? MediaKind { get; set; }
    }

    public sealed class ChatMessage
    {
        /// <summary>Id chosen by the sender's client: the same on both sides (deduplication, import).</summary>
        public Guid LocalId { get; set; }
        /// <summary>Id of the server mailbox (incoming messages, outgoing ones once sent).</summary>
        public Guid? ServerId { get; set; }
        public string Conversation { get; set; } = string.Empty;
        public ChatDirection Direction { get; set; }
        public ChatMessageKind Kind { get; set; }
        public string? Text { get; set; }
        public ChatAttachment? Attachment { get; set; }
        /// <summary>The message this one replies to.</summary>
        public ChatQuote? ReplyTo { get; set; }
        /// <summary>
        /// Time of sending. For incoming messages it comes from the clock of the sender's device, which may be
        /// minutes ahead of or behind this one: it is shown (see <see cref="ShownAtUtc"/>) but never used for ordering.
        /// </summary>
        public DateTime SentAtUtc { get; set; }
        /// <summary>When this device received the message (incoming only), by this device's clock.</summary>
        public DateTime? ReceivedAtUtc { get; set; }
        public ChatMessageStatus Status { get; set; }

        /// <summary>
        /// Position in the conversation: when the message appeared on this device, always by this device's clock
        /// (creation for outgoing messages, arrival for incoming ones). Ordering by the sender's clock would put a reply
        /// above the message it answers whenever the other device's clock is ahead.
        /// </summary>
        [JsonIgnore]
        public DateTime OrderUtc => Direction == ChatDirection.Incoming && ReceivedAtUtc is DateTime received ? received : SentAtUtc;

        /// <summary>Time shown in the bubble: the sending time, but never later than the arrival on this device.</summary>
        [JsonIgnore]
        public DateTime ShownAtUtc => Direction == ChatDirection.Incoming && ReceivedAtUtc is DateTime received && SentAtUtc > received
            ? received
            : SentAtUtc;
        /// <summary>Key of a localized text explaining a failure or a notice.</summary>
        public string? NoticeKey { get; set; }
        public string? NoticeArgument { get; set; }

        [JsonIgnore]
        public bool IsVisible => Status != ChatMessageStatus.Blocked;

        public ChatMessage Clone()
        {
            var copy = (ChatMessage)MemberwiseClone();
            if (Attachment is not null)
                copy.Attachment = new ChatAttachment
                {
                    TransferId = Attachment.TransferId,
                    FileName = Attachment.FileName,
                    Size = Attachment.Size,
                    FileCount = Attachment.FileCount,
                    LocalPath = Attachment.LocalPath,
                    ExpiresAtUtc = Attachment.ExpiresAtUtc,
                    Thumbnail = Attachment.Thumbnail,
                    MediaKind = Attachment.MediaKind
                };
            return copy;
        }
    }

    /// <summary>New identity keys seen in an incoming message, waiting for "Verify and accept" or "Ignore".</summary>
    public sealed class PendingIdentity
    {
        public byte[] X25519IdentityPublicKey { get; set; } = [];
        public byte[] Ed25519IdentityPublicKey { get; set; } = [];
        /// <summary>ML-DSA-65 identity key (NOX 5.0); null only in archives written by NOX 4.x.</summary>
        public byte[]? MlDsaIdentityPublicKey { get; set; }
        public string Fingerprint { get; set; } = string.Empty;
    }

    public sealed class ChatConversation
    {
        /// <summary>Username of the other person, as the server spells it. The key is case-insensitive.</summary>
        public string Username { get; set; } = string.Empty;
        public string DisplayName { get; set; } = string.Empty;
        public DateTime CreatedAtUtc { get; set; }
        public bool Archived { get; set; }
        /// <summary>True once the fingerprint was compared (new chat dialog or "Verify fingerprint").</summary>
        public bool Verified { get; set; }
        public PendingIdentity? PendingIdentity { get; set; }
        /// <summary>
        /// Keys of someone who wrote first and is not among the trusted contacts. The messages are shown, but replying
        /// needs the fingerprint check ("Verify"): only then the person becomes a trusted contact.
        /// </summary>
        public PendingIdentity? UnverifiedIdentity { get; set; }
        public Guid? LastReadMessageId { get; set; }
        /// <summary>
        /// The contact was trusted with the fingerprint of NOX 4.x, which does not cover the ML-DSA key: NOX 5.0 asks to
        /// compare the new fingerprint before writing again ("Verify" fetches the current keys).
        /// </summary>
        public bool NeedsReverification { get; set; }

        /// <summary>
        /// The other person wrote first, or was trusted before NOX 5.0, and the fingerprint was not compared yet: the
        /// composer is off.
        /// </summary>
        [JsonIgnore]
        public bool AwaitsVerification => (UnverifiedIdentity is not null || NeedsReverification) && !Verified;

        [JsonIgnore]
        public List<ChatMessage> Messages { get; } = [];

        [JsonIgnore]
        public ChatMessage? LastVisibleMessage => Messages.LastOrDefault(message => message.IsVisible);

        [JsonIgnore]
        public DateTime LastActivityUtc => LastVisibleMessage?.OrderUtc ?? CreatedAtUtc;

        /// <summary>Incoming messages after the read marker.</summary>
        [JsonIgnore]
        public int UnreadCount
        {
            get
            {
                int start = LastReadMessageId is Guid read ? Messages.FindLastIndex(message => message.LocalId == read) + 1 : 0;
                int count = 0;
                for (int i = start; i < Messages.Count; i++)
                    if (Messages[i].Direction == ChatDirection.Incoming && Messages[i].IsVisible)
                        count++;
                return count;
            }
        }
    }
}
