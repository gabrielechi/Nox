namespace Shared.DTO.X3DH
{
    /// <summary>ML-KEM-768 prekey: public key (1184 bytes) signed with the Ed25519 identity of its owner.</summary>
    public class KemPreKeyDto
    {
        public int KeyId { get; set; }
        public byte[] PublicKey { get; set; } = [];
        public byte[] Signature { get; set; } = [];
        /// <summary>Second signature with the ML-DSA-65 identity key (NOX 5.0, 3309 bytes); null from older clients.</summary>
        public byte[]? MlDsaSignature { get; set; }
    }

    /// <summary>ML-DSA-65 identity key (1952 bytes) of an account created before NOX 5.0.</summary>
    public class SetMlDsaIdentityKeyRequest
    {
        public byte[] PublicKey { get; set; } = [];
    }

    public class UploadKemOneTimePreKeysRequest
    {
        public List<KemPreKeyDto> Keys { get; set; } = [];
    }

    /// <summary>Deletes every ML-KEM prekey of the user and stores these ones, in one transaction.</summary>
    public class ResetKemPreKeysRequest
    {
        public KemPreKeyDto LastResort { get; set; } = new();
        public List<KemPreKeyDto> OneTimeKeys { get; set; } = [];
    }
}
