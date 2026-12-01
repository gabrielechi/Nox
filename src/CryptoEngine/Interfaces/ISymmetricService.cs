using System;
using System.Collections.Generic;
using System.Text;

namespace CryptoEngine.Interfaces
{
    public interface ISymmetricService
    {
        byte[] GenerateKey();
        byte[] Encrypt(byte[] plaintext, byte[] key);
        byte[] Decrypt(byte[] encryptedData, byte[] key);

        /// <summary>AES-256-GCM with associated data: same output layout (nonce ‖ tag ‖ ciphertext) as <see cref="Encrypt(byte[], byte[])"/>.</summary>
        byte[] Encrypt(byte[] plaintext, byte[] key, byte[] associatedData);

        /// <summary>Fails with an authentication error if the data or the associated data were modified.</summary>
        byte[] Decrypt(byte[] encryptedData, byte[] key, byte[] associatedData);
    }
}
