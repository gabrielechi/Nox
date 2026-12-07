using System.Security.Cryptography;
using Client.Core.Chat;
using Client.Core.Models;
using Client.Core.Services;
using CryptoEngine.Models;
using CryptoEngine.Services;
using Microsoft.EntityFrameworkCore;
using Shared.DTO.Transfers;
using Shared.DTO.X3DH;

namespace Client.Core.Tests;

/// <summary>File transfers between NOX 5.0 clients: PQXDH with hybrid signatures (header 3), nothing classic.</summary>
[Collection("chat")]
public class TransferKeyExchangeTests(ChatTestServer server)
{
    private string NewFile(string name, int length)
    {
        string folder = Path.Combine(server.DataDirectory, "transfer-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(folder);
        string path = Path.Combine(folder, name);
        File.WriteAllBytes(path, RandomNumberGenerator.GetBytes(length));
        return path;
    }

    private static async Task<Guid> SendAsync(TestDevice from, PreKeyBundleResponse bundle, string path)
    {
        var progress = new TransferProgress(ChatTransferService.TotalUploadBytes([path]));
        CreateTransferResponse created = await new ChatTransferService(from.Api).UploadAsync(bundle, from.Username, from.Vault.Vault, [path], progress);
        return created.TransferId;
    }

    private static async Task<string> ReceiveAsync(TestDevice to, Guid transferId)
    {
        string downloads = Path.Combine(to.Folder, "downloads-" + Guid.NewGuid().ToString("N")[..6]);
        Directory.CreateDirectory(downloads);
        IReadOnlyList<string> saved = await new ChatTransferService(to.Api).DownloadAsync(transferId, to.Username, to.Vault, downloads, null);
        return saved.Single();
    }

    private static byte[] Hash(string path) => SHA256.HashData(File.ReadAllBytes(path));

    [Fact]
    public async Task FilesBetweenNox5UseHybridPqxdhAndConsumeTheKemKey()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        string source = NewFile("relazione.pdf", 300_000);

        PreKeyBundleResponse bundle = await TransferKeyExchange.GetBundleAsync(alice.Api, bob.Username);
        Assert.True(TransferKeyExchange.SupportsPostQuantum(bundle));
        Assert.False(bundle.KemPreKeyIsLastResort);
        Guid transferId = await SendAsync(alice, bundle, source);

        TransferDetailResponse detail = await bob.Api.GetTransferDetailAsync(transferId);
        Assert.Equal(PqxdhService.MlDsaHeaderVersion, TransferKeyExchange.HeaderVersion(detail.X3dhHeader));
        PqxdhMessageHeader header = new PqxdhHeaderJsonSerializer().Deserialize(detail.X3dhHeader);
        Assert.Equal(alice.MlDsaPublicKey, header.SenderMlDsaIdentityPublicKey);
        Assert.Equal(alice.MlDsaPublicKey, TransferKeyExchange.ReadSender(detail.X3dhHeader)!.Value.MlDsa);
        Assert.Contains(bob.Vault.Vault.KemOneTimePreKeys, key => key.KeyId == header.RecipientKemPreKeyId);
        Assert.Contains(bob.Vault.Vault.OneTimePreKeys, key => key.KeyId == header.RecipientOneTimePreKeyId);

        Assert.Equal(Hash(source), Hash(await ReceiveAsync(bob, transferId)));
        // Both one-time keys are deleted after the download (forward secrecy), the transfer is gone.
        Assert.DoesNotContain(bob.Vault.Vault.KemOneTimePreKeys, key => key.KeyId == header.RecipientKemPreKeyId);
        Assert.DoesNotContain(bob.Vault.Vault.OneTimePreKeys, key => key.KeyId == header.RecipientOneTimePreKeyId);
        await bob.Vault.SaveAsync();
        Assert.Empty(await bob.Api.GetInboxAsync());
    }

    [Fact]
    public async Task RecipientOfNox4IsAskedToUpdate()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        int kemKeys = server.WithDb(db => db.KemPreKeys.Count(key => key.User.UserName == bob.Username && !key.IsClaimed));
        // Bob as seen from the server when his only device is NOX 4.x: keys without ML-DSA signatures.
        server.WithDb(db => db.Users.Where(user => user.UserName == bob.Username).ExecuteUpdate(u => u.SetProperty(user => user.MlDsaPublicKey, (byte[]?)null)));

        var ex = await Assert.ThrowsAsync<ChatUnavailableException>(() => TransferKeyExchange.GetBundleAsync(alice.Api, bob.Username));
        Assert.Equal(ChatUnavailableReason.RecipientOutdated, ex.Reason);
        // Nothing was claimed for a bundle that cannot be used.
        Assert.Equal(kemKeys, server.WithDb(db => db.KemPreKeys.Count(key => key.User.UserName == bob.Username && !key.IsClaimed)));
    }

    [Fact]
    public async Task KemKeysWithoutMlDsaSignatureAreNotServed()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        // One-time ML-KEM keys uploaded by a NOX 4.x device of Bob: only the last-resort key is signed with ML-DSA.
        server.WithDb(db => db.KemPreKeys.Where(key => key.User.UserName == bob.Username && !key.IsLastResort)
            .ExecuteUpdate(u => u.SetProperty(key => key.MlDsaSignature, (byte[]?)null)));

        PreKeyBundleResponse bundle = await TransferKeyExchange.GetBundleAsync(alice.Api, bob.Username);
        Assert.True(bundle.KemPreKeyIsLastResort);
        Assert.NotNull(bundle.KemPreKeyMlDsaSignature);
    }

    [Fact]
    public async Task ClassicBundleIsNotUsedToSend()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");

        // The bundle NOX 3.x asks for (without ?pq=true): no ML-KEM key, nothing classic is sent any more.
        PreKeyBundleResponse classic = await alice.Api.GetPreKeyBundleAsync(bob.Username, pq: false);
        var ex = Assert.Throws<ChatUnavailableException>(() => TransferKeyExchange.CreateSenderSecret(classic, alice.Username, alice.Vault.Vault));
        Assert.Equal(ChatUnavailableReason.RecipientOutdated, ex.Reason);
    }

    [Fact]
    public async Task ForgedMlDsaSignatureIsRejected()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        PreKeyBundleResponse bundle = await TransferKeyExchange.GetBundleAsync(alice.Api, bob.Username);
        bundle.KemPreKeyMlDsaSignature![10] ^= 0x01; // a server swapping the ML-KEM key cannot sign it

        var ex = Assert.Throws<InvalidOperationException>(() => TransferKeyExchange.CreateSenderSecret(bundle, alice.Username, alice.Vault.Vault));
        Assert.Contains("ML-DSA", ex.Message);
    }

    [Fact]
    public async Task LastResortKemKeyIsUsedAndKept()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        server.WithDb(db => db.KemPreKeys.Where(key => key.User.UserName == bob.Username && !key.IsLastResort).ExecuteDelete());
        string source = NewFile("ultimo.txt", 1_000);

        PreKeyBundleResponse bundle = await TransferKeyExchange.GetBundleAsync(alice.Api, bob.Username);
        Assert.True(bundle.KemPreKeyIsLastResort);
        Guid transferId = await SendAsync(alice, bundle, source);

        Assert.Equal(Hash(source), Hash(await ReceiveAsync(bob, transferId)));
        Assert.Equal(bundle.KemPreKeyId, bob.Vault.Vault.KemLastResortPreKey!.KeyId);
    }

    [Fact]
    public async Task MissingKemKeyIsReported()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        Guid transferId = await SendAsync(alice, await TransferKeyExchange.GetBundleAsync(alice.Api, bob.Username), NewFile("a.bin", 100));
        bob.Vault.Vault.KemOneTimePreKeys.Clear();

        var ex = await Assert.ThrowsAsync<InvalidOperationException>(() => ReceiveAsync(bob, transferId));
        Assert.Equal(Client.Core.Texts.T("TheKemPreKeyUsedForThisTransfer"), ex.Message);
    }
}
