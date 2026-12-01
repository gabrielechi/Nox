using CryptoEngine.Services;

namespace CryptoEngine.Tests;

public class MlKemServiceTests
{
    private readonly MlKemService _kem = new();

    [Fact]
    public void KeyPairHasFips203Lengths()
    {
        var pair = _kem.GenerateKeyPair();
        Assert.Equal(1184, pair.PublicKey.Length);
        Assert.Equal(64, pair.PrivateKey.Length); // only the seed is stored
    }

    [Fact]
    public void EncapsulateAndDecapsulateAgree()
    {
        var pair = _kem.GenerateKeyPair();
        var result = _kem.Encapsulate(pair.PublicKey);
        Assert.Equal(1088, result.Ciphertext.Length);
        Assert.Equal(32, result.SharedSecret.Length);
        Assert.Equal(result.SharedSecret, _kem.Decapsulate(pair.PrivateKey, result.Ciphertext));
    }

    [Fact]
    public void SeedRebuildsThePublicKey()
    {
        var pair = _kem.GenerateKeyPair();
        Assert.Equal(pair.PublicKey, _kem.GetPublicKey(pair.PrivateKey));
    }

    [Fact]
    public void WrongKeyGivesADifferentSecret()
    {
        var pair = _kem.GenerateKeyPair();
        var other = _kem.GenerateKeyPair();
        var result = _kem.Encapsulate(pair.PublicKey);
        Assert.NotEqual(result.SharedSecret, _kem.Decapsulate(other.PrivateKey, result.Ciphertext));
    }

    [Fact]
    public void ModifiedCiphertextGivesADifferentSecret()
    {
        var pair = _kem.GenerateKeyPair();
        var result = _kem.Encapsulate(pair.PublicKey);
        result.Ciphertext[100] ^= 1;
        Assert.NotEqual(result.SharedSecret, _kem.Decapsulate(pair.PrivateKey, result.Ciphertext));
    }

    [Fact]
    public void RejectsWrongLengths()
    {
        var pair = _kem.GenerateKeyPair();
        Assert.Throws<ArgumentException>(() => _kem.Encapsulate(pair.PublicKey[..1183]));
        Assert.Throws<ArgumentException>(() => _kem.Decapsulate(pair.PrivateKey[..63], new byte[1088]));
        Assert.Throws<ArgumentException>(() => _kem.Decapsulate(pair.PrivateKey, new byte[1087]));
    }
}
