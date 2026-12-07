using System.Runtime.InteropServices;
using System.Text;
using Client.Core.Services;

namespace Client.MacOS.Services;

/// <summary>
/// Saved password in the user's login Keychain (generic password, service "NOX", account
/// "&lt;username&gt; @ &lt;server&gt;"). The item's access list trusts NOX only: another app that asks for it makes macOS
/// ask the user. NOX is signed ad hoc, so after an update macOS asks once more whether NOX may read it.
/// </summary>
internal sealed class KeychainPasswordStore : ISavedPasswordStore
{
    private const string Security = "/System/Library/Frameworks/Security.framework/Security";
    private const string CoreFoundation = "/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation";
    private const int ErrSecSuccess = 0;
    private const int ErrSecItemNotFound = -25300;
    private static readonly byte[] Service = Encoding.UTF8.GetBytes("NOX");

    public Task<bool> IsAvailableAsync() => Task.FromResult(OperatingSystem.IsMacOS());

    public Task<bool> SaveAsync(string serverUrl, string username, string password) => Task.Run(() =>
    {
        if (!OperatingSystem.IsMacOS()) return false;
        byte[] account = Account(serverUrl, username);
        byte[] secret = Encoding.UTF8.GetBytes(password);
        try
        {
            int status = SecKeychainFindGenericPassword(IntPtr.Zero, (uint)Service.Length, Service, (uint)account.Length, account,
                IntPtr.Zero, IntPtr.Zero, out IntPtr item);
            if (status == ErrSecSuccess)
            {
                try { return SecKeychainItemModifyAttributesAndData(item, IntPtr.Zero, (uint)secret.Length, secret) == ErrSecSuccess; }
                finally { CFRelease(item); }
            }
            if (status != ErrSecItemNotFound) return false;
            return SecKeychainAddGenericPassword(IntPtr.Zero, (uint)Service.Length, Service, (uint)account.Length, account,
                (uint)secret.Length, secret, IntPtr.Zero) == ErrSecSuccess;
        }
        catch (Exception ex) when (ex is DllNotFoundException or EntryPointNotFoundException)
        {
            return false;
        }
        finally
        {
            Array.Clear(secret);
        }
    });

    public Task<string?> LoadAsync(string serverUrl, string username) => Task.Run<string?>(() =>
    {
        if (!OperatingSystem.IsMacOS()) return null;
        byte[] account = Account(serverUrl, username);
        try
        {
            if (SecKeychainFindPasswordData(IntPtr.Zero, (uint)Service.Length, Service, (uint)account.Length, account,
                    out uint length, out IntPtr data, out IntPtr item) != ErrSecSuccess)
                return null;
            try
            {
                byte[] secret = new byte[length];
                Marshal.Copy(data, secret, 0, (int)length);
                try { return Encoding.UTF8.GetString(secret); }
                finally { Array.Clear(secret); }
            }
            finally
            {
                SecKeychainItemFreeContent(IntPtr.Zero, data);
                CFRelease(item);
            }
        }
        catch (Exception ex) when (ex is DllNotFoundException or EntryPointNotFoundException)
        {
            return null;
        }
    });

    public Task DeleteAsync(string serverUrl, string username) => Task.Run(() =>
    {
        if (!OperatingSystem.IsMacOS()) return;
        byte[] account = Account(serverUrl, username);
        try
        {
            if (SecKeychainFindGenericPassword(IntPtr.Zero, (uint)Service.Length, Service, (uint)account.Length, account,
                    IntPtr.Zero, IntPtr.Zero, out IntPtr item) != ErrSecSuccess)
                return;
            try { SecKeychainItemDelete(item); }
            finally { CFRelease(item); }
        }
        catch (Exception ex) when (ex is DllNotFoundException or EntryPointNotFoundException) { }
    });

    private static byte[] Account(string serverUrl, string username) =>
        Encoding.UTF8.GetBytes($"{username.Trim().ToLowerInvariant()} @ {serverUrl.ToLowerInvariant()}");

    // The SecKeychain functions work with the login Keychain of a non-sandboxed app signed ad hoc, which the
    // SecItem data-protection Keychain does not allow without a developer certificate.
    [DllImport(Security)]
    private static extern int SecKeychainAddGenericPassword(IntPtr keychain, uint serviceNameLength, byte[] serviceName,
        uint accountNameLength, byte[] accountName, uint passwordLength, byte[] passwordData, IntPtr itemRef);

    [DllImport(Security)]
    private static extern int SecKeychainFindGenericPassword(IntPtr keychainOrArray, uint serviceNameLength, byte[] serviceName,
        uint accountNameLength, byte[] accountName, IntPtr passwordLength, IntPtr passwordData, out IntPtr itemRef);

    [DllImport(Security, EntryPoint = "SecKeychainFindGenericPassword")]
    private static extern int SecKeychainFindPasswordData(IntPtr keychainOrArray, uint serviceNameLength, byte[] serviceName,
        uint accountNameLength, byte[] accountName, out uint passwordLength, out IntPtr passwordData, out IntPtr itemRef);

    [DllImport(Security)]
    private static extern int SecKeychainItemModifyAttributesAndData(IntPtr itemRef, IntPtr attributeList, uint length, byte[] data);

    [DllImport(Security)]
    private static extern int SecKeychainItemFreeContent(IntPtr attributeList, IntPtr data);

    [DllImport(Security)]
    private static extern int SecKeychainItemDelete(IntPtr itemRef);

    [DllImport(CoreFoundation)]
    private static extern void CFRelease(IntPtr value);
}
