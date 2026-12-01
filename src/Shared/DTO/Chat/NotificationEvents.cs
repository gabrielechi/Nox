namespace Shared.DTO.Chat
{
    /// <summary>
    /// Real-time signals sent by the server on the SignalR hub <see cref="HubPath"/>. They never carry
    /// content: the client fetches the data through the normal API.
    /// </summary>
    public static class NotificationEvents
    {
        public const string HubPath = "hubs/notifications";
        public const string MessageReceived = "MessageReceived";
        public const string TransferReceived = "TransferReceived";
        public const string PreKeysLow = "PreKeysLow";
    }

    public record MessageReceivedNotification(Guid MessageId);

    public record TransferReceivedNotification(Guid TransferId);

    public record PreKeysLowNotification(int X25519Available, int KemAvailable);
}
