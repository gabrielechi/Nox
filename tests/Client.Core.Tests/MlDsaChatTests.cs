using Client.Core.Chat;
using Client.Core.Models;
using Client.Core.Services;
using CryptoEngine.Models;
using CryptoEngine.Services;
using Shared.DTO.Chat;
using Shared.DTO.X3DH;

namespace Client.Core.Tests;

/// <summary>NOX 5.0: chat with hybrid signatures (ML-DSA-65), fingerprint V2 and re-verification of earlier contacts.</summary>
[Collection("chat")]
public class MlDsaChatTests(ChatTestServer server)
{
    [Fact]
    public async Task MessagesUseHeaderVersion3WithTheSenderMlDsaKey()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        await alice.Chat.SendTextAsync(bob.Username, "firmato due volte");

        List<PendingChatMessageResponse> pending = await bob.Api.GetPendingMessagesAsync();
        PqxdhMessageHeader header = new PqxdhHeaderJsonSerializer().Deserialize(Assert.Single(pending).Header);
        Assert.Equal(PqxdhService.MlDsaHeaderVersion, header.Version);
        Assert.Equal(alice.MlDsaPublicKey, header.SenderMlDsaIdentityPublicKey);

        await bob.Chat.ReceivePendingAsync();
        ChatConversation conversation = bob.Store.Find(alice.Username)!;
        Assert.Equal("firmato due volte", Assert.Single(conversation.Messages).Text);
        Assert.Equal(alice.MlDsaPublicKey, conversation.UnverifiedIdentity!.MlDsaIdentityPublicKey);
        Assert.Equal(IdentityKeys.Fingerprint(alice.Username, alice.Vault.Vault), conversation.UnverifiedIdentity.Fingerprint);
    }

    [Fact]
    public async Task ServerStoresTheMlDsaKeyAndSignedPreKeys()
    {
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        PreKeyStatusResponse status = await bob.Api.GetPreKeyStatusAsync();
        Assert.True(status.SupportsMlDsa);
        Assert.Equal(bob.MlDsaPublicKey, status.MlDsaIdentityPublicKey);
        Assert.True(status.SignedPreKeyHasMlDsaSignature);
        Assert.Equal(0, status.KemPreKeysWithoutMlDsaSignature);
    }

    [Fact]
    public async Task MessageOfNox4AsksTheSenderToUpdateAndConsumesTheKeys()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        PqxdhMessageHeader header = await LegacySenders.SendNox4ChatMessageAsync(alice, bob.Username);
        Assert.Equal(PqxdhService.HeaderVersion, header.Version);
        Assert.Contains(bob.Vault.Vault.KemOneTimePreKeys, key => key.KeyId == header.RecipientKemPreKeyId);

        await bob.Chat.ReceivePendingAsync();
        ChatMessage notice = Assert.Single(bob.Store.Find(alice.Username)!.Messages);
        Assert.Equal(ChatMessageKind.Notice, notice.Kind);
        Assert.Equal("ChatSenderMustUpdateNox", notice.NoticeKey);
        Assert.Equal(alice.Username, notice.NoticeArgument);
        // The keys the message named are removed as for any other message, and it is confirmed.
        Assert.DoesNotContain(bob.Vault.Vault.KemOneTimePreKeys, key => key.KeyId == header.RecipientKemPreKeyId);
        Assert.Empty(await bob.Api.GetPendingMessagesAsync());
        Assert.DoesNotContain(bob.Vault.Vault.TrustedContacts, contact => contact.Username == alice.Username);
    }

    [Fact]
    public async Task ContactsOfNox4AreVerifiedAgain()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await bob.TrustAsync(alice);
        await alice.TrustAsync(bob);
        await alice.Chat.SendTextAsync(bob.Username, "prima dell'aggiornamento");
        await bob.Chat.ReceivePendingAsync();
        ChatConversation conversation = bob.Store.Find(alice.Username)!;
        Assert.True(conversation.Verified);

        // The vault as NOX 4.x left it: the contact without the ML-DSA key (fingerprint V1).
        bob.Vault.Vault.TrustedContacts.Single(c => c.Username == alice.Username).MlDsaIdentityPublicKey = null;
        var added = new List<ChatMessage>();
        bob.Chat.MessageAdded += (_, message) => added.Add(message);

        Assert.True(bob.Chat.ReviewContactsWithoutMlDsa());
        Assert.DoesNotContain(bob.Vault.Vault.TrustedContacts, c => c.Username == alice.Username);
        Assert.False(conversation.Verified);
        Assert.True(conversation.NeedsReverification);
        Assert.True(conversation.AwaitsVerification);
        ChatMessage notice = Assert.Single(added);
        Assert.Equal("ChatReverifyPostQuantum", notice.NoticeKey);
        Assert.Contains(conversation.Messages, m => m.LocalId == notice.LocalId);
        Assert.False(bob.Chat.ReviewContactsWithoutMlDsa()); // nothing more to do

        // Bob cannot reply before comparing the fingerprint V2…
        ChatMessage refused = await bob.Chat.SendTextAsync(alice.Username, "no");
        Assert.Equal(ChatMessageStatus.Failed, refused.Status);

        // …and after "Verify" (the dialog of "New chat") the conversation is verified again.
        await bob.TrustAsync(alice);
        bob.Chat.MarkVerified(alice.Username);
        Assert.False(conversation.NeedsReverification);
        Assert.True(conversation.Verified);
        Assert.Equal(ChatMessageStatus.Sent, (await bob.Chat.SendTextAsync(alice.Username, "verificato")).Status);
    }

    [Fact]
    public async Task MessagesFromAContactOfNox4AreReadableButToVerify()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await bob.TrustAsync(alice);
        await alice.TrustAsync(bob);
        bob.Vault.Vault.TrustedContacts.Single(c => c.Username == alice.Username).MlDsaIdentityPublicKey = null;

        await alice.Chat.SendTextAsync(bob.Username, "dopo l'aggiornamento");
        await bob.Chat.ReceivePendingAsync();
        ChatConversation conversation = bob.Store.Find(alice.Username)!;
        Assert.Contains(conversation.Messages, m => m.IsVisible && m.Text == "dopo l'aggiornamento");
        Assert.True(conversation.AwaitsVerification);
        Assert.Equal(alice.MlDsaPublicKey, conversation.UnverifiedIdentity!.MlDsaIdentityPublicKey);

        await bob.Chat.AcceptUnverifiedIdentityAsync(alice.Username);
        Assert.Equal(alice.MlDsaPublicKey, bob.Vault.Vault.TrustedContacts.Single(c => c.Username == alice.Username).MlDsaIdentityPublicKey);
        Assert.False(conversation.AwaitsVerification);
    }

    [Fact]
    public async Task ChangedMlDsaKeyIsAChangedIdentity()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await bob.TrustAsync(alice);
        await alice.TrustAsync(bob);
        // Same classical keys, different ML-DSA key: not the identity Bob compared.
        bob.Vault.Vault.TrustedContacts.Single(c => c.Username == alice.Username).MlDsaIdentityPublicKey =
            IdentityKeys.MlDsaPublicKey(new KeyPairService().GenerateEd25519KeyPair().PrivateKey);

        await alice.Chat.SendTextAsync(bob.Username, "chi sono?");
        await bob.Chat.ReceivePendingAsync();
        ChatConversation conversation = bob.Store.Find(alice.Username)!;
        Assert.NotNull(conversation.PendingIdentity);
        Assert.Equal(alice.MlDsaPublicKey, conversation.PendingIdentity!.MlDsaIdentityPublicKey);
        Assert.Contains(conversation.Messages, m => m.Status == ChatMessageStatus.Blocked);
    }
}
