namespace Client.Core.Chat
{
    /// <summary>
    /// Photos and videos of the chat: the files NOX keeps in its media folder (<see cref="ChatMediaStore"/>) and shows in
    /// its viewer. Every other file is saved where the user chooses.
    /// </summary>
    public static class ChatMedia
    {
        public const string Image = "image", Video = "video";

        /// <summary>"image" or "video" for the files the viewer is for, from the extension; null for the others.</summary>
        public static string? KindOf(string fileName) => Path.GetExtension(fileName).ToLowerInvariant() switch
        {
            ".svg" or ".ico" => null, // drawings and icons, not photos: the image decoders do not read them
            ".m4v" => Video,
            _ => ChatThumbnails.MediaKindOf(fileName)
        };

        /// <summary>A photo or video message: decided by its first file, the only name known before the download.</summary>
        public static bool IsMedia(ChatMessage message) =>
            message is { Kind: ChatMessageKind.File, Attachment: { } attachment } && KindOf(attachment.FileName) is not null;

        /// <summary>The files of a photo or video message on this device, saved by any version of NOX.</summary>
        public static IReadOnlyList<ChatMediaFile> FilesOf(ChatMessage message) =>
            !IsMedia(message) ? []
            : message.Attachment!.Media is { Count: > 0 } files ? files
            : message.Attachment.LocalPath is { } path
                ? [new ChatMediaFile { FileName = Path.GetFileName(path), Size = message.Attachment.FileCount == 1 ? message.Attachment.Size : 0, LocalPath = path }]
                : [];

        /// <summary>
        /// What the viewer goes through in a conversation, oldest first: every file, still on this device, of the photo and
        /// video messages.
        /// </summary>
        public static List<ChatMediaItem> Gallery(ChatConversation conversation, ChatMediaStore store) =>
            conversation.Messages.Where(message => message.IsVisible)
                .SelectMany(message => FilesOf(message).Select(file => new ChatMediaItem(message, file)))
                .Where(item => store.Exists(item.File))
                .ToList();
    }

    /// <summary>One photo, video (or other file sent along with them) shown by the viewer.</summary>
    public sealed record ChatMediaItem(ChatMessage Message, ChatMediaFile File)
    {
        /// <summary>"image", "video", or null: the viewer shows only its name.</summary>
        public string? Kind => ChatMedia.KindOf(File.FileName);

        /// <summary>"You · 24/12/26 14:05 · 2.3 MB".</summary>
        public string Details
        {
            get
            {
                string author = Message.Direction == ChatDirection.Outgoing ? Texts.T("ChatYou") : Message.Conversation;
                string text = $"{author} · {ChatFormat.Day(Message.ShownAtUtc)}, {ChatFormat.Time(Message.ShownAtUtc)}";
                return File.Size > 0 ? $"{text} · {ChatFormat.FileSize(File.Size)}" : text;
            }
        }
    }

    /// <summary>
    /// Zoom and position of the photo in the viewer. The photo is centred; at <see cref="Zoom"/> 1 it fits the window (a
    /// small one keeps its size). <see cref="X"/> and <see cref="Y"/> move its centre, never past its edges.
    /// </summary>
    public sealed class ViewerZoom
    {
        public const double Maximum = 8;
        private const double Step = 1.2;
        private double _viewWidth = 1, _viewHeight = 1, _width = 1, _height = 1;

        public double Zoom { get; private set; } = 1;
        public double X { get; private set; }
        public double Y { get; private set; }
        public bool IsZoomed => Zoom > 1.001;

        /// <param name="width">Size of the photo when it fits the view.</param>
        public void SetSizes(double viewWidth, double viewHeight, double width, double height)
        {
            (_viewWidth, _viewHeight, _width, _height) = (Math.Max(1, viewWidth), Math.Max(1, viewHeight), Math.Max(1, width), Math.Max(1, height));
            Clamp();
        }

        public void Reset() => (Zoom, X, Y) = (1, 0, 0);

        /// <summary>Notches of the wheel, or steps of the keyboard; the point (from the centre of the view) stays still.</summary>
        public void ZoomBy(double steps, double pointX = 0, double pointY = 0) => ZoomTo(Zoom * Math.Pow(Step, steps), pointX, pointY);

        /// <summary>Double click: closer on that point, or back to the whole photo.</summary>
        public void Toggle(double pointX, double pointY) => ZoomTo(IsZoomed ? 1 : 2.5, pointX, pointY);

        public void ZoomTo(double zoom, double pointX = 0, double pointY = 0)
        {
            zoom = Math.Clamp(zoom, 1, Maximum);
            double ratio = zoom / Zoom;
            X = pointX - (pointX - X) * ratio;
            Y = pointY - (pointY - Y) * ratio;
            Zoom = zoom;
            Clamp();
        }

        public void MoveBy(double x, double y)
        {
            X += x;
            Y += y;
            Clamp();
        }

        private void Clamp()
        {
            double spareX = Math.Max(0, (_width * Zoom - _viewWidth) / 2), spareY = Math.Max(0, (_height * Zoom - _viewHeight) / 2);
            X = Math.Clamp(X, -spareX, spareX);
            Y = Math.Clamp(Y, -spareY, spareY);
        }
    }
}
