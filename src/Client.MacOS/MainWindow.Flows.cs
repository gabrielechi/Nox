// Ported from Client.Windows/MainWindow.xaml.cs: same flows and checks, Avalonia controls.
// Platform-specific members (dialogs, file pickers, drag and drop, layout) are in MainWindow.Platform.cs.
using Avalonia.Controls;
using Avalonia.Interactivity;
using Avalonia.Media;
using Avalonia.Threading;
using Client.Core;
using Client.Core.Interfaces;
using Client.Core.Models;
using Client.Core.Services;
using CryptoEngine.Interfaces;
using CryptoEngine.Models;
using CryptoEngine.Services;
using Shared.DTO;
using Shared.DTO.Auth;
using Shared.DTO.Transfers;
using Shared.DTO.X3DH;

namespace Client.MacOS
{
    public partial class MainWindow
    {
        private async void SignInButton_Click(object sender, RoutedEventArgs e)
        {
            AuthErrorTextBlock.Text = string.Empty;
            SetThemeBrush(AuthErrorTextBlock, TextBlock.ForegroundProperty, "NoxErrorTextBrush");

            if (!TryGetServerAddress(out string serverUrl))
            {
                AuthErrorTextBlock.Text = Texts.T("EnterAValidServerAddressFor");
                return;
            }

            if (!_isServerConnectionVerified)
            {
                await CheckServerConnectionAsync(serverUrl);
                return;
            }

            string username = (UsernameTextBox.Text ?? string.Empty).Trim();
            string password = (PasswordBox.Text ?? string.Empty);
            if (_usernameExists == false) return;

            if (string.IsNullOrWhiteSpace(username))
            {
                AuthErrorTextBlock.Text = Texts.T("UsernameIsRequired");
                return;
            }

            if (_usernameExists is null)
            {
                SetLoginInputsBusy(true);
                SignInButton.Content = Texts.T("Checking");
                try
                {
                    await Dispatcher.UIThread.InvokeAsync(() => { }, DispatcherPriority.Background);
                    bool exists = await _apiClient.UsernameExistsAsync(username);
                    SetUsernameChoice(exists ? true : null);
                    if (exists) PasswordBox.Focus();
                    else AuthErrorTextBlock.Text = Texts.T("LoginError");
                }
                catch (Exception ex)
                {
                    SignInButton.Content = Texts.T("Continue");
                    AuthErrorTextBlock.Text = GetUserFacingError(ex);
                }
                finally { SetLoginInputsBusy(false); }
                return;
            }

            if (string.IsNullOrWhiteSpace(password))
                password = await UnlockSavedPasswordAsync(serverUrl, username) ?? string.Empty;

            if (string.IsNullOrWhiteSpace(password))
            {
                AuthErrorTextBlock.Text = Texts.T("PasswordIsRequired");
                return;
            }

            try
            {
                SetLoginInputsBusy(true);
                SignInButton.Content = Texts.T("SigningIn");
                ShowUnlockingPage("OpeningTheVault");

                _session = await _apiClient.LoginAsync(serverUrl, username, password);

                byte[]? payloadKey = null;
                try
                {
                    // Argon2id once per sign-in: the same key saves the vault and opens the chat archive.
                    payloadKey = await Task.Run(() => _vaultService.DerivePayloadKey(password, _session.PayloadSalt));
                    _vault = _vaultService.DecryptVault(payloadKey, _session.EncryptedKeyPayload);
                    _vaultSession?.Dispose();
                    _vaultSession = new VaultSession(_apiClient, _vaultService, _session, _vault, payloadKey);
                }
                catch (Exception ex)
                {
                    AuthErrorTextBlock.Text = Texts.T("SignedInButTheVaultCould", GetUserFacingError(ex));
                    return;
                }
                finally
                {
                    if (payloadKey is not null)
                        System.Security.Cryptography.CryptographicOperations.ZeroMemory(payloadKey);
                }

                if (_vault is null)
                    throw new InvalidOperationException(Texts.T("CouldNotLoadTheCryptographicVault"));

                if (ServerIdentityKeysDifferFromVault(_session, _vault))
                {
                    OwnIdentityRecoveryAction recoveryAction = await ShowOwnIdentityMismatchWarningAsync(
                        _session,
                        _vault);

                    if (recoveryAction == OwnIdentityRecoveryAction.Cancel)
                    {
                        _apiClient.ClearAuthentication();
                        _session = null;
                        _vault = null;
                        AuthErrorTextBlock.Text = Texts.T("SignInCancelledCryptographicIdentityNot");
                        return;
                    }

                    await RecoverOwnIdentityAsync(recoveryAction, password);
                }

                _sessionPassword = password;

                try
                {
                    // Off the interface thread: a first sign-in generates and signs a hundred keys.
                    UserKeyPayload vault = _vault;
                    await Task.Run(() => _preKeyBootstrapService.EnsurePreKeysAsync(_apiClient, vault));
                }
                catch (PreKeySynchronizationException)
                {
                    await RecoverOwnIdentityAsync(
                        OwnIdentityRecoveryAction.RestoreVaultIdentity,
                        password,
                        showConfirmation: false);
                }

                await _vaultSession!.SaveAsync();

                CurrentUserResponse currentUser = await _apiClient.GetCurrentUserAsync();

                SignedInUserTextBlock.Text = currentUser.Username;
                await FinishUnlockingAsync();

                AuthScreen.IsVisible = false;
                MainShell.IsVisible = true;
                ShowDashboardWindow();
                SelectPage(0);
                StartChat(password);
                _ = UpdateSavedPasswordAsync(serverUrl, username, password, RememberPasswordCheckBox.IsChecked == true);
            }
            catch (Exception ex)
            {
                AuthErrorTextBlock.Text = GetUserFacingError(ex);
            }
            finally
            {
                SetLoginInputsBusy(false);
                SignInButton.Content = Texts.T("SignIn");
                HideUnlockingPage();
            }
        }

        private bool TryGetServerAddress(out string address)
        {
            address = string.Empty;
            string host = (ServerUrlTextBox.Text ?? string.Empty).Trim();
            string scheme = ServerSchemeBox.SelectedIndex == 1 ? "http" : "https";
            if (host.Length == 0 || host.Contains("://") ||
                !Uri.TryCreate($"{scheme}://{host}", UriKind.Absolute, out var uri) ||
                uri.Host.Length == 0 || uri.UserInfo.Length != 0 || uri.Query.Length != 0 || uri.Fragment.Length != 0)
                return false;
            address = uri.AbsoluteUri.TrimEnd('/');
            return true;
        }

        private void SetLoginInputsBusy(bool busy)
        {
            _authRequestBusy = busy;
            if (busy) StopAuthWindowAnimation();
            if (!busy) RequestAuthWindowResize(true);
            SignInButton.IsEnabled = ServerSchemeBox.IsEnabled = ChangeServerButton.IsEnabled =
                SwitchAuthModeButton.IsEnabled = !busy;
            ServerUrlTextBox.IsReadOnly = UsernameTextBox.IsReadOnly = busy;
            PasswordBox.IsEnabled = !busy && _usernameExists.HasValue;
            ConfirmPasswordBox.IsEnabled = !busy && _usernameExists == false;
            ShowPasswordCheckBox.IsEnabled = !busy;
            UpdateRegistrationHint();
        }

        private void SetUsernameChoice(bool? exists)
        {
            if (_usernameExists != exists) PrepareAuthTransition();
            _usernameExists = exists;
            ClearPasswordFields();
            PasswordLabelTextBlock.IsVisible = PasswordBox.IsVisible = ShowPasswordCheckBox.IsVisible = exists.HasValue;
            ConfirmPasswordLabelTextBlock.IsVisible = ConfirmPasswordBox.IsVisible = exists == false;
            PasswordBox.IsEnabled = exists.HasValue;
            ConfirmPasswordBox.IsEnabled = exists == false;
            RememberPasswordCheckBox.IsVisible = exists == true && _savedPasswordAvailable;
            SignInButton.IsVisible = exists != false;
            CreateAccountButton.IsVisible = exists == false;
            CreateAccountButton.IsDefault = exists == false;
            SwitchAuthModeButton.IsVisible = _isServerConnectionVerified;
            SetTextResource(SwitchAuthModeLabel, exists == false ? "NoxText.AlreadyHaveAccount" : "NoxText.NoAccount");
            SetTextResource(AuthHeading, !_isServerConnectionVerified
                ? "NoxText.Server" : exists == false ? "NoxText.Registration" : "NoxText.SignInAlt");
            SignInButton.IsDefault = exists != false;
            SignInButton.Content = !_isServerConnectionVerified ? Texts.T("Connect") : exists == true ? Texts.T("SignIn") : Texts.T("Continue");
            UpdateRegistrationHint();
            QueuePasswordStrength();
        }

        private void SwitchAuthMode_Click(object sender, RoutedEventArgs e)
        {
            if (!_isServerConnectionVerified || !SwitchAuthModeButton.IsEnabled) return;
            SetUsernameChoice(_usernameExists == false ? null : false);
            AuthErrorTextBlock.Text = string.Empty;
            if (string.IsNullOrWhiteSpace(UsernameTextBox.Text) || _usernameExists is null)
                UsernameTextBox.Focus();
            else PasswordBox.Focus();
        }

        private void RegistrationPassword_Changed(object sender, RoutedEventArgs e)
        {
            UpdateRegistrationHint();
            QueuePasswordStrength();
        }

        private void UpdateRegistrationHint()
        {
            if (RegistrationPasswordHint is null || CreateAccountButton is null) return;
            if (_usernameExists != false)
            {
                RegistrationPasswordHint.IsVisible = false;
                RegistrationPasswordHint.Text = string.Empty;
                CreateAccountButton.IsEnabled = false;
                return;
            }

            string password = PasswordBox.Text ?? string.Empty;
            string confirmation = ConfirmPasswordBox?.Text ?? string.Empty;
            string missing = MissingPasswordRequirements(password);
            bool mismatch = confirmation.Length > 0 && confirmation != password;
            bool valid = missing.Length == 0 && confirmation == password;
            // First the requirements, then the second password: one message at a time.
            RegistrationPasswordHint.Text = missing.Length > 0 ? Texts.T("StillNeeded", missing)
                : mismatch ? Texts.T("PasswordsDoNotMatch")
                : !valid ? Texts.T("RepeatThePasswordToConfirmIt")
                : Texts.T("PasswordMeetsTheRequirements");
            SetThemeBrush(RegistrationPasswordHint, TextBlock.ForegroundProperty, valid ? "NoxAccentInkBrush"
                : missing.Length == 0 && mismatch ? "NoxErrorTextBrush"
                : "NoxTextMutedBrush");
            RegistrationPasswordHint.IsVisible = true;
            CreateAccountButton.IsEnabled = valid && ServerSchemeBox.IsEnabled;
        }

        private static string MissingPasswordRequirements(string password)
        {
            List<string> missing = [];
            int remaining = 12 - password.Length;
            if (remaining > 0)
                missing.Add(remaining == 1 ? Texts.T("1MoreCharacterToReach12") : Texts.T("MoreCharactersToReach12", remaining));
            if (!password.Any(char.IsAsciiLetterUpper)) missing.Add(Texts.T("AnUppercaseLetterAZ"));
            if (!password.Any(char.IsAsciiLetterLower)) missing.Add(Texts.T("ALowercaseLetterAZ"));
            if (!password.Any(char.IsAsciiDigit)) missing.Add(Texts.T("ADigit09"));
            if (!password.Any(ch => !char.IsLetterOrDigit(ch))) missing.Add(Texts.T("ASpecialCharacter"));
            return string.Join(", ", missing);
        }

        private async Task CheckServerConnectionAsync(string serverUrl)
        {
            SetLoginInputsBusy(true);
            SignInButton.Content = Texts.T("Connecting");
            try
            {
                await _apiClient.CheckHealthAsync(serverUrl);
                SaveRememberedServerIfRequested(serverUrl);
                PrepareAuthTransition();
                _isServerConnectionVerified = true;
                UsernameTextBox.IsEnabled = true;
                UsernameLabelTextBlock.IsVisible = UsernameTextBox.IsVisible = true;
                SetUsernameChoice(null);
                SetTextResource(AuthHeading, "NoxText.SignInAlt");
                ConnectedServerUrl.Text = serverUrl;
                ServerConnectionFields.IsVisible = false;
                ConnectedServerSummary.IsVisible = true;
                AuthErrorTextBlock.Text = ServerSchemeBox.SelectedIndex == 1
                    ? Texts.T("HTTPDoesNotEncryptCredentialsIn") : string.Empty;
                UsernameTextBox.Focus();
            }
            catch (Exception ex)
            {
                ResetServerConnectionState();
                SetThemeBrush(AuthErrorTextBlock, TextBlock.ForegroundProperty, "NoxErrorTextBrush");
                AuthErrorTextBlock.Text = GetUserFacingError(ex);
            }
            finally
            {
                if (!_isServerConnectionVerified)
                    SignInButton.Content = Texts.T("Connect");
                SetLoginInputsBusy(false);
            }
        }

        private void ServerScheme_Changed(object sender, SelectionChangedEventArgs e) => ResetServerConnectionState();

        private void ChangeServer_Click(object sender, RoutedEventArgs e)
        {
            ResetServerConnectionState();
            UsePublicServerCheckBox.IsChecked = false;
            ServerUrlTextBox.Focus();
        }

        // "Use the public server": fills in the public server and connects to it, as if the user had pressed Connect.
        private async void UsePublicServerCheckBox_Changed(object? sender, RoutedEventArgs e)
        {
            if (UsePublicServerCheckBox.IsChecked != true) return;
            if (_authRequestBusy || _isServerConnectionVerified)
            {
                UsePublicServerCheckBox.IsChecked = false;
                return;
            }
            SetThemeBrush(AuthErrorTextBlock, TextBlock.ForegroundProperty, "NoxErrorTextBrush");
            ServerSchemeBox.SelectedIndex = 0;
            ServerUrlTextBox.Text = PublicServer.Host;
            if (TryGetServerAddress(out string serverUrl))
                await CheckServerConnectionAsync(serverUrl);
            if (!_isServerConnectionVerified)
                UsePublicServerCheckBox.IsChecked = false;
        }

        private void ServerUrlTextBox_TextChanged(object sender, TextChangedEventArgs e)
        {
            // Accept full URLs from the clipboard and previously saved preferences.
            var field = (TextBox)sender;
            string text = (field.Text ?? string.Empty).Trim();
            int prefix = text.StartsWith("https://", StringComparison.OrdinalIgnoreCase) ? 8 :
                text.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ? 7 : 0;
            if (prefix != 0 && ServerSchemeBox != null)
            {
                ServerSchemeBox.SelectedIndex = prefix == 7 ? 1 : 0;
                field.Text = text[prefix..];
                field.CaretIndex = field.Text?.Length ?? 0;
            }
            ResetServerConnectionState();
        }

        private void UsernameTextBox_Changed(object sender, TextChangedEventArgs e)
        {
            // Usernames cannot contain spaces: they are dropped as soon as they are typed or pasted.
            // Setting Text raises this handler again with the cleaned value.
            if (sender is TextBox box && (box.Text ?? string.Empty).Any(char.IsWhiteSpace))
            {
                string text = box.Text ?? string.Empty;
                int caret = box.CaretIndex - text[..Math.Min(box.CaretIndex, text.Length)].Count(char.IsWhiteSpace);
                box.Text = new string(text.Where(character => !char.IsWhiteSpace(character)).ToArray());
                box.CaretIndex = Math.Clamp(caret, 0, box.Text.Length);
                return;
            }

            if (!_isServerConnectionVerified) return;
            if (_usernameExists != false) SetUsernameChoice(null);
            else QueuePasswordStrength();
            AuthErrorTextBlock.Text = string.Empty;
        }

        private void SaveRememberedServerIfRequested(string serverUrl)
        {
            if (RememberServerCheckBox.IsChecked != true)
            {
                _appSettingsService.ClearRememberedServer();
                return;
            }

            ClientAppSettings settings = _appSettingsService.Load();
            settings.RememberServer = true;
            settings.RememberedServerUrl = serverUrl.Trim();
            _appSettingsService.Save(settings);
        }

        private void UseDefaultDownloadDirectoryCheckBox_Changed(object sender, RoutedEventArgs e)
        {
            if (_suppressRememberServerChange)
                return;

            ClientAppSettings settings = _appSettingsService.Load();
            settings.UseDefaultDownloadDirectory = UseDefaultDownloadDirectoryCheckBox.IsChecked == true;
            settings.DefaultDownloadDirectory = GetDefaultDownloadDirectoryFromTextBox();
            _appSettingsService.Save(settings);
        }

        private void ResetServerConnectionState()
        {
            if (!_isServerConnectionVerified && UsernameTextBox?.IsVisible != true)
            {
                if (AuthErrorTextBlock != null) AuthErrorTextBlock.Text = string.Empty;
                return;
            }
            PrepareAuthTransition();
            _isServerConnectionVerified = false;

            if (UsernameTextBox is null ||
                PasswordBox is null ||
                UsernameLabelTextBlock is null ||
                PasswordLabelTextBlock is null ||
                CreateAccountButton is null ||
                SignInButton is null)
                return;

            UsernameTextBox.IsEnabled = false;
            SetTextResource(AuthHeading, "NoxText.Server");
            ServerConnectionFields.IsVisible = true;
            ConnectedServerSummary.IsVisible = false;
            ConnectedServerUrl.Text = string.Empty;
            UsernameLabelTextBlock.IsVisible = false;
            UsernameTextBox.IsVisible = false;
            SetUsernameChoice(null);
            _apiClient.ClearAuthentication();
            AuthErrorTextBlock.Text = string.Empty;
            SignInButton.Content = Texts.T("Connect");
        }

        private async void CreateAccountButton_Click(object sender, RoutedEventArgs e)
        {
            AuthErrorTextBlock.Text = string.Empty;

            if (!TryGetServerAddress(out string serverUrl) || _usernameExists != false)
                return;
            string username = (UsernameTextBox.Text ?? string.Empty).Trim();
            string password = (PasswordBox.Text ?? string.Empty);

            if (!_isServerConnectionVerified)
            {
                AuthErrorTextBlock.Text = Texts.T("CheckTheServerConnectionFirst");
                return;
            }

            if (string.IsNullOrWhiteSpace(serverUrl))
            {
                AuthErrorTextBlock.Text = Texts.T("ServerAddressIsRequired");
                return;
            }

            if (string.IsNullOrWhiteSpace(username))
            {
                AuthErrorTextBlock.Text = Texts.T("EnterAUsername");
                return;
            }

            if (MissingPasswordRequirements(password).Length != 0 || (ConfirmPasswordBox.Text ?? string.Empty) != password)
            {
                UpdateRegistrationHint();
                return;
            }

            try
            {
                SetLoginInputsBusy(true);
                CreateAccountButton.Content = Texts.T("Registering");
                ShowUnlockingPage("GeneratingTheKeys");
                await Dispatcher.UIThread.InvokeAsync(() => { }, DispatcherPriority.Background);

                // Off the interface thread: the owl keeps moving.
                RegisterRequest request = await Task.Run(() =>
                {
                    var x25519Identity = _keyPairService.GenerateX25519KeyPair();
                    var ed25519Identity = _keyPairService.GenerateEd25519KeyPair();

                    byte[] payloadSalt = _argonService.GeneratePayloadSalt();

                    var payload = new UserKeyPayload
                    {
                        Version = 1,
                        X25519IdentityPublicKey = x25519Identity.PublicKey,
                        X25519IdentityPrivateKey = x25519Identity.PrivateKey,
                        Ed25519IdentityPublicKey = ed25519Identity.PublicKey,
                        Ed25519IdentityPrivateKey = ed25519Identity.PrivateKey,
                        NextOneTimePreKeyId = 1
                    };

                    byte[] encryptedKeyPayload = _vaultService.EncryptVault(
                        password,
                        payloadSalt,
                        payload);

                    return new RegisterRequest
                    {
                        Username = username,
                        Password = password,
                        PayloadSalt = payloadSalt,
                        EncryptedKeyPayload = encryptedKeyPayload,
                        X25519PublicKey = x25519Identity.PublicKey,
                        Ed25519PublicKey = ed25519Identity.PublicKey,
                        MlDsaPublicKey = IdentityKeys.MlDsaPublicKey(ed25519Identity.PrivateKey)
                    };
                });

                await _apiClient.RegisterAsync(serverUrl, request);
                await FinishUnlockingAsync();

                SetThemeBrush(AuthErrorTextBlock, TextBlock.ForegroundProperty, "NoxAccentInkBrush");
                SetUsernameChoice(null);
                AuthErrorTextBlock.Text = Texts.T("AccountCreatedSelectContinueToSign");
                UsernameTextBox.Focus();
            }
            catch (Exception ex)
            {
                SetThemeBrush(AuthErrorTextBlock, TextBlock.ForegroundProperty, "NoxErrorTextBrush");
                AuthErrorTextBlock.Text = GetUserFacingError(ex);
            }
            finally
            {
                SetLoginInputsBusy(false);
                CreateAccountButton.Content = Texts.T("Register");
                HideUnlockingPage();
            }
        }

        private async Task<bool> EnsureRecipientTrustedAsync(
            PreKeyBundleResponse bundle,
            string formattedFingerprint)
        {
            if (_vault is null)
                throw new InvalidOperationException(Texts.T("TheCryptographicVaultHasNotBeen"));
            var vault = _vault;

            TrustedContact? existingContact = _vault.TrustedContacts
                .SingleOrDefault(contact =>
                    string.Equals(contact.Username, bundle.Username, StringComparison.OrdinalIgnoreCase));

            // A contact trusted by NOX 4.x (fingerprint without ML-DSA): compared again as a first contact.
            if (existingContact is { MlDsaIdentityPublicKey: null })
            {
                _vault.TrustedContacts.Remove(existingContact);
                existingContact = null;
            }

            if (existingContact is null)
            {
                bool trusted = await CheckFingerprintInChatAsync(
                    bundle.Username,
                    heading: Texts.T("ChatVerifyIdentityOf", bundle.Username),
                    message: Texts.T("ThisIsTheFirstTimeYou", bundle.Username) + " " + Texts.T("CompareTheFingerprintWithTheRecipient"),
                    formattedFingerprint: formattedFingerprint,
                    isWarning: false);

                // The vault may have been closed (sign out) while the check was open.
                if (!trusted || !ReferenceEquals(_vault, vault))
                    return false;

                _vault.TrustedContacts.Add(new TrustedContact
                {
                    Username = bundle.Username,
                    X25519IdentityPublicKey = bundle.X25519IdentityPublicKey,
                    Ed25519IdentityPublicKey = bundle.Ed25519IdentityPublicKey,
                    MlDsaIdentityPublicKey = bundle.MlDsaIdentityPublicKey,
                    Fingerprint = formattedFingerprint,
                    TrustedAtUtc = DateTime.UtcNow
                });

                RefreshTrustedContactsList();

                return true;
            }

            if (!IdentityKeys.Matches(existingContact, bundle.X25519IdentityPublicKey,
                    bundle.Ed25519IdentityPublicKey, bundle.MlDsaIdentityPublicKey))
            {
                bool trusted = await CheckFingerprintInChatAsync(
                    bundle.Username,
                    heading: Texts.T("ChatIdentityChanged", bundle.Username),
                    message: Texts.T("RecipientKeysChanged", bundle.Username) + " " + Texts.T("VerifyTheNewFingerprintWithThe"),
                    formattedFingerprint: formattedFingerprint,
                    isWarning: true);

                if (!trusted || !ReferenceEquals(_vault, vault))
                    return false;

                existingContact.X25519IdentityPublicKey = bundle.X25519IdentityPublicKey;
                existingContact.Ed25519IdentityPublicKey = bundle.Ed25519IdentityPublicKey;
                existingContact.MlDsaIdentityPublicKey = bundle.MlDsaIdentityPublicKey;
                existingContact.Fingerprint = formattedFingerprint;
                existingContact.TrustedAtUtc = DateTime.UtcNow;

                RefreshTrustedContactsList();

                return true;
            }

            return true;
        }

        private static bool ServerIdentityKeysDifferFromVault(
            ClientSession session,
            UserKeyPayload vault)
        {
            return !session.X25519PublicKey.SequenceEqual(vault.X25519IdentityPublicKey) ||
                   !session.Ed25519PublicKey.SequenceEqual(vault.Ed25519IdentityPublicKey);
        }

        private async Task RecoverOwnIdentityAsync(
            OwnIdentityRecoveryAction recoveryAction,
            string password,
            bool showConfirmation = true)
        {
            if (_session is null || _vault is null)
                throw new InvalidOperationException(Texts.T("TheSessionOrVaultIsUnavailable"));

            bool createNewIdentity = recoveryAction == OwnIdentityRecoveryAction.CreateNewIdentity;

            if (createNewIdentity)
            {
                DestroyPrivateIdentityMaterial(_vault);

                var x25519Identity = _keyPairService.GenerateX25519KeyPair();
                var ed25519Identity = _keyPairService.GenerateEd25519KeyPair();

                _vault.X25519IdentityPublicKey = x25519Identity.PublicKey;
                _vault.X25519IdentityPrivateKey = x25519Identity.PrivateKey;
                _vault.Ed25519IdentityPublicKey = ed25519Identity.PublicKey;
                _vault.Ed25519IdentityPrivateKey = ed25519Identity.PrivateKey;
            }

            _preKeyBootstrapService.PrepareFreshRecoveryBundle(
                _vault,
                preservePreviousDecryptionKeys: !createNewIdentity);

            ClientSignedPreKeyState signedPreKey = _vault.SignedPreKey
                ?? throw new InvalidOperationException(Texts.T("CouldNotGenerateASignedPre"));

            List<ClientOneTimePreKeyState> activeOneTimePreKeys = _vault.OneTimePreKeys
                .Where(preKey => !preKey.IsUsed)
                .ToList();

            byte[] encryptedKeyPayload = _vaultService.EncryptVault(
                password,
                _session.PayloadSalt,
                _vault);
            var (kemLastResort, kemOneTime) = _preKeyBootstrapService.BuildKemRecoveryKeys(_vault);

            var request = new RecoverIdentityBundleRequest
            {
                Password = password,
                EncryptedKeyPayload = encryptedKeyPayload,
                X25519IdentityPublicKey = _vault.X25519IdentityPublicKey,
                Ed25519IdentityPublicKey = _vault.Ed25519IdentityPublicKey,
                SignedPreKeyId = signedPreKey.KeyId,
                SignedPreKeyPublicKey = signedPreKey.PublicKey,
                SignedPreKeySignature = signedPreKey.Signature,
                MlDsaIdentityPublicKey = IdentityKeys.MlDsaPublicKey(_vault),
                SignedPreKeyMlDsaSignature = PreKeyBootstrapService.SignedPreKeyMlDsaSignature(_vault, signedPreKey),
                OneTimePreKeys = activeOneTimePreKeys
                    .Select(preKey => new OneTimePreKeyDto
                    {
                        KeyId = preKey.KeyId,
                        PublicKey = preKey.PublicKey
                    })
                    .ToList(),
                KemLastResortPreKey = kemLastResort,
                KemOneTimePreKeys = kemOneTime
            };

            await _apiClient.RecoverIdentityBundleAsync(request);
            try { _vaultSession?.SetServerVersion((await _apiClient.GetCurrentUserAsync()).VaultVersion); }
            catch (Exception) { _vaultSession?.SetServerVersion(null); }

            _session.X25519PublicKey = _vault.X25519IdentityPublicKey;
            _session.Ed25519PublicKey = _vault.Ed25519IdentityPublicKey;
            _session.EncryptedKeyPayload = encryptedKeyPayload;

            string operation = createNewIdentity
                ? Texts.T("ANewCryptographicIdentityHasBeen")
                : Texts.T("TheVaultIdentityHasBeenRepublished");

            if (showConfirmation)
            {
                await ShowInfoAsync(operation + Texts.T("TheServerNowHasANew"), Texts.T("IdentityRestored"));
            }
        }

        private static void DestroyPrivateIdentityMaterial(UserKeyPayload vault)
        {
            System.Security.Cryptography.CryptographicOperations.ZeroMemory(
                vault.X25519IdentityPrivateKey);
            System.Security.Cryptography.CryptographicOperations.ZeroMemory(
                vault.Ed25519IdentityPrivateKey);

            if (vault.SignedPreKey is not null)
            {
                System.Security.Cryptography.CryptographicOperations.ZeroMemory(
                    vault.SignedPreKey.PrivateKey);
            }

            foreach (ClientSignedPreKeyState signedPreKey in vault.PreviousSignedPreKeys)
            {
                System.Security.Cryptography.CryptographicOperations.ZeroMemory(
                    signedPreKey.PrivateKey);
            }

            foreach (ClientOneTimePreKeyState oneTimePreKey in vault.OneTimePreKeys)
            {
                System.Security.Cryptography.CryptographicOperations.ZeroMemory(
                    oneTimePreKey.PrivateKey);
            }
        }

        private bool IsRecipientAlreadyTrusted(PreKeyBundleResponse bundle)
        {
            if (_vault is null)
                return false;

            TrustedContact? existingContact = _vault.TrustedContacts
                .SingleOrDefault(contact =>
                    string.Equals(contact.Username, bundle.Username, StringComparison.OrdinalIgnoreCase));

            if (existingContact is null)
                return false;

            return IdentityKeys.Matches(existingContact, bundle.X25519IdentityPublicKey,
                bundle.Ed25519IdentityPublicKey, bundle.MlDsaIdentityPublicKey);
        }

        private async Task SaveVaultAsync(string password)
        {
            if (_session is null || _vault is null || _vaultSession is null)
                throw new InvalidOperationException(Texts.T("TheCryptographicSessionOrVaultIs"));

            // Same encrypted format, key already derived at sign-in (no Argon2 here).
            await _vaultSession.SaveAsync();
        }        

        private async void LogoutButton_Click(object sender, RoutedEventArgs e)
        {
            bool confirmed = await ConfirmActionAsync(this,
                Texts.T("LogOutOfThisSession"),
                Texts.T("Logout"),
                Texts.T("Logout"));

            if (!confirmed)
                return;

            // The saved password stays (it is forgotten from Settings or by unchecking the box at sign-in): the sign-in
            // screen is filled in again and the Keychain is read only when Sign in is pressed.
            Logout();
            _ = PrefillSavedLoginAsync(unlockNow: false);
        }

        private string OwnFingerprint()
        {
            if (_vault is null || _session is null) return string.Empty;
            return IdentityKeys.Fingerprint(_session.Username, _vault);
        }

        private void TrustedContactsListBox_SelectionChanged(object sender, SelectionChangedEventArgs e)
        {
            RemoveTrustedContactButton.IsEnabled = TrustedContactsListBox.SelectedIndex >= 0;
        }

        private async void RemoveTrustedContactButton_Click(object sender, RoutedEventArgs e)
        {
            if (_vault is null || _sessionPassword is null)
                return;

            if (TrustedContactsListBox.SelectedItem is not ContactRow selectedContact) return;

            bool confirmed = await ConfirmActionAsync(this,
                Texts.T("RemoveTrustedContact", selectedContact.Username),
                Texts.T("RemoveTrustedContactAlt"),
                Texts.T("RemoveContact"));

            if (!confirmed)
                return;

            var vault = _vault;
            var removed = vault.TrustedContacts.Find(contact =>
                string.Equals(contact.Username, selectedContact.Username, StringComparison.OrdinalIgnoreCase));
            if (removed is null) return;
            vault.TrustedContacts.Remove(removed);
            _chatSession?.Service.ContactRemoved(removed);
            RefreshTrustedContactsList();
            try
            {
                await SaveVaultAsync(_sessionPassword);
            }
            catch (Exception ex)
            {
                if (_vault != vault) return;
                if (!vault.TrustedContacts.Any(contact =>
                    string.Equals(contact.Username, removed.Username, StringComparison.OrdinalIgnoreCase)))
                    vault.TrustedContacts.Add(removed);
                RefreshTrustedContactsList();
                ContactsStatus.Text = GetUserFacingError(ex);
            }
        }

        private List<TrustedContact> GetVisibleTrustedContacts()
        {
            if (_vault is null)
                return [];

            return _vault.TrustedContacts
                .Where(contact => !IsCurrentUserTrustedContact(contact))
                .OrderBy(contact => contact.Username)
                .ToList();
        }

        private bool IsCurrentUserTrustedContact(TrustedContact contact)
        {
            if (_session is not null &&
                string.Equals(contact.Username, _session.Username, StringComparison.OrdinalIgnoreCase))
            {
                return true;
            }

            if (_vault is null)
                return false;

            return contact.X25519IdentityPublicKey.SequenceEqual(_vault.X25519IdentityPublicKey) &&
                contact.Ed25519IdentityPublicKey.SequenceEqual(_vault.Ed25519IdentityPublicKey);
        }

        private static string GetUserFacingError(Exception exception)
        {
            return exception switch
            {
                System.Net.Http.HttpRequestException =>
                    Texts.T("CannotReachTheServerCheckYour"),
                TaskCanceledException =>
                    Texts.T("TheRequestTimedOutTryAgain"),
                UriFormatException =>
                    Texts.T("InvalidServerAddress"),
                System.Text.Json.JsonException =>
                    Texts.T("TheServerReturnedInvalidData"),
                IOException =>
                    Texts.T("CouldNotReadOrWriteThe"),
                System.Security.Cryptography.AuthenticationTagMismatchException =>
                    Texts.T("CryptographicVerificationFailed"),
                InvalidOperationException => Texts.ErrorOr(exception.Message, "OperationUnavailable"),
                ArgumentException => Texts.ErrorOr(exception.Message, "InvalidOperationData"),
                _ => Texts.T("AnUnexpectedErrorOccurredTryAgain")
            };
        }

    }
}
