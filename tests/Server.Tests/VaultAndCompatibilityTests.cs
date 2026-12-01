using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Text.Json;
using Shared.DTO.Auth;

namespace Server.Tests;

[Collection("server")]
public class VaultAndCompatibilityTests(ServerFixture server)
{
    [Fact]
    public async Task VaultVersionProtectsAgainstOverwrites()
    {
        TestUser deviceA = await server.RegisterAsync("vault");
        long version = deviceA.VaultVersion!.Value;
        HttpClient deviceB = server.CreateClient();
        deviceB.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", deviceA.Jwt);

        byte[] payloadA = RandomNumberGenerator.GetBytes(64);
        var saved = await deviceA.Client.PutAsJsonAsync("api/auth/vault", new UpdateVaultRequest { EncryptedKeyPayload = payloadA, ExpectedVaultVersion = version });
        Assert.Equal(HttpStatusCode.OK, saved.StatusCode);
        Assert.Equal(version + 1, (await saved.Content.ReadFromJsonAsync<UpdateVaultResponse>())!.VaultVersion);

        // Device B still starts from the old version: refused, it receives the current vault to merge.
        var conflict = await deviceB.PutAsJsonAsync("api/auth/vault", new UpdateVaultRequest { EncryptedKeyPayload = RandomNumberGenerator.GetBytes(64), ExpectedVaultVersion = version });
        Assert.Equal(HttpStatusCode.Conflict, conflict.StatusCode);
        var current = (await conflict.Content.ReadFromJsonAsync<VaultConflictResponse>())!;
        Assert.Equal(version + 1, current.VaultVersion);
        Assert.Equal(payloadA, current.EncryptedKeyPayload);

        var me = (await deviceB.GetFromJsonAsync<CurrentUserResponse>("api/auth/me"))!;
        Assert.Equal(version + 1, me.VaultVersion);
        Assert.Equal(payloadA, me.EncryptedKeyPayload);
    }

    [Fact]
    public async Task OldClientWithoutVersionStillOverwrites()
    {
        TestUser user = await server.RegisterAsync("vault");
        long version = user.VaultVersion!.Value;
        byte[] payload = RandomNumberGenerator.GetBytes(64);

        // The JSON of NOX 3.7: only the payload.
        var response = await user.Client.PutAsJsonAsync("api/auth/vault", new { encryptedKeyPayload = payload });
        Assert.Equal(HttpStatusCode.NoContent, response.StatusCode);

        await user.LoginAsync();
        Assert.Equal(version + 1, user.VaultVersion);
    }

    [Fact]
    public async Task OldClientFlowStillWorks()
    {
        // Requests exactly as NOX 3.7 sends them (no new fields), against the new server.
        HttpClient client = server.CreateClient();
        string alice = "old" + Guid.NewGuid().ToString("N")[..8];
        Assert.Equal(HttpStatusCode.Created, (await client.PostAsJsonAsync("api/auth/register", new
        {
            username = alice, password = TestUser.Password,
            payloadSalt = RandomNumberGenerator.GetBytes(16), encryptedKeyPayload = RandomNumberGenerator.GetBytes(64),
            x25519PublicKey = RandomNumberGenerator.GetBytes(32), ed25519PublicKey = RandomNumberGenerator.GetBytes(32)
        })).StatusCode);
        var login = await client.PostAsJsonAsync("api/auth/login", new { username = alice, password = TestUser.Password });
        Assert.Equal(HttpStatusCode.OK, login.StatusCode);
        using JsonDocument loginJson = JsonDocument.Parse(await login.Content.ReadAsStringAsync());
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", loginJson.RootElement.GetProperty("jwt").GetString());

        Assert.Equal(HttpStatusCode.NoContent, (await client.PostAsJsonAsync("api/prekeys/signed", new
        {
            keyId = 1, publicKey = RandomNumberGenerator.GetBytes(32), signature = RandomNumberGenerator.GetBytes(64)
        })).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await client.PostAsJsonAsync("api/prekeys/one-time", new
        {
            keys = Enumerable.Range(1, 25).Select(id => new { keyId = id, publicKey = RandomNumberGenerator.GetBytes(32) })
        })).StatusCode);
        Assert.Equal(HttpStatusCode.OK, (await client.GetAsync("api/prekeys/status")).StatusCode);
        Assert.Equal(HttpStatusCode.OK, (await client.GetAsync($"api/users/{alice}/prekey-bundle")).StatusCode);

        var create = await client.PostAsJsonAsync("api/transfers", new
        {
            recipientUsername = alice,
            x3dhHeader = RandomNumberGenerator.GetBytes(100),
            files = new[] { new { fileIndex = 0, fileHeader = RandomNumberGenerator.GetBytes(50), ciphertextLength = 1000 } }
        });
        Assert.Equal(HttpStatusCode.Created, create.StatusCode);
        using JsonDocument created = JsonDocument.Parse(await create.Content.ReadAsStringAsync());
        string uploadPath = created.RootElement.GetProperty("files")[0].GetProperty("uploadPath").GetString()!;
        var upload = new ByteArrayContent(RandomNumberGenerator.GetBytes(1000));
        upload.Headers.ContentType = new MediaTypeHeaderValue("application/octet-stream");
        Assert.Equal(HttpStatusCode.NoContent, (await client.PostAsync(uploadPath.TrimStart('/'), upload)).StatusCode);

        var inbox = await client.GetAsync("api/transfers/inbox");
        Assert.Equal(HttpStatusCode.OK, inbox.StatusCode);
        using JsonDocument inboxJson = JsonDocument.Parse(await inbox.Content.ReadAsStringAsync());
        Assert.Equal(1, inboxJson.RootElement.GetArrayLength()); // a normal transfer is listed as before
    }
}
