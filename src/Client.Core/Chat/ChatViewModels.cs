using System.ComponentModel;
using System.Globalization;
using System.Runtime.CompilerServices;
using System.Security.Cryptography;
using System.Text;

namespace Client.Core.Chat
{
    /// <summary>Formatting shared by the Windows and macOS chat (times, days, sizes, avatars).</summary>
    public static class ChatFormat
    {
        /// <summary>Avatar colours, picked from the fingerprint (or the name) so a contact keeps its colour.</summary>
        private static readonly string[] AvatarColors =
            ["#2F7D62", "#3D6FB6", "#8A5CC2", "#B4693A", "#A8486A", "#3C8A99", "#7A8B33", "#5967C9"];

        public static CultureInfo Culture => CultureInfo.GetCultureInfo(Texts.Language == "en" ? "en-GB" : "it-IT");

        public static DateTime Local(DateTime utc) =>
            (utc.Kind == DateTimeKind.Local ? utc : DateTime.SpecifyKind(utc, DateTimeKind.Utc)).ToLocalTime();

        /// <summary>Time of a bubble: "14:05".</summary>
        public static string Time(DateTime utc) => Local(utc).ToString("HH:mm", CultureInfo.InvariantCulture);

        /// <summary>Short date of the conversation list: time today, "Ieri", weekday this week, otherwise the date.</summary>
        public static string ShortDate(DateTime utc, DateTime? nowLocal = null)
        {
            DateTime local = Local(utc);
            DateTime today = (nowLocal ?? DateTime.Now).Date;
            if (local.Date == today) return local.ToString("HH:mm", CultureInfo.InvariantCulture);
            if (local.Date == today.AddDays(-1)) return Texts.T("ChatYesterday");
            if (local.Date > today.AddDays(-7)) return Capitalize(local.ToString("ddd", Culture));
            return local.ToString("dd/MM/yy", CultureInfo.InvariantCulture);
        }

        /// <summary>Day separator of the conversation: "Oggi", "Ieri", "Lunedì 12 novembre" (with the year when not this year).</summary>
        public static string Day(DateTime utc, DateTime? nowLocal = null)
        {
            DateTime local = Local(utc);
            DateTime today = (nowLocal ?? DateTime.Now).Date;
            if (local.Date == today) return Texts.T("ChatToday");
            if (local.Date == today.AddDays(-1)) return Texts.T("ChatYesterday");
            string format = local.Year == today.Year ? "dddd d MMMM" : "dddd d MMMM yyyy";
            return Capitalize(local.ToString(format, Culture));
        }

        public static string FileSize(long bytes)
        {
            string[] units = [Texts.T("Bytes"), "KB", "MB", "GB", "TB"];
            double size = bytes;
            int unit = 0;
            while (size >= 1024 && unit < units.Length - 1)
            {
                size /= 1024;
                unit++;
            }
            return unit == 0 ? $"{bytes} {units[0]}" : string.Format(Culture, "{0:0.#} {1}", size, units[unit]);
        }

        public static string Initials(string username)
        {
            string[] parts = username.Split(['.', '_', '-', ' ', '@'], StringSplitOptions.RemoveEmptyEntries);
            string initials = parts.Length >= 2
                ? new string([char.ToUpperInvariant(parts[0][0]), char.ToUpperInvariant(parts[1][0])])
                : username.Length >= 2
                    ? char.ToUpperInvariant(username[0]) + username[1..2].ToLowerInvariant()
                    : username.ToUpperInvariant();
            return initials.Length == 0 ? "?" : initials;
        }

        /// <summary>Hex colour (#RRGGBB) of the avatar of <paramref name="username"/>.</summary>
        public static string AvatarColor(string username, string? fingerprint)
        {
            byte[] hash = SHA256.HashData(Encoding.UTF8.GetBytes((fingerprint ?? string.Empty) + "|" + username.ToLowerInvariant()));
            return AvatarColors[hash[0] % AvatarColors.Length];
        }

        /// <summary>Icon of a file by extension.</summary>
        public static string FileIconKey(string fileName) => Path.GetExtension(fileName).ToLowerInvariant() switch
        {
            ".pdf" => "pdf",
            ".jpg" or ".jpeg" or ".png" or ".webp" or ".gif" or ".svg" or ".bmp" or ".ico" or ".heic" => "image",
            ".mp4" or ".mov" or ".mkv" or ".avi" or ".webm" => "video",
            ".mp3" or ".wav" or ".ogg" or ".flac" or ".m4a" => "music",
            ".zip" or ".rar" or ".7z" or ".gz" or ".tar" => "archive",
            ".csv" or ".xlsx" or ".xls" or ".ods" or ".numbers" => "table",
            ".cs" or ".js" or ".py" or ".html" or ".json" or ".xml" => "code",
            ".txt" or ".md" or ".doc" or ".docx" or ".odt" or ".rtf" or ".pages" => "text",
            _ => "file"
        };

        /// <summary>"photo.jpg", or "photo.jpg and 2 others".</summary>
        public static string FileNames(string first, int count) =>
            count > 1 ? Texts.T("ChatFileAndOthers", first, count - 1) : first;

        /// <summary>Who wrote the quoted message: "You" or the other person of the conversation.</summary>
        public static string QuoteAuthor(ChatQuote quote, string conversation) => quote.FromMe ? Texts.T("ChatYou") : conversation;

        public static string QuoteText(ChatQuote quote) =>
            quote.Kind == ChatQuote.TextKind ? quote.Text : FileNames(quote.Text, quote.FileCount);

        /// <summary>Icon of a quoted file (see <see cref="FileIconKey"/>), null for a text.</summary>
        public static string? QuoteIconKey(ChatQuote quote) => quote.Kind switch
        {
            ChatQuote.TextKind => null,
            ChatQuote.FileKind => FileIconKey(quote.Text),
            _ => quote.Kind
        };

        /// <summary>One line of preview for the conversation list.</summary>
        public static string Preview(ChatMessage? message)
        {
            if (message is null) return Texts.T("ChatNoMessagesYet");
            string text = message.Kind switch
            {
                ChatMessageKind.File => "📎 " + (message.Attachment?.FileName ?? string.Empty),
                ChatMessageKind.Notice => Notice(message),
                _ => message.Text ?? string.Empty
            };
            text = text.ReplaceLineEndings(" ");
            if (message.Direction == ChatDirection.Outgoing && message.Kind != ChatMessageKind.Notice)
                text = Texts.T("ChatYouPrefix", text);
            return text.Length > 120 ? text[..120] : text;
        }

        public static string Notice(ChatMessage message) =>
            message.NoticeKey is null ? string.Empty
            : message.NoticeArgument is null ? Texts.T(message.NoticeKey) : Texts.T(message.NoticeKey, message.NoticeArgument);

        private static string Capitalize(string value) =>
            value.Length == 0 ? value : char.ToUpper(value[0], Culture) + value[1..];
    }

    public abstract class ObservableItem : INotifyPropertyChanged
    {
        public event PropertyChangedEventHandler? PropertyChanged;

        protected bool Set<T>(ref T field, T value, [CallerMemberName] string? name = null)
        {
            if (EqualityComparer<T>.Default.Equals(field, value)) return false;
            field = value;
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
            return true;
        }

        protected void Raise(string name) => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
    }

    /// <summary>A row of the conversation list in the sidebar.</summary>
    public sealed class ConversationItem : ObservableItem
    {
        private string _preview = string.Empty, _time = string.Empty, _avatarColor = "#2F7D62";
        private int _unread;
        private bool _verified, _selected, _attention;
        private DateTime _lastActivity;

        public ConversationItem(string username) => Username = username;

        public string Username { get; }
        public string Initials => ChatFormat.Initials(Username);
        public string AvatarColor { get => _avatarColor; set => Set(ref _avatarColor, value); }
        public string Preview { get => _preview; set => Set(ref _preview, value); }
        public string Time { get => _time; set => Set(ref _time, value); }
        public DateTime LastActivityUtc { get => _lastActivity; set => Set(ref _lastActivity, value); }

        public int UnreadCount
        {
            get => _unread;
            set { if (Set(ref _unread, value)) { Raise(nameof(HasUnread)); Raise(nameof(UnreadText)); Raise(nameof(ShowsAttentionDot)); } }
        }

        public bool HasUnread => _unread > 0;
        public string UnreadText => _unread > 99 ? "99+" : _unread.ToString(CultureInfo.InvariantCulture);
        public bool IsVerified { get => _verified; set => Set(ref _verified, value); }
        /// <summary>New contact to verify, or identity changed: a dot of warning colour.</summary>
        public bool NeedsAttention { get => _attention; set { if (Set(ref _attention, value)) Raise(nameof(ShowsAttentionDot)); } }
        /// <summary>Warning dot, shown only when there is no unread badge.</summary>
        public bool ShowsAttentionDot => _attention && _unread == 0;
        public bool IsSelected { get => _selected; set => Set(ref _selected, value); }

        public void Update(ChatConversation conversation, bool isSelf, string? fingerprint)
        {
            ChatMessage? last = conversation.LastVisibleMessage;
            Preview = ChatFormat.Preview(last);
            LastActivityUtc = conversation.LastActivityUtc;
            Time = last is null ? string.Empty : ChatFormat.ShortDate(last.ShownAtUtc);
            UnreadCount = conversation.UnreadCount;
            IsVerified = conversation.Verified && conversation.PendingIdentity is null;
            NeedsAttention = !isSelf && (!conversation.Verified || conversation.PendingIdentity is not null);
            AvatarColor = ChatFormat.AvatarColor(Username, fingerprint);
        }
    }

    public enum BubbleAttachmentState
    {
        None,
        /// <summary>Incoming, not downloaded yet: "Download".</summary>
        Available,
        /// <summary>Upload (outgoing) or download in progress: spinner and percentage.</summary>
        Transferring,
        /// <summary>On this device: "Open" and "Show in folder".</summary>
        Saved,
        /// <summary>No longer on the server: "File expired".</summary>
        Expired
    }

    /// <summary>One element of the message list: a day separator or a message bubble.</summary>
    public sealed class ChatBubble : ObservableItem
    {
        private string _text = string.Empty, _time = string.Empty, _statusGlyph = string.Empty, _progressText = string.Empty, _noticeText = string.Empty;
        private ChatMessageStatus _status;
        private BubbleAttachmentState _attachmentState;
        private int _progress;
        private bool _canRetry, _canReply, _highlighted;

        private ChatBubble() { }

        public static ChatBubble DaySeparator(DateTime utc) => new() { IsDaySeparator = true, DayText = ChatFormat.Day(utc), OrderUtc = utc };

        /// <param name="quoted">For a reply, the message it quotes when it is on this device.</param>
        public static ChatBubble For(ChatMessage message, ChatMessage? quoted = null)
        {
            var bubble = new ChatBubble
            {
                LocalId = message.LocalId,
                IsOutgoing = message.Direction == ChatDirection.Outgoing,
                IsNotice = message.Kind == ChatMessageKind.Notice,
                IsFile = message.Kind == ChatMessageKind.File,
                OrderUtc = message.OrderUtc
            };
            bubble.Update(message);
            if (message.ReplyTo is { } quote)
            {
                bubble.QuotedId = quote.MessageId;
                bubble.QuoteMissing = quoted is null;
                bubble.QuoteThumbnail = quoted?.Attachment?.Thumbnail;
            }
            return bubble;
        }

        public Guid LocalId { get; private init; }
        public bool IsDaySeparator { get; private init; }
        public string DayText { get; private set; } = string.Empty;
        /// <summary>Position in the list and day of the separator: <see cref="ChatMessage.OrderUtc"/>.</summary>
        public DateTime OrderUtc { get; private init; }
        public bool IsOutgoing { get; private init; }
        public bool IsIncoming => !IsOutgoing && !IsNotice && !IsDaySeparator;
        public bool IsMessage => !IsNotice && !IsDaySeparator;
        public bool IsNotice { get; private init; }
        public bool IsFile { get; private init; }
        public bool IsText => !IsFile && !IsNotice && !IsDaySeparator;

        public string Text { get => _text; private set => Set(ref _text, value); }
        public string NoticeText { get => _noticeText; private set => Set(ref _noticeText, value); }
        public string Time { get => _time; private set => Set(ref _time, value); }
        public string FileName { get; private set; } = string.Empty;
        public string FileSize { get; private set; } = string.Empty;
        public string FileIcon { get; private set; } = "file";
        public string? LocalPath { get; private set; }
        /// <summary>A photo or video: it opens in the viewer of NOX (see <see cref="ChatMedia"/>).</summary>
        public bool IsMedia { get; private set; }
        /// <summary>On this device in a folder of the user: "Show in folder". Not a photo kept, encrypted, by NOX.</summary>
        public bool HasFolder => IsSaved && LocalPath is not null;
        /// <summary>JPEG preview of a photo or video (decoded by the interface), null for the other files.</summary>
        public byte[]? Thumbnail { get; private set; }
        public bool HasThumbnail => Thumbnail is not null;
        public bool IsVideo => Thumbnail is not null && _mediaKind == "video";
        private string? _mediaKind;

        public ChatMessageStatus Status
        {
            get => _status;
            private set
            {
                if (!Set(ref _status, value)) return;
                Raise(nameof(IsSending)); Raise(nameof(IsSent)); Raise(nameof(IsFailed));
            }
        }

        public bool IsSending => IsOutgoing && _status == ChatMessageStatus.Sending;
        public bool IsSent => IsOutgoing && _status == ChatMessageStatus.Sent;
        public bool IsFailed => IsOutgoing && _status == ChatMessageStatus.Failed;
        public bool CanRetry { get => _canRetry; private set => Set(ref _canRetry, value); }
        /// <summary>Why an outgoing message failed (localized), shown under the bubble.</summary>
        public string StatusText { get => _statusGlyph; private set => Set(ref _statusGlyph, value); }

        /// <summary>"Reply" is offered: see <see cref="ChatQuote.CanQuote"/>.</summary>
        public bool CanReply { get => _canReply; private set => Set(ref _canReply, value); }

        /// <summary>Id of the message this one replies to, null when it is not a reply.</summary>
        public Guid? QuotedId { get; private set; }
        public bool HasQuote => QuotedId is not null;
        /// <summary>The original is not on this device: only the extract sent with the reply can be shown.</summary>
        public bool QuoteMissing { get; private set; }
        public string QuoteAuthor { get; private set; } = string.Empty;
        public string QuoteText { get; private set; } = string.Empty;
        /// <summary>Icon of the quoted file, null for a text.</summary>
        public string? QuoteIcon { get; private set; }
        /// <summary>The quoted file is shown with its icon (a photo or video with a preview shows that instead).</summary>
        public bool QuoteHasIcon => QuoteIcon is not null && QuoteThumbnail is null;
        public byte[]? QuoteThumbnail { get; private set; }
        public bool QuoteHasThumbnail => QuoteThumbnail is not null;

        /// <summary>Set for a moment on the message reached from a quote.</summary>
        public bool IsHighlighted { get => _highlighted; set => Set(ref _highlighted, value); }

        public BubbleAttachmentState AttachmentState
        {
            get => _attachmentState;
            set
            {
                if (!Set(ref _attachmentState, value)) return;
                Raise(nameof(CanDownload)); Raise(nameof(IsTransferring)); Raise(nameof(IsSaved)); Raise(nameof(IsExpired)); Raise(nameof(HasFolder));
            }
        }

        public bool CanDownload => _attachmentState == BubbleAttachmentState.Available;
        public bool IsTransferring => _attachmentState == BubbleAttachmentState.Transferring;
        public bool IsSaved => _attachmentState == BubbleAttachmentState.Saved;
        public bool IsExpired => _attachmentState == BubbleAttachmentState.Expired;
        public int Progress { get => _progress; set { if (Set(ref _progress, value)) ProgressText = value + "%"; } }
        public string ProgressText { get => _progressText; private set => Set(ref _progressText, value); }

        public void Update(ChatMessage message)
        {
            Text = message.Text ?? string.Empty;
            NoticeText = message.Kind == ChatMessageKind.Notice ? ChatFormat.Notice(message) : string.Empty;
            Time = ChatFormat.Time(message.ShownAtUtc);
            Status = message.Status;
            CanRetry = IsOutgoing && message.Status == ChatMessageStatus.Failed;
            CanReply = ChatQuote.CanQuote(message);
            StatusText = message.Status == ChatMessageStatus.Failed ? ChatFormat.Notice(message) : string.Empty;

            if (message.ReplyTo is { } quote)
            {
                QuoteAuthor = ChatFormat.QuoteAuthor(quote, message.Conversation);
                QuoteText = ChatFormat.QuoteText(quote);
                QuoteIcon = ChatFormat.QuoteIconKey(quote);
                Raise(nameof(QuoteAuthor)); Raise(nameof(QuoteText)); Raise(nameof(QuoteIcon));
            }

            if (message.Attachment is { } attachment)
            {
                FileName = ChatFormat.FileNames(attachment.FileName, attachment.FileCount);
                FileSize = ChatFormat.FileSize(attachment.Size);
                FileIcon = ChatFormat.FileIconKey(attachment.FileName);
                LocalPath = attachment.LocalPath;
                IsMedia = ChatMedia.IsMedia(message);
                Raise(nameof(FileName)); Raise(nameof(FileSize)); Raise(nameof(FileIcon)); Raise(nameof(LocalPath)); Raise(nameof(IsMedia)); Raise(nameof(HasFolder));
                if (!ReferenceEquals(Thumbnail, attachment.Thumbnail) || _mediaKind != attachment.MediaKind)
                {
                    Thumbnail = attachment.Thumbnail;
                    _mediaKind = attachment.MediaKind;
                    Raise(nameof(Thumbnail)); Raise(nameof(HasThumbnail)); Raise(nameof(IsVideo));
                }
                bool expired = message.Status == ChatMessageStatus.Expired ||
                    (!IsOutgoing && message.Status == ChatMessageStatus.Received && attachment.ExpiresAtUtc < DateTime.UtcNow);
                AttachmentState = IsOutgoing
                    ? message.Status == ChatMessageStatus.Sending ? BubbleAttachmentState.Transferring : BubbleAttachmentState.Saved
                    : message.Status == ChatMessageStatus.Downloaded && attachment.IsOnDevice ? BubbleAttachmentState.Saved
                    : expired ? BubbleAttachmentState.Expired
                    : AttachmentState == BubbleAttachmentState.Transferring ? BubbleAttachmentState.Transferring
                    : BubbleAttachmentState.Available;
            }
        }

        /// <summary>Texts that depend on the language (after a language change).</summary>
        public void Relocalize(ChatMessage? message)
        {
            if (IsDaySeparator) DayText = ChatFormat.Day(OrderUtc);
            if (message is not null) Update(message);
            Raise(nameof(DayText));
        }
    }

    /// <summary>Builds the list of bubbles of a conversation with a separator at every new day.</summary>
    public static class ChatTimeline
    {
        public static List<ChatBubble> Build(IEnumerable<ChatMessage> messages)
        {
            var result = new List<ChatBubble>();
            List<ChatMessage> visible = messages.Where(message => message.IsVisible).ToList();
            var quotable = new Dictionary<Guid, ChatMessage>();
            if (visible.Exists(message => message.ReplyTo is not null))
                foreach (ChatMessage message in visible.Where(message => message.Kind != ChatMessageKind.Notice))
                    quotable[message.LocalId] = message;
            DateTime? day = null;
            foreach (ChatMessage message in visible)
            {
                DateTime localDay = ChatFormat.Local(message.OrderUtc).Date;
                if (day != localDay)
                {
                    result.Add(ChatBubble.DaySeparator(message.OrderUtc));
                    day = localDay;
                }
                result.Add(ChatBubble.For(message, message.ReplyTo is { } quote ? quotable.GetValueOrDefault(quote.MessageId) : null));
            }
            return result;
        }

        /// <summary>Whether a message placed at <paramref name="utc"/> (its OrderUtc) needs a new separator after <paramref name="previous"/>.</summary>
        public static bool NeedsSeparator(ChatBubble? previous, DateTime utc) =>
            previous is null || ChatFormat.Local(previous.OrderUtc).Date != ChatFormat.Local(utc).Date;
    }
}
