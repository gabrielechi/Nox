namespace Server.Interfaces
{
    /// <summary>Sends real-time signals to every connection of a user. Best effort: failures are only logged.</summary>
    public interface IUserNotifier
    {
        Task MessageReceivedAsync(Guid userId, Guid messageId);
        Task TransferReceivedAsync(Guid userId, Guid transferId);
        Task PreKeysLowAsync(Guid userId, int x25519Available, int kemAvailable);
    }
}
