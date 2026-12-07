using System.IO;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using Client.Core.Services;
using Windows.Security.Credentials;
using Windows.Security.Cryptography;

namespace Client.Windows.Services;

/// <summary>
/// Saved password protected by Windows Hello. Allowed only when Windows Hello is set up and its key lives in a
/// TPM 2.0: without a TPM (keys kept in software) NOX does not save the password at all. Every use asks for the
/// Windows Hello PIN, fingerprint or face. The format of the file is in <see cref="SavedPasswordFile"/>.
/// </summary>
internal sealed class WindowsHelloPasswordStore : ISavedPasswordStore
{
    private const string CredentialName = "NOX saved password";
    private readonly string _path;

    public WindowsHelloPasswordStore(string? baseDirectory = null)
    {
        _path = SavedPasswordFile.DefaultPath(baseDirectory);
    }

    public async Task<bool> IsAvailableAsync()
    {
        try
        {
            return HasTpm20() && await KeyCredentialManager.IsSupportedAsync();
        }
        catch (Exception ex) when (ex is COMException or UnauthorizedAccessException or TypeLoadException or PlatformNotSupportedException)
        {
            return false;
        }
    }

    public async Task<bool> SaveAsync(string serverUrl, string username, string password)
    {
        if (!await IsAvailableAsync()) return false;
        try
        {
            KeyCredentialRetrievalResult created;
            using (HelloPrompt.BringToFront())
                created = await KeyCredentialManager.RequestCreateAsync(CredentialName, KeyCredentialCreationOption.ReplaceExisting);
            if (created.Status != KeyCredentialStatus.Success) return false;

            // A key that cannot be attested is kept in software, not in the TPM: refused.
            KeyCredentialAttestationResult attestation = await created.Credential.GetAttestationAsync();
            if (attestation.Status == KeyCredentialAttestationStatus.NotSupported)
            {
                await DeleteCredentialAsync();
                return false;
            }

            byte[] challenge = SavedPasswordFile.NewChallenge();
            byte[]? signature = await SignAsync(created.Credential, challenge);
            if (signature is null) return false;
            try
            {
                SavedPasswordFile.Seal(serverUrl, username, password, challenge, signature).Save(_path);
                return true;
            }
            finally
            {
                CryptographicOperations.ZeroMemory(signature);
            }
        }
        catch (Exception ex) when (ex is COMException or IOException or UnauthorizedAccessException or CryptographicException)
        {
            return false;
        }
    }

    public async Task<string?> LoadAsync(string serverUrl, string username)
    {
        SavedPasswordFile? file = SavedPasswordFile.Load(_path);
        if (file is null || !file.IsFor(serverUrl, username)) return null;
        try
        {
            KeyCredentialRetrievalResult opened = await KeyCredentialManager.OpenAsync(CredentialName);
            if (opened.Status == KeyCredentialStatus.NotFound)
            {
                // Windows Hello was reset: the password can no longer be decrypted.
                TryDeleteFile();
                return null;
            }
            if (opened.Status != KeyCredentialStatus.Success) return null;

            byte[]? signature = await SignAsync(opened.Credential, file.Challenge);
            if (signature is null) return null;
            try
            {
                return file.Open(signature);
            }
            catch (CryptographicException)
            {
                TryDeleteFile();
                return null;
            }
            finally
            {
                CryptographicOperations.ZeroMemory(signature);
            }
        }
        catch (Exception ex) when (ex is COMException or UnauthorizedAccessException)
        {
            return null;
        }
    }

    public async Task DeleteAsync(string serverUrl, string username)
    {
        TryDeleteFile();
        await DeleteCredentialAsync();
    }

    private static async Task<byte[]?> SignAsync(KeyCredential credential, byte[] challenge)
    {
        KeyCredentialOperationResult signed;
        using (HelloPrompt.BringToFront())
            signed = await credential.RequestSignAsync(CryptographicBuffer.CreateFromByteArray(challenge));
        if (signed.Status != KeyCredentialStatus.Success) return null;
        CryptographicBuffer.CopyToByteArray(signed.Result, out byte[] signature);
        return signature;
    }

    private static async Task DeleteCredentialAsync()
    {
        try { await KeyCredentialManager.DeleteAsync(CredentialName); }
        catch (Exception ex) when (ex is COMException or UnauthorizedAccessException or FileNotFoundException) { }
    }

    private void TryDeleteFile()
    {
        try { File.Delete(_path); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
    }

    // ------------------------------------------------------------------ TPM

    [StructLayout(LayoutKind.Sequential)]
    private struct TpmDeviceInfo
    {
        public uint StructVersion;
        public uint TpmVersion;
        public uint TpmInterfaceType;
        public uint TpmImpRevision;
    }

    [DllImport("tbs.dll")]
    private static extern uint Tbsi_GetDeviceInfo(uint size, out TpmDeviceInfo info);

    private const uint TpmVersion20 = 2;

    /// <summary>True when the computer has a working TPM 2.0 (TPM Base Services, no administrator rights needed).</summary>
    private static bool HasTpm20()
    {
        try
        {
            return Tbsi_GetDeviceInfo((uint)Marshal.SizeOf<TpmDeviceInfo>(), out TpmDeviceInfo info) == 0 && info.TpmVersion == TpmVersion20;
        }
        catch (Exception ex) when (ex is DllNotFoundException or EntryPointNotFoundException)
        {
            return false;
        }
    }

    // ------------------------------------------------------------------ Windows Hello window

    /// <summary>
    /// The Windows Hello window opened by a desktop app can appear behind it: while a request is pending, it is
    /// brought to the front as soon as it exists.
    /// </summary>
    private sealed class HelloPrompt : IDisposable
    {
        private readonly CancellationTokenSource _done = new();

        private HelloPrompt()
        {
            CancellationToken token = _done.Token;
            _ = Task.Run(async () =>
            {
                for (int attempt = 0; attempt < 50 && !token.IsCancellationRequested; attempt++)
                {
                    IntPtr window = FindWindow("Credential Dialog Xaml Host", null);
                    if (window != IntPtr.Zero)
                    {
                        SetForegroundWindow(window);
                        return;
                    }
                    try { await Task.Delay(100, token); } catch (TaskCanceledException) { return; }
                }
            });
        }

        public static HelloPrompt BringToFront() => new();

        public void Dispose()
        {
            _done.Cancel();
            _done.Dispose();
        }

        [DllImport("user32.dll", CharSet = CharSet.Unicode)]
        private static extern IntPtr FindWindow(string className, string? windowName);

        [DllImport("user32.dll")]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool SetForegroundWindow(IntPtr window);
    }
}
