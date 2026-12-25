using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Client.Core.Chat;
using Client.Core.Models;
using Client.Core.Services;
using CryptoEngine.Services;
using Shared.DTO.Auth;

// A desktop NOX user, for the interop test of the Android app. Every command signs in as the desktop client does
// (vault, prekeys, vault saved), does one thing with Client.Core and prints JSON on one line (non-ASCII escaped,
// so the output does not depend on the console encoding).
//
//   DesktopPeer register  <server> <user> <dir>
//   DesktopPeer trust     <server> <user> <dir> <other>          new chat, fingerprint confirmed
//   DesktopPeer accept    <server> <user> <dir> <other>          first contact accepted
//   DesktopPeer send-text <server> <user> <dir> <other> <text> [replyTo]   text as "b64:" + Base64 of UTF-8 (any locale)
//   DesktopPeer send-file <server> <user> <dir> <other> <path> [replyTo]   replyTo is the localId of the message answered
//   DesktopPeer receive   <server> <user> <dir> <other>          pending messages, then the conversation
//   DesktopPeer download  <server> <user> <dir> <localId> <outputDirectory>
//   DesktopPeer keep      <server> <user> <dir> <localId>        photo or video into NOX's media folder

const string Password = "Interop-Pass-42!";
if (args.Length < 4)
{
    Console.Error.WriteLine("usage: DesktopPeer <command> <server> <user> <dir> [arguments]");
    return 2;
}

string command = args[0], server = args[1], user = args[2], dir = args[3];
var vaultService = new UserVaultService(new ArgonKeyDerivationService(), new AesGcmSymmetricService());
var keys = new KeyPairService();
var api = new ApiClient();

try
{
    if (command == "register")
    {
        var x25519 = keys.GenerateX25519KeyPair();
        var ed25519 = keys.GenerateEd25519KeyPair();
        byte[] salt = new ArgonKeyDerivationService().GeneratePayloadSalt();
        var payload = new UserKeyPayload
        {
            Version = 1,
            X25519IdentityPublicKey = x25519.PublicKey, X25519IdentityPrivateKey = x25519.PrivateKey,
            Ed25519IdentityPublicKey = ed25519.PublicKey, Ed25519IdentityPrivateKey = ed25519.PrivateKey,
            NextOneTimePreKeyId = 1
        };
        await api.RegisterAsync(server, new RegisterRequest
        {
            Username = user, Password = Password, PayloadSalt = salt,
            EncryptedKeyPayload = vaultService.EncryptVault(Password, salt, payload),
            X25519PublicKey = x25519.PublicKey, Ed25519PublicKey = ed25519.PublicKey,
            MlDsaPublicKey = IdentityKeys.MlDsaPublicKey(ed25519.PrivateKey)
        });
    }

    // Sign-in, as MainWindow does after the password.
    ClientSession session = await api.LoginAsync(server, user, Password);
    byte[] payloadKey = vaultService.DerivePayloadKey(Password, session.PayloadSalt);
    UserKeyPayload vault = vaultService.DecryptVault(payloadKey, session.EncryptedKeyPayload);
    using var vaultSession = new VaultSession(api, vaultService, session, vault, payloadKey);
    var preKeys = new PreKeyBootstrapService(keys);
    await preKeys.EnsurePreKeysAsync(api, vault);
    await vaultSession.SaveAsync();
    using ChatStore store = ChatStore.Open(ChatStore.DefaultPath(server, user, dir), ChatStore.DeriveStoreKey(payloadKey));
    var media = new ChatMediaStore(ChatMediaStore.DefaultPath(server, user, dir), ChatMediaStore.DeriveFolderKey(payloadKey));
    CryptographicOperations.ZeroMemory(payloadKey);
    var chat = new ChatService(api, vaultSession, store, preKeys, media);
    Guid? replyTo = args.Length > 6 ? Guid.Parse(args[6]) : null;

    object result;
    switch (command)
    {
        case "register":
            result = new { username = user, fingerprint = IdentityKeys.Fingerprint(user, vault.X25519IdentityPublicKey, vault.Ed25519IdentityPublicKey, IdentityKeys.MlDsaPublicKey(vault)) };
            break;
        case "trust":
        {
            // What the "New chat" dialog does once the fingerprint was compared.
            var bundle = await chat.CheckRecipientAsync(args[4]);
            vault.TrustedContacts.RemoveAll(c => string.Equals(c.Username, bundle.Username, StringComparison.OrdinalIgnoreCase));
            string fingerprint = chat.Fingerprint(bundle.Username, bundle.X25519IdentityPublicKey, bundle.Ed25519IdentityPublicKey, bundle.MlDsaIdentityPublicKey!);
            vault.TrustedContacts.Add(new TrustedContact
            {
                Username = bundle.Username,
                X25519IdentityPublicKey = bundle.X25519IdentityPublicKey,
                Ed25519IdentityPublicKey = bundle.Ed25519IdentityPublicKey,
                MlDsaIdentityPublicKey = bundle.MlDsaIdentityPublicKey,
                Fingerprint = fingerprint,
                TrustedAtUtc = DateTime.UtcNow
            });
            await vaultSession.SaveAsync();
            chat.OpenConversation(bundle.Username, verified: true);
            result = new { fingerprint };
            break;
        }
        case "accept":
            await chat.AcceptUnverifiedIdentityAsync(args[4]);
            result = new { verified = store.Find(args[4])?.Verified == true };
            break;
        case "send-text":
            string text = args[5].StartsWith("b64:", StringComparison.Ordinal) ? Encoding.UTF8.GetString(Convert.FromBase64String(args[5][4..])) : args[5];
            result = Describe(await chat.SendTextAsync(args[4], text, replyTo));
            break;
        case "send-file":
            result = Describe(await chat.SendFilesAsync(args[4], [args[5]], replyTo));
            break;
        case "receive":
        {
            int received = await chat.ReceivePendingAsync();
            ChatConversation? conversation = store.Find(args[4]);
            result = new
            {
                received,
                verified = conversation?.Verified == true,
                awaitsVerification = conversation?.UnverifiedIdentity is not null,
                messages = conversation?.Messages.Select(Describe).ToList() ?? []
            };
            break;
        }
        case "download":
        {
            var saved = await chat.DownloadAttachmentAsync(Guid.Parse(args[4]), args[5]);
            result = new { files = saved.Select(path => new { path, sha256 = Convert.ToHexString(SHA256.HashData(File.ReadAllBytes(path))) }).ToList() };
            break;
        }
        case "keep":
        {
            var id = Guid.Parse(args[4]);
            await chat.DownloadMediaAsync(id);
            var files = ChatMedia.FilesOf(store.FindMessage(id)!);
            var hashes = new List<string>();
            foreach (ChatMediaFile file in files) hashes.Add(Convert.ToHexString(SHA256.HashData(await media.ReadAsync(file))));
            result = new { files = files.Select((file, index) => new { name = file.FileName, sha256 = hashes[index] }).ToList() };
            break;
        }
        default:
            Console.Error.WriteLine("unknown command " + command);
            return 2;
    }

    Console.WriteLine(JsonSerializer.Serialize(result));
    return 0;
}
catch (Exception e)
{
    Console.Error.WriteLine(e);
    return 1;
}

static object Describe(ChatMessage message) => new
{
    localId = message.LocalId,
    direction = message.Direction.ToString(),
    kind = message.Kind.ToString(),
    status = message.Status.ToString(),
    text = message.Text,
    fileName = message.Attachment?.FileName,
    fileCount = message.Attachment?.FileCount,
    size = message.Attachment?.Size,
    replyTo = message.ReplyTo is not { } quote ? null : new { messageId = quote.MessageId, fromMe = quote.FromMe, kind = quote.Kind, text = quote.Text, fileCount = quote.FileCount }
};
