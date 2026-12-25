using System.Security.Cryptography;
using Client.Core.Chat;
using Shared.DTO.Transfers;

namespace Client.Core.Tests;

/// <summary>Photos and videos of the chat: NOX's encrypted media folder, the automatic download, the viewer's gallery.</summary>
[Collection("chat")]
public sealed class ChatMediaTests(ChatTestServer server)
{
    private async Task<(TestDevice Alice, TestDevice Bob)> PairAsync(bool verified = true)
    {
        TestDevice alice = await TestDevice.RegisterAsync(server, "alice"), bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        if (verified) await bob.TrustAsync(alice);
        return (alice, bob);
    }

    private string NewFile(string name, int size, out byte[] content)
    {
        string folder = Path.Combine(server.DataDirectory, "sources", Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(folder);
        content = RandomNumberGenerator.GetBytes(size);
        string path = Path.Combine(folder, name);
        File.WriteAllBytes(path, content);
        return path;
    }

    private static string[] StoredFiles(TestDevice device) => Directory.Exists(device.Media.DirectoryPath)
        ? Directory.GetFiles(device.Media.DirectoryPath, "*", SearchOption.AllDirectories) : [];

    private static ChatMessage Last(TestDevice device, TestDevice other) => device.Store.Find(other.Username)!.Messages[^1];

    [Fact]
    public async Task A_photo_is_kept_encrypted_in_the_folder_of_its_conversation()
    {
        var (alice, bob) = await PairAsync();
        await using var _ = alice; await using var __ = bob;
        string photo = NewFile("vacanze.jpg", 2_500_000, out byte[] content); // three chunks
        await alice.Chat.SendFilesAsync(bob.Username, [photo]);
        await bob.Chat.ReceivePendingAsync();
        Guid id = Last(bob, alice).LocalId;
        await bob.Chat.DownloadMediaAsync(id);

        ChatMessage message = Last(bob, alice);
        Assert.Equal(ChatMessageStatus.Downloaded, message.Status);
        Assert.Null(message.Attachment!.LocalPath);
        ChatMediaFile file = Assert.Single(message.Attachment.Media!);
        Assert.Equal("vacanze.jpg", file.FileName);
        Assert.Equal(content.Length, file.Size);

        string stored = Assert.Single(StoredFiles(bob));
        Assert.Equal(bob.Media.FolderName(alice.Username), Path.GetFileName(Path.GetDirectoryName(stored)));
        Assert.DoesNotContain(alice.Username, stored[bob.Media.DirectoryPath.Length..], StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("vacanze", stored);
        Assert.True(File.ReadAllBytes(stored).AsSpan().IndexOf(content.AsSpan(1000, 64)) < 0, "clear text on the disk");
        Assert.Equal(content, await bob.Media.ReadAsync(file));
        Assert.Equal((1, new FileInfo(stored).Length), bob.Media.Usage());

        ChatBubble bubble = ChatBubble.For(message);
        Assert.True(bubble is { IsMedia: true, IsSaved: true, HasFolder: false });
        // The one-time keys are used up: the server has nothing left to give.
        await Assert.ThrowsAsync<InvalidOperationException>(() => bob.Chat.DownloadMediaAsync(id));
    }

    [Fact]
    public async Task The_archive_finds_the_files_again_after_a_restart()
    {
        var (alice, bob) = await PairAsync();
        await using var _ = alice;
        await alice.Chat.SendFilesAsync(bob.Username, [NewFile("a.png", 5000, out byte[] first), NewFile("b.mp4", 70_000, out byte[] second)]);
        await bob.Chat.ReceivePendingAsync();
        await bob.Chat.DownloadMediaAsync(Last(bob, alice).LocalId);
        bob.Store.Compact();
        await bob.DisposeAsync();

        await using TestDevice again = await TestDevice.SignInAsync(server, bob.Username, "device1");
        List<ChatMediaItem> gallery = ChatMedia.Gallery(again.Store.Find(alice.Username)!, again.Media);
        Assert.Equal(["a.png", "b.mp4"], gallery.Select(item => item.File.FileName));
        Assert.Equal(["image", "video"], gallery.Select(item => item.Kind));
        Assert.Equal(first, await again.Media.ReadAsync(gallery[0].File));
        Assert.Equal(second, await again.Media.ReadAsync(gallery[1].File));
    }

    [Fact]
    public async Task Automatic_download_takes_only_photos_and_videos_and_only_when_on()
    {
        var (alice, bob) = await PairAsync();
        await using var _ = alice; await using var __ = bob;
        await alice.Chat.SendFilesAsync(bob.Username, [NewFile("uno.jpg", 3000, out var _)]);
        await alice.Chat.SendFilesAsync(bob.Username, [NewFile("contratto.pdf", 3000, out var _)]);
        await alice.Chat.SendFilesAsync(bob.Username, [NewFile("due.mov", 3000, out var _)]);
        await bob.Chat.ReceivePendingAsync();
        await bob.Chat.DownloadPendingMediaAsync();
        Assert.All(bob.Store.Find(alice.Username)!.Messages, message => Assert.Equal(ChatMessageStatus.Received, message.Status));

        var states = new List<bool>();
        bob.Chat.DownloadStateChanged += (_, message) => states.Add(bob.Chat.IsDownloading(message.LocalId));
        bob.Chat.AutoDownloadMedia = true;
        await bob.Chat.DownloadPendingMediaAsync();
        Assert.Equal([ChatMessageStatus.Downloaded, ChatMessageStatus.Received, ChatMessageStatus.Downloaded],
            bob.Store.Find(alice.Username)!.Messages.Select(message => message.Status));
        Assert.Equal([true, false, true, false], states);
        Assert.Equal(2, StoredFiles(bob).Length);
    }

    [Fact]
    public async Task Files_of_someone_not_verified_wait_for_the_fingerprint_check()
    {
        var (alice, bob) = await PairAsync(verified: false);
        await using var _ = alice; await using var __ = bob;
        bob.Chat.AutoDownloadMedia = true;
        await alice.Chat.SendFilesAsync(bob.Username, [NewFile("sconosciuto.jpg", 3000, out var _)]);
        await bob.Chat.ReceivePendingAsync();
        await bob.Chat.DownloadPendingMediaAsync();
        Assert.Equal(ChatMessageStatus.Received, Last(bob, alice).Status);
        Assert.Empty(StoredFiles(bob));

        await bob.Chat.AcceptUnverifiedIdentityAsync(alice.Username);
        for (int i = 0; i < 100 && Last(bob, alice).Status != ChatMessageStatus.Downloaded; i++) await Task.Delay(50);
        Assert.Equal(ChatMessageStatus.Downloaded, Last(bob, alice).Status);
    }

    [Fact]
    public async Task Clearing_or_deleting_a_conversation_deletes_what_NOX_kept_but_not_the_users_files()
    {
        var (alice, bob) = await PairAsync();
        await using var _ = alice; await using var __ = bob;
        string mine = NewFile("mia.jpg", 3000, out var _);
        await bob.Chat.SendFilesAsync(alice.Username, [mine]);
        await alice.Chat.SendFilesAsync(bob.Username, [NewFile("sua.jpg", 3000, out var _)]);
        await bob.Chat.ReceivePendingAsync();
        await bob.Chat.DownloadMediaAsync(Last(bob, alice).LocalId);
        Assert.Equal(["mia.jpg", "sua.jpg"], ChatMedia.Gallery(bob.Store.Find(alice.Username)!, bob.Media).Select(item => item.File.FileName));

        bob.Chat.ClearConversation(alice.Username);
        Assert.Empty(StoredFiles(bob));
        Assert.False(Directory.Exists(Path.Combine(bob.Media.DirectoryPath, bob.Media.FolderName(alice.Username))));
        Assert.True(File.Exists(mine));

        await alice.Chat.SendFilesAsync(bob.Username, [NewFile("altra.jpg", 3000, out var _)]);
        await bob.Chat.ReceivePendingAsync();
        await bob.Chat.DownloadMediaAsync(Last(bob, alice).LocalId);
        bob.Chat.DeleteConversation(alice.Username);
        Assert.Null(bob.Store.Find(alice.Username));
        Assert.Empty(StoredFiles(bob));
    }

    [Fact]
    public async Task A_conversation_cleared_during_the_download_leaves_no_file()
    {
        var (alice, bob) = await PairAsync();
        await using var _ = alice; await using var __ = bob;
        await alice.Chat.SendFilesAsync(bob.Username, [NewFile("lenta.jpg", 3_000_000, out var _)]);
        await bob.Chat.ReceivePendingAsync();
        Task download = bob.Chat.DownloadMediaAsync(Last(bob, alice).LocalId);
        bob.Chat.ClearConversation(alice.Username);
        await download;
        Assert.Empty(StoredFiles(bob));
    }

    [Fact]
    public async Task A_file_changed_on_the_server_is_refused_and_leaves_nothing()
    {
        var (alice, bob) = await PairAsync();
        await using var _ = alice; await using var __ = bob;
        await alice.Chat.SendFilesAsync(bob.Username, [NewFile("foto.jpg", 50_000, out var _)]);
        await bob.Chat.ReceivePendingAsync();
        ChatMessage message = Last(bob, alice);
        string blob = Directory.GetFiles(server.DataDirectory, "*", SearchOption.AllDirectories)
            .Where(path => !path.Contains("clients") && !path.Contains("sources") && new FileInfo(path).Length == TransferLength(50_000))
            .MaxBy(File.GetLastWriteTimeUtc)!;
        byte[] bytes = File.ReadAllBytes(blob);
        bytes[25_000] ^= 1;
        File.WriteAllBytes(blob, bytes);

        ChatMessage? refused = null;
        bob.Chat.TamperedMediaRefused += (_, tampered) => refused = tampered;
        bob.Chat.AutoDownloadMedia = true;
        await bob.Chat.DownloadPendingMediaAsync();
        Assert.Equal(message.LocalId, refused?.LocalId);
        Assert.Null(message.Attachment!.Media);
        Assert.Empty(StoredFiles(bob));
    }

    private static long TransferLength(long size) => Client.Core.Services.TransferProgress.CiphertextLength(size);

    [Fact]
    public async Task A_video_is_in_clear_only_while_it_plays()
    {
        var (alice, bob) = await PairAsync();
        await using var _ = alice; await using var __ = bob;
        await alice.Chat.SendFilesAsync(bob.Username, [NewFile("clip.MP4", 1_500_000, out byte[] content)]);
        await bob.Chat.ReceivePendingAsync();
        await bob.Chat.DownloadMediaAsync(Last(bob, alice).LocalId);
        ChatMediaFile file = Last(bob, alice).Attachment!.Media![0];

        string playing = await bob.Media.OpenForPlaybackAsync(file);
        Assert.EndsWith(".mp4", playing);
        Assert.Equal(content, File.ReadAllBytes(playing));
        if (!OperatingSystem.IsWindows())
            Assert.Equal(UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute, File.GetUnixFileMode(Path.GetDirectoryName(playing)!));
        Assert.True(bob.Media.ClosePlayback(playing));
        Assert.False(File.Exists(playing));

        string crashed = await bob.Media.OpenForPlaybackAsync(file);
        bob.Media.DeleteLeftovers();
        Assert.False(File.Exists(crashed));
        Assert.True(bob.Media.Exists(file));
    }

    [Fact]
    public async Task A_copy_can_be_saved_anywhere_also_over_the_original()
    {
        var (alice, bob) = await PairAsync();
        await using var _ = alice; await using var __ = bob;
        string original = NewFile("foto.jpg", 9000, out byte[] content);
        await alice.Chat.SendFilesAsync(bob.Username, [original]);
        await bob.Chat.ReceivePendingAsync();
        await bob.Chat.DownloadMediaAsync(Last(bob, alice).LocalId);
        string target = Path.Combine(Path.GetDirectoryName(original)!, "copia.jpg");
        File.WriteAllText(target, "old");
        await bob.Media.CopyToAsync(Last(bob, alice).Attachment!.Media![0], target);
        Assert.Equal(content, File.ReadAllBytes(target));

        ChatMediaFile sent = Last(alice, bob).Attachment!.Media![0];
        Assert.Equal(original, sent.LocalPath);
        await alice.Media.CopyToAsync(sent, original);
        Assert.Equal(content, File.ReadAllBytes(original));
        Assert.Equal(original, await alice.Media.OpenForPlaybackAsync(sent));
        Assert.True(alice.Media.ClosePlayback(original));
        Assert.True(File.Exists(original), "a file of the user is never deleted");
    }

    [Fact]
    public void Stored_names_never_lead_out_of_the_media_folder()
    {
        var store = new ChatMediaStore(Path.Combine(server.DataDirectory, "names"), new byte[32]);
        string outside = NewFile("x.noxmedia", 10, out var _);
        foreach (string name in new[] { "../" + Path.GetFileName(outside), outside, new string('a', 32) + "/../../x.noxmedia", "" })
        {
            var file = new ChatMediaFile { FileName = "x.jpg", StoredName = name, Key = new byte[32] };
            Assert.False(store.Exists(file));
            store.Delete([file]);
        }
        Assert.True(File.Exists(outside));
        Assert.Equal(store.FolderName("Alice"), store.FolderName(" alice "));
        Assert.NotEqual(store.FolderName("alice"), new ChatMediaStore("x", RandomNumberGenerator.GetBytes(32)).FolderName("alice"));
    }

    [Fact]
    public void Photos_saved_by_an_earlier_version_open_in_the_viewer()
    {
        string old = NewFile("vecchia.jpg", 100, out var _);
        var store = new ChatMediaStore(Path.Combine(server.DataDirectory, "old"), new byte[32]);
        var conversation = new ChatConversation { Username = "carla" };
        ChatMessage Message(string name, string? path) => new()
        {
            LocalId = Guid.NewGuid(), Conversation = "carla", Kind = ChatMessageKind.File, Status = ChatMessageStatus.Downloaded,
            Attachment = new ChatAttachment { FileName = name, LocalPath = path, Size = 100 }
        };
        conversation.Messages.Add(Message("vecchia.jpg", old));
        conversation.Messages.Add(Message("sparita.jpg", old + ".gone"));
        conversation.Messages.Add(Message("documento.pdf", old));
        conversation.Messages.Add(Message("mai scaricata.jpg", null));
        Assert.Equal(old, Assert.Single(ChatMedia.Gallery(conversation, store)).File.LocalPath);
    }

    [Theory]
    [InlineData("a.JPG", "image"), InlineData("a.heic", "image"), InlineData("a.m4v", "video"), InlineData("a.mkv", "video")]
    [InlineData("a.svg", null), InlineData("a.pdf", null), InlineData("jpg", null)]
    public void Kinds(string name, string? kind) => Assert.Equal(kind, ChatMedia.KindOf(name));

    [Fact]
    public void The_zoom_keeps_the_point_under_the_pointer_and_the_photo_in_view()
    {
        var zoom = new ViewerZoom();
        zoom.SetSizes(1000, 600, 800, 600);
        zoom.MoveBy(50, 50);
        Assert.Equal((0.0, 0.0), (zoom.X, zoom.Y)); // nothing to move to
        zoom.ZoomTo(4, 100, 50);
        Assert.Equal(-300, zoom.X, 6); // the point at (100, 50) is still there: 100 = X + 4 * 100
        Assert.Equal(-150, zoom.Y, 6);
        zoom.MoveBy(-10000, 0);
        Assert.Equal(-(800 * 4 - 1000) / 2.0, zoom.X, 6);
        zoom.ZoomBy(100);
        Assert.Equal(ViewerZoom.Maximum, zoom.Zoom, 6);
        zoom.Toggle(0, 0);
        Assert.False(zoom.IsZoomed);
        Assert.Equal((0.0, 0.0), (zoom.X, zoom.Y));
    }
}
