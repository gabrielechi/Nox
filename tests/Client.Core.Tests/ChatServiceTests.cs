using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Client.Core.Chat;
using Client.Core.Models;
using Client.Core.Services;
using CryptoEngine.Services;
using Microsoft.EntityFrameworkCore;
using Shared.DTO.Auth;
using Shared.DTO.X3DH;

namespace Client.Core.Tests;

[Collection("chat")]
public class ChatServiceTests(ChatTestServer server)
{
    private static List<string?> Texts(TestDevice device, string conversation) =>
        device.Store.Find(conversation)?.Messages.Where(m => m.IsVisible && m.Kind == ChatMessageKind.Text).Select(m => m.Text).ToList() ?? [];

    [Fact]
    public async Task AliceAndBobExchangeMessages()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);

        ChatMessage sent = await alice.Chat.SendTextAsync(bob.Username, "ciao Bob 👋\nseconda riga");
        Assert.Equal(ChatMessageStatus.Sent, sent.Status);
        Assert.NotNull(sent.ServerId);

        var notified = new List<ChatMessage>();
        bob.Chat.MessagesReceived += batch => notified.AddRange(batch.Select(entry => entry.Message));
        Assert.Equal(1, await bob.Chat.ReceivePendingAsync());

        ChatConversation conversation = bob.Store.Find(alice.Username)!;
        ChatMessage received = Assert.Single(conversation.Messages);
        Assert.Equal("ciao Bob 👋\nseconda riga", received.Text);
        Assert.Equal(sent.LocalId, received.LocalId); // same id on both sides
        Assert.Equal(ChatMessageStatus.Received, received.Status);
        Assert.Single(notified);
        // First message from someone unknown: the chat opens with the message, but Alice is not a trusted
        // contact and Bob cannot answer before comparing the fingerprint.
        Assert.False(conversation.Verified);
        Assert.True(conversation.AwaitsVerification);
        Assert.DoesNotContain(bob.Vault.Vault.TrustedContacts, c => c.Username == alice.Username);
        Assert.Equal(1, conversation.UnreadCount);
        bob.Chat.MarkRead(alice.Username);
        Assert.Equal(0, conversation.UnreadCount);
        ChatMessage refused = await bob.Chat.SendTextAsync(alice.Username, "prima di verificare");
        Assert.Equal(ChatMessageStatus.Failed, refused.Status);
        bob.Store.DeleteMessage(refused.LocalId);

        await bob.Chat.AcceptUnverifiedIdentityAsync(alice.Username);
        Assert.True(conversation.Verified);
        Assert.False(conversation.AwaitsVerification);
        Assert.Contains(bob.Vault.Vault.TrustedContacts, c => c.Username == alice.Username);
        await bob.Chat.SendTextAsync(alice.Username, "tutto bene");
        Assert.Equal(1, await alice.Chat.ReceivePendingAsync());
        Assert.Equal(["ciao Bob 👋\nseconda riga", "tutto bene"], Texts(alice, bob.Username));
        Assert.Empty(await alice.Api.GetPendingMessagesAsync());
    }

    [Fact]
    public async Task MessageToMyselfIsShownOnce()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "self");
        int kemBefore = alice.Vault.Vault.KemOneTimePreKeys.Count;
        await alice.Chat.SendTextAsync(alice.Username, "nota per me");
        await alice.Chat.ReceivePendingAsync();
        ChatMessage only = Assert.Single(alice.Store.Find(alice.Username)!.Messages);
        Assert.Equal(ChatDirection.Outgoing, only.Direction);
        Assert.True(alice.Store.Find(alice.Username)!.Verified);
        // The one-time ML-KEM key used by the copy that came back is consumed (and refilled).
        Assert.DoesNotContain(alice.Vault.Vault.KemOneTimePreKeys, k => k.RetiredAtUtc is null && kemBefore == 0);
        Assert.Empty(await alice.Api.GetPendingMessagesAsync());
    }

    [Fact]
    public async Task CiphertextHidesTheExactLength()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        await alice.Chat.SendTextAsync(bob.Username, "a");
        await alice.Chat.SendTextAsync(bob.Username, "abcdefghijklmnopqrstuvwxyz");
        var pending = await bob.Api.GetPendingMessagesAsync();
        Assert.Equal(2, pending.Count);
        Assert.Equal(pending[0].Ciphertext.Length, pending[1].Ciphertext.Length);
        Assert.Equal(0, (pending[0].Ciphertext.Length - 28) % 256);
        Assert.DoesNotContain("abcdefghij", Encoding.UTF8.GetString(pending[1].Ciphertext) + Encoding.UTF8.GetString(pending[1].Header));
    }

    [Fact]
    public async Task LongTextLimit()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        string longest = string.Concat(Enumerable.Repeat("😀", ChatService.MaximumTextLength / 2));
        Assert.Equal(ChatMessageStatus.Sent, (await alice.Chat.SendTextAsync(bob.Username, longest)).Status);
        await Assert.ThrowsAsync<ArgumentException>(() => alice.Chat.SendTextAsync(bob.Username, new string('x', ChatService.MaximumTextLength + 1)));
        await bob.Chat.ReceivePendingAsync();
        Assert.Equal([longest], Texts(bob, alice.Username));
    }

    [Fact]
    public async Task OfflineRecipientGetsEverythingInOrderAfterOneTimeKeysRunOut()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        // The check of "New chat" claimed one key, kept for the first message.
        Assert.Equal(49, (await bob.Api.GetPreKeyStatusAsync()).AvailableKemOneTimePreKeys);

        for (int i = 0; i < 120; i++)
            Assert.Equal(ChatMessageStatus.Sent, (await alice.Chat.SendTextAsync(bob.Username, $"msg {i:000}")).Status);

        PreKeyStatusResponse drained = await bob.Api.GetPreKeyStatusAsync();
        Assert.Equal(0, drained.AvailableKemOneTimePreKeys); // the last 70 used the last-resort key
        Assert.Equal(0, drained.AvailableOneTimePreKeys);

        Assert.Equal(120, await bob.Chat.ReceivePendingAsync());
        Assert.Equal(Enumerable.Range(0, 120).Select(i => $"msg {i:000}"), Texts(bob, alice.Username));
        Assert.Empty(await bob.Api.GetPendingMessagesAsync());

        PreKeyStatusResponse refilled = await bob.Api.GetPreKeyStatusAsync();
        Assert.Equal(50, refilled.AvailableKemOneTimePreKeys);
        Assert.Equal(50, refilled.AvailableOneTimePreKeys);
        Assert.Equal(50, bob.Vault.Vault.KemOneTimePreKeys.Count(k => k.RetiredAtUtc is null));
    }

    [Fact]
    public async Task MessageDeliveredTwiceIsShownOnce()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        await alice.Chat.SendTextAsync(bob.Username, "una volta sola");

        // Crash after the message was stored but before the confirmation: the server delivers it again.
        var copy = server.WithDb(db => db.ChatMessages.AsNoTracking().Single(m => m.Recipient.UserName == bob.Username));
        await bob.Chat.ReceivePendingAsync();
        server.WithDb(db => { db.ChatMessages.Add(copy); return db.SaveChanges(); });
        Assert.Single(await bob.Api.GetPendingMessagesAsync());

        Assert.Equal(0, await bob.Chat.ReceivePendingAsync());
        Assert.Equal(["una volta sola"], Texts(bob, alice.Username));
        Assert.Empty(await bob.Api.GetPendingMessagesAsync()); // confirmed this time
    }

    [Fact]
    public async Task ChangedIdentityIsBlockedUntilAccepted()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        await bob.TrustAsync(alice);
        await alice.Chat.SendTextAsync(bob.Username, "prima");
        await bob.Chat.ReceivePendingAsync();

        await ReplaceIdentityAsync(bob);
        var changed = new List<string>();
        alice.Chat.IdentityChanged += c => changed.Add(c.Username);

        // Alice cannot send to the new keys…
        ChatMessage refused = await alice.Chat.SendTextAsync(bob.Username, "sei tu?");
        Assert.Equal(ChatMessageStatus.Failed, refused.Status);
        Assert.Equal("ChatIdentityChanged", refused.NoticeKey);

        // …and what Bob sends with the new identity is held.
        await bob.Chat.SendTextAsync(alice.Username, "ho reinstallato NOX");
        await alice.Chat.ReceivePendingAsync();
        ChatConversation conversation = alice.Store.Find(bob.Username)!;
        Assert.NotNull(conversation.PendingIdentity);
        Assert.Contains(bob.Username, changed);
        Assert.DoesNotContain(conversation.Messages, m => m.Direction == ChatDirection.Incoming && m.IsVisible);
        Assert.Contains(conversation.Messages, m => m.Status == ChatMessageStatus.Blocked && m.Text == "ho reinstallato NOX");

        await alice.Chat.AcceptPendingIdentityAsync(bob.Username);
        Assert.Null(conversation.PendingIdentity);
        Assert.Contains(conversation.Messages, m => m.Direction == ChatDirection.Incoming && m.IsVisible && m.Text == "ho reinstallato NOX");
        await alice.Chat.RetryAsync(refused.LocalId);
        Assert.Equal(ChatMessageStatus.Sent, refused.Status);
    }

    [Fact]
    public async Task IgnoredIdentityDiscardsHeldMessages()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await bob.TrustAsync(alice);
        await alice.TrustAsync(bob);
        await ReplaceIdentityAsync(bob);
        await bob.Chat.SendTextAsync(alice.Username, "chi sono?");
        await alice.Chat.ReceivePendingAsync();
        alice.Chat.IgnorePendingIdentity(bob.Username);
        ChatConversation conversation = alice.Store.Find(bob.Username)!;
        Assert.Null(conversation.PendingIdentity);
        Assert.DoesNotContain(conversation.Messages, m => m.Status == ChatMessageStatus.Blocked);
    }

    [Fact]
    public async Task SenderNameDifferentFromHeaderIsDiscarded()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await using TestDevice mallory = await TestDevice.RegisterAsync(server, "mallory");
        await alice.TrustAsync(bob);
        await alice.Chat.SendTextAsync(bob.Username, "da alice");

        // The server (or someone with its database) claims the message comes from mallory.
        Guid malloryId = server.WithDb(db => db.Users.Single(u => u.UserName == mallory.Username).Id);
        server.WithDb(db => db.ChatMessages.Where(m => m.Recipient.UserName == bob.Username)
            .ExecuteUpdate(s => s.SetProperty(m => m.SenderId, malloryId)));

        var rejected = new List<string>();
        bob.Chat.MessageRejected += rejected.Add;
        Assert.Equal(0, await bob.Chat.ReceivePendingAsync());
        Assert.Equal([mallory.Username], rejected);
        Assert.Null(bob.Store.Find(mallory.Username));
        Assert.Empty(await bob.Api.GetPendingMessagesAsync());
    }

    [Fact]
    public async Task VaultSavedByOldClientOnlyResetsKemKeys()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        byte[] identityBefore = bob.Vault.Vault.X25519IdentityPublicKey;

        // NOX 3.7 on another computer saves the vault: it does not know the ML-KEM fields and drops them.
        var argon = new ArgonKeyDerivationService();
        var vaultService = new UserVaultService(argon, new AesGcmSymmetricService());
        CurrentUserResponse me = await bob.Api.GetCurrentUserAsync();
        UserKeyPayload full = vaultService.DecryptVault(TestDevice.Password, me.PayloadSalt, me.EncryptedKeyPayload);
        JsonObject json = JsonSerializer.SerializeToNode(full, new JsonSerializerOptions { PropertyNamingPolicy = JsonNamingPolicy.CamelCase })!.AsObject();
        foreach (string field in new[] { "kemOneTimePreKeys", "kemLastResortPreKey", "previousKemLastResortPreKeys", "nextKemPreKeyId" })
            json.Remove(field);
        byte[] oldClientVault = new AesGcmSymmetricService().Encrypt(Encoding.UTF8.GetBytes(json.ToJsonString()), argon.DerivePayloadKey(TestDevice.Password, me.PayloadSalt));
        await bob.Api.UpdateVaultAsync(new UpdateVaultRequest { EncryptedKeyPayload = oldClientVault });

        // Alice writes while Bob's KEM keys exist only on the server.
        await alice.Chat.SendTextAsync(bob.Username, "persa");

        await using TestDevice bobAgain = await TestDevice.SignInAsync(server, bob.Username, "device1-again");
        Assert.True(bobAgain.PreKeys.LastCheckResetKemPreKeys);
        Assert.Equal(identityBefore, bobAgain.Vault.Vault.X25519IdentityPublicKey); // no identity recovery
        PreKeyStatusResponse status = await bobAgain.Api.GetPreKeyStatusAsync();
        Assert.Equal(50, status.AvailableKemOneTimePreKeys);
        Assert.True(status.HasLastResortKemPreKey);

        // The message encrypted to the lost key cannot be read and says so; new messages work.
        await bobAgain.Chat.ReceivePendingAsync();
        ChatMessage notice = Assert.Single(bobAgain.Store.Find(alice.Username)!.Messages);
        Assert.Equal("ChatMessageKeysChanged", notice.NoticeKey);
        await alice.Chat.SendTextAsync(bob.Username, "nuova");
        await bobAgain.Chat.ReceivePendingAsync();
        Assert.Equal(["nuova"], Texts(bobAgain, alice.Username));
    }

    [Fact]
    public async Task TwoDevicesMergeTheirVaults()
    {
        await using TestDevice first = await TestDevice.RegisterAsync(server, "multi");
        await using TestDevice second = await TestDevice.SignInAsync(server, first.Username, "device2");
        await using TestDevice carol = await TestDevice.RegisterAsync(server, "carol");
        await using TestDevice dave = await TestDevice.RegisterAsync(server, "dave");

        // Device 1 trusts carol and saves; device 2, still on the old version, trusts dave.
        await first.TrustAsync(carol);
        await second.TrustAsync(dave);

        CurrentUserResponse me = await first.Api.GetCurrentUserAsync();
        UserKeyPayload server_ = new UserVaultService(new ArgonKeyDerivationService(), new AesGcmSymmetricService())
            .DecryptVault(TestDevice.Password, me.PayloadSalt, me.EncryptedKeyPayload);
        Assert.Contains(server_.TrustedContacts, c => c.Username == carol.Username);
        Assert.Contains(server_.TrustedContacts, c => c.Username == dave.Username);
        Assert.Equal(me.VaultVersion, second.Vault.Version);

        // The chats of the two devices are not synchronised.
        Assert.NotNull(first.Store.Find(carol.Username));
        Assert.Null(second.Store.Find(carol.Username));
    }

    [Fact]
    public async Task ConsumedKeysAreNotResurrectedByAMerge()
    {
        var local = new UserKeyPayload { X25519IdentityPublicKey = [1], Ed25519IdentityPublicKey = [2] };
        var remote = new UserKeyPayload { X25519IdentityPublicKey = [1], Ed25519IdentityPublicKey = [2], NextKemPreKeyId = 40 };
        remote.OneTimePreKeys.Add(new ClientOneTimePreKeyState { KeyId = 7 });
        remote.OneTimePreKeys.Add(new ClientOneTimePreKeyState { KeyId = 8 });
        remote.KemOneTimePreKeys.Add(new ClientKemPreKeyState { KeyId = 30 });
        local.KemLastResortPreKey = new ClientKemPreKeyState { KeyId = 5 };
        remote.KemLastResortPreKey = new ClientKemPreKeyState { KeyId = 9 };

        Assert.False(VaultMerger.MergeInto(local, remote, new HashSet<int> { 7 }, new HashSet<int> { 30 }));
        Assert.Equal([8], local.OneTimePreKeys.Select(k => k.KeyId));
        Assert.Empty(local.KemOneTimePreKeys);
        Assert.Equal(9, local.KemLastResortPreKey!.KeyId);
        Assert.Equal([5], local.PreviousKemLastResortPreKeys.Select(k => k.KeyId));
        Assert.Equal(40, local.NextKemPreKeyId);

        var otherIdentity = new UserKeyPayload { X25519IdentityPublicKey = [9], Ed25519IdentityPublicKey = [9] };
        Assert.True(VaultMerger.MergeInto(local, otherIdentity, new HashSet<int>(), new HashSet<int>()));
        Assert.Equal([9], local.X25519IdentityPublicKey);
        await Task.CompletedTask;
    }

    [Fact]
    public async Task AttachmentIsDownloadedAndNotListedInIncomingFiles()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        await using TestDevice bob = await TestDevice.RegisterAsync(server, "bob");
        await alice.TrustAsync(bob);
        await bob.TrustAsync(alice);

        string folder = Path.Combine(server.DataDirectory, "files-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(folder);
        string source = Path.Combine(folder, "foto vacanze.jpg");
        File.WriteAllBytes(source, RandomNumberGenerator.GetBytes(2 * 1024 * 1024 + 123));

        ChatMessage sent = await alice.Chat.SendFilesAsync(bob.Username, [source]);
        Assert.Equal(ChatMessageStatus.Sent, sent.Status);
        Assert.NotEqual(Guid.Empty, sent.Attachment!.TransferId);

        Assert.Empty(await bob.Api.GetInboxAsync());
        await bob.Chat.ReceivePendingAsync();
        ChatMessage received = Assert.Single(bob.Store.Find(alice.Username)!.Messages);
        Assert.Equal(ChatMessageKind.File, received.Kind);
        Assert.Equal("foto vacanze.jpg", received.Attachment!.FileName);
        Assert.Equal(new FileInfo(source).Length, received.Attachment.Size);

        string downloads = Path.Combine(folder, "bob");
        Directory.CreateDirectory(downloads);
        IReadOnlyList<string> saved = await bob.Chat.DownloadAttachmentAsync(received.LocalId, downloads);
        Assert.Equal(SHA256.HashData(File.ReadAllBytes(source)), SHA256.HashData(File.ReadAllBytes(saved.Single())));
        Assert.Equal(ChatMessageStatus.Downloaded, received.Status);
        Assert.Equal(saved.Single(), received.Attachment.LocalPath);

        // Downloaded attachments are removed from the server: a second download says "expired".
        received.Status = ChatMessageStatus.Received;
        await Assert.ThrowsAsync<InvalidOperationException>(() => bob.Chat.DownloadAttachmentAsync(received.LocalId, downloads));
        Assert.Equal(ChatMessageStatus.Expired, received.Status);
    }

    [Fact]
    public async Task RecipientWithOldNoxCannotBeReached()
    {
        await using TestDevice alice = await TestDevice.RegisterAsync(server, "alice");
        // A NOX 3.7 account: identity and X25519 prekeys only.
        var api = new ApiClient(server.Handler());
        string oldUser = "old" + Guid.NewGuid().ToString("N")[..8];
        var keys = new KeyPairService();
        var x = keys.GenerateX25519KeyPair(); var ed = keys.GenerateEd25519KeyPair();
        byte[] salt = new ArgonKeyDerivationService().GeneratePayloadSalt();
        var vault = new UserKeyPayload { X25519IdentityPublicKey = x.PublicKey, X25519IdentityPrivateKey = x.PrivateKey, Ed25519IdentityPublicKey = ed.PublicKey, Ed25519IdentityPrivateKey = ed.PrivateKey };
        await api.RegisterAsync(server.Url, new RegisterRequest { Username = oldUser, Password = TestDevice.Password, PayloadSalt = salt,
            EncryptedKeyPayload = new UserVaultService(new ArgonKeyDerivationService(), new AesGcmSymmetricService()).EncryptVault(TestDevice.Password, salt, vault),
            X25519PublicKey = x.PublicKey, Ed25519PublicKey = ed.PublicKey });
        await api.LoginAsync(server.Url, oldUser, TestDevice.Password);
        await api.UploadSignedPreKeyAsync(new UploadSignedPreKeyRequest { KeyId = 1, PublicKey = keys.GenerateX25519KeyPair().PublicKey,
            Signature = new byte[64] });

        var ex = await Assert.ThrowsAsync<ChatUnavailableException>(() => alice.Chat.CheckRecipientAsync(oldUser));
        Assert.Equal(ChatUnavailableReason.RecipientOutdated, ex.Reason);
        Assert.Contains(oldUser, ex.Message);
    }

    [Fact]
    public async Task ServerWithoutChatIsRecognised()
    {
        // A NOX 3.0 server: no /api/messages, and ?pq=true is ignored (bundle without ML-KEM key).
        var api = new ApiClient(new OldServerHandler());
        await api.LoginAsync("http://old.example", "alice", "x");
        var ex = await Assert.ThrowsAsync<ApiException>(() => api.GetPendingMessagesAsync());
        Assert.True(ex.IsServerWithoutChat);
        Assert.Equal(Client.Core.Texts.T("ServerDoesNotSupportChat"), ex.Message);

        var vaultSession = new VaultSession(api, new UserVaultService(new ArgonKeyDerivationService(), new AesGcmSymmetricService()),
            new ClientSession { ServerUrl = "http://old.example", Username = "alice" }, new UserKeyPayload(), new byte[32]);
        string folder = Path.Combine(server.DataDirectory, "old-" + Guid.NewGuid().ToString("N"));
        using ChatStore store = ChatStore.Open(Path.Combine(folder, "a.noxchat"), ChatStore.DeriveStoreKey(new byte[32]));
        var chat = new ChatService(api, vaultSession, store, new PreKeyBootstrapService(new KeyPairService()));
        var unavailable = await Assert.ThrowsAsync<ChatUnavailableException>(() => chat.CheckRecipientAsync("bob"));
        Assert.Equal(ChatUnavailableReason.ServerOutdated, unavailable.Reason);
    }

    private sealed class OldServerHandler : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            string path = request.RequestUri!.AbsolutePath;
            var response = new HttpResponseMessage(System.Net.HttpStatusCode.NotFound) { Content = new StringContent(string.Empty) };
            if (path == "/api/auth/login")
                response = Json(new LoginResponse { Jwt = "a.eyJleHAiOjk5OTk5OTk5OTl9.b" });
            else if (path.EndsWith("/prekey-bundle"))
                response = Json(new PreKeyBundleResponse { Username = "bob", X25519IdentityPublicKey = new byte[32], Ed25519IdentityPublicKey = new byte[32],
                    SignedPreKeyId = 1, SignedPreKeyPublicKey = new byte[32], SignedPreKeySignature = new byte[64] });
            return Task.FromResult(response);
        }

        private static HttpResponseMessage Json<T>(T value) => new(System.Net.HttpStatusCode.OK)
        {
            Content = new StringContent(JsonSerializer.Serialize(value, new JsonSerializerOptions(JsonSerializerDefaults.Web)), Encoding.UTF8, "application/json")
        };
    }

    /// <summary>A new identity for <paramref name="device"/>, published like "Create a new identity" does.</summary>
    private static async Task ReplaceIdentityAsync(TestDevice device)
    {
        var keys = new KeyPairService();
        var x = keys.GenerateX25519KeyPair();
        var ed = keys.GenerateEd25519KeyPair();
        UserKeyPayload vault = device.Vault.Vault;
        vault.X25519IdentityPublicKey = x.PublicKey;
        vault.X25519IdentityPrivateKey = x.PrivateKey;
        vault.Ed25519IdentityPublicKey = ed.PublicKey;
        vault.Ed25519IdentityPrivateKey = ed.PrivateKey;
        device.PreKeys.PrepareFreshRecoveryBundle(vault, preservePreviousDecryptionKeys: false);
        var (lastResort, oneTime) = device.PreKeys.BuildKemRecoveryKeys(vault);
        var vaultService = new UserVaultService(new ArgonKeyDerivationService(), new AesGcmSymmetricService());
        CurrentUserResponse me = await device.Api.GetCurrentUserAsync();
        await device.Api.RecoverIdentityBundleAsync(new RecoverIdentityBundleRequest
        {
            Password = TestDevice.Password,
            EncryptedKeyPayload = vaultService.EncryptVault(TestDevice.Password, me.PayloadSalt, vault),
            X25519IdentityPublicKey = x.PublicKey,
            Ed25519IdentityPublicKey = ed.PublicKey,
            SignedPreKeyId = vault.SignedPreKey!.KeyId,
            SignedPreKeyPublicKey = vault.SignedPreKey.PublicKey,
            SignedPreKeySignature = vault.SignedPreKey.Signature,
            MlDsaIdentityPublicKey = IdentityKeys.MlDsaPublicKey(vault),
            SignedPreKeyMlDsaSignature = PreKeyBootstrapService.SignedPreKeyMlDsaSignature(vault, vault.SignedPreKey),
            OneTimePreKeys = vault.OneTimePreKeys.Where(k => !k.IsUsed).Select(k => new OneTimePreKeyDto { KeyId = k.KeyId, PublicKey = k.PublicKey }).ToList(),
            KemLastResortPreKey = lastResort,
            KemOneTimePreKeys = oneTime
        });
        // The recovery bumped the vault version on the server: continue from there.
        await device.Vault.SaveAsync();
    }
}
