using System.Security.Cryptography;
using System.Text;
using CryptoEngine.Models;
using CryptoEngine.Services;

namespace CryptoEngine.Tests;

public class PqxdhServiceTests
{
    private readonly PqxdhTestKit _kit = new();
    private static readonly byte[] Message = Encoding.UTF8.GetBytes("ciao Bob 👋");

    [Theory]
    [InlineData(true, KemPreKeyKind.OneTime)]
    [InlineData(false, KemPreKeyKind.OneTime)]
    [InlineData(true, KemPreKeyKind.LastResort)]
    [InlineData(false, KemPreKeyKind.LastResort)]
    public void RoundTrip(bool withOpk, KemPreKeyKind kind)
    {
        var sealedMessage = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.Bundle(withOpk, kind)), Message);

        Assert.Equal(2, sealedMessage.Header.Version);
        Assert.Equal(withOpk ? PqxdhTestKit.OpkId : null, sealedMessage.Header.RecipientOneTimePreKeyId);
        Assert.Equal(kind, sealedMessage.Header.RecipientKemPreKeyKind);
        Assert.Equal(1088, sealedMessage.Header.KemCiphertext.Length);
        Assert.Equal(Message, _kit.OpenAsBob(sealedMessage));
    }

    [Fact]
    public void SenderAndRecipientDeriveTheSameRootKey()
    {
        var result = _kit.Pqxdh.CreateSenderSecret(_kit.SenderInput(_kit.Bundle(true, KemPreKeyKind.OneTime)));
        Assert.Equal(result.RootKey, _kit.Pqxdh.CreateRecipientSecret(_kit.RecipientInput(result.Header)));
        Assert.Equal(32, result.RootKey.Length);
    }

    [Fact]
    public void EveryMessageUsesANewAgreement()
    {
        var bundle = _kit.Bundle(false, KemPreKeyKind.LastResort);
        var a = _kit.Pqxdh.Seal(_kit.SenderInput(bundle), Message);
        var b = _kit.Pqxdh.Seal(_kit.SenderInput(bundle), Message);
        Assert.NotEqual(a.Header.SenderEphemeralPublicKey, b.Header.SenderEphemeralPublicKey);
        Assert.NotEqual(a.Header.KemCiphertext, b.Header.KemCiphertext);
        Assert.NotEqual(a.Header.MessageId, b.Header.MessageId);
    }

    [Fact]
    public void TamperedSignedPreKeySignatureIsRejected()
    {
        var bundle = _kit.Bundle(true, KemPreKeyKind.OneTime);
        bundle.SignedPreKeySignature[5] ^= 1;
        var ex = Assert.Throws<InvalidOperationException>(() => _kit.Pqxdh.Seal(_kit.SenderInput(bundle), Message));
        Assert.Contains("signed prekey", ex.Message);
    }

    [Fact]
    public void TamperedKemSignatureIsRejected()
    {
        var bundle = _kit.Bundle(true, KemPreKeyKind.OneTime);
        bundle.KemPreKeySignature[5] ^= 1;
        var ex = Assert.Throws<InvalidOperationException>(() => _kit.Pqxdh.Seal(_kit.SenderInput(bundle), Message));
        Assert.Contains("ML-KEM", ex.Message);
    }

    [Fact]
    public void KemKeySwappedByTheServerIsRejected()
    {
        // A server that replaces the KEM key with its own cannot sign it with Bob's identity.
        var bundle = _kit.Bundle(true, KemPreKeyKind.OneTime) with { KemPreKeyPublicKey = _kit.Kem.GenerateKeyPair().PublicKey };
        Assert.Throws<InvalidOperationException>(() => _kit.Pqxdh.Seal(_kit.SenderInput(bundle), Message));
    }

    [Fact]
    public void KemKindIsCoveredByTheSignature()
    {
        // A last-resort key presented as one-time (or vice versa) fails verification.
        var bundle = _kit.Bundle(true, KemPreKeyKind.LastResort) with { KemPreKeyKind = KemPreKeyKind.OneTime };
        Assert.Throws<InvalidOperationException>(() => _kit.Pqxdh.Seal(_kit.SenderInput(bundle), Message));
    }

    [Fact]
    public void TamperedCiphertextFails()
    {
        var m = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.Bundle(true, KemPreKeyKind.OneTime)), Message);
        m.Ciphertext[^1] ^= 1;
        Assert.ThrowsAny<CryptographicException>(() => _kit.OpenAsBob(m));
    }

    [Fact]
    public void TamperedHeaderBytesFail()
    {
        var m = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.Bundle(true, KemPreKeyKind.OneTime)), Message);
        // Same JSON meaning, different bytes (a space added): the associated data no longer matches.
        string json = Encoding.UTF8.GetString(m.SerializedHeader);
        byte[] altered = Encoding.UTF8.GetBytes(json.Replace("{\"version\"", "{ \"version\""));
        Assert.ThrowsAny<CryptographicException>(() =>
            _kit.Pqxdh.Open(_kit.RecipientInput(m.Header), altered, m.Ciphertext));
    }

    [Fact]
    public void ChangedSenderInHeaderFails()
    {
        var m = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.Bundle(true, KemPreKeyKind.OneTime)), Message);
        var forged = m.Header with { SenderUsername = "mallory" };
        byte[] forgedBytes = _kit.Serializer.Serialize(forged);
        Assert.ThrowsAny<CryptographicException>(() => _kit.Pqxdh.Open(_kit.RecipientInput(forged), forgedBytes, m.Ciphertext));
    }

    [Fact]
    public void HeaderObjectMustMatchItsBytes()
    {
        var m = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.Bundle(true, KemPreKeyKind.OneTime)), Message);
        var other = m.Header with { MessageId = Guid.NewGuid() };
        Assert.Throws<ArgumentException>(() => _kit.Pqxdh.Open(_kit.RecipientInput(other), m.SerializedHeader, m.Ciphertext));
    }

    [Fact]
    public void ChangedAssociatedIdentityFails()
    {
        // Bob believes the message is for another identity key: the associated data differs.
        var m = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.Bundle(true, KemPreKeyKind.OneTime)), Message);
        var input = _kit.RecipientInput(m.Header) with { RecipientEd25519IdentityPublicKey = _kit.KeyPairs.GenerateEd25519KeyPair().PublicKey };
        Assert.ThrowsAny<CryptographicException>(() => _kit.Pqxdh.Open(input, m.SerializedHeader, m.Ciphertext));
    }

    [Fact]
    public void WrongKemKeyFails()
    {
        var m = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.Bundle(true, KemPreKeyKind.OneTime)), Message);
        var input = _kit.RecipientInput(m.Header, kemPrivateOverride: _kit.Kem.GenerateKeyPair().PrivateKey);
        Assert.ThrowsAny<CryptographicException>(() => _kit.Pqxdh.Open(input, m.SerializedHeader, m.Ciphertext));
    }

    [Fact]
    public void TamperedKemCiphertextFails()
    {
        var m = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.Bundle(false, KemPreKeyKind.OneTime)), Message);
        byte[] kemCiphertext = (byte[])m.Header.KemCiphertext.Clone();
        kemCiphertext[0] ^= 1;
        var forged = m.Header with { KemCiphertext = kemCiphertext };
        Assert.ThrowsAny<CryptographicException>(() =>
            _kit.Pqxdh.Open(_kit.RecipientInput(forged), _kit.Serializer.Serialize(forged), m.Ciphertext));
    }

    [Fact]
    public void MissingOneTimePreKeyFails()
    {
        var m = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.Bundle(true, KemPreKeyKind.OneTime)), Message);
        var input = _kit.RecipientInput(m.Header) with { OneTimePreKeyPrivateKey = null, OneTimePreKeyId = null };
        Assert.Throws<ArgumentException>(() => _kit.Pqxdh.Open(input, m.SerializedHeader, m.Ciphertext));
    }

    [Fact]
    public void KemKindMismatchWithHeaderFails()
    {
        var m = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.Bundle(true, KemPreKeyKind.OneTime)), Message);
        var input = _kit.RecipientInput(m.Header) with { KemPreKeyKind = KemPreKeyKind.LastResort };
        Assert.Throws<ArgumentException>(() => _kit.Pqxdh.Open(input, m.SerializedHeader, m.Ciphertext));
    }

    [Fact]
    public void HeaderRoundTripsThroughJson()
    {
        var m = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.Bundle(true, KemPreKeyKind.LastResort)), Message);
        var parsed = _kit.Serializer.Deserialize(m.SerializedHeader);
        Assert.Equal(m.SerializedHeader, _kit.Serializer.Serialize(parsed));
        Assert.Contains("\"kemCiphertext\":\"", Encoding.UTF8.GetString(m.SerializedHeader)); // Base64
        Assert.Throws<InvalidOperationException>(() => _kit.Serializer.Deserialize(Encoding.UTF8.GetBytes("{\"version\":2}")));
        Assert.Throws<InvalidOperationException>(() => _kit.Serializer.Deserialize(Encoding.UTF8.GetBytes("not json")));
    }

    [Fact]
    public void UnsupportedVersionIsRejected()
    {
        var m = _kit.Pqxdh.Seal(_kit.SenderInput(_kit.Bundle(true, KemPreKeyKind.OneTime)), Message);
        var v3 = m.Header with { Version = 3 };
        Assert.Throws<ArgumentException>(() => _kit.Pqxdh.Open(_kit.RecipientInput(v3), _kit.Serializer.Serialize(v3), m.Ciphertext));
    }

    [Fact]
    public void KemSignatureMessageLayout()
    {
        byte[] pub = new byte[1184];
        pub[0] = 0xAB;
        byte[] message = PqxdhService.BuildKemPreKeySignatureMessage(KemPreKeyKind.LastResort, 0x01020304, pub);
        byte[] context = Encoding.UTF8.GetBytes("NOX-PQXDH-KEM-SIGNATURE-V1");
        Assert.Equal(context, message[..context.Length]);
        Assert.Equal(2, message[context.Length]);
        Assert.Equal(new byte[] { 4, 3, 2, 1 }, message[(context.Length + 1)..(context.Length + 5)]);
        Assert.Equal(0xAB, message[context.Length + 5]);
        Assert.Equal(context.Length + 5 + 1184, message.Length);
        Assert.Throws<ArgumentException>(() => PqxdhService.BuildKemPreKeySignatureMessage(KemPreKeyKind.OneTime, 1, new byte[32]));
        Assert.Throws<ArgumentOutOfRangeException>(() => PqxdhService.BuildKemPreKeySignatureMessage((KemPreKeyKind)7, 1, pub));
    }

    [Fact]
    public void BundleWithBadLengthsIsRejected()
    {
        var bundle = _kit.Bundle(true, KemPreKeyKind.OneTime);
        Assert.Throws<ArgumentException>(() => _kit.Pqxdh.Seal(_kit.SenderInput(bundle with { KemPreKeyPublicKey = new byte[1000] }), Message));
        Assert.Throws<ArgumentException>(() => _kit.Pqxdh.Seal(_kit.SenderInput(bundle with { OneTimePreKeyPublicKey = null }), Message));
        Assert.Throws<ArgumentException>(() => _kit.Pqxdh.Seal(_kit.SenderInput(bundle with { SignedPreKeyPublicKey = new byte[31] }), Message));
    }
}
