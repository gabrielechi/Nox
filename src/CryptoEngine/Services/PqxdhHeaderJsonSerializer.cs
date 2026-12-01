using CryptoEngine.Interfaces;
using CryptoEngine.Models;
using System.Text.Json;

namespace CryptoEngine.Services
{
    /// <summary>JSON header of chat messages, like <see cref="X3dhHeaderJsonSerializer"/>: camelCase, byte arrays in Base64.</summary>
    public class PqxdhHeaderJsonSerializer : IPqxdhHeaderSerializer
    {
        private static readonly JsonSerializerOptions Options = new()
        {
            PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
            WriteIndented = false
        };

        public byte[] Serialize(PqxdhMessageHeader header)
        {
            return JsonSerializer.SerializeToUtf8Bytes(header, Options);
        }

        public PqxdhMessageHeader Deserialize(byte[] serializedHeader)
        {
            PqxdhMessageHeader? header;
            try
            {
                header = JsonSerializer.Deserialize<PqxdhMessageHeader>(serializedHeader, Options);
            }
            catch (JsonException ex)
            {
                throw new InvalidOperationException("Invalid PQXDH header.", ex);
            }

            if (header is null ||
                header.SenderUsername is null ||
                header.SenderX25519IdentityPublicKey is null ||
                header.SenderEd25519IdentityPublicKey is null ||
                header.SenderEphemeralPublicKey is null ||
                header.KemCiphertext is null)
                throw new InvalidOperationException("Invalid PQXDH header.");

            return header;
        }
    }
}
