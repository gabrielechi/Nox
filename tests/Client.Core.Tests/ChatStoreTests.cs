using System.Security.Cryptography;
using System.Text;
using Client.Core.Chat;

namespace Client.Core.Tests;

public sealed class ChatStoreTests : IDisposable
{
    private readonly string _directory = Path.Combine(Path.GetTempPath(), "nox-chatstore-" + Guid.NewGuid().ToString("N"));
    private readonly byte[] _key = ChatStore.DeriveStoreKey(RandomNumberGenerator.GetBytes(32));

    private string PathFor(string name) => Path.Combine(_directory, name + ChatStore.FileExtension);

    private static ChatMessage Text(string conversation, string text, DateTime? at = null, ChatDirection direction = ChatDirection.Incoming, Guid? serverId = null) => new()
    {
        LocalId = Guid.NewGuid(),
        ServerId = serverId,
        Conversation = conversation,
        Direction = direction,
        Kind = ChatMessageKind.Text,
        Text = text,
        SentAtUtc = at ?? DateTime.UtcNow,
        Status = direction == ChatDirection.Incoming ? ChatMessageStatus.Received : ChatMessageStatus.Sent
    };

    [Fact]
    public void ReverificationIsPersisted()
    {
        string path = PathFor("reverify");
        using (var store = ChatStore.Open(path, _key))
        {
            ChatConversation bob = store.EnsureConversation("bob", verified: false);
            bob.NeedsReverification = true;
            store.SaveConversation(bob);
        }
        using (var store = ChatStore.Open(path, _key))
        {
            ChatConversation bob = Assert.Single(store.Conversations);
            Assert.True(bob.NeedsReverification);
            Assert.True(bob.AwaitsVerification);
            bob.NeedsReverification = false;
            store.SaveConversation(bob);
        }
        using (var store = ChatStore.Open(path, _key))
            Assert.False(Assert.Single(store.Conversations).NeedsReverification);
    }

    [Fact]
    public void WritesAndReadsBack()
    {
        string path = PathFor("a");
        Guid serverId = Guid.NewGuid();
        ChatMessage first;
        using (var store = ChatStore.Open(path, _key))
        {
            store.EnsureConversation("Bob", verified: true);
            first = Text("bob", "ciao", DateTime.UtcNow.AddMinutes(-1), serverId: serverId);
            store.AddMessage(first);
            ChatMessage second = Text("bob", "come stai?", direction: ChatDirection.Outgoing);
            second.Status = ChatMessageStatus.Sending;
            store.AddMessage(second);
            ChatMessage stored = store.FindMessage(second.LocalId)!;
            stored.Status = ChatMessageStatus.Sent;
            store.UpdateMessage(stored);
            store.MarkRead("bob", first.LocalId);
        }

        using (var store = ChatStore.Open(path, _key))
        {
            ChatConversation bob = Assert.Single(store.Conversations);
            Assert.Equal("Bob", bob.Username);
            Assert.True(bob.Verified);
            Assert.Equal(["ciao", "come stai?"], bob.Messages.Select(m => m.Text));
            Assert.Equal(ChatMessageStatus.Sent, bob.Messages[1].Status);
            Assert.Equal(first.LocalId, bob.LastReadMessageId);
            Assert.Equal(0, bob.UnreadCount);
            Assert.True(store.HasServerMessage(serverId));
            Assert.NotNull(store.Find("BOB")); // case-insensitive
        }
    }

    [Fact]
    public void FileContainsNoPlaintext()
    {
        string path = PathFor("plain");
        using (var store = ChatStore.Open(path, _key))
        {
            store.EnsureConversation("bob");
            store.AddMessage(Text("bob", "segretissimo-12345"));
        }

        byte[] bytes = File.ReadAllBytes(path);
        Assert.Equal("NOXCHAT1", Encoding.ASCII.GetString(bytes, 0, 8));
        Assert.DoesNotContain("segretissimo", Encoding.UTF8.GetString(bytes));
        Assert.DoesNotContain("bob", Encoding.UTF8.GetString(bytes));
    }

    [Fact]
    public void TruncatedLastRecordIsIgnoredAndAppendingWorks()
    {
        string path = PathFor("crash");
        using (var store = ChatStore.Open(path, _key))
        {
            store.EnsureConversation("bob");
            store.AddMessage(Text("bob", "uno"));
            store.AddMessage(Text("bob", "due"));
        }

        // Crash while writing the last record: half of it reached the disk.
        long length = new FileInfo(path).Length;
        using (var file = new FileStream(path, FileMode.Open))
            file.SetLength(length - 20);

        using (var store = ChatStore.Open(path, _key))
        {
            Assert.Equal(["uno"], store.Find("bob")!.Messages.Select(m => m.Text));
            store.AddMessage(Text("bob", "tre"));
        }

        using (var store = ChatStore.Open(path, _key))
            Assert.Equal(["uno", "tre"], store.Find("bob")!.Messages.Select(m => m.Text));
    }

    [Fact]
    public void WrongKeyIsRecognised()
    {
        string path = PathFor("key");
        using (ChatStore.Open(path, _key)) { }
        byte[] otherKey = ChatStore.DeriveStoreKey(RandomNumberGenerator.GetBytes(32));
        Assert.Throws<ChatStoreKeyException>(() => ChatStore.Open(path, otherKey));
    }

    [Fact]
    public void ArchiveOfAnotherKeyIsSetAsideAndANewOneStarts()
    {
        string path = PathFor("alice");
        using (var store = ChatStore.Open(path, _key))
            store.AddMessage(Text("bob", "old history"));
        byte[] oldBytes = File.ReadAllBytes(path);
        byte[] newKey = ChatStore.DeriveStoreKey(RandomNumberGenerator.GetBytes(32));
        Assert.Throws<ChatStoreKeyException>(() => ChatStore.Open(path, newKey));

        var now = new DateTime(2026, 12, 7, 15, 30, 0, DateTimeKind.Utc);
        string old = ChatStore.SetAside(path, now);
        Assert.Equal(PathFor("alice.old-20261207-153000"), old);
        Assert.False(File.Exists(path));
        Assert.Equal(oldBytes, File.ReadAllBytes(old));

        using (var store = ChatStore.Open(path, newKey))
            Assert.Empty(store.Conversations);
        using (var store = ChatStore.Open(old, _key))
            Assert.Equal("old history", Assert.Single(store.Find("bob")!.Messages).Text);

        // A second reset in the same second does not overwrite the first old archive.
        File.Delete(path);
        File.Copy(old, path);
        Assert.Equal(PathFor("alice.old-20261207-153000-2"), ChatStore.SetAside(path, now));
        Assert.True(File.Exists(old));
    }

    [Fact]
    public void NotAnArchiveIsRejected()
    {
        string path = PathFor("bad");
        Directory.CreateDirectory(_directory);
        File.WriteAllText(path, "this is not a chat archive at all");
        Assert.Throws<ChatStoreFormatException>(() => ChatStore.Open(path, _key));
    }

    [Fact]
    public void CompactionKeepsTheStateAndShrinksTheFile()
    {
        string path = PathFor("compact");
        ChatMessage kept;
        using (var store = ChatStore.Open(path, _key))
        {
            store.EnsureConversation("bob");
            kept = Text("bob", "resta");
            store.AddMessage(kept);
            ChatMessage stored = store.FindMessage(kept.LocalId)!;
            // Many status changes: obsolete records pile up and trigger the automatic compaction.
            for (int i = 0; i < 1200; i++)
            {
                stored.Status = i % 2 == 0 ? ChatMessageStatus.Received : ChatMessageStatus.Downloaded;
                store.UpdateMessage(stored);
            }
            Assert.True(store.FileSize < 300_000, store.FileSize.ToString()); // without compaction: about 450 KB
            store.Compact();
        }

        using (var store = ChatStore.Open(path, _key))
        {
            ChatMessage message = Assert.Single(store.Find("bob")!.Messages);
            Assert.Equal(kept.LocalId, message.LocalId);
            Assert.Equal(ChatMessageStatus.Downloaded, message.Status);
            store.AddMessage(Text("bob", "dopo la compattazione"));
        }

        using (var store = ChatStore.Open(path, _key))
            Assert.Equal(2, store.Find("bob")!.Messages.Count);
    }

    [Fact]
    public void ExportImportMergesWithoutDuplicates()
    {
        string devicePath = PathFor("device"), otherPath = PathFor("other"), exported = Path.Combine(_directory, "export" + ChatStore.FileExtension);
        ChatMessage shared = Text("bob", "in entrambi", DateTime.UtcNow.AddMinutes(-5));
        using (var device = ChatStore.Open(devicePath, _key))
        {
            device.EnsureConversation("bob");
            device.AddMessage(shared);
            device.EnsureConversation("carol");
            device.AddMessage(Text("carol", "solo nell'export"));
            device.ExportTo(exported);
        }

        using var other = ChatStore.Open(otherPath, _key);
        other.EnsureConversation("bob");
        other.AddMessage(shared.Clone());
        other.AddMessage(Text("bob", "solo qui"));

        ChatImportResult result = other.Import(exported);
        Assert.Equal(1, result.Conversations);
        Assert.Equal(1, result.Messages);
        Assert.True(File.Exists(result.BackupPath));
        Assert.Equal(2, other.Find("bob")!.Messages.Count);
        Assert.Equal("solo nell'export", Assert.Single(other.Find("carol")!.Messages).Text);

        // A second import adds nothing.
        Assert.Equal(0, other.Import(exported).Messages);
    }

    [Fact]
    public void ImportOfAnotherAccountFails()
    {
        string mine = PathFor("mine"), theirs = PathFor("theirs");
        using (var store = ChatStore.Open(theirs, ChatStore.DeriveStoreKey(RandomNumberGenerator.GetBytes(32))))
            store.EnsureConversation("x");
        using var own = ChatStore.Open(mine, _key);
        Assert.Throws<ChatStoreKeyException>(() => own.Import(theirs));
        Assert.Empty(own.Conversations);
    }

    [Fact]
    public void ClearDeleteAndSeenIds()
    {
        string path = PathFor("ops");
        Guid seen = Guid.NewGuid();
        using (var store = ChatStore.Open(path, _key))
        {
            store.EnsureConversation("bob");
            store.EnsureConversation("carol");
            store.AddMessage(Text("bob", "1"));
            ChatMessage two = Text("carol", "2");
            store.AddMessage(two);
            store.AddMessage(Text("carol", "3"));
            store.ClearConversation("bob");
            store.DeleteMessage(two.LocalId);
            store.MarkServerMessageSeen(seen);
            store.EnsureConversation("dave");
            store.DeleteConversation("dave");
        }

        using (var store = ChatStore.Open(path, _key))
        {
            Assert.Empty(store.Find("bob")!.Messages);
            Assert.Equal(["3"], store.Find("carol")!.Messages.Select(m => m.Text));
            Assert.Null(store.Find("dave"));
            Assert.True(store.HasServerMessage(seen));
        }
    }

    [Fact]
    public void OutgoingServerIdsAreNotTreatedAsReceived()
    {
        // A message to oneself comes back from the server with the same id: it must still be processed.
        using var store = ChatStore.Open(PathFor("self"), _key);
        Guid serverId = Guid.NewGuid();
        store.AddMessage(Text("me", "to myself", direction: ChatDirection.Outgoing, serverId: serverId));
        Assert.False(store.HasServerMessage(serverId));
    }

    [Fact]
    public void ReplyStaysBelowAMessageFromADeviceWithTheClockAhead()
    {
        // Bob's clock is 3 minutes ahead: his message says it was sent "in the future". The reply written a few
        // seconds after its arrival must stay below it, also after reopening the archive.
        string path = PathFor("ahead");
        DateTime arrived = DateTime.UtcNow.AddSeconds(-10);
        ChatMessage incoming = Text("bob", "domanda", arrived.AddMinutes(3));
        incoming.ReceivedAtUtc = arrived;
        ChatMessage reply = Text("bob", "risposta", arrived.AddSeconds(5), ChatDirection.Outgoing);
        using (var store = ChatStore.Open(path, _key))
        {
            store.EnsureConversation("bob");
            store.AddMessage(incoming);
            store.AddMessage(reply);
            Assert.Equal(["domanda", "risposta"], store.Find("bob")!.Messages.Select(m => m.Text));
        }

        using (var store = ChatStore.Open(path, _key))
        {
            ChatConversation bob = store.Find("bob")!;
            Assert.Equal(["domanda", "risposta"], bob.Messages.Select(m => m.Text));
            Assert.Equal(reply.SentAtUtc, bob.LastActivityUtc);
            // The time shown is never later than the arrival on this device.
            Assert.Equal(arrived, bob.Messages[0].ShownAtUtc);
            Assert.Equal(reply.SentAtUtc, bob.Messages[1].ShownAtUtc);
        }
    }

    [Fact]
    public void AnswerFromADeviceWithTheClockBehindStaysBelowTheQuestion()
    {
        // Bob's clock is 2 minutes behind: his answer says it was sent before the question it answers.
        string path = PathFor("behind");
        DateTime asked = DateTime.UtcNow.AddSeconds(-30);
        ChatMessage question = Text("bob", "domanda", asked, ChatDirection.Outgoing);
        ChatMessage answer = Text("bob", "risposta", asked.AddMinutes(-2).AddSeconds(20));
        answer.ReceivedAtUtc = asked.AddSeconds(20);
        using (var store = ChatStore.Open(path, _key))
        {
            store.EnsureConversation("bob");
            store.AddMessage(question);
            store.AddMessage(answer);
        }

        using (var store = ChatStore.Open(path, _key))
        {
            ChatConversation bob = store.Find("bob")!;
            Assert.Equal(["domanda", "risposta"], bob.Messages.Select(m => m.Text));
            // The bubbles follow the same order.
            List<ChatBubble> bubbles = ChatTimeline.Build(bob.Messages);
            Assert.Equal([question.LocalId, answer.LocalId], bubbles.Where(b => b.IsMessage).Select(b => b.LocalId));
        }
    }

    [Fact]
    public void DefaultPathUsesServerAndUsername()
    {
        string path = ChatStore.DefaultPath("http://localhost:5000", "Alice", _directory);
        Assert.Equal(Path.Combine(_directory, "NOX", "Chats", "localhost_5000", "alice.noxchat"), path);
        Assert.EndsWith(Path.Combine("srv2.noxft.it", "bob.noxchat"), ChatStore.DefaultPath("https://srv2.noxft.it", "bob", _directory));
    }

    public void Dispose()
    {
        try { Directory.Delete(_directory, recursive: true); } catch (IOException) { }
    }
}
