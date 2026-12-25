using Client.Core.Interfaces;
using Client.Core.Services;

namespace Client.Core.Chat
{
    /// <summary>
    /// Everything the chat needs while the user is signed in: the local archive, the chat service, the real-time
    /// connection, the fallback polling (every 30 s while the connection is down) and the silent renewal of the
    /// sign-in token before it expires (or after a 401). Created on the UI thread: every event and every piece of
    /// work started by a timer or by the server runs on that thread (its SynchronizationContext).
    /// </summary>
    public sealed class ChatSession : IAsyncDisposable
    {
        public static readonly TimeSpan FallbackPollingInterval = TimeSpan.FromSeconds(30);
        private static readonly TimeSpan RenewBeforeExpiry = TimeSpan.FromMinutes(5);
        private static readonly TimeSpan MinimumRenewalDelay = TimeSpan.FromSeconds(20);
        /// <summary>How often the prekeys on the server (and a server that had no chat) are checked again.</summary>
        public static readonly TimeSpan KeyCheckInterval = TimeSpan.FromMinutes(30);

        private readonly ApiClient _apiClient;
        private readonly VaultSession _vault;
        private readonly string _password;
        private readonly SynchronizationContext? _context;
        private readonly Timer _pollTimer;
        private readonly Timer _renewTimer;
        private readonly Timer _keyTimer;
        private bool _disposed;
        private int _renewing;

        private ChatSession(ApiClient apiClient, VaultSession vault, string password, ChatStore store, ChatMediaStore media, IPreKeyBootstrapService preKeys)
        {
            _apiClient = apiClient;
            _vault = vault;
            _password = password;
            _context = SynchronizationContext.Current;
            Service = new ChatService(apiClient, vault, store, preKeys, media);
            Realtime = new RealtimeClient(apiClient);
            _pollTimer = new Timer(_ => Post(PollIfDisconnected), null, Timeout.Infinite, Timeout.Infinite);
            _renewTimer = new Timer(_ => Post(() => _ = RenewSignInAsync()), null, Timeout.Infinite, Timeout.Infinite);
            _keyTimer = new Timer(_ => Post(() => _ = CheckChatKeysAsync()), null, Timeout.Infinite, Timeout.Infinite);

            Realtime.MessageReceived += messageId => Post(() => _ = ReceiveAsync());
            Realtime.TransferReceived += id => Post(() =>
            {
                TransferReceived?.Invoke(id);
                _ = SafeAsync(async () =>
                {
                    await ReceiveTransfersAsync();
                    await DownloadPendingMediaAsync();
                });
            });
            Realtime.PreKeysLow += (_, _) => Post(() => _ = SafeAsync(() => Service.RefreshPreKeysAsync()));
            Realtime.ConnectionStateChanged += connected => Post(() =>
            {
                RealtimeStateChanged?.Invoke(connected);
                if (!connected)
                    return;
                // The notifications exist only on a server with the chat: one that was updated while NOX was open
                // gets the chat keys now, without signing in again.
                if (!ServerSupportsChat)
                {
                    ServerSupportsChat = true;
                    ServerChatAvailable?.Invoke();
                }
                _ = CatchUpAsync();
            });
        }

        /// <summary>Path of the local chat archive of the signed-in account.</summary>
        public static string ArchivePath(VaultSession vault, string? baseDirectory = null) =>
            ChatStore.DefaultPath(vault.Session.ServerUrl, vault.Session.Username, baseDirectory);

        /// <summary>
        /// Opens the archive of this account (creating it on first use) and starts the session. The store key is
        /// derived from the Argon2 vault key kept by <paramref name="vault"/>.
        /// </summary>
        public static ChatSession Start(ApiClient apiClient, VaultSession vault, string password, IPreKeyBootstrapService preKeys,
            string? baseDirectory = null, bool autoDownloadMedia = false)
        {
            byte[] payloadKey = vault.PayloadKey;
            byte[] storeKey = ChatStore.DeriveStoreKey(payloadKey);
            byte[] folderKey = ChatMediaStore.DeriveFolderKey(payloadKey);
            System.Security.Cryptography.CryptographicOperations.ZeroMemory(payloadKey);
            ChatStore store;
            try
            {
                store = ChatStore.Open(ArchivePath(vault, baseDirectory), storeKey);
            }
            finally
            {
                System.Security.Cryptography.CryptographicOperations.ZeroMemory(storeKey);
            }

            var media = new ChatMediaStore(ChatMediaStore.DefaultPath(vault.Session.ServerUrl, vault.Session.Username, baseDirectory), folderKey);
            media.DeleteLeftovers();
            var session = new ChatSession(apiClient, vault, password, store, media, preKeys);
            session.Service.AutoDownloadMedia = autoDownloadMedia;
            session.Realtime.Start();
            session._pollTimer.Change(FallbackPollingInterval, FallbackPollingInterval);
            session.ScheduleRenewal();
            session._keyTimer.Change(KeyCheckInterval, KeyCheckInterval);
            // NOX 5.0 first: contacts of NOX 4.x (no ML-DSA key) are compared again with the fingerprint V2.
            if (session.Service.ReviewContactsWithoutMlDsa() | session.Service.ReviewAutomaticallyTrustedContacts())
                session.Post(() => _ = SafeAsync(() => vault.SaveAsync()));
            session.Post(() => _ = session.ReceiveAsync());
            return session;
        }

        public ChatService Service { get; }
        public RealtimeClient Realtime { get; }
        public ChatStore Store => Service.Store;
        public bool IsRealtimeConnected => Realtime.IsConnected;

        /// <summary>The server has new files in the inbox (sent with "Send files" by NOX 3.x, not chat attachments).</summary>
        public event Action<Guid>? TransferReceived;
        public event Action<bool>? RealtimeStateChanged;
        /// <summary>The token was renewed: the UI keeps working with the same session.</summary>
        public event Action? SignInRenewed;
        /// <summary>The token could not be renewed (password changed, account removed…): the sign-in screen is needed.</summary>
        public event Action<Exception>? SignInExpired;
        /// <summary>The chat is not available on this server (older than NOX 4.0).</summary>
        public event Action? ServerWithoutChat;
        /// <summary>The server, earlier without chat, now has it (it was updated while NOX was open).</summary>
        public event Action? ServerChatAvailable;

        public bool ServerSupportsChat { get; private set; } = true;

        /// <summary>Fetches pending messages and the files received with "Send files"; renews the sign-in once on 401.</summary>
        public async Task<int> ReceiveAsync()
        {
            int files = await ReceiveTransfersAsync();
            int received = files + await ReceiveMessagesAsync();
            _ = DownloadPendingMediaAsync();
            return received;
        }

        /// <summary>
        /// Photos and videos of verified contacts not downloaded yet, when the setting is on. Not awaited by the receiving
        /// of messages: a long video must not hold the texts that follow.
        /// </summary>
        public Task DownloadPendingMediaAsync() => _disposed ? Task.CompletedTask : SafeAsync(() => Service.DownloadPendingMediaAsync());

        /// <summary>The setting changed: what waits on the server is downloaded now.</summary>
        public void SetAutoDownloadMedia(bool enabled)
        {
            Service.AutoDownloadMedia = enabled;
            _ = DownloadPendingMediaAsync();
        }

        /// <summary>Files of the inbox shown in the chat (also with a server older than 4.0, which has no chat).</summary>
        public async Task<int> ReceiveTransfersAsync()
        {
            if (_disposed)
                return 0;
            try
            {
                return await Service.ReceiveTransfersAsync();
            }
            catch (ApiException ex) when (ex.IsUnauthorized)
            {
                if (await RenewSignInAsync())
                    try { return await Service.ReceiveTransfersAsync(); } catch (Exception) { }
            }
            catch (Exception)
            {
                // Network errors: the next signal or the fallback polling tries again.
            }
            return 0;
        }

        private async Task<int> ReceiveMessagesAsync()
        {
            if (_disposed || !ServerSupportsChat)
                return 0;
            try
            {
                return await Service.ReceivePendingAsync();
            }
            catch (ApiException ex) when (ex.IsUnauthorized)
            {
                if (await RenewSignInAsync())
                    return await SafeReceiveAgainAsync();
            }
            catch (ApiException ex) when (ex.IsServerWithoutChat)
            {
                ServerSupportsChat = false;
                ServerWithoutChat?.Invoke();
            }
            catch (Exception)
            {
                // Network errors: the next signal or the fallback polling tries again.
            }
            return 0;
        }

        private async Task<int> SafeReceiveAgainAsync()
        {
            try { return await Service.ReceivePendingAsync(); }
            catch (Exception) { return 0; }
        }

        /// <summary>Signs in again with the credentials of this session and reconnects the notifications.</summary>
        public async Task<bool> RenewSignInAsync()
        {
            if (_disposed || Interlocked.Exchange(ref _renewing, 1) == 1)
                return false;
            try
            {
                var session = await _apiClient.LoginAsync(_vault.Session.ServerUrl, _vault.Session.Username, _password);
                _vault.Session.Jwt = session.Jwt;
                await Realtime.RestartAsync();
                ScheduleRenewal();
                SignInRenewed?.Invoke();
                return true;
            }
            catch (ApiException ex) when (ex.StatusCode is System.Net.HttpStatusCode.Unauthorized or System.Net.HttpStatusCode.Forbidden)
            {
                SignInExpired?.Invoke(ex);
                return false;
            }
            catch (Exception)
            {
                // Offline or server unreachable: try again soon, the token may still be valid.
                _renewTimer.Change(TimeSpan.FromMinutes(1), Timeout.InfiniteTimeSpan);
                return false;
            }
            finally
            {
                Interlocked.Exchange(ref _renewing, 0);
            }
        }

        private void ScheduleRenewal()
        {
            if (_disposed)
                return;
            DateTime? expiry = _apiClient.JwtExpiresAtUtc;
            if (expiry is null)
                return;
            TimeSpan delay = expiry.Value - RenewBeforeExpiry - DateTime.UtcNow;
            // Very short tokens (tests) are renewed at half of their life.
            TimeSpan lifetime = expiry.Value - DateTime.UtcNow;
            if (lifetime < RenewBeforeExpiry * 2)
                delay = lifetime / 2;
            if (delay < MinimumRenewalDelay)
                delay = MinimumRenewalDelay;
            _renewTimer.Change(delay, Timeout.InfiniteTimeSpan);
        }

        /// <summary>After a (re)connection: the prekeys first (so others can write right away), then what arrived meanwhile.</summary>
        private async Task CatchUpAsync()
        {
            await SafeAsync(() => Service.RefreshPreKeysAsync());
            await ReceiveAsync();
        }

        /// <summary>
        /// Every <see cref="KeyCheckInterval"/>: a server without chat is asked again (it may have been updated) and
        /// the prekeys are topped up, ML-KEM ones included. Without them nobody could start a chat with this account,
        /// e.g. after signing in while the server was still older than NOX 4.0. Returns true when the chat is available.
        /// </summary>
        public async Task<bool> CheckChatKeysAsync()
        {
            if (_disposed)
                return false;
            if (!ServerSupportsChat)
            {
                try
                {
                    await _apiClient.GetPendingMessagesAsync(1);
                    ServerSupportsChat = true;
                    ServerChatAvailable?.Invoke();
                }
                catch (Exception)
                {
                    return false; // still an old server, or offline: next time
                }
                await SafeAsync(() => Service.RefreshPreKeysAsync());
                await ReceiveAsync();
                return true;
            }
            await SafeAsync(() => Service.RefreshPreKeysAsync());
            return true;
        }

        private void PollIfDisconnected()
        {
            if (!_disposed && !Realtime.IsConnected)
                _ = ReceiveAsync();
            else if (!_disposed && !ServerSupportsChat)
                _ = ReceiveTransfersAsync();
        }

        private static async Task SafeAsync(Func<Task> action)
        {
            try { await action(); }
            catch (Exception) { }
        }

        private void Post(Action action)
        {
            if (_disposed)
                return;
            if (_context is null)
                action();
            else
                _context.Post(_ => { if (!_disposed) action(); }, null);
        }

        public async ValueTask DisposeAsync()
        {
            if (_disposed)
                return;
            _disposed = true;
            Service.AutoDownloadMedia = false; // a run in progress stops at its next step
            await _pollTimer.DisposeAsync();
            await _renewTimer.DisposeAsync();
            await _keyTimer.DisposeAsync();
            await Realtime.DisposeAsync();
            Store.Dispose();
        }
    }
}
