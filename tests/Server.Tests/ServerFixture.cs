using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Cryptography;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.SignalR.Client;
using Microsoft.Extensions.DependencyInjection;
using Server.Database;
using Shared.DTO.Auth;
using Shared.DTO.Chat;
using Shared.DTO.X3DH;

namespace Server.Tests;

/// <summary>
/// One real server (TestServer, SQLite database in a temporary folder) shared by all tests. Limits are lowered
/// so they can be reached quickly; every test uses its own users.
/// </summary>
public sealed class ServerFixture : IDisposable
{
    public const int MessagesPerMinute = 40;
    public const int MaximumPendingPerRecipient = 30;
    public const int MaximumCiphertextBytes = 4096;

    private readonly WebApplicationFactory<Program> _factory;
    public string DataDirectory { get; } = Path.Combine(Path.GetTempPath(), "nox-server-tests-" + Guid.NewGuid().ToString("N"));

    public ServerFixture()
    {
        Environment.SetEnvironmentVariable("Server__DataDirectory", DataDirectory);
        Environment.SetEnvironmentVariable("Log__ToFile", "false");
        Environment.SetEnvironmentVariable("Security__LoginAttemptsPerMinute", "100000");
        Environment.SetEnvironmentVariable("Security__UsernameChecksPerMinute", "100000");
        Environment.SetEnvironmentVariable("Security__MessagesPerMinute", MessagesPerMinute.ToString());
        Environment.SetEnvironmentVariable("Messages__MaximumPendingPerRecipient", MaximumPendingPerRecipient.ToString());
        Environment.SetEnvironmentVariable("Messages__MaximumCiphertextBytes", MaximumCiphertextBytes.ToString());
        _factory = new WebApplicationFactory<Program>();
        _ = _factory.Server; // start now: migrations run once
    }

    public HttpClient CreateClient() => _factory.CreateClient();

    public T WithDb<T>(Func<AppDbContext, T> action)
    {
        using var scope = _factory.Services.CreateScope();
        return action(scope.ServiceProvider.GetRequiredService<AppDbContext>());
    }

    public async Task<TestUser> RegisterAsync(string prefix = "user", bool withKem = true)
    {
        string username = prefix + Guid.NewGuid().ToString("N")[..10];
        HttpClient client = CreateClient();
        var register = await client.PostAsJsonAsync("api/auth/register", new RegisterRequest
        {
            Username = username,
            Password = TestUser.Password,
            PayloadSalt = RandomNumberGenerator.GetBytes(16),
            EncryptedKeyPayload = RandomNumberGenerator.GetBytes(64),
            X25519PublicKey = RandomNumberGenerator.GetBytes(32),
            Ed25519PublicKey = RandomNumberGenerator.GetBytes(32)
        });
        Assert.Equal(HttpStatusCode.Created, register.StatusCode);
        var user = new TestUser(this, username, client);
        await user.LoginAsync();

        Assert.Equal(HttpStatusCode.NoContent, (await client.PostAsJsonAsync("api/prekeys/signed", new UploadSignedPreKeyRequest
        {
            KeyId = 1, PublicKey = RandomNumberGenerator.GetBytes(32), Signature = RandomNumberGenerator.GetBytes(64)
        })).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await client.PostAsJsonAsync("api/prekeys/one-time", new UploadOneTimePreKeysRequest
        {
            Keys = Enumerable.Range(1, 25).Select(id => new OneTimePreKeyDto { KeyId = id, PublicKey = RandomNumberGenerator.GetBytes(32) }).ToList()
        })).StatusCode);

        if (withKem)
        {
            Assert.Equal(HttpStatusCode.NoContent, (await client.PutAsJsonAsync("api/prekeys/kem/last-resort", Kem(1000))).StatusCode);
            Assert.Equal(HttpStatusCode.NoContent, (await client.PostAsJsonAsync("api/prekeys/kem/one-time",
                new UploadKemOneTimePreKeysRequest { Keys = [Kem(1), Kem(2)] })).StatusCode);
        }

        return user;
    }

    public static KemPreKeyDto Kem(int id, int length = 1184) => new()
    {
        KeyId = id,
        PublicKey = RandomNumberGenerator.GetBytes(length),
        Signature = RandomNumberGenerator.GetBytes(64)
    };

    public HubConnection CreateHubConnection(TestUser user)
    {
        return new HubConnectionBuilder()
            .WithUrl(new Uri(_factory.Server.BaseAddress, NotificationEvents.HubPath), options =>
            {
                options.HttpMessageHandlerFactory = _ => _factory.Server.CreateHandler();
                options.Transports = Microsoft.AspNetCore.Http.Connections.HttpTransportType.LongPolling;
                options.AccessTokenProvider = () => Task.FromResult<string?>(user.Jwt);
            })
            .Build();
    }

    public void Dispose()
    {
        _factory.Dispose();
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        try { Directory.Delete(DataDirectory, recursive: true); } catch (IOException) { } catch (UnauthorizedAccessException) { }
    }
}

public sealed class TestUser
{
    public const string Password = "Password!2345";
    private readonly ServerFixture _fixture;

    public TestUser(ServerFixture fixture, string username, HttpClient client)
    {
        _fixture = fixture;
        Username = username;
        Client = client;
    }

    public string Username { get; }
    public HttpClient Client { get; }
    public string Jwt { get; private set; } = string.Empty;
    public long? VaultVersion { get; private set; }

    public async Task LoginAsync()
    {
        var response = await Client.PostAsJsonAsync("api/auth/login", new LoginRequest { Username = Username, Password = Password });
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        LoginResponse login = (await response.Content.ReadFromJsonAsync<LoginResponse>())!;
        Jwt = login.Jwt;
        VaultVersion = login.VaultVersion;
        Client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", Jwt);
    }

    public Task<HttpResponseMessage> SendAsync(string recipient, int ciphertextBytes = 300, int headerBytes = 200) =>
        Client.PostAsJsonAsync("api/messages", new SendChatMessageRequest
        {
            RecipientUsername = recipient,
            Header = RandomNumberGenerator.GetBytes(headerBytes),
            Ciphertext = RandomNumberGenerator.GetBytes(ciphertextBytes)
        });

    public async Task<List<PendingChatMessageResponse>> PendingAsync(int limit = 100)
    {
        var response = await Client.GetAsync($"api/messages/pending?limit={limit}");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        return (await response.Content.ReadFromJsonAsync<List<PendingChatMessageResponse>>())!;
    }

    public async Task<PreKeyStatusResponse> StatusAsync() =>
        (await Client.GetFromJsonAsync<PreKeyStatusResponse>("api/prekeys/status"))!;

    public Task<HttpResponseMessage> BundleAsync(string username, bool pq) =>
        Client.GetAsync($"api/users/{username}/prekey-bundle" + (pq ? "?pq=true" : string.Empty));
}

[CollectionDefinition("server")]
public sealed class ServerCollection : ICollectionFixture<ServerFixture>;
