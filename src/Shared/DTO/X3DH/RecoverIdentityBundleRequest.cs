namespace Shared.DTO.X3DH
{
    public class RecoverIdentityBundleRequest
    {
        public string Password { get; set; } = string.Empty;
        public byte[] EncryptedKeyPayload { get; set; } = [];
        public byte[] X25519IdentityPublicKey { get; set; } = [];
        public byte[] Ed25519IdentityPublicKey { get; set; } = [];
        public int SignedPreKeyId { get; set; }
        public byte[] SignedPreKeyPublicKey { get; set; } = [];
        public byte[] SignedPreKeySignature { get; set; } = [];
        public List<OneTimePreKeyDto> OneTimePreKeys { get; set; } = [];

        // ML-KEM prekeys of the new identity (NOX 4.0). Old clients do not send them: the server then
        // deletes the user's KEM prekeys anyway, because they no longer match the identity.
        public KemPreKeyDto? KemLastResortPreKey { get; set; }
        public List<KemPreKeyDto>? KemOneTimePreKeys { get; set; }

        // NOX 5.0: ML-DSA-65 key of the new identity and the second signature of the signed prekey.
        public byte[]? MlDsaIdentityPublicKey { get; set; }
        public byte[]? SignedPreKeyMlDsaSignature { get; set; }
    }
}
