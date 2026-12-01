using System.Net;
using System.Net.Http.Json;
using Microsoft.EntityFrameworkCore;
using Server.Services;
using Shared.DTO.Chat;

namespace Server.Tests;

[Collection("server")]
public class MessagesTests(ServerFixture server)
{
    [Fact]
    public async Task SendPendingAndAck()
    {
        TestUser alice = await server.RegisterAsync("alice");
        TestUser bob = await server.RegisterAsync("bob");

        var sent = await alice.SendAsync(bob.Username);
        Assert.Equal(HttpStatusCode.Created, sent.StatusCode);
        var created = (await sent.Content.ReadFromJsonAsync<SendChatMessageResponse>())!;
        await alice.SendAsync(bob.Username);

        List<PendingChatMessageResponse> pending = await bob.PendingAsync();
        Assert.Equal(2, pending.Count);
        Assert.Equal(created.MessageId, pending[0].MessageId); // order of arrival
        Assert.All(pending, message => Assert.Equal(alice.Username, message.SenderUsername));
        Assert.Equal(300, pending[0].Ciphertext.Length);
        Assert.Empty(await alice.PendingAsync());

        Assert.Single(await bob.PendingAsync(limit: 1));

        var ack = await bob.Client.PostAsJsonAsync("api/messages/ack", new AckChatMessagesRequest { MessageIds = [created.MessageId] });
        Assert.Equal(HttpStatusCode.NoContent, ack.StatusCode);
        Assert.Single(await bob.PendingAsync());
    }

    [Fact]
    public async Task UsersCannotReadOrAcknowledgeOthersMessages()
    {
        TestUser alice = await server.RegisterAsync("alice");
        TestUser bob = await server.RegisterAsync("bob");
        TestUser eve = await server.RegisterAsync("eve");

        await alice.SendAsync(bob.Username);
        Guid id = (await bob.PendingAsync()).Single().MessageId;

        Assert.Empty(await eve.PendingAsync());
        var ackByEve = await eve.Client.PostAsJsonAsync("api/messages/ack", new AckChatMessagesRequest { MessageIds = [id] });
        Assert.Equal(HttpStatusCode.NoContent, ackByEve.StatusCode);
        var ackBySender = await alice.Client.PostAsJsonAsync("api/messages/ack", new AckChatMessagesRequest { MessageIds = [id] });
        Assert.Equal(HttpStatusCode.NoContent, ackBySender.StatusCode);
        Assert.Single(await bob.PendingAsync()); // still there

        var anonymous = server.CreateClient();
        Assert.Equal(HttpStatusCode.Unauthorized, (await anonymous.GetAsync("api/messages/pending")).StatusCode);
    }

    [Fact]
    public async Task SizeAndValidationLimits()
    {
        TestUser alice = await server.RegisterAsync("alice");
        TestUser bob = await server.RegisterAsync("bob");

        Assert.Equal(HttpStatusCode.Created, (await alice.SendAsync(bob.Username, ciphertextBytes: ServerFixture.MaximumCiphertextBytes)).StatusCode);
        Assert.Equal(HttpStatusCode.RequestEntityTooLarge, (await alice.SendAsync(bob.Username, ciphertextBytes: ServerFixture.MaximumCiphertextBytes + 1)).StatusCode);
        Assert.Equal(HttpStatusCode.RequestEntityTooLarge, (await alice.SendAsync(bob.Username, headerBytes: 8 * 1024 + 1)).StatusCode);
        Assert.Equal(HttpStatusCode.BadRequest, (await alice.SendAsync(bob.Username, ciphertextBytes: 0)).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await alice.SendAsync("nobody" + Guid.NewGuid().ToString("N")[..8])).StatusCode);

        var tooManyAcks = await bob.Client.PostAsJsonAsync("api/messages/ack",
            new AckChatMessagesRequest { MessageIds = Enumerable.Range(0, 501).Select(_ => Guid.NewGuid()).ToList() });
        Assert.Equal(HttpStatusCode.BadRequest, tooManyAcks.StatusCode);
    }

    [Fact]
    public async Task FullMailboxIsRefused()
    {
        TestUser alice = await server.RegisterAsync("alice");
        TestUser bob = await server.RegisterAsync("bob");

        for (int i = 0; i < ServerFixture.MaximumPendingPerRecipient; i++)
            Assert.Equal(HttpStatusCode.Created, (await alice.SendAsync(bob.Username)).StatusCode);

        var refused = await alice.SendAsync(bob.Username);
        Assert.Equal(HttpStatusCode.Conflict, refused.StatusCode);
        Assert.Contains("mailbox is full", await refused.Content.ReadAsStringAsync());
    }

    [Fact]
    public async Task SendingIsRateLimitedPerUser()
    {
        TestUser sender = await server.RegisterAsync("fast");
        TestUser other = await server.RegisterAsync("other");
        TestUser first = await server.RegisterAsync("r1");
        TestUser second = await server.RegisterAsync("r2");

        int accepted = 0;
        HttpStatusCode last = HttpStatusCode.OK;
        for (int i = 0; i < ServerFixture.MessagesPerMinute + 1; i++)
        {
            last = (await sender.SendAsync((i % 2 == 0 ? first : second).Username)).StatusCode;
            if (last == HttpStatusCode.Created) accepted++;
        }

        Assert.Equal(ServerFixture.MessagesPerMinute, accepted);
        Assert.Equal(HttpStatusCode.TooManyRequests, last);
        // Another user from the same address is not affected.
        Assert.Equal(HttpStatusCode.Created, (await other.SendAsync(first.Username)).StatusCode);
    }

    [Fact]
    public async Task ExpiredMessagesAreHiddenAndCleanedUp()
    {
        TestUser alice = await server.RegisterAsync("alice");
        TestUser bob = await server.RegisterAsync("bob");
        await alice.SendAsync(bob.Username);
        await alice.SendAsync(bob.Username);
        Guid expiredId = (await bob.PendingAsync())[0].MessageId;

        // Retention: the message was created 31 days ago.
        server.WithDb(db => db.ChatMessages.Where(m => m.Id == expiredId)
            .ExecuteUpdate(s => s.SetProperty(m => m.ExpiresAtUtc, DateTime.UtcNow.AddMinutes(-1))));

        Assert.DoesNotContain(await bob.PendingAsync(), m => m.MessageId == expiredId);
        int removed = await server.WithDb(db => MessageCleanupService.DeleteExpiredMessagesAsync(db));
        Assert.True(removed >= 1);
        Assert.False(server.WithDb(db => db.ChatMessages.Any(m => m.Id == expiredId)));
        Assert.Single(await bob.PendingAsync());
    }

    [Fact]
    public void DefaultRetentionIsThirtyDays()
    {
        var options = new Server.Options.MessageOptions();
        Assert.Equal(30, options.RetentionDays);
        Assert.Equal(65536, options.MaximumCiphertextBytes);
        Assert.Equal(5000, options.MaximumPendingPerRecipient);
    }
}
