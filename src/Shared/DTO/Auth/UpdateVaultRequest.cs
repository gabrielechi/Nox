namespace Shared.DTO.Auth
{
    public class UpdateVaultRequest
    {
        public byte[] EncryptedKeyPayload { get; set; } = [];

        /// <summary>
        /// Version of the vault the client started from. When given and different from the server's, the
        /// update is refused with 409 and <see cref="VaultConflictResponse"/>. Old clients do not send it.
        /// </summary>
        public long? ExpectedVaultVersion { get; set; }
    }
}