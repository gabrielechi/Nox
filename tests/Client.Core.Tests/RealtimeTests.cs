using Client.Core.Chat;

namespace Client.Core.Tests;

[Collection("chat")]
public class RealtimeTests(ChatTestServer server)
{
    private static readonly TimeSpan Timeout = TimeSpan.FromSeconds(10);

    [Fact]
    public async Task HubSignalsANewMessageWithinSeconds()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);

        await using var realtime = new RealtimeClient(bob.Api);
        var connected = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var signal = new TaskCompletionSource<Guid>(TaskCreationOptions.RunContinuationsAsynchronously);
        realtime.ConnectionStateChanged += isConnected => { if (isConnected) connected.TrySetResult(); };
        realtime.MessageReceived += id => signal.TrySetResult(id);
        realtime.Start();
        await connected.Task.WaitAsync(Timeout);
        Assert.True(realtime.IsConnected);

        var started = DateTime.UtcNow;
        ChatMessage sent = await alice.Chat.SendTextAsync(bob.Username, "ciao");
        Guid id = await signal.Task.WaitAsync(Timeout);
        Assert.Equal(sent.ServerId, id);
        Assert.True(DateTime.UtcNow - started < TimeSpan.FromSeconds(2));
    }

    [Fact]
    public async Task SessionCatchesUpAndRenewsTheSignIn()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        await alice.Chat.SendTextAsync(bob.Username, "mentre eri offline");

        // NOX starts: the session opens its own archive and fetches what arrived while it was closed.
        string otherFolder = Path.Combine(server.ChatDirectory, bob.Username, "session");
        await using ChatSession session = ChatSession.Start(bob.Api, bob.Vault, TestDevice.Password, bob.PreKeys, otherFolder);
        Assert.True(await WaitUntil(() => session.Store.Find(alice.Username)?.Messages.Count == 1));

        string? before = bob.Api.Jwt;
        int renewed = 0;
        session.SignInRenewed += () => renewed++;
        await Task.Delay(1100); // the new token gets another "exp" second
        Assert.True(await session.RenewSignInAsync());
        Assert.Equal(1, renewed);
        Assert.NotEqual(before, bob.Api.Jwt);
        Assert.Equal(bob.Api.Jwt, bob.Vault.Session.Jwt);

        // Delivered through the reconnected hub (or this explicit check, whichever comes first).
        await alice.Chat.SendTextAsync(bob.Username, "dopo il rinnovo");
        await session.ReceiveAsync();
        Assert.True(await WaitUntil(() => session.Store.Find(alice.Username)?.Messages.Count == 2));
    }

    private static async Task<bool> WaitUntil(Func<bool> condition)
    {
        for (int i = 0; i < 100; i++)
        {
            if (condition()) return true;
            await Task.Delay(100);
        }
        return condition();
    }
}
