using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Identity;
using Microsoft.AspNetCore.Mvc;
using Microsoft.EntityFrameworkCore;
using Server.Database;
using Server.Entities.PreKeys;
using Shared.DTO;
using Shared.DTO.X3DH;
using System.Security.Claims;

namespace Server.Controllers
{
    [ApiController]
    [Route("api/prekeys")]
    [Authorize(AuthenticationSchemes = JwtBearerDefaults.AuthenticationScheme)]
    public class PreKeysController : ControllerBase
    {
        private const int PublicKeyLength = 32;
        private const int SignatureLength = 64;
        private const int KemPublicKeyLength = 1184;
        public const int MlDsaPublicKeyLength = 1952;
        public const int MlDsaSignatureLength = 3309;
        private const int MinimumEncryptedPayloadLength = 29;
        private const int MinimumOneTimePreKeysPerUpload = 25;
        private const int MaximumOneTimePreKeysPerUpload = 100;
        private const int MinimumKemOneTimePreKeysPerUpload = 1;
        private const int MaximumKemOneTimePreKeysPerUpload = 100;
        private static readonly TimeSpan SignedPreKeyLifetime = TimeSpan.FromHours(48);

        private readonly AppDbContext _dbContext;
        private readonly UserManager<ApplicationUser> _userManager;

        public PreKeysController(
            AppDbContext dbContext,
            UserManager<ApplicationUser> userManager)
        {
            _dbContext = dbContext;
            _userManager = userManager;
        }

        [HttpPost("signed")]
        public async Task<ActionResult> UploadSignedPreKey(UploadSignedPreKeyRequest request)
        {
            string? validationError = ValidateSignedPreKeyRequest(request);

            if (validationError is not null)
                return BadRequest(validationError);

            ApplicationUser? user = await GetCurrentUserAsync();

            if (user is null)
                return Unauthorized();

            List<SignedPreKey> existingKeys = await _dbContext.SignedPreKeys
                .Where(key => key.UserId == user.Id)
                .ToListAsync();

            _dbContext.SignedPreKeys.RemoveRange(existingKeys);

            var signedPreKey = new SignedPreKey
            {
                Id = Guid.NewGuid(),
                UserId = user.Id,
                KeyId = request.KeyId,
                PublicKey = request.PublicKey,
                Signature = request.Signature,
                MlDsaSignature = request.MlDsaSignature,
                CreatedAtUtc = DateTime.UtcNow,
                ExpiresAtUtc = DateTime.UtcNow.Add(SignedPreKeyLifetime)
            };

            _dbContext.SignedPreKeys.Add(signedPreKey);

            await _dbContext.SaveChangesAsync();

            return NoContent();
        }

        /// <summary>
        /// ML-DSA-65 identity key of an account created before NOX 5.0. The key is derived from the Ed25519 identity,
        /// so every device of the account sends the same one; a different key is refused (409): a new identity goes
        /// through recover-bundle. Clients authenticate the key with the fingerprint, the server only stores it.
        /// </summary>
        [HttpPut("mldsa-identity")]
        public async Task<ActionResult> SetMlDsaIdentityKey(SetMlDsaIdentityKeyRequest request)
        {
            if (request.PublicKey is null || request.PublicKey.Length != MlDsaPublicKeyLength)
                return BadRequest($"ML-DSA identity public key must be {MlDsaPublicKeyLength} bytes.");

            ApplicationUser? user = await GetCurrentUserAsync();

            if (user is null)
                return Unauthorized();

            if (user.MlDsaPublicKey is not null)
                return user.MlDsaPublicKey.AsSpan().SequenceEqual(request.PublicKey)
                    ? NoContent()
                    : Conflict("A different ML-DSA identity key is already set.");

            user.MlDsaPublicKey = request.PublicKey;
            await _dbContext.SaveChangesAsync();

            return NoContent();
        }

        [HttpPut("recover-bundle")]
        public async Task<ActionResult> RecoverIdentityBundle(RecoverIdentityBundleRequest request)
        {
            string? validationError = ValidateRecoveryRequest(request);

            if (validationError is not null)
                return BadRequest(validationError);

            ApplicationUser? user = await GetCurrentUserAsync();

            if (user is null)
                return Unauthorized();

            bool passwordIsValid = await _userManager.CheckPasswordAsync(user, request.Password);

            if (!passwordIsValid)
                return Unauthorized("Password confirmation failed.");

            await using var transaction = await _dbContext.Database.BeginTransactionAsync();

            try
            {
                List<SignedPreKey> existingSignedPreKeys = await _dbContext.SignedPreKeys
                    .Where(key => key.UserId == user.Id)
                    .ToListAsync();

                List<OneTimePreKey> existingOneTimePreKeys = await _dbContext.OneTimePreKeys
                    .Where(key => key.UserId == user.Id)
                    .ToListAsync();

                // The KEM prekeys are signed by the previous identity: they are always removed, also when an
                // old client (without KEM prekeys) recovers the identity.
                List<KemPreKey> existingKemPreKeys = await _dbContext.KemPreKeys
                    .Where(key => key.UserId == user.Id)
                    .ToListAsync();

                _dbContext.SignedPreKeys.RemoveRange(existingSignedPreKeys);
                _dbContext.OneTimePreKeys.RemoveRange(existingOneTimePreKeys);
                _dbContext.KemPreKeys.RemoveRange(existingKemPreKeys);

                user.X25519PublicKey = request.X25519IdentityPublicKey;
                user.Ed25519PublicKey = request.Ed25519IdentityPublicKey;
                // Derived from the previous Ed25519 identity: replaced, or removed when an older client recovers.
                user.MlDsaPublicKey = request.MlDsaIdentityPublicKey;
                user.EncryptedKeyPayload = request.EncryptedKeyPayload;
                user.VaultVersion++;

                await _dbContext.SaveChangesAsync();

                DateTime now = DateTime.UtcNow;

                _dbContext.SignedPreKeys.Add(new SignedPreKey
                {
                    Id = Guid.NewGuid(),
                    UserId = user.Id,
                    KeyId = request.SignedPreKeyId,
                    PublicKey = request.SignedPreKeyPublicKey,
                    Signature = request.SignedPreKeySignature,
                    MlDsaSignature = request.MlDsaIdentityPublicKey is null ? null : request.SignedPreKeyMlDsaSignature,
                    CreatedAtUtc = now,
                    ExpiresAtUtc = now.Add(SignedPreKeyLifetime)
                });

                _dbContext.OneTimePreKeys.AddRange(request.OneTimePreKeys.Select(key =>
                    new OneTimePreKey
                    {
                        Id = Guid.NewGuid(),
                        UserId = user.Id,
                        KeyId = key.KeyId,
                        PublicKey = key.PublicKey,
                        CreatedAtUtc = now,
                        IsClaimed = false
                    }));

                if (request.KemLastResortPreKey is not null)
                    _dbContext.KemPreKeys.Add(NewKemPreKey(user.Id, request.KemLastResortPreKey, isLastResort: true, now));

                if (request.KemOneTimePreKeys is not null)
                    _dbContext.KemPreKeys.AddRange(request.KemOneTimePreKeys.Select(key => NewKemPreKey(user.Id, key, isLastResort: false, now)));

                await _dbContext.SaveChangesAsync();
                await transaction.CommitAsync();

                return NoContent();
            }
            catch
            {
                await transaction.RollbackAsync();
                throw;
            }
        }

        [HttpPost("one-time")]
        public async Task<ActionResult> UploadOneTimePreKeys(UploadOneTimePreKeysRequest request)
        {
            string? validationError = ValidateOneTimePreKeysRequest(request);

            if (validationError is not null)
                return BadRequest(validationError);

            ApplicationUser? user = await GetCurrentUserAsync();

            if (user is null)
                return Unauthorized();

            int[] requestedKeyIds = request.Keys
                .Select(key => key.KeyId)
                .ToArray();

            bool hasDuplicateKeyIdsInRequest = requestedKeyIds.Length != requestedKeyIds.Distinct().Count();

            if (hasDuplicateKeyIdsInRequest)
                return BadRequest("One-time prekey KeyId values must be unique in the request.");

            List<int> existingKeyIds = await _dbContext.OneTimePreKeys
                .Where(key => key.UserId == user.Id && requestedKeyIds.Contains(key.KeyId))
                .Select(key => key.KeyId)
                .ToListAsync();

            if (existingKeyIds.Count > 0)
                return Conflict($"One or more one-time prekey KeyId values already exist: {string.Join(", ", existingKeyIds)}.");

            var now = DateTime.UtcNow;

            List<OneTimePreKey> oneTimePreKeys = request.Keys
                .Select(key => new OneTimePreKey
                {
                    Id = Guid.NewGuid(),
                    UserId = user.Id,
                    KeyId = key.KeyId,
                    PublicKey = key.PublicKey,
                    CreatedAtUtc = now,
                    IsClaimed = false
                })
                .ToList();

            _dbContext.OneTimePreKeys.AddRange(oneTimePreKeys);

            await _dbContext.SaveChangesAsync();

            return NoContent();
        }

        [HttpPost("kem/one-time")]
        public async Task<ActionResult> UploadKemOneTimePreKeys(UploadKemOneTimePreKeysRequest request)
        {
            string? validationError = ValidateKemOneTimePreKeys(request.Keys);

            if (validationError is not null)
                return BadRequest(validationError);

            ApplicationUser? user = await GetCurrentUserAsync();

            if (user is null)
                return Unauthorized();

            int[] requestedKeyIds = request.Keys.Select(key => key.KeyId).ToArray();

            List<int> existingKeyIds = await _dbContext.KemPreKeys
                .Where(key => key.UserId == user.Id && requestedKeyIds.Contains(key.KeyId))
                .Select(key => key.KeyId)
                .ToListAsync();

            if (existingKeyIds.Count > 0)
                return Conflict($"One or more ML-KEM prekey KeyId values already exist: {string.Join(", ", existingKeyIds)}.");

            DateTime now = DateTime.UtcNow;
            _dbContext.KemPreKeys.AddRange(request.Keys.Select(key => NewKemPreKey(user.Id, key, isLastResort: false, now)));

            await _dbContext.SaveChangesAsync();

            return NoContent();
        }

        [HttpPut("kem/last-resort")]
        public async Task<ActionResult> UploadKemLastResortPreKey(KemPreKeyDto request)
        {
            string? validationError = ValidateKemPreKey(request, "ML-KEM last-resort prekey");

            if (validationError is not null)
                return BadRequest(validationError);

            ApplicationUser? user = await GetCurrentUserAsync();

            if (user is null)
                return Unauthorized();

            await using var transaction = await _dbContext.Database.BeginTransactionAsync();

            List<KemPreKey> previous = await _dbContext.KemPreKeys
                .Where(key => key.UserId == user.Id && key.IsLastResort)
                .ToListAsync();

            bool idUsedByOneTimeKey = await _dbContext.KemPreKeys
                .AnyAsync(key => key.UserId == user.Id && !key.IsLastResort && key.KeyId == request.KeyId);

            if (idUsedByOneTimeKey)
                return Conflict("The ML-KEM prekey KeyId is already used.");

            _dbContext.KemPreKeys.RemoveRange(previous);
            await _dbContext.SaveChangesAsync();

            _dbContext.KemPreKeys.Add(NewKemPreKey(user.Id, request, isLastResort: true, DateTime.UtcNow));
            await _dbContext.SaveChangesAsync();
            await transaction.CommitAsync();

            return NoContent();
        }

        [HttpPut("kem/reset")]
        public async Task<ActionResult> ResetKemPreKeys(ResetKemPreKeysRequest request)
        {
            string? validationError = ValidateKemPreKey(request.LastResort, "ML-KEM last-resort prekey");

            if (validationError is null && request.OneTimeKeys.Count > 0)
                validationError = ValidateKemOneTimePreKeys(request.OneTimeKeys);

            if (validationError is null && request.OneTimeKeys.Any(key => key.KeyId == request.LastResort.KeyId))
                validationError = "ML-KEM prekey KeyId values must be unique in the request.";

            if (validationError is not null)
                return BadRequest(validationError);

            ApplicationUser? user = await GetCurrentUserAsync();

            if (user is null)
                return Unauthorized();

            await using var transaction = await _dbContext.Database.BeginTransactionAsync();

            List<KemPreKey> existing = await _dbContext.KemPreKeys
                .Where(key => key.UserId == user.Id)
                .ToListAsync();

            _dbContext.KemPreKeys.RemoveRange(existing);
            await _dbContext.SaveChangesAsync();

            DateTime now = DateTime.UtcNow;
            _dbContext.KemPreKeys.Add(NewKemPreKey(user.Id, request.LastResort, isLastResort: true, now));
            _dbContext.KemPreKeys.AddRange(request.OneTimeKeys.Select(key => NewKemPreKey(user.Id, key, isLastResort: false, now)));

            await _dbContext.SaveChangesAsync();
            await transaction.CommitAsync();

            return NoContent();
        }

        [HttpGet("status")]
        public async Task<ActionResult<PreKeyStatusResponse>> GetStatus()
        {
            ApplicationUser? user = await GetCurrentUserAsync();

            if (user is null)
                return Unauthorized();

            SignedPreKey? signedPreKey = await _dbContext.SignedPreKeys
                .SingleOrDefaultAsync(key => key.UserId == user.Id);

            List<OneTimePreKeyDto> availableOneTimePreKeys = await _dbContext.OneTimePreKeys
                .Where(key => key.UserId == user.Id && !key.IsClaimed)
                .OrderBy(key => key.KeyId)
                .Select(key => new OneTimePreKeyDto
                {
                    KeyId = key.KeyId,
                    PublicKey = key.PublicKey
                })
                .ToListAsync();

            List<int> availableKemOneTimeIds = await _dbContext.KemPreKeys
                .Where(key => key.UserId == user.Id && !key.IsLastResort && !key.IsClaimed)
                .OrderBy(key => key.KeyId)
                .Select(key => key.KeyId)
                .ToListAsync();

            int? lastResortKemId = await _dbContext.KemPreKeys
                .Where(key => key.UserId == user.Id && key.IsLastResort)
                .Select(key => (int?)key.KeyId)
                .FirstOrDefaultAsync();

            int kemWithoutMlDsa = await _dbContext.KemPreKeys
                .CountAsync(key => key.UserId == user.Id && (key.IsLastResort || !key.IsClaimed) && key.MlDsaSignature == null);

            var response = new PreKeyStatusResponse
            {
                HasSignedPreKey = signedPreKey is not null,
                SignedPreKeyId = signedPreKey?.KeyId,
                SignedPreKeyCreatedAtUtc = signedPreKey?.CreatedAtUtc,
                SignedPreKeyExpiresAtUtc = signedPreKey?.ExpiresAtUtc,
                AvailableOneTimePreKeys = availableOneTimePreKeys.Count,
                AvailableOneTimePreKeyDetails = availableOneTimePreKeys,
                AvailableKemOneTimePreKeys = availableKemOneTimeIds.Count,
                AvailableKemOneTimePreKeyIds = availableKemOneTimeIds,
                HasLastResortKemPreKey = lastResortKemId is not null,
                LastResortKemPreKeyId = lastResortKemId,
                SupportsMlDsa = true,
                MlDsaIdentityPublicKey = user.MlDsaPublicKey,
                SignedPreKeyHasMlDsaSignature = signedPreKey?.MlDsaSignature is not null,
                KemPreKeysWithoutMlDsaSignature = kemWithoutMlDsa
            };

            return Ok(response);
        }

        private static KemPreKey NewKemPreKey(Guid userId, KemPreKeyDto key, bool isLastResort, DateTime now) => new()
        {
            Id = Guid.NewGuid(),
            UserId = userId,
            KeyId = key.KeyId,
            PublicKey = key.PublicKey,
            Signature = key.Signature,
            MlDsaSignature = key.MlDsaSignature,
            IsLastResort = isLastResort,
            IsClaimed = false,
            CreatedAtUtc = now
        };

        private async Task<ApplicationUser?> GetCurrentUserAsync()
        {
            string? userIdValue = User.FindFirstValue(ClaimTypes.NameIdentifier)
                ?? User.FindFirstValue("sub");

            if (string.IsNullOrWhiteSpace(userIdValue))
                return null;

            return await _userManager.FindByIdAsync(userIdValue);
        }

        private static string? ValidateSignedPreKeyRequest(UploadSignedPreKeyRequest request)
        {
            if (request.KeyId < 0)
                return "SignedPreKey KeyId must be non-negative.";

            if (request.PublicKey.Length != PublicKeyLength)
                return $"SignedPreKey PublicKey must be {PublicKeyLength} bytes.";

            if (request.Signature.Length != SignatureLength)
                return $"SignedPreKey Signature must be {SignatureLength} bytes.";

            if (request.MlDsaSignature is not null && request.MlDsaSignature.Length != MlDsaSignatureLength)
                return $"SignedPreKey MlDsaSignature must be {MlDsaSignatureLength} bytes.";

            return null;
        }

        private static string? ValidateOneTimePreKeysRequest(UploadOneTimePreKeysRequest request)
        {
            if (request.Keys.Count < MinimumOneTimePreKeysPerUpload)
                return $"At least {MinimumOneTimePreKeysPerUpload} one-time prekeys are required.";

            if (request.Keys.Count > MaximumOneTimePreKeysPerUpload)
                return $"At most {MaximumOneTimePreKeysPerUpload} one-time prekeys can be uploaded at once.";

            foreach (OneTimePreKeyDto key in request.Keys)
            {
                if (key.KeyId < 0)
                    return "One-time prekey KeyId must be non-negative.";

                if (key.PublicKey.Length != PublicKeyLength)
                    return $"One-time prekey PublicKey must be {PublicKeyLength} bytes.";
            }

            return null;
        }

        private static string? ValidateKemPreKey(KemPreKeyDto? key, string name)
        {
            if (key is null)
                return $"{name} is required.";

            if (key.KeyId < 0)
                return $"{name} KeyId must be non-negative.";

            if (key.PublicKey is null || key.PublicKey.Length != KemPublicKeyLength)
                return $"{name} PublicKey must be {KemPublicKeyLength} bytes.";

            if (key.Signature is null || key.Signature.Length != SignatureLength)
                return $"{name} Signature must be {SignatureLength} bytes.";

            if (key.MlDsaSignature is not null && key.MlDsaSignature.Length != MlDsaSignatureLength)
                return $"{name} MlDsaSignature must be {MlDsaSignatureLength} bytes.";

            return null;
        }

        private static string? ValidateKemOneTimePreKeys(List<KemPreKeyDto>? keys)
        {
            if (keys is null || keys.Count < MinimumKemOneTimePreKeysPerUpload)
                return $"At least {MinimumKemOneTimePreKeysPerUpload} ML-KEM one-time prekey is required.";

            if (keys.Count > MaximumKemOneTimePreKeysPerUpload)
                return $"At most {MaximumKemOneTimePreKeysPerUpload} ML-KEM one-time prekeys can be uploaded at once.";

            foreach (KemPreKeyDto key in keys)
            {
                string? error = ValidateKemPreKey(key, "ML-KEM one-time prekey");
                if (error is not null)
                    return error;
            }

            if (keys.Select(key => key.KeyId).Distinct().Count() != keys.Count)
                return "ML-KEM prekey KeyId values must be unique in the request.";

            return null;
        }

        private static string? ValidateRecoveryRequest(RecoverIdentityBundleRequest request)
        {
            if (string.IsNullOrWhiteSpace(request.Password))
                return "Password confirmation is required.";

            if (request.EncryptedKeyPayload.Length < MinimumEncryptedPayloadLength)
                return "EncryptedKeyPayload is too short.";

            if (request.X25519IdentityPublicKey.Length != PublicKeyLength)
                return $"X25519 identity public key must be {PublicKeyLength} bytes.";

            if (request.Ed25519IdentityPublicKey.Length != PublicKeyLength)
                return $"Ed25519 identity public key must be {PublicKeyLength} bytes.";

            if (request.SignedPreKeyId < 0)
                return "SignedPreKey KeyId must be non-negative.";

            if (request.SignedPreKeyPublicKey.Length != PublicKeyLength)
                return $"SignedPreKey PublicKey must be {PublicKeyLength} bytes.";

            if (request.SignedPreKeySignature.Length != SignatureLength)
                return $"SignedPreKey Signature must be {SignatureLength} bytes.";

            if (request.MlDsaIdentityPublicKey is not null)
            {
                if (request.MlDsaIdentityPublicKey.Length != MlDsaPublicKeyLength)
                    return $"ML-DSA identity public key must be {MlDsaPublicKeyLength} bytes.";

                if (request.SignedPreKeyMlDsaSignature is null || request.SignedPreKeyMlDsaSignature.Length != MlDsaSignatureLength)
                    return $"SignedPreKey MlDsaSignature must be {MlDsaSignatureLength} bytes.";
            }

            var oneTimePreKeyRequest = new UploadOneTimePreKeysRequest
            {
                Keys = request.OneTimePreKeys
            };

            string? oneTimePreKeyError = ValidateOneTimePreKeysRequest(oneTimePreKeyRequest);

            if (oneTimePreKeyError is not null)
                return oneTimePreKeyError;

            int distinctKeyIds = request.OneTimePreKeys
                .Select(key => key.KeyId)
                .Distinct()
                .Count();

            if (distinctKeyIds != request.OneTimePreKeys.Count)
                return "One-time prekey KeyId values must be unique in the request.";

            if (request.KemLastResortPreKey is not null)
            {
                string? error = ValidateKemPreKey(request.KemLastResortPreKey, "ML-KEM last-resort prekey");
                if (error is not null)
                    return error;
            }

            if (request.KemOneTimePreKeys is { Count: > 0 })
            {
                string? error = ValidateKemOneTimePreKeys(request.KemOneTimePreKeys);
                if (error is not null)
                    return error;

                if (request.KemLastResortPreKey is not null &&
                    request.KemOneTimePreKeys.Any(key => key.KeyId == request.KemLastResortPreKey.KeyId))
                    return "ML-KEM prekey KeyId values must be unique in the request.";
            }

            return null;
        }
    }
}
