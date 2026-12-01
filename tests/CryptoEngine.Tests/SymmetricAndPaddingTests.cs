using System.Security.Cryptography;
using System.Text;
using CryptoEngine.Services;

namespace CryptoEngine.Tests;

public class SymmetricAndPaddingTests
{
    private readonly AesGcmSymmetricService _aes = new();

    [Fact]
    public void AssociatedDataRoundTrip()
    {
        byte[] key = _aes.GenerateKey(), ad = Encoding.UTF8.GetBytes("context");
        byte[] encrypted = _aes.Encrypt(Encoding.UTF8.GetBytes("hello"), key, ad);
        Assert.Equal("hello", Encoding.UTF8.GetString(_aes.Decrypt(encrypted, key, ad)));
    }

    [Fact]
    public void WrongAssociatedDataFails()
    {
        byte[] key = _aes.GenerateKey();
        byte[] encrypted = _aes.Encrypt(Encoding.UTF8.GetBytes("hello"), key, [1, 2, 3]);
        Assert.ThrowsAny<CryptographicException>(() => _aes.Decrypt(encrypted, key, [1, 2, 4]));
        Assert.ThrowsAny<CryptographicException>(() => _aes.Decrypt(encrypted, key));
    }

    [Fact]
    public void ExistingMethodsKeepTheirFormat()
    {
        // Encrypt/Decrypt without associated data (vault, file metadata) are unchanged: nonce ‖ tag ‖ ciphertext.
        byte[] key = _aes.GenerateKey();
        byte[] encrypted = _aes.Encrypt(new byte[10], key);
        Assert.Equal(12 + 16 + 10, encrypted.Length);
        Assert.Equal(new byte[10], _aes.Decrypt(encrypted, key));
        Assert.Equal(new byte[10], _aes.Decrypt(encrypted, key, []));
    }

    [Theory]
    [InlineData(0, 256)]
    [InlineData(1, 256)]
    [InlineData(255, 256)]
    [InlineData(256, 512)]
    [InlineData(16000, 16128)]
    public void PaddingReachesAMultipleOf256(int length, int expected)
    {
        byte[] data = RandomNumberGenerator.GetBytes(length);
        byte[] padded = MessagePadding.Pad(data);
        Assert.Equal(expected, padded.Length);
        Assert.Equal(0x80, padded[length]);
        Assert.Equal(data, MessagePadding.Unpad(padded));
    }

    [Fact]
    public void DataEndingWithZerosOr0x80SurvivesPadding()
    {
        byte[] data = [1, 0x80, 0, 0];
        Assert.Equal(data, MessagePadding.Unpad(MessagePadding.Pad(data)));
    }

    [Fact]
    public void InvalidPaddingIsRejected()
    {
        Assert.Throws<FormatException>(() => MessagePadding.Unpad(new byte[256]));
        Assert.Throws<FormatException>(() => MessagePadding.Unpad([1, 2, 3]));
    }
}
