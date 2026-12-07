using Client.Core.Models;
using Shared.DTO;
using Shared.DTO.Auth;
using Shared.DTO.Chat;
using Shared.DTO.Transfers;
using Shared.DTO.X3DH;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;

namespace Client.Core.Services
{
    public class ApiClient
    {
        private readonly HttpMessageHandler? _handler;
        private HttpClient _httpClient;

        public ApiClient() : this(null) { }

        /// <param name="handler">Optional transport (tests: in-process server). Null = normal network.</param>
        public ApiClient(HttpMessageHandler? handler)
        {
            _handler = handler;
            _httpClient = CreateHttpClient(null);
        }

        public string? Jwt { get; private set; }

        public string? ServerUrl { get; private set; }

        /// <summary>Transport given to the constructor, reused by the real-time connection.</summary>
        public HttpMessageHandler? MessageHandler => _handler;

        /// <summary>Expiry of the current sign-in token (from its "exp" claim), or null when unknown.</summary>
        public DateTime? JwtExpiresAtUtc => ReadJwtExpiry(Jwt);

        public void ClearAuthentication()
        {
            Jwt = null;
            _httpClient.DefaultRequestHeaders.Authorization = null;
        }

        private HttpClient CreateHttpClient(Uri? baseAddress, TimeSpan? timeout = null)
        {
            var client = _handler is null ? new HttpClient() : new HttpClient(_handler, disposeHandler: false);
            if (baseAddress is not null)
                client.BaseAddress = baseAddress;
            if (timeout is not null)
                client.Timeout = timeout.Value;
            return client;
        }

        private void ConfigureServerUrl(string serverUrl)
        {
            if (string.IsNullOrWhiteSpace(serverUrl))
                throw new ArgumentException(Texts.T("TheServerAddressIsRequired"), nameof(serverUrl));

            string normalizedServerUrl = serverUrl.Trim().TrimEnd('/');

            if (ServerUrl == normalizedServerUrl)
                return;

            _httpClient.Dispose();
            _httpClient = CreateHttpClient(new Uri(normalizedServerUrl + "/"));

            ServerUrl = normalizedServerUrl;

            if (!string.IsNullOrWhiteSpace(Jwt))
            {
                _httpClient.DefaultRequestHeaders.Authorization =
                    new AuthenticationHeaderValue("Bearer", Jwt);
            }
        }

        public async Task<ClientSession> LoginAsync(
            string serverUrl,
            string username,
            string password,
            CancellationToken cancellationToken = default)
        {
            ConfigureServerUrl(serverUrl);

            var request = new LoginRequest
            {
                Username = username,
                Password = password
            };

            HttpResponseMessage response = await _httpClient.PostAsJsonAsync(
                "api/auth/login",
                request,
                cancellationToken);

            await EnsureSuccessAsync(response, ApiOperation.Login, cancellationToken);

            LoginResponse loginResponse = await response.Content.ReadFromJsonAsync<LoginResponse>(
                cancellationToken: cancellationToken)
                ?? throw new InvalidOperationException(Texts.T("TheServerReturnedAnInvalidSign"));

            Jwt = loginResponse.Jwt;

            _httpClient.DefaultRequestHeaders.Authorization =
                new AuthenticationHeaderValue("Bearer", Jwt);

            return new ClientSession
            {
                ServerUrl = ServerUrl ?? serverUrl,
                Username = username,
                Jwt = loginResponse.Jwt,
                PayloadSalt = loginResponse.PayloadSalt,
                EncryptedKeyPayload = loginResponse.EncryptedKeyPayload,
                X25519PublicKey = loginResponse.X25519PublicKey,
                Ed25519PublicKey = loginResponse.Ed25519PublicKey,
                VaultVersion = loginResponse.VaultVersion
            };
        }

        public async Task CheckHealthAsync(
            string serverUrl,
            CancellationToken cancellationToken = default)
        {
            ConfigureServerUrl(serverUrl);

            HttpResponseMessage response = await _httpClient.GetAsync(
                "api/health",
                cancellationToken);

            await EnsureSuccessAsync(response, ApiOperation.ConnectionCheck, cancellationToken);
        }

        public async Task<bool> UsernameExistsAsync(string username, CancellationToken cancellationToken = default)
        {
            using var response = await _httpClient.PostAsJsonAsync("api/auth/username-exists",
                new UsernameLookupRequest(username), cancellationToken);
            if (response.StatusCode == HttpStatusCode.NotFound)
                throw new InvalidOperationException(Texts.T("ThisServerDoesNotSupportUsername"));
            await EnsureSuccessAsync(response, ApiOperation.UsernameLookup, cancellationToken);
            return await response.Content.ReadFromJsonAsync<bool>(cancellationToken);
        }

        public async Task<CurrentUserResponse> GetCurrentUserAsync(
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            HttpResponseMessage httpResponse = await _httpClient.GetAsync("api/auth/me", cancellationToken);
            await EnsureSuccessAsync(httpResponse, ApiOperation.CurrentUser, cancellationToken);
            CurrentUserResponse? response = await httpResponse.Content.ReadFromJsonAsync<CurrentUserResponse>(
                cancellationToken: cancellationToken);

            return response ?? throw new InvalidOperationException(Texts.T("TheServerReturnedAnInvalidUser"));
        }

        public async Task RegisterAsync(
                string serverUrl,
                RegisterRequest request,
                CancellationToken cancellationToken = default)
        {
            ConfigureServerUrl(serverUrl);

            HttpResponseMessage response = await _httpClient.PostAsJsonAsync(
                "api/auth/register",
                request,
                cancellationToken);

            await EnsureSuccessAsync(response, ApiOperation.Registration, cancellationToken);
        }

        public async Task<PreKeyStatusResponse> GetPreKeyStatusAsync(
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            HttpResponseMessage httpResponse = await _httpClient.GetAsync("api/prekeys/status", cancellationToken);
            await EnsureSuccessAsync(httpResponse, ApiOperation.PreKeyStatus, cancellationToken);
            PreKeyStatusResponse? response = await httpResponse.Content.ReadFromJsonAsync<PreKeyStatusResponse>(
                cancellationToken: cancellationToken);

            return response ?? throw new InvalidOperationException(Texts.T("TheServerReturnedInvalidPreKey"));
        }

        public async Task UploadSignedPreKeyAsync(
            UploadSignedPreKeyRequest request,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            HttpResponseMessage response = await _httpClient.PostAsJsonAsync(
                "api/prekeys/signed",
                request,
                cancellationToken);

            await EnsureSuccessAsync(response, ApiOperation.PreKeyUpload, cancellationToken);
        }

        public async Task UploadOneTimePreKeysAsync(
            UploadOneTimePreKeysRequest request,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            HttpResponseMessage response = await _httpClient.PostAsJsonAsync(
                "api/prekeys/one-time",
                request,
                cancellationToken);

            await EnsureSuccessAsync(response, ApiOperation.PreKeyUpload, cancellationToken);
        }

        public async Task UploadKemOneTimePreKeysAsync(
            UploadKemOneTimePreKeysRequest request,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();
            using HttpResponseMessage response = await _httpClient.PostAsJsonAsync("api/prekeys/kem/one-time", request, cancellationToken);
            await EnsureSuccessAsync(response, ApiOperation.KemPreKeyUpload, cancellationToken);
        }

        public async Task UploadKemLastResortPreKeyAsync(
            KemPreKeyDto request,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();
            using HttpResponseMessage response = await _httpClient.PutAsJsonAsync("api/prekeys/kem/last-resort", request, cancellationToken);
            await EnsureSuccessAsync(response, ApiOperation.KemPreKeyUpload, cancellationToken);
        }

        /// <summary>Publishes the ML-DSA-65 identity key of an account created before NOX 5.0.</summary>
        public async Task SetMlDsaIdentityKeyAsync(
            byte[] publicKey,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();
            using HttpResponseMessage response = await _httpClient.PutAsJsonAsync(
                "api/prekeys/mldsa-identity", new SetMlDsaIdentityKeyRequest { PublicKey = publicKey }, cancellationToken);
            await EnsureSuccessAsync(response, ApiOperation.PreKeyUpload, cancellationToken);
        }

        public async Task ResetKemPreKeysAsync(
            ResetKemPreKeysRequest request,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();
            using HttpResponseMessage response = await _httpClient.PutAsJsonAsync("api/prekeys/kem/reset", request, cancellationToken);
            await EnsureSuccessAsync(response, ApiOperation.KemPreKeyUpload, cancellationToken);
        }

        public async Task RecoverIdentityBundleAsync(
            RecoverIdentityBundleRequest request,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            HttpResponseMessage response = await _httpClient.PutAsJsonAsync(
                "api/prekeys/recover-bundle",
                request,
                cancellationToken);

            await EnsureSuccessAsync(response, ApiOperation.IdentityRecovery, cancellationToken);
        }

        /// <summary>
        /// Saves the encrypted vault. With <see cref="UpdateVaultRequest.ExpectedVaultVersion"/> a newer vault
        /// saved by another device is not overwritten: the result then carries it (<see cref="VaultSaveResult.Conflict"/>).
        /// </summary>
        public async Task<VaultSaveResult> UpdateVaultAsync(
            UpdateVaultRequest request,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            using HttpResponseMessage response = await _httpClient.PutAsJsonAsync(
                "api/auth/vault",
                request,
                cancellationToken);

            if (response.StatusCode == HttpStatusCode.Conflict && request.ExpectedVaultVersion is not null)
            {
                VaultConflictResponse? conflict = null;
                try
                {
                    conflict = await response.Content.ReadFromJsonAsync<VaultConflictResponse>(cancellationToken: cancellationToken);
                }
                catch (JsonException)
                {
                }

                if (conflict is not null && conflict.EncryptedKeyPayload.Length > 0)
                    return new VaultSaveResult(false, conflict.VaultVersion, conflict);
            }

            await EnsureSuccessAsync(response, ApiOperation.VaultUpdate, cancellationToken);

            long? version = null;
            if (response.StatusCode == HttpStatusCode.OK)
            {
                try
                {
                    version = (await response.Content.ReadFromJsonAsync<UpdateVaultResponse>(cancellationToken: cancellationToken))?.VaultVersion;
                }
                catch (JsonException)
                {
                }
            }

            return new VaultSaveResult(true, version, null);
        }

        public async Task<PreKeyBundleResponse> GetPreKeyBundleAsync(
                string username,
                CancellationToken cancellationToken = default) =>
            await GetPreKeyBundleAsync(username, pq: false, cancellationToken);

        /// <param name="pq">
        /// True for the chat: the server also gives (and consumes) an ML-KEM prekey. A 409 then means that the
        /// recipient has not updated NOX yet (<see cref="ApiException.IsRecipientWithoutChat"/>).
        /// </param>
        /// <param name="mlDsa">
        /// NOX 5.0: only a bundle with the ML-DSA-65 identity key and ML-DSA signatures on both prekeys (409 otherwise,
        /// nothing claimed). A server older than 5.0 ignores it and answers without them.
        /// </param>
        public async Task<PreKeyBundleResponse> GetPreKeyBundleAsync(
                string username,
                bool pq,
                CancellationToken cancellationToken = default) =>
            await GetPreKeyBundleAsync(username, pq, mlDsa: false, cancellationToken);

        public async Task<PreKeyBundleResponse> GetPreKeyBundleAsync(
                string username,
                bool pq,
                bool mlDsa,
                CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            if (string.IsNullOrWhiteSpace(username))
                throw new ArgumentException(Texts.T("EnterTheRecipientSUsernameAlt"), nameof(username));

            string escapedUsername = Uri.EscapeDataString(username.Trim());

            HttpResponseMessage response = await _httpClient.GetAsync(
                $"api/users/{escapedUsername}/prekey-bundle" + (mlDsa ? "?pq=true&mldsa=true" : pq ? "?pq=true" : string.Empty),
                cancellationToken);

            await EnsureSuccessAsync(response, pq || mlDsa ? ApiOperation.ChatBundleRequest : ApiOperation.BundleRequest, cancellationToken);

            PreKeyBundleResponse? bundle = await response.Content.ReadFromJsonAsync<PreKeyBundleResponse>(
                cancellationToken: cancellationToken);

            return bundle ?? throw new InvalidOperationException(Texts.T("TheServerReturnedAnInvalidPre"));
        }

        public async Task<SendChatMessageResponse> SendChatMessageAsync(
            SendChatMessageRequest request,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();
            using HttpResponseMessage response = await _httpClient.PostAsJsonAsync("api/messages", request, cancellationToken);
            await EnsureSuccessAsync(response, ApiOperation.MessageSend, cancellationToken);
            return await response.Content.ReadFromJsonAsync<SendChatMessageResponse>(cancellationToken: cancellationToken)
                ?? throw new InvalidOperationException(Texts.T("TheServerReturnedInvalidData"));
        }

        public async Task<List<PendingChatMessageResponse>> GetPendingMessagesAsync(
            int limit = 100,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();
            using HttpResponseMessage response = await _httpClient.GetAsync($"api/messages/pending?limit={limit}", cancellationToken);
            await EnsureSuccessAsync(response, ApiOperation.MessagePending, cancellationToken);
            return await response.Content.ReadFromJsonAsync<List<PendingChatMessageResponse>>(cancellationToken: cancellationToken) ?? [];
        }

        public async Task AcknowledgeMessagesAsync(
            IReadOnlyCollection<Guid> messageIds,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();
            if (messageIds.Count == 0)
                return;
            using HttpResponseMessage response = await _httpClient.PostAsJsonAsync("api/messages/ack",
                new AckChatMessagesRequest { MessageIds = messageIds.ToList() }, cancellationToken);
            await EnsureSuccessAsync(response, ApiOperation.MessageAck, cancellationToken);
        }

        public async Task<CreateTransferResponse> CreateTransferAsync(
                CreateTransferRequest request,
                CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            HttpResponseMessage response = await _httpClient.PostAsJsonAsync(
                "api/transfers",
                request,
                cancellationToken);

            await EnsureSuccessAsync(response, ApiOperation.TransferCreation, cancellationToken);

            CreateTransferResponse? transferResponse = await response.Content.ReadFromJsonAsync<CreateTransferResponse>(
                cancellationToken: cancellationToken);

            return transferResponse ?? throw new InvalidOperationException(Texts.T("TheServerReturnedAnInvalidTransfer"));
        }

        public async Task UploadTransferFileContentAsync(
            Guid transferId,
            Guid fileId,
            Stream encryptedContent,
            long ciphertextLength,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            using var content = new StreamContent(encryptedContent);
            content.Headers.ContentType = new System.Net.Http.Headers.MediaTypeHeaderValue("application/octet-stream");
            content.Headers.ContentLength = ciphertextLength;

            using var uploadClient = CreateHttpClient(_httpClient.BaseAddress, TimeSpan.FromHours(2));
            uploadClient.DefaultRequestHeaders.Authorization =
                new AuthenticationHeaderValue("Bearer", Jwt);

            using HttpResponseMessage response = await uploadClient.PostAsync(
                $"api/transfers/{transferId}/files/{fileId}/content",
                content,
                cancellationToken);

            await EnsureSuccessAsync(response, ApiOperation.FileUpload, cancellationToken);
        }

        public async Task<List<TransferSummaryResponse>> GetInboxAsync(
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            HttpResponseMessage httpResponse = await _httpClient.GetAsync("api/transfers/inbox", cancellationToken);
            await EnsureSuccessAsync(httpResponse, ApiOperation.Inbox, cancellationToken);
            List<TransferSummaryResponse>? response = await httpResponse.Content.ReadFromJsonAsync<List<TransferSummaryResponse>>(
                cancellationToken: cancellationToken);

            return response ?? [];
        }

        public async Task<TransferDetailResponse> GetTransferDetailAsync(
            Guid transferId,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            HttpResponseMessage httpResponse = await _httpClient.GetAsync(
                $"api/transfers/{transferId}",
                cancellationToken);
            await EnsureSuccessAsync(httpResponse, ApiOperation.TransferDetails, cancellationToken);
            TransferDetailResponse? response = await httpResponse.Content.ReadFromJsonAsync<TransferDetailResponse>(
                cancellationToken: cancellationToken);

            return response ?? throw new InvalidOperationException(Texts.T("TheTransferDetailsAreInvalid"));
        }

        public async Task DownloadTransferFileContentToAsync(
            Guid transferId,
            Guid fileId,
            Stream destination,
            CancellationToken cancellationToken = default)
        {
            await ProcessTransferFileContentAsync(transferId, fileId,
                (source, token) => source.CopyToAsync(destination, token), cancellationToken);
        }

        public async Task ProcessTransferFileContentAsync(
            Guid transferId,
            Guid fileId,
            Func<Stream, CancellationToken, Task> processContent,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            timeout.CancelAfter(TimeSpan.FromHours(2));

            using HttpResponseMessage response = await _httpClient.GetAsync(
                $"api/transfers/{transferId}/files/{fileId}/content",
                HttpCompletionOption.ResponseHeadersRead,
                timeout.Token);

            await EnsureSuccessAsync(response, ApiOperation.FileDownload, timeout.Token);

            await using Stream source = await response.Content.ReadAsStreamAsync(timeout.Token);

            await processContent(source, timeout.Token);
        }

        public async Task MarkTransferDownloadedAsync(
            Guid transferId,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            HttpResponseMessage response = await _httpClient.PostAsync(
                $"api/transfers/{transferId}/downloaded",
                null,
                cancellationToken);

            await EnsureSuccessAsync(response, ApiOperation.TransferCompletion, cancellationToken);
        }

        public async Task ReportTransferTamperedAsync(
            Guid transferId,
            CancellationToken cancellationToken = default)
        {
            EnsureAuthenticated();

            HttpResponseMessage response = await _httpClient.PostAsync(
                $"api/transfers/{transferId}/tampered",
                content: null,
                cancellationToken);

            await EnsureSuccessAsync(response, ApiOperation.TamperingReport, cancellationToken);
        }


        private void EnsureAuthenticated()
        {
            if (string.IsNullOrWhiteSpace(Jwt))
                throw new InvalidOperationException(Texts.T("YouAreNotSignedInSign"));
        }

        private static async Task EnsureSuccessAsync(
            HttpResponseMessage response,
            ApiOperation operation,
            CancellationToken cancellationToken)
        {
            if (response.IsSuccessStatusCode)
                return;

            string serverMessage = await response.Content.ReadAsStringAsync(cancellationToken);
            bool chat = operation is ApiOperation.MessageSend or ApiOperation.MessagePending or ApiOperation.MessageAck
                or ApiOperation.ChatBundleRequest or ApiOperation.KemPreKeyUpload;
            string message = response.StatusCode switch
            {
                HttpStatusCode.BadRequest => TranslateBadRequest(serverMessage),
                HttpStatusCode.Unauthorized when operation == ApiOperation.Login =>
                    Texts.T("IncorrectUsernameOrPasswordAfterFive"),
                HttpStatusCode.Unauthorized =>
                    Texts.T("YourSessionHasExpiredOrIs"),
                HttpStatusCode.Forbidden =>
                    Texts.T("YouDoNotHavePermissionTo"),
                // An older server has no chat endpoints at all (404) or answers without KEM keys.
                HttpStatusCode.NotFound when chat && !serverMessage.Contains("not found", StringComparison.OrdinalIgnoreCase) =>
                    Texts.T("ServerDoesNotSupportChat"),
                HttpStatusCode.NotFound when operation is ApiOperation.BundleRequest or ApiOperation.ChatBundleRequest or ApiOperation.MessageSend =>
                    Texts.T("RecipientNotFoundOrMissingThe"),
                HttpStatusCode.NotFound =>
                    Texts.T("TheRequestedResourceWasNotFound"),
                HttpStatusCode.Conflict when operation == ApiOperation.Registration =>
                    Texts.T("ThatUsernameIsAlreadyTaken"),
                HttpStatusCode.Conflict when operation == ApiOperation.ChatBundleRequest &&
                                             serverMessage.Contains("does not support chat", StringComparison.OrdinalIgnoreCase) =>
                    Texts.T("RecipientMustUpdateNoxGeneric"),
                HttpStatusCode.Conflict when operation == ApiOperation.MessageSend &&
                                             serverMessage.Contains("mailbox is full", StringComparison.OrdinalIgnoreCase) =>
                    Texts.T("RecipientMailboxFull"),
                HttpStatusCode.Conflict =>
                    Texts.T("ThisOperationCannotBeCompletedIn"),
                HttpStatusCode.RequestEntityTooLarge when operation == ApiOperation.MessageSend =>
                    Texts.T("ChatMessageTooLarge"),
                HttpStatusCode.RequestEntityTooLarge =>
                    Texts.T("TheFileOrRequestExceedsThe"),
                HttpStatusCode.TooManyRequests when operation == ApiOperation.UsernameLookup =>
                    Texts.T("TooManyUsernameChecksTryAgain"),
                HttpStatusCode.TooManyRequests =>
                    Texts.T("TooManyRequestsTryAgainIn"),
                >= HttpStatusCode.InternalServerError =>
                    Texts.T("TheServerEncounteredAnErrorTry"),
                _ => Texts.T("OperationFailedHTTPStatus", (int)response.StatusCode)
            };

            throw new ApiException(response.StatusCode, message, serverMessage);
        }

        private static string TranslateBadRequest(string serverMessage)
        {
            if (serverMessage.Contains("Username is required", StringComparison.OrdinalIgnoreCase))
                return Texts.T("UsernameIsRequiredAlt");
            if (serverMessage.Contains("Password is required", StringComparison.OrdinalIgnoreCase))
                return Texts.T("PasswordIsRequiredAlt");
            if (serverMessage.Contains("at least 12", StringComparison.OrdinalIgnoreCase))
                return Texts.T("ThePasswordMustContainAtLeast");
            if (serverMessage.Contains("uppercase", StringComparison.OrdinalIgnoreCase))
                return Texts.T("ThePasswordMustIncludeAnUppercase");
            if (serverMessage.Contains("lowercase", StringComparison.OrdinalIgnoreCase))
                return Texts.T("ThePasswordMustIncludeALowercase");
            if (serverMessage.Contains("number", StringComparison.OrdinalIgnoreCase) ||
                serverMessage.Contains("digit", StringComparison.OrdinalIgnoreCase))
                return Texts.T("ThePasswordMustIncludeADigit");
            if (serverMessage.Contains("special", StringComparison.OrdinalIgnoreCase) ||
                serverMessage.Contains("non alphanumeric", StringComparison.OrdinalIgnoreCase))
                return Texts.T("ThePasswordMustIncludeASpecial");

            return Texts.T("InvalidRequest");
        }

        private static DateTime? ReadJwtExpiry(string? jwt)
        {
            if (string.IsNullOrWhiteSpace(jwt))
                return null;
            string[] parts = jwt.Split('.');
            if (parts.Length < 2)
                return null;
            try
            {
                string payload = parts[1].Replace('-', '+').Replace('_', '/');
                payload = payload.PadRight(payload.Length + (4 - payload.Length % 4) % 4, '=');
                using JsonDocument document = JsonDocument.Parse(Convert.FromBase64String(payload));
                return document.RootElement.TryGetProperty("exp", out JsonElement exp) && exp.TryGetInt64(out long seconds)
                    ? DateTimeOffset.FromUnixTimeSeconds(seconds).UtcDateTime
                    : null;
            }
            catch (Exception ex) when (ex is FormatException or JsonException or ArgumentException)
            {
                return null;
            }
        }

        private enum ApiOperation
        {
            UsernameLookup,
            Login,
            Registration,
            ConnectionCheck,
            CurrentUser,
            PreKeyStatus,
            PreKeyUpload,
            KemPreKeyUpload,
            IdentityRecovery,
            VaultUpdate,
            BundleRequest,
            ChatBundleRequest,
            MessageSend,
            MessagePending,
            MessageAck,
            TransferCreation,
            FileUpload,
            Inbox,
            TransferDetails,
            FileDownload,
            TransferCompletion,
            TamperingReport
        }
    }

    /// <summary>
    /// A request refused by the server. It stays an <see cref="InvalidOperationException"/> with a translated
    /// message (existing error handling is unchanged) and also carries the HTTP status.
    /// </summary>
    public sealed class ApiException : InvalidOperationException
    {
        public ApiException(HttpStatusCode statusCode, string message, string serverMessage) : base(message)
        {
            StatusCode = statusCode;
            ServerMessage = serverMessage;
        }

        public HttpStatusCode StatusCode { get; }
        public string ServerMessage { get; }

        public bool IsUnauthorized => StatusCode == HttpStatusCode.Unauthorized;

        /// <summary>409 on a chat bundle: the recipient has no ML-KEM keys (NOX older than 4.0).</summary>
        public bool IsRecipientWithoutChat => StatusCode == HttpStatusCode.Conflict &&
            ServerMessage.Contains("does not support chat", StringComparison.OrdinalIgnoreCase);

        /// <summary>The server has no chat API (NOX server older than 4.0).</summary>
        public bool IsServerWithoutChat => StatusCode == HttpStatusCode.NotFound &&
            !ServerMessage.Contains("not found", StringComparison.OrdinalIgnoreCase);

        public bool IsNotFoundOrGone => StatusCode is HttpStatusCode.NotFound or HttpStatusCode.Conflict;
    }

    /// <param name="Saved">False: another device saved a newer vault first, see <paramref name="Conflict"/>.</param>
    /// <param name="VaultVersion">New version after a save (null with an old server or without version).</param>
    public record VaultSaveResult(bool Saved, long? VaultVersion, VaultConflictResponse? Conflict);
}
