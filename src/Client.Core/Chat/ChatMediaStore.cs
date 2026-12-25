using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using CryptoEngine.Interfaces;
using CryptoEngine.Models;
using CryptoEngine.Services;

namespace Client.Core.Chat
{
    /// <summary>
    /// The photos and videos received in the chat, kept by NOX on this device in
    /// <c>&lt;LocalApplicationData&gt;/NOX/Media/&lt;server&gt;/&lt;username&gt;/&lt;conversation&gt;/&lt;file&gt;.noxmedia</c>.
    /// <para>
    /// The files stay encrypted as they came from the server (ZKTF, AES-256-GCM); the key of each one is only in the
    /// chat archive, itself encrypted. Every conversation has its own folder, whose name is an HMAC of the username: the
    /// folders do not tell who the user writes to, nor what was received. A photo is decrypted in memory; a video, which
    /// the player of the system reads from a file, into a temporary file deleted when it is closed.
    /// </para>
    /// </summary>
    public sealed partial class ChatMediaStore
    {
        public const string FolderKeyInfo = "NOX-LOCAL-MEDIA-FOLDERS-V1";
        public const string FileExtension = ".noxmedia";
        private const string PartialExtension = ".part";
        private const string PlaybackFolder = ".playing";
        private const int BufferSize = 64 * 1024;
        /// <summary>Automatic downloads and videos being opened leave at least this much space on the disk.</summary>
        public const long FreeSpaceReserve = 1024L * 1024 * 1024;

        private readonly byte[] _folderKey;
        private readonly IFileContentEncryptionService _encryption = new FileContentEncryptionService(new AesGcmSymmetricService());

        public ChatMediaStore(string directory, byte[] folderKey)
        {
            DirectoryPath = directory;
            _folderKey = (byte[])folderKey.Clone();
        }

        /// <summary>Folder of the account: one folder per conversation inside.</summary>
        public string DirectoryPath { get; }

        /// <summary>Beside the chat archives: "Media" in place of "Chats", then server and username as there.</summary>
        public static string DefaultPath(string serverUrl, string username, string? baseDirectory = null)
        {
            string archive = ChatStore.DefaultPath(serverUrl, username, baseDirectory);
            return Path.Combine(
                Path.GetDirectoryName(ChatStore.DefaultDirectory(baseDirectory))!, "Media",
                Path.GetFileName(Path.GetDirectoryName(archive))!, Path.GetFileNameWithoutExtension(archive));
        }

        public static byte[] DeriveFolderKey(byte[] payloadKey) =>
            new HkdfService().DeriveKey(payloadKey, FolderKeyInfo, 32);

        /// <summary>Name of the folder of a conversation (usernames are case-insensitive).</summary>
        public string FolderName(string conversation) =>
            Convert.ToHexStringLower(HMACSHA256.HashData(_folderKey, Encoding.UTF8.GetBytes(conversation.Trim().ToLowerInvariant())))[..32];

        /// <summary>
        /// Keeps a file that arrives encrypted from the server. The content is written as it is, and decrypted meanwhile
        /// only to check it: a file changed on the way is refused (<see cref="AuthenticationTagMismatchException"/>).
        /// </summary>
        public async Task<ChatMediaFile> AddAsync(string conversation, Stream encrypted, byte[] fileKey, FileMetadata metadata, CancellationToken cancellationToken = default)
        {
            string folder = Path.Combine(DirectoryPath, FolderName(conversation));
            Directory.CreateDirectory(folder);
            string name = Guid.NewGuid().ToString("N") + FileExtension;
            string path = Path.Combine(folder, name), partial = path + PartialExtension;
            try
            {
                await using (var output = new FileStream(partial, FileMode.CreateNew, FileAccess.Write, FileShare.None, BufferSize, useAsync: true))
                {
                    var checkedContent = new CountingStream();
                    await _encryption.DecryptAsync(new CopyingReadStream(encrypted, output), checkedContent, fileKey, cancellationToken);
                    if (checkedContent.Count != metadata.PlaintextLength)
                        throw new AuthenticationTagMismatchException("The length of the file differs from its authenticated metadata.");
                    output.Flush(flushToDisk: true);
                }
                File.Move(partial, path);
            }
            catch
            {
                TryDelete(partial);
                throw;
            }
            return new ChatMediaFile
            {
                FileName = Path.GetFileName(metadata.OriginalFileName) is { Length: > 0 } fileName ? fileName : "file",
                Size = metadata.PlaintextLength,
                StoredName = Path.GetFileName(folder) + "/" + name,
                Key = (byte[])fileKey.Clone()
            };
        }

        /// <summary>The file is on this device (the user may have moved a sent one, or deleted the folder).</summary>
        public bool Exists(ChatMediaFile file) => PathOf(file) is { } path && File.Exists(path);

        /// <summary>The whole file in clear, in memory: for photos.</summary>
        public async Task<byte[]> ReadAsync(ChatMediaFile file, CancellationToken cancellationToken = default)
        {
            var content = new MemoryStream(checked((int)Math.Clamp(file.Size, 0, Array.MaxLength)));
            await DecryptToAsync(file, content, cancellationToken);
            return content.Length == content.Capacity ? content.GetBuffer() : content.ToArray();
        }

        /// <summary>Saves a copy in clear where the user chose, replacing the file only once the copy is complete.</summary>
        public async Task CopyToAsync(ChatMediaFile file, string destination, CancellationToken cancellationToken = default)
        {
            // "Save a copy" of a sent file over the file itself: nothing to do.
            if (file.LocalPath is { } source && string.Equals(Path.GetFullPath(source), Path.GetFullPath(destination), StringComparison.OrdinalIgnoreCase))
                return;
            string partial = destination + "." + Guid.NewGuid().ToString("N")[..8] + PartialExtension;
            try
            {
                await using (var output = new FileStream(partial, FileMode.CreateNew, FileAccess.Write, FileShare.None, BufferSize, useAsync: true))
                    await DecryptToAsync(file, output, cancellationToken);
                File.Move(partial, destination, overwrite: true);
            }
            catch
            {
                TryDelete(partial);
                throw;
            }
        }

        /// <summary>
        /// A path the player of the system can read: the user's own file, or a temporary copy in clear that
        /// <see cref="ClosePlayback"/> deletes.
        /// </summary>
        public async Task<string> OpenForPlaybackAsync(ChatMediaFile file, CancellationToken cancellationToken = default)
        {
            if (file.LocalPath is { } own)
                return File.Exists(own) ? own : throw new FileNotFoundException(null, own);
            if (!HasRoomFor(file.Size))
                throw new IOException(Texts.T("MediaNotEnoughSpace"));

            string folder = Path.Combine(DirectoryPath, PlaybackFolder);
            if (OperatingSystem.IsWindows()) Directory.CreateDirectory(folder);
            else Directory.CreateDirectory(folder, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
            // The players recognize the format from the extension: a known one, nothing else of the name.
            string extension = ChatMedia.KindOf(file.FileName) is null ? string.Empty : Path.GetExtension(file.FileName).ToLowerInvariant();
            string path = Path.Combine(folder, Guid.NewGuid().ToString("N") + extension);
            try
            {
                await using var output = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None, BufferSize, useAsync: true);
                await DecryptToAsync(file, output, cancellationToken);
            }
            catch
            {
                TryDelete(path);
                throw;
            }
            return path;
        }

        /// <summary>Deletes the temporary copy of a video. False when the player still holds it: try again shortly.</summary>
        public bool ClosePlayback(string path) =>
            !string.Equals(Path.GetDirectoryName(path), Path.Combine(DirectoryPath, PlaybackFolder), StringComparison.Ordinal) || TryDelete(path);

        /// <summary>Removes what a crash may have left: videos in clear and downloads cut short.</summary>
        public void DeleteLeftovers()
        {
            try
            {
                string playback = Path.Combine(DirectoryPath, PlaybackFolder);
                if (Directory.Exists(playback))
                    foreach (string file in Directory.EnumerateFiles(playback))
                        TryDelete(file);
                if (Directory.Exists(DirectoryPath))
                    foreach (string file in Directory.EnumerateFiles(DirectoryPath, "*" + FileExtension + PartialExtension, SearchOption.AllDirectories))
                        TryDelete(file);
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
        }

        /// <summary>Deletes copies kept by NOX; the user's own files are never touched.</summary>
        public void Delete(IEnumerable<ChatMediaFile> files)
        {
            var folders = new HashSet<string>();
            foreach (ChatMediaFile file in files)
                if (StoredPath(file) is { } path)
                {
                    TryDelete(path);
                    folders.Add(Path.GetDirectoryName(path)!);
                }
            foreach (string folder in folders)
                try
                {
                    if (Directory.Exists(folder) && !Directory.EnumerateFileSystemEntries(folder).Any())
                        Directory.Delete(folder);
                }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
        }

        /// <summary>Files kept for this account and the space they take.</summary>
        public (int Files, long Bytes) Usage()
        {
            int files = 0;
            long bytes = 0;
            try
            {
                if (Directory.Exists(DirectoryPath))
                    foreach (FileInfo file in new DirectoryInfo(DirectoryPath).EnumerateFiles("*" + FileExtension, SearchOption.AllDirectories))
                    {
                        files++;
                        bytes += file.Length;
                    }
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
            return (files, bytes);
        }

        /// <summary>The disk of the media folder can take a file of this size and keep <see cref="FreeSpaceReserve"/>.</summary>
        public bool HasRoomFor(long size)
        {
            try
            {
                Directory.CreateDirectory(DirectoryPath);
                return new DriveInfo(DirectoryPath).AvailableFreeSpace - FreeSpaceReserve > size;
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or ArgumentException)
            {
                return true; // unknown (e.g. a network folder): the copy itself tells
            }
        }

        // ------------------------------------------------------------------ files

        private async Task DecryptToAsync(ChatMediaFile file, Stream output, CancellationToken cancellationToken)
        {
            string path = PathOf(file) ?? throw new FileNotFoundException();
            await using var input = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, BufferSize, useAsync: true);
            if (file.StoredName is null)
            {
                await input.CopyToAsync(output, cancellationToken);
                return;
            }
            var counted = new CountingStream(output);
            await Task.Run(() => _encryption.DecryptAsync(input, counted, file.Key!, cancellationToken), cancellationToken);
            if (counted.Count != file.Size)
                throw new AuthenticationTagMismatchException("The stored file was cut.");
        }

        private string? PathOf(ChatMediaFile file) => file.StoredName is null ? file.LocalPath : StoredPath(file);

        /// <summary>Path of a copy kept by NOX; null for the user's files, or for a name this class did not make.</summary>
        private string? StoredPath(ChatMediaFile file) =>
            file.StoredName is { } name && file.Key is not null && StoredNamePattern().IsMatch(name)
                ? Path.Combine(DirectoryPath, name[..32], name[33..])
                : null;

        [GeneratedRegex(@"\A[0-9a-f]{32}/[0-9a-f]{32}\.noxmedia\z")]
        private static partial Regex StoredNamePattern();

        private static bool TryDelete(string path)
        {
            try
            {
                File.Delete(path);
                return true;
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                return false;
            }
        }

        /// <summary>Counts what is written, passing it on to another stream or to nobody.</summary>
        private sealed class CountingStream(Stream? inner = null) : Stream
        {
            public long Count { get; private set; }
            public override bool CanRead => false;
            public override bool CanSeek => false;
            public override bool CanWrite => true;
            public override long Length => Count;
            public override long Position { get => Count; set => throw new NotSupportedException(); }

            public override void Write(byte[] buffer, int offset, int count)
            {
                inner?.Write(buffer, offset, count);
                Count += count;
            }

            public override async ValueTask WriteAsync(ReadOnlyMemory<byte> buffer, CancellationToken cancellationToken = default)
            {
                if (inner is not null) await inner.WriteAsync(buffer, cancellationToken).ConfigureAwait(false);
                Count += buffer.Length;
            }

            public override void Flush() => inner?.Flush();
            public override int Read(byte[] buffer, int offset, int count) => throw new NotSupportedException();
            public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
            public override void SetLength(long value) => throw new NotSupportedException();
        }

        /// <summary>Writes to a file everything that is read through it.</summary>
        private sealed class CopyingReadStream(Stream inner, Stream copy) : Stream
        {
            public override bool CanRead => true;
            public override bool CanSeek => false;
            public override bool CanWrite => false;
            public override long Length => throw new NotSupportedException();
            public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }

            public override int Read(byte[] buffer, int offset, int count)
            {
                int read = inner.Read(buffer, offset, count);
                copy.Write(buffer, offset, read);
                return read;
            }

            public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default)
            {
                int read = await inner.ReadAsync(buffer, cancellationToken).ConfigureAwait(false);
                await copy.WriteAsync(buffer[..read], cancellationToken).ConfigureAwait(false);
                return read;
            }

            public override void Flush() { }
            public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
            public override void SetLength(long value) => throw new NotSupportedException();
            public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
        }
    }
}
