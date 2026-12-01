using CryptoEngine.Interfaces;
using CryptoEngine.Models;
using Org.BouncyCastle.Crypto;
using Org.BouncyCastle.Crypto.Generators;
using Org.BouncyCastle.Crypto.Kems;
using Org.BouncyCastle.Crypto.Parameters;
using Org.BouncyCastle.Security;

namespace CryptoEngine.Services
{
    /// <summary>ML-KEM-768 through BouncyCastle. Private keys are kept as their 64-byte seed.</summary>
    public class MlKemService : IKemService
    {
        public const int PublicKeyLength = 1184;
        public const int PrivateKeyEncodingLength = 2400;
        public const int SeedLength = 64;
        public const int CiphertextLength = 1088;
        public const int SharedSecretLength = 32;

        private static readonly MLKemParameters Parameters = MLKemParameters.ml_kem_768;
        private static readonly SecureRandom Random = new();

        public KemKeyPair GenerateKeyPair()
        {
            var generator = new MLKemKeyPairGenerator();
            generator.Init(new MLKemKeyGenerationParameters(Random, Parameters));
            AsymmetricCipherKeyPair pair = generator.GenerateKeyPair();

            var privateKey = (MLKemPrivateKeyParameters)pair.Private;
            var publicKey = (MLKemPublicKeyParameters)pair.Public;
            byte[] seed = privateKey.GetSeed()
                ?? throw new InvalidOperationException("ML-KEM key generation did not return a seed.");

            return new KemKeyPair(publicKey.GetEncoded(), seed);
        }

        public byte[] GetPublicKey(byte[] privateKey) => DecodePrivateKey(privateKey).GetPublicKeyEncoded();

        public KemEncapsulationResult Encapsulate(byte[] publicKey)
        {
            ArgumentNullException.ThrowIfNull(publicKey);
            if (publicKey.Length != PublicKeyLength)
                throw new ArgumentException($"ML-KEM public key must be {PublicKeyLength} bytes.", nameof(publicKey));

            var encapsulator = new MLKemEncapsulator(Parameters);
            encapsulator.Init(new ParametersWithRandom(MLKemPublicKeyParameters.FromEncoding(Parameters, publicKey), Random));

            byte[] ciphertext = new byte[encapsulator.EncapsulationLength];
            byte[] secret = new byte[encapsulator.SecretLength];
            encapsulator.Encapsulate(ciphertext, secret);
            return new KemEncapsulationResult(ciphertext, secret);
        }

        public byte[] Decapsulate(byte[] privateKey, byte[] ciphertext)
        {
            ArgumentNullException.ThrowIfNull(ciphertext);
            if (ciphertext.Length != CiphertextLength)
                throw new ArgumentException($"ML-KEM ciphertext must be {CiphertextLength} bytes.", nameof(ciphertext));

            var decapsulator = new MLKemDecapsulator(Parameters);
            decapsulator.Init(DecodePrivateKey(privateKey));

            byte[] secret = new byte[decapsulator.SecretLength];
            decapsulator.Decapsulate(ciphertext, secret);
            return secret;
        }

        private static MLKemPrivateKeyParameters DecodePrivateKey(byte[] privateKey)
        {
            ArgumentNullException.ThrowIfNull(privateKey);
            return privateKey.Length switch
            {
                SeedLength => MLKemPrivateKeyParameters.FromSeed(Parameters, privateKey),
                PrivateKeyEncodingLength => MLKemPrivateKeyParameters.FromEncoding(Parameters, privateKey),
                _ => throw new ArgumentException(
                    $"ML-KEM private key must be a {SeedLength}-byte seed or a {PrivateKeyEncodingLength}-byte encoding.",
                    nameof(privateKey))
            };
        }
    }
}
