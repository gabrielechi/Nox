using Client.Core.Interfaces;
using Client.Core.Models;
using CryptoEngine.Interfaces;
using System.Security.Cryptography;
using System.Text.Json;

namespace Client.Core.Services
{
    public class UserVaultService : IUserVaultService
    {
        private static readonly JsonSerializerOptions JsonOptions = new()
        {
            PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
            WriteIndented = false
        };

        private readonly IArgonKeyDerivationService _argonService;
        private readonly ISymmetricService _symmetricService;

        public UserVaultService(
            IArgonKeyDerivationService argonService,
            ISymmetricService symmetricService)
        {
            _argonService = argonService;
            _symmetricService = symmetricService;
        }

        public UserKeyPayload DecryptVault(
            string password,
            byte[] payloadSalt,
            byte[] encryptedKeyPayload)
        {
            byte[] payloadKey = _argonService.DerivePayloadKey(password, payloadSalt);
            try
            {
                return DecryptVault(payloadKey, encryptedKeyPayload);
            }
            finally
            {
                CryptographicOperations.ZeroMemory(payloadKey);
            }
        }

        public byte[] EncryptVault(
            string password,
            byte[] payloadSalt,
            UserKeyPayload payload)
        {
            byte[] payloadKey = _argonService.DerivePayloadKey(password, payloadSalt);
            try
            {
                return EncryptVault(payloadKey, payload);
            }
            finally
            {
                CryptographicOperations.ZeroMemory(payloadKey);
            }
        }

        public byte[] DerivePayloadKey(string password, byte[] payloadSalt) =>
            _argonService.DerivePayloadKey(password, payloadSalt);

        public UserKeyPayload DecryptVault(byte[] payloadKey, byte[] encryptedKeyPayload)
        {
            byte[] plaintext = _symmetricService.Decrypt(
                encryptedKeyPayload,
                payloadKey);

            try
            {
                UserKeyPayload? payload = JsonSerializer.Deserialize<UserKeyPayload>(
                    plaintext,
                    JsonOptions);

                if (payload is null)
                    throw new InvalidOperationException(Texts.T("TheEncryptedVaultContentIsInvalid"));

                return payload;
            }
            finally
            {
                CryptographicOperations.ZeroMemory(plaintext);
            }
        }

        public byte[] EncryptVault(byte[] payloadKey, UserKeyPayload payload)
        {
            byte[] plaintext = JsonSerializer.SerializeToUtf8Bytes(
                payload,
                JsonOptions);

            try
            {
                return _symmetricService.Encrypt(
                    plaintext,
                    payloadKey);
            }
            finally
            {
                CryptographicOperations.ZeroMemory(plaintext);
            }
        }
    }
}
