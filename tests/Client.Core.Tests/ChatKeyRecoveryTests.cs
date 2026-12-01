using Client.Core.Chat;
using Microsoft.EntityFrameworkCore;

namespace Client.Core.Tests;

/// <summary>
/// An account signed in while the server was older than NOX 4.0 has no ML-KEM prekeys on the server: nobody can
/// start a chat with it ("must update NOX"). NOX 4.0 uploads them again by itself, without signing in again.
/// </summary>
[Collection("chat")]
public class ChatKeyRecoveryTests(ChatTestServer server)
{
    private static async Task<bool> WaitUntil(Func<Task<bool>> condition, int seconds = 15)
    {
        DateTime end = DateTime.UtcNow.AddSeconds(seconds);
        while (DateTime.UtcNow < end)
        {
            if (await condition()) return true;
            await Task.Delay(200);
        }
        return await condition();
    }

    /// <summary>As after a sign-in on a 3.x server: no ML-KEM key in the vault nor on the server.</summary>
    private void ForgetKemKeys(TestDevice device)
    {
        server.WithDb(db => db.KemPreKeys.Where(key => key.User.UserName == device.Username).ExecuteDelete());
        device.Vault.Vault.KemOneTimePreKeys.Clear();
        device.Vault.Vault.KemLastResortPreKey = null;
        device.Vault.Vault.PreviousKemLastResortPreKeys.Clear();
    }

    private static async Task<bool> CanStartChatWith(TestDevice from, TestDevice to)
    {
        try { await from.Chat.CheckRecipientAsync(to.Username); return true; }
        catch (ChatUnavailableException) { return false; }
    }

    [Fact]
    public async Task KeysAreUploadedWhenTheNotificationsConnect()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        ForgetKemKeys(bob);
        var ex = await Assert.ThrowsAsync<ChatUnavailableException>(() => alice.Chat.CheckRecipientAsync(bob.Username));
        Assert.Equal(ChatUnavailableReason.RecipientOutdated, ex.Reason);

        // Bob's NOX (already signed in) connects to the notifications of the updated server.
        string folder = Path.Combine(server.ChatDirectory, bob.Username, "session-" + Guid.NewGuid().ToString("N")[..6]);
        await using ChatSession session = ChatSession.Start(bob.Api, bob.Vault, TestDevice.Password, bob.PreKeys, folder);
        Assert.True(await WaitUntil(() => CanStartChatWith(alice, bob)));
        Assert.True(await WaitUntil(() => Task.FromResult(bob.Vault.Vault.KemLastResortPreKey is not null && bob.Vault.Vault.KemOneTimePreKeys.Count > 0)));

        await alice.TrustAsync(bob);
        await alice.Chat.SendTextAsync(bob.Username, "ora funziona");
        Assert.True(await WaitUntil(async () => { await session.ReceiveAsync(); return session.Store.Find(alice.Username)?.Messages.Count == 1; }));
    }

    [Fact]
    public async Task PeriodicCheckUploadsMissingKeys()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        string folder = Path.Combine(server.ChatDirectory, bob.Username, "session-" + Guid.NewGuid().ToString("N")[..6]);
        await using ChatSession session = ChatSession.Start(bob.Api, bob.Vault, TestDevice.Password, bob.PreKeys, folder);
        Assert.True(await WaitUntil(() => Task.FromResult(session.IsRealtimeConnected)));
        await Task.Delay(500);

        ForgetKemKeys(bob);
        Assert.False(await CanStartChatWith(alice, bob));
        Assert.True(await session.CheckChatKeysAsync()); // what the 30-minute timer does
        Assert.True(await CanStartChatWith(alice, bob));
    }
}
