using System.Net;
using System.Net.Http.Json;
using System.Security.Cryptography;
using Server.Controllers;
using Shared.DTO.Auth;
using Shared.DTO.X3DH;

namespace Server.Tests;

/// <summary>
/// NOX 5.0: the server stores the ML-DSA-65 identity key and the ML-DSA signatures of the prekeys (it never verifies
/// them: the clients do) and serves with <c>?mldsa=true</c> only bundles that are signed completely.
/// </summary>
[Collection("server")]
public class MlDsaTests(ServerFixture server)
{
    private static byte[] MlDsaKey() => RandomNumberGenerator.GetBytes(PreKeysController.MlDsaPublicKeyLength);
    private static byte[] MlDsaSignature() => RandomNumberGenerator.GetBytes(PreKeysController.MlDsaSignatureLength);

    private static KemPreKeyDto SignedKem(int id)
    {
        KemPreKeyDto key = ServerFixture.Kem(id);
        key.MlDsaSignature = MlDsaSignature();
        return key;
    }

    private static Task<HttpResponseMessage> MlDsaBundleAsync(TestUser from, string username) =>
        from.Client.GetAsync($"api/users/{username}/prekey-bundle?pq=true&mldsa=true");

    /// <summary>What a NOX 5.0 client does after sign-in on an account of NOX 4.x.</summary>
    private static async Task UpgradeAsync(TestUser user, byte[] mlDsaKey, bool signOneTimeKemKeys = true)
    {
        Assert.Equal(HttpStatusCode.NoContent, (await user.Client.PutAsJsonAsync("api/prekeys/mldsa-identity",
            new SetMlDsaIdentityKeyRequest { PublicKey = mlDsaKey })).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await user.Client.PostAsJsonAsync("api/prekeys/signed", new UploadSignedPreKeyRequest
        {
            KeyId = 2, PublicKey = RandomNumberGenerator.GetBytes(32), Signature = RandomNumberGenerator.GetBytes(64),
            MlDsaSignature = MlDsaSignature()
        })).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await user.Client.PutAsJsonAsync("api/prekeys/kem/reset", new ResetKemPreKeysRequest
        {
            LastResort = SignedKem(2000),
            OneTimeKeys = Enumerable.Range(2001, 2).Select(id => signOneTimeKemKeys ? SignedKem(id) : ServerFixture.Kem(id)).ToList()
        })).StatusCode);
    }

    [Fact]
    public async Task StatusTellsWhatStillNeedsMlDsa()
    {
        TestUser user = await server.RegisterAsync("pq");
        PreKeyStatusResponse before = await user.StatusAsync();
        Assert.True(before.SupportsMlDsa);
        Assert.Null(before.MlDsaIdentityPublicKey);
        Assert.False(before.SignedPreKeyHasMlDsaSignature);
        Assert.Equal(3, before.KemPreKeysWithoutMlDsaSignature);

        byte[] key = MlDsaKey();
        await UpgradeAsync(user, key);
        PreKeyStatusResponse after = await user.StatusAsync();
        Assert.Equal(key, after.MlDsaIdentityPublicKey);
        Assert.True(after.SignedPreKeyHasMlDsaSignature);
        Assert.Equal(0, after.KemPreKeysWithoutMlDsaSignature);
    }

    [Fact]
    public async Task IdentityKeyIsSetOnlyOnce()
    {
        TestUser user = await server.RegisterAsync("pq");
        byte[] key = MlDsaKey();
        async Task<HttpStatusCode> SetAsync(byte[] publicKey) => (await user.Client.PutAsJsonAsync("api/prekeys/mldsa-identity",
            new SetMlDsaIdentityKeyRequest { PublicKey = publicKey })).StatusCode;

        Assert.Equal(HttpStatusCode.BadRequest, await SetAsync(new byte[PreKeysController.MlDsaPublicKeyLength - 1]));
        Assert.Equal(HttpStatusCode.NoContent, await SetAsync(key));
        Assert.Equal(HttpStatusCode.NoContent, await SetAsync(key)); // the same key again (another device)
        Assert.Equal(HttpStatusCode.Conflict, await SetAsync(MlDsaKey()));
        Assert.Equal(key, (await user.StatusAsync()).MlDsaIdentityPublicKey);
    }

    [Fact]
    public async Task RegistrationStoresTheMlDsaKey()
    {
        HttpClient client = server.CreateClient();
        RegisterRequest Request(byte[] mlDsa) => new()
        {
            Username = "reg" + Guid.NewGuid().ToString("N")[..10],
            Password = TestUser.Password,
            PayloadSalt = RandomNumberGenerator.GetBytes(16),
            EncryptedKeyPayload = RandomNumberGenerator.GetBytes(64),
            X25519PublicKey = RandomNumberGenerator.GetBytes(32),
            Ed25519PublicKey = RandomNumberGenerator.GetBytes(32),
            MlDsaPublicKey = mlDsa
        };

        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("api/auth/register", Request(new byte[100]))).StatusCode);
        byte[] key = MlDsaKey();
        RegisterRequest valid = Request(key);
        Assert.Equal(HttpStatusCode.Created, (await client.PostAsJsonAsync("api/auth/register", valid)).StatusCode);
        Assert.Equal(key, server.WithDb(db => db.Users.Single(u => u.UserName == valid.Username).MlDsaPublicKey));
    }

    [Fact]
    public async Task MlDsaBundleCarriesTheSignatures()
    {
        TestUser bob = await server.RegisterAsync("bob");
        TestUser alice = await server.RegisterAsync("alice");
        byte[] key = MlDsaKey();
        await UpgradeAsync(bob, key);

        var response = await MlDsaBundleAsync(alice, bob.Username);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var bundle = (await response.Content.ReadFromJsonAsync<PreKeyBundleResponse>())!;
        Assert.Equal(key, bundle.MlDsaIdentityPublicKey);
        Assert.Equal(PreKeysController.MlDsaSignatureLength, bundle.SignedPreKeyMlDsaSignature!.Length);
        Assert.Equal(PreKeysController.MlDsaSignatureLength, bundle.KemPreKeyMlDsaSignature!.Length);
        Assert.False(bundle.KemPreKeyIsLastResort);
    }

    [Fact]
    public async Task MlDsaBundleOfANox4RecipientIsAConflictAndClaimsNothing()
    {
        TestUser old = await server.RegisterAsync("old");
        TestUser alice = await server.RegisterAsync("alice");

        var response = await MlDsaBundleAsync(alice, old.Username);
        Assert.Equal(HttpStatusCode.Conflict, response.StatusCode);
        Assert.Contains("does not support chat", await response.Content.ReadAsStringAsync());
        PreKeyStatusResponse status = await old.StatusAsync();
        Assert.Equal(25, status.AvailableOneTimePreKeys);
        Assert.Equal(2, status.AvailableKemOneTimePreKeys);

        // The same for a key without the signature of the signed prekey (a NOX 4.x device rotated it).
        Assert.Equal(HttpStatusCode.NoContent, (await old.Client.PutAsJsonAsync("api/prekeys/mldsa-identity",
            new SetMlDsaIdentityKeyRequest { PublicKey = MlDsaKey() })).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict, (await MlDsaBundleAsync(alice, old.Username)).StatusCode);
        Assert.Equal(25, (await old.StatusAsync()).AvailableOneTimePreKeys);
    }

    [Fact]
    public async Task MlDsaBundleSkipsKemKeysWithoutMlDsaSignature()
    {
        TestUser bob = await server.RegisterAsync("bob");
        TestUser alice = await server.RegisterAsync("alice");
        await UpgradeAsync(bob, MlDsaKey(), signOneTimeKemKeys: false);
        Assert.Equal(2, (await bob.StatusAsync()).KemPreKeysWithoutMlDsaSignature);

        var bundle = (await (await MlDsaBundleAsync(alice, bob.Username)).Content.ReadFromJsonAsync<PreKeyBundleResponse>())!;
        Assert.True(bundle.KemPreKeyIsLastResort);
        Assert.Equal(2000, bundle.KemPreKeyId);
        Assert.Equal(2, (await bob.StatusAsync()).AvailableKemOneTimePreKeys); // the unsigned keys are left alone
    }
}
