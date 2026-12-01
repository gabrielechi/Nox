using Microsoft.AspNetCore.SignalR;
using Server.Hubs;
using Server.Interfaces;
using Shared.DTO.Chat;

namespace Server.Services
{
    public class UserNotifier : IUserNotifier
    {
        private readonly IHubContext<NotificationHub> _hub;
        private readonly ILogger<UserNotifier> _logger;

        public UserNotifier(IHubContext<NotificationHub> hub, ILogger<UserNotifier> logger)
        {
            _hub = hub;
            _logger = logger;
        }

        public Task MessageReceivedAsync(Guid userId, Guid messageId) =>
            SendAsync(userId, NotificationEvents.MessageReceived, new MessageReceivedNotification(messageId));

        public Task TransferReceivedAsync(Guid userId, Guid transferId) =>
            SendAsync(userId, NotificationEvents.TransferReceived, new TransferReceivedNotification(transferId));

        public Task PreKeysLowAsync(Guid userId, int x25519Available, int kemAvailable) =>
            SendAsync(userId, NotificationEvents.PreKeysLow, new PreKeysLowNotification(x25519Available, kemAvailable));

        private async Task SendAsync(Guid userId, string eventName, object payload)
        {
            try
            {
                // The default user id provider uses the NameIdentifier claim of the JWT: the user's Guid.
                await _hub.Clients.User(userId.ToString()).SendAsync(eventName, payload);
            }
            catch (Exception ex)
            {
                _logger.LogWarning(ex, Logging.ServerText.L(
                    "[Notifications] Could not send {Event}.", "[Notifiche] Impossibile inviare {Event}."), eventName);
            }
        }
    }
}
