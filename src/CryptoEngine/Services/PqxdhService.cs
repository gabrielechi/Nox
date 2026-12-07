using CryptoEngine.Interfaces;
using CryptoEngine.Models;
using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;

namespace CryptoEngine.Services
{
    /// <summary>
    /// PQXDH: the four X3DH Diffie-Hellman values plus an ML-KEM-768 shared secret, combined with HKDF.
    /// <code>
    /// SK = HKDF(DH1 ‖ DH2 ‖ DH3 [‖ DH4] ‖ SS, "NOX-PQXDH-ROOT-V1-WITH-OPK" | "...-WITHOUT-OPK")
    /// MK = HKDF(SK, "NOX-CHAT-MESSAGE-KEY-V1")
    /// AD = "NOX-CHAT-V1" ‖ IK_A(X25519) ‖ IK_A(Ed25519) ‖ IK_B(X25519) ‖ IK_B(Ed25519) ‖ header
    /// </code>
    /// The KEM prekey is signed with the Ed25519 identity of its owner: unlike an X25519 prekey,
    /// a KEM key is not authenticated by the Diffie-Hellman values.
    /// <para>
    /// Header version 3 (NOX 5.0) adds hybrid signatures: the signed prekey and the KEM prekey are signed with both
    /// Ed25519 and the ML-DSA-65 identity key of their owner, and the sender verifies both. A quantum attacker who can
    /// forge Ed25519 signatures still cannot slip in a KEM key of its own, so the ML-KEM secret stays out of its reach.
    /// The header carries the ML-DSA key of the sender, and the associated data binds the ML-DSA keys of both sides:
    /// <code>
    /// AD3 = "NOX-CHAT-V3" ‖ IK_A(X25519) ‖ IK_A(Ed25519) ‖ IK_A(ML-DSA) ‖ IK_B(X25519) ‖ IK_B(Ed25519) ‖ IK_B(ML-DSA) ‖ header
    /// </code>
    /// Key derivation (HKDF labels) is the same in both versions. Version 2 is still produced and read for a recipient
    /// without an ML-DSA key; whether to accept it is a decision of the caller.
    /// </para>
    /// </summary>
    public class PqxdhService : IPqxdhService
    {
        /// <summary>Header of NOX 4.x: Ed25519 signatures only.</summary>
        public const int HeaderVersion = 2;
        /// <summary>Header of NOX 5.0: hybrid Ed25519 + ML-DSA-65 signatures on the prekeys.</summary>
        public const int MlDsaHeaderVersion = 3;

        private const int PublicKeyLength = 32;
        private const int PrivateKeyLength = 32;
        private const int SignatureLength = 64;
        private const int RootKeyLength = 32;

        private const string KemPreKeySignatureContext = "NOX-PQXDH-KEM-SIGNATURE-V1";
        private const string HkdfInfoWithOpk = "NOX-PQXDH-ROOT-V1-WITH-OPK";
        private const string HkdfInfoWithoutOpk = "NOX-PQXDH-ROOT-V1-WITHOUT-OPK";
        private const string MessageKeyInfo = "NOX-CHAT-MESSAGE-KEY-V1";
        private const string AssociatedDataContext = "NOX-CHAT-V1";
        private const string AssociatedDataContextV3 = "NOX-CHAT-V3";

        private readonly IKeyPairService _keyPairService;
        private readonly IHkdfService _hkdfService;
        private readonly IKemService _kemService;
        private readonly ISymmetricService _symmetricService;
        private readonly IPqxdhHeaderSerializer _headerSerializer;
        private readonly IMlDsaService _mlDsaService;

        public PqxdhService(
            IKeyPairService keyPairService,
            IHkdfService hkdfService,
            IKemService kemService,
            ISymmetricService symmetricService,
            IPqxdhHeaderSerializer headerSerializer)
            : this(keyPairService, hkdfService, kemService, symmetricService, headerSerializer, new MlDsaService())
        {
        }

        public PqxdhService(
            IKeyPairService keyPairService,
            IHkdfService hkdfService,
            IKemService kemService,
            ISymmetricService symmetricService,
            IPqxdhHeaderSerializer headerSerializer,
            IMlDsaService mlDsaService)
        {
            _keyPairService = keyPairService;
            _hkdfService = hkdfService;
            _kemService = kemService;
            _symmetricService = symmetricService;
            _headerSerializer = headerSerializer;
            _mlDsaService = mlDsaService;
        }

        /// <summary>True for the header versions handled here (2 and 3).</summary>
        public static bool IsSupportedVersion(int version) => version is HeaderVersion or MlDsaHeaderVersion;

        public PqxdhSecretResult CreateSenderSecret(PqxdhSenderSecretInput input)
        {
            ArgumentNullException.ThrowIfNull(input);
            ValidateSenderInput(input);
            PqxdhPreKeyBundle bundle = input.RecipientBundle;

            bool signedPreKeyIsValid = _keyPairService.Verify(
                X3dhService.BuildSignedPreKeySignatureMessage(bundle.SignedPreKeyId, bundle.SignedPreKeyPublicKey),
                bundle.SignedPreKeySignature,
                bundle.RecipientEd25519IdentityPublicKey);
            if (!signedPreKeyIsValid)
                throw new InvalidOperationException("Recipient signed prekey signature is invalid.");

            bool kemPreKeyIsValid = _keyPairService.Verify(
                BuildKemPreKeySignatureMessage(bundle.KemPreKeyKind, bundle.KemPreKeyId, bundle.KemPreKeyPublicKey),
                bundle.KemPreKeySignature,
                bundle.RecipientEd25519IdentityPublicKey);
            if (!kemPreKeyIsValid)
                throw new InvalidOperationException("Recipient ML-KEM prekey signature is invalid.");

            bool hybrid = bundle.RecipientMlDsaIdentityPublicKey is not null;
            if (hybrid)
            {
                if (!_mlDsaService.Verify(
                        X3dhService.BuildSignedPreKeySignatureMessage(bundle.SignedPreKeyId, bundle.SignedPreKeyPublicKey),
                        bundle.SignedPreKeyMlDsaSignature!,
                        bundle.RecipientMlDsaIdentityPublicKey!))
                    throw new InvalidOperationException("Recipient signed prekey ML-DSA signature is invalid.");

                if (!_mlDsaService.Verify(
                        BuildKemPreKeySignatureMessage(bundle.KemPreKeyKind, bundle.KemPreKeyId, bundle.KemPreKeyPublicKey),
                        bundle.KemPreKeyMlDsaSignature!,
                        bundle.RecipientMlDsaIdentityPublicKey!))
                    throw new InvalidOperationException("Recipient ML-KEM prekey ML-DSA signature is invalid.");
            }

            var ephemeral = _keyPairService.GenerateX25519KeyPair();
            byte[] ephemeralPublicKey = ephemeral.PublicKey;
            byte[] ephemeralPrivateKey = ephemeral.PrivateKey;
            (ephemeral as IDisposable)?.Dispose();

            byte[]? dh1 = null, dh2 = null, dh3 = null, dh4 = null, sharedSecret = null;
            try
            {
                dh1 = _keyPairService.ComputeSharedSecret(input.SenderX25519IdentityPrivateKey, bundle.SignedPreKeyPublicKey);
                dh2 = _keyPairService.ComputeSharedSecret(ephemeralPrivateKey, bundle.RecipientX25519IdentityPublicKey);
                dh3 = _keyPairService.ComputeSharedSecret(ephemeralPrivateKey, bundle.SignedPreKeyPublicKey);
                if (bundle.OneTimePreKeyPublicKey is not null)
                    dh4 = _keyPairService.ComputeSharedSecret(ephemeralPrivateKey, bundle.OneTimePreKeyPublicKey);

                KemEncapsulationResult kem = _kemService.Encapsulate(bundle.KemPreKeyPublicKey);
                sharedSecret = kem.SharedSecret;

                byte[] rootKey = DeriveRootKey(dh1, dh2, dh3, dh4, sharedSecret);

                var header = new PqxdhMessageHeader(
                    Version: hybrid ? MlDsaHeaderVersion : HeaderVersion,
                    MessageId: Guid.NewGuid(),
                    SenderUsername: input.SenderUsername,
                    SenderX25519IdentityPublicKey: input.SenderX25519IdentityPublicKey,
                    SenderEd25519IdentityPublicKey: input.SenderEd25519IdentityPublicKey,
                    SenderEphemeralPublicKey: ephemeralPublicKey,
                    RecipientSignedPreKeyId: bundle.SignedPreKeyId,
                    RecipientOneTimePreKeyId: bundle.OneTimePreKeyPublicKey is null ? null : bundle.OneTimePreKeyId,
                    RecipientKemPreKeyId: bundle.KemPreKeyId,
                    RecipientKemPreKeyKind: bundle.KemPreKeyKind,
                    KemCiphertext: kem.Ciphertext,
                    SenderMlDsaIdentityPublicKey: hybrid ? input.SenderMlDsaIdentityPublicKey : null);

                return new PqxdhSecretResult(rootKey, header);
            }
            finally
            {
                Erase(ephemeralPrivateKey, dh1, dh2, dh3, dh4, sharedSecret);
            }
        }

        public byte[] CreateRecipientSecret(PqxdhRecipientSecretInput input)
        {
            ArgumentNullException.ThrowIfNull(input);
            ValidateRecipientInput(input);
            PqxdhMessageHeader header = input.Header;

            byte[]? dh1 = null, dh2 = null, dh3 = null, dh4 = null, sharedSecret = null;
            try
            {
                dh1 = _keyPairService.ComputeSharedSecret(input.SignedPreKeyPrivateKey, header.SenderX25519IdentityPublicKey);
                dh2 = _keyPairService.ComputeSharedSecret(input.RecipientX25519IdentityPrivateKey, header.SenderEphemeralPublicKey);
                dh3 = _keyPairService.ComputeSharedSecret(input.SignedPreKeyPrivateKey, header.SenderEphemeralPublicKey);
                if (input.OneTimePreKeyPrivateKey is not null)
                    dh4 = _keyPairService.ComputeSharedSecret(input.OneTimePreKeyPrivateKey, header.SenderEphemeralPublicKey);

                sharedSecret = _kemService.Decapsulate(input.KemPreKeyPrivateKey, header.KemCiphertext);

                return DeriveRootKey(dh1, dh2, dh3, dh4, sharedSecret);
            }
            finally
            {
                Erase(dh1, dh2, dh3, dh4, sharedSecret);
            }
        }

        public PqxdhSealedMessage Seal(PqxdhSenderSecretInput input, byte[] plaintext)
        {
            ArgumentNullException.ThrowIfNull(plaintext);
            PqxdhSecretResult secret = CreateSenderSecret(input);
            byte[]? messageKey = null;
            try
            {
                byte[] serializedHeader = _headerSerializer.Serialize(secret.Header);
                byte[] associatedData = secret.Header.Version == MlDsaHeaderVersion
                    ? BuildAssociatedDataV3(
                        input.SenderX25519IdentityPublicKey,
                        input.SenderEd25519IdentityPublicKey,
                        input.SenderMlDsaIdentityPublicKey!,
                        input.RecipientBundle.RecipientX25519IdentityPublicKey,
                        input.RecipientBundle.RecipientEd25519IdentityPublicKey,
                        input.RecipientBundle.RecipientMlDsaIdentityPublicKey!,
                        serializedHeader)
                    : BuildAssociatedData(
                        input.SenderX25519IdentityPublicKey,
                        input.SenderEd25519IdentityPublicKey,
                        input.RecipientBundle.RecipientX25519IdentityPublicKey,
                        input.RecipientBundle.RecipientEd25519IdentityPublicKey,
                        serializedHeader);

                messageKey = _hkdfService.DeriveKey(secret.RootKey, MessageKeyInfo, 32);
                byte[] ciphertext = _symmetricService.Encrypt(plaintext, messageKey, associatedData);
                return new PqxdhSealedMessage(secret.Header, serializedHeader, ciphertext);
            }
            finally
            {
                Erase(secret.RootKey, messageKey);
            }
        }

        public byte[] Open(PqxdhRecipientSecretInput input, byte[] serializedHeader, byte[] ciphertext)
        {
            ArgumentNullException.ThrowIfNull(input);
            ArgumentNullException.ThrowIfNull(serializedHeader);
            ArgumentNullException.ThrowIfNull(ciphertext);

            // The header object used to pick the keys must be exactly the one authenticated as associated data.
            if (!HeadersMatch(_headerSerializer.Deserialize(serializedHeader), input.Header))
                throw new ArgumentException("The header does not match its serialized form.", nameof(input));

            byte[]? rootKey = null, messageKey = null;
            try
            {
                rootKey = CreateRecipientSecret(input);
                messageKey = _hkdfService.DeriveKey(rootKey, MessageKeyInfo, 32);
                byte[] associatedData = input.Header.Version == MlDsaHeaderVersion
                    ? BuildAssociatedDataV3(
                        input.Header.SenderX25519IdentityPublicKey,
                        input.Header.SenderEd25519IdentityPublicKey,
                        input.Header.SenderMlDsaIdentityPublicKey!,
                        input.RecipientX25519IdentityPublicKey,
                        input.RecipientEd25519IdentityPublicKey,
                        input.RecipientMlDsaIdentityPublicKey!,
                        serializedHeader)
                    : BuildAssociatedData(
                        input.Header.SenderX25519IdentityPublicKey,
                        input.Header.SenderEd25519IdentityPublicKey,
                        input.RecipientX25519IdentityPublicKey,
                        input.RecipientEd25519IdentityPublicKey,
                        serializedHeader);

                return _symmetricService.Decrypt(ciphertext, messageKey, associatedData);
            }
            finally
            {
                Erase(rootKey, messageKey);
            }
        }

        /// <summary>
        /// Message signed by the owner of an ML-KEM prekey:
        /// "NOX-PQXDH-KEM-SIGNATURE-V1" ‖ kind (1 byte) ‖ keyId (int32 little-endian) ‖ public key.
        /// </summary>
        public static byte[] BuildKemPreKeySignatureMessage(KemPreKeyKind kind, int keyId, byte[] kemPublicKey)
        {
            ArgumentNullException.ThrowIfNull(kemPublicKey);
            if (kind is not (KemPreKeyKind.OneTime or KemPreKeyKind.LastResort))
                throw new ArgumentOutOfRangeException(nameof(kind));
            if (keyId < 0)
                throw new ArgumentOutOfRangeException(nameof(keyId));
            if (kemPublicKey.Length != MlKemService.PublicKeyLength)
                throw new ArgumentException($"ML-KEM public key must be {MlKemService.PublicKeyLength} bytes.", nameof(kemPublicKey));

            byte[] context = Encoding.UTF8.GetBytes(KemPreKeySignatureContext);
            byte[] message = new byte[context.Length + 1 + 4 + kemPublicKey.Length];
            context.CopyTo(message, 0);
            message[context.Length] = (byte)kind;
            BinaryPrimitives.WriteInt32LittleEndian(message.AsSpan(context.Length + 1, 4), keyId);
            kemPublicKey.CopyTo(message, context.Length + 5);
            return message;
        }

        public static byte[] BuildAssociatedData(
            byte[] senderX25519IdentityPublicKey,
            byte[] senderEd25519IdentityPublicKey,
            byte[] recipientX25519IdentityPublicKey,
            byte[] recipientEd25519IdentityPublicKey,
            byte[] serializedHeader)
        {
            byte[] context = Encoding.UTF8.GetBytes(AssociatedDataContext);
            return [.. context, .. senderX25519IdentityPublicKey, .. senderEd25519IdentityPublicKey,
                .. recipientX25519IdentityPublicKey, .. recipientEd25519IdentityPublicKey, .. serializedHeader];
        }

        /// <summary>Associated data of header version 3: the identities of both sides, ML-DSA keys included.</summary>
        public static byte[] BuildAssociatedDataV3(
            byte[] senderX25519IdentityPublicKey,
            byte[] senderEd25519IdentityPublicKey,
            byte[] senderMlDsaIdentityPublicKey,
            byte[] recipientX25519IdentityPublicKey,
            byte[] recipientEd25519IdentityPublicKey,
            byte[] recipientMlDsaIdentityPublicKey,
            byte[] serializedHeader)
        {
            byte[] context = Encoding.UTF8.GetBytes(AssociatedDataContextV3);
            return [.. context,
                .. senderX25519IdentityPublicKey, .. senderEd25519IdentityPublicKey, .. senderMlDsaIdentityPublicKey,
                .. recipientX25519IdentityPublicKey, .. recipientEd25519IdentityPublicKey, .. recipientMlDsaIdentityPublicKey,
                .. serializedHeader];
        }

        private byte[] DeriveRootKey(byte[] dh1, byte[] dh2, byte[] dh3, byte[]? dh4, byte[] sharedSecret)
        {
            byte[] inputKeyMaterial = dh4 is null
                ? [.. dh1, .. dh2, .. dh3, .. sharedSecret]
                : [.. dh1, .. dh2, .. dh3, .. dh4, .. sharedSecret];
            try
            {
                return _hkdfService.DeriveKey(inputKeyMaterial, dh4 is null ? HkdfInfoWithoutOpk : HkdfInfoWithOpk, RootKeyLength);
            }
            finally
            {
                CryptographicOperations.ZeroMemory(inputKeyMaterial);
            }
        }

        private static void Erase(params byte[]?[] secrets)
        {
            foreach (byte[]? secret in secrets)
                if (secret is not null)
                    CryptographicOperations.ZeroMemory(secret);
        }

        private static bool HeadersMatch(PqxdhMessageHeader a, PqxdhMessageHeader b) =>
            a.Version == b.Version &&
            a.MessageId == b.MessageId &&
            a.SenderUsername == b.SenderUsername &&
            a.SenderX25519IdentityPublicKey.AsSpan().SequenceEqual(b.SenderX25519IdentityPublicKey) &&
            a.SenderEd25519IdentityPublicKey.AsSpan().SequenceEqual(b.SenderEd25519IdentityPublicKey) &&
            a.SenderEphemeralPublicKey.AsSpan().SequenceEqual(b.SenderEphemeralPublicKey) &&
            a.RecipientSignedPreKeyId == b.RecipientSignedPreKeyId &&
            a.RecipientOneTimePreKeyId == b.RecipientOneTimePreKeyId &&
            a.RecipientKemPreKeyId == b.RecipientKemPreKeyId &&
            a.RecipientKemPreKeyKind == b.RecipientKemPreKeyKind &&
            a.KemCiphertext.AsSpan().SequenceEqual(b.KemCiphertext) &&
            (a.SenderMlDsaIdentityPublicKey ?? []).AsSpan().SequenceEqual(b.SenderMlDsaIdentityPublicKey ?? []) &&
            (a.SenderMlDsaIdentityPublicKey is null) == (b.SenderMlDsaIdentityPublicKey is null);

        private static void ValidateSenderInput(PqxdhSenderSecretInput input)
        {
            if (string.IsNullOrWhiteSpace(input.SenderUsername))
                throw new ArgumentException("Sender username is required.", nameof(input));
            RequireLength(input.SenderX25519IdentityPrivateKey, PrivateKeyLength, "Sender X25519 identity private key");
            RequireLength(input.SenderX25519IdentityPublicKey, PublicKeyLength, "Sender X25519 identity public key");
            RequireLength(input.SenderEd25519IdentityPublicKey, PublicKeyLength, "Sender Ed25519 identity public key");

            PqxdhPreKeyBundle bundle = input.RecipientBundle ?? throw new ArgumentException("Recipient bundle is required.", nameof(input));
            if (string.IsNullOrWhiteSpace(bundle.RecipientUsername))
                throw new ArgumentException("Recipient username is required.", nameof(input));
            RequireLength(bundle.RecipientX25519IdentityPublicKey, PublicKeyLength, "Recipient X25519 identity public key");
            RequireLength(bundle.RecipientEd25519IdentityPublicKey, PublicKeyLength, "Recipient Ed25519 identity public key");
            if (bundle.SignedPreKeyId < 0)
                throw new ArgumentException("Signed prekey id must be non-negative.", nameof(input));
            RequireLength(bundle.SignedPreKeyPublicKey, PublicKeyLength, "Signed prekey public key");
            RequireLength(bundle.SignedPreKeySignature, SignatureLength, "Signed prekey signature");
            if ((bundle.OneTimePreKeyId is null) != (bundle.OneTimePreKeyPublicKey is null))
                throw new ArgumentException("One-time prekey id and public key must be given together.", nameof(input));
            if (bundle.OneTimePreKeyId < 0)
                throw new ArgumentException("One-time prekey id must be non-negative.", nameof(input));
            if (bundle.OneTimePreKeyPublicKey is not null)
                RequireLength(bundle.OneTimePreKeyPublicKey, PublicKeyLength, "One-time prekey public key");
            if (bundle.KemPreKeyId < 0)
                throw new ArgumentException("ML-KEM prekey id must be non-negative.", nameof(input));
            if (bundle.KemPreKeyKind is not (KemPreKeyKind.OneTime or KemPreKeyKind.LastResort))
                throw new ArgumentException("Unknown ML-KEM prekey kind.", nameof(input));
            RequireLength(bundle.KemPreKeyPublicKey, MlKemService.PublicKeyLength, "ML-KEM prekey public key");
            RequireLength(bundle.KemPreKeySignature, SignatureLength, "ML-KEM prekey signature");

            if (bundle.RecipientMlDsaIdentityPublicKey is not null)
            {
                RequireLength(bundle.RecipientMlDsaIdentityPublicKey, MlDsaService.PublicKeyLength, "Recipient ML-DSA identity public key");
                RequireLength(bundle.SignedPreKeyMlDsaSignature, MlDsaService.SignatureLength, "Signed prekey ML-DSA signature");
                RequireLength(bundle.KemPreKeyMlDsaSignature, MlDsaService.SignatureLength, "ML-KEM prekey ML-DSA signature");
                RequireLength(input.SenderMlDsaIdentityPublicKey, MlDsaService.PublicKeyLength, "Sender ML-DSA identity public key");
            }
        }

        private static void ValidateRecipientInput(PqxdhRecipientSecretInput input)
        {
            if (string.IsNullOrWhiteSpace(input.RecipientUsername))
                throw new ArgumentException("Recipient username is required.", nameof(input));
            RequireLength(input.RecipientX25519IdentityPrivateKey, PrivateKeyLength, "Recipient X25519 identity private key");
            RequireLength(input.RecipientX25519IdentityPublicKey, PublicKeyLength, "Recipient X25519 identity public key");
            RequireLength(input.RecipientEd25519IdentityPublicKey, PublicKeyLength, "Recipient Ed25519 identity public key");
            RequireLength(input.SignedPreKeyPrivateKey, PrivateKeyLength, "Signed prekey private key");
            if (input.OneTimePreKeyPrivateKey is not null)
                RequireLength(input.OneTimePreKeyPrivateKey, PrivateKeyLength, "One-time prekey private key");
            if (input.KemPreKeyPrivateKey is null ||
                input.KemPreKeyPrivateKey.Length is not (MlKemService.SeedLength or MlKemService.PrivateKeyEncodingLength))
                throw new ArgumentException("ML-KEM prekey private key has an invalid length.", nameof(input));

            PqxdhMessageHeader header = input.Header ?? throw new ArgumentException("Header is required.", nameof(input));
            ValidateHeader(header);

            if (header.RecipientSignedPreKeyId != input.SignedPreKeyId)
                throw new ArgumentException("Signed prekey id does not match the message header.", nameof(input));
            if (header.RecipientOneTimePreKeyId != input.OneTimePreKeyId)
                throw new ArgumentException("One-time prekey id does not match the message header.", nameof(input));
            if ((header.RecipientOneTimePreKeyId is null) != (input.OneTimePreKeyPrivateKey is null))
                throw new ArgumentException("Header and one-time prekey private key disagree.", nameof(input));
            if (header.RecipientKemPreKeyId != input.KemPreKeyId || header.RecipientKemPreKeyKind != input.KemPreKeyKind)
                throw new ArgumentException("ML-KEM prekey does not match the message header.", nameof(input));
            if (header.Version == MlDsaHeaderVersion)
                RequireLength(input.RecipientMlDsaIdentityPublicKey, MlDsaService.PublicKeyLength, "Recipient ML-DSA identity public key");
        }

        public static void ValidateHeader(PqxdhMessageHeader header)
        {
            if (!IsSupportedVersion(header.Version))
                throw new ArgumentException("Unsupported PQXDH header version.", nameof(header));
            if (header.Version == MlDsaHeaderVersion)
                RequireLength(header.SenderMlDsaIdentityPublicKey, MlDsaService.PublicKeyLength, "Sender ML-DSA identity public key");
            else if (header.SenderMlDsaIdentityPublicKey is not null)
                throw new ArgumentException("A version 2 header has no ML-DSA key.", nameof(header));
            if (header.MessageId == Guid.Empty)
                throw new ArgumentException("Message id is required.", nameof(header));
            if (string.IsNullOrWhiteSpace(header.SenderUsername))
                throw new ArgumentException("Sender username is required.", nameof(header));
            RequireLength(header.SenderX25519IdentityPublicKey, PublicKeyLength, "Sender X25519 identity public key");
            RequireLength(header.SenderEd25519IdentityPublicKey, PublicKeyLength, "Sender Ed25519 identity public key");
            RequireLength(header.SenderEphemeralPublicKey, PublicKeyLength, "Sender ephemeral public key");
            if (header.RecipientSignedPreKeyId < 0 || header.RecipientOneTimePreKeyId < 0 || header.RecipientKemPreKeyId < 0)
                throw new ArgumentException("Prekey ids must be non-negative.", nameof(header));
            if (header.RecipientKemPreKeyKind is not (KemPreKeyKind.OneTime or KemPreKeyKind.LastResort))
                throw new ArgumentException("Unknown ML-KEM prekey kind.", nameof(header));
            RequireLength(header.KemCiphertext, MlKemService.CiphertextLength, "ML-KEM ciphertext");
        }

        private static void RequireLength(byte[]? value, int length, string name)
        {
            if (value is null || value.Length != length)
                throw new ArgumentException($"{name} must be {length} bytes.");
        }
    }
}
