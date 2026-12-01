using Client.Core.Models;

namespace Client.Core.Interfaces
{
    public interface IUserVaultService
    {
        UserKeyPayload DecryptVault(
            string password,
            byte[] payloadSalt,
            byte[] encryptedKeyPayload);

        byte[] EncryptVault(
            string password,
            byte[] payloadSalt,
            UserKeyPayload payload);

        /// <summary>
        /// Argon2id key of the vault (same algorithm, parameters and salt as always). Computed once at sign-in
        /// and kept in memory, so later saves and the local chat store do not run Argon2 again.
        /// </summary>
        byte[] DerivePayloadKey(string password, byte[] payloadSalt);

        UserKeyPayload DecryptVault(byte[] payloadKey, byte[] encryptedKeyPayload);

        /// <summary>Same output format as <see cref="EncryptVault(string, byte[], UserKeyPayload)"/>.</summary>
        byte[] EncryptVault(byte[] payloadKey, UserKeyPayload payload);
    }
}
