using System.Security.Cryptography;
using Client.Core.Chat;
using Microsoft.EntityFrameworkCore;

namespace Client.Core.Tests;

/// <summary>Previews of photos and videos: made by the sender, inside the encrypted message, checked by the recipient.</summary>
[Collection("chat")]
public class ChatThumbnailTests(ChatTestServer server)
{
    private static byte[] FakeJpeg(int length)
    {
        byte[] jpeg = RandomNumberGenerator.GetBytes(length);
        jpeg[0] = 0xFF; jpeg[1] = 0xD8; jpeg[2] = 0xFF;
        return jpeg;
    }

    private string NewFile(string name, int length = 5_000)
    {
        string folder = Path.Combine(server.DataDirectory, "thumbs-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(folder);
        string path = Path.Combine(folder, name);
        File.WriteAllBytes(path, RandomNumberGenerator.GetBytes(length));
        return path;
    }

    private static async Task<T> WithProvider<T>(Func<string, string, byte[]?> provider, Func<Task<T>> action)
    {
        ChatThumbnails.Provider = provider;
        try { return await action(); }
        finally { ChatThumbnails.Provider = null; }
    }

    [Fact]
    public async Task PhotoPreviewReachesTheRecipientEncrypted()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        byte[] preview = FakeJpeg(ChatThumbnails.MaximumBytes); // the largest accepted
        var asked = new List<(string Path, string Kind)>();

        ChatMessage sent = await WithProvider((path, kind) => { asked.Add((path, kind)); return preview; },
            () => alice.Chat.SendFilesAsync(bob.Username, [NewFile("vacanze al mare con un nome piuttosto lungo.JPG")]));
        Assert.Equal(ChatMessageStatus.Sent, sent.Status);
        Assert.Equal("image", Assert.Single(asked).Kind);
        Assert.Equal(preview, sent.Attachment!.Thumbnail);
        Assert.True(ChatBubble.For(sent).HasThumbnail);

        // The server only holds ciphertext: the preview bytes are not in it.
        byte[] stored = server.WithDb(db => db.ChatMessages.AsNoTracking().Single(m => m.Id == sent.ServerId).Ciphertext);
        Assert.Equal(-1, stored.AsSpan().IndexOf(preview.AsSpan(3, 64)));

        await bob.Chat.ReceivePendingAsync();
        ChatMessage received = Assert.Single(bob.Store.Find(alice.Username)!.Messages);
        Assert.Equal(preview, received.Attachment!.Thumbnail);
        Assert.Equal("image", received.Attachment.MediaKind);
        ChatBubble bubble = ChatBubble.For(received);
        Assert.True(bubble.HasThumbnail);
        Assert.False(bubble.IsVideo);
        Assert.True(bubble.CanDownload);
    }

    [Fact]
    public async Task VideoPreviewIsMarkedAsVideo()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        await WithProvider((_, kind) => kind == "video" ? FakeJpeg(900) : null,
            () => alice.Chat.SendFilesAsync(bob.Username, [NewFile("clip.mp4")]));
        await bob.Chat.ReceivePendingAsync();
        ChatMessage received = Assert.Single(bob.Store.Find(alice.Username)!.Messages);
        Assert.Equal("video", received.Attachment!.MediaKind);
        Assert.True(ChatBubble.For(received).IsVideo);
    }

    [Fact]
    public async Task NoPreviewForOtherFilesOrWhenItFails()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        int calls = 0;
        ChatMessage document = await WithProvider((_, _) => { calls++; return FakeJpeg(500); },
            () => alice.Chat.SendFilesAsync(bob.Username, [NewFile("contratto.pdf")]));
        Assert.Equal(0, calls);
        Assert.Null(document.Attachment!.Thumbnail);

        // A failing or oversized preview never blocks the photo itself.
        ChatMessage broken = await WithProvider((_, _) => throw new IOException("decoder"),
            () => alice.Chat.SendFilesAsync(bob.Username, [NewFile("rotta.png")]));
        ChatMessage huge = await WithProvider((_, _) => FakeJpeg(ChatThumbnails.MaximumBytes + 1),
            () => alice.Chat.SendFilesAsync(bob.Username, [NewFile("enorme.jpg")]));
        Assert.All(new[] { broken, huge }, message =>
        {
            Assert.Equal(ChatMessageStatus.Sent, message.Status);
            Assert.Null(message.Attachment!.Thumbnail);
        });

        await bob.Chat.ReceivePendingAsync();
        Assert.All(bob.Store.Find(alice.Username)!.Messages, message => Assert.Null(message.Attachment!.Thumbnail));
    }

    [Fact]
    public void OnlySmallJpegFilesAreAccepted()
    {
        Assert.True(ChatThumbnails.IsValid(FakeJpeg(100)));
        Assert.False(ChatThumbnails.IsValid(null));
        Assert.False(ChatThumbnails.IsValid(FakeJpeg(ChatThumbnails.MaximumBytes + 1)));
        Assert.False(ChatThumbnails.IsValid([0x89, 0x50, 0x4E, 0x47, 0x0D])); // PNG
        Assert.Equal("image", ChatThumbnails.MediaKindOf("IMG_0001.HEIC"));
        Assert.Equal("video", ChatThumbnails.MediaKindOf("film.mov"));
        Assert.Null(ChatThumbnails.MediaKindOf("note.txt"));
    }

    [Fact]
    public void PreviewIsKeptInTheLocalArchive()
    {
        string folder = Path.Combine(server.DataDirectory, "store-" + Guid.NewGuid().ToString("N"));
        string file = Path.Combine(folder, "a.noxchat");
        byte[] key = RandomNumberGenerator.GetBytes(32);
        byte[] preview = FakeJpeg(3_000);
        var message = new ChatMessage
        {
            LocalId = Guid.NewGuid(), Conversation = "bob", Direction = ChatDirection.Incoming, Kind = ChatMessageKind.File,
            SentAtUtc = DateTime.UtcNow, Status = ChatMessageStatus.Received,
            Attachment = new ChatAttachment { TransferId = Guid.NewGuid(), FileName = "foto.jpg", Size = 10, Thumbnail = preview, MediaKind = "image" }
        };
        using (ChatStore store = ChatStore.Open(file, ChatStore.DeriveStoreKey(key)))
        {
            store.SaveConversation(new ChatConversation { Username = "bob", DisplayName = "bob", CreatedAtUtc = DateTime.UtcNow });
            store.AddMessage(message);
        }
        using ChatStore reopened = ChatStore.Open(file, ChatStore.DeriveStoreKey(key));
        ChatAttachment attachment = reopened.Find("bob")!.Messages.Single().Attachment!;
        Assert.Equal(preview, attachment.Thumbnail);
        Assert.Equal("image", attachment.MediaKind);
    }
}
