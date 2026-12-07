using System.Security.Cryptography;
using System.Text;
using CryptoEngine.Models;
using CryptoEngine.Services;

namespace CryptoEngine.Tests;

public class MlDsaTests
{
    private readonly PqxdhTestKit _kit = new();
    private static readonly byte[] Message = Encoding.UTF8.GetBytes("ciao Bob, firmato due volte");

    [Fact]
    public void SignaturesHaveTheFips204SizesAndAreDeterministic()
    {
        byte[] seed = RandomNumberGenerator.GetBytes(MlDsaService.SeedLength);
        byte[] publicKey = _kit.MlDsa.GetPublicKey(seed);
        byte[] first = _kit.MlDsa.Sign(Message, seed);

        Assert.Equal(MlDsaService.PublicKeyLength, publicKey.Length);
        Assert.Equal(MlDsaService.SignatureLength, first.Length);
        // Deterministic: the vault rebuilds the signatures of its KEM prekeys from the seeds.
        Assert.Equal(first, _kit.MlDsa.Sign(Message, seed));
        Assert.True(_kit.MlDsa.Verify(Message, first, publicKey));
    }

    [Fact]
    public void WrongMessageKeyOrSignatureIsRejected()
    {
        byte[] seed = RandomNumberGenerator.GetBytes(MlDsaService.SeedLength);
        byte[] publicKey = _kit.MlDsa.GetPublicKey(seed);
        byte[] signature = _kit.MlDsa.Sign(Message, seed);

        Assert.False(_kit.MlDsa.Verify(Encoding.UTF8.GetBytes("altro"), signature, publicKey));
        Assert.False(_kit.MlDsa.Verify(Message, signature, _kit.MlDsa.GetPublicKey(RandomNumberGenerator.GetBytes(32))));
        byte[] tampered = (byte[])signature.Clone();
        tampered[100] ^= 1;
        Assert.False(_kit.MlDsa.Verify(Message, tampered, publicKey));
        Assert.False(_kit.MlDsa.Verify(Message, signature[..^1], publicKey));
        Assert.False(_kit.MlDsa.Verify(Message, signature, publicKey[..^1]));
    }

    [Fact]
    public void IdentitySeedIsDerivedFromTheEd25519Seed()
    {
        byte[] seed = MlDsaService.DeriveIdentitySeed(_kit.AliceEd.PrivateKey);
        Assert.Equal(32, seed.Length);
        // Same Ed25519 identity, same ML-DSA key on every device; a different identity gives another key.
        Assert.Equal(seed, MlDsaService.DeriveIdentitySeed((byte[])_kit.AliceEd.PrivateKey.Clone()));
        Assert.Equal(seed, MlDsaService.DeriveIdentitySeed(_kit.AliceEd.PrivateKey[..32]));
        Assert.NotEqual(seed, MlDsaService.DeriveIdentitySeed(_kit.BobEd.PrivateKey));
        Assert.NotEqual(seed, _kit.AliceEd.PrivateKey[..32]);
    }

    [Fact]
    public void FingerprintV2CoversTheMlDsaKey()
    {
        var fingerprints = new IdentityFingerprintService();
        byte[] v1 = fingerprints.ComputeFingerprint("Bob", _kit.BobX.PublicKey, _kit.BobEd.PublicKey);
        byte[] v2 = fingerprints.ComputeFingerprintV2("Bob", _kit.BobX.PublicKey, _kit.BobEd.PublicKey, _kit.BobMlDsa);
        byte[] otherMlDsa = fingerprints.ComputeFingerprintV2("bob", _kit.BobX.PublicKey, _kit.BobEd.PublicKey, _kit.AliceMlDsa);

        Assert.Equal(32, v2.Length);
        Assert.NotEqual(v1, v2);
        Assert.NotEqual(v2, otherMlDsa);
        Assert.Equal(v2, fingerprints.ComputeFingerprintV2(" bob ", _kit.BobX.PublicKey, _kit.BobEd.PublicKey, _kit.BobMlDsa));
        Assert.Throws<ArgumentException>(() => fingerprints.ComputeFingerprintV2("bob", _kit.BobX.PublicKey, _kit.BobEd.PublicKey, new byte[32]));
    }

    [Theory]
    [InlineData(true, KemPreKeyKind.OneTime)]
    [InlineData(false, KemPreKeyKind.LastResort)]
    public void HybridBundleGivesHeaderVersion3(bool withOpk, KemPreKeyKind kind)
    {
        var sealedMessage = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.HybridBundle(withOpk, kind)), Message);

        Assert.Equal(PqxdhService.MlDsaHeaderVersion, sealedMessage.Header.Version);
        Assert.Equal(_kit.AliceMlDsa, sealedMessage.Header.SenderMlDsaIdentityPublicKey);
        Assert.Equal(Message, _kit.OpenAsBob(sealedMessage));

        var parsed = _kit.Serializer.Deserialize(sealedMessage.SerializedHeader);
        Assert.Equal(_kit.AliceMlDsa, parsed.SenderMlDsaIdentityPublicKey);
    }

    [Fact]
    public void Version2HeaderHasNoMlDsaField()
    {
        var sealedMessage = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.Bundle(true, KemPreKeyKind.OneTime)), Message);
        Assert.Equal(PqxdhService.HeaderVersion, sealedMessage.Header.Version);
        Assert.DoesNotContain("mlDsa", Encoding.UTF8.GetString(sealedMessage.SerializedHeader), StringComparison.OrdinalIgnoreCase);
        Assert.Equal(Message, _kit.OpenAsBob(sealedMessage));
    }

    [Fact]
    public void ForgedMlDsaSignatureOnTheKemPreKeyIsRejected()
    {
        // A valid Ed25519 signature is not enough: a quantum attacker could forge it, not the ML-DSA one.
        var bundle = _kit.HybridBundle(true, KemPreKeyKind.OneTime);
        bundle.KemPreKeyMlDsaSignature![42] ^= 1;
        var ex = Assert.Throws<InvalidOperationException>(() => _kit.Pqxdh.Seal(_kit.SenderInput(bundle), Message));
        Assert.Contains("ML-KEM prekey ML-DSA", ex.Message);
    }

    [Fact]
    public void ForgedMlDsaSignatureOnTheSignedPreKeyIsRejected()
    {
        var bundle = _kit.HybridBundle(false, KemPreKeyKind.OneTime);
        bundle.SignedPreKeyMlDsaSignature![7] ^= 1;
        var ex = Assert.Throws<InvalidOperationException>(() => _kit.Pqxdh.Seal(_kit.SenderInput(bundle), Message));
        Assert.Contains("signed prekey ML-DSA", ex.Message);
    }

    [Fact]
    public void KemKeyOfAnotherIdentityIsRejected()
    {
        // The attacker swaps in its own ML-KEM key, signed with its own ML-DSA key.
        var bundle = _kit.HybridBundle(true, KemPreKeyKind.OneTime);
        byte[] attackerSeed = RandomNumberGenerator.GetBytes(32);
        var attackerKem = _kit.Kem.GenerateKeyPair();
        var forged = bundle with
        {
            KemPreKeyPublicKey = attackerKem.PublicKey,
            KemPreKeySignature = _kit.KeyPairs.Sign(PqxdhService.BuildKemPreKeySignatureMessage(KemPreKeyKind.OneTime, bundle.KemPreKeyId, attackerKem.PublicKey), _kit.BobEd.PrivateKey),
            KemPreKeyMlDsaSignature = _kit.MlDsa.Sign(PqxdhService.BuildKemPreKeySignatureMessage(KemPreKeyKind.OneTime, bundle.KemPreKeyId, attackerKem.PublicKey), attackerSeed)
        };
        Assert.Throws<InvalidOperationException>(() => _kit.Pqxdh.Seal(_kit.SenderInput(forged), Message));
    }

    [Fact]
    public void MissingSenderMlDsaKeyIsRejected()
    {
        var bundle = _kit.HybridBundle(true, KemPreKeyKind.OneTime);
        var input = _kit.SenderInput(bundle) with { SenderMlDsaIdentityPublicKey = null };
        Assert.Throws<ArgumentException>(() => _kit.Pqxdh.Seal(input, Message));
    }

    [Fact]
    public void Version3BindsTheMlDsaKeysOfBothSides()
    {
        var sealedMessage = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.HybridBundle(true, KemPreKeyKind.OneTime)), Message);

        // Bob opening with a different ML-DSA key of his own: the associated data differs.
        var wrongRecipient = _kit.RecipientInput(sealedMessage.Header) with { RecipientMlDsaIdentityPublicKey = _kit.AliceMlDsa };
        Assert.ThrowsAny<CryptographicException>(() => _kit.Pqxdh.Open(wrongRecipient, sealedMessage.SerializedHeader, sealedMessage.Ciphertext));

        // Sender ML-DSA key replaced in the header: the header no longer matches its authenticated bytes.
        string json = Encoding.UTF8.GetString(sealedMessage.SerializedHeader)
            .Replace(Convert.ToBase64String(_kit.AliceMlDsa), Convert.ToBase64String(_kit.BobMlDsa));
        byte[] swapped = Encoding.UTF8.GetBytes(json);
        var swappedHeader = _kit.Serializer.Deserialize(swapped);
        Assert.ThrowsAny<CryptographicException>(() => _kit.Pqxdh.Open(_kit.RecipientInput(swappedHeader), swapped, sealedMessage.Ciphertext));
    }

    [Fact]
    public void Version3HeaderWithoutMlDsaKeyIsInvalid()
    {
        var sealedMessage = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.HybridBundle(true, KemPreKeyKind.OneTime)), Message);
        Assert.Throws<ArgumentException>(() => PqxdhService.ValidateHeader(sealedMessage.Header with { SenderMlDsaIdentityPublicKey = null }));
        Assert.Throws<ArgumentException>(() => PqxdhService.ValidateHeader(sealedMessage.Header with { Version = 2 }));
        Assert.Throws<ArgumentException>(() => PqxdhService.ValidateHeader(sealedMessage.Header with { Version = 4 }));
    }
}
