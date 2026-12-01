namespace Client.Core.Chat
{
    /// <summary>JPEG preview of a photo or video and what it shows ("image" or "video").</summary>
    public sealed record ChatThumbnail(byte[] Jpeg, string MediaKind);

    /// <summary>
    /// Previews of the photos and videos sent in the chat. The picture is made by the sender's device (each interface
    /// sets <see cref="Provider"/> with the tools of its system) and travels inside the encrypted message: the server
    /// never sees it. The recipient only accepts small JPEG files.
    /// </summary>
    public static class ChatThumbnails
    {
        /// <summary>Longest side of the preview, in pixels.</summary>
        public const int MaximumSide = 320;
        /// <summary>Largest preview accepted (it must fit, base64, in a message of 64 KB).</summary>
        public const int MaximumBytes = 24 * 1024;

        private static readonly TimeSpan Timeout = TimeSpan.FromSeconds(15);

        /// <summary>Makes the JPEG preview of the file at the given path ("image" or "video"); null when it cannot.</summary>
        public static Func<string, string, byte[]?>? Provider { get; set; }

        /// <summary>"image" or "video" for the files that get a preview, from the extension.</summary>
        public static string? MediaKindOf(string fileName) => ChatFormat.FileIconKey(fileName) switch
        {
            "image" => "image",
            "video" => "video",
            _ => null
        };

        /// <summary>A JPEG file of an acceptable size.</summary>
        public static bool IsValid(byte[]? jpeg) =>
            jpeg is { Length: > 3 and <= MaximumBytes } && jpeg[0] == 0xFF && jpeg[1] == 0xD8 && jpeg[2] == 0xFF;

        /// <summary>Preview of <paramref name="path"/>, or null (not a photo/video, no provider, error, too slow).</summary>
        public static async Task<ChatThumbnail?> CreateAsync(string path)
        {
            if (MediaKindOf(path) is not { } kind || Provider is not { } provider)
                return null;
            try
            {
                byte[]? jpeg = await Task.Run(() => provider(path, kind)).WaitAsync(Timeout);
                return IsValid(jpeg) ? new ChatThumbnail(jpeg!, kind) : null;
            }
            catch (Exception)
            {
                return null;
            }
        }
    }
}
