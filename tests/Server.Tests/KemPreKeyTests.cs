using System.Net;
using System.Net.Http.Json;
using System.Security.Cryptography;
using Shared.DTO.X3DH;

namespace Server.Tests;

[Collection("server")]
public class KemPreKeyTests(ServerFixture server)
{
    [Fact]
    public async Task PqBundleClaimsOneTimeKemKeysThenLastResort()
    {
        TestUser bob = await server.RegisterAsync("bob");
        TestUser alice = await server.RegisterAsync("alice");

        PreKeyStatusResponse before = await bob.StatusAsync();
        Assert.Equal(2, before.AvailableKemOneTimePreKeys);
        Assert.Equal(new[] { 1, 2 }, before.AvailableKemOneTimePreKeyIds);
        Assert.True(before.HasLastResortKemPreKey);
        Assert.Equal(1000, before.LastResortKemPreKeyId);

        var claimed = new List<(int Id, bool LastResort)>();
        for (int i = 0; i < 4; i++)
        {
            var response = await alice.BundleAsync(bob.Username, pq: true);
            Assert.Equal(HttpStatusCode.OK, response.StatusCode);
            var bundle = (await response.Content.ReadFromJsonAsync<PreKeyBundleResponse>())!;
            Assert.Equal(1184, bundle.KemPreKeyPublicKey!.Length);
            Assert.Equal(64, bundle.KemPreKeySignature!.Length);
            claimed.Add((bundle.KemPreKeyId!.Value, bundle.KemPreKeyIsLastResort!.Value));
        }

        Assert.Equal([(1, false), (2, false), (1000, true), (1000, true)], claimed);
        PreKeyStatusResponse after = await bob.StatusAsync();
        Assert.Equal(0, after.AvailableKemOneTimePreKeys);
        Assert.True(after.HasLastResortKemPreKey); // the last-resort key is never claimed
        Assert.Equal(before.AvailableOneTimePreKeys - 4, after.AvailableOneTimePreKeys); // X25519 OPK in the same request
    }

    [Fact]
    public async Task BundleWithoutPqDoesNotTouchKemKeys()
    {
        TestUser bob = await server.RegisterAsync("bob");
        TestUser alice = await server.RegisterAsync("alice");

        var response = await alice.BundleAsync(bob.Username, pq: false);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var bundle = (await response.Content.ReadFromJsonAsync<PreKeyBundleResponse>())!;
        Assert.Null(bundle.KemPreKeyId);
        Assert.Null(bundle.KemPreKeyPublicKey);
        Assert.NotNull(bundle.OneTimePreKeyId);
        Assert.Equal(2, (await bob.StatusAsync()).AvailableKemOneTimePreKeys);
    }

    [Fact]
    public async Task PqBundleForAnOldClientIsAConflictAndWastesNoKey()
    {
        TestUser old = await server.RegisterAsync("old", withKem: false);
        TestUser alice = await server.RegisterAsync("alice");

        var response = await alice.BundleAsync(old.Username, pq: true);
        Assert.Equal(HttpStatusCode.Conflict, response.StatusCode);
        Assert.Contains("does not support chat", await response.Content.ReadAsStringAsync());
        Assert.Equal(25, (await old.StatusAsync()).AvailableOneTimePreKeys);
    }

    [Fact]
    public async Task KemUploadsAreValidated()
    {
        TestUser user = await server.RegisterAsync("kem");

        var wrongLength = await user.Client.PostAsJsonAsync("api/prekeys/kem/one-time",
            new UploadKemOneTimePreKeysRequest { Keys = [ServerFixture.Kem(10, length: 1183)] });
        Assert.Equal(HttpStatusCode.BadRequest, wrongLength.StatusCode);

        var duplicate = await user.Client.PostAsJsonAsync("api/prekeys/kem/one-time",
            new UploadKemOneTimePreKeysRequest { Keys = [ServerFixture.Kem(10), ServerFixture.Kem(10)] });
        Assert.Equal(HttpStatusCode.BadRequest, duplicate.StatusCode);

        var existing = await user.Client.PostAsJsonAsync("api/prekeys/kem/one-time",
            new UploadKemOneTimePreKeysRequest { Keys = [ServerFixture.Kem(1)] });
        Assert.Equal(HttpStatusCode.Conflict, existing.StatusCode);

        var tooMany = await user.Client.PostAsJsonAsync("api/prekeys/kem/one-time",
            new UploadKemOneTimePreKeysRequest { Keys = Enumerable.Range(100, 101).Select(id => ServerFixture.Kem(id)).ToList() });
        Assert.Equal(HttpStatusCode.BadRequest, tooMany.StatusCode);

        var badSignature = await user.Client.PutAsJsonAsync("api/prekeys/kem/last-resort",
            new KemPreKeyDto { KeyId = 5, PublicKey = RandomNumberGenerator.GetBytes(1184), Signature = new byte[63] });
        Assert.Equal(HttpStatusCode.BadRequest, badSignature.StatusCode);
    }

    [Fact]
    public async Task LastResortIsReplacedAndResetReplacesEverything()
    {
        TestUser user = await server.RegisterAsync("kem");

        Assert.Equal(HttpStatusCode.NoContent, (await user.Client.PutAsJsonAsync("api/prekeys/kem/last-resort", ServerFixture.Kem(1001))).StatusCode);
        Assert.Equal(1001, (await user.StatusAsync()).LastResortKemPreKeyId);

        var reset = await user.Client.PutAsJsonAsync("api/prekeys/kem/reset", new ResetKemPreKeysRequest
        {
            LastResort = ServerFixture.Kem(2000),
            OneTimeKeys = Enumerable.Range(2001, 50).Select(id => ServerFixture.Kem(id)).ToList()
        });
        Assert.Equal(HttpStatusCode.NoContent, reset.StatusCode);

        PreKeyStatusResponse status = await user.StatusAsync();
        Assert.Equal(50, status.AvailableKemOneTimePreKeys);
        Assert.Equal(2001, status.AvailableKemOneTimePreKeyIds![0]);
        Assert.Equal(2000, status.LastResortKemPreKeyId);
        Assert.Equal(51, server.WithDb(db => db.KemPreKeys.Count(key => key.User.UserName == user.Username)));
    }

    [Fact]
    public async Task RecoveryWithoutKemKeysRemovesThem()
    {
        // An old client recovering the identity does not know the ML-KEM keys: they are signed by the
        // previous identity and must disappear.
        TestUser user = await server.RegisterAsync("recover");
        var response = await user.Client.PutAsJsonAsync("api/prekeys/recover-bundle", new
        {
            password = TestUser.Password,
            encryptedKeyPayload = RandomNumberGenerator.GetBytes(64),
            x25519IdentityPublicKey = RandomNumberGenerator.GetBytes(32),
            ed25519IdentityPublicKey = RandomNumberGenerator.GetBytes(32),
            signedPreKeyId = 2,
            signedPreKeyPublicKey = RandomNumberGenerator.GetBytes(32),
            signedPreKeySignature = RandomNumberGenerator.GetBytes(64),
            oneTimePreKeys = Enumerable.Range(1, 25).Select(id => new { keyId = id, publicKey = RandomNumberGenerator.GetBytes(32) })
        });
        Assert.Equal(HttpStatusCode.NoContent, response.StatusCode);

        PreKeyStatusResponse status = await user.StatusAsync();
        Assert.Equal(0, status.AvailableKemOneTimePreKeys);
        Assert.False(status.HasLastResortKemPreKey);
    }

    [Fact]
    public async Task RecoveryWithKemKeysStoresThem()
    {
        TestUser user = await server.RegisterAsync("recover");
        var response = await user.Client.PutAsJsonAsync("api/prekeys/recover-bundle", new RecoverIdentityBundleRequest
        {
            Password = TestUser.Password,
            EncryptedKeyPayload = RandomNumberGenerator.GetBytes(64),
            X25519IdentityPublicKey = RandomNumberGenerator.GetBytes(32),
            Ed25519IdentityPublicKey = RandomNumberGenerator.GetBytes(32),
            SignedPreKeyId = 2,
            SignedPreKeyPublicKey = RandomNumberGenerator.GetBytes(32),
            SignedPreKeySignature = RandomNumberGenerator.GetBytes(64),
            OneTimePreKeys = Enumerable.Range(1, 25).Select(id => new OneTimePreKeyDto { KeyId = id, PublicKey = RandomNumberGenerator.GetBytes(32) }).ToList(),
            KemLastResortPreKey = ServerFixture.Kem(500),
            KemOneTimePreKeys = Enumerable.Range(501, 50).Select(id => ServerFixture.Kem(id)).ToList()
        });
        Assert.Equal(HttpStatusCode.NoContent, response.StatusCode);

        PreKeyStatusResponse status = await user.StatusAsync();
        Assert.Equal(50, status.AvailableKemOneTimePreKeys);
        Assert.Equal(500, status.LastResortKemPreKeyId);
    }
}
