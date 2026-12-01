using Client.Core.Models;
using CryptoEngine.Models;
using CryptoEngine.Services;
using Shared.DTO.X3DH;
using System.Security.Cryptography;
using System.Text.Json;

namespace Client.Core.Services
{
    /// <summary>Root key of a file transfer on the sending side, with the header to store on the server.</summary>
    /// <param name="ContextId">Transfer context of the file keys (X3DH TransferContextId, PQXDH MessageId).</param>
    public sealed record TransferSenderSecret(byte[] RootKey, Guid ContextId, byte[] SerializedHeader, bool PostQuantum);

    /// <summary>Root key of a received transfer and the one-time prekeys it used (removed after the download).</summary>
    public sealed record TransferRecipientSecret(
        byte[] RootKey,
        Guid ContextId,
        bool PostQuantum,
        ClientOneTimePreKeyState? OneTimePreKey,
        ClientKemPreKeyState? KemOneTimePreKey);

    /// <summary>
    /// Key agreement of the file transfers. With a recipient that has ML-KEM prekeys (NOX 4.0)
    /// the transfer uses PQXDH, header version 2; with a recipient still on NOX 3.x (no ML-KEM keys) or a server older
    /// than 4.0 it stays on X3DH, header version 1, so the old clients keep receiving files. The recipient reads the
    /// version from the header and accepts both. File keys, metadata and the ZKTF content format do not change.
    /// </summary>
    public static class TransferKeyExchange
    {
        private static readonly KeyPairService KeyPairs = new();
        private static readonly X3dhService X3dh = new(KeyPairs, new HkdfService());
        private static readonly X3dhHeaderJsonSerializer X3dhHeaders = new();
        private static readonly PqxdhHeaderJsonSerializer PqxdhHeaders = new();
        private static readonly PqxdhService Pqxdh = new(KeyPairs, new HkdfService(), new MlKemService(), new AesGcmSymmetricService(), PqxdhHeaders);

        /// <summary>
        /// Keys of the recipient for a transfer: with an ML-KEM prekey when the recipient has one (it is claimed),
        /// otherwise the X3DH bundle as before (the server releases nothing when it answers 409).
        /// </summary>
        public static async Task<PreKeyBundleResponse> GetBundleAsync(ApiClient apiClient, string username, CancellationToken cancellationToken = default)
        {
            try
            {
                return await apiClient.GetPreKeyBundleAsync(username, pq: true, cancellationToken);
            }
            catch (ApiException ex) when (ex.IsRecipientWithoutChat)
            {
                return await apiClient.GetPreKeyBundleAsync(username, pq: false, cancellationToken);
            }
        }

        public static bool SupportsPostQuantum(PreKeyBundleResponse bundle) =>
            bundle.KemPreKeyId is not null && bundle.KemPreKeyPublicKey is not null && bundle.KemPreKeySignature is not null;

        public static TransferSenderSecret CreateSenderSecret(PreKeyBundleResponse bundle, string senderUsername, UserKeyPayload vault)
        {
            if (SupportsPostQuantum(bundle))
            {
                var recipient = new PqxdhPreKeyBundle(
                    bundle.Username, bundle.X25519IdentityPublicKey, bundle.Ed25519IdentityPublicKey,
                    bundle.SignedPreKeyId, bundle.SignedPreKeyPublicKey, bundle.SignedPreKeySignature,
                    bundle.OneTimePreKeyId, bundle.OneTimePreKeyPublicKey,
                    bundle.KemPreKeyId!.Value, bundle.KemPreKeyPublicKey!, bundle.KemPreKeySignature!,
                    bundle.KemPreKeyIsLastResort == true ? KemPreKeyKind.LastResort : KemPreKeyKind.OneTime);
                PqxdhSecretResult result = Pqxdh.CreateSenderSecret(new PqxdhSenderSecretInput(
                    senderUsername, vault.X25519IdentityPrivateKey, vault.X25519IdentityPublicKey, vault.Ed25519IdentityPublicKey, recipient));
                return new TransferSenderSecret(result.RootKey, result.Header.MessageId, PqxdhHeaders.Serialize(result.Header), PostQuantum: true);
            }

            var classic = new X3dhPreKeyBundle(
                bundle.Username, bundle.X25519IdentityPublicKey, bundle.Ed25519IdentityPublicKey,
                bundle.SignedPreKeyId, bundle.SignedPreKeyPublicKey, bundle.SignedPreKeySignature,
                bundle.OneTimePreKeyId, bundle.OneTimePreKeyPublicKey);
            X3dhSecretResult x3dh = X3dh.CreateSenderSecret(new X3dhSenderSecretInput(
                senderUsername, vault.X25519IdentityPrivateKey, vault.X25519IdentityPublicKey, vault.Ed25519IdentityPublicKey, classic));
            return new TransferSenderSecret(x3dh.RootKey, x3dh.Header.TransferContextId, X3dhHeaders.Serialize(x3dh.Header), PostQuantum: false);
        }

        /// <summary>Version field of a transfer header (1 = X3DH, 2 = PQXDH); 0 when unreadable.</summary>
        public static int HeaderVersion(byte[] serializedHeader)
        {
            try
            {
                using JsonDocument document = JsonDocument.Parse(serializedHeader);
                return document.RootElement.TryGetProperty("version", out JsonElement version) && version.TryGetInt32(out int value) ? value : 0;
            }
            catch (JsonException)
            {
                return 0;
            }
        }

        /// <summary>Sender written in a transfer header (name and identity keys), or null when it is unreadable.</summary>
        public static (string Username, byte[] X25519, byte[] Ed25519)? ReadSender(byte[] serializedHeader)
        {
            try
            {
                if (HeaderVersion(serializedHeader) == PqxdhService.HeaderVersion)
                {
                    PqxdhMessageHeader header = PqxdhHeaders.Deserialize(serializedHeader);
                    PqxdhService.ValidateHeader(header);
                    return (header.SenderUsername, header.SenderX25519IdentityPublicKey, header.SenderEd25519IdentityPublicKey);
                }
                X3dhMessageHeader x3dh = X3dhHeaders.Deserialize(serializedHeader);
                return x3dh.SenderX25519IdentityPublicKey is { Length: 32 } && x3dh.SenderEd25519IdentityPublicKey is { Length: 32 }
                    ? (x3dh.SenderUsername, x3dh.SenderX25519IdentityPublicKey, x3dh.SenderEd25519IdentityPublicKey)
                    : null;
            }
            catch (Exception ex) when (ex is InvalidOperationException or ArgumentException or JsonException or FormatException)
            {
                return null;
            }
        }

        /// <summary>Root key of a received transfer, from the private keys of the vault named by its header.</summary>
        public static TransferRecipientSecret CreateRecipientSecret(byte[] serializedHeader, string recipientUsername, UserKeyPayload vault)
        {
            if (HeaderVersion(serializedHeader) == PqxdhService.HeaderVersion)
            {
                PqxdhMessageHeader header = PqxdhHeaders.Deserialize(serializedHeader);
                PqxdhService.ValidateHeader(header);
                ClientSignedPreKeyState signed = ResolveSignedPreKey(vault, header.RecipientSignedPreKeyId);
                ClientOneTimePreKeyState? oneTime = ResolveOneTimePreKey(vault, header.RecipientOneTimePreKeyId);
                ClientKemPreKeyState kem = (header.RecipientKemPreKeyKind == KemPreKeyKind.OneTime
                        ? vault.KemOneTimePreKeys.FirstOrDefault(key => key.KeyId == header.RecipientKemPreKeyId)
                        : vault.KemLastResortPreKey?.KeyId == header.RecipientKemPreKeyId
                            ? vault.KemLastResortPreKey
                            : vault.PreviousKemLastResortPreKeys.FirstOrDefault(key => key.KeyId == header.RecipientKemPreKeyId))
                    ?? throw new InvalidOperationException(Texts.T("TheKemPreKeyUsedForThisTransfer"));

                byte[] rootKey = Pqxdh.CreateRecipientSecret(new PqxdhRecipientSecretInput(
                    recipientUsername, vault.X25519IdentityPrivateKey, vault.X25519IdentityPublicKey, vault.Ed25519IdentityPublicKey,
                    signed.PrivateKey, signed.KeyId, oneTime?.PrivateKey, oneTime?.KeyId,
                    kem.PrivateKey, kem.KeyId, header.RecipientKemPreKeyKind, header));
                return new TransferRecipientSecret(rootKey, header.MessageId, PostQuantum: true, oneTime,
                    header.RecipientKemPreKeyKind == KemPreKeyKind.OneTime ? kem : null);
            }

            X3dhMessageHeader x3dhHeader = X3dhHeaders.Deserialize(serializedHeader);
            ClientSignedPreKeyState signedPreKey = ResolveSignedPreKey(vault, x3dhHeader.RecipientSignedPreKeyId);
            ClientOneTimePreKeyState? oneTimePreKey = ResolveOneTimePreKey(vault, x3dhHeader.RecipientOneTimePreKeyId);
            X3dhSecretResult secret = X3dh.CreateRecipientSecret(new X3dhRecipientSecretInput(
                recipientUsername, vault.X25519IdentityPrivateKey, signedPreKey.PrivateKey, signedPreKey.KeyId,
                oneTimePreKey?.PrivateKey, oneTimePreKey?.KeyId, x3dhHeader));
            return new TransferRecipientSecret(secret.RootKey, x3dhHeader.TransferContextId, PostQuantum: false, oneTimePreKey, null);
        }

        /// <summary>
        /// Removes from the vault the one-time prekeys used by a transfer (after the download, or after reporting it as
        /// tampered). The caller saves the vault. Returns true when something was removed.
        /// </summary>
        public static bool ConsumeOneTimeKeys(UserKeyPayload vault, TransferRecipientSecret secret, VaultSession? session = null)
        {
            bool changed = false;
            if (secret.OneTimePreKey is { } oneTime && vault.OneTimePreKeys.Remove(oneTime))
            {
                CryptographicOperations.ZeroMemory(oneTime.PrivateKey);
                session?.MarkOneTimePreKeyConsumed(oneTime.KeyId);
                changed = true;
            }
            if (secret.KemOneTimePreKey is { } kem && vault.KemOneTimePreKeys.Remove(kem))
            {
                CryptographicOperations.ZeroMemory(kem.PrivateKey);
                session?.MarkKemPreKeyConsumed(kem.KeyId);
                changed = true;
            }
            return changed;
        }

        private static ClientSignedPreKeyState ResolveSignedPreKey(UserKeyPayload vault, int keyId) =>
            (vault.SignedPreKey?.KeyId == keyId ? vault.SignedPreKey : vault.PreviousSignedPreKeys.FirstOrDefault(key => key.KeyId == keyId))
            ?? throw new InvalidOperationException(Texts.T("TheSignedPreKeyUsedFor"));

        private static ClientOneTimePreKeyState? ResolveOneTimePreKey(UserKeyPayload vault, int? keyId) =>
            keyId is not int id ? null
            : vault.OneTimePreKeys.FirstOrDefault(key => key.KeyId == id) ?? throw new InvalidOperationException(Texts.T("TheOneTimePreKeyUsed"));
    }
}
