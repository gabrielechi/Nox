using Client.Core.Chat;
using Client.Core.Models;
using Client.Core.Services;
using CryptoEngine.Services;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.Extensions.DependencyInjection;
using Server.Database;
using Shared.DTO.Auth;

namespace Client.Core.Tests;

/// <summary>In-process NOX server with a temporary SQLite database, shared by the chat tests.</summary>
public sealed class ChatTestServer : IDisposable
{
    private readonly WebApplicationFactory<Server.Program> _factory;
    public string DataDirectory { get; } = Path.Combine(Path.GetTempPath(), "nox-chat-tests-" + Guid.NewGuid().ToString("N"));
    public string ChatDirectory { get; }

    public ChatTestServer()
    {
        ChatDirectory = Path.Combine(DataDirectory, "clients");
        Environment.SetEnvironmentVariable("Server__DataDirectory", DataDirectory);
        Environment.SetEnvironmentVariable("Log__ToFile", "false");
        Environment.SetEnvironmentVariable("Security__LoginAttemptsPerMinute", "100000");
        Environment.SetEnvironmentVariable("Security__UsernameChecksPerMinute", "100000");
        Environment.SetEnvironmentVariable("Security__MessagesPerMinute", "100000");
        _factory = new WebApplicationFactory<Server.Program>();
        _ = _factory.Server;
    }

    public string Url => _factory.Server.BaseAddress.ToString().TrimEnd('/');

    public HttpMessageHandler Handler() => _factory.Server.CreateHandler();

    public T WithDb<T>(Func<AppDbContext, T> action)
    {
        using var scope = _factory.Services.CreateScope();
        return action(scope.ServiceProvider.GetRequiredService<AppDbContext>());
    }

    public void Dispose()
    {
        _factory.Dispose();
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        try { Directory.Delete(DataDirectory, recursive: true); } catch (IOException) { } catch (UnauthorizedAccessException) { }
    }
}

[CollectionDefinition("chat")]
public sealed class ChatCollection : ICollectionFixture<ChatTestServer>;

/// <summary>
/// One NOX 5.0 client signed in to the test server: what the UI does at sign-in (vault decrypted with the
/// Argon2 key, prekeys checked, vault saved), with its own chat archive folder.
/// </summary>
public sealed class TestDevice : IAsyncDisposable
{
    public const string Password = "Password!2345";
    private static readonly UserVaultService VaultService = new(new ArgonKeyDerivationService(), new AesGcmSymmetricService());

    private TestDevice(ChatTestServer server, string username, string folder)
    {
        Server = server;
        Username = username;
        Folder = folder;
        Api = new ApiClient(server.Handler());
    }

    public ChatTestServer Server { get; }
    public string Username { get; }
    public string Folder { get; }
    public ApiClient Api { get; }
    public VaultSession Vault { get; private set; } = null!;
    public PreKeyBootstrapService PreKeys { get; } = new(new KeyPairService());
    public ChatStore Store { get; private set; } = null!;
    public ChatMediaStore Media { get; private set; } = null!;
    public ChatService Chat { get; private set; } = null!;

    public static async Task<TestDevice> RegisterAsync(ChatTestServer server, string prefix)
    {
        string username = prefix + Guid.NewGuid().ToString("N")[..8];
        var keys = new KeyPairService();
        var x = keys.GenerateX25519KeyPair();
        var ed = keys.GenerateEd25519KeyPair();
        byte[] salt = new ArgonKeyDerivationService().GeneratePayloadSalt();
        var vault = new UserKeyPayload
        {
            X25519IdentityPublicKey = x.PublicKey, X25519IdentityPrivateKey = x.PrivateKey,
            Ed25519IdentityPublicKey = ed.PublicKey, Ed25519IdentityPrivateKey = ed.PrivateKey
        };
        var api = new ApiClient(server.Handler());
        await api.RegisterAsync(server.Url, new RegisterRequest
        {
            Username = username, Password = Password, PayloadSalt = salt,
            EncryptedKeyPayload = VaultService.EncryptVault(Password, salt, vault),
            X25519PublicKey = x.PublicKey, Ed25519PublicKey = ed.PublicKey,
            MlDsaPublicKey = IdentityKeys.MlDsaPublicKey(ed.PrivateKey)
        });
        return await SignInAsync(server, username, "device1");
    }

    /// <summary>Signs in like the UI does, on the "device" named <paramref name="device"/> (its own chat folder).</summary>
    public static async Task<TestDevice> SignInAsync(ChatTestServer server, string username, string device)
    {
        var result = new TestDevice(server, username, Path.Combine(server.ChatDirectory, username, device));
        ClientSession session = await result.Api.LoginAsync(server.Url, username, Password);
        byte[] payloadKey = VaultService.DerivePayloadKey(Password, session.PayloadSalt);
        UserKeyPayload vault = VaultService.DecryptVault(payloadKey, session.EncryptedKeyPayload);
        result.Vault = new VaultSession(result.Api, VaultService, session, vault, payloadKey);
        await result.PreKeys.EnsurePreKeysAsync(result.Api, vault);
        await result.Vault.SaveAsync();
        result.Store = ChatStore.Open(ChatStore.DefaultPath(server.Url, username, result.Folder), ChatStore.DeriveStoreKey(payloadKey));
        result.Media = new ChatMediaStore(ChatMediaStore.DefaultPath(server.Url, username, result.Folder), ChatMediaStore.DeriveFolderKey(payloadKey));
        result.Chat = new ChatService(result.Api, result.Vault, result.Store, result.PreKeys, result.Media);
        return result;
    }

    /// <summary>Adds <paramref name="other"/> to the trusted contacts, as the fingerprint dialog of "New chat" does.</summary>
    public async Task TrustAsync(TestDevice other)
    {
        var bundle = await Chat.CheckRecipientAsync(other.Username);
        Vault.Vault.TrustedContacts.RemoveAll(c => string.Equals(c.Username, other.Username, StringComparison.OrdinalIgnoreCase));
        Vault.Vault.TrustedContacts.Add(new TrustedContact
        {
            Username = bundle.Username,
            X25519IdentityPublicKey = bundle.X25519IdentityPublicKey,
            Ed25519IdentityPublicKey = bundle.Ed25519IdentityPublicKey,
            MlDsaIdentityPublicKey = bundle.MlDsaIdentityPublicKey,
            Fingerprint = Chat.Fingerprint(bundle.Username, bundle.X25519IdentityPublicKey, bundle.Ed25519IdentityPublicKey, bundle.MlDsaIdentityPublicKey!),
            TrustedAtUtc = DateTime.UtcNow
        });
        await Vault.SaveAsync();
        Chat.OpenConversation(bundle.Username, verified: true);
    }

    /// <summary>The ML-DSA identity public key of this account (derived from the Ed25519 identity).</summary>
    public byte[] MlDsaPublicKey => IdentityKeys.MlDsaPublicKey(Vault.Vault);

    public ValueTask DisposeAsync()
    {
        Store.Dispose();
        Vault.Dispose();
        return ValueTask.CompletedTask;
    }
}
