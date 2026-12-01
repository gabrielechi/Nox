namespace CryptoEngine.Models
{
    /// <param name="PublicKey">ML-KEM-768 encapsulation key (1184 bytes).</param>
    /// <param name="PrivateKey">ML-KEM-768 seed (64 bytes): the decapsulation key is derived from it.</param>
    public record KemKeyPair(byte[] PublicKey, byte[] PrivateKey);

    /// <param name="Ciphertext">ML-KEM-768 ciphertext (1088 bytes), sent to the owner of the key.</param>
    /// <param name="SharedSecret">32-byte shared secret, to be erased after use.</param>
    public record KemEncapsulationResult(byte[] Ciphertext, byte[] SharedSecret);

    /// <summary>Kind of a signed ML-KEM prekey. The value is part of the signed message.</summary>
    public enum KemPreKeyKind : byte
    {
        OneTime = 1,
        LastResort = 2
    }
}
