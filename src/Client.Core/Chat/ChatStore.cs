using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using CryptoEngine.Services;

namespace Client.Core.Chat
{
    /// <summary>The file does not belong to this account and password (key check failed).</summary>
    public sealed class ChatStoreKeyException : Exception
    {
        public ChatStoreKeyException() : base(Texts.T("ChatArchiveWrongKey")) { }
    }

    /// <summary>Not a NOX chat archive, or a version this client cannot read.</summary>
    public sealed class ChatStoreFormatException : Exception
    {
        public ChatStoreFormatException() : base(Texts.T("ChatArchiveInvalidFile")) { }
    }

    public record ChatImportResult(int Conversations, int Messages, string BackupPath);

    /// <summary>
    /// Local, encrypted chat history of one account on one device. Never uploaded: it lives in
    /// <c>&lt;LocalApplicationData&gt;/NOX/Chats/&lt;server&gt;/&lt;username&gt;.noxchat</c>.
    /// <para>
    /// Append-only journal, robust to crashes. Header: "NOXCHAT1", version (1 byte), random StoreId (16 bytes),
    /// key check = AES-GCM(StoreKey, "NOX-CHAT-KEYCHECK"). Each record: int32 length ‖ AES-GCM(StoreKey, JSON,
    /// AD = StoreId ‖ int64 sequence number). A truncated last record (crash while writing) is dropped. On load
    /// every record is replayed; when most records are obsolete the file is rewritten (compaction) and replaced.
    /// </para>
    /// StoreKey = HKDF(Argon2 vault key, "NOX-LOCAL-CHAT-STORE-V1"): the password derivation does not change.
    /// </summary>
    public sealed class ChatStore : IDisposable
    {
        public const string StoreKeyInfo = "NOX-LOCAL-CHAT-STORE-V1";
        public const string FileExtension = ".noxchat";
        private static readonly byte[] Magic = "NOXCHAT1"u8.ToArray();
        private static readonly byte[] KeyCheckPlaintext = "NOX-CHAT-KEYCHECK"u8.ToArray();
        private const byte FormatVersion = 1;
        private const int StoreIdLength = 16;
        private const int MaximumRecordLength = 16 * 1024 * 1024;
        private const int MinimumRecordsBeforeCompaction = 500;
        private const long StartupGarbageLimit = 5L * 1024 * 1024;
        private static readonly TimeSpan SeenRetention = TimeSpan.FromDays(60);

        private static readonly JsonSerializerOptions JsonOptions = new()
        {
            PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
            DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
            Converters = { new JsonStringEnumConverter() }
        };

        private readonly object _gate = new();
        private readonly AesGcmSymmetricService _aes = new();
        private readonly byte[] _storeKey;
        private readonly Dictionary<string, ChatConversation> _conversations = new(StringComparer.OrdinalIgnoreCase);
        private readonly Dictionary<Guid, ChatMessage> _messagesById = [];
        private readonly Dictionary<Guid, DateTime> _seenServerIds = [];
        private FileStream? _stream;
        private byte[] _storeId = [];
        private long _sequence;
        private long _recordCount;
        private int _batchDepth;
        private bool _batchDirty;
        private readonly bool _readOnly;

        private ChatStore(string path, byte[] storeKey, bool readOnly)
        {
            FilePath = path;
            _storeKey = (byte[])storeKey.Clone();
            _readOnly = readOnly;
        }

        public string FilePath { get; }

        /// <summary>Raised after every change of the history (on the thread that made it).</summary>
        public event Action? Changed;

        public static string DefaultDirectory(string? baseDirectory = null) =>
            Path.Combine(
                baseDirectory ?? Environment.GetFolderPath(
                    Environment.SpecialFolder.LocalApplicationData, Environment.SpecialFolderOption.Create),
                "NOX", "Chats");

        /// <summary>Path of the archive of <paramref name="username"/> on <paramref name="serverUrl"/>.</summary>
        public static string DefaultPath(string serverUrl, string username, string? baseDirectory = null)
        {
            string host = serverUrl;
            if (Uri.TryCreate(serverUrl, UriKind.Absolute, out Uri? uri))
                host = uri.IsDefaultPort ? uri.Host : $"{uri.Host}_{uri.Port}";
            return Path.Combine(DefaultDirectory(baseDirectory), SafeName(host), SafeName(username.Trim().ToLowerInvariant()) + FileExtension);
        }

        public static byte[] DeriveStoreKey(byte[] payloadKey) =>
            new HkdfService().DeriveKey(payloadKey, StoreKeyInfo, 32);

        /// <summary>
        /// Moves an archive that cannot be opened (another key, for example because the account was created again
        /// after the server's database was reset, or a damaged file) to <c>&lt;name&gt;.old-&lt;UTC time&gt;.noxchat</c>
        /// in the same folder, so that <see cref="Open"/> creates a new, empty archive. Nothing is deleted.
        /// Returns the new path of the old file.
        /// </summary>
        public static string SetAside(string path, DateTime? nowUtc = null)
        {
            string directory = Path.GetDirectoryName(path) ?? ".";
            string name = Path.GetFileNameWithoutExtension(path);
            string stamp = (nowUtc ?? DateTime.UtcNow).ToString("yyyyMMdd-HHmmss", System.Globalization.CultureInfo.InvariantCulture);
            string target = Path.Combine(directory, $"{name}.old-{stamp}{FileExtension}");
            for (int copy = 2; File.Exists(target); copy++)
                target = Path.Combine(directory, $"{name}.old-{stamp}-{copy}{FileExtension}");
            File.Move(path, target);
            return target;
        }

        /// <summary>Opens (or creates) the archive. Throws <see cref="ChatStoreKeyException"/> with another key.</summary>
        public static ChatStore Open(string path, byte[] storeKey)
        {
            var store = new ChatStore(path, storeKey, readOnly: false);
            try
            {
                store.Load();
                return store;
            }
            catch
            {
                store.Dispose();
                throw;
            }
        }

        public IReadOnlyList<ChatConversation> Conversations
        {
            get
            {
                lock (_gate)
                    return _conversations.Values.OrderByDescending(conversation => conversation.LastActivityUtc).ToList();
            }
        }

        public int MessageCount { get { lock (_gate) return _messagesById.Count; } }

        public long FileSize { get { lock (_gate) return _stream?.Length ?? new FileInfo(FilePath).Length; } }

        public ChatConversation? Find(string username)
        {
            lock (_gate)
                return _conversations.GetValueOrDefault(username.Trim());
        }

        public ChatMessage? FindMessage(Guid localId)
        {
            lock (_gate)
                return _messagesById.GetValueOrDefault(localId);
        }

        public bool HasMessage(Guid localId) { lock (_gate) return _messagesById.ContainsKey(localId); }

        /// <summary>True when a message with this server id was already processed (shown, or recorded as unreadable).</summary>
        public bool HasServerMessage(Guid serverId) { lock (_gate) return _seenServerIds.ContainsKey(serverId); }

        public ChatConversation EnsureConversation(string username, bool verified = false)
        {
            lock (_gate)
            {
                if (_conversations.TryGetValue(username.Trim(), out ChatConversation? existing))
                {
                    if (existing.Archived || (verified && !existing.Verified))
                    {
                        existing.Archived = false;
                        existing.Verified |= verified;
                        Append(Record.ForConversation(existing));
                    }
                    return existing;
                }

                var conversation = new ChatConversation
                {
                    Username = username.Trim(),
                    DisplayName = username.Trim(),
                    CreatedAtUtc = DateTime.UtcNow,
                    Verified = verified
                };
                Append(Record.ForConversation(conversation));
                // The archive keeps its own copy: hand out that one, so later changes reach the stored conversation.
                return _conversations.TryGetValue(conversation.Username, out ChatConversation? stored) ? stored : conversation;
            }
        }

        public void SaveConversation(ChatConversation conversation)
        {
            lock (_gate)
                Append(Record.ForConversation(conversation));
        }

        public void DeleteConversation(string username)
        {
            lock (_gate)
            {
                if (_conversations.TryGetValue(username.Trim(), out ChatConversation? conversation))
                    Append(new Record { T = "conv", Conversation = Copy(conversation), Deleted = true });
            }
        }

        public void ClearConversation(string username)
        {
            lock (_gate)
            {
                if (_conversations.ContainsKey(username.Trim()))
                    Append(new Record { T = "clear", Conv = username.Trim() });
            }
        }

        public void AddMessage(ChatMessage message)
        {
            lock (_gate)
            {
                if (_messagesById.ContainsKey(message.LocalId))
                    return;
                Append(new Record { T = "msg", Message = message.Clone() });
            }
        }

        /// <summary>Stores the current state of a message already in the archive (status, server id, local file…).</summary>
        public void UpdateMessage(ChatMessage message)
        {
            lock (_gate)
            {
                if (!_messagesById.ContainsKey(message.LocalId))
                    return;
                Append(new Record { T = "status", Message = message.Clone() });
            }
        }

        public void DeleteMessage(Guid localId)
        {
            lock (_gate)
            {
                if (_messagesById.TryGetValue(localId, out ChatMessage? message))
                    Append(new Record { T = "del", Conv = message.Conversation, Id = localId });
            }
        }

        public void MarkRead(string username, Guid lastMessageId)
        {
            lock (_gate)
            {
                if (_conversations.TryGetValue(username.Trim(), out ChatConversation? conversation) &&
                    conversation.LastReadMessageId != lastMessageId)
                    Append(new Record { T = "read", Conv = conversation.Username, Id = lastMessageId });
            }
        }

        /// <summary>Remembers a server message that produced no visible message (discarded): it is not processed twice.</summary>
        public void MarkServerMessageSeen(Guid serverId)
        {
            lock (_gate)
            {
                if (!_seenServerIds.ContainsKey(serverId))
                    Append(new Record { T = "seen", Id = serverId, At = DateTime.UtcNow });
            }
        }

        /// <summary>Groups several changes into one write to disk (one flush): used for a batch of incoming messages.</summary>
        public void Batch(Action changes)
        {
            lock (_gate)
            {
                _batchDepth++;
                try
                {
                    changes();
                }
                finally
                {
                    if (--_batchDepth == 0 && _batchDirty)
                    {
                        _batchDirty = false;
                        _stream?.Flush(flushToDisk: true);
                        CompactIfWasteful(startup: false);
                    }
                }
            }
            if (_batchDepth == 0)
                Changed?.Invoke();
        }

        /// <summary>Copies the encrypted archive (it opens only with the same account and password).</summary>
        public void ExportTo(string destinationPath)
        {
            lock (_gate)
            {
                FileStream stream = RequireStream();
                stream.Flush(flushToDisk: true);
                long position = stream.Position;
                try
                {
                    stream.Position = 0;
                    using var destination = new FileStream(destinationPath, FileMode.Create, FileAccess.Write, FileShare.None);
                    stream.CopyTo(destination);
                    destination.Flush(flushToDisk: true);
                }
                finally
                {
                    stream.Position = position;
                }
            }
        }

        /// <summary>
        /// Merges another archive of the same account (exported from here or from another device). The current file
        /// is first copied to "<c>.bak</c>". Messages already present (same id) are skipped.
        /// </summary>
        public ChatImportResult Import(string sourcePath)
        {
            if (Path.GetFullPath(sourcePath).Equals(Path.GetFullPath(FilePath), StringComparison.OrdinalIgnoreCase))
                throw new ChatStoreFormatException();

            using var source = new ChatStore(sourcePath, _storeKey, readOnly: true);
            source.Load(); // key check: another account or password gives ChatStoreKeyException

            string backup = FilePath + ".bak";
            ExportTo(backup);

            int conversations = 0, messages = 0;
            Batch(() =>
            {
                foreach (ChatConversation imported in source.Conversations)
                {
                    ChatConversation? local = Find(imported.Username);
                    if (local is null)
                    {
                        local = EnsureConversation(imported.Username, imported.Verified);
                        conversations++;
                    }
                    if (!local.Verified && local.UnverifiedIdentity is null && imported.UnverifiedIdentity is not null)
                    {
                        local = Find(imported.Username)!;
                        local.UnverifiedIdentity = imported.UnverifiedIdentity;
                        SaveConversation(local);
                    }
                    if (!local.Verified && !local.NeedsReverification && imported.NeedsReverification)
                    {
                        local = Find(imported.Username)!;
                        local.NeedsReverification = true;
                        SaveConversation(local);
                    }

                    foreach (ChatMessage message in imported.Messages)
                    {
                        if (HasMessage(message.LocalId) || (message.ServerId is Guid id && HasServerMessage(id)))
                            continue;
                        ChatMessage copy = message.Clone();
                        copy.Conversation = local.Username;
                        AddMessage(copy);
                        messages++;
                    }
                }

                lock (_gate)
                    foreach ((Guid id, DateTime at) in source._seenServerIds)
                        if (!_seenServerIds.ContainsKey(id))
                            Append(new Record { T = "seen", Id = id, At = at });
            });

            return new ChatImportResult(conversations, messages, backup);
        }

        /// <summary>Rewrites the file with only the current state and replaces it atomically.</summary>
        public void Compact()
        {
            lock (_gate)
                CompactCore();
        }

        public void Dispose()
        {
            lock (_gate)
            {
                _stream?.Flush(flushToDisk: true);
                _stream?.Dispose();
                _stream = null;
                CryptographicOperations.ZeroMemory(_storeKey);
            }
        }

        // ------------------------------------------------------------------ file

        private void Load()
        {
            string? directory = Path.GetDirectoryName(FilePath);
            if (!_readOnly && !string.IsNullOrEmpty(directory))
                Directory.CreateDirectory(directory);

            FileStream stream = _readOnly
                ? new FileStream(FilePath, FileMode.Open, FileAccess.Read, FileShare.Read)
                : new FileStream(FilePath, FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None);
            _stream = stream;

            if (stream.Length == 0)
            {
                if (_readOnly)
                    throw new ChatStoreFormatException();
                WriteHeader(stream, RandomNumberGenerator.GetBytes(StoreIdLength));
                _storeId = ReadHeader(stream);
                return;
            }

            _storeId = ReadHeader(stream);
            long lastGood = stream.Position;
            byte[] lengthBuffer = new byte[4];
            while (true)
            {
                if (!ReadExactly(stream, lengthBuffer))
                    break;
                int length = BinaryPrimitives.ReadInt32LittleEndian(lengthBuffer);
                if (length <= 28 || length > MaximumRecordLength)
                    break;
                byte[] blob = new byte[length];
                if (!ReadExactly(stream, blob))
                    break;

                Record? record;
                try
                {
                    byte[] json = _aes.Decrypt(blob, _storeKey, AssociatedData(_sequence + 1));
                    record = JsonSerializer.Deserialize<Record>(json, JsonOptions);
                }
                catch (Exception ex) when (ex is CryptographicException or JsonException or ArgumentException)
                {
                    break;
                }

                _sequence++;
                _recordCount++;
                if (record is not null)
                    Apply(record);
                lastGood = stream.Position;
            }

            if (_readOnly)
                return;

            // A record cut by a crash is dropped, so new records follow the last complete one.
            if (lastGood != stream.Length)
                stream.SetLength(lastGood);
            stream.Position = lastGood;
            CompactIfWasteful(startup: true);
        }

        private void WriteHeader(Stream stream, byte[] storeId)
        {
            byte[] keyCheck = _aes.Encrypt(KeyCheckPlaintext, _storeKey, storeId);
            stream.Write(Magic);
            stream.WriteByte(FormatVersion);
            stream.Write(storeId);
            Span<byte> length = stackalloc byte[4];
            BinaryPrimitives.WriteInt32LittleEndian(length, keyCheck.Length);
            stream.Write(length);
            stream.Write(keyCheck);
            stream.Flush();
        }

        private byte[] ReadHeader(Stream stream)
        {
            stream.Position = 0;
            byte[] magic = new byte[Magic.Length];
            if (!ReadExactly(stream, magic) || !magic.AsSpan().SequenceEqual(Magic))
                throw new ChatStoreFormatException();
            int version = stream.ReadByte();
            if (version != FormatVersion)
                throw new ChatStoreFormatException();
            byte[] storeId = new byte[StoreIdLength];
            byte[] lengthBuffer = new byte[4];
            if (!ReadExactly(stream, storeId) || !ReadExactly(stream, lengthBuffer))
                throw new ChatStoreFormatException();
            int keyCheckLength = BinaryPrimitives.ReadInt32LittleEndian(lengthBuffer);
            if (keyCheckLength is < 29 or > 1024)
                throw new ChatStoreFormatException();
            byte[] keyCheck = new byte[keyCheckLength];
            if (!ReadExactly(stream, keyCheck))
                throw new ChatStoreFormatException();
            try
            {
                if (!_aes.Decrypt(keyCheck, _storeKey, storeId).AsSpan().SequenceEqual(KeyCheckPlaintext))
                    throw new ChatStoreKeyException();
            }
            catch (CryptographicException)
            {
                throw new ChatStoreKeyException();
            }
            return storeId;
        }

        private byte[] AssociatedData(long sequence)
        {
            byte[] ad = new byte[StoreIdLength + 8];
            _storeId.CopyTo(ad, 0);
            BinaryPrimitives.WriteInt64LittleEndian(ad.AsSpan(StoreIdLength), sequence);
            return ad;
        }

        private void Append(Record record)
        {
            if (_readOnly)
                throw new InvalidOperationException("Read-only chat archive.");
            FileStream stream = RequireStream();
            WriteRecord(stream, record, ++_sequence);
            _recordCount++;
            Apply(record);

            if (_batchDepth > 0)
            {
                _batchDirty = true;
                return;
            }

            stream.Flush(flushToDisk: true);
            CompactIfWasteful(startup: false);
            Changed?.Invoke();
        }

        private void WriteRecord(Stream stream, Record record, long sequence)
        {
            byte[] json = JsonSerializer.SerializeToUtf8Bytes(record, JsonOptions);
            byte[] blob = _aes.Encrypt(json, _storeKey, AssociatedData(sequence));
            CryptographicOperations.ZeroMemory(json);
            Span<byte> length = stackalloc byte[4];
            BinaryPrimitives.WriteInt32LittleEndian(length, blob.Length);
            stream.Write(length);
            stream.Write(blob);
        }

        private FileStream RequireStream() => _stream ?? throw new ObjectDisposedException(nameof(ChatStore));

        private long LiveRecordCount() =>
            _conversations.Count + _messagesById.Count + _seenServerIds.Count +
            _conversations.Values.Count(conversation => conversation.LastReadMessageId is not null);

        private void CompactIfWasteful(bool startup)
        {
            long live = LiveRecordCount();
            bool wasteful = _recordCount >= MinimumRecordsBeforeCompaction && _recordCount > 2 * live;
            if (!wasteful && startup && _recordCount > 0 && _stream is not null)
            {
                double garbageShare = 1 - (double)live / _recordCount;
                wasteful = _stream.Length * garbageShare > StartupGarbageLimit;
            }
            if (wasteful)
                CompactCore();
        }

        private void CompactCore()
        {
            if (_readOnly)
                return;
            FileStream stream = RequireStream();
            string temporary = FilePath + ".tmp";
            byte[] newStoreId = RandomNumberGenerator.GetBytes(StoreIdLength);
            byte[] previousStoreId = _storeId;
            long count = 0;

            DateTime seenCutoff = DateTime.UtcNow - SeenRetention;
            foreach (Guid stale in _seenServerIds.Where(pair => pair.Value < seenCutoff && !_messagesById.Values.Any(m => m.ServerId == pair.Key))
                         .Select(pair => pair.Key).ToList())
                _seenServerIds.Remove(stale);

            try
            {
                using (var output = new FileStream(temporary, FileMode.Create, FileAccess.Write, FileShare.None))
                {
                    _storeId = newStoreId; // the records of the new file are bound to its own StoreId
                    WriteHeader(output, newStoreId);
                    foreach (ChatConversation conversation in _conversations.Values)
                    {
                        WriteRecord(output, Record.ForConversation(conversation), ++count);
                        foreach (ChatMessage message in conversation.Messages)
                            WriteRecord(output, new Record { T = "msg", Message = message }, ++count);
                        if (conversation.LastReadMessageId is Guid read)
                            WriteRecord(output, new Record { T = "read", Conv = conversation.Username, Id = read }, ++count);
                    }
                    var messageServerIds = _messagesById.Values.Where(message => message.Direction == ChatDirection.Incoming)
                        .Select(message => message.ServerId).OfType<Guid>().ToHashSet();
                    foreach ((Guid id, DateTime at) in _seenServerIds)
                        if (!messageServerIds.Contains(id))
                            WriteRecord(output, new Record { T = "seen", Id = id, At = at }, ++count);
                    output.Flush(flushToDisk: true);
                }

                stream.Dispose();
                _stream = null;
                File.Move(temporary, FilePath, overwrite: true);
            }
            catch
            {
                // The old file is untouched: keep using it.
                _storeId = previousStoreId;
                try { File.Delete(temporary); } catch (IOException) { }
                throw;
            }
            finally
            {
                _stream ??= new FileStream(FilePath, FileMode.Open, FileAccess.ReadWrite, FileShare.None);
            }

            _stream.Position = _stream.Length;
            _sequence = count;
            _recordCount = count;
        }

        private static bool ReadExactly(Stream stream, byte[] buffer)
        {
            int read = 0;
            while (read < buffer.Length)
            {
                int n = stream.Read(buffer, read, buffer.Length - read);
                if (n == 0)
                    return false;
                read += n;
            }
            return true;
        }

        private static string SafeName(string value)
        {
            var builder = new StringBuilder(value.Length);
            char[] invalid = Path.GetInvalidFileNameChars();
            foreach (char character in value)
                builder.Append(invalid.Contains(character) || character is ':' or '/' or '\\' ? '_' : character);
            string result = builder.ToString().Trim('.', ' ');
            return result.Length == 0 ? "_" : result;
        }

        // ------------------------------------------------------------------ state

        private void Apply(Record record)
        {
            switch (record.T)
            {
                case "conv" when record.Conversation is not null:
                {
                    ChatConversation data = record.Conversation;
                    if (record.Deleted)
                    {
                        if (_conversations.Remove(data.Username, out ChatConversation? removed))
                            foreach (ChatMessage message in removed.Messages)
                                _messagesById.Remove(message.LocalId);
                        break;
                    }

                    if (_conversations.TryGetValue(data.Username, out ChatConversation? existing))
                    {
                        existing.DisplayName = data.DisplayName;
                        existing.Archived = data.Archived;
                        existing.Verified = data.Verified;
                        existing.PendingIdentity = data.PendingIdentity;
                        existing.UnverifiedIdentity = data.UnverifiedIdentity;
                        existing.NeedsReverification = data.NeedsReverification;
                    }
                    else
                    {
                        _conversations[data.Username] = Copy(data);
                    }
                    break;
                }
                case "msg" when record.Message is not null:
                {
                    ChatMessage message = record.Message.Clone();
                    if (_messagesById.ContainsKey(message.LocalId))
                        break;
                    if (!_conversations.TryGetValue(message.Conversation, out ChatConversation? conversation))
                    {
                        conversation = new ChatConversation { Username = message.Conversation, DisplayName = message.Conversation, CreatedAtUtc = message.SentAtUtc };
                        _conversations[conversation.Username] = conversation;
                    }
                    message.Conversation = conversation.Username;
                    InsertOrdered(conversation.Messages, message);
                    _messagesById[message.LocalId] = message;
                    // Only incoming ids: the copy of a message sent to oneself must still be processed (its keys consumed).
                    if (message.Direction == ChatDirection.Incoming && message.ServerId is Guid serverId)
                        _seenServerIds[serverId] = message.ReceivedAtUtc ?? message.SentAtUtc;
                    break;
                }
                case "status" when record.Message is not null:
                {
                    if (!_messagesById.TryGetValue(record.Message.LocalId, out ChatMessage? message))
                        break;
                    ChatMessage update = record.Message;
                    message.Status = update.Status;
                    message.ServerId = update.ServerId;
                    message.Text = update.Text;
                    message.Attachment = update.Clone().Attachment;
                    message.NoticeKey = update.NoticeKey;
                    message.NoticeArgument = update.NoticeArgument;
                    message.ReceivedAtUtc = update.ReceivedAtUtc;
                    if (message.Direction == ChatDirection.Incoming && message.ServerId is Guid serverId)
                        _seenServerIds[serverId] = message.ReceivedAtUtc ?? message.SentAtUtc;
                    break;
                }
                case "read" when record.Conv is not null && record.Id is Guid read:
                    if (_conversations.TryGetValue(record.Conv, out ChatConversation? readConversation))
                        readConversation.LastReadMessageId = read;
                    break;
                case "del" when record.Id is Guid deleted:
                    if (_messagesById.Remove(deleted, out ChatMessage? deletedMessage) &&
                        _conversations.TryGetValue(deletedMessage.Conversation, out ChatConversation? owner))
                        owner.Messages.Remove(deletedMessage);
                    break;
                case "clear" when record.Conv is not null:
                    if (_conversations.TryGetValue(record.Conv, out ChatConversation? cleared))
                    {
                        foreach (ChatMessage message in cleared.Messages)
                            _messagesById.Remove(message.LocalId);
                        cleared.Messages.Clear();
                        cleared.LastReadMessageId = null;
                    }
                    break;
                case "seen" when record.Id is Guid seen:
                    _seenServerIds[seen] = record.At ?? DateTime.UtcNow;
                    break;
            }
        }

        /// <summary>Inserts by <see cref="ChatMessage.OrderUtc"/> (this device's clock); equal times keep the arrival order.</summary>
        private static void InsertOrdered(List<ChatMessage> messages, ChatMessage message)
        {
            int index = messages.Count;
            while (index > 0 && messages[index - 1].OrderUtc > message.OrderUtc)
                index--;
            messages.Insert(index, message);
        }

        private static ChatConversation Copy(ChatConversation conversation) => new()
        {
            Username = conversation.Username,
            DisplayName = conversation.DisplayName,
            CreatedAtUtc = conversation.CreatedAtUtc,
            Archived = conversation.Archived,
            Verified = conversation.Verified,
            PendingIdentity = conversation.PendingIdentity,
            UnverifiedIdentity = conversation.UnverifiedIdentity,
            NeedsReverification = conversation.NeedsReverification,
            LastReadMessageId = conversation.LastReadMessageId
        };

        private sealed class Record
        {
            /// <summary>conv, msg, status, read, del, clear, seen.</summary>
            public string T { get; set; } = string.Empty;
            public ChatConversation? Conversation { get; set; }
            public bool Deleted { get; set; }
            public ChatMessage? Message { get; set; }
            public string? Conv { get; set; }
            public Guid? Id { get; set; }
            public DateTime? At { get; set; }

            public static Record ForConversation(ChatConversation conversation) => new() { T = "conv", Conversation = Copy(conversation) };
        }
    }
}
