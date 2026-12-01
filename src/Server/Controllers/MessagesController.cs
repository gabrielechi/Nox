using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Identity;
using Microsoft.AspNetCore.Mvc;
using Microsoft.AspNetCore.RateLimiting;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Options;
using Server.Database;
using Server.Entities.Chat;
using Server.Entities.PreKeys;
using Server.Interfaces;
using Server.Options;
using Shared.DTO.Chat;
using System.Security.Claims;

namespace Server.Controllers
{
    /// <summary>
    /// Mailbox of the chat. The server stores end-to-end encrypted messages until the recipient confirms them;
    /// it cannot read header nor content. The sender shown to the recipient is only a hint: the client verifies
    /// the identity keys inside the encrypted header.
    /// </summary>
    [ApiController]
    [Route("api/messages")]
    [Authorize(AuthenticationSchemes = JwtBearerDefaults.AuthenticationScheme)]
    public class MessagesController : ControllerBase
    {
        public const int MaximumHeaderBytes = 8 * 1024;
        public const int MaximumPendingPerRequest = 100;
        public const int MaximumAcknowledgedPerRequest = 500;
        public const string MailboxFull = "Recipient mailbox is full.";

        private readonly AppDbContext _dbContext;
        private readonly UserManager<ApplicationUser> _userManager;
        private readonly IUserNotifier _notifier;
        private readonly MessageOptions _options;

        public MessagesController(
            AppDbContext dbContext,
            UserManager<ApplicationUser> userManager,
            IUserNotifier notifier,
            IOptions<MessageOptions> options)
        {
            _dbContext = dbContext;
            _userManager = userManager;
            _notifier = notifier;
            _options = options.Value;
        }

        [HttpPost]
        [EnableRateLimiting("MessageSendLimit")]
        public async Task<ActionResult<SendChatMessageResponse>> Send(SendChatMessageRequest request, CancellationToken cancellationToken)
        {
            if (string.IsNullOrWhiteSpace(request.RecipientUsername))
                return BadRequest("RecipientUsername is required.");

            if (request.Header is null || request.Header.Length == 0)
                return BadRequest("Header is required.");

            if (request.Header.Length > MaximumHeaderBytes)
                return StatusCode(StatusCodes.Status413PayloadTooLarge, $"Header cannot exceed {MaximumHeaderBytes} bytes.");

            if (request.Ciphertext is null || request.Ciphertext.Length == 0)
                return BadRequest("Ciphertext is required.");

            if (request.Ciphertext.Length > _options.MaximumCiphertextBytes)
                return StatusCode(StatusCodes.Status413PayloadTooLarge, $"Ciphertext cannot exceed {_options.MaximumCiphertextBytes} bytes.");

            Guid? senderId = CurrentUserId();
            if (senderId is null)
                return Unauthorized();

            ApplicationUser? recipient = await _userManager.FindByNameAsync(request.RecipientUsername.Trim());
            if (recipient is null)
                return NotFound("Recipient not found.");

            DateTime now = DateTime.UtcNow;
            int pending = await _dbContext.ChatMessages
                .CountAsync(message => message.RecipientId == recipient.Id && message.ExpiresAtUtc > now, cancellationToken);

            if (pending >= _options.MaximumPendingPerRecipient)
                return Conflict(MailboxFull);

            var message = new ChatMessage
            {
                Id = Guid.NewGuid(),
                SenderId = senderId.Value,
                RecipientId = recipient.Id,
                Header = request.Header,
                Ciphertext = request.Ciphertext,
                CreatedAtUtc = now,
                ExpiresAtUtc = now.AddDays(_options.RetentionDays)
            };

            _dbContext.ChatMessages.Add(message);
            await _dbContext.SaveChangesAsync(cancellationToken);

            await _notifier.MessageReceivedAsync(recipient.Id, message.Id);

            return Created($"/api/messages/{message.Id}", new SendChatMessageResponse
            {
                MessageId = message.Id,
                CreatedAtUtc = message.CreatedAtUtc
            });
        }

        [HttpGet("pending")]
        public async Task<ActionResult<List<PendingChatMessageResponse>>> GetPending([FromQuery] int limit = MaximumPendingPerRequest, CancellationToken cancellationToken = default)
        {
            Guid? userId = CurrentUserId();
            if (userId is null)
                return Unauthorized();

            limit = Math.Clamp(limit, 1, MaximumPendingPerRequest);
            DateTime now = DateTime.UtcNow;

            List<PendingChatMessageResponse> messages = await _dbContext.ChatMessages
                .AsNoTracking()
                .Where(message => message.RecipientId == userId.Value && message.ExpiresAtUtc > now)
                .OrderBy(message => message.CreatedAtUtc)
                .ThenBy(message => message.Id)
                .Take(limit)
                .Select(message => new PendingChatMessageResponse
                {
                    MessageId = message.Id,
                    SenderUsername = message.Sender.UserName ?? string.Empty,
                    Header = message.Header,
                    Ciphertext = message.Ciphertext,
                    CreatedAtUtc = message.CreatedAtUtc
                })
                .ToListAsync(cancellationToken);

            return Ok(messages);
        }

        /// <summary>Deletes delivered messages. Ids of other users' messages are ignored.</summary>
        [HttpPost("ack")]
        public async Task<ActionResult> Acknowledge(AckChatMessagesRequest request, CancellationToken cancellationToken)
        {
            if (request.MessageIds is null || request.MessageIds.Count == 0)
                return BadRequest("MessageIds is required.");

            if (request.MessageIds.Count > MaximumAcknowledgedPerRequest)
                return BadRequest($"At most {MaximumAcknowledgedPerRequest} messages can be acknowledged at once.");

            Guid? userId = CurrentUserId();
            if (userId is null)
                return Unauthorized();

            List<Guid> ids = request.MessageIds.Distinct().ToList();
            await _dbContext.ChatMessages
                .Where(message => message.RecipientId == userId.Value && ids.Contains(message.Id))
                .ExecuteDeleteAsync(cancellationToken);

            return NoContent();
        }

        private Guid? CurrentUserId()
        {
            string? value = User.FindFirstValue(ClaimTypes.NameIdentifier) ?? User.FindFirstValue("sub");
            return Guid.TryParse(value, out Guid id) ? id : null;
        }
    }
}
