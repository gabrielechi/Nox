using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Cryptography;
using Shared.DTO.Transfers;

namespace Server.Tests;

[Collection("server")]
public class TransferTests(ServerFixture server)
{
    public static async Task<Guid> CreateAndUploadAsync(TestUser sender, string recipient, bool chatAttachment)
    {
        byte[] content = RandomNumberGenerator.GetBytes(2048);
        var create = await sender.Client.PostAsJsonAsync("api/transfers", new CreateTransferRequest
        {
            RecipientUsername = recipient,
            X3dhHeader = RandomNumberGenerator.GetBytes(100),
            IsChatAttachment = chatAttachment,
            Files = [new CreateTransferFileRequest { FileIndex = 0, FileHeader = RandomNumberGenerator.GetBytes(50), CiphertextLength = content.Length }]
        });
        Assert.Equal(HttpStatusCode.Created, create.StatusCode);
        var created = (await create.Content.ReadFromJsonAsync<CreateTransferResponse>())!;
        var body = new ByteArrayContent(content);
        body.Headers.ContentType = new MediaTypeHeaderValue("application/octet-stream");
        var upload = await sender.Client.PostAsync(created.Files[0].UploadPath.TrimStart('/'), body);
        Assert.Equal(HttpStatusCode.NoContent, upload.StatusCode);
        return created.TransferId;
    }

    [Fact]
    public async Task InboxHidesChatAttachmentsUnlessAsked()
    {
        TestUser alice = await server.RegisterAsync("alice");
        TestUser bob = await server.RegisterAsync("bob");

        Guid attachment = await CreateAndUploadAsync(alice, bob.Username, chatAttachment: true);
        Guid file = await CreateAndUploadAsync(alice, bob.Username, chatAttachment: false);

        var inbox = (await bob.Client.GetFromJsonAsync<List<TransferSummaryResponse>>("api/transfers/inbox"))!;
        Assert.Equal([file], inbox.Select(t => t.TransferId));

        var all = (await bob.Client.GetFromJsonAsync<List<TransferSummaryResponse>>("api/transfers/inbox?includeChatAttachments=true"))!;
        Assert.Equal(2, all.Count);
        Assert.Contains(all, t => t.TransferId == attachment);

        // The attachment is downloaded through the usual API.
        var detail = await bob.Client.GetAsync($"api/transfers/{attachment}");
        Assert.Equal(HttpStatusCode.OK, detail.StatusCode);
    }
}
