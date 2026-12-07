using Client.Core.Models;
using Client.Core.Services;
using CryptoEngine.Models;
using CryptoEngine.Services;
using Shared.DTO.Chat;
using Shared.DTO.X3DH;

namespace Client.Core.Tests;

/// <summary>
/// What clients before NOX 5.0 send, built with the unchanged CryptoEngine code: X3DH transfers (NOX 3.x, header 1) and
/// PQXDH without ML-DSA (NOX 4.x, header 2), for files and chat messages.
/// </summary>
internal static class LegacySenders
{
    private static readonly KeyPairService KeyPairs = new();
    private static readonly PqxdhHeaderJsonSerializer PqxdhHeaders = new();
    private static readonly X3dhService X3dh = new(KeyPairs, new HkdfService());
    private static readonly PqxdhService Pqxdh = new(KeyPairs, new HkdfService(), new MlKemService(), new AesGcmSymmetricService(), PqxdhHeaders);

    /// <summary>Header 1 (NOX 3.x "Send files").</summary>
    public static async Task<TransferSenderSecret> X3dhTransferAsync(TestDevice from, string to)
    {
        PreKeyBundleResponse bundle = await from.Api.GetPreKeyBundleAsync(to, pq: false);
        UserKeyPayload vault = from.Vault.Vault;
        X3dhSecretResult x3dh = X3dh.CreateSenderSecret(new X3dhSenderSecretInput(
            from.Username, vault.X25519IdentityPrivateKey, vault.X25519IdentityPublicKey, vault.Ed25519IdentityPublicKey,
            new X3dhPreKeyBundle(bundle.Username, bundle.X25519IdentityPublicKey, bundle.Ed25519IdentityPublicKey,
                bundle.SignedPreKeyId, bundle.SignedPreKeyPublicKey, bundle.SignedPreKeySignature,
                bundle.OneTimePreKeyId, bundle.OneTimePreKeyPublicKey)));
        return new TransferSenderSecret(x3dh.RootKey, x3dh.Header.TransferContextId, new X3dhHeaderJsonSerializer().Serialize(x3dh.Header), PostQuantum: false);
    }

    /// <summary>Header 2 (NOX 4.x): PQXDH with an ML-KEM prekey, without ML-DSA.</summary>
    public static async Task<(PqxdhPreKeyBundle Bundle, PqxdhSenderSecretInput Input)> Nox4InputAsync(TestDevice from, string to)
    {
        PreKeyBundleResponse bundle = await from.Api.GetPreKeyBundleAsync(to, pq: true);
        var recipient = new PqxdhPreKeyBundle(
            bundle.Username, bundle.X25519IdentityPublicKey, bundle.Ed25519IdentityPublicKey,
            bundle.SignedPreKeyId, bundle.SignedPreKeyPublicKey, bundle.SignedPreKeySignature,
            bundle.OneTimePreKeyId, bundle.OneTimePreKeyPublicKey,
            bundle.KemPreKeyId!.Value, bundle.KemPreKeyPublicKey!, bundle.KemPreKeySignature!,
            bundle.KemPreKeyIsLastResort == true ? KemPreKeyKind.LastResort : KemPreKeyKind.OneTime);
        UserKeyPayload vault = from.Vault.Vault;
        return (recipient, new PqxdhSenderSecretInput(
            from.Username, vault.X25519IdentityPrivateKey, vault.X25519IdentityPublicKey, vault.Ed25519IdentityPublicKey, recipient));
    }

    public static async Task<TransferSenderSecret> Nox4TransferAsync(TestDevice from, string to)
    {
        (_, PqxdhSenderSecretInput input) = await Nox4InputAsync(from, to);
        PqxdhSecretResult result = Pqxdh.CreateSenderSecret(input);
        return new TransferSenderSecret(result.RootKey, result.Header.MessageId, PqxdhHeaders.Serialize(result.Header), PostQuantum: true);
    }

    /// <summary>A chat message of NOX 4.x (header 2); returns the header the server stored.</summary>
    public static async Task<PqxdhMessageHeader> SendNox4ChatMessageAsync(TestDevice from, string to)
    {
        (_, PqxdhSenderSecretInput input) = await Nox4InputAsync(from, to);
        PqxdhSealedMessage sealedMessage = Pqxdh.Seal(input, new byte[256]);
        await from.Api.SendChatMessageAsync(new SendChatMessageRequest
        {
            RecipientUsername = to,
            Header = sealedMessage.SerializedHeader,
            Ciphertext = sealedMessage.Ciphertext
        });
        return PqxdhHeaders.Deserialize(sealedMessage.SerializedHeader);
    }
}
