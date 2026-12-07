using Client.Core.Chat;
using Client.Core.Models;

namespace Client.Core.Tests;

/// <summary>
/// Someone who writes first is shown, but never added to the trusted contacts automatically: replying needs the
/// fingerprint check. Contacts added automatically by NOX 4.0/4.1 go back to "to verify".
/// </summary>
[Collection("chat")]
public class UnverifiedSenderTests(ChatTestServer server)
{
    [Fact]
    public async Task UnknownSenderIsShownButNotTrusted()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        await alice.Chat.SendTextAsync(bob.Username, "ciao, sono Alice");
        await alice.Chat.SendTextAsync(bob.Username, "mi senti?");
        await bob.Chat.ReceivePendingAsync();

        ChatConversation conversation = bob.Store.Find(alice.Username)!;
        Assert.Equal(2, conversation.Messages.Count(m => m.IsVisible));
        Assert.True(conversation.AwaitsVerification);
        Assert.Equal(bob.Chat.Fingerprint(alice.Username, alice.Vault.Vault.X25519IdentityPublicKey, alice.Vault.Vault.Ed25519IdentityPublicKey, alice.MlDsaPublicKey),
            conversation.UnverifiedIdentity!.Fingerprint);
        Assert.DoesNotContain(bob.Vault.Vault.TrustedContacts, c => c.Username == alice.Username);

        await bob.Chat.AcceptUnverifiedIdentityAsync(alice.Username);
        Assert.Single(bob.Vault.Vault.TrustedContacts, c => c.Username == alice.Username);
        Assert.False(conversation.AwaitsVerification);
    }

    [Fact]
    public async Task AutomaticContactsOfEarlierVersionsGoBackToVerify()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice carol = await TestDevice.RegisterAsync(server, "carol");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        await carol.TrustAsync(bob);
        await alice.Chat.SendTextAsync(bob.Username, "scritto per primo");
        await carol.Chat.SendTextAsync(bob.Username, "anche io");
        await bob.Chat.ReceivePendingAsync();

        // What NOX 4.0/4.1 did: Alice added to the trusted contacts when her first message arrived.
        ChatConversation fromAlice = bob.Store.Find(alice.Username)!;
        DateTime arrived = fromAlice.Messages.First().ReceivedAtUtc!.Value;
        fromAlice.UnverifiedIdentity = null;
        bob.Vault.Vault.TrustedContacts.Add(new TrustedContact
        {
            Username = alice.Username, X25519IdentityPublicKey = alice.Vault.Vault.X25519IdentityPublicKey,
            Ed25519IdentityPublicKey = alice.Vault.Vault.Ed25519IdentityPublicKey, MlDsaIdentityPublicKey = alice.MlDsaPublicKey,
            Fingerprint = "x", TrustedAtUtc = arrived.AddSeconds(1)
        });
        // Carol was verified with the fingerprint dialog days before (e.g. for "Send files" in NOX 3.x).
        ChatConversation fromCarol = bob.Store.Find(carol.Username)!;
        fromCarol.UnverifiedIdentity = null;
        bob.Vault.Vault.TrustedContacts.Add(new TrustedContact
        {
            Username = carol.Username, X25519IdentityPublicKey = carol.Vault.Vault.X25519IdentityPublicKey,
            Ed25519IdentityPublicKey = carol.Vault.Vault.Ed25519IdentityPublicKey, MlDsaIdentityPublicKey = carol.MlDsaPublicKey,
            Fingerprint = "y", TrustedAtUtc = arrived.AddDays(-5)
        });

        Assert.True(bob.Chat.ReviewAutomaticallyTrustedContacts());
        Assert.DoesNotContain(bob.Vault.Vault.TrustedContacts, c => c.Username == alice.Username);
        Assert.True(fromAlice.AwaitsVerification);
        Assert.Contains(bob.Vault.Vault.TrustedContacts, c => c.Username == carol.Username);
        Assert.True(fromCarol.Verified);
        Assert.False(bob.Chat.ReviewAutomaticallyTrustedContacts()); // nothing more to do
    }

    [Fact]
    public async Task RemovingATrustedContactAsksToVerifyAgain()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await bob.TrustAsync(alice);
        TrustedContact contact = bob.Vault.Vault.TrustedContacts.Single(c => c.Username == alice.Username);
        bob.Vault.Vault.TrustedContacts.Remove(contact);
        bob.Chat.ContactRemoved(contact);

        ChatConversation conversation = bob.Store.Find(alice.Username)!;
        Assert.True(conversation.AwaitsVerification);
        ChatMessage refused = await bob.Chat.SendTextAsync(alice.Username, "non deve partire");
        Assert.Equal(ChatMessageStatus.Failed, refused.Status);
    }
}
