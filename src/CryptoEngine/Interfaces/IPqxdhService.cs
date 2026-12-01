using CryptoEngine.Models;

namespace CryptoEngine.Interfaces
{
    /// <summary>
    /// PQXDH (X3DH + ML-KEM-768) for chat messages. Every message runs a new key agreement: there is no
    /// ratchet; the header version lets one be added later.
    /// </summary>
    public interface IPqxdhService
    {
        PqxdhSecretResult CreateSenderSecret(PqxdhSenderSecretInput input);

        /// <summary>Root key SK computed by the recipient from its private keys and the header.</summary>
        byte[] CreateRecipientSecret(PqxdhRecipientSecretInput input);

        /// <summary>Key agreement + AES-256-GCM of <paramref name="plaintext"/>; all secrets are erased before returning.</summary>
        PqxdhSealedMessage Seal(PqxdhSenderSecretInput input, byte[] plaintext);

        /// <summary>
        /// Opens a message. <paramref name="serializedHeader"/> are the exact bytes received (associated data),
        /// <c>input.Header</c> their deserialized form. Fails if any byte was modified or a key is wrong.
        /// </summary>
        byte[] Open(PqxdhRecipientSecretInput input, byte[] serializedHeader, byte[] ciphertext);
    }

    public interface IPqxdhHeaderSerializer
    {
        byte[] Serialize(PqxdhMessageHeader header);
        PqxdhMessageHeader Deserialize(byte[] serializedHeader);
    }
}
