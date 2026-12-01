using Microsoft.EntityFrameworkCore;
using Server.Database;

namespace Server.Services
{
    /// <summary>Deletes chat messages never delivered within Messages:RetentionDays.</summary>
    public class MessageCleanupService : BackgroundService
    {
        private static readonly TimeSpan CleanupInterval = TimeSpan.FromMinutes(5);

        private readonly IServiceScopeFactory _scopeFactory;
        private readonly ILogger<MessageCleanupService> _logger;

        public MessageCleanupService(
            IServiceScopeFactory scopeFactory,
            ILogger<MessageCleanupService> logger)
        {
            _scopeFactory = scopeFactory;
            _logger = logger;
        }

        protected override async Task ExecuteAsync(CancellationToken stoppingToken)
        {
            while (!stoppingToken.IsCancellationRequested)
            {
                try
                {
                    using IServiceScope scope = _scopeFactory.CreateScope();
                    int removed = await DeleteExpiredMessagesAsync(
                        scope.ServiceProvider.GetRequiredService<AppDbContext>(), stoppingToken);

                    if (removed > 0)
                    {
                        _logger.LogInformation(
                            Logging.ServerText.L("[Cleanup] {ExpiredMessageCount} undelivered chat messages expired and removed.",
                                "[Pulizia] {ExpiredMessageCount} messaggi chat non consegnati scaduti e rimossi."),
                            removed);
                    }
                }
                catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
                {
                    // Normal shutdown.
                }
                catch (Exception ex)
                {
                    _logger.LogError(ex, Logging.ServerText.L("[Cleanup] Error while removing expired chat messages.",
                        "[Pulizia] Errore durante la rimozione dei messaggi chat scaduti."));
                }

                await Task.Delay(CleanupInterval, stoppingToken);
            }
        }

        public static Task<int> DeleteExpiredMessagesAsync(AppDbContext dbContext, CancellationToken cancellationToken = default)
        {
            DateTime now = DateTime.UtcNow;
            return dbContext.ChatMessages
                .Where(message => message.ExpiresAtUtc <= now)
                .ExecuteDeleteAsync(cancellationToken);
        }
    }
}
