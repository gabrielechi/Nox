using CryptoEngine.Models;

namespace CryptoEngine.Interfaces
{
    /// <summary>ML-KEM-768 (FIPS 203): key generation, encapsulation and decapsulation.</summary>
    public interface IKemService
    {
        /// <summary>New key pair. The private key is the 64-byte seed (d ‖ z) from which the full key is rebuilt.</summary>
        KemKeyPair GenerateKeyPair();

        /// <summary>Public key (1184 bytes) of a private key given as seed (64 bytes) or full encoding (2400 bytes).</summary>
        byte[] GetPublicKey(byte[] privateKey);

        KemEncapsulationResult Encapsulate(byte[] publicKey);

        /// <summary>Shared secret (32 bytes). A wrong key or a modified ciphertext gives a different secret (implicit rejection).</summary>
        byte[] Decapsulate(byte[] privateKey, byte[] ciphertext);
    }
}
