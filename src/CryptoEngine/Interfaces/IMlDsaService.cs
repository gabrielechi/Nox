namespace CryptoEngine.Interfaces
{
    /// <summary>
    /// ML-DSA-65 (FIPS 204) signatures of the identity. Private keys are the 32-byte seed ξ; signing is deterministic,
    /// so a signature can be rebuilt from the seed and the message instead of being stored.
    /// </summary>
    public interface IMlDsaService
    {
        /// <summary>Public key (1952 bytes) of a 32-byte seed.</summary>
        byte[] GetPublicKey(byte[] seed);

        /// <summary>Signature (3309 bytes) of <paramref name="message"/>; the same inputs always give the same signature.</summary>
        byte[] Sign(byte[] message, byte[] seed);

        bool Verify(byte[] message, byte[] signature, byte[] publicKey);
    }
}
