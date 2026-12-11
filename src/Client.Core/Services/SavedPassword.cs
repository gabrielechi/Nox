using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using CryptoEngine.Services;

namespace Client.Core.Services
{
    /// <summary>
    /// Keeps the password of one account in the protected storage of the system, so the sign-in screen can be
    /// filled in at startup. Optional and off by default: the password opens the vault and the chat archive.
    /// Windows: Windows Hello with a TPM only. macOS: the Keychain.
    /// </summary>
    public interface ISavedPasswordStore
    {
        /// <summary>True when this computer can keep the password (on Windows: Windows Hello backed by a TPM 2.0).</summary>
        Task<bool> IsAvailableAsync();

        /// <summary>Saves the password. False when the user cancelled or the system refused.</summary>
        Task<bool> SaveAsync(string serverUrl, string username, string password);

        /// <summary>The saved password, or null when there is none, the user cancelled or it can no longer be read.</summary>
        Task<string?> LoadAsync(string serverUrl, string username);

        /// <summary>Removes the saved password, if any.</summary>
        Task DeleteAsync(string serverUrl, string username);
    }

    /// <summary>
    /// The password saved with Windows Hello, in <c>&lt;LocalApplicationData&gt;/NOX/saved-password.json</c>.
    /// Windows Hello signs a random challenge with a key that never leaves the TPM; the RSA PKCS#1 v1.5 signature is
    /// deterministic, so signing the same challenge again gives the same key:
    /// key = HKDF-SHA256(signature, "NOX-SAVED-PASSWORD-V1"), password = AES-256-GCM(key, nonce, password,
    /// AD = "NOX-SAVED-PASSWORD-V1" ‖ server ‖ username). The file alone cannot be decrypted.
    /// </summary>
    public sealed class SavedPasswordFile
    {
        public const string KeyInfo = "NOX-SAVED-PASSWORD-V1";
        public const string FileName = "saved-password.json";
        private const int NonceLength = 12;
        private const int TagLength = 16;

        public int Version { get; set; } = 1;
        public string ServerUrl { get; set; } = string.Empty;
        public string Username { get; set; } = string.Empty;
        public byte[] Challenge { get; set; } = [];
        public byte[] Nonce { get; set; } = [];
        public byte[] Ciphertext { get; set; } = [];

        public static string DefaultPath(string? baseDirectory = null) =>
            Path.Combine(
                baseDirectory ?? Environment.GetFolderPath(
                    Environment.SpecialFolder.LocalApplicationData, Environment.SpecialFolderOption.Create),
                "NOX", FileName);

        /// <summary>A new random challenge for the Windows Hello key to sign.</summary>
        public static byte[] NewChallenge() => RandomNumberGenerator.GetBytes(32);

        public bool IsFor(string serverUrl, string username) =>
            string.Equals(ServerUrl, serverUrl, StringComparison.OrdinalIgnoreCase) &&
            string.Equals(Username, username.Trim(), StringComparison.OrdinalIgnoreCase);

        public static SavedPasswordFile Seal(string serverUrl, string username, string password, byte[] challenge, byte[] signature)
        {
            var file = new SavedPasswordFile
            {
                ServerUrl = serverUrl,
                Username = username.Trim(),
                Challenge = challenge.ToArray(),
                Nonce = RandomNumberGenerator.GetBytes(NonceLength)
            };
            byte[] key = DeriveKey(signature);
            byte[] plaintext = Encoding.UTF8.GetBytes(password);
            try
            {
                byte[] ciphertext = new byte[plaintext.Length];
                byte[] tag = new byte[TagLength];
                using (var aes = new AesGcm(key, TagLength))
                    aes.Encrypt(file.Nonce, plaintext, ciphertext, tag, file.AssociatedData());
                file.Ciphertext = [.. ciphertext, .. tag];
                return file;
            }
            finally
            {
                CryptographicOperations.ZeroMemory(key);
                CryptographicOperations.ZeroMemory(plaintext);
            }
        }

        /// <summary>Decrypts the password. Throws <see cref="CryptographicException"/> with another signature or a modified file.</summary>
        public string Open(byte[] signature)
        {
            if (Version != 1 || Nonce.Length != NonceLength || Ciphertext.Length < TagLength)
                throw new CryptographicException("Unsupported saved password.");
            byte[] key = DeriveKey(signature);
            byte[] plaintext = new byte[Ciphertext.Length - TagLength];
            try
            {
                using (var aes = new AesGcm(key, TagLength))
                    aes.Decrypt(Nonce, Ciphertext.AsSpan(0, plaintext.Length), Ciphertext.AsSpan(plaintext.Length), plaintext, AssociatedData());
                return Encoding.UTF8.GetString(plaintext);
            }
            finally
            {
                CryptographicOperations.ZeroMemory(key);
                CryptographicOperations.ZeroMemory(plaintext);
            }
        }

        public static SavedPasswordFile? Load(string path)
        {
            try
            {
                return File.Exists(path) ? JsonSerializer.Deserialize<SavedPasswordFile>(File.ReadAllText(path)) : null;
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or JsonException)
            {
                return null;
            }
        }

        public void Save(string path)
        {
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            string temporary = path + ".tmp";
            File.WriteAllText(temporary, JsonSerializer.Serialize(this));
            File.Move(temporary, path, overwrite: true);
        }

        private static byte[] DeriveKey(byte[] signature)
        {
            if (signature.Length < 32)
                throw new CryptographicException("The Windows Hello signature is too short.");
            return new HkdfService().DeriveKey(signature, KeyInfo, 32);
        }

        private byte[] AssociatedData() =>
            Encoding.UTF8.GetBytes($"{KeyInfo}\n{ServerUrl.ToLowerInvariant()}\n{Username.ToLowerInvariant()}");
    }
}
