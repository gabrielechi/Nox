namespace Server.Options
{
    /// <summary>"Messages" section of appsettings.json (chat mailbox).</summary>
    public class MessageOptions
    {
        public const string SectionName = "Messages";

        /// <summary>Days an undelivered chat message stays on the server.</summary>
        public double RetentionDays { get; set; } = 30;

        /// <summary>Maximum size of one encrypted chat message, in bytes.</summary>
        public int MaximumCiphertextBytes { get; set; } = 65536;

        /// <summary>Maximum number of undelivered messages waiting for one user.</summary>
        public int MaximumPendingPerRecipient { get; set; } = 5000;
    }
}
