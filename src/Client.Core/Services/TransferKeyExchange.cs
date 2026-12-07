using Client.Core.Chat;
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
    /// Key agreement of the file transfers. NOX 5.0 sends only with PQXDH and hybrid signatures (header version 3): the
    /// recipient must have an ML-DSA-65 identity key and both prekeys signed with it, otherwise it has to update NOX.
    /// Received transfers are still readable in every version (1 = X3DH of NOX 3.x, 2 = PQXDH of NOX 4.x, 3), so the
    /// attachments that arrived before the update can be downloaded; whether to accept an older sender is decided by
    /// the chat. File keys, metadata and the ZKTF content format do not change.
    /// </summary>
    public static class TransferKeyExchange
    {
        private static readonly KeyPairService KeyPairs = new();
        private static readonly X3dhService X3dh = new(KeyPairs, new HkdfService());
        private static readonly X3dhHeaderJsonSerializer X3dhHeaders = new();
        private static readonly PqxdhHeaderJsonSerializer PqxdhHeaders = new();
        private static readonly PqxdhService Pqxdh = new(KeyPairs, new HkdfService(), new MlKemService(), new AesGcmSymmetricService(), PqxdhHeaders);

        /// <summary>
        /// Keys of the recipient for a transfer or a chat message: identity, signed prekey, ML-KEM prekey (claimed) and
        /// the ML-DSA-65 signatures. A recipient without them (NOX older than 5.0) or a server older than 5.0 gives
        /// <see cref="ChatUnavailableException"/>; the server releases nothing when it answers 409.
        /// </summary>
        public static async Task<PreKeyBundleResponse> GetBundleAsync(ApiClient apiClient, string username, CancellationToken cancellationToken = default)
        {
            PreKeyBundleResponse bundle;
            try
            {
                bundle = await apiClient.GetPreKeyBundleAsync(username, pq: true, mlDsa: true, cancellationToken);
            }
            catch (ApiException ex) when (ex.IsRecipientWithoutChat)
            {
                throw new ChatUnavailableException(ChatUnavailableReason.RecipientOutdated, username);
            }

            // A server older than NOX 5.0 ignores ?mldsa=true and answers without the ML-DSA key and signatures.
            if (!SupportsPostQuantum(bundle) || !IdentityKeys.HasMlDsa(bundle))
                throw new ChatUnavailableException(ChatUnavailableReason.ServerOutdated, username);
            return bundle;
        }

        public static bool SupportsPostQuantum(PreKeyBundleResponse bundle) =>
            bundle.KemPreKeyId is not null && bundle.KemPreKeyPublicKey is not null && bundle.KemPreKeySignature is not null;

        /// <summary>PQXDH input of a NOX 5.0 bundle (identity, prekeys and both kinds of signatures).</summary>
        public static PqxdhPreKeyBundle ToPqxdhBundle(PreKeyBundleResponse bundle)
        {
            if (!SupportsPostQuantum(bundle) || !IdentityKeys.HasMlDsa(bundle))
                throw new ChatUnavailableException(ChatUnavailableReason.RecipientOutdated, bundle.Username);
            return new PqxdhPreKeyBundle(
                bundle.Username, bundle.X25519IdentityPublicKey, bundle.Ed25519IdentityPublicKey,
                bundle.SignedPreKeyId, bundle.SignedPreKeyPublicKey, bundle.SignedPreKeySignature,
                bundle.OneTimePreKeyId, bundle.OneTimePreKeyPublicKey,
                bundle.KemPreKeyId!.Value, bundle.KemPreKeyPublicKey!, bundle.KemPreKeySignature!,
                bundle.KemPreKeyIsLastResort == true ? KemPreKeyKind.LastResort : KemPreKeyKind.OneTime,
                bundle.MlDsaIdentityPublicKey, bundle.SignedPreKeyMlDsaSignature, bundle.KemPreKeyMlDsaSignature);
        }

        /// <summary>PQXDH input of the sender: the own identity, ML-DSA-65 key included.</summary>
        public static PqxdhSenderSecretInput SenderInput(PqxdhPreKeyBundle recipient, string senderUsername, UserKeyPayload vault) =>
            new(senderUsername, vault.X25519IdentityPrivateKey, vault.X25519IdentityPublicKey, vault.Ed25519IdentityPublicKey,
                recipient, IdentityKeys.MlDsaPublicKey(vault));

        public static TransferSenderSecret CreateSenderSecret(PreKeyBundleResponse bundle, string senderUsername, UserKeyPayload vault)
        {
            PqxdhSecretResult result = Pqxdh.CreateSenderSecret(SenderInput(ToPqxdhBundle(bundle), senderUsername, vault));
            return new TransferSenderSecret(result.RootKey, result.Header.MessageId, PqxdhHeaders.Serialize(result.Header), PostQuantum: true);
        }

        /// <summary>Version field of a transfer header (1 = X3DH, 2 = PQXDH, 3 = PQXDH with ML-DSA); 0 when unreadable.</summary>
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

        /// <summary>
        /// Sender written in a transfer header (name, identity keys, header version), or null when it is unreadable.
        /// The ML-DSA key is there only in version 3.
        /// </summary>
        public static (string Username, byte[] X25519, byte[] Ed25519, byte[]? MlDsa, int Version)? ReadSender(byte[] serializedHeader)
        {
            try
            {
                int version = HeaderVersion(serializedHeader);
                if (PqxdhService.IsSupportedVersion(version))
                {
                    PqxdhMessageHeader header = PqxdhHeaders.Deserialize(serializedHeader);
                    PqxdhService.ValidateHeader(header);
                    return (header.SenderUsername, header.SenderX25519IdentityPublicKey, header.SenderEd25519IdentityPublicKey,
                        header.SenderMlDsaIdentityPublicKey, header.Version);
                }
                X3dhMessageHeader x3dh = X3dhHeaders.Deserialize(serializedHeader);
                return x3dh.SenderX25519IdentityPublicKey is { Length: 32 } && x3dh.SenderEd25519IdentityPublicKey is { Length: 32 }
                    ? (x3dh.SenderUsername, x3dh.SenderX25519IdentityPublicKey, x3dh.SenderEd25519IdentityPublicKey, null, 1)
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
            if (PqxdhService.IsSupportedVersion(HeaderVersion(serializedHeader)))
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
                    kem.PrivateKey, kem.KeyId, header.RecipientKemPreKeyKind, header,
                    header.Version == PqxdhService.MlDsaHeaderVersion ? IdentityKeys.MlDsaPublicKey(vault) : null));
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
