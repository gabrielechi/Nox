using Client.Core.Services;
using Microsoft.AspNetCore.Http.Connections;
using Microsoft.AspNetCore.SignalR.Client;
using Shared.DTO.Chat;

namespace Client.Core.Chat
{
    /// <summary>
    /// Real-time signals of the server (SignalR, /hubs/notifications): new chat message, new incoming files,
    /// prekeys running low. Reconnects by itself (0, 2, 5, 10, 30 s, then every 30 s); without WebSockets SignalR
    /// falls back to Server-Sent Events or long polling. Events are raised on SignalR threads.
    /// </summary>
    public sealed class RealtimeClient : IAsyncDisposable
    {
        private static readonly TimeSpan[] Delays =
            [TimeSpan.Zero, TimeSpan.FromSeconds(2), TimeSpan.FromSeconds(5), TimeSpan.FromSeconds(10), TimeSpan.FromSeconds(30)];

        private readonly ApiClient _apiClient;
        private readonly CancellationTokenSource _stopping = new();
        private HubConnection? _connection;
        private Task? _startLoop;
        private bool _connected;

        public RealtimeClient(ApiClient apiClient) => _apiClient = apiClient;

        public bool IsConnected => _connected;

        public event Action<Guid>? MessageReceived;
        public event Action<Guid>? TransferReceived;
        public event Action<int, int>? PreKeysLow;
        public event Action<bool>? ConnectionStateChanged;

        /// <summary>Starts connecting in the background; returns at once.</summary>
        public void Start()
        {
            if (_connection is not null || _apiClient.ServerUrl is null)
                return;

            _connection = new HubConnectionBuilder()
                .WithUrl(new Uri(_apiClient.ServerUrl + "/" + NotificationEvents.HubPath), options =>
                {
                    // The token is read at every (re)connection: a renewed sign-in is used automatically.
                    options.AccessTokenProvider = () => Task.FromResult(_apiClient.Jwt);
                    if (_apiClient.MessageHandler is { } handler)
                    {
                        options.HttpMessageHandlerFactory = _ => handler;
                        options.Transports = HttpTransportType.LongPolling;
                    }
                })
                .WithAutomaticReconnect(new ForeverRetryPolicy())
                .Build();

            _connection.On<MessageReceivedNotification>(NotificationEvents.MessageReceived, n => MessageReceived?.Invoke(n.MessageId));
            _connection.On<TransferReceivedNotification>(NotificationEvents.TransferReceived, n => TransferReceived?.Invoke(n.TransferId));
            _connection.On<PreKeysLowNotification>(NotificationEvents.PreKeysLow, n => PreKeysLow?.Invoke(n.X25519Available, n.KemAvailable));
            _connection.Reconnecting += _ => { SetConnected(false); return Task.CompletedTask; };
            _connection.Reconnected += _ => { SetConnected(true); return Task.CompletedTask; };
            _connection.Closed += _ =>
            {
                SetConnected(false);
                // Automatic reconnection gave up or the first connection never succeeded: try again.
                if (!_stopping.IsCancellationRequested)
                    _startLoop = Task.Run(() => StartLoopAsync(_stopping.Token));
                return Task.CompletedTask;
            };

            _startLoop = Task.Run(() => StartLoopAsync(_stopping.Token));
        }

        /// <summary>Drops the connection and connects again (after a new sign-in token).</summary>
        public async Task RestartAsync()
        {
            if (_connection is null)
                return;
            try { await _connection.StopAsync(); } catch (Exception) { }
        }

        private async Task StartLoopAsync(CancellationToken cancellationToken)
        {
            int attempt = 0;
            while (!cancellationToken.IsCancellationRequested && _connection is { State: HubConnectionState.Disconnected } connection)
            {
                try
                {
                    await connection.StartAsync(cancellationToken);
                    SetConnected(true);
                    return;
                }
                catch (Exception) when (!cancellationToken.IsCancellationRequested)
                {
                    TimeSpan delay = Delays[Math.Min(attempt++, Delays.Length - 1)];
                    try { await Task.Delay(delay == TimeSpan.Zero ? TimeSpan.FromSeconds(1) : delay, cancellationToken); }
                    catch (OperationCanceledException) { return; }
                }
                catch (Exception)
                {
                    return;
                }
            }
        }

        private void SetConnected(bool connected)
        {
            if (_connected == connected)
                return;
            _connected = connected;
            ConnectionStateChanged?.Invoke(connected);
        }

        public async ValueTask DisposeAsync()
        {
            _stopping.Cancel();
            if (_connection is not null)
            {
                try { await _connection.DisposeAsync(); } catch (Exception) { }
                _connection = null;
            }
            _connected = false;
        }

        private sealed class ForeverRetryPolicy : IRetryPolicy
        {
            public TimeSpan? NextRetryDelay(RetryContext retryContext) =>
                Delays[(int)Math.Min(retryContext.PreviousRetryCount, Delays.Length - 1)];
        }
    }
}
