using Client.Core.Interfaces;
using Client.Core.Models;
using Client.Core.Services;
using CryptoEngine.Interfaces;
using CryptoEngine.Models;
using CryptoEngine.Services;
using Shared.DTO.Chat;
using Shared.DTO.Transfers;
using Shared.DTO.X3DH;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Client.Core.Chat
{
    public enum ChatUnavailableReason
    {
        /// <summary>The server is older than NOX 4.0.</summary>
        ServerOutdated,
        /// <summary>The other person still uses NOX 3.x (no ML-KEM keys).</summary>
        RecipientOutdated
    }

    public sealed class ChatUnavailableException : InvalidOperationException
    {
        public ChatUnavailableException(ChatUnavailableReason reason, string username)
            : base(reason == ChatUnavailableReason.ServerOutdated
                ? Texts.T("ServerDoesNotSupportChat")
                : Texts.T("RecipientMustUpdateNox", username))
        {
            Reason = reason;
            Username = username;
        }

        public ChatUnavailableReason Reason { get; }
        public string Username { get; }
    }

    /// <summary>The keys of the other person differ from the trusted ones: nothing is sent until they are verified.</summary>
    public sealed class ChatIdentityChangedException : InvalidOperationException
    {
        public ChatIdentityChangedException(string username) : base(Texts.T("ChatIdentityChanged", username)) => Username = username;
        public string Username { get; }
    }

    /// <summary>
    /// End-to-end encrypted 1-to-1 chat. Every message is a new PQXDH agreement (no ratchet): the sender takes a
    /// fresh bundle with an ML-KEM prekey, seals the padded JSON body and posts it to the server mailbox; the
    /// recipient downloads, verifies the sender identity, decrypts, stores the message in the local archive,
    /// removes the used one-time prekeys from the vault, saves the vault once per batch and only then confirms.
    /// <para>
    /// NOX 5.0: an identity is X25519 + Ed25519 + ML-DSA-65 (fingerprint V2). Messages are sent only with hybrid
    /// signatures (header version 3) and accepted only from NOX 5.0 senders; a message of NOX 4.x (version 2) or a file
    /// of NOX 3.x/4.x becomes a notice asking the sender to update.
    /// </para>
    /// </summary>
    public sealed class ChatService
    {
        public const int MaximumTextLength = 16000;
        public const int MaximumCiphertextBytes = 65536;
        public const int PendingBatchSize = 100;
        private static readonly TimeSpan CachedBundleLifetime = TimeSpan.FromMinutes(10);
        private static readonly TimeSpan AttachmentLifetime = TimeSpan.FromHours(24);
        private static readonly TimeSpan MaximumClockSkew = TimeSpan.FromMinutes(5);

        private static readonly JsonSerializerOptions BodyJson = new()
        {
            DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
            Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping
        };

        private readonly ApiClient _apiClient;
        private readonly VaultSession _vault;
        private readonly IPreKeyBootstrapService _preKeys;
        private readonly ChatTransferService _transfers;
        private readonly IPqxdhService _pqxdh;
        private readonly IPqxdhHeaderSerializer _headerSerializer = new PqxdhHeaderJsonSerializer();
        private readonly SemaphoreSlim _receiveGate = new(1, 1);
        private readonly Dictionary<string, (PreKeyBundleResponse Bundle, DateTime FetchedAtUtc)> _cachedBundles = new(StringComparer.OrdinalIgnoreCase);
        private readonly Dictionary<Guid, TransferProgress> _progress = [];
        private readonly Dictionary<Guid, IReadOnlyList<string>> _pendingUploads = [];
        private volatile bool _receiveAgain;

        public ChatService(ApiClient apiClient, VaultSession vault, ChatStore store, IPreKeyBootstrapService preKeys, ChatMediaStore? media = null)
        {
            Media = media ?? new ChatMediaStore(
                ChatMediaStore.DefaultPath(vault.Session.ServerUrl, vault.Session.Username), ChatMediaStore.DeriveFolderKey(vault.PayloadKey));
            _apiClient = apiClient;
            _vault = vault;
            Store = store;
            _preKeys = preKeys;
            _transfers = new ChatTransferService(apiClient);
            var keyPairs = new KeyPairService();
            _pqxdh = new PqxdhService(keyPairs, new HkdfService(), new MlKemService(), new AesGcmSymmetricService(), _headerSerializer);
        }

        public ChatStore Store { get; }

        /// <summary>Photos and videos received by this account, kept encrypted on this device.</summary>
        public ChatMediaStore Media { get; }

        /// <summary>
        /// Photos and videos are downloaded as they arrive (a setting of the interface). Only from verified contacts: the
        /// files of someone who wrote first wait for a click, as the reply waits for the fingerprint check.
        /// </summary>
        public bool AutoDownloadMedia { get; set; }

        public string Username => _vault.Session.Username;

        /// <summary>A message was added to a conversation (sent here, received, or a notice of NOX).</summary>
        public event Action<ChatConversation, ChatMessage>? MessageAdded;

        /// <summary>Status, server id or local file of a message changed.</summary>
        public event Action<ChatConversation, ChatMessage>? MessageUpdated;

        /// <summary>New messages to show (and notify), after a batch has been stored and confirmed.</summary>
        public event Action<IReadOnlyList<(ChatConversation Conversation, ChatMessage Message)>>? MessagesReceived;

        /// <summary>A download started or ended (see <see cref="IsDownloading"/>), also one started by NOX itself.</summary>
        public event Action<ChatConversation, ChatMessage>? DownloadStateChanged;

        /// <summary>A file downloaded by NOX itself was changed on the way: it was refused and removed from the server.</summary>
        public event Action<ChatConversation, ChatMessage>? TamperedMediaRefused;

        /// <summary>The identity keys of a contact changed: its messages are held until "Verify and accept".</summary>
        public event Action<ChatConversation>? IdentityChanged;

        /// <summary>A message could not be sent; the exception tells why (recipient or server without chat, identity…).</summary>
        public event Action<ChatConversation, ChatMessage, Exception>? DeliveryFailed;

        /// <summary>A message whose header names a sender different from the one known by the server was discarded.</summary>
        public event Action<string>? MessageRejected;

        public bool IsSelf(string username) => string.Equals(username.Trim(), Username, StringComparison.OrdinalIgnoreCase);

        public TransferProgress? GetProgress(Guid localId)
        {
            lock (_progress)
                return _progress.GetValueOrDefault(localId);
        }

        // ------------------------------------------------------------------ conversations

        /// <summary>
        /// Checks that <paramref name="username"/> can receive chat messages and returns its keys (identity and a
        /// claimed ML-KEM prekey). The bundle is kept for the first message, so no key is wasted.
        /// </summary>
        public async Task<PreKeyBundleResponse> CheckRecipientAsync(string username, CancellationToken cancellationToken = default)
        {
            PreKeyBundleResponse bundle = await FetchChatBundleAsync(username.Trim(), cancellationToken);
            lock (_cachedBundles)
                _cachedBundles[bundle.Username] = (bundle, DateTime.UtcNow);
            return bundle;
        }

        public ChatConversation OpenConversation(string username, bool verified)
        {
            ChatConversation conversation = Store.EnsureConversation(username, verified || IsSelf(username));
            return conversation;
        }

        public void MarkVerified(string username)
        {
            ChatConversation? conversation = Store.Find(username);
            if (conversation is null || (conversation.Verified && conversation.UnverifiedIdentity is null && !conversation.NeedsReverification))
                return;
            conversation.Verified = true;
            conversation.UnverifiedIdentity = null; // verified with the fingerprint dialog of "New chat"
            conversation.NeedsReverification = false;
            Store.SaveConversation(conversation);
            _ = DownloadPendingMediaAsync(); // its photos and videos no longer wait for a click
        }

        public void MarkRead(string username)
        {
            ChatConversation? conversation = Store.Find(username);
            if (conversation?.LastVisibleMessage is ChatMessage last)
                Store.MarkRead(conversation.Username, last.LocalId);
        }

        /// <summary>Fingerprint V2 (username, X25519, Ed25519, ML-DSA-65), 16 groups of 4 hexadecimal characters.</summary>
        public string Fingerprint(string username, byte[] x25519, byte[] ed25519, byte[] mlDsa) =>
            IdentityKeys.Fingerprint(username, x25519, ed25519, mlDsa);

        // ------------------------------------------------------------------ sending

        /// <param name="replyTo">Local id of the message of the same conversation this one replies to.</param>
        public async Task<ChatMessage> SendTextAsync(string username, string text, Guid? replyTo = null, CancellationToken cancellationToken = default)
        {
            if (string.IsNullOrWhiteSpace(text))
                throw new ArgumentException(Texts.T("ChatMessageEmpty"));
            if (text.Length > MaximumTextLength)
                throw new ArgumentException(Texts.T("ChatMessageTooLong", MaximumTextLength));

            ChatConversation conversation = OpenConversation(username, verified: false);
            var message = new ChatMessage
            {
                LocalId = Guid.NewGuid(),
                Conversation = conversation.Username,
                Direction = ChatDirection.Outgoing,
                Kind = ChatMessageKind.Text,
                Text = text,
                ReplyTo = QuoteOf(conversation, replyTo),
                SentAtUtc = DateTime.UtcNow,
                Status = ChatMessageStatus.Sending
            };
            Store.AddMessage(message);
            message = Store.FindMessage(message.LocalId)!;
            MessageAdded?.Invoke(conversation, message);
            await DeliverAsync(conversation, message, cancellationToken);
            return message;
        }

        /// <summary>Sends one or more files as one attachment (one transfer, one bubble).</summary>
        /// <param name="replyTo">Local id of the message of the same conversation this one replies to.</param>
        public async Task<ChatMessage> SendFilesAsync(string username, IReadOnlyList<string> paths, Guid? replyTo = null, CancellationToken cancellationToken = default)
        {
            if (paths.Count == 0)
                throw new ArgumentException(Texts.T("SelectAtLeastOneFile"));
            var files = paths.Select(path => new FileInfo(path)).ToList();
            ChatConversation conversation = OpenConversation(username, verified: false);
            var message = new ChatMessage
            {
                LocalId = Guid.NewGuid(),
                Conversation = conversation.Username,
                Direction = ChatDirection.Outgoing,
                Kind = ChatMessageKind.File,
                Attachment = new ChatAttachment
                {
                    FileName = files[0].Name,
                    Size = files.Sum(file => file.Length),
                    FileCount = files.Count,
                    LocalPath = files[0].FullName,
                    // Sent photos and videos stay where the user has them: the viewer reads them there.
                    Media = ChatMedia.KindOf(files[0].Name) is null ? null
                        : files.Select(file => new ChatMediaFile { FileName = file.Name, Size = file.Length, LocalPath = file.FullName }).ToList()
                },
                ReplyTo = QuoteOf(conversation, replyTo),
                SentAtUtc = DateTime.UtcNow,
                Status = ChatMessageStatus.Sending
            };
            lock (_pendingUploads)
                _pendingUploads[message.LocalId] = files.Select(file => file.FullName).ToList();
            Store.AddMessage(message);
            message = Store.FindMessage(message.LocalId)!;
            MessageAdded?.Invoke(conversation, message);

            // Preview of a photo or video, made on this device before the upload (the bubble shows it at once).
            if (await ChatThumbnails.CreateAsync(files[0].FullName) is { } thumbnail)
            {
                message.Attachment!.Thumbnail = thumbnail.Jpeg;
                message.Attachment.MediaKind = thumbnail.MediaKind;
                Store.UpdateMessage(message);
                MessageUpdated?.Invoke(conversation, message);
            }

            await DeliverAsync(conversation, message, cancellationToken);
            return message;
        }

        private ChatQuote? QuoteOf(ChatConversation conversation, Guid? localId) =>
            localId is Guid id && FindInConversation(conversation.Username, id) is { } original && ChatQuote.CanQuote(original)
                ? ChatQuote.Of(original, IsSelf(conversation.Username))
                : null;

        /// <summary>The message quoted by a reply, when it is on this device and shown.</summary>
        public ChatMessage? FindQuoted(ChatMessage reply) =>
            reply.ReplyTo is { } quote ? FindInConversation(reply.Conversation, quote.MessageId) : null;

        /// <summary>
        /// A quote only leads to the conversation it is in: an id that names a message of another one (nobody should
        /// know it) finds nothing.
        /// </summary>
        private ChatMessage? FindInConversation(string username, Guid localId) =>
            Store.FindMessage(localId) is { IsVisible: true } message && message.Kind != ChatMessageKind.Notice &&
            string.Equals(message.Conversation, username, StringComparison.OrdinalIgnoreCase)
                ? message
                : null;

        public async Task RetryAsync(Guid localId, CancellationToken cancellationToken = default)
        {
            ChatMessage? message = Store.FindMessage(localId);
            if (message is null || message.Direction != ChatDirection.Outgoing || message.Status != ChatMessageStatus.Failed)
                return;
            ChatConversation conversation = Store.Find(message.Conversation)!;
            message.Status = ChatMessageStatus.Sending;
            message.NoticeKey = null;
            message.NoticeArgument = null;
            Store.UpdateMessage(message);
            MessageUpdated?.Invoke(conversation, message);
            await DeliverAsync(conversation, message, cancellationToken);
        }

        private async Task DeliverAsync(ChatConversation conversation, ChatMessage message, CancellationToken cancellationToken)
        {
            try
            {
                if (message.Kind == ChatMessageKind.File && message.Attachment is { } attachment && attachment.TransferId == Guid.Empty)
                    await UploadAttachmentAsync(conversation, message, attachment, cancellationToken);

                PreKeyBundleResponse bundle = await TakeChatBundleAsync(conversation.Username, cancellationToken);
                PqxdhPreKeyBundle recipient = TransferKeyExchange.ToPqxdhBundle(bundle);
                UserKeyPayload vault = _vault.Vault;

                byte[] body = SerializeBody(BodyFor(message));
                byte[] padded = MessagePadding.Pad(body);
                PqxdhSealedMessage sealedMessage = _pqxdh.Seal(TransferKeyExchange.SenderInput(recipient, Username, vault), padded);
                CryptographicOperations.ZeroMemory(body);
                CryptographicOperations.ZeroMemory(padded);

                if (sealedMessage.Ciphertext.Length > MaximumCiphertextBytes)
                    throw new ArgumentException(Texts.T("ChatMessageTooLarge"));

                SendChatMessageResponse response = await _apiClient.SendChatMessageAsync(new SendChatMessageRequest
                {
                    RecipientUsername = bundle.Username,
                    Header = sealedMessage.SerializedHeader,
                    Ciphertext = sealedMessage.Ciphertext
                }, cancellationToken);

                message.Status = ChatMessageStatus.Sent;
                message.ServerId = response.MessageId;
                Store.UpdateMessage(message);
                lock (_pendingUploads)
                    _pendingUploads.Remove(message.LocalId);
                MessageUpdated?.Invoke(conversation, message);
            }
            catch (Exception ex) when (ex is not OperationCanceledException || !cancellationToken.IsCancellationRequested)
            {
                message.Status = ChatMessageStatus.Failed;
                (message.NoticeKey, message.NoticeArgument) = FailureNotice(ex, conversation.Username);
                Store.UpdateMessage(message);
                MessageUpdated?.Invoke(conversation, message);
                DeliveryFailed?.Invoke(conversation, message, ex);
            }
            finally
            {
                lock (_progress)
                    _progress.Remove(message.LocalId);
            }
        }

        private async Task UploadAttachmentAsync(ChatConversation conversation, ChatMessage message, ChatAttachment attachment, CancellationToken cancellationToken)
        {
            IReadOnlyList<string>? paths;
            lock (_pendingUploads)
                paths = _pendingUploads.GetValueOrDefault(message.LocalId);
            if (paths is null || paths.Any(path => !File.Exists(path)))
                throw new FileNotFoundException(Texts.T("ChatAttachmentNoLongerAvailable"));

            var progress = new TransferProgress(ChatTransferService.TotalUploadBytes(paths));
            lock (_progress)
                _progress[message.LocalId] = progress;

            // Attachments use the key agreement of the file transfers: PQXDH with hybrid signatures (header version 3).
            PreKeyBundleResponse bundle = await TransferKeyExchange.GetBundleAsync(_apiClient, conversation.Username, cancellationToken);
            EnsureTrustedIdentity(conversation, bundle.Username, bundle.X25519IdentityPublicKey, bundle.Ed25519IdentityPublicKey, bundle.MlDsaIdentityPublicKey);
            var created = await _transfers.UploadAsync(bundle, Username, _vault.Vault, paths, progress, cancellationToken);

            attachment.TransferId = created.TransferId;
            attachment.ExpiresAtUtc = created.ExpiresAtUtc;
            Store.UpdateMessage(message);
        }

        private async Task<PreKeyBundleResponse> TakeChatBundleAsync(string username, CancellationToken cancellationToken)
        {
            PreKeyBundleResponse? bundle = null;
            lock (_cachedBundles)
            {
                if (_cachedBundles.Remove(username, out var cached) && DateTime.UtcNow - cached.FetchedAtUtc < CachedBundleLifetime)
                    bundle = cached.Bundle;
            }

            bundle ??= await FetchChatBundleAsync(username, cancellationToken);
            ChatConversation conversation = Store.Find(username) ?? OpenConversation(username, verified: false);
            EnsureTrustedIdentity(conversation, bundle.Username, bundle.X25519IdentityPublicKey, bundle.Ed25519IdentityPublicKey, bundle.MlDsaIdentityPublicKey);
            return bundle;
        }

        /// <summary>A NOX 5.0 bundle (ML-DSA key and signatures), or <see cref="ChatUnavailableException"/>.</summary>
        private Task<PreKeyBundleResponse> FetchChatBundleAsync(string username, CancellationToken cancellationToken) =>
            TransferKeyExchange.GetBundleAsync(_apiClient, username, cancellationToken);

        /// <summary>
        /// Compares the keys from the server with the trusted contact (or with the own vault for oneself). A contact
        /// trusted by NOX 4.x (no ML-DSA key) is not enough: its fingerprint V2 must be compared first.
        /// </summary>
        private void EnsureTrustedIdentity(ChatConversation conversation, string username, byte[] x25519, byte[] ed25519, byte[]? mlDsa)
        {
            if (IsSelf(username))
            {
                if (!IsOwnIdentity(x25519, ed25519, mlDsa))
                    throw new InvalidOperationException(Texts.T("ThePublicKeysForYourAccountAlt"));
                return;
            }

            TrustedContact contact = FindContact(username) is { MlDsaIdentityPublicKey: not null } trusted
                ? trusted
                : throw new InvalidOperationException(Texts.T("CheckAndVerifyTheRecipientFirst"));
            if (IdentityKeys.Matches(contact, x25519, ed25519, mlDsa))
                return;

            SetPendingIdentity(conversation, username, x25519, ed25519, mlDsa!);
            throw new ChatIdentityChangedException(conversation.Username);
        }

        private bool IsOwnIdentity(byte[] x25519, byte[] ed25519, byte[]? mlDsa)
        {
            UserKeyPayload vault = _vault.Vault;
            return x25519.AsSpan().SequenceEqual(vault.X25519IdentityPublicKey) &&
                   ed25519.AsSpan().SequenceEqual(vault.Ed25519IdentityPublicKey) &&
                   mlDsa is not null && mlDsa.AsSpan().SequenceEqual(IdentityKeys.MlDsaPublicKey(vault));
        }

        private static bool SameIdentity(PendingIdentity? identity, byte[] x25519, byte[] ed25519, byte[] mlDsa) =>
            identity is not null &&
            identity.X25519IdentityPublicKey.AsSpan().SequenceEqual(x25519) &&
            identity.Ed25519IdentityPublicKey.AsSpan().SequenceEqual(ed25519) &&
            identity.MlDsaIdentityPublicKey is not null && identity.MlDsaIdentityPublicKey.AsSpan().SequenceEqual(mlDsa);

        private PendingIdentity NewIdentity(string username, byte[] x25519, byte[] ed25519, byte[] mlDsa) => new()
        {
            X25519IdentityPublicKey = x25519,
            Ed25519IdentityPublicKey = ed25519,
            MlDsaIdentityPublicKey = mlDsa,
            Fingerprint = Fingerprint(username, x25519, ed25519, mlDsa)
        };

        private void SetPendingIdentity(ChatConversation conversation, string username, byte[] x25519, byte[] ed25519, byte[] mlDsa)
        {
            if (SameIdentity(conversation.PendingIdentity, x25519, ed25519, mlDsa))
                return;
            conversation.PendingIdentity = NewIdentity(username, x25519, ed25519, mlDsa);
            Store.SaveConversation(conversation);
            IdentityChanged?.Invoke(conversation);
        }

        private static (string Key, string? Argument) FailureNotice(Exception exception, string username) => exception switch
        {
            ChatUnavailableException { Reason: ChatUnavailableReason.RecipientOutdated } => ("RecipientMustUpdateNox", username),
            ChatUnavailableException => ("ServerDoesNotSupportChat", null),
            ChatIdentityChangedException => ("ChatIdentityChanged", username),
            ApiException { IsServerWithoutChat: true } => ("ServerDoesNotSupportChat", null),
            ApiException { StatusCode: HttpStatusCode.Conflict } api when api.ServerMessage.Contains("mailbox is full", StringComparison.OrdinalIgnoreCase) => ("RecipientMailboxFull", null),
            ApiException { StatusCode: HttpStatusCode.TooManyRequests } => ("TooManyRequestsTryAgainIn", null),
            ApiException { StatusCode: HttpStatusCode.Unauthorized } => ("YourSessionHasExpiredOrIs", null),
            HttpRequestException or TaskCanceledException => ("CannotReachTheServerCheckYour", null),
            FileNotFoundException => ("ChatAttachmentNoLongerAvailable", null),
            IOException => ("CouldNotReadOrWriteThe", null),
            ArgumentException when exception.Message == Texts.T("ChatMessageTooLarge") => ("ChatMessageTooLarge", null),
            _ => ("ChatSendFailed", null)
        };

        // ------------------------------------------------------------------ receiving

        /// <summary>
        /// Downloads the pending messages and processes them in batches of 100: deduplicate by server id → verify the
        /// sender identity → decrypt → write to the local archive; then remove the used one-time prekeys from the
        /// vault and save it once; then confirm to the server (unreadable messages too, after recording them); then
        /// refill the prekeys. Concurrent calls are merged into one run. Returns the number of new messages.
        /// </summary>
        public async Task<int> ReceivePendingAsync(CancellationToken cancellationToken = default)
        {
            if (!await _receiveGate.WaitAsync(0, cancellationToken))
            {
                _receiveAgain = true;
                return 0;
            }

            int total = 0;
            try
            {
                while (true)
                {
                    _receiveAgain = false;
                    List<PendingChatMessageResponse> pending = await _apiClient.GetPendingMessagesAsync(PendingBatchSize, cancellationToken);
                    if (pending.Count == 0)
                    {
                        if (_receiveAgain) continue;
                        break;
                    }

                    var processed = new List<Guid>(pending.Count);
                    var received = new List<(ChatConversation, ChatMessage)>();
                    var identityChanges = new List<ChatConversation>();
                    bool vaultChanged = false;

                    Store.Batch(() =>
                    {
                        foreach (PendingChatMessageResponse item in pending)
                            vaultChanged |= Process(item, received, identityChanges);
                        processed.AddRange(pending.Select(item => item.MessageId));
                    });

                    if (vaultChanged)
                        await _vault.SaveAsync(cancellationToken);
                    await _apiClient.AcknowledgeMessagesAsync(processed, cancellationToken);

                    total += received.Count;
                    foreach ((ChatConversation conversation, ChatMessage message) in received)
                        MessageAdded?.Invoke(conversation, message);
                    foreach (ChatConversation conversation in identityChanges.Distinct())
                        IdentityChanged?.Invoke(conversation);
                    List<(ChatConversation, ChatMessage)> visible = received.Where(entry => entry.Item2.IsVisible && entry.Item2.Kind != ChatMessageKind.Notice).ToList();
                    if (visible.Count > 0)
                        MessagesReceived?.Invoke(visible);

                    if (pending.Count < PendingBatchSize && !_receiveAgain)
                        break;
                }
            }
            finally
            {
                _receiveGate.Release();
            }

            if (total > 0)
                await RefreshPreKeysAsync(cancellationToken);
            return total;
        }

        /// <summary>
        /// Files sent with "Send files" (NOX 3.x, or NOX 4.0 before the chat) become file messages of the conversation
        /// with the sender: the transfer stays on the server until it is downloaded from the bubble, as the attachments.
        /// The identity in the transfer header is checked like the one of a chat message. Returns the new messages.
        /// </summary>
        public async Task<int> ReceiveTransfersAsync(CancellationToken cancellationToken = default)
        {
            if (!await _transferGate.WaitAsync(0, cancellationToken))
                return 0;
            try
            {
                List<TransferSummaryResponse> inbox = await _apiClient.GetInboxAsync(cancellationToken);
                var received = new List<(ChatConversation, ChatMessage)>();
                var identityChanges = new List<ChatConversation>();
                bool vaultChanged = false;
                foreach (TransferSummaryResponse transfer in inbox.Where(transfer => !Store.HasMessage(transfer.TransferId)))
                {
                    TransferDetailResponse detail;
                    try { detail = await _apiClient.GetTransferDetailAsync(transfer.TransferId, cancellationToken); }
                    catch (ApiException ex) when (ex.IsNotFoundOrGone) { continue; }
                    Store.Batch(() => vaultChanged |= ProcessTransfer(transfer, detail, received, identityChanges));
                }

                if (vaultChanged)
                    await _vault.SaveAsync(cancellationToken);
                foreach ((ChatConversation conversation, ChatMessage message) in received)
                    MessageAdded?.Invoke(conversation, message);
                foreach (ChatConversation conversation in identityChanges.Distinct())
                    IdentityChanged?.Invoke(conversation);
                List<(ChatConversation, ChatMessage)> visible = received.Where(entry => entry.Item2.IsVisible && entry.Item2.Kind != ChatMessageKind.Notice).ToList();
                if (visible.Count > 0)
                    MessagesReceived?.Invoke(visible);
                return received.Count;
            }
            finally
            {
                _transferGate.Release();
            }
        }

        private readonly SemaphoreSlim _transferGate = new(1, 1);
        private readonly IFileMetadataProtector _metadataProtector = new FileMetadataProtector(new AesGcmSymmetricService());
        private readonly IFileKeyDerivationService _fileKeys = new FileKeyDerivationService(new HkdfService());

        /// <summary>One transfer of the inbox as a file message. Returns true when the vault changed (contact added).</summary>
        private bool ProcessTransfer(TransferSummaryResponse transfer, TransferDetailResponse detail,
            List<(ChatConversation, ChatMessage)> received, List<ChatConversation> identityChanges)
        {
            string sender = transfer.SenderUsername;
            DateTime sentAt = DateTime.SpecifyKind(transfer.CreatedAtUtc, DateTimeKind.Utc);
            var message = new ChatMessage
            {
                LocalId = transfer.TransferId,
                Direction = ChatDirection.Incoming,
                Kind = ChatMessageKind.File,
                SentAtUtc = sentAt,
                ReceivedAtUtc = DateTime.UtcNow,
                Status = ChatMessageStatus.Received
            };

            if (TransferKeyExchange.ReadSender(detail.X3dhHeader) is not { } identity ||
                !string.Equals(identity.Username, sender, StringComparison.OrdinalIgnoreCase))
            {
                AddTransferNotice(message, sender, "ChatMessageUnreadable", received);
                return false;
            }

            // "Send files" of NOX 3.x/4.x (header 1 or 2): without hybrid signatures, the sender must update.
            if (identity.Version != PqxdhService.MlDsaHeaderVersion || identity.MlDsa is not { } mlDsa)
            {
                AddTransferNotice(message, sender, "ChatSenderMustUpdateNox", received);
                return false;
            }

            UserKeyPayload vault = _vault.Vault;
            bool vaultChanged = false;
            SenderTrust trust = ClassifySender(sender, identity.X25519, identity.Ed25519, mlDsa);
            if (trust == SenderTrust.ForgedSelf)
            {
                AddTransferNotice(message, sender, "ChatMessageUnreadable", received);
                return false;
            }
            bool blocked = trust == SenderTrust.Changed;
            bool unknownSender = trust == SenderTrust.Unknown;

            ChatConversation conversation = Store.EnsureConversation(sender, verified: IsSelf(sender) || (!unknownSender && !blocked));
            if (unknownSender)
                NoteUnverifiedIdentity(conversation, identity.X25519, identity.Ed25519, mlDsa);
            message.Conversation = conversation.Username;

            // Names and sizes are in the encrypted metadata of each file (nothing is consumed: the keys are removed
            // from the vault only after the download).
            List<FileMetadata> files;
            try
            {
                TransferRecipientSecret secret = TransferKeyExchange.CreateRecipientSecret(detail.X3dhHeader, Username, vault);
                try
                {
                    files = detail.Files.OrderBy(file => file.FileIndex)
                        .Select(file => _metadataProtector.Unprotect(file.FileHeader, _fileKeys.DeriveFileKeys(secret.RootKey, secret.ContextId, file.FileIndex).MetadataKey))
                        .ToList();
                }
                finally
                {
                    CryptographicOperations.ZeroMemory(secret.RootKey);
                }
            }
            catch (Exception ex) when (ex is CryptographicException or InvalidOperationException or ArgumentException or FormatException or JsonException)
            {
                AddTransferNotice(message, conversation.Username, "ChatMessageKeysChanged", received);
                return vaultChanged;
            }
            if (files.Count == 0)
                return vaultChanged;

            message.Attachment = new ChatAttachment
            {
                TransferId = transfer.TransferId,
                FileName = Path.GetFileName(files[0].OriginalFileName) is { Length: > 0 } name ? name : "file",
                Size = files.Sum(file => Math.Max(0, file.PlaintextLength)),
                FileCount = files.Count,
                ExpiresAtUtc = DateTime.SpecifyKind(transfer.ExpiresAtUtc, DateTimeKind.Utc)
            };
            if (blocked)
            {
                message.Status = ChatMessageStatus.Blocked;
                SetPendingIdentityQuiet(conversation, sender, identity.X25519, identity.Ed25519, mlDsa);
                identityChanges.Add(conversation);
            }
            Store.AddMessage(message);
            received.Add((conversation, Store.FindMessage(message.LocalId)!));
            return vaultChanged;
        }

        /// <summary>How the identity in a message or transfer header relates to the trusted keys.</summary>
        private enum SenderTrust
        {
            /// <summary>Own account with the own keys (a message to oneself or from another device).</summary>
            Self,
            /// <summary>Own name with keys that are not the own ones: discarded.</summary>
            ForgedSelf,
            /// <summary>Trusted contact with exactly these keys (fingerprint V2 compared).</summary>
            Trusted,
            /// <summary>Not a trusted contact, or trusted only by NOX 4.x (no ML-DSA key): readable, to verify.</summary>
            Unknown,
            /// <summary>Trusted contact with different keys: held until "Verify and accept".</summary>
            Changed
        }

        private SenderTrust ClassifySender(string sender, byte[] x25519, byte[] ed25519, byte[] mlDsa)
        {
            if (IsSelf(sender))
                return IsOwnIdentity(x25519, ed25519, mlDsa) ? SenderTrust.Self : SenderTrust.ForgedSelf;
            if (FindContact(sender) is not { MlDsaIdentityPublicKey: not null } contact)
                return SenderTrust.Unknown;
            return IdentityKeys.Matches(contact, x25519, ed25519, mlDsa) ? SenderTrust.Trusted : SenderTrust.Changed;
        }

        private void AddTransferNotice(ChatMessage message, string username, string key, List<(ChatConversation, ChatMessage)> received)
        {
            ChatConversation conversation = Store.EnsureConversation(username, verified: IsSelf(username));
            message.Conversation = conversation.Username;
            message.Kind = ChatMessageKind.Notice;
            message.NoticeKey = key;
            message.NoticeArgument = conversation.Username;
            Store.AddMessage(message);
            received.Add((conversation, Store.FindMessage(message.LocalId)!));
        }

        /// <summary>Tops up the prekeys on the server when they run low (also on the PreKeysLow signal).</summary>
        public async Task<bool> RefreshPreKeysAsync(CancellationToken cancellationToken = default)
        {
            try
            {
                if (await _preKeys.EnsurePreKeysAsync(_apiClient, _vault.Vault, cancellationToken))
                {
                    await _vault.SaveAsync(cancellationToken);
                    return true;
                }
            }
            catch (PreKeySynchronizationException)
            {
                // Handled at the next sign-in, where the identity can be restored with the user's confirmation.
            }
            return false;
        }

        /// <summary>One pending message. Returns true when the vault changed (contact added, prekeys consumed).</summary>
        private bool Process(PendingChatMessageResponse item, List<(ChatConversation, ChatMessage)> received, List<ChatConversation> identityChanges)
        {
            PqxdhMessageHeader? header = TryReadHeader(item.Header);

            if (Store.HasServerMessage(item.MessageId))
                return header is not null && ConsumeOneTimeKeys(header); // a repeat after a crash before the confirmation

            string sender = item.SenderUsername;
            if (header is null)
            {
                AddNotice(sender, item, "ChatMessageUnreadable", sender, received);
                return false;
            }

            // The server says who sent the message, but only the keys in the header count: a different name is an attack.
            if (!string.Equals(header.SenderUsername, sender, StringComparison.OrdinalIgnoreCase))
            {
                Store.MarkServerMessageSeen(item.MessageId);
                MessageRejected?.Invoke(sender);
                return false;
            }

            // A message of NOX 4.x (header version 2): without hybrid signatures, the sender must update. The keys it
            // names are removed as for any other message.
            if (header.Version != PqxdhService.MlDsaHeaderVersion || header.SenderMlDsaIdentityPublicKey is not { } mlDsa)
            {
                AddNotice(sender, item, "ChatSenderMustUpdateNox", sender, received);
                return ConsumeOneTimeKeys(header);
            }

            bool vaultChanged = false;
            bool blocked = false;
            ChatConversation? conversation = Store.Find(sender);

            switch (ClassifySender(sender, header.SenderX25519IdentityPublicKey, header.SenderEd25519IdentityPublicKey, mlDsa))
            {
                case SenderTrust.ForgedSelf:
                    Store.MarkServerMessageSeen(item.MessageId);
                    MessageRejected?.Invoke(sender);
                    return false;
                case SenderTrust.Unknown:
                    // Someone not among the trusted contacts: the chat opens with the messages, but the person is not
                    // trusted (nor listed in the trusted contacts) until the fingerprint is compared.
                    conversation ??= Store.EnsureConversation(sender, verified: false);
                    NoteUnverifiedIdentity(conversation, header.SenderX25519IdentityPublicKey, header.SenderEd25519IdentityPublicKey, mlDsa);
                    break;
                case SenderTrust.Changed:
                    blocked = true;
                    break;
                case SenderTrust.Trusted:
                    // A trusted contact (fingerprint compared earlier): the conversation is verified.
                    conversation ??= Store.EnsureConversation(sender, verified: true);
                    break;
            }

            conversation ??= Store.EnsureConversation(sender, verified: IsSelf(sender));

            PqxdhRecipientSecretInput? input = RecipientInput(header);
            if (input is null)
            {
                AddNotice(conversation.Username, item, "ChatMessageKeysChanged", conversation.Username, received);
                return vaultChanged;
            }

            ChatBody? body;
            try
            {
                byte[] padded = _pqxdh.Open(input, item.Header, item.Ciphertext);
                byte[] json = MessagePadding.Unpad(padded);
                CryptographicOperations.ZeroMemory(padded);
                body = JsonSerializer.Deserialize<ChatBody>(json, BodyJson);
                CryptographicOperations.ZeroMemory(json);
            }
            catch (Exception ex) when (ex is CryptographicException or FormatException or JsonException or ArgumentException)
            {
                AddNotice(conversation.Username, item, "ChatMessageUnreadable", conversation.Username, received);
                return vaultChanged | ConsumeOneTimeKeys(header);
            }

            vaultChanged |= ConsumeOneTimeKeys(header);
            ChatMessage? message = body is null ? null : ToMessage(body, item, conversation.Username, blocked);
            if (message is null)
            {
                AddNotice(conversation.Username, item, "ChatMessageUnreadable", conversation.Username, received);
                return vaultChanged;
            }

            if (Store.HasMessage(message.LocalId))
            {
                // Our own message to ourselves, or a copy already imported: nothing new to show.
                Store.MarkServerMessageSeen(item.MessageId);
                return vaultChanged;
            }

            message.ReplyTo = ReadQuote(body!.Reply, message);

            if (blocked)
            {
                SetPendingIdentityQuiet(conversation, sender, header.SenderX25519IdentityPublicKey, header.SenderEd25519IdentityPublicKey, mlDsa);
                identityChanges.Add(conversation);
            }

            Store.AddMessage(message);
            received.Add((conversation, Store.FindMessage(message.LocalId)!));
            return vaultChanged;
        }

        private void SetPendingIdentityQuiet(ChatConversation conversation, string username, byte[] x25519, byte[] ed25519, byte[] mlDsa)
        {
            if (SameIdentity(conversation.PendingIdentity, x25519, ed25519, mlDsa))
                return;
            conversation.PendingIdentity = NewIdentity(username, x25519, ed25519, mlDsa);
            Store.SaveConversation(conversation);
        }

        private PqxdhMessageHeader? TryReadHeader(byte[] serialized)
        {
            try
            {
                PqxdhMessageHeader header = _headerSerializer.Deserialize(serialized);
                PqxdhService.ValidateHeader(header);
                return header;
            }
            catch (Exception ex) when (ex is InvalidOperationException or ArgumentException)
            {
                return null;
            }
        }

        /// <summary>The private keys named by the header, or null when this vault no longer has them.</summary>
        private PqxdhRecipientSecretInput? RecipientInput(PqxdhMessageHeader header)
        {
            UserKeyPayload vault = _vault.Vault;
            ClientSignedPreKeyState? signed = vault.SignedPreKey?.KeyId == header.RecipientSignedPreKeyId
                ? vault.SignedPreKey
                : vault.PreviousSignedPreKeys.FirstOrDefault(key => key.KeyId == header.RecipientSignedPreKeyId);
            if (signed is null)
                return null;

            ClientOneTimePreKeyState? oneTime = null;
            if (header.RecipientOneTimePreKeyId is int oneTimeId)
            {
                oneTime = vault.OneTimePreKeys.FirstOrDefault(key => key.KeyId == oneTimeId);
                if (oneTime is null)
                    return null;
            }

            ClientKemPreKeyState? kem = header.RecipientKemPreKeyKind == KemPreKeyKind.OneTime
                ? vault.KemOneTimePreKeys.FirstOrDefault(key => key.KeyId == header.RecipientKemPreKeyId)
                : vault.KemLastResortPreKey?.KeyId == header.RecipientKemPreKeyId
                    ? vault.KemLastResortPreKey
                    : vault.PreviousKemLastResortPreKeys.FirstOrDefault(key => key.KeyId == header.RecipientKemPreKeyId);
            if (kem is null)
                return null;

            return new PqxdhRecipientSecretInput(
                Username, vault.X25519IdentityPrivateKey, vault.X25519IdentityPublicKey, vault.Ed25519IdentityPublicKey,
                signed.PrivateKey, signed.KeyId,
                oneTime?.PrivateKey, oneTime?.KeyId,
                kem.PrivateKey, kem.KeyId, header.RecipientKemPreKeyKind,
                header, header.Version == PqxdhService.MlDsaHeaderVersion ? IdentityKeys.MlDsaPublicKey(vault) : null);
        }

        /// <summary>Removes from the vault the one-time prekeys used by a message (the last-resort key stays).</summary>
        private bool ConsumeOneTimeKeys(PqxdhMessageHeader header)
        {
            UserKeyPayload vault = _vault.Vault;
            bool changed = false;
            if (header.RecipientOneTimePreKeyId is int oneTimeId &&
                vault.OneTimePreKeys.FirstOrDefault(key => key.KeyId == oneTimeId) is { } oneTime)
            {
                CryptographicOperations.ZeroMemory(oneTime.PrivateKey);
                vault.OneTimePreKeys.Remove(oneTime);
                _vault.MarkOneTimePreKeyConsumed(oneTimeId);
                changed = true;
            }

            if (header.RecipientKemPreKeyKind == KemPreKeyKind.OneTime &&
                vault.KemOneTimePreKeys.FirstOrDefault(key => key.KeyId == header.RecipientKemPreKeyId) is { } kem)
            {
                CryptographicOperations.ZeroMemory(kem.PrivateKey);
                vault.KemOneTimePreKeys.Remove(kem);
                _vault.MarkKemPreKeyConsumed(kem.KeyId);
                changed = true;
            }

            return changed;
        }

        private void AddNotice(string username, PendingChatMessageResponse item, string key, string? argument, List<(ChatConversation, ChatMessage)> received)
        {
            ChatConversation conversation = Store.EnsureConversation(username, verified: IsSelf(username));
            var notice = new ChatMessage
            {
                LocalId = Guid.NewGuid(),
                ServerId = item.MessageId,
                Conversation = conversation.Username,
                Direction = ChatDirection.Incoming,
                Kind = ChatMessageKind.Notice,
                SentAtUtc = DateTime.SpecifyKind(item.CreatedAtUtc, DateTimeKind.Utc),
                ReceivedAtUtc = DateTime.UtcNow,
                Status = ChatMessageStatus.Received,
                NoticeKey = key,
                NoticeArgument = argument
            };
            Store.AddMessage(notice);
            received.Add((conversation, Store.FindMessage(notice.LocalId)!));
        }

        private static ChatMessage? ToMessage(ChatBody body, PendingChatMessageResponse item, string conversation, bool blocked)
        {
            if (body.Version != 1 || body.Id == Guid.Empty)
                return null;

            DateTime now = DateTime.UtcNow;
            DateTime sentAt = body.SentAtUtc.Kind == DateTimeKind.Local ? body.SentAtUtc.ToUniversalTime() : DateTime.SpecifyKind(body.SentAtUtc, DateTimeKind.Utc);
            if (sentAt > now + MaximumClockSkew || sentAt == default)
                sentAt = DateTime.SpecifyKind(item.CreatedAtUtc, DateTimeKind.Utc);

            var message = new ChatMessage
            {
                LocalId = body.Id,
                ServerId = item.MessageId,
                Conversation = conversation,
                Direction = ChatDirection.Incoming,
                SentAtUtc = sentAt,
                ReceivedAtUtc = now,
                Status = blocked ? ChatMessageStatus.Blocked : ChatMessageStatus.Received
            };

            switch (body.Type)
            {
                case "text" when body.Text is { Length: > 0 and <= MaximumTextLength }:
                    message.Kind = ChatMessageKind.Text;
                    message.Text = body.Text;
                    return message;
                case "file" when body.TransferId is Guid transferId && transferId != Guid.Empty:
                    message.Kind = ChatMessageKind.File;
                    message.Attachment = new ChatAttachment
                    {
                        TransferId = transferId,
                        FileName = Path.GetFileName(body.FileName ?? string.Empty) is { Length: > 0 } name ? name : "file",
                        Size = Math.Max(0, body.Size ?? 0),
                        FileCount = Math.Max(1, body.FileCount ?? 1),
                        ExpiresAtUtc = sentAt + AttachmentLifetime
                    };
                    if (body.Media is "image" or "video" && ChatThumbnails.IsValid(body.Thumbnail))
                    {
                        message.Attachment.Thumbnail = body.Thumbnail;
                        message.Attachment.MediaKind = body.Media;
                    }
                    return message;
                default:
                    return null;
            }
        }

        /// <summary>
        /// The quote of a received reply. When the original is on this device the extract is taken from it, not from what
        /// the sender says it was. A quote that cannot be read (another version of NOX) is left out: the message stays.
        /// </summary>
        private ChatQuote? ReadQuote(JsonElement? json, ChatMessage message)
        {
            if (json is not { ValueKind: JsonValueKind.Object } element)
                return null;
            ReplyBody? reply;
            try
            {
                reply = element.Deserialize<ReplyBody>(BodyJson);
            }
            catch (JsonException)
            {
                return null;
            }
            if (reply is null || reply.Id == Guid.Empty || reply.Id == message.LocalId)
                return null;

            bool self = IsSelf(message.Conversation);
            return FindInConversation(message.Conversation, reply.Id) is { } original
                ? ChatQuote.Of(original, self)
                // "Mine" is said by the sender: for this device it is the other person.
                : ChatQuote.Create(reply.Id, self || !reply.Mine, reply.Kind, reply.Text, reply.FileCount ?? 1);
        }

        /// <summary>
        /// JSON of the body, with the text written as UTF-8 and only the characters JSON requires escaped: the
        /// default encoder would turn every emoji into 12 bytes and a 16,000-character text would not fit in 64 KB.
        /// </summary>
        private static byte[] SerializeBody(ChatBody body)
        {
            string? text = body.Text;
            body.Text = null;
            string json = JsonSerializer.Serialize(body, BodyJson);
            body.Text = text;
            if (text is null)
                return Encoding.UTF8.GetBytes(json);

            var builder = new StringBuilder(json.Length + text.Length + 16);
            builder.Append(json, 0, json.Length - 1).Append(",\"text\":\"");
            foreach (char character in text)
            {
                switch (character)
                {
                    case '"': builder.Append("\\\""); break;
                    case '\\': builder.Append("\\\\"); break;
                    case '\n': builder.Append("\\n"); break;
                    case '\r': builder.Append("\\r"); break;
                    case '\t': builder.Append("\\t"); break;
                    case < ' ': builder.Append("\\u").Append(((int)character).ToString("x4")); break;
                    default: builder.Append(character); break;
                }
            }
            builder.Append("\"}");
            return Encoding.UTF8.GetBytes(builder.ToString());
        }

        private static ChatBody BodyFor(ChatMessage message)
        {
            var body = new ChatBody { Id = message.LocalId, SentAtUtc = message.SentAtUtc };
            if (message.Kind == ChatMessageKind.File)
            {
                ChatAttachment attachment = message.Attachment!;
                body.Type = "file";
                body.TransferId = attachment.TransferId;
                body.FileName = attachment.FileName;
                body.Size = attachment.Size;
                body.FileCount = attachment.FileCount;
                body.Thumbnail = attachment.Thumbnail;
                body.Media = attachment.Thumbnail is null ? null : attachment.MediaKind;
            }
            else
            {
                body.Text = message.Text;
            }

            if (message.ReplyTo is { } quote)
                body.Reply = JsonSerializer.SerializeToElement(new ReplyBody
                {
                    Id = quote.MessageId,
                    Mine = quote.FromMe,
                    Kind = quote.Kind,
                    Text = quote.Text,
                    FileCount = quote.FileCount > 1 ? quote.FileCount : null
                }, BodyJson);
            return body;
        }

        private TrustedContact? FindContact(string username) =>
            _vault.Vault.TrustedContacts.FirstOrDefault(contact => string.Equals(contact.Username, username, StringComparison.OrdinalIgnoreCase));

        // ------------------------------------------------------------------ identity

        /// <summary>Keys of a sender who is not a trusted contact, kept in the conversation (latest ones win).</summary>
        private void NoteUnverifiedIdentity(ChatConversation conversation, byte[] x25519, byte[] ed25519, byte[] mlDsa)
        {
            if (!conversation.Verified && SameIdentity(conversation.UnverifiedIdentity, x25519, ed25519, mlDsa))
                return;
            conversation.Verified = false;
            conversation.UnverifiedIdentity = NewIdentity(conversation.Username, x25519, ed25519, mlDsa);
            Store.SaveConversation(conversation);
        }

        /// <summary>
        /// "Verify": the user compared the fingerprint of someone who wrote first. Only now the person becomes a
        /// trusted contact and the conversation can be answered.
        /// </summary>
        public async Task AcceptUnverifiedIdentityAsync(string username, CancellationToken cancellationToken = default)
        {
            ChatConversation? conversation = Store.Find(username);
            if (conversation?.UnverifiedIdentity is not { MlDsaIdentityPublicKey: not null } identity)
                return;

            TrustedContact? contact = FindContact(conversation.Username);
            if (contact is null)
            {
                contact = new TrustedContact { Username = conversation.Username };
                _vault.Vault.TrustedContacts.Add(contact);
            }
            contact.X25519IdentityPublicKey = identity.X25519IdentityPublicKey;
            contact.Ed25519IdentityPublicKey = identity.Ed25519IdentityPublicKey;
            contact.MlDsaIdentityPublicKey = identity.MlDsaIdentityPublicKey;
            contact.Fingerprint = identity.Fingerprint;
            contact.TrustedAtUtc = DateTime.UtcNow;
            await _vault.SaveAsync(cancellationToken);

            conversation.UnverifiedIdentity = null;
            conversation.NeedsReverification = false;
            conversation.Verified = true;
            Store.SaveConversation(conversation);
            IdentityChanged?.Invoke(conversation);
            _ = DownloadPendingMediaAsync();
        }

        /// <summary>
        /// A trusted contact was removed: the conversation needs the fingerprint check again before replying.
        /// </summary>
        public void ContactRemoved(TrustedContact contact)
        {
            if (IsSelf(contact.Username) || Store.Find(contact.Username) is not { } conversation)
                return;
            conversation.Verified = false;
            if (contact.MlDsaIdentityPublicKey is { } mlDsa)
                conversation.UnverifiedIdentity = NewIdentity(contact.Username, contact.X25519IdentityPublicKey, contact.Ed25519IdentityPublicKey, mlDsa);
            else
                conversation.NeedsReverification = true;
            Store.SaveConversation(conversation);
            IdentityChanged?.Invoke(conversation);
        }

        /// <summary>
        /// NOX 5.0: contacts trusted with the fingerprint of NOX 4.x (no ML-DSA key) leave the trusted contacts; their
        /// conversations ask to compare the fingerprint V2 again ("Verify"), with a notice explaining why. Returns true
        /// when the vault changed (the caller saves it).
        /// </summary>
        public bool ReviewContactsWithoutMlDsa()
        {
            UserKeyPayload vault = _vault.Vault;
            List<TrustedContact> legacy = vault.TrustedContacts
                .Where(contact => contact.MlDsaIdentityPublicKey is null && !IsSelf(contact.Username))
                .ToList();
            if (legacy.Count == 0)
                return false;

            var notices = new List<(ChatConversation, ChatMessage)>();
            Store.Batch(() =>
            {
                foreach (TrustedContact contact in legacy)
                {
                    vault.TrustedContacts.Remove(contact);
                    if (Store.Find(contact.Username) is not { } conversation || conversation.NeedsReverification)
                        continue;
                    conversation.Verified = false;
                    conversation.NeedsReverification = conversation.UnverifiedIdentity is null && conversation.PendingIdentity is null;
                    Store.SaveConversation(conversation);
                    var notice = new ChatMessage
                    {
                        LocalId = Guid.NewGuid(),
                        Conversation = conversation.Username,
                        Direction = ChatDirection.Incoming,
                        Kind = ChatMessageKind.Notice,
                        SentAtUtc = DateTime.UtcNow,
                        ReceivedAtUtc = DateTime.UtcNow,
                        Status = ChatMessageStatus.Received,
                        NoticeKey = "ChatReverifyPostQuantum",
                        NoticeArgument = conversation.Username
                    };
                    Store.AddMessage(notice);
                    notices.Add((conversation, Store.FindMessage(notice.LocalId)!));
                }
            });
            foreach ((ChatConversation conversation, ChatMessage notice) in notices)
                MessageAdded?.Invoke(conversation, notice);
            return true;
        }

        /// <summary>
        /// NOX 4.0/4.1 added whoever wrote first to the trusted contacts automatically. Those contacts (added when
        /// their first message arrived, never verified) go back to "to verify". A contact trusted with the fingerprint
        /// dialog earlier makes its conversation verified. Returns true when the vault changed (the caller saves it).
        /// </summary>
        public bool ReviewAutomaticallyTrustedContacts()
        {
            bool changed = false;
            UserKeyPayload vault = _vault.Vault;
            foreach (ChatConversation conversation in Store.Conversations.ToList())
            {
                if (conversation.Verified || conversation.PendingIdentity is not null || IsSelf(conversation.Username))
                    continue;
                if (FindContact(conversation.Username) is not { } contact)
                    continue;
                DateTime? firstArrival = conversation.Messages
                    .Where(message => message.Direction == ChatDirection.Incoming && message.ReceivedAtUtc is not null)
                    .Select(message => message.ReceivedAtUtc)
                    .Min();
                if (firstArrival is DateTime arrived && Math.Abs((DateTime.SpecifyKind(contact.TrustedAtUtc, DateTimeKind.Utc) - arrived).TotalMinutes) < 2)
                {
                    if (contact.MlDsaIdentityPublicKey is { } mlDsa)
                        conversation.UnverifiedIdentity = NewIdentity(contact.Username, contact.X25519IdentityPublicKey, contact.Ed25519IdentityPublicKey, mlDsa);
                    else
                        conversation.NeedsReverification = true;
                    vault.TrustedContacts.Remove(contact);
                    changed = true;
                }
                else
                {
                    conversation.Verified = true;
                }
                Store.SaveConversation(conversation);
            }
            return changed;
        }

        /// <summary>
        /// "Verify and accept": the new keys become the trusted ones and the held messages are shown. Call it after
        /// the user compared the fingerprint (<see cref="PendingIdentity.Fingerprint"/>).
        /// </summary>
        public async Task AcceptPendingIdentityAsync(string username, CancellationToken cancellationToken = default)
        {
            ChatConversation? conversation = Store.Find(username);
            if (conversation?.PendingIdentity is not { MlDsaIdentityPublicKey: not null } pending)
                return;

            TrustedContact? contact = FindContact(conversation.Username);
            if (contact is null)
            {
                contact = new TrustedContact { Username = conversation.Username };
                _vault.Vault.TrustedContacts.Add(contact);
            }
            contact.X25519IdentityPublicKey = pending.X25519IdentityPublicKey;
            contact.Ed25519IdentityPublicKey = pending.Ed25519IdentityPublicKey;
            contact.MlDsaIdentityPublicKey = pending.MlDsaIdentityPublicKey;
            contact.Fingerprint = pending.Fingerprint;
            contact.TrustedAtUtc = DateTime.UtcNow;
            await _vault.SaveAsync(cancellationToken);

            conversation.PendingIdentity = null;
            conversation.NeedsReverification = false;
            conversation.Verified = true;
            Store.Batch(() =>
            {
                Store.SaveConversation(conversation);
                foreach (ChatMessage message in conversation.Messages.Where(message => message.Status == ChatMessageStatus.Blocked).ToList())
                {
                    message.Status = ChatMessageStatus.Received;
                    Store.UpdateMessage(message);
                    MessageUpdated?.Invoke(conversation, message);
                }
            });
            _ = DownloadPendingMediaAsync();
        }

        /// <summary>"Ignore": the held messages of the unknown identity are discarded; the trusted keys stay.</summary>
        public void IgnorePendingIdentity(string username)
        {
            ChatConversation? conversation = Store.Find(username);
            if (conversation?.PendingIdentity is null)
                return;
            conversation.PendingIdentity = null;
            Store.Batch(() =>
            {
                Store.SaveConversation(conversation);
                foreach (ChatMessage message in conversation.Messages.Where(message => message.Status == ChatMessageStatus.Blocked).ToList())
                    Store.DeleteMessage(message.LocalId);
            });
        }

        // ------------------------------------------------------------------ attachments

        /// <summary>Saves the files of a message, in clear, in the folder chosen by the user.</summary>
        public Task<IReadOnlyList<string>> DownloadAttachmentAsync(Guid localId, string outputDirectory, CancellationToken cancellationToken = default) =>
            DownloadAsync(localId, async (message, attachment, progress) =>
            {
                IReadOnlyList<string> saved = await _transfers.DownloadAsync(attachment.TransferId, Username, _vault, outputDirectory, progress, cancellationToken);
                await _vault.SaveAsync(cancellationToken);
                attachment.LocalPath = saved.FirstOrDefault();
                message.Status = ChatMessageStatus.Downloaded;
                Store.UpdateMessage(message);
                return saved;
            });

        /// <summary>Downloads a photo or video message into NOX's media folder, where the viewer finds it.</summary>
        public Task DownloadMediaAsync(Guid localId, CancellationToken cancellationToken = default) =>
            DownloadAsync(localId, async (message, attachment, progress) =>
            {
                bool stored = false;
                try
                {
                    await _transfers.DownloadMediaAsync(attachment.TransferId, Username, _vault, Media, message.Conversation, progress, files =>
                    {
                        // The keys of the files are only here: written before the server deletes its copy.
                        attachment.Media = files;
                        message.Status = ChatMessageStatus.Downloaded;
                        try
                        {
                            Store.UpdateMessage(message);
                        }
                        catch
                        {
                            attachment.Media = null;
                            message.Status = ChatMessageStatus.Received;
                            throw;
                        }
                        stored = true;
                    }, cancellationToken);
                    await _vault.SaveAsync(cancellationToken);
                }
                catch (Exception) when (stored)
                {
                    // The files are safe on this device. The server deletes its copy after 24 hours anyway, and the
                    // vault is saved again with the next message.
                }
                // The conversation was cleared during the download: nothing refers to these files.
                if (stored && !Store.HasMessage(message.LocalId))
                    Media.Delete(attachment.Media!);
                return true;
            });

        /// <summary>The files of this message are being downloaded now.</summary>
        public bool IsDownloading(Guid localId)
        {
            lock (_downloading)
                return _downloading.Contains(localId);
        }

        private readonly HashSet<Guid> _downloading = [];

        private async Task<T> DownloadAsync<T>(Guid localId, Func<ChatMessage, ChatAttachment, TransferProgress, Task<T>> download)
        {
            ChatMessage message = Store.FindMessage(localId) ?? throw new InvalidOperationException(Texts.T("TheRequestedResourceWasNotFound"));
            ChatConversation conversation = Store.Find(message.Conversation)!;
            ChatAttachment attachment = message.Attachment ?? throw new InvalidOperationException(Texts.T("TheRequestedResourceWasNotFound"));
            lock (_downloading)
                if (!_downloading.Add(localId))
                    throw new InvalidOperationException(Texts.T("MediaAlreadyDownloading"));

            var progress = new TransferProgress(Math.Max(1, TransferProgress.CiphertextLength(attachment.Size)));
            lock (_progress)
                _progress[localId] = progress;
            DownloadStateChanged?.Invoke(conversation, message);
            try
            {
                return await download(message, attachment, progress);
            }
            catch (ApiException ex) when (ex.IsNotFoundOrGone)
            {
                message.Status = ChatMessageStatus.Expired;
                Store.UpdateMessage(message);
                throw new InvalidOperationException(Texts.T("ChatFileExpired"), ex);
            }
            finally
            {
                lock (_progress)
                    _progress.Remove(localId);
                lock (_downloading)
                    _downloading.Remove(localId);
                MessageUpdated?.Invoke(conversation, message);
                DownloadStateChanged?.Invoke(conversation, message);
            }
        }

        private const int AutomaticAttempts = 3;
        private readonly Dictionary<Guid, int> _automaticAttempts = [];
        private readonly SemaphoreSlim _automaticGate = new(1, 1);

        /// <summary>
        /// With <see cref="AutoDownloadMedia"/>, downloads one at a time the photos and videos of verified contacts still on
        /// the server: those just arrived and those that came while NOX was closed. One that fails is tried again the
        /// next times, at most three; then it waits for a click.
        /// </summary>
        public async Task DownloadPendingMediaAsync(CancellationToken cancellationToken = default)
        {
            if (!AutoDownloadMedia || !await _automaticGate.WaitAsync(0, cancellationToken))
                return; // the run in progress looks for new messages at every step
            try
            {
                var tried = new HashSet<Guid>();
                while (AutoDownloadMedia && NextAutomaticDownload(tried) is { } message)
                {
                    tried.Add(message.LocalId);
                    _automaticAttempts[message.LocalId] = _automaticAttempts.GetValueOrDefault(message.LocalId) + 1;
                    try
                    {
                        await DownloadMediaAsync(message.LocalId, cancellationToken);
                    }
                    catch (AuthenticationTagMismatchException)
                    {
                        _automaticAttempts[message.LocalId] = AutomaticAttempts;
                        if (Store.Find(message.Conversation) is { } conversation)
                            TamperedMediaRefused?.Invoke(conversation, message);
                    }
                    catch (Exception ex) when (ex is not OperationCanceledException || !cancellationToken.IsCancellationRequested)
                    {
                        // Offline, expired, disk full…: the message still offers "Download", which tells why.
                    }
                }
            }
            finally
            {
                _automaticGate.Release();
            }
        }

        private ChatMessage? NextAutomaticDownload(HashSet<Guid> tried)
        {
            DateTime now = DateTime.UtcNow;
            return Store.Conversations
                .Where(conversation => IsSelf(conversation.Username) || conversation is { Verified: true, PendingIdentity: null })
                .SelectMany(conversation => conversation.Messages.ToList())
                .Where(message => message is { Direction: ChatDirection.Incoming, Status: ChatMessageStatus.Received } &&
                    ChatMedia.IsMedia(message) && !(message.Attachment!.ExpiresAtUtc < now) &&
                    !tried.Contains(message.LocalId) && !IsDownloading(message.LocalId) &&
                    _automaticAttempts.GetValueOrDefault(message.LocalId) < AutomaticAttempts &&
                    Media.HasRoomFor(message.Attachment.Size))
                .MinBy(message => message.OrderUtc);
        }

        /// <summary>Empties a conversation on this device, with the photos and videos NOX kept for it.</summary>
        public void ClearConversation(string username) => Forget(username, Store.ClearConversation);

        /// <summary>Removes a conversation from this device, with the photos and videos NOX kept for it.</summary>
        public void DeleteConversation(string username) => Forget(username, Store.DeleteConversation);

        private void Forget(string username, Action<string> remove)
        {
            List<ChatMediaFile> files = Store.Find(username)?.Messages.SelectMany(message => message.Attachment?.Media ?? []).ToList() ?? [];
            remove(username);
            Media.Delete(files);
        }

        /// <summary>Marks attachments past their 24 hours as expired (shown as "File expired").</summary>
        public void ExpireOldAttachments()
        {
            DateTime now = DateTime.UtcNow;
            foreach (ChatConversation conversation in Store.Conversations)
                foreach (ChatMessage message in conversation.Messages.Where(message =>
                             message.Kind == ChatMessageKind.File && message.Direction == ChatDirection.Incoming &&
                             message.Status == ChatMessageStatus.Received && message.Attachment?.ExpiresAtUtc < now).ToList())
                {
                    message.Status = ChatMessageStatus.Expired;
                    Store.UpdateMessage(message);
                    MessageUpdated?.Invoke(conversation, message);
                }
        }

        /// <summary>Clear text of a chat message (before padding and encryption).</summary>
        private sealed class ChatBody
        {
            [JsonPropertyName("v")] public int Version { get; set; } = 1;
            [JsonPropertyName("type")] public string Type { get; set; } = "text";
            [JsonPropertyName("id")] public Guid Id { get; set; }
            [JsonPropertyName("sentAtUtc")] public DateTime SentAtUtc { get; set; }
            [JsonPropertyName("text")] public string? Text { get; set; }
            [JsonPropertyName("transferId")] public Guid? TransferId { get; set; }
            [JsonPropertyName("fileName")] public string? FileName { get; set; }
            [JsonPropertyName("size")] public long? Size { get; set; }
            [JsonPropertyName("fileCount")] public int? FileCount { get; set; }
            /// <summary>JPEG preview (base64 in the JSON). Older 4.0 clients ignore it.</summary>
            [JsonPropertyName("thumb")] public byte[]? Thumbnail { get; set; }
            [JsonPropertyName("media")] public string? Media { get; set; }
            /// <summary>
            /// The message this one replies to (<see cref="ReplyBody"/>). Clients up to 5.7 ignore it and show the message
            /// without the quote. Kept as raw JSON, so a quote written differently one day never makes a message unreadable.
            /// </summary>
            [JsonPropertyName("reply")] public JsonElement? Reply { get; set; }
        }

        private sealed class ReplyBody
        {
            /// <summary>Id of the original: the one chosen by its sender, the same on every device.</summary>
            [JsonPropertyName("id")] public Guid Id { get; set; }
            /// <summary>The original was written by the sender of this reply.</summary>
            [JsonPropertyName("mine")] public bool Mine { get; set; }
            [JsonPropertyName("kind")] public string? Kind { get; set; }
            /// <summary>Extract, for a device that does not have the original.</summary>
            [JsonPropertyName("text")] public string? Text { get; set; }
            [JsonPropertyName("fileCount")] public int? FileCount { get; set; }
        }
    }
}
