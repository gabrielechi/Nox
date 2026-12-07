using CryptoEngine.Models;
using CryptoEngine.Services;
using Sodium;

namespace CryptoEngine.Tests;

/// <summary>Two parties with real keys, like two NOX clients: Alice sends, Bob receives.</summary>
internal sealed class PqxdhTestKit
{
    public readonly KeyPairService KeyPairs = new();
    public readonly MlKemService Kem = new();
    public readonly PqxdhHeaderJsonSerializer Serializer = new();
    public readonly MlDsaService MlDsa = new();
    public readonly PqxdhService Pqxdh;

    public readonly KeyPair AliceX, AliceEd, BobX, BobEd, BobSpk, BobOpk;
    public readonly KemKeyPair BobKemOneTime, BobKemLastResort;
    public const int SpkId = 3, OpkId = 11, KemOneTimeId = 21, KemLastResortId = 22;
    /// <summary>ML-DSA-65 identity seeds, derived from the Ed25519 identities as NOX 5.0 does.</summary>
    public readonly byte[] AliceMlDsaSeed, BobMlDsaSeed, AliceMlDsa, BobMlDsa;

    public PqxdhTestKit()
    {
        Pqxdh = new PqxdhService(KeyPairs, new HkdfService(), Kem, new AesGcmSymmetricService(), Serializer);
        AliceX = KeyPairs.GenerateX25519KeyPair();
        AliceEd = KeyPairs.GenerateEd25519KeyPair();
        BobX = KeyPairs.GenerateX25519KeyPair();
        BobEd = KeyPairs.GenerateEd25519KeyPair();
        BobSpk = KeyPairs.GenerateX25519KeyPair();
        BobOpk = KeyPairs.GenerateX25519KeyPair();
        BobKemOneTime = Kem.GenerateKeyPair();
        BobKemLastResort = Kem.GenerateKeyPair();
        AliceMlDsaSeed = MlDsaService.DeriveIdentitySeed(AliceEd.PrivateKey);
        BobMlDsaSeed = MlDsaService.DeriveIdentitySeed(BobEd.PrivateKey);
        AliceMlDsa = MlDsa.GetPublicKey(AliceMlDsaSeed);
        BobMlDsa = MlDsa.GetPublicKey(BobMlDsaSeed);
    }

    /// <summary>Bundle of a NOX 5.0 recipient: both prekeys also signed with ML-DSA-65 (header version 3).</summary>
    public PqxdhPreKeyBundle HybridBundle(bool withOpk, KemPreKeyKind kind)
    {
        PqxdhPreKeyBundle bundle = Bundle(withOpk, kind);
        return bundle with
        {
            RecipientMlDsaIdentityPublicKey = BobMlDsa,
            SignedPreKeyMlDsaSignature = MlDsa.Sign(X3dhService.BuildSignedPreKeySignatureMessage(SpkId, BobSpk.PublicKey), BobMlDsaSeed),
            KemPreKeyMlDsaSignature = MlDsa.Sign(PqxdhService.BuildKemPreKeySignatureMessage(kind, bundle.KemPreKeyId, bundle.KemPreKeyPublicKey), BobMlDsaSeed)
        };
    }

    public PqxdhPreKeyBundle Bundle(bool withOpk, KemPreKeyKind kind)
    {
        KemKeyPair kem = kind == KemPreKeyKind.OneTime ? BobKemOneTime : BobKemLastResort;
        int kemId = kind == KemPreKeyKind.OneTime ? KemOneTimeId : KemLastResortId;
        return new PqxdhPreKeyBundle(
            "bob", BobX.PublicKey, BobEd.PublicKey,
            SpkId, BobSpk.PublicKey, KeyPairs.Sign(X3dhService.BuildSignedPreKeySignatureMessage(SpkId, BobSpk.PublicKey), BobEd.PrivateKey),
            withOpk ? OpkId : null, withOpk ? BobOpk.PublicKey : null,
            kemId, kem.PublicKey, KeyPairs.Sign(PqxdhService.BuildKemPreKeySignatureMessage(kind, kemId, kem.PublicKey), BobEd.PrivateKey),
            kind);
    }

    public PqxdhSenderSecretInput SenderInput(PqxdhPreKeyBundle bundle) =>
        new("alice", AliceX.PrivateKey, AliceX.PublicKey, AliceEd.PublicKey, bundle,
            bundle.RecipientMlDsaIdentityPublicKey is null ? null : AliceMlDsa);

    public PqxdhRecipientSecretInput RecipientInput(PqxdhMessageHeader header, byte[]? kemPrivateOverride = null)
    {
        KemKeyPair kem = header.RecipientKemPreKeyKind == KemPreKeyKind.OneTime ? BobKemOneTime : BobKemLastResort;
        bool opk = header.RecipientOneTimePreKeyId is not null;
        return new PqxdhRecipientSecretInput(
            "bob", BobX.PrivateKey, BobX.PublicKey, BobEd.PublicKey,
            BobSpk.PrivateKey, SpkId,
            opk ? BobOpk.PrivateKey : null, opk ? OpkId : null,
            kemPrivateOverride ?? kem.PrivateKey, header.RecipientKemPreKeyId, header.RecipientKemPreKeyKind,
            header, header.Version == PqxdhService.MlDsaHeaderVersion ? BobMlDsa : null);
    }

    public byte[] OpenAsBob(PqxdhSealedMessage sealedMessage) =>
        Pqxdh.Open(RecipientInput(sealedMessage.Header), sealedMessage.SerializedHeader, sealedMessage.Ciphertext);
}
