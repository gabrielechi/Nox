using System.Globalization;
using System.Text;

namespace Client.Core.Chat
{
    /// <summary>
    /// The message a reply answers. The id chosen by the sender's client is the same on every device, so it finds the
    /// original wherever it is; the extract is for the devices that do not have it (the history is local: another device
    /// of the same account, or a conversation cleared meanwhile). It travels inside the encrypted message.
    /// </summary>
    public sealed record ChatQuote
    {
        /// <summary>Longest extract, in characters: a line or two in the bubble.</summary>
        public const int MaximumTextLength = 200;

        public const string TextKind = "text", FileKind = "file", ImageKind = "image", VideoKind = "video";

        /// <summary><see cref="ChatMessage.LocalId"/> of the original.</summary>
        public Guid MessageId { get; init; }

        /// <summary>The original was written by this account.</summary>
        public bool FromMe { get; init; }

        /// <summary>"text", "file", "image" or "video".</summary>
        public string Kind { get; init; } = TextKind;

        /// <summary>Beginning of the text on one line, or the file name.</summary>
        public string Text { get; init; } = string.Empty;

        public int FileCount { get; init; } = 1;

        /// <summary>
        /// Both sides have the message, so a reply to it can be found on the other device: not a notice of NOX, not held
        /// until its identity is accepted, not still to be sent.
        /// </summary>
        public static bool CanQuote(ChatMessage message) =>
            message.IsVisible && message.Kind != ChatMessageKind.Notice &&
            message.Status is not (ChatMessageStatus.Sending or ChatMessageStatus.Failed);

        /// <param name="self">Conversation with oneself: everything in it was written by this account.</param>
        public static ChatQuote Of(ChatMessage message, bool self) => message.Attachment is { } attachment
            ? Create(message.LocalId, self || message.Direction == ChatDirection.Outgoing,
                attachment.Thumbnail is null ? FileKind : attachment.MediaKind, attachment.FileName, attachment.FileCount)
            : Create(message.LocalId, self || message.Direction == ChatDirection.Outgoing, TextKind, message.Text, 1);

        /// <summary>A quote with every field brought within its limits (they may come from another client).</summary>
        public static ChatQuote Create(Guid messageId, bool fromMe, string? kind, string? text, int fileCount) => new()
        {
            MessageId = messageId,
            FromMe = fromMe,
            Kind = kind is FileKind or ImageKind or VideoKind ? kind : TextKind,
            Text = Extract(text),
            FileCount = Math.Max(1, fileCount)
        };

        /// <summary>
        /// The beginning of <paramref name="text"/> on one line: spaces and line breaks become one space, other control
        /// characters go away, and the cut never splits a character made of several code units (emoji, accents).
        /// </summary>
        public static string Extract(string? text)
        {
            if (string.IsNullOrEmpty(text))
                return string.Empty;

            var line = new StringBuilder(MaximumTextLength + 1);
            bool space = false;
            for (int i = 0; i < text.Length;)
            {
                int length = StringInfo.GetNextTextElementLength(text, i);
                if (char.IsWhiteSpace(text[i]))
                {
                    space = line.Length > 0;
                }
                else if (!char.IsControl(text[i]))
                {
                    if (line.Length + (space ? 1 : 0) + length > MaximumTextLength - 1)
                        return line.Append('…').ToString();
                    if (space)
                        line.Append(' ');
                    line.Append(text, i, length);
                    space = false;
                }
                i += length;
            }
            return line.ToString();
        }
    }
}
