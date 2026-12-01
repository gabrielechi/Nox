namespace Shared.DTO.Auth
{
    public class UpdateVaultResponse
    {
        public long VaultVersion { get; set; }
    }

    /// <summary>409 on PUT api/auth/vault: another device saved the vault first.</summary>
    public class VaultConflictResponse
    {
        public long VaultVersion { get; set; }
        public byte[] EncryptedKeyPayload { get; set; } = [];
    }
}
