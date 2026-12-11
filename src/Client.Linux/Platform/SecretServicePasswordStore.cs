using System.Runtime.InteropServices;
using System.Text;
using Client.Core.Services;

namespace Client.Linux.Platform;

/// <summary>
/// Saved password in the keyring of the desktop (the freedesktop Secret Service: GNOME Keyring, KWallet, KeePassXC…),
/// through libsecret. The item has the schema <c>com.gabrielechi.nox.SavedPassword</c> with the attributes
/// <c>server</c> and <c>username</c>, and goes into the default collection: the keyring encrypts it on disk and opens
/// it with the user's session (or asks for its password). libsecret talks to the service with an encrypted session,
/// so the password does not cross D-Bus in clear.
/// When libsecret is not installed or no Secret Service runs (minimal window managers, servers), the option is not
/// offered: NOX never keeps the password in a plain file.
/// </summary>
internal sealed class SecretServicePasswordStore : ISavedPasswordStore
{
    private const string SchemaName = "com.gabrielechi.nox.SavedPassword";

    public Task<bool> IsAvailableAsync() => Task.Run(() =>
    {
        if (!Native.TryLoad()) return false;
        // Opening a session fails at once when nobody owns org.freedesktop.secrets and nothing can be started.
        IntPtr error = IntPtr.Zero;
        IntPtr service = Native.secret_service_get_sync(Native.SecretServiceOpenSession, IntPtr.Zero, ref error);
        if (service == IntPtr.Zero)
        {
            Native.FreeError(error);
            return false;
        }
        Native.g_object_unref(service);
        return true;
    });

    public Task<bool> SaveAsync(string serverUrl, string username, string password) => Task.Run(() =>
    {
        if (!Native.TryLoad()) return false;
        byte[] secret = Utf8(password);
        IntPtr attributes = Attributes(serverUrl, username);
        try
        {
            IntPtr error = IntPtr.Zero;
            bool saved = Native.secret_password_storev_sync(Native.Schema, attributes, null, Label(serverUrl, username), secret,
                IntPtr.Zero, ref error);
            Native.FreeError(error);
            return saved;
        }
        finally
        {
            Native.g_hash_table_unref(attributes);
            Array.Clear(secret);
        }
    });

    public Task<string?> LoadAsync(string serverUrl, string username) => Task.Run<string?>(() =>
    {
        if (!Native.TryLoad()) return null;
        IntPtr attributes = Attributes(serverUrl, username);
        try
        {
            IntPtr error = IntPtr.Zero;
            IntPtr secret = Native.secret_password_lookupv_sync(Native.Schema, attributes, IntPtr.Zero, ref error);
            Native.FreeError(error);
            if (secret == IntPtr.Zero) return null;
            try { return Marshal.PtrToStringUTF8(secret); }
            finally { Native.secret_password_free(secret); } // clears the memory before freeing it
        }
        finally
        {
            Native.g_hash_table_unref(attributes);
        }
    });

    public Task DeleteAsync(string serverUrl, string username) => Task.Run(() =>
    {
        if (!Native.TryLoad()) return;
        IntPtr attributes = Attributes(serverUrl, username);
        try
        {
            IntPtr error = IntPtr.Zero;
            Native.secret_password_clearv_sync(Native.Schema, attributes, IntPtr.Zero, ref error);
            Native.FreeError(error);
        }
        finally
        {
            Native.g_hash_table_unref(attributes);
        }
    });

    /// <summary>Name shown by the keyring managers (Seahorse, KWalletManager…).</summary>
    private static string Label(string serverUrl, string username) => $"NOX: {username.Trim()} @ {serverUrl}";

    /// <summary>GHashTable of the item's attributes; the table owns (and frees) its copies of the strings.</summary>
    private static IntPtr Attributes(string serverUrl, string username)
    {
        IntPtr table = Native.g_hash_table_new_full(Native.StrHash, Native.StrEqual, Native.Free, Native.Free);
        Native.g_hash_table_insert(table, Native.g_strdup("server"), Native.g_strdup(serverUrl.ToLowerInvariant()));
        Native.g_hash_table_insert(table, Native.g_strdup("username"), Native.g_strdup(username.Trim().ToLowerInvariant()));
        return table;
    }

    private static byte[] Utf8(string text)
    {
        byte[] bytes = new byte[Encoding.UTF8.GetByteCount(text) + 1];
        Encoding.UTF8.GetBytes(text, bytes);
        return bytes; // NUL-terminated
    }

    /// <summary>libsecret and GLib, loaded on first use so that NOX also starts where they are missing.</summary>
    private static class Native
    {
        private const string LibSecret = "libsecret-1.so.0";
        private const string LibGLib = "libglib-2.0.so.0";
        private const string LibGObject = "libgobject-2.0.so.0";
        public const int SecretServiceOpenSession = 1 << 1;

        private static readonly Lazy<bool> Loaded = new(Load);
        public static IntPtr Schema { get; private set; }
        public static IntPtr StrHash { get; private set; }
        public static IntPtr StrEqual { get; private set; }
        public static IntPtr Free { get; private set; }

        public static bool TryLoad() => OperatingSystem.IsLinux() && Loaded.Value;

        private static bool Load()
        {
            if (!NativeLibrary.TryLoad(LibSecret, out IntPtr secret) || !NativeLibrary.TryLoad(LibGLib, out IntPtr glib) ||
                !NativeLibrary.TryLoad(LibGObject, out _))
                return false;
            try
            {
                StrHash = NativeLibrary.GetExport(glib, "g_str_hash");
                StrEqual = NativeLibrary.GetExport(glib, "g_str_equal");
                Free = NativeLibrary.GetExport(glib, "g_free");
                // An old libsecret (before 0.18) has no "v" functions: then the option is not offered.
                foreach (string function in new[] { "secret_password_storev_sync", "secret_password_lookupv_sync", "secret_password_clearv_sync" })
                    NativeLibrary.GetExport(secret, function);
                Schema = BuildSchema();
                return true;
            }
            catch (Exception ex) when (ex is EntryPointNotFoundException or DllNotFoundException)
            {
                return false;
            }
        }

        /// <summary>
        /// A SecretSchema, kept for the life of the process: name, flags (0), then up to 32 attributes of
        /// { name, type = 0 (string) } ended by a NULL name, then reserved fields (all zero).
        /// </summary>
        private static IntPtr BuildSchema()
        {
            int pointer = IntPtr.Size;
            int attribute = 2 * pointer; // { const gchar* name; SecretSchemaAttributeType type; } with padding
            int size = pointer + pointer + 32 * attribute + pointer + 7 * pointer;
            IntPtr schema = Marshal.AllocHGlobal(size);
            Marshal.Copy(new byte[size], 0, schema, size);
            Marshal.WriteIntPtr(schema, 0, Marshal.StringToCoTaskMemUTF8(SchemaName));
            Marshal.WriteInt32(schema, pointer, 0);
            string[] names = ["server", "username"];
            for (int i = 0; i < names.Length; i++)
            {
                IntPtr entry = schema + 2 * pointer + i * attribute;
                Marshal.WriteIntPtr(entry, 0, Marshal.StringToCoTaskMemUTF8(names[i]));
                Marshal.WriteInt32(entry, pointer, 0);
            }
            return schema;
        }

        public static void FreeError(IntPtr error)
        {
            if (error != IntPtr.Zero) g_error_free(error);
        }

        [DllImport(LibSecret)]
        public static extern IntPtr secret_service_get_sync(int flags, IntPtr cancellable, ref IntPtr error);

        [DllImport(LibSecret)]
        [return: MarshalAs(UnmanagedType.Bool)]
        public static extern bool secret_password_storev_sync(IntPtr schema, IntPtr attributes,
            [MarshalAs(UnmanagedType.LPUTF8Str)] string? collection, [MarshalAs(UnmanagedType.LPUTF8Str)] string label,
            byte[] password, IntPtr cancellable, ref IntPtr error);

        [DllImport(LibSecret)]
        public static extern IntPtr secret_password_lookupv_sync(IntPtr schema, IntPtr attributes, IntPtr cancellable, ref IntPtr error);

        [DllImport(LibSecret)]
        [return: MarshalAs(UnmanagedType.Bool)]
        public static extern bool secret_password_clearv_sync(IntPtr schema, IntPtr attributes, IntPtr cancellable, ref IntPtr error);

        [DllImport(LibSecret)]
        public static extern void secret_password_free(IntPtr password);

        [DllImport(LibGLib)]
        public static extern IntPtr g_hash_table_new_full(IntPtr hash, IntPtr equal, IntPtr keyDestroy, IntPtr valueDestroy);

        [DllImport(LibGLib)]
        [return: MarshalAs(UnmanagedType.Bool)]
        public static extern bool g_hash_table_insert(IntPtr table, IntPtr key, IntPtr value);

        [DllImport(LibGLib)]
        public static extern void g_hash_table_unref(IntPtr table);

        [DllImport(LibGLib)]
        public static extern IntPtr g_strdup([MarshalAs(UnmanagedType.LPUTF8Str)] string text);

        [DllImport(LibGLib)]
        public static extern void g_error_free(IntPtr error);

        [DllImport(LibGObject)]
        public static extern void g_object_unref(IntPtr instance);
    }
}
