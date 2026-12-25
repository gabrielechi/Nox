using System.Security.Cryptography;
using Client.Core.Chat;
using Client.Core.Models;
using Client.Core.Services;
using CryptoEngine.Models;
using CryptoEngine.Services;
using Shared.DTO.Transfers;

namespace Client.Core.Tests;

/// <summary>
/// Transfers that are not chat attachments ("Send files") appear in the chat with the sender instead of a separate
/// inbox. NOX 5.0 accepts them only with hybrid signatures (header 3): those of NOX 3.x/4.x become a notice.
/// </summary>
[Collection("chat")]
public class InboxInChatTests(ChatTestServer server)
{
    private string NewFile(string name, int length)
    {
        string folder = Path.Combine(server.DataDirectory, "inbox-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(folder);
        string path = Path.Combine(folder, name);
        File.WriteAllBytes(path, RandomNumberGenerator.GetBytes(length));
        return path;
    }

    /// <summary>A transfer that is not a chat attachment, with the key agreement of NOX 5.0 (header 3).</summary>
    private static async Task<Guid> SendFilesAsync(TestDevice from, string to, params string[] paths)
    {
        var bundle = await TransferKeyExchange.GetBundleAsync(from.Api, to);
        return await SendFilesAsync(from, to, TransferKeyExchange.CreateSenderSecret(bundle, from.Username, from.Vault.Vault), paths);
    }

    private static async Task<Guid> SendFilesAsync(TestDevice from, string to, TransferSenderSecret secret, params string[] paths)
    {
        var fileKeys = new FileKeyDerivationService(new HkdfService());
        var protector = new FileMetadataProtector(new AesGcmSymmetricService());
        var content = new FileContentEncryptionService(new AesGcmSymmetricService());
        var encrypted = new List<(byte[] Header, byte[] Data)>();
        for (int index = 0; index < paths.Length; index++)
        {
            var file = new FileInfo(paths[index]);
            FileDerivedKeys keys = fileKeys.DeriveFileKeys(secret.RootKey, secret.ContextId, index);
            byte[] header = protector.Protect(new FileMetadata { OriginalFileName = file.Name, PlaintextLength = file.Length, LastModifiedUtc = file.LastWriteTimeUtc }, keys.MetadataKey);
            using var output = new MemoryStream();
            await using (var input = file.OpenRead())
                await content.EncryptAsync(input, output, keys.FileKey);
            encrypted.Add((header, output.ToArray()));
        }
        CreateTransferResponse created = await from.Api.CreateTransferAsync(new CreateTransferRequest
        {
            RecipientUsername = to,
            X3dhHeader = secret.SerializedHeader,
            Files = encrypted.Select((file, index) => new CreateTransferFileRequest { FileIndex = index, FileHeader = file.Header, CiphertextLength = file.Data.Length }).ToList()
        });
        for (int index = 0; index < encrypted.Count; index++)
            await from.Api.UploadTransferFileContentAsync(created.TransferId, created.Files.Single(f => f.FileIndex == index).FileId,
                new MemoryStream(encrypted[index].Data), encrypted[index].Data.Length);
        return created.TransferId;
    }

    [Fact]
    public async Task IncomingTransferBecomesAFileMessage()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        string source = NewFile("preventivo.pdf", 120_000);
        Guid transferId = await SendFilesAsync(alice, bob.Username, source);

        var notified = new List<ChatMessage>();
        bob.Chat.MessagesReceived += batch => notified.AddRange(batch.Select(entry => entry.Message));
        Assert.Equal(1, await bob.Chat.ReceiveTransfersAsync());
        Assert.Equal(0, await bob.Chat.ReceiveTransfersAsync()); // shown once, also before the download

        ChatConversation conversation = bob.Store.Find(alice.Username)!;
        ChatMessage message = Assert.Single(conversation.Messages);
        Assert.Equal(ChatMessageKind.File, message.Kind);
        Assert.Equal(ChatDirection.Incoming, message.Direction);
        Assert.Equal(ChatMessageStatus.Received, message.Status);
        Assert.Equal("preventivo.pdf", message.Attachment!.FileName);
        Assert.Equal(120_000, message.Attachment.Size);
        Assert.Equal(transferId, message.Attachment.TransferId);
        Assert.True(conversation.AwaitsVerification); // shown, but not trusted before the fingerprint check
        Assert.DoesNotContain(bob.Vault.Vault.TrustedContacts, contact => contact.Username == alice.Username);
        Assert.Single(notified);
        Assert.True(ChatBubble.For(message).CanDownload);

        string downloads = Path.Combine(bob.Folder, "dl-" + Guid.NewGuid().ToString("N")[..6]);
        Directory.CreateDirectory(downloads);
        IReadOnlyList<string> saved = await bob.Chat.DownloadAttachmentAsync(message.LocalId, downloads);
        Assert.Equal(SHA256.HashData(File.ReadAllBytes(source)), SHA256.HashData(File.ReadAllBytes(saved.Single())));
        Assert.Equal(ChatMessageStatus.Downloaded, message.Status);
        Assert.Empty(await bob.Api.GetInboxAsync());
        Assert.Equal(0, await bob.Chat.ReceiveTransfersAsync());
        Assert.Single(conversation.Messages);
    }

    [Fact]
    public async Task SeveralFilesAreOneBubble()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await SendFilesAsync(alice, bob.Username, NewFile("a.txt", 1_000), NewFile("b.txt", 2_000), NewFile("c.txt", 3_000));
        await bob.Chat.ReceiveTransfersAsync();
        ChatMessage message = Assert.Single(bob.Store.Find(alice.Username)!.Messages);
        Assert.Equal(3, message.Attachment!.FileCount);
        Assert.Equal(6_000, message.Attachment.Size);
        Assert.Equal("a.txt", message.Attachment.FileName);
    }

    [Fact]
    public async Task TransferFromAChangedIdentityIsHeld()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await bob.TrustAsync(alice);
        TrustedContact contact = bob.Vault.Vault.TrustedContacts.Single(c => c.Username == alice.Username);
        contact.X25519IdentityPublicKey = new KeyPairService().GenerateX25519KeyPair().PublicKey; // as if Alice reinstalled

        await SendFilesAsync(alice, bob.Username, NewFile("x.bin", 500));
        await bob.Chat.ReceiveTransfersAsync();
        ChatConversation conversation = bob.Store.Find(alice.Username)!;
        ChatMessage held = Assert.Single(conversation.Messages);
        Assert.Equal(ChatMessageStatus.Blocked, held.Status);
        Assert.NotNull(conversation.PendingIdentity);

        await bob.Chat.AcceptPendingIdentityAsync(alice.Username);
        Assert.Equal(ChatMessageStatus.Received, held.Status);
    }

    [Fact]
    public async Task SessionPicksUpTransfersOnTheSignal()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        string folder = Path.Combine(bob.Folder, "session-" + Guid.NewGuid().ToString("N")[..6]);
        await using ChatSession session = ChatSession.Start(bob.Api, bob.Vault, TestDevice.Password, bob.PreKeys, folder);
        await SendFilesAsync(alice, bob.Username, NewFile("dal-vecchio-nox.zip", 4_000));
        // The signal of the server may already have started the same work: then this call returns at once.
        await session.ReceiveAsync();
        for (int attempt = 0; attempt < 200 && session.Store.Find(alice.Username) is null; attempt++)
            await Task.Delay(50);
        Assert.Equal("dal-vecchio-nox.zip", session.Store.Find(alice.Username)!.Messages.Single().Attachment!.FileName);
    }

    [Theory]
    [InlineData(1)]
    [InlineData(2)]
    public async Task TransfersOfEarlierVersionsAskTheSenderToUpdate(int version)
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        TransferSenderSecret secret = version == 1
            ? await LegacySenders.X3dhTransferAsync(alice, bob.Username)
            : await LegacySenders.Nox4TransferAsync(alice, bob.Username);
        Assert.Equal(version, TransferKeyExchange.HeaderVersion(secret.SerializedHeader));
        await SendFilesAsync(alice, bob.Username, secret, NewFile("vecchio.zip", 1_000));

        await bob.Chat.ReceiveTransfersAsync();
        ChatMessage notice = Assert.Single(bob.Store.Find(alice.Username)!.Messages);
        Assert.Equal(ChatMessageKind.Notice, notice.Kind);
        Assert.Equal("ChatSenderMustUpdateNox", notice.NoticeKey);
        Assert.Null(notice.Attachment);
        Assert.Equal(0, await bob.Chat.ReceiveTransfersAsync()); // shown once
    }
}
