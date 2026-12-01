using Client.Core.Interfaces;
using Client.Core.Models;
using Shared.DTO.Auth;
using System.Security.Cryptography;

namespace Client.Core.Services
{
    /// <summary>
    /// The decrypted vault of the signed-in user and its key. The Argon2id key is derived once at sign-in, so
    /// saving the vault (after every batch of chat messages, a download, a new contact…) does not run Argon2
    /// again; the encrypted format is exactly the same.
    /// Saves carry the vault version: if another device saved first, the two vaults are merged and saved again.
    /// </summary>
    public sealed class VaultSession : IDisposable
    {
        private const int MaximumMergeAttempts = 5;

        private readonly ApiClient _apiClient;
        private readonly IUserVaultService _vaultService;
        private readonly SemaphoreSlim _saveGate = new(1, 1);
        private readonly HashSet<int> _consumedOneTimePreKeys = [];
        private readonly HashSet<int> _consumedKemPreKeys = [];
        private byte[] _payloadKey;

        public VaultSession(ApiClient apiClient, IUserVaultService vaultService, ClientSession session, UserKeyPayload vault, byte[] payloadKey)
        {
            _apiClient = apiClient;
            _vaultService = vaultService;
            Session = session;
            Vault = vault;
            _payloadKey = (byte[])payloadKey.Clone();
            Version = session.VaultVersion;
        }

        public ClientSession Session { get; }

        /// <summary>Always the same object: a merge updates it in place, so references held by the UI stay valid.</summary>
        public UserKeyPayload Vault { get; }

        /// <summary>Version on the server, null when the server does not track versions (older than NOX 4.0).</summary>
        public long? Version { get; private set; }

        /// <summary>Copy of the Argon2id vault key, for keys derived from it (local chat store).</summary>
        public byte[] PayloadKey => (byte[])_payloadKey.Clone();

        /// <summary>Raised when another device had replaced the identity: the local vault took the server's one.</summary>
        public event Action? IdentityReplaced;

        /// <summary>After an operation that saved the vault on the server outside this session (identity recovery).</summary>
        public void SetServerVersion(long? version)
        {
            Version = version;
            Session.VaultVersion = version;
        }

        /// <summary>A one-time prekey used here: a merge must not bring it back from the other device's vault.</summary>
        public void MarkOneTimePreKeyConsumed(int keyId) { lock (_consumedOneTimePreKeys) _consumedOneTimePreKeys.Add(keyId); }

        public void MarkKemPreKeyConsumed(int keyId) { lock (_consumedKemPreKeys) _consumedKemPreKeys.Add(keyId); }

        public async Task SaveAsync(CancellationToken cancellationToken = default)
        {
            await _saveGate.WaitAsync(cancellationToken);
            try
            {
                for (int attempt = 0; attempt < MaximumMergeAttempts; attempt++)
                {
                    byte[] encrypted = _vaultService.EncryptVault(_payloadKey, Vault);
                    VaultSaveResult result = await _apiClient.UpdateVaultAsync(new UpdateVaultRequest
                    {
                        EncryptedKeyPayload = encrypted,
                        ExpectedVaultVersion = Version
                    }, cancellationToken);

                    if (result.Saved)
                    {
                        Session.EncryptedKeyPayload = encrypted;
                        Version = result.VaultVersion ?? (Version is long version ? version + 1 : null);
                        Session.VaultVersion = Version;
                        lock (_consumedOneTimePreKeys) _consumedOneTimePreKeys.Clear();
                        lock (_consumedKemPreKeys) _consumedKemPreKeys.Clear();
                        return;
                    }

                    VaultConflictResponse conflict = result.Conflict!;
                    UserKeyPayload remote = _vaultService.DecryptVault(_payloadKey, conflict.EncryptedKeyPayload);
                    HashSet<int> consumedOneTime, consumedKem;
                    lock (_consumedOneTimePreKeys) consumedOneTime = [.. _consumedOneTimePreKeys];
                    lock (_consumedKemPreKeys) consumedKem = [.. _consumedKemPreKeys];

                    bool identityReplaced = VaultMerger.MergeInto(Vault, remote, consumedOneTime, consumedKem);
                    Version = conflict.VaultVersion;
                    Session.VaultVersion = Version;

                    if (identityReplaced)
                    {
                        // Nothing of ours belongs to the new identity: the server's vault is already current.
                        Session.EncryptedKeyPayload = conflict.EncryptedKeyPayload;
                        Session.X25519PublicKey = Vault.X25519IdentityPublicKey;
                        Session.Ed25519PublicKey = Vault.Ed25519IdentityPublicKey;
                        IdentityReplaced?.Invoke();
                        return;
                    }
                }

                throw new InvalidOperationException(Texts.T("TheVaultChangedOnAnotherDevice"));
            }
            finally
            {
                _saveGate.Release();
            }
        }

        public void Dispose()
        {
            CryptographicOperations.ZeroMemory(_payloadKey);
            _payloadKey = [];
            _saveGate.Dispose();
        }
    }

    /// <summary>Merge of two copies of the same vault saved by two devices of the same account.</summary>
    public static class VaultMerger
    {
        /// <summary>
        /// Adds to <paramref name="local"/> what only <paramref name="remote"/> has: contacts (by username, the
        /// most recently trusted wins), prekeys still valid on either side except those consumed locally, and the
        /// highest id counters. When the identity differs the remote vault replaces the local one: returns true.
        /// </summary>
        public static bool MergeInto(UserKeyPayload local, UserKeyPayload remote, IReadOnlySet<int> consumedOneTimePreKeys, IReadOnlySet<int> consumedKemPreKeys)
        {
            bool sameIdentity = local.X25519IdentityPublicKey.AsSpan().SequenceEqual(remote.X25519IdentityPublicKey) &&
                                local.Ed25519IdentityPublicKey.AsSpan().SequenceEqual(remote.Ed25519IdentityPublicKey);
            if (!sameIdentity)
            {
                CopyAll(remote, local);
                return true;
            }

            foreach (TrustedContact contact in remote.TrustedContacts)
            {
                int index = local.TrustedContacts.FindIndex(existing =>
                    string.Equals(existing.Username, contact.Username, StringComparison.OrdinalIgnoreCase));
                if (index < 0)
                    local.TrustedContacts.Add(contact);
                else if (contact.TrustedAtUtc > local.TrustedContacts[index].TrustedAtUtc)
                    local.TrustedContacts[index] = contact;
            }

            DateTime now = DateTime.UtcNow;
            var signed = new[] { local.SignedPreKey, remote.SignedPreKey }
                .Concat(local.PreviousSignedPreKeys).Concat(remote.PreviousSignedPreKeys)
                .OfType<ClientSignedPreKeyState>()
                .GroupBy(key => key.KeyId).Select(group => group.First()).ToList();
            ClientSignedPreKeyState? current = new[] { local.SignedPreKey, remote.SignedPreKey }
                .OfType<ClientSignedPreKeyState>().MaxBy(key => key.KeyId);
            local.SignedPreKey = current is null ? null : signed.First(key => key.KeyId == current.KeyId);
            local.PreviousSignedPreKeys = signed.Where(key => key.KeyId != current?.KeyId).ToList();
            foreach (ClientSignedPreKeyState previous in local.PreviousSignedPreKeys)
                previous.RetiredAtUtc ??= now;
            local.NextSignedPreKeyId = Math.Max(local.NextSignedPreKeyId, remote.NextSignedPreKeyId);

            local.OneTimePreKeys = local.OneTimePreKeys.Concat(remote.OneTimePreKeys)
                .GroupBy(key => key.KeyId).Select(group => group.First())
                .Where(key => !consumedOneTimePreKeys.Contains(key.KeyId))
                .ToList();
            local.NextOneTimePreKeyId = Math.Max(local.NextOneTimePreKeyId, remote.NextOneTimePreKeyId);

            local.KemOneTimePreKeys = local.KemOneTimePreKeys.Concat(remote.KemOneTimePreKeys)
                .GroupBy(key => key.KeyId).Select(group => group.First())
                .Where(key => !consumedKemPreKeys.Contains(key.KeyId))
                .ToList();
            var lastResorts = new[] { local.KemLastResortPreKey, remote.KemLastResortPreKey }
                .Concat(local.PreviousKemLastResortPreKeys).Concat(remote.PreviousKemLastResortPreKeys)
                .OfType<ClientKemPreKeyState>()
                .GroupBy(key => key.KeyId).Select(group => group.First()).ToList();
            ClientKemPreKeyState? currentLastResort = new[] { local.KemLastResortPreKey, remote.KemLastResortPreKey }
                .OfType<ClientKemPreKeyState>().MaxBy(key => key.KeyId);
            local.KemLastResortPreKey = currentLastResort is null ? null : lastResorts.First(key => key.KeyId == currentLastResort.KeyId);
            if (local.KemLastResortPreKey is not null)
                local.KemLastResortPreKey.RetiredAtUtc = null;
            local.PreviousKemLastResortPreKeys = lastResorts.Where(key => key.KeyId != currentLastResort?.KeyId).ToList();
            foreach (ClientKemPreKeyState previous in local.PreviousKemLastResortPreKeys)
                previous.RetiredAtUtc ??= now;
            local.NextKemPreKeyId = Math.Max(local.NextKemPreKeyId, remote.NextKemPreKeyId);
            return false;
        }

        private static void CopyAll(UserKeyPayload from, UserKeyPayload to)
        {
            to.Version = from.Version;
            to.X25519IdentityPublicKey = from.X25519IdentityPublicKey;
            to.X25519IdentityPrivateKey = from.X25519IdentityPrivateKey;
            to.Ed25519IdentityPublicKey = from.Ed25519IdentityPublicKey;
            to.Ed25519IdentityPrivateKey = from.Ed25519IdentityPrivateKey;
            to.SignedPreKey = from.SignedPreKey;
            to.PreviousSignedPreKeys = from.PreviousSignedPreKeys;
            to.NextSignedPreKeyId = from.NextSignedPreKeyId;
            to.OneTimePreKeys = from.OneTimePreKeys;
            to.NextOneTimePreKeyId = from.NextOneTimePreKeyId;
            to.TrustedContacts = from.TrustedContacts;
            to.KemOneTimePreKeys = from.KemOneTimePreKeys;
            to.KemLastResortPreKey = from.KemLastResortPreKey;
            to.PreviousKemLastResortPreKeys = from.PreviousKemLastResortPreKeys;
            to.NextKemPreKeyId = from.NextKemPreKeyId;
        }
    }
}
