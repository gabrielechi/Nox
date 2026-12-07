using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Identity;
using Microsoft.AspNetCore.Mvc;
using Microsoft.EntityFrameworkCore;
using Server.Database;
using Server.Entities.PreKeys;
using Server.Interfaces;
using Shared.DTO;
using Shared.DTO.X3DH;

namespace Server.Controllers
{
    [ApiController]
    [Route("api/users")]
    [Authorize(AuthenticationSchemes = JwtBearerDefaults.AuthenticationScheme)]
    public class UsersController : ControllerBase
    {
        /// <summary>Below this number of free one-time prekeys (X25519 or ML-KEM) the owner is asked to upload more.</summary>
        public const int LowPreKeyThreshold = 20;
        public const string RecipientDoesNotSupportChat = "Recipient does not support chat yet.";

        private readonly AppDbContext _dbContext;
        private readonly UserManager<ApplicationUser> _userManager;
        private readonly IUserNotifier _notifier;

        public UsersController(
            AppDbContext dbContext,
            UserManager<ApplicationUser> userManager,
            IUserNotifier notifier)
        {
            _dbContext = dbContext;
            _userManager = userManager;
            _notifier = notifier;
        }

        /// <summary>
        /// Keys to start an encrypted session with <paramref name="username"/>. Claims the oldest free one-time
        /// prekey. With <c>pq=true</c> (chat) it also claims an ML-KEM prekey: the oldest free one-time key or,
        /// when they are finished, the last-resort key (never marked as claimed). Without <c>pq</c> the
        /// behaviour is the one of NOX 3.x and no ML-KEM key is used.
        /// With <c>mldsa=true</c> (NOX 5.0) the recipient must have an ML-DSA-65 identity key and both prekeys must
        /// carry the ML-DSA signature (only such ML-KEM keys are claimed); otherwise 409 and nothing is claimed.
        /// </summary>
        [HttpGet("{username}/prekey-bundle")]
        public async Task<ActionResult<PreKeyBundleResponse>> GetPreKeyBundle(
            string username, [FromQuery] bool pq = false, [FromQuery] bool mldsa = false)
        {
            if (string.IsNullOrWhiteSpace(username))
                return BadRequest("Username is required.");

            string normalizedUsername = username.Trim();

            ApplicationUser? recipient = await _userManager.FindByNameAsync(normalizedUsername);

            if (recipient is null)
                return NotFound("User not found.");

            SignedPreKey? signedPreKey = await _dbContext.SignedPreKeys
                .SingleOrDefaultAsync(key => key.UserId == recipient.Id);

            if (signedPreKey is null)
                return Conflict("Recipient has no signed prekey.");

            OneTimePreKey? oneTimePreKey;
            KemPreKey? kemPreKey = null;

            await using (var transaction = await _dbContext.Database.BeginTransactionAsync())
            {
                try
                {
                    if (mldsa && (recipient.MlDsaPublicKey is null || signedPreKey.MlDsaSignature is null))
                    {
                        await transaction.RollbackAsync();
                        return Conflict(RecipientDoesNotSupportChat);
                    }

                    if (pq || mldsa)
                    {
                        kemPreKey = await ClaimKemPreKeyAsync(recipient.Id, requireMlDsa: mldsa);

                        if (kemPreKey is null)
                        {
                            await transaction.RollbackAsync();
                            return Conflict(RecipientDoesNotSupportChat);
                        }
                    }

                    oneTimePreKey = await ClaimOneTimePreKeyAsync(recipient.Id);

                    await transaction.CommitAsync();
                }
                catch
                {
                    await transaction.RollbackAsync();
                    throw;
                }
            }

            await NotifyIfPreKeysLowAsync(recipient.Id, oneTimePreKey is not null, kemPreKey is { IsLastResort: false });

            var response = new PreKeyBundleResponse
            {
                UserId = recipient.Id,
                Username = recipient.UserName ?? normalizedUsername,
                X25519IdentityPublicKey = recipient.X25519PublicKey,
                Ed25519IdentityPublicKey = recipient.Ed25519PublicKey,
                SignedPreKeyId = signedPreKey.KeyId,
                SignedPreKeyPublicKey = signedPreKey.PublicKey,
                SignedPreKeySignature = signedPreKey.Signature,
                OneTimePreKeyId = oneTimePreKey?.KeyId,
                OneTimePreKeyPublicKey = oneTimePreKey?.PublicKey,
                KemPreKeyId = kemPreKey?.KeyId,
                KemPreKeyPublicKey = kemPreKey?.PublicKey,
                KemPreKeySignature = kemPreKey?.Signature,
                KemPreKeyIsLastResort = kemPreKey?.IsLastResort,
                MlDsaIdentityPublicKey = recipient.MlDsaPublicKey,
                SignedPreKeyMlDsaSignature = signedPreKey.MlDsaSignature,
                KemPreKeyMlDsaSignature = kemPreKey?.MlDsaSignature
            };

            return Ok(response);
        }

        // A conditional update ("only if still free") makes two simultaneous requests unable to receive the same key.
        private async Task<OneTimePreKey?> ClaimOneTimePreKeyAsync(Guid userId)
        {
            while (true)
            {
                OneTimePreKey? candidate = await _dbContext.OneTimePreKeys
                    .AsNoTracking()
                    .Where(key => key.UserId == userId && !key.IsClaimed)
                    .OrderBy(key => key.CreatedAtUtc)
                    .ThenBy(key => key.KeyId)
                    .FirstOrDefaultAsync();

                if (candidate is null)
                    return null;

                DateTime now = DateTime.UtcNow;
                int claimed = await _dbContext.OneTimePreKeys
                    .Where(key => key.Id == candidate.Id && !key.IsClaimed)
                    .ExecuteUpdateAsync(setters => setters
                        .SetProperty(key => key.IsClaimed, true)
                        .SetProperty(key => key.ClaimedAtUtc, now));

                if (claimed == 1)
                    return candidate;
            }
        }

        private async Task<KemPreKey?> ClaimKemPreKeyAsync(Guid userId, bool requireMlDsa)
        {
            while (true)
            {
                KemPreKey? candidate = await _dbContext.KemPreKeys
                    .AsNoTracking()
                    .Where(key => key.UserId == userId && !key.IsLastResort && !key.IsClaimed && (!requireMlDsa || key.MlDsaSignature != null))
                    .OrderBy(key => key.CreatedAtUtc)
                    .ThenBy(key => key.KeyId)
                    .FirstOrDefaultAsync();

                if (candidate is null)
                {
                    return await _dbContext.KemPreKeys
                        .AsNoTracking()
                        .Where(key => key.UserId == userId && key.IsLastResort && (!requireMlDsa || key.MlDsaSignature != null))
                        .OrderByDescending(key => key.CreatedAtUtc)
                        .FirstOrDefaultAsync();
                }

                DateTime now = DateTime.UtcNow;
                int claimed = await _dbContext.KemPreKeys
                    .Where(key => key.Id == candidate.Id && !key.IsClaimed)
                    .ExecuteUpdateAsync(setters => setters
                        .SetProperty(key => key.IsClaimed, true)
                        .SetProperty(key => key.ClaimedAtUtc, now));

                if (claimed == 1)
                    return candidate;
            }
        }

        private async Task NotifyIfPreKeysLowAsync(Guid userId, bool claimedX25519, bool claimedKem)
        {
            if (!claimedX25519 && !claimedKem)
                return;

            int x25519Available = await _dbContext.OneTimePreKeys.CountAsync(key => key.UserId == userId && !key.IsClaimed);
            int kemAvailable = await _dbContext.KemPreKeys.CountAsync(key => key.UserId == userId && !key.IsLastResort && !key.IsClaimed);

            if ((claimedX25519 && x25519Available < LowPreKeyThreshold) || (claimedKem && kemAvailable < LowPreKeyThreshold))
                await _notifier.PreKeysLowAsync(userId, x25519Available, kemAvailable);
        }
    }
}
