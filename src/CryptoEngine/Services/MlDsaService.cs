using CryptoEngine.Interfaces;
using Org.BouncyCastle.Crypto.Parameters;
using Org.BouncyCastle.Crypto.Signers;
using System.Security.Cryptography;
using System.Text;

namespace CryptoEngine.Services
{
    /// <summary>
    /// ML-DSA-65 through BouncyCastle, deterministic variant, with the FIPS 204 context string
    /// <see cref="SignatureContext"/> on every signature (domain separation from any other use of the key).
    /// <para>
    /// The identity key of an account is not random: its seed is derived from the seed of the Ed25519 identity
    /// (<see cref="DeriveIdentitySeed"/>). Every device of the account computes the same key from the vault, nothing new
    /// has to be stored, and an older client that rewrites the vault cannot lose it. A quantum attacker who recovers the
    /// Ed25519 secret scalar from the public key still cannot reach the seed: the scalar is a SHA-512 output of it.
    /// </para>
    /// </summary>
    public class MlDsaService : IMlDsaService
    {
        public const int PublicKeyLength = 1952;
        public const int SignatureLength = 3309;
        public const int SeedLength = 32;

        private const string SignatureContext = "NOX-MLDSA-V1";
        private const string IdentitySeedInfo = "NOX-MLDSA-IDENTITY-SEED-V1";
        private const int Ed25519SeedLength = 32;
        private const int Ed25519PrivateKeyLength = 64;

        private static readonly MLDsaParameters Parameters = MLDsaParameters.ml_dsa_65;
        private static readonly byte[] Context = Encoding.UTF8.GetBytes(SignatureContext);

        public byte[] GetPublicKey(byte[] seed) => FromSeed(seed).GetPublicKeyEncoded();

        public byte[] Sign(byte[] message, byte[] seed)
        {
            ArgumentNullException.ThrowIfNull(message);
            var signer = new MLDsaSigner(Parameters, deterministic: true);
            signer.Init(true, new ParametersWithContext(FromSeed(seed), Context));
            signer.BlockUpdate(message, 0, message.Length);
            return signer.GenerateSignature();
        }

        public bool Verify(byte[] message, byte[] signature, byte[] publicKey)
        {
            ArgumentNullException.ThrowIfNull(message);
            if (signature is not { Length: SignatureLength } || publicKey is not { Length: PublicKeyLength })
                return false;
            try
            {
                var verifier = new MLDsaSigner(Parameters, deterministic: true);
                verifier.Init(false, new ParametersWithContext(MLDsaPublicKeyParameters.FromEncoding(Parameters, publicKey), Context));
                verifier.BlockUpdate(message, 0, message.Length);
                return verifier.VerifySignature(signature);
            }
            catch (Exception ex) when (ex is ArgumentException or InvalidOperationException)
            {
                return false;
            }
        }

        /// <summary>
        /// Seed of the ML-DSA identity key: HKDF-SHA256 of the 32-byte Ed25519 seed (the first half of the libsodium
        /// private key) with info "NOX-MLDSA-IDENTITY-SEED-V1".
        /// </summary>
        public static byte[] DeriveIdentitySeed(byte[] ed25519PrivateKey)
        {
            ArgumentNullException.ThrowIfNull(ed25519PrivateKey);
            if (ed25519PrivateKey.Length is not (Ed25519PrivateKeyLength or Ed25519SeedLength))
                throw new ArgumentException($"Ed25519 private key must be {Ed25519PrivateKeyLength} bytes.", nameof(ed25519PrivateKey));

            byte[] ed25519Seed = ed25519PrivateKey[..Ed25519SeedLength];
            try
            {
                return HKDF.DeriveKey(HashAlgorithmName.SHA256, ed25519Seed, SeedLength, salt: null, Encoding.UTF8.GetBytes(IdentitySeedInfo));
            }
            finally
            {
                CryptographicOperations.ZeroMemory(ed25519Seed);
            }
        }

        private static MLDsaPrivateKeyParameters FromSeed(byte[] seed)
        {
            ArgumentNullException.ThrowIfNull(seed);
            if (seed.Length != SeedLength)
                throw new ArgumentException($"ML-DSA seed must be {SeedLength} bytes.", nameof(seed));
            return MLDsaPrivateKeyParameters.FromSeed(Parameters, seed);
        }
    }
}
