using System.Net;
using System.Net.Http.Json;
using System.Security.Cryptography;
using Microsoft.AspNetCore.SignalR.Client;
using Shared.DTO.Chat;
using Shared.DTO.Transfers;

namespace Server.Tests;

[Collection("server")]
public class NotificationTests(ServerFixture server)
{
    private static readonly TimeSpan Timeout = TimeSpan.FromSeconds(10);

    [Fact]
    public async Task RecipientIsNotifiedOfANewMessage()
    {
        TestUser alice = await server.RegisterAsync("alice");
        TestUser bob = await server.RegisterAsync("bob");
        await using HubConnection hub = server.CreateHubConnection(bob);
        var received = new TaskCompletionSource<MessageReceivedNotification>(TaskCreationOptions.RunContinuationsAsynchronously);
        hub.On<MessageReceivedNotification>(NotificationEvents.MessageReceived, n => received.TrySetResult(n));
        await hub.StartAsync();

        var sent = (await (await alice.SendAsync(bob.Username)).Content.ReadFromJsonAsync<SendChatMessageResponse>())!;

        MessageReceivedNotification notification = await received.Task.WaitAsync(Timeout);
        Assert.Equal(sent.MessageId, notification.MessageId);
    }

    [Fact]
    public async Task OnlyTheRecipientIsNotified()
    {
        TestUser alice = await server.RegisterAsync("alice");
        TestUser bob = await server.RegisterAsync("bob");
        TestUser eve = await server.RegisterAsync("eve");
        await using HubConnection eveHub = server.CreateHubConnection(eve);
        int eveEvents = 0;
        eveHub.On<MessageReceivedNotification>(NotificationEvents.MessageReceived, _ => Interlocked.Increment(ref eveEvents));
        await eveHub.StartAsync();
        await using HubConnection bobHub = server.CreateHubConnection(bob);
        var bobReceived = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        bobHub.On<MessageReceivedNotification>(NotificationEvents.MessageReceived, _ => bobReceived.TrySetResult());
        await bobHub.StartAsync();

        await alice.SendAsync(bob.Username);
        await bobReceived.Task.WaitAsync(Timeout);
        await Task.Delay(300);
        Assert.Equal(0, eveEvents);
    }

    [Fact]
    public async Task HubRequiresAToken()
    {
        TestUser bob = await server.RegisterAsync("bob");
        HttpClient anonymous = server.CreateClient();

        var withoutToken = await anonymous.PostAsync("hubs/notifications/negotiate?negotiateVersion=1", null);
        Assert.Equal(HttpStatusCode.Unauthorized, withoutToken.StatusCode);

        // WebSockets cannot send headers: the token travels in the query string, accepted only for /hubs.
        var withQueryToken = await anonymous.PostAsync($"hubs/notifications/negotiate?negotiateVersion=1&access_token={bob.Jwt}", null);
        Assert.Equal(HttpStatusCode.OK, withQueryToken.StatusCode);

        var apiWithQueryToken = await anonymous.GetAsync($"api/messages/pending?access_token={bob.Jwt}");
        Assert.Equal(HttpStatusCode.Unauthorized, apiWithQueryToken.StatusCode);
    }

    [Fact]
    public async Task TransferReceivedAfterTheLastUploadButNotForChatAttachments()
    {
        TestUser alice = await server.RegisterAsync("alice");
        TestUser bob = await server.RegisterAsync("bob");
        await using HubConnection hub = server.CreateHubConnection(bob);
        var notifications = new List<Guid>();
        var first = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        hub.On<TransferReceivedNotification>(NotificationEvents.TransferReceived, n => { lock (notifications) notifications.Add(n.TransferId); first.TrySetResult(); });
        await hub.StartAsync();

        Guid attachment = await TransferTests.CreateAndUploadAsync(alice, bob.Username, chatAttachment: true);
        Guid normal = await TransferTests.CreateAndUploadAsync(alice, bob.Username, chatAttachment: false);

        await first.Task.WaitAsync(Timeout);
        await Task.Delay(300);
        lock (notifications) Assert.Equal([normal], notifications);
        Assert.NotEqual(attachment, normal);
    }

    [Fact]
    public async Task OwnerIsToldWhenPreKeysRunLow()
    {
        TestUser alice = await server.RegisterAsync("alice");
        TestUser bob = await server.RegisterAsync("bob"); // 25 X25519 one-time prekeys
        await using HubConnection hub = server.CreateHubConnection(bob);
        var low = new TaskCompletionSource<PreKeysLowNotification>(TaskCreationOptions.RunContinuationsAsynchronously);
        hub.On<PreKeysLowNotification>(NotificationEvents.PreKeysLow, n => low.TrySetResult(n));
        await hub.StartAsync();

        for (int i = 0; i < 5; i++) await alice.BundleAsync(bob.Username, pq: false); // 20 left: not yet
        await Task.Delay(300);
        Assert.False(low.Task.IsCompleted);

        await alice.BundleAsync(bob.Username, pq: false); // 19 left
        PreKeysLowNotification notification = await low.Task.WaitAsync(Timeout);
        Assert.Equal(19, notification.X25519Available);
        Assert.Equal(2, notification.KemAvailable);
    }
}
