using Client.Core.Models;
using Client.Core.Services;
using CryptoEngine.Interfaces;
using CryptoEngine.Models;
using CryptoEngine.Services;
using Shared.DTO.Transfers;
using Shared.DTO.X3DH;
using System.Security.Cryptography;

namespace Client.Core.Chat
{
    /// <summary>
    /// Attachments of the chat: encrypted file transfers (PQXDH or X3DH, ZKTF chunks, 24 h on the server), marked as
    /// chat attachments so they are not listed in the inbox read by NOX 3.x clients.
    /// </summary>
    public sealed class ChatTransferService
    {
        private readonly ApiClient _apiClient;
        private readonly IFileKeyDerivationService _fileKeys;
        private readonly IFileMetadataProtector _metadataProtector;
        private readonly IFileContentEncryptionService _contentEncryption;

        public ChatTransferService(ApiClient apiClient)
        {
            _apiClient = apiClient;
            _fileKeys = new FileKeyDerivationService(new HkdfService());
            _metadataProtector = new FileMetadataProtector(new AesGcmSymmetricService());
            _contentEncryption = new FileContentEncryptionService(new AesGcmSymmetricService());
        }

        /// <summary>Bytes counted while sending: the files read to encrypt them, then the encrypted files uploaded.</summary>
        public static long TotalUploadBytes(IReadOnlyList<string> paths) =>
            paths.Sum(path => new FileInfo(path).Length + TransferProgress.CiphertextLength(new FileInfo(path).Length));

        public async Task<CreateTransferResponse> UploadAsync(
            PreKeyBundleResponse bundle,
            string senderUsername,
            UserKeyPayload vault,
            IReadOnlyList<string> paths,
            TransferProgress progress,
            CancellationToken cancellationToken = default)
        {
            TransferSenderSecret secret = TransferKeyExchange.CreateSenderSecret(bundle, senderUsername, vault);

            var encrypted = new List<(int Index, byte[] Header, string Path, long Length)>();
            try
            {
                for (int index = 0; index < paths.Count; index++)
                {
                    var file = new FileInfo(paths[index]);
                    FileDerivedKeys keys = _fileKeys.DeriveFileKeys(secret.RootKey, secret.ContextId, index);
                    byte[] metadata = _metadataProtector.Protect(new FileMetadata
                    {
                        OriginalFileName = file.Name,
                        PlaintextLength = file.Length,
                        ContentType = null,
                        LastModifiedUtc = file.LastWriteTimeUtc
                    }, keys.MetadataKey);

                    string temporary = Path.GetTempFileName();
                    encrypted.Add((index, metadata, temporary, 0));
                    await using (FileStream plaintext = file.OpenRead())
                    await using (var ciphertext = new FileStream(temporary, FileMode.Create, FileAccess.Write, FileShare.None, 64 * 1024, useAsync: true))
                    {
                        var counted = new ProgressReadStream(plaintext, progress);
                        await Task.Run(() => _contentEncryption.EncryptAsync(counted, ciphertext, keys.FileKey, cancellationToken), cancellationToken);
                    }
                    encrypted[^1] = (index, metadata, temporary, new FileInfo(temporary).Length);
                }

                CreateTransferResponse created = await _apiClient.CreateTransferAsync(new CreateTransferRequest
                {
                    RecipientUsername = bundle.Username,
                    X3dhHeader = secret.SerializedHeader,
                    IsChatAttachment = true,
                    Files = encrypted.Select(file => new CreateTransferFileRequest
                    {
                        FileIndex = file.Index,
                        FileHeader = file.Header,
                        CiphertextLength = file.Length
                    }).ToList()
                }, cancellationToken);

                foreach (var file in encrypted)
                {
                    CreateTransferFileResponse serverFile = created.Files.Single(item => item.FileIndex == file.Index);
                    await using var stream = new FileStream(file.Path, FileMode.Open, FileAccess.Read, FileShare.Read, 64 * 1024, useAsync: true);
                    await _apiClient.UploadTransferFileContentAsync(created.TransferId, serverFile.FileId,
                        new ProgressReadStream(stream, progress), file.Length, cancellationToken);
                }

                return created;
            }
            finally
            {
                CryptographicOperations.ZeroMemory(secret.RootKey);
                foreach (var file in encrypted)
                    try { File.Delete(file.Path); } catch (IOException) { }
            }
        }

        /// <summary>
        /// Downloads and decrypts every file of an attachment into <paramref name="outputDirectory"/>. The one-time
        /// prekeys used by the sender (X25519 and ML-KEM) are removed from the vault (the caller saves it). Returns the saved files.
        /// </summary>
        public async Task<IReadOnlyList<string>> DownloadAsync(
            Guid transferId,
            string username,
            VaultSession vaultSession,
            string outputDirectory,
            TransferProgress? progress,
            CancellationToken cancellationToken = default)
        {
            string staging = Path.Combine(outputDirectory, $".nox-download-{Guid.NewGuid():N}");
            var staged = new List<(string Staged, string Output)>();
            var saved = new List<string>();
            var reserved = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            var download = new FileDownloadService(_contentEncryption);
            try
            {
                await DownloadCoreAsync(transferId, username, vaultSession, progress,
                    async (source, metadata, fileKey, token) =>
                    {
                        Directory.CreateDirectory(staging);
                        string output = AvailablePath(Path.Combine(outputDirectory, Path.GetFileName(metadata.OriginalFileName)), reserved);
                        reserved.Add(output);
                        string stagedPath = Path.Combine(staging, $"{staged.Count}.plaintext");
                        await download.DecryptToStagingFileAsync(source, stagedPath, fileKey, metadata.PlaintextLength, token);
                        staged.Add((stagedPath, output));
                    },
                    () =>
                    {
                        foreach ((string stagedPath, string output) in staged)
                        {
                            File.Move(stagedPath, output);
                            saved.Add(output);
                        }
                    },
                    cancellationToken);
            }
            finally
            {
                if (Directory.Exists(staging))
                    Directory.Delete(staging, recursive: true);
            }
            return saved;
        }

        /// <summary>
        /// Downloads a photo or video message into NOX's media folder, still encrypted: every file is checked while it
        /// arrives, but its clear text never reaches the disk. <paramref name="stored"/> records the files (and their
        /// keys) before the server is told to delete them.
        /// </summary>
        public async Task DownloadMediaAsync(
            Guid transferId,
            string username,
            VaultSession vaultSession,
            ChatMediaStore media,
            string conversation,
            TransferProgress progress,
            Action<List<ChatMediaFile>> stored,
            CancellationToken cancellationToken = default)
        {
            var files = new List<ChatMediaFile>();
            bool recorded = false;
            try
            {
                await DownloadCoreAsync(transferId, username, vaultSession, progress,
                    async (source, metadata, fileKey, token) =>
                        files.Add(await media.AddAsync(conversation, source, fileKey, metadata, token)),
                    () =>
                    {
                        stored(files);
                        recorded = true;
                    },
                    cancellationToken);
            }
            finally
            {
                if (!recorded)
                    media.Delete(files);
            }
        }

        /// <summary>
        /// Receives the files of a transfer one after the other with <paramref name="receive"/> (encrypted content,
        /// metadata, file key), then <paramref name="complete"/> keeps them and the server is told to delete its copy.
        /// </summary>
        private async Task DownloadCoreAsync(
            Guid transferId,
            string username,
            VaultSession vaultSession,
            TransferProgress? progress,
            Func<Stream, FileMetadata, byte[], CancellationToken, Task> receive,
            Action complete,
            CancellationToken cancellationToken)
        {
            UserKeyPayload vault = vaultSession.Vault;
            TransferDetailResponse detail = await _apiClient.GetTransferDetailAsync(transferId, cancellationToken);
            progress?.Add(0);
            var downloadProgress = progress ?? new TransferProgress(detail.Files.Sum(file => file.CiphertextLength));

            TransferRecipientSecret secret = TransferKeyExchange.CreateRecipientSecret(detail.X3dhHeader, username, vault);
            try
            {
                foreach (TransferFileResponse file in detail.Files.OrderBy(file => file.FileIndex))
                {
                    FileDerivedKeys keys = _fileKeys.DeriveFileKeys(secret.RootKey, secret.ContextId, file.FileIndex);
                    FileMetadata metadata = _metadataProtector.Unprotect(file.FileHeader, keys.MetadataKey);
                    await _apiClient.ProcessTransferFileContentAsync(transferId, file.FileId,
                        (source, token) => Task.Run(() => receive(new ProgressReadStream(source, downloadProgress), metadata, keys.FileKey, token), token),
                        cancellationToken);
                }

                complete();
            }
            catch (AuthenticationTagMismatchException)
            {
                try { await _apiClient.ReportTransferTamperedAsync(transferId, cancellationToken); } catch (Exception) { }
                TransferKeyExchange.ConsumeOneTimeKeys(vault, secret, vaultSession);
                throw;
            }
            finally
            {
                CryptographicOperations.ZeroMemory(secret.RootKey);
            }

            await _apiClient.MarkTransferDownloadedAsync(transferId, cancellationToken);
            TransferKeyExchange.ConsumeOneTimeKeys(vault, secret, vaultSession);
        }

        public static string AvailablePath(string path, ISet<string>? reserved = null)
        {
            if (!File.Exists(path) && reserved?.Contains(path) != true)
                return path;
            string directory = Path.GetDirectoryName(path) ?? string.Empty;
            string name = Path.GetFileNameWithoutExtension(path);
            string extension = Path.GetExtension(path);
            for (int counter = 1; ; counter++)
            {
                string candidate = Path.Combine(directory, $"{name} ({counter}){extension}");
                if (!File.Exists(candidate) && reserved?.Contains(candidate) != true)
                    return candidate;
            }
        }
    }
}
