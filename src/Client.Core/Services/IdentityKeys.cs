using Client.Core.Models;
using CryptoEngine.Services;
using System.Security.Cryptography;

namespace Client.Core.Services
{
    /// <summary>
    /// The ML-DSA-65 identity key of NOX 5.0 and the fingerprint V2. The private key is never stored: it is derived from
    /// the Ed25519 identity of the vault (<see cref="MlDsaService.DeriveIdentitySeed"/>), so every device of the account
    /// has the same key and an older client that rewrites the vault cannot lose it.
    /// </summary>
    public static class IdentityKeys
    {
        private static readonly MlDsaService MlDsa = new();
        private static readonly IdentityFingerprintService Fingerprints = new();
        private static readonly Dictionary<string, byte[]> PublicKeys = [];

        /// <summary>ML-DSA-65 public key (1952 bytes) of the identity whose Ed25519 private key is given.</summary>
        public static byte[] MlDsaPublicKey(byte[] ed25519PrivateKey)
        {
            string cacheKey = Convert.ToBase64String(SHA256.HashData(ed25519PrivateKey));
            lock (PublicKeys)
                if (PublicKeys.TryGetValue(cacheKey, out byte[]? cached))
                    return (byte[])cached.Clone();

            byte[] seed = MlDsaService.DeriveIdentitySeed(ed25519PrivateKey);
            try
            {
                byte[] publicKey = MlDsa.GetPublicKey(seed);
                lock (PublicKeys)
                    PublicKeys[cacheKey] = publicKey;
                return (byte[])publicKey.Clone();
            }
            finally
            {
                CryptographicOperations.ZeroMemory(seed);
            }
        }

        public static byte[] MlDsaPublicKey(UserKeyPayload vault) => MlDsaPublicKey(vault.Ed25519IdentityPrivateKey);

        /// <summary>ML-DSA-65 signature (deterministic) of <paramref name="message"/> with the identity of the vault.</summary>
        public static byte[] SignWithMlDsa(UserKeyPayload vault, byte[] message)
        {
            byte[] seed = MlDsaService.DeriveIdentitySeed(vault.Ed25519IdentityPrivateKey);
            try
            {
                return MlDsa.Sign(message, seed);
            }
            finally
            {
                CryptographicOperations.ZeroMemory(seed);
            }
        }

        /// <summary>Fingerprint V2 (username, X25519, Ed25519, ML-DSA-65), 16 groups of 4 hexadecimal characters.</summary>
        public static string Fingerprint(string username, byte[] x25519, byte[] ed25519, byte[] mlDsa)
        {
            byte[] hash = Fingerprints.ComputeFingerprintV2(username, x25519, ed25519, mlDsa);
            return Fingerprints.FormatFingerprint(hash, hash.Length);
        }

        /// <summary>Fingerprint V2 of the own identity.</summary>
        public static string Fingerprint(string username, UserKeyPayload vault) =>
            Fingerprint(username, vault.X25519IdentityPublicKey, vault.Ed25519IdentityPublicKey, MlDsaPublicKey(vault));

        /// <summary>
        /// Fingerprint of a trusted contact: V2, or the NOX 4.x fingerprint for a contact without ML-DSA key (not trusted
        /// by NOX 5.0 until it is verified again).
        /// </summary>
        public static string Fingerprint(TrustedContact contact)
        {
            if (contact.MlDsaIdentityPublicKey is { } mlDsa)
                return Fingerprint(contact.Username, contact.X25519IdentityPublicKey, contact.Ed25519IdentityPublicKey, mlDsa);
            byte[] hash = Fingerprints.ComputeFingerprint(contact.Username, contact.X25519IdentityPublicKey, contact.Ed25519IdentityPublicKey);
            return Fingerprints.FormatFingerprint(hash, hash.Length);
        }

        /// <summary>The trusted keys of <paramref name="contact"/> are exactly these (ML-DSA key included).</summary>
        public static bool Matches(TrustedContact contact, byte[] x25519, byte[] ed25519, byte[]? mlDsa) =>
            contact.MlDsaIdentityPublicKey is not null && mlDsa is not null &&
            contact.X25519IdentityPublicKey.AsSpan().SequenceEqual(x25519) &&
            contact.Ed25519IdentityPublicKey.AsSpan().SequenceEqual(ed25519) &&
            contact.MlDsaIdentityPublicKey.AsSpan().SequenceEqual(mlDsa);

        /// <summary>A bundle of NOX 5.0: ML-DSA identity key and both ML-DSA prekey signatures.</summary>
        public static bool HasMlDsa(Shared.DTO.X3DH.PreKeyBundleResponse bundle) =>
            bundle.MlDsaIdentityPublicKey is { Length: MlDsaService.PublicKeyLength } &&
            bundle.SignedPreKeyMlDsaSignature is { Length: MlDsaService.SignatureLength } &&
            bundle.KemPreKeyMlDsaSignature is { Length: MlDsaService.SignatureLength };
    }
}
