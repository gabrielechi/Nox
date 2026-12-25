using System.Security.Cryptography;
using System.Text;
using Client.Core.Chat;
using Client.Core.Services;
using CryptoEngine.Interfaces;
using CryptoEngine.Models;
using CryptoEngine.Services;
using Shared.DTO.Chat;

namespace Client.Core.Tests;

/// <summary>Replies that quote a message: the original is found on every device that has it, the extract covers the others.</summary>
[Collection("chat")]
public class ChatReplyTests(ChatTestServer server)
{
    private async Task<(TestDevice Alice, TestDevice Bob)> TrustedPairAsync()
    {
        TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        await bob.TrustAsync(alice);
        return (alice, bob);
    }

    private static ChatMessage Last(TestDevice device, TestDevice other) => device.Store.Find(other.Username)!.Messages[^1];

    private static ChatBubble LastBubble(TestDevice device, TestDevice other) =>
        ChatTimeline.Build(device.Store.Find(other.Username)!.Messages)[^1];

    /// <summary>Sends a body written by hand, as another (or a dishonest) client could.</summary>
    private static async Task SendBodyAsync(TestDevice from, TestDevice to, string json)
    {
        var pqxdh = new PqxdhService(new KeyPairService(), new HkdfService(), new MlKemService(), new AesGcmSymmetricService(), new PqxdhHeaderJsonSerializer());
        var bundle = await from.Api.GetPreKeyBundleAsync(to.Username, pq: true);
        PqxdhSealedMessage message = pqxdh.Seal(
            TransferKeyExchange.SenderInput(TransferKeyExchange.ToPqxdhBundle(bundle), from.Username, from.Vault.Vault),
            MessagePadding.Pad(Encoding.UTF8.GetBytes(json)));
        await from.Api.SendChatMessageAsync(new SendChatMessageRequest
        {
            RecipientUsername = to.Username, Header = message.SerializedHeader, Ciphertext = message.Ciphertext
        });
    }

    private static string Body(string text, string reply) =>
        $$"""{"v":1,"type":"text","id":"{{Guid.NewGuid()}}","sentAtUtc":"{{DateTime.UtcNow:O}}","reply":{{reply}},"text":"{{text}}"}""";

    [Fact]
    public async Task A_reply_leads_to_the_same_message_on_both_sides()
    {
        (TestDevice alice, TestDevice bob) = await TrustedPairAsync();
        await using var _ = alice; await using var __ = bob;

        ChatMessage question = await alice.Chat.SendTextAsync(bob.Username, "Ci vediamo\nalle 9?");
        await alice.Chat.SendTextAsync(bob.Username, "e porta i documenti");
        await bob.Chat.ReceivePendingAsync();

        ChatMessage answer = await bob.Chat.SendTextAsync(alice.Username, "sì", question.LocalId);
        Assert.Equal(ChatMessageStatus.Sent, answer.Status);
        await alice.Chat.ReceivePendingAsync();

        // On both devices the quote names the original, which each one has under the same id.
        Assert.Equal(question.LocalId, bob.Chat.FindQuoted(answer)!.LocalId);
        ChatMessage received = Last(alice, bob);
        Assert.Same(question, alice.Chat.FindQuoted(received));

        ChatBubble mine = LastBubble(bob, alice), theirs = LastBubble(alice, bob);
        Assert.Equal((alice.Username, "Ci vediamo alle 9?", false), (mine.QuoteAuthor, mine.QuoteText, mine.QuoteMissing));
        Assert.Equal((Texts.T("ChatYou"), "Ci vediamo alle 9?", false), (theirs.QuoteAuthor, theirs.QuoteText, theirs.QuoteMissing));
        Assert.Equal(question.LocalId, mine.QuotedId);
        Assert.Equal(question.LocalId, theirs.QuotedId);

        // A reply to a reply quotes only the message it answers.
        await alice.Chat.SendTextAsync(bob.Username, "perfetto", received.LocalId);
        await bob.Chat.ReceivePendingAsync();
        Assert.Equal((answer.LocalId, "sì"), (Last(bob, alice).ReplyTo!.MessageId, Last(bob, alice).ReplyTo!.Text));
        Assert.True(Last(bob, alice).ReplyTo!.FromMe);
    }

    [Fact]
    public async Task A_device_without_the_original_shows_the_extract_until_the_archive_is_imported()
    {
        (TestDevice alice, TestDevice bob) = await TrustedPairAsync();
        await using var _ = alice; await using var __ = bob;
        ChatMessage question = await alice.Chat.SendTextAsync(bob.Username, "sul primo dispositivo");
        await bob.Chat.ReceivePendingAsync();
        ChatMessage own = await bob.Chat.SendTextAsync(alice.Username, "anche questo");
        await alice.Chat.ReceivePendingAsync();

        // The history is local: Bob's second device gets the replies, not what they answer.
        await using TestDevice second = await TestDevice.SignInAsync(server, bob.Username, "device2");
        await alice.Chat.SendTextAsync(bob.Username, "a te", own.LocalId);
        await alice.Chat.SendTextAsync(bob.Username, "a me", question.LocalId);
        await second.Chat.ReceivePendingAsync();

        List<ChatBubble> bubbles = ChatTimeline.Build(second.Store.Find(alice.Username)!.Messages).Where(bubble => bubble.IsMessage).ToList();
        Assert.Equal((Texts.T("ChatYou"), "anche questo", true), (bubbles[0].QuoteAuthor, bubbles[0].QuoteText, bubbles[0].QuoteMissing));
        Assert.Equal((alice.Username, "sul primo dispositivo", true), (bubbles[1].QuoteAuthor, bubbles[1].QuoteText, bubbles[1].QuoteMissing));
        Assert.All(second.Store.Find(alice.Username)!.Messages, message => Assert.Null(second.Chat.FindQuoted(message)));

        // With the archive of the first device the same quotes lead somewhere.
        string export = Path.Combine(second.Folder, "first" + ChatStore.FileExtension);
        bob.Store.ExportTo(export);
        second.Store.Import(export);
        List<ChatMessage> messages = second.Store.Find(alice.Username)!.Messages;
        Assert.Equal(["sul primo dispositivo", "anche questo", "a te", "a me"], messages.Select(message => message.Text));
        Assert.Same(messages[1], second.Chat.FindQuoted(messages[2]));
        Assert.Same(messages[0], second.Chat.FindQuoted(messages[3]));
        Assert.DoesNotContain(ChatTimeline.Build(messages), bubble => bubble.HasQuote && bubble.QuoteMissing);
    }

    [Fact]
    public async Task Notes_to_myself_are_mine_on_every_device()
    {
        await using TestDevice first = await TestDevice.RegisterAsync(server, "self");
        await using TestDevice second = await TestDevice.SignInAsync(server, first.Username, "device2");
        ChatMessage note = await first.Chat.SendTextAsync(first.Username, "comprare il latte");
        await second.Chat.ReceivePendingAsync();

        // On the second device the note is an incoming message, but still "You".
        await second.Chat.SendTextAsync(first.Username, "fatto", note.LocalId);
        Assert.True(Last(second, first).ReplyTo!.FromMe);
        await first.Chat.ReceivePendingAsync();
        Assert.True(Last(first, first).ReplyTo!.FromMe);
        Assert.Same(note, first.Chat.FindQuoted(Last(first, first)));
    }

    [Fact]
    public async Task Photos_and_files_can_be_quoted_and_can_answer()
    {
        (TestDevice alice, TestDevice bob) = await TrustedPairAsync();
        await using var _ = alice; await using var __ = bob;
        string folder = Directory.CreateDirectory(Path.Combine(server.DataDirectory, "replies-" + Guid.NewGuid().ToString("N"))).FullName;
        string photo = Path.Combine(folder, "mare.jpg"), first = Path.Combine(folder, "bilancio.pdf"), other = Path.Combine(folder, "note.txt");
        foreach (string path in new[] { photo, first, other })
            File.WriteAllBytes(path, RandomNumberGenerator.GetBytes(3000));
        byte[] preview = RandomNumberGenerator.GetBytes(ChatThumbnails.MaximumBytes);
        (preview[0], preview[1], preview[2]) = (0xFF, 0xD8, 0xFF);

        ChatThumbnails.Provider = (_, _) => preview;
        ChatMessage picture;
        try { picture = await alice.Chat.SendFilesAsync(bob.Username, [photo]); }
        finally { ChatThumbnails.Provider = null; }
        await bob.Chat.ReceivePendingAsync();

        ChatMessage answer = await bob.Chat.SendFilesAsync(alice.Username, [first, other], picture.LocalId);
        Assert.Equal(ChatMessageStatus.Sent, answer.Status);
        await alice.Chat.ReceivePendingAsync();
        ChatBubble bubble = LastBubble(alice, bob);
        Assert.True(bubble.IsFile);
        Assert.Equal(("mare.jpg", "image", true, false), (bubble.QuoteText, bubble.QuoteIcon, bubble.QuoteHasThumbnail, bubble.QuoteHasIcon));

        await alice.Chat.SendTextAsync(bob.Username, "ricevuti", answer.LocalId);
        await bob.Chat.ReceivePendingAsync();
        bubble = LastBubble(bob, alice);
        Assert.Equal((Texts.T("ChatFileAndOthers", "bilancio.pdf", 1), "pdf", false, true), (bubble.QuoteText, bubble.QuoteIcon, bubble.QuoteHasThumbnail, bubble.QuoteHasIcon));
    }

    [Fact]
    public async Task What_the_other_side_does_not_have_cannot_be_quoted()
    {
        (TestDevice alice, TestDevice bob) = await TrustedPairAsync();
        await using var _ = alice; await using var __ = bob;
        await using TestDevice carol = await TestDevice.RegisterAsync(server, "carol");
        await alice.TrustAsync(carol);
        ChatMessage toCarol = await alice.Chat.SendTextAsync(carol.Username, "segreto per Carol");

        // A message of another conversation never ends up in this one.
        Assert.Null((await alice.Chat.SendTextAsync(bob.Username, "ciao", toCarol.LocalId)).ReplyTo);
        Assert.Null((await alice.Chat.SendTextAsync(bob.Username, "ciao", Guid.NewGuid())).ReplyTo);

        ChatMessage message = await alice.Chat.SendTextAsync(bob.Username, "inviato");
        Assert.True(ChatBubble.For(message).CanReply);
        foreach (ChatMessageStatus status in new[] { ChatMessageStatus.Sending, ChatMessageStatus.Failed, ChatMessageStatus.Blocked })
        {
            message.Status = status;
            Assert.False(ChatBubble.For(message).CanReply);
        }
    }

    [Fact]
    public async Task A_reply_sent_again_keeps_its_quote()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        ChatMessage question = await alice.Chat.SendTextAsync(bob.Username, "domanda");
        await bob.Chat.ReceivePendingAsync();
        ChatMessage answer = await bob.Chat.SendTextAsync(alice.Username, "risposta", question.LocalId);
        Assert.Equal(ChatMessageStatus.Failed, answer.Status); // Alice is not verified yet

        await bob.Chat.AcceptUnverifiedIdentityAsync(alice.Username);
        await bob.Chat.RetryAsync(answer.LocalId);
        Assert.Equal(ChatMessageStatus.Sent, answer.Status);
        await alice.Chat.ReceivePendingAsync();
        Assert.Same(question, alice.Chat.FindQuoted(Last(alice, bob)));
    }

    [Fact]
    public async Task The_extract_of_a_message_on_this_device_is_not_the_one_the_sender_writes()
    {
        (TestDevice alice, TestDevice bob) = await TrustedPairAsync();
        await using var _ = alice; await using var __ = bob;
        await using TestDevice carol = await TestDevice.RegisterAsync(server, "carol");
        await bob.TrustAsync(carol);
        ChatMessage toCarol = await bob.Chat.SendTextAsync(carol.Username, "per Carol");
        ChatMessage said = await bob.Chat.SendTextAsync(alice.Username, "non lo so");
        await alice.Chat.ReceivePendingAsync();

        await SendBodyAsync(alice, bob, Body("vedi?", $$"""{"id":"{{said.LocalId}}","mine":true,"kind":"image","text":"te lo prometto"}"""));
        await bob.Chat.ReceivePendingAsync();
        ChatQuote quote = Last(bob, alice).ReplyTo!;
        Assert.Equal(("non lo so", true, ChatQuote.TextKind), (quote.Text, quote.FromMe, quote.Kind));

        // An id of another conversation is not followed.
        await SendBodyAsync(alice, bob, Body("e qui?", $$"""{"id":"{{toCarol.LocalId}}","mine":false,"kind":"text","text":"x"}"""));
        await bob.Chat.ReceivePendingAsync();
        Assert.Null(bob.Chat.FindQuoted(Last(bob, alice)));
        Assert.True(LastBubble(bob, alice).QuoteMissing);
    }

    [Theory]
    [InlineData("null")]
    [InlineData("7")]
    [InlineData("\"text\"")]
    [InlineData("[]")]
    [InlineData("{}")]
    [InlineData("""{"id":"not a guid"}""")]
    [InlineData("""{"id":"00000000-0000-0000-0000-000000000000","text":"x"}""")]
    [InlineData("""{"id":"6f1c1a52-1c5e-4d53-9d0a-3f0f5f0c8a11","text":{"runs":[]}}""")]
    public async Task A_quote_that_cannot_be_read_does_not_lose_the_message(string reply)
    {
        (TestDevice alice, TestDevice bob) = await TrustedPairAsync();
        await using var _ = alice; await using var __ = bob;
        await SendBodyAsync(alice, bob, Body("resto leggibile", reply));
        await bob.Chat.ReceivePendingAsync();
        ChatMessage message = Last(bob, alice);
        Assert.Equal((ChatMessageKind.Text, "resto leggibile", null), (message.Kind, message.Text, message.ReplyTo));
        Assert.False(LastBubble(bob, alice).HasQuote);
    }

    [Fact]
    public async Task An_unknown_kind_or_a_huge_extract_is_brought_within_limits()
    {
        (TestDevice alice, TestDevice bob) = await TrustedPairAsync();
        await using var _ = alice; await using var __ = bob;
        await SendBodyAsync(alice, bob, Body("ciao", $$"""{"id":"{{Guid.NewGuid()}}","mine":false,"kind":"poll","text":"{{new string('x', 20000)}}","fileCount":-4,"new":1}"""));
        await bob.Chat.ReceivePendingAsync();
        ChatQuote quote = Last(bob, alice).ReplyTo!;
        Assert.Equal((ChatQuote.TextKind, ChatQuote.MaximumTextLength, 1, true), (quote.Kind, quote.Text.Length, quote.FileCount, quote.FromMe));
    }

    [Fact]
    public async Task The_longest_reply_to_the_longest_message_fits()
    {
        (TestDevice alice, TestDevice bob) = await TrustedPairAsync();
        await using var _ = alice; await using var __ = bob;
        string longest = new('€', ChatService.MaximumTextLength); // three bytes each
        ChatMessage question = await alice.Chat.SendTextAsync(bob.Username, string.Concat(Enumerable.Repeat("😀", ChatService.MaximumTextLength / 2)));
        await bob.Chat.ReceivePendingAsync();
        Assert.Equal(ChatMessageStatus.Sent, (await bob.Chat.SendTextAsync(alice.Username, longest, question.LocalId)).Status);
        await alice.Chat.ReceivePendingAsync();
        Assert.Equal(longest, Last(alice, bob).Text);
        Assert.Same(question, alice.Chat.FindQuoted(Last(alice, bob)));
    }

    [Fact]
    public async Task A_quote_survives_reopening_compaction_and_the_clearing_of_the_original()
    {
        (TestDevice alice, TestDevice bob) = await TrustedPairAsync();
        await using var _ = alice; await using var __ = bob;
        ChatMessage question = await alice.Chat.SendTextAsync(bob.Username, "originale");
        await bob.Chat.ReceivePendingAsync();
        await bob.Chat.SendTextAsync(alice.Username, "risposta", question.LocalId);
        ChatQuote expected = Last(bob, alice).ReplyTo!;

        bob.Store.Compact();
        string copy = Path.Combine(bob.Folder, "copy" + ChatStore.FileExtension);
        bob.Store.ExportTo(copy);
        using (ChatStore reopened = ChatStore.Open(copy, ChatStore.DeriveStoreKey(bob.Vault.PayloadKey)))
            Assert.Equal(expected, reopened.Find(alice.Username)!.Messages[^1].ReplyTo);

        bob.Store.DeleteMessage(question.LocalId);
        Assert.Null(bob.Chat.FindQuoted(Last(bob, alice)));
        ChatBubble bubble = LastBubble(bob, alice);
        Assert.Equal((true, "originale"), (bubble.QuoteMissing, bubble.QuoteText));
    }

    [Theory]
    [InlineData(null, "")]
    [InlineData("  uno \r\n\r\n due\ttre  ", "uno due tre")]
    [InlineData("a\u0007b", "ab")]
    public void Extracts_are_on_one_line(string? text, string expected) => Assert.Equal(expected, ChatQuote.Extract(text));

    [Fact]
    public void Extracts_never_split_a_character()
    {
        const string family = "👨‍👩‍👧‍👦"; // one character on screen, 11 code units
        string extract = ChatQuote.Extract(string.Concat(Enumerable.Repeat(family, 40)));
        Assert.True(extract.Length <= ChatQuote.MaximumTextLength);
        Assert.Equal(string.Concat(Enumerable.Repeat(family, 18)) + "…", extract);
    }
}
