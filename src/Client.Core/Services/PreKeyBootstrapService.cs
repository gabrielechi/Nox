using Client.Core.Interfaces;
using Client.Core.Models;
using CryptoEngine.Interfaces;
using CryptoEngine.Models;
using CryptoEngine.Services;
using Shared.DTO;
using Shared.DTO.X3DH;
using System.Security.Cryptography;

namespace Client.Core.Services
{
    /// <summary>
    /// Keeps the prekeys on the server in line with the vault: signed prekey (rotated every 48 h), X25519
    /// one-time prekeys and, for the chat, ML-KEM-768 one-time and last-resort prekeys. The server is topped
    /// up to <see cref="TargetOneTimePreKeys"/> keys of each kind when it has <see cref="RefillThreshold"/> or fewer.
    /// <para>
    /// NOX 5.0: the signed prekey and every ML-KEM prekey are signed with Ed25519 and with the ML-DSA-65 identity key.
    /// On a server that supports it, the ML-DSA identity key is published once, and keys uploaded by an older client
    /// (only Ed25519) are replaced: the signed prekey is rotated and the ML-KEM keys are reset.
    /// </para>
    /// </summary>
    public class PreKeyBootstrapService : IPreKeyBootstrapService
    {
        public const int TargetOneTimePreKeys = 50;
        /// <summary>At or below this number the server is refilled (the server asks for it below 20).</summary>
        public const int RefillThreshold = 25;
        // The server accepts at least 25 X25519 one-time prekeys per upload (NOX 3.x rule) and at most 100.
        private const int MinimumX25519Upload = 25;
        private const int MaximumUpload = 100;
        private static readonly TimeSpan SignedPreKeyLifetime = TimeSpan.FromHours(48);
        private static readonly TimeSpan PreviousSignedPreKeyRetention = TimeSpan.FromHours(25);
        private static readonly TimeSpan KemLastResortLifetime = TimeSpan.FromHours(48);
        private static readonly TimeSpan RetiredKemPreKeyRetention = TimeSpan.FromDays(7);

        private readonly IKeyPairService _keyPairService;
        private readonly IKemService _kemService;

        public PreKeyBootstrapService(IKeyPairService keyPairService) : this(keyPairService, new MlKemService())
        {
        }

        public PreKeyBootstrapService(IKeyPairService keyPairService, IKemService kemService)
        {
            _keyPairService = keyPairService;
            _kemService = kemService;
        }

        /// <summary>True when the last check had to replace the ML-KEM keys (vault saved by a NOX 3.x client).</summary>
        public bool LastCheckResetKemPreKeys { get; private set; }

        public async Task<bool> EnsurePreKeysAsync(
            ApiClient apiClient,
            UserKeyPayload vault,
            CancellationToken cancellationToken = default)
        {
            PreKeyStatusResponse status = await apiClient.GetPreKeyStatusAsync(cancellationToken);
            bool changed = PruneExpiredKeyMaterial(vault);
            LastCheckResetKemPreKeys = false;

            if (!ServerAvailableOneTimePreKeysMatchVault(status, vault))
                throw new PreKeySynchronizationException();

            bool mlDsa = status.SupportsMlDsa == true;
            if (mlDsa)
            {
                byte[] identity = IdentityKeys.MlDsaPublicKey(vault);
                if (status.MlDsaIdentityPublicKey is null)
                    await apiClient.SetMlDsaIdentityKeyAsync(identity, cancellationToken);
                else if (!status.MlDsaIdentityPublicKey.AsSpan().SequenceEqual(identity))
                    throw new PreKeySynchronizationException(); // the server has the key of another identity
            }

            bool signedPreKeyMustRotate =
                (mlDsa && status.SignedPreKeyHasMlDsaSignature != true) ||
                !status.HasSignedPreKey ||
                vault.SignedPreKey is null ||
                status.SignedPreKeyId != vault.SignedPreKey.KeyId ||
                DateTime.UtcNow - vault.SignedPreKey.CreatedAtUtc >= SignedPreKeyLifetime ||
                status.SignedPreKeyExpiresAtUtc is DateTime expiresAtUtc && expiresAtUtc <= DateTime.UtcNow;

            if (signedPreKeyMustRotate)
            {
                await CreateAndUploadSignedPreKeyAsync(
                    apiClient,
                    vault,
                    cancellationToken);
                changed = true;
            }

            if (status.AvailableOneTimePreKeys <= RefillThreshold)
            {
                int countToGenerate = Math.Clamp(TargetOneTimePreKeys - status.AvailableOneTimePreKeys, MinimumX25519Upload, MaximumUpload);

                await CreateAndUploadOneTimePreKeysAsync(
                    apiClient,
                    vault,
                    countToGenerate,
                    cancellationToken);
                changed = true;
            }

            // A server older than NOX 4.0 does not report ML-KEM keys: the chat is not available there.
            if (status.AvailableKemOneTimePreKeys is int availableKem)
                changed |= await EnsureKemPreKeysAsync(apiClient, vault, status, availableKem, cancellationToken);

            return changed;
        }

        private async Task<bool> EnsureKemPreKeysAsync(
            ApiClient apiClient,
            UserKeyPayload vault,
            PreKeyStatusResponse status,
            int availableKem,
            CancellationToken cancellationToken)
        {
            if (!ServerKemPreKeysMatchVault(status, vault) || status.KemPreKeysWithoutMlDsaSignature > 0)
            {
                // Also when the server still offers keys of an older client, signed only with Ed25519: a NOX 5.0
                // sender would not use them.
                // The vault lost (or never had) the private keys of what the server offers, e.g. a NOX 3.x
                // client saved the vault without the KEM fields. Only the KEM keys are replaced: the identity
                // and the X25519 keys are fine.
                await ResetKemPreKeysAsync(apiClient, vault, cancellationToken);
                LastCheckResetKemPreKeys = true;
                return true;
            }

            bool changed = false;
            DateTime now = DateTime.UtcNow;
            if (vault.KemLastResortPreKey is null ||
                status.HasLastResortKemPreKey != true ||
                now - vault.KemLastResortPreKey.CreatedAtUtc >= KemLastResortLifetime)
            {
                ClientKemPreKeyState lastResort = GenerateKemPreKey(vault, now);
                await apiClient.UploadKemLastResortPreKeyAsync(ToDto(vault, lastResort, KemPreKeyKind.LastResort), cancellationToken);
                RetireLastResort(vault, now);
                vault.KemLastResortPreKey = lastResort;
                changed = true;
            }

            if (availableKem <= RefillThreshold)
            {
                int count = Math.Min(TargetOneTimePreKeys - availableKem, MaximumUpload);
                List<ClientKemPreKeyState> keys = Enumerable.Range(0, count).Select(_ => GenerateKemPreKey(vault, now)).ToList();
                await apiClient.UploadKemOneTimePreKeysAsync(new UploadKemOneTimePreKeysRequest
                {
                    Keys = keys.Select(key => ToDto(vault, key, KemPreKeyKind.OneTime)).ToList()
                }, cancellationToken);
                vault.KemOneTimePreKeys.AddRange(keys);
                changed = true;
            }

            return changed;
        }

        /// <summary>Replaces every ML-KEM key of the user on the server with a fresh last-resort key and 50 one-time keys.</summary>
        public async Task ResetKemPreKeysAsync(ApiClient apiClient, UserKeyPayload vault, CancellationToken cancellationToken = default)
        {
            DateTime now = DateTime.UtcNow;
            // A vault saved by NOX 3.x restarts the ids from 1: messages already on their way may name old keys with
            // those ids. New keys start from a random high id, so an old id never points to a different key.
            vault.NextKemPreKeyId = Math.Max(vault.NextKemPreKeyId, RandomNumberGenerator.GetInt32(1_000_000, 1_000_000_000));
            ClientKemPreKeyState lastResort = GenerateKemPreKey(vault, now);
            List<ClientKemPreKeyState> oneTime = Enumerable.Range(0, TargetOneTimePreKeys).Select(_ => GenerateKemPreKey(vault, now)).ToList();

            await apiClient.ResetKemPreKeysAsync(new ResetKemPreKeysRequest
            {
                LastResort = ToDto(vault, lastResort, KemPreKeyKind.LastResort),
                OneTimeKeys = oneTime.Select(key => ToDto(vault, key, KemPreKeyKind.OneTime)).ToList()
            }, cancellationToken);

            // Keys still in the vault may decrypt messages already on their way: kept for a week, never offered again.
            foreach (ClientKemPreKeyState old in vault.KemOneTimePreKeys.Where(key => key.RetiredAtUtc is null))
                old.RetiredAtUtc = now;
            RetireLastResort(vault, now);
            vault.KemLastResortPreKey = lastResort;
            vault.KemOneTimePreKeys.AddRange(oneTime);
        }

        public void PrepareFreshRecoveryBundle(
            UserKeyPayload vault,
            bool preservePreviousDecryptionKeys)
        {
            ArgumentNullException.ThrowIfNull(vault);

            DateTime now = DateTime.UtcNow;

            if (preservePreviousDecryptionKeys)
            {
                ArchiveCurrentSignedPreKey(vault, now);

                foreach (ClientOneTimePreKeyState oneTimePreKey in vault.OneTimePreKeys)
                {
                    oneTimePreKey.IsUsed = true;
                    oneTimePreKey.IsUploaded = false;
                    oneTimePreKey.RetiredAtUtc = now;
                }

                foreach (ClientKemPreKeyState kemPreKey in vault.KemOneTimePreKeys.Where(key => key.RetiredAtUtc is null))
                    kemPreKey.RetiredAtUtc = now;
                RetireLastResort(vault, now);
            }
            else
            {
                vault.SignedPreKey = null;
                vault.PreviousSignedPreKeys.Clear();
                vault.OneTimePreKeys.Clear();
                vault.KemOneTimePreKeys.Clear();
                vault.KemLastResortPreKey = null;
                vault.PreviousKemLastResortPreKeys.Clear();
            }

            vault.SignedPreKey = GenerateSignedPreKey(vault, now);

            List<ClientOneTimePreKeyState> freshOneTimePreKeys = GenerateOneTimePreKeys(
                vault,
                TargetOneTimePreKeys,
                now,
                isUploaded: true);

            vault.OneTimePreKeys.AddRange(freshOneTimePreKeys);

            vault.KemLastResortPreKey = GenerateKemPreKey(vault, now);
            vault.KemOneTimePreKeys.AddRange(Enumerable.Range(0, TargetOneTimePreKeys).Select(_ => GenerateKemPreKey(vault, now)));
            PruneExpiredKeyMaterial(vault);
        }

        /// <summary>ML-KEM keys of a recovery bundle prepared by <see cref="PrepareFreshRecoveryBundle"/>, signed with the vault identity.</summary>
        public (KemPreKeyDto LastResort, List<KemPreKeyDto> OneTime) BuildKemRecoveryKeys(UserKeyPayload vault)
        {
            ClientKemPreKeyState lastResort = vault.KemLastResortPreKey
                ?? throw new InvalidOperationException(Texts.T("CouldNotGenerateASignedPre"));
            return (ToDto(vault, lastResort, KemPreKeyKind.LastResort),
                vault.KemOneTimePreKeys.Where(key => key.RetiredAtUtc is null)
                    .Select(key => ToDto(vault, key, KemPreKeyKind.OneTime)).ToList());
        }

        private async Task CreateAndUploadSignedPreKeyAsync(
            ApiClient apiClient,
            UserKeyPayload vault,
            CancellationToken cancellationToken)
        {
            DateTime now = DateTime.UtcNow;
            ClientSignedPreKeyState newSignedPreKey = GenerateSignedPreKey(vault, now);

            var request = new UploadSignedPreKeyRequest
            {
                KeyId = newSignedPreKey.KeyId,
                PublicKey = newSignedPreKey.PublicKey,
                Signature = newSignedPreKey.Signature,
                MlDsaSignature = SignedPreKeyMlDsaSignature(vault, newSignedPreKey)
            };

            await apiClient.UploadSignedPreKeyAsync(
                request,
                cancellationToken);

            ArchiveCurrentSignedPreKey(vault, now);
            vault.SignedPreKey = newSignedPreKey;
        }

        private async Task CreateAndUploadOneTimePreKeysAsync(
            ApiClient apiClient,
            UserKeyPayload vault,
            int count,
            CancellationToken cancellationToken)
        {
            List<ClientOneTimePreKeyState> newPreKeys = GenerateOneTimePreKeys(
                vault,
                count,
                DateTime.UtcNow,
                isUploaded: false);

            List<OneTimePreKeyDto> requestKeys = newPreKeys
                .Select(preKey => new OneTimePreKeyDto
                {
                    KeyId = preKey.KeyId,
                    PublicKey = preKey.PublicKey
                })
                .ToList();

            var request = new UploadOneTimePreKeysRequest
            {
                Keys = requestKeys
            };

            await apiClient.UploadOneTimePreKeysAsync(
                request,
                cancellationToken);

            foreach (ClientOneTimePreKeyState preKey in newPreKeys)
            {
                preKey.IsUploaded = true;
                vault.OneTimePreKeys.Add(preKey);
            }
        }

        private ClientSignedPreKeyState GenerateSignedPreKey(
            UserKeyPayload vault,
            DateTime createdAtUtc)
        {
            var signedPreKey = _keyPairService.GenerateX25519KeyPair();

            int currentKeyId = vault.SignedPreKey?.KeyId ?? 0;
            int keyId = Math.Max(vault.NextSignedPreKeyId, currentKeyId + 1);

            if (keyId < 1)
                keyId = 1;

            vault.NextSignedPreKeyId = checked(keyId + 1);

            byte[] message = X3dhService.BuildSignedPreKeySignatureMessage(
                keyId,
                signedPreKey.PublicKey);

            byte[] signature = _keyPairService.Sign(
                message,
                vault.Ed25519IdentityPrivateKey);

            return new ClientSignedPreKeyState
            {
                KeyId = keyId,
                PublicKey = signedPreKey.PublicKey,
                PrivateKey = signedPreKey.PrivateKey,
                Signature = signature,
                CreatedAtUtc = createdAtUtc
            };
        }

        private List<ClientOneTimePreKeyState> GenerateOneTimePreKeys(
            UserKeyPayload vault,
            int count,
            DateTime createdAtUtc,
            bool isUploaded)
        {
            var generatedPreKeys = new List<ClientOneTimePreKeyState>(count);

            for (int i = 0; i < count; i++)
            {
                var oneTimePreKey = _keyPairService.GenerateX25519KeyPair();

                int keyId = Math.Max(vault.NextOneTimePreKeyId, 1);
                vault.NextOneTimePreKeyId = checked(keyId + 1);

                generatedPreKeys.Add(new ClientOneTimePreKeyState
                {
                    KeyId = keyId,
                    PublicKey = oneTimePreKey.PublicKey,
                    PrivateKey = oneTimePreKey.PrivateKey,
                    IsUploaded = isUploaded,
                    IsUsed = false,
                    CreatedAtUtc = createdAtUtc
                });
            }

            return generatedPreKeys;
        }

        private ClientKemPreKeyState GenerateKemPreKey(UserKeyPayload vault, DateTime createdAtUtc)
        {
            int keyId = Math.Max(vault.NextKemPreKeyId, 1);
            vault.NextKemPreKeyId = checked(keyId + 1);
            return new ClientKemPreKeyState
            {
                KeyId = keyId,
                PrivateKey = _kemService.GenerateKeyPair().PrivateKey,
                CreatedAtUtc = createdAtUtc
            };
        }

        /// <summary>
        /// ML-DSA-65 signature of a signed prekey: the same message as the Ed25519 one, signed with the identity of the
        /// vault. Deterministic, so it is rebuilt instead of being stored in the vault.
        /// </summary>
        public static byte[] SignedPreKeyMlDsaSignature(UserKeyPayload vault, ClientSignedPreKeyState signedPreKey) =>
            IdentityKeys.SignWithMlDsa(vault, X3dhService.BuildSignedPreKeySignatureMessage(signedPreKey.KeyId, signedPreKey.PublicKey));

        /// <summary>Public key (rebuilt from the seed) and its Ed25519 and ML-DSA-65 signatures with the identity of the vault.</summary>
        private KemPreKeyDto ToDto(UserKeyPayload vault, ClientKemPreKeyState key, KemPreKeyKind kind)
        {
            byte[] publicKey = _kemService.GetPublicKey(key.PrivateKey);
            byte[] message = PqxdhService.BuildKemPreKeySignatureMessage(kind, key.KeyId, publicKey);
            return new KemPreKeyDto
            {
                KeyId = key.KeyId,
                PublicKey = publicKey,
                Signature = _keyPairService.Sign(message, vault.Ed25519IdentityPrivateKey),
                MlDsaSignature = IdentityKeys.SignWithMlDsa(vault, message)
            };
        }

        private static void RetireLastResort(UserKeyPayload vault, DateTime retiredAtUtc)
        {
            if (vault.KemLastResortPreKey is null)
                return;
            vault.KemLastResortPreKey.RetiredAtUtc = retiredAtUtc;
            vault.PreviousKemLastResortPreKeys.RemoveAll(key => key.KeyId == vault.KemLastResortPreKey.KeyId);
            vault.PreviousKemLastResortPreKeys.Add(vault.KemLastResortPreKey);
            vault.KemLastResortPreKey = null;
        }

        private static void ArchiveCurrentSignedPreKey(
            UserKeyPayload vault,
            DateTime retiredAtUtc)
        {
            if (vault.SignedPreKey is null)
                return;

            vault.SignedPreKey.RetiredAtUtc = retiredAtUtc;
            vault.PreviousSignedPreKeys.RemoveAll(preKey =>
                preKey.KeyId == vault.SignedPreKey.KeyId);
            vault.PreviousSignedPreKeys.Add(vault.SignedPreKey);
        }

        private static bool PruneExpiredKeyMaterial(UserKeyPayload vault)
        {
            bool changed = false;
            DateTime cutoff = DateTime.UtcNow - PreviousSignedPreKeyRetention;

            foreach (ClientSignedPreKeyState preKey in vault.PreviousSignedPreKeys
                         .Where(preKey =>
                             preKey.RetiredAtUtc is DateTime retiredAtUtc && retiredAtUtc < cutoff)
                         .ToList())
            {
                CryptographicOperations.ZeroMemory(preKey.PrivateKey);
                vault.PreviousSignedPreKeys.Remove(preKey);
                changed = true;
            }

            foreach (ClientOneTimePreKeyState preKey in vault.OneTimePreKeys
                         .Where(preKey =>
                             preKey.IsUsed &&
                             (preKey.RetiredAtUtc is null || preKey.RetiredAtUtc < cutoff))
                         .ToList())
            {
                CryptographicOperations.ZeroMemory(preKey.PrivateKey);
                vault.OneTimePreKeys.Remove(preKey);
                changed = true;
            }

            DateTime kemCutoff = DateTime.UtcNow - RetiredKemPreKeyRetention;
            foreach (ClientKemPreKeyState key in vault.PreviousKemLastResortPreKeys.Where(key => key.RetiredAtUtc < kemCutoff).ToList())
            {
                CryptographicOperations.ZeroMemory(key.PrivateKey);
                vault.PreviousKemLastResortPreKeys.Remove(key);
                changed = true;
            }

            foreach (ClientKemPreKeyState key in vault.KemOneTimePreKeys.Where(key => key.RetiredAtUtc < kemCutoff).ToList())
            {
                CryptographicOperations.ZeroMemory(key.PrivateKey);
                vault.KemOneTimePreKeys.Remove(key);
                changed = true;
            }

            return changed;
        }

        private static bool ServerAvailableOneTimePreKeysMatchVault(
            PreKeyStatusResponse status,
            UserKeyPayload vault)
        {
            if (status.AvailableOneTimePreKeyDetails.Count != status.AvailableOneTimePreKeys)
                return false;

            Dictionary<int, ClientOneTimePreKeyState> localKeys = vault.OneTimePreKeys
                .Where(key => !key.IsUsed)
                .GroupBy(key => key.KeyId)
                .ToDictionary(group => group.Key, group => group.Single());

            foreach (OneTimePreKeyDto serverKey in status.AvailableOneTimePreKeyDetails)
            {
                if (!localKeys.TryGetValue(serverKey.KeyId, out ClientOneTimePreKeyState? localKey))
                    return false;

                if (!localKey.PublicKey.SequenceEqual(serverKey.PublicKey))
                    return false;
            }

            return true;
        }

        /// <summary>
        /// Every ML-KEM key offered by the server must have its private key in the vault. A vault with active
        /// keys that the server no longer has (KEM keys deleted by an identity recovery of an old client) is
        /// also out of step.
        /// </summary>
        public static bool ServerKemPreKeysMatchVault(PreKeyStatusResponse status, UserKeyPayload vault)
        {
            var localOneTime = vault.KemOneTimePreKeys.Where(key => key.RetiredAtUtc is null).Select(key => key.KeyId).ToHashSet();
            List<int> serverOneTime = status.AvailableKemOneTimePreKeyIds ?? [];

            if (serverOneTime.Any(id => !localOneTime.Contains(id)))
                return false;

            if (status.HasLastResortKemPreKey == true)
                return vault.KemLastResortPreKey?.KeyId == status.LastResortKemPreKeyId;

            // Nothing on the server: fine for a new account, out of step if the vault still has active keys.
            return serverOneTime.Count > 0 || (localOneTime.Count == 0 && vault.KemLastResortPreKey is null);
        }
    }
}
