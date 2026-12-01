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

/// <summary>File transfers with PQXDH (header version 2) between NOX 4.0 clients, X3DH with NOX 3.x.</summary>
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
    public async Task FilesBetweenNox4UsePqxdhAndConsumeTheKemKey()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        string source = NewFile("relazione.pdf", 300_000);

        PreKeyBundleResponse bundle = await TransferKeyExchange.GetBundleAsync(alice.Api, bob.Username);
        Assert.True(TransferKeyExchange.SupportsPostQuantum(bundle));
        Assert.False(bundle.KemPreKeyIsLastResort);
        Guid transferId = await SendAsync(alice, bundle, source);

        TransferDetailResponse detail = await bob.Api.GetTransferDetailAsync(transferId);
        Assert.Equal(2, TransferKeyExchange.HeaderVersion(detail.X3dhHeader));
        PqxdhMessageHeader header = new PqxdhHeaderJsonSerializer().Deserialize(detail.X3dhHeader);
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
    public async Task RecipientWithoutKemKeysStillGetsX3dh()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        // Bob as seen from the server of a NOX 3.7 account: no ML-KEM prekey at all.
        server.WithDb(db => db.KemPreKeys.Where(key => key.User.UserName == bob.Username).ExecuteDelete());
        string source = NewFile("foto.jpg", 70_000);

        PreKeyBundleResponse bundle = await TransferKeyExchange.GetBundleAsync(alice.Api, bob.Username);
        Assert.False(TransferKeyExchange.SupportsPostQuantum(bundle));
        Guid transferId = await SendAsync(alice, bundle, source);

        // Version 1 header: what NOX 3.7 reads, opened here with the unchanged X3DH code of 3.7.
        TransferDetailResponse detail = await bob.Api.GetTransferDetailAsync(transferId);
        Assert.Equal(1, TransferKeyExchange.HeaderVersion(detail.X3dhHeader));
        X3dhMessageHeader header = new X3dhHeaderJsonSerializer().Deserialize(detail.X3dhHeader);
        UserKeyPayload vault = bob.Vault.Vault;
        var x3dh = new X3dhService(new KeyPairService(), new HkdfService());
        X3dhSecretResult secret = x3dh.CreateRecipientSecret(new X3dhRecipientSecretInput(
            bob.Username, vault.X25519IdentityPrivateKey, vault.SignedPreKey!.PrivateKey, vault.SignedPreKey.KeyId,
            vault.OneTimePreKeys.Single(key => key.KeyId == header.RecipientOneTimePreKeyId).PrivateKey, header.RecipientOneTimePreKeyId, header));
        FileDerivedKeys keys = new FileKeyDerivationService(new HkdfService()).DeriveFileKeys(secret.RootKey, header.TransferContextId, 0);
        FileMetadata metadata = new FileMetadataProtector(new AesGcmSymmetricService()).Unprotect(detail.Files.Single().FileHeader, keys.MetadataKey);
        Assert.Equal("foto.jpg", metadata.OriginalFileName);

        Assert.Equal(Hash(source), Hash(await ReceiveAsync(bob, transferId)));
    }

    [Fact]
    public async Task TransfersSentBeforePhase9AreStillDownloaded()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        string source = NewFile("vecchio.zip", 10_000);
        int kemKeys = bob.Vault.Vault.KemOneTimePreKeys.Count;

        // NOX 3.7, and NOX 4.0 before PQXDH file transfers, asked for the bundle without pq.
        Guid transferId = await SendAsync(alice, await alice.Api.GetPreKeyBundleAsync(bob.Username, pq: false), source);
        Assert.Equal(1, TransferKeyExchange.HeaderVersion((await bob.Api.GetTransferDetailAsync(transferId)).X3dhHeader));

        Assert.Equal(Hash(source), Hash(await ReceiveAsync(bob, transferId)));
        Assert.Equal(kemKeys, bob.Vault.Vault.KemOneTimePreKeys.Count);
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
