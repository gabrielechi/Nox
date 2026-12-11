using Client.Core.Interfaces;
using Client.Core.Models;
using Client.Core.Services;
using Client.Windows.Services;
using CryptoEngine.Interfaces;
using CryptoEngine.Models;
using CryptoEngine.Services;
using Microsoft.Win32;
using Shared.DTO;
using Shared.DTO.Auth;
using Shared.DTO.Transfers;
using Shared.DTO.X3DH;
using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Interop;
using System.Windows.Threading;

namespace Client.Windows
{

    public partial class MainWindow : Window
    {
        private const int DwmwaCaptionColor = 35;
        private const int DwmwaTextColor = 36;


        private static string DirectoryPlaceholder => Texts.T("DefaultFolder");
        private const double AuthDesignWidth = 432;
        private const double WindowScreenPadding = 32;

        private readonly ApiClient _apiClient = new();
        private readonly ClientAppSettingsService _appSettingsService;
        private ClientSession? _session;

        private readonly IUserVaultService _vaultService = new UserVaultService(new ArgonKeyDerivationService(), new AesGcmSymmetricService());
        private readonly IArgonKeyDerivationService _argonService = new ArgonKeyDerivationService();
        private readonly IKeyPairService _keyPairService = new KeyPairService();
        private readonly IPreKeyBootstrapService _preKeyBootstrapService = new PreKeyBootstrapService(new KeyPairService());
        private readonly IIdentityFingerprintService _fingerprintService = new IdentityFingerprintService();

        private string? _sessionPassword;
        private UserKeyPayload? _vault;
        private bool _isServerConnectionVerified;
        private bool? _usernameExists;
        private bool _suppressRememberServerChange = true;





        private enum OwnIdentityRecoveryAction
        {
            Cancel,
            RestoreVaultIdentity,
            CreateNewIdentity
        }

        public MainWindow() : this(new ClientAppSettingsService()) { }

        internal MainWindow(ClientAppSettingsService settingsService)
        {
            _appSettingsService = settingsService;
            var settings = _appSettingsService.Load();
            Texts.Apply(settings.Language);
            Themes.AppTheme.Apply(settings.Theme);
            InitializeComponent();
            var version = typeof(MainWindow).Assembly.GetName().Version!;
            ClientVersionLabel.Text = "v." + version.ToString(version.Build > 0 ? 3 : 2);
            SourceInitialized += MainWindow_SourceInitialized;
            LocationChanged += (_, _) => UpdateWorkspaceLayout();
            SizeChanged += (_, _) => ArrangeDashboardHeader();
            DpiChanged += (_, _) => Dispatcher.InvokeAsync(UpdateWorkspaceLayout);

            LoadClientAppSettings(settings);
            _suppressRememberServerChange = false;
            InitializeAuthWindowLayout();
            InitializePasswordFields();
            InitializePasswordStrength();
            InitializeUpdateCheck();
            InitializeAccountMenu();
            InitializeChatUi();
            InitializeSavedPassword();
            InitializeTheme();
        }

        private void MainWindow_SourceInitialized(object? sender, EventArgs e)
        {
            (PresentationSource.FromVisual(this) as HwndSource)?.AddHook(MonitorConfigurationChanged);
            UpdateWorkspaceLayout();
        }

        private IntPtr MonitorConfigurationChanged(IntPtr hwnd, int message, IntPtr wParam, IntPtr lParam, ref bool handled)
        {
            if (message is 0x007E or 0x001A) // WM_DISPLAYCHANGE, WM_SETTINGCHANGE
                Dispatcher.InvokeAsync(UpdateWorkspaceLayout);
            else if (message == 0x0024) // WM_GETMINMAXINFO (WPF still sets the minimum and maximum track sizes)
                Views.WindowLayout.FitMaximizedToWorkArea(hwnd, lParam);
            return IntPtr.Zero;
        }

        private void MinimizeWindow_Click(object sender, RoutedEventArgs e) => SystemCommands.MinimizeWindow(this);

        private void CloseWindow_Click(object sender, RoutedEventArgs e) => Close();

        private static void ApplyNativeTitleBarColors(Window window)
        {
            IntPtr windowHandle = new WindowInteropHelper(window).Handle;

            if (windowHandle == IntPtr.Zero)
                return;

            var (caption, text) = Themes.AppTheme.TitleBarColors;
            int captionColor = ToColorRef(caption.R, caption.G, caption.B);
            int textColor = ToColorRef(text.R, text.G, text.B);

            DwmSetWindowAttribute(windowHandle, DwmwaCaptionColor, ref captionColor, Marshal.SizeOf<int>());
            DwmSetWindowAttribute(windowHandle, DwmwaTextColor, ref textColor, Marshal.SizeOf<int>());
        }

        private static int ToColorRef(byte red, byte green, byte blue)
        {
            return red | (green << 8) | (blue << 16);
        }

        [DllImport("dwmapi.dll")]
        private static extern int DwmSetWindowAttribute(
            IntPtr hwnd,
            int dwAttribute,
            ref int pvAttribute,
            int cbAttribute);

        private void LoadClientAppSettings(ClientAppSettings settings)
        {
            LoginLanguageBox.SelectedValue = DashboardLanguageBox.SelectedValue = Texts.Language;

            if (settings.RememberServer && !string.IsNullOrWhiteSpace(settings.RememberedServerUrl))
            {
                RememberServerCheckBox.IsChecked = true;
                ServerUrlTextBox.Text = settings.RememberedServerUrl;
            }

            UseDefaultDownloadDirectoryCheckBox.IsChecked = settings.UseDefaultDownloadDirectory;
            SetDefaultDownloadDirectoryText(settings.DefaultDownloadDirectory);
        }

        private void Language_Changed(object sender, SelectionChangedEventArgs e)
        {
            if (!IsLoaded || sender is not ComboBox box || box.SelectedValue is not string code || code == Texts.Language)
                return;

            string directory = GetDefaultDownloadDirectoryFromTextBox();
            var settings = _appSettingsService.Load();
            settings.Language = code;
            try { _appSettingsService.Save(settings); }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                box.SelectedValue = Texts.Language;
                MessageBox.Show(this, Texts.T("CannotSaveLanguage"), "NOX", MessageBoxButton.OK, MessageBoxImage.Warning);
                return;
            }
            Texts.Apply(code);
            LoginLanguageBox.SelectedValue = DashboardLanguageBox.SelectedValue = code;
            SetDefaultDownloadDirectoryText(directory);
            foreach (var label in new[] { AuthErrorTextBlock, SignedInUserTextBlock, ContactsStatus })
            {
                string next = Texts.Refresh(label.Text);
                if (next != label.Text) label.Text = next;
            }
            foreach (var button in new[] { SignInButton, CreateAccountButton })
                if (button.Content is string old)
                {
                    string next = Texts.Refresh(old);
                    if (next != old) button.Content = next;
                }
            UpdateRegistrationHint();
            UpdatePasswordStrengthVisuals();
            ShowUpdateOnVersionLabel();
            foreach (var label in new[] { ComposerStatus, ChatArchiveStatus })
            {
                string next = Texts.Refresh(label.Text);
                if (next != label.Text) label.Text = next;
            }
            RelocalizeChat();
        }

        private double _designWidth;
        private double _designHeight;

        private void ApplyScaledWindowSize(double designWidth, double designHeight)
        {
            StopAuthWindowAnimation();
            if (WindowState != WindowState.Normal) WindowState = WindowState.Normal;
            _designWidth = designWidth;
            _designHeight = designHeight;
            SizeToContent = SizeToContent.Manual;
            ResizeMode = ResizeMode.NoResize;
            UpdateWorkspaceLayout();
            Width = Math.Clamp(designWidth, MinWidth, MaxWidth);
            Height = Math.Clamp(designHeight, MinHeight, MaxHeight);
            Dispatcher.InvokeAsync(() => Views.WindowLayout.KeepOnMonitor(this), DispatcherPriority.Loaded);
        }

        private void UpdateWorkspaceLayout()
        {
            if (AuthScreen.Visibility == Visibility.Visible && _authLayoutReady)
            {
                if (Views.WindowLayout.WorkSize(this) != _authWorkSize)
                    RequestAuthWindowResize(false);
                return;
            }
            if (_dashboardResizable)
            {
                UpdateDashboardBounds(Views.WindowLayout.WorkSize(this));
                return;
            }
            if (_designWidth == 0) return;
            Size area = Views.WindowLayout.WorkSize(this);
            double maxWidth = Math.Min(_designWidth, Math.Max(1, area.Width - WindowScreenPadding));
            double maxHeight = Math.Min(_designHeight, Math.Max(1, area.Height - WindowScreenPadding));
            MinWidth = maxWidth;
            MinHeight = maxHeight;
            MaxWidth = maxWidth;
            MaxHeight = maxHeight;
        }

        private void ArrangeDashboardHeader()
        {
            if (HeaderActions is null) return;
            bool compact = ActualWidth < 540;
            Grid.SetRow(HeaderActions, compact ? 1 : 0);
            Grid.SetColumn(HeaderActions, compact ? 0 : 1);
            Grid.SetColumnSpan(HeaderActions, compact ? 2 : 1);
            HeaderActions.Margin = compact ? new Thickness(0, 6, 0, 0) : new Thickness(0);
        }

        private async void SignInButton_Click(object sender, RoutedEventArgs e)
        {
            AuthErrorTextBlock.Text = string.Empty;
            AuthErrorTextBlock.SetResourceReference(TextBlock.ForegroundProperty, "NoxErrorTextBrush");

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

            string username = UsernameTextBox.Text.Trim();
            string password = PasswordBox.Password;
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
                    await System.Windows.Threading.Dispatcher.Yield(DispatcherPriority.Background);
                    bool exists = await _apiClient.UsernameExistsAsync(username);
                    SetUsernameChoice(exists ? true : null);
                    if (exists) FocusPasswordField();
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
                    OwnIdentityRecoveryAction recoveryAction = ShowOwnIdentityMismatchWarning(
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
                    await _preKeyBootstrapService.EnsurePreKeysAsync(_apiClient, _vault);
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

                AuthScreen.Visibility = Visibility.Collapsed;
                Title = "NOX | End-to-End Encrypted File Transfer";
                MainShell.Visibility = Visibility.Visible;
                ShowDashboardWindow();
                ShowHome();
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
            }
        }

        private bool TryGetServerAddress(out string address)
        {
            address = string.Empty;
            string host = ServerUrlTextBox.Text.Trim();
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
            PasswordLabelTextBlock.Visibility = PasswordField.Visibility = ShowPasswordCheckBox.Visibility =
                exists.HasValue ? Visibility.Visible : Visibility.Collapsed;
            ConfirmPasswordLabelTextBlock.Visibility = ConfirmPasswordField.Visibility =
                exists == false ? Visibility.Visible : Visibility.Collapsed;
            PasswordBox.IsEnabled = exists.HasValue;
            ConfirmPasswordBox.IsEnabled = exists == false;
            RememberPasswordCheckBox.Visibility = exists == true && _savedPasswordAvailable ? Visibility.Visible : Visibility.Collapsed;
            SignInButton.Visibility = exists == false ? Visibility.Collapsed : Visibility.Visible;
            CreateAccountButton.Visibility = exists == false ? Visibility.Visible : Visibility.Collapsed;
            CreateAccountButton.IsDefault = exists == false;
            SwitchAuthModeButton.Visibility = _isServerConnectionVerified ? Visibility.Visible : Visibility.Collapsed;
            SwitchAuthModeLabel.SetResourceReference(TextBlock.TextProperty,
                exists == false ? "NoxText.AlreadyHaveAccount" : "NoxText.NoAccount");
            AuthHeading.SetResourceReference(TextBlock.TextProperty, !_isServerConnectionVerified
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
            else FocusPasswordField();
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
                RegistrationPasswordHint.Visibility = Visibility.Collapsed;
                RegistrationPasswordHint.Text = string.Empty;
                CreateAccountButton.IsEnabled = false;
                return;
            }

            string password = PasswordBox.Password;
            string confirmation = ConfirmPasswordBox?.Password ?? string.Empty;
            string missing = MissingPasswordRequirements(password);
            bool mismatch = confirmation.Length > 0 && confirmation != password;
            bool valid = missing.Length == 0 && confirmation == password;
            // First the requirements, then the second password: one message at a time.
            RegistrationPasswordHint.Text = missing.Length > 0 ? Texts.T("StillNeeded", missing)
                : mismatch ? Texts.T("PasswordsDoNotMatch")
                : !valid ? Texts.T("RepeatThePasswordToConfirmIt")
                : Texts.T("PasswordMeetsTheRequirements");
            RegistrationPasswordHint.SetResourceReference(TextBlock.ForegroundProperty, valid ? "NoxAccentInkBrush"
                : missing.Length == 0 && mismatch ? "NoxErrorTextBrush"
                : "TextMutedBrush");
            RegistrationPasswordHint.Visibility = Visibility.Visible;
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
                UsernameLabelTextBlock.Visibility = UsernameTextBox.Visibility = Visibility.Visible;
                SetUsernameChoice(null);
                AuthHeading.SetResourceReference(TextBlock.TextProperty, "NoxText.SignInAlt");
                ConnectedServerUrl.Text = serverUrl;
                ServerConnectionFields.Visibility = Visibility.Collapsed;
                ConnectedServerSummary.Visibility = Visibility.Visible;
                AuthErrorTextBlock.Text = ServerSchemeBox.SelectedIndex == 1
                    ? Texts.T("HTTPDoesNotEncryptCredentialsIn") : string.Empty;
                UsernameTextBox.Focus();
            }
            catch (Exception ex)
            {
                ResetServerConnectionState();
                AuthErrorTextBlock.SetResourceReference(TextBlock.ForegroundProperty, "NoxErrorTextBrush");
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
        private async void UsePublicServerCheckBox_Checked(object sender, RoutedEventArgs e)
        {
            if (_authRequestBusy || _isServerConnectionVerified)
            {
                UsePublicServerCheckBox.IsChecked = false;
                return;
            }
            AuthErrorTextBlock.SetResourceReference(TextBlock.ForegroundProperty, "NoxErrorTextBrush");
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
            string text = field.Text.Trim();
            int prefix = text.StartsWith("https://", StringComparison.OrdinalIgnoreCase) ? 8 :
                text.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ? 7 : 0;
            if (prefix != 0 && ServerSchemeBox != null)
            {
                ServerSchemeBox.SelectedIndex = prefix == 7 ? 1 : 0;
                field.Text = text[prefix..];
                field.CaretIndex = field.Text.Length;
            }
            ResetServerConnectionState();
        }

        private void UsernameTextBox_Changed(object sender, TextChangedEventArgs e)
        {
            // Usernames cannot contain spaces: they are dropped as soon as they are typed or pasted.
            // Setting Text raises this handler again with the cleaned value.
            if (sender is TextBox box && box.Text.Any(char.IsWhiteSpace))
            {
                int caret = box.CaretIndex - box.Text[..Math.Min(box.CaretIndex, box.Text.Length)].Count(char.IsWhiteSpace);
                box.Text = new string(box.Text.Where(character => !char.IsWhiteSpace(character)).ToArray());
                box.CaretIndex = Math.Clamp(caret, 0, box.Text.Length);
                return;
            }

            if (!_isServerConnectionVerified) return;
            if (_usernameExists != false) SetUsernameChoice(null);
            else QueuePasswordStrength();
            AuthErrorTextBlock.Text = string.Empty;
        }

        private void RememberServerCheckBox_Unchecked(object sender, RoutedEventArgs e)
        {
            if (_suppressRememberServerChange)
                return;

            _appSettingsService.ClearRememberedServer();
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

        private void ChooseDefaultDownloadDirectoryButton_Click(object sender, RoutedEventArgs e)
        {
            var folderDialog = new OpenFolderDialog
            {
                Title = Texts.T("ChooseTheDefaultFolder")
            };

            string currentDirectory = GetDefaultDownloadDirectoryFromTextBox();

            if (Directory.Exists(currentDirectory))
                folderDialog.InitialDirectory = currentDirectory;

            if (folderDialog.ShowDialog() != true)
                return;

            SetDefaultDownloadDirectoryText(folderDialog.FolderName);
            UseDefaultDownloadDirectoryCheckBox.IsChecked = true;

            ClientAppSettings settings = _appSettingsService.Load();
            settings.UseDefaultDownloadDirectory = true;
            settings.DefaultDownloadDirectory = folderDialog.FolderName;
            _appSettingsService.Save(settings);
        }

        private void SetDefaultDownloadDirectoryText(string? directory)
        {
            if (string.IsNullOrWhiteSpace(directory))
            {
                DefaultDownloadDirectoryTextBox.Text = DirectoryPlaceholder;
                DefaultDownloadDirectoryTextBox.SetResourceReference(ForegroundProperty, "TextMutedBrush");
                return;
            }

            DefaultDownloadDirectoryTextBox.Text = directory;
            DefaultDownloadDirectoryTextBox.SetResourceReference(ForegroundProperty, "TextPrimaryBrush");
        }

        private string GetDefaultDownloadDirectoryFromTextBox()
        {
            string directory = DefaultDownloadDirectoryTextBox.Text.Trim();

            return string.Equals(directory, DirectoryPlaceholder, StringComparison.Ordinal)
                ? string.Empty
                : directory;
        }

        private void ResetServerConnectionState()
        {
            if (!_isServerConnectionVerified && UsernameTextBox?.Visibility != Visibility.Visible)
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
            AuthHeading.SetResourceReference(TextBlock.TextProperty, "NoxText.Server");
            ServerConnectionFields.Visibility = Visibility.Visible;
            ConnectedServerSummary.Visibility = Visibility.Collapsed;
            ConnectedServerUrl.Text = string.Empty;
            UsernameLabelTextBlock.Visibility = Visibility.Collapsed;
            UsernameTextBox.Visibility = Visibility.Collapsed;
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
            string username = UsernameTextBox.Text.Trim();
            string password = PasswordBox.Password;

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

            if (MissingPasswordRequirements(password).Length != 0 || ConfirmPasswordBox.Password != password)
            {
                UpdateRegistrationHint();
                return;
            }

            try
            {
                SetLoginInputsBusy(true);
                CreateAccountButton.Content = Texts.T("Registering");
                await System.Windows.Threading.Dispatcher.Yield(DispatcherPriority.Background);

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

                var request = new RegisterRequest
                {
                    Username = username,
                    Password = password,
                    PayloadSalt = payloadSalt,
                    EncryptedKeyPayload = encryptedKeyPayload,
                    X25519PublicKey = x25519Identity.PublicKey,
                    Ed25519PublicKey = ed25519Identity.PublicKey,
                    MlDsaPublicKey = IdentityKeys.MlDsaPublicKey(ed25519Identity.PrivateKey)
                };

                await _apiClient.RegisterAsync(serverUrl, request);

                AuthErrorTextBlock.SetResourceReference(TextBlock.ForegroundProperty, "NoxAccentInkBrush");
                SetUsernameChoice(null);
                AuthErrorTextBlock.Text = Texts.T("AccountCreatedSelectContinueToSign");
                UsernameTextBox.Focus();
            }
            catch (Exception ex)
            {
                AuthErrorTextBlock.SetResourceReference(TextBlock.ForegroundProperty, "NoxErrorTextBrush");
                AuthErrorTextBlock.Text = GetUserFacingError(ex);
            }
            finally
            {
                SetLoginInputsBusy(false);
                CreateAccountButton.Content = Texts.T("Register");
            }
        }


        private bool EnsureRecipientTrusted(
            PreKeyBundleResponse bundle,
            string formattedFingerprint)
        {
            if (_vault is null)
                throw new InvalidOperationException(Texts.T("TheCryptographicVaultHasNotBeen"));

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
                bool trusted = ShowFingerprintTrustDialog(
                    windowTitle: Texts.T("TrustOnFirstUse"),
                    heading: Texts.T("VerifyRecipient"),
                    message: Texts.T("ThisIsTheFirstTimeYou", bundle.Username),
                    fingerprintLabel: Texts.T("RecipientFingerprint"),
                    formattedFingerprint: formattedFingerprint,
                    verificationText: Texts.T("CompareTheFingerprintWithTheRecipient"),
                    isWarning: false);

                if (!trusted)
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
                bool trusted = ShowFingerprintTrustDialog(
                    windowTitle: Texts.T("TransferBlocked"),
                    heading: Texts.T("TheTransferHasBeenBlocked"),
                    message: Texts.T("RecipientKeysChanged", bundle.Username),
                    fingerprintLabel: Texts.T("NewFingerprintDetected"),
                    formattedFingerprint: formattedFingerprint,
                    verificationText: Texts.T("VerifyTheNewFingerprintWithThe"),
                    isWarning: true);

                if (!trusted)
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

        private const int FingerprintGroupsPerRow = 4;

        private static string FormatFingerprintRows(string fingerprint) =>
            string.Join(Environment.NewLine, fingerprint.Split(' ', StringSplitOptions.RemoveEmptyEntries)
                .Chunk(FingerprintGroupsPerRow).Select(row => string.Join("  ", row)));

        private bool ShowFingerprintTrustDialog(
            string windowTitle,
            string heading,
            string message,
            string fingerprintLabel,
            string formattedFingerprint,
            string verificationText,
            bool isWarning)
        {
            string expectedSuffix = formattedFingerprint.Replace(" ", string.Empty)[^4..];
            string maskedFingerprint = formattedFingerprint[..^4] + "****";
            string fingerprintRows = FormatFingerprintRows(maskedFingerprint);

            var dialog = new Window
            {
                Title = windowTitle,
                Owner = this,
                Width = 384,
                SizeToContent = SizeToContent.Height,
                WindowStartupLocation = WindowStartupLocation.CenterOwner,
                ResizeMode = ResizeMode.NoResize,
                ShowInTaskbar = false,
                Background = (System.Windows.Media.Brush)FindResource("AppBackgroundBrush"),
                Foreground = (System.Windows.Media.Brush)FindResource("TextPrimaryBrush")
            };
            dialog.SourceInitialized += (_, _) => ApplyNativeTitleBarColors(dialog);

            var root = new Grid
            {
                Margin = new Thickness(16)
            };

            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });

            var title = new TextBlock
            {
                Text = heading,
                FontSize = 21,
                TextWrapping = TextWrapping.Wrap,
                FontWeight = FontWeights.SemiBold,
                Foreground = isWarning
                    ? (System.Windows.Media.Brush)FindResource("NoxErrorTextBrush")
                    : (System.Windows.Media.Brush)FindResource("NoxAccentInkBrush")
            };

            var warning = new TextBlock
            {
                Text = message,
                Margin = new Thickness(0, 8, 0, 12),
                FontSize = 15,
                LineHeight = 21,
                TextWrapping = TextWrapping.Wrap,
                Foreground = (System.Windows.Media.Brush)FindResource("TextPrimaryBrush")
            };

            var fingerprintLabelTextBlock = new TextBlock
            {
                Text = fingerprintLabel,
                FontSize = 15,
                FontWeight = FontWeights.SemiBold,
                Foreground = (System.Windows.Media.Brush)FindResource("TextMutedBrush")
            };

            var fingerprintBox = new TextBox
            {
                Text = fingerprintRows,
                Height = 102,
                Margin = new Thickness(0, 5, 0, 10),
                Padding = new Thickness(12, 6, 12, 6),
                FontFamily = new System.Windows.Media.FontFamily("Consolas"),
                FontSize = 17,
                IsReadOnly = true,
                TextWrapping = TextWrapping.Wrap,
                VerticalContentAlignment = VerticalAlignment.Top,
                Background = (System.Windows.Media.Brush)FindResource("NoxInputBackgroundBrush"),
                Foreground = (System.Windows.Media.Brush)FindResource("TextPrimaryBrush"),
                BorderBrush = (System.Windows.Media.Brush)FindResource("BorderBrush")
            };

            var verification = new TextBlock
            {
                Text = verificationText,
                FontSize = 15,
                LineHeight = 21,
                TextWrapping = TextWrapping.Wrap,
                Foreground = (System.Windows.Media.Brush)FindResource("TextPrimaryBrush")
            };

            var verificationPanel = new StackPanel();
            verificationPanel.Children.Add(verification);
            verificationPanel.Children.Add(new TextBlock
            {
                Text = Texts.T("EnterTheLast4CharactersProvided"),
                Margin = new Thickness(0, 8, 0, 4),
                FontSize = 14,
                TextWrapping = TextWrapping.Wrap
            });

            var suffixInput = new TextBox
            {
                MaxLength = 4,
                Width = 88,
                Height = 42,
                HorizontalAlignment = HorizontalAlignment.Left,
                VerticalContentAlignment = VerticalAlignment.Center,
                Padding = new Thickness(10, 4, 10, 4),
                FontFamily = new System.Windows.Media.FontFamily("Consolas"),
                FontSize = 20,
                Background = fingerprintBox.Background,
                Foreground = fingerprintBox.Foreground,
                BorderBrush = fingerprintBox.BorderBrush
            };
            var actions = new DockPanel();
            verificationPanel.Children.Add(actions);

            var verificationError = new TextBlock
            {
                Text = Texts.T("TheCharactersDoNotMatchCheck"),
                Visibility = Visibility.Collapsed,
                Margin = new Thickness(0, 8, 0, 0),
                FontSize = 15,
                TextWrapping = TextWrapping.Wrap,
                Foreground = (System.Windows.Media.Brush)FindResource("NoxErrorTextBrush")
            };
            verificationPanel.Children.Add(verificationError);

            var buttons = new StackPanel
            {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Right,
                VerticalAlignment = VerticalAlignment.Center
            };

            var rejectButton = new Button
            {
                Content = Texts.T("Cancel"),
                Width = 82,
                Height = 40,
                FontSize = 15,
                IsCancel = true,
                Background = System.Windows.Media.Brushes.Transparent,
                Foreground = (System.Windows.Media.Brush)FindResource("TextPrimaryBrush"),
                BorderBrush = (System.Windows.Media.Brush)FindResource("BorderBrush")
            };

            var trustButton = new Button
            {
                Content = Texts.T("Check"),
                IsDefault = true,
                Width = 78,
                Height = 40,
                Margin = new Thickness(6, 0, 0, 0),
                FontSize = 15,
                Background = (System.Windows.Media.Brush)FindResource("PrimaryBrush"),
                Foreground = System.Windows.Media.Brushes.White,
                BorderBrush = (System.Windows.Media.Brush)FindResource("PrimaryBrush")
            };

            rejectButton.Click += (_, _) => dialog.DialogResult = false;
            suffixInput.TextChanged += (_, _) => verificationError.Visibility = Visibility.Collapsed;
            trustButton.Click += (_, _) =>
            {
                if (!string.Equals(suffixInput.Text.Trim(), expectedSuffix, StringComparison.OrdinalIgnoreCase))
                {
                    verificationError.Visibility = Visibility.Visible;
                    suffixInput.Focus();
                    suffixInput.SelectAll();
                    return;
                }

                dialog.DialogResult = true;
            };

            buttons.Children.Add(rejectButton);
            buttons.Children.Add(trustButton);
            DockPanel.SetDock(buttons, Dock.Right);
            actions.Children.Add(buttons);
            actions.Children.Add(suffixInput);

            Grid.SetRow(title, 0);
            Grid.SetRow(warning, 1);
            Grid.SetRow(fingerprintLabelTextBlock, 2);
            Grid.SetRow(fingerprintBox, 3);
            Grid.SetRow(verificationPanel, 4);

            root.Children.Add(title);
            root.Children.Add(warning);
            root.Children.Add(fingerprintLabelTextBlock);
            root.Children.Add(fingerprintBox);
            root.Children.Add(verificationPanel);

            Views.WindowLayout.FitDialog(dialog, root);
            dialog.Loaded += (_, _) => suffixInput.Focus();

            return dialog.ShowDialog() == true;
        }

        private static bool ServerIdentityKeysDifferFromVault(
            ClientSession session,
            UserKeyPayload vault)
        {
            return !session.X25519PublicKey.SequenceEqual(vault.X25519IdentityPublicKey) ||
                   !session.Ed25519PublicKey.SequenceEqual(vault.Ed25519IdentityPublicKey);
        }

        private OwnIdentityRecoveryAction ShowOwnIdentityMismatchWarning(
            ClientSession session,
            UserKeyPayload vault)
        {
            string serverFingerprint = _fingerprintService.FormatFingerprint(
                _fingerprintService.ComputeFingerprint(
                    session.Username,
                    session.X25519PublicKey,
                    session.Ed25519PublicKey), bytesToShow: 32);

            string vaultFingerprint = _fingerprintService.FormatFingerprint(
                _fingerprintService.ComputeFingerprint(
                    session.Username,
                    vault.X25519IdentityPublicKey,
                    vault.Ed25519IdentityPublicKey), bytesToShow: 32);

            OwnIdentityRecoveryAction selectedAction = OwnIdentityRecoveryAction.Cancel;

            var dialog = new Window
            {
                Title = Texts.T("PossibleMITMAttack"),
                Owner = this,
                Width = 790,
                Height = 620,
                WindowStartupLocation = WindowStartupLocation.CenterOwner,
                ResizeMode = ResizeMode.NoResize,
                ShowInTaskbar = false,
                Background = (System.Windows.Media.Brush)FindResource("AppBackgroundBrush"),
                Foreground = (System.Windows.Media.Brush)FindResource("TextPrimaryBrush")
            };
            dialog.SourceInitialized += (_, _) => ApplyNativeTitleBarColors(dialog);

            var root = new Grid
            {
                Margin = new Thickness(36)
            };

            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            root.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });

            var title = new TextBlock
            {
                Text = Texts.T("YourPublicKeysHaveChanged"),
                FontSize = 27,
                FontWeight = FontWeights.SemiBold,
                Foreground = (System.Windows.Media.Brush)FindResource("NoxErrorTextBrush")
            };

            var message = new TextBlock
            {
                Text = Texts.T("OwnIdentityMismatch"),
                Margin = new Thickness(0, 20, 0, 0),
                FontSize = 18,
                LineHeight = 27,
                TextWrapping = TextWrapping.Wrap,
                Foreground = (System.Windows.Media.Brush)FindResource("TextPrimaryBrush")
            };

            var action = new TextBlock
            {
                Text = Texts.T("RecoveryExplanation"),
                Margin = new Thickness(0, 18, 0, 0),
                FontSize = 16,
                FontWeight = FontWeights.SemiBold,
                TextWrapping = TextWrapping.Wrap,
                Foreground = (System.Windows.Media.Brush)FindResource("NoxErrorTextBrush")
            };

            var fingerprints = new TextBlock
            {
                Text = Texts.T("RecoveryFingerprints", vaultFingerprint, serverFingerprint),
                Margin = new Thickness(0, 20, 0, 0),
                Padding = new Thickness(14),
                FontFamily = new System.Windows.Media.FontFamily("Consolas"),
                FontSize = 14,
                LineHeight = 21,
                TextWrapping = TextWrapping.Wrap,
                Background = (System.Windows.Media.Brush)FindResource("NoxInputBackgroundBrush"),
                Foreground = (System.Windows.Media.Brush)FindResource("TextPrimaryBrush")
            };

            var buttons = new StackPanel
            {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Right,
                Margin = new Thickness(0, 20, 0, 0)
            };

            var cancelButton = new Button
            {
                Content = Texts.T("CancelSignIn"),
                Width = 150,
                Height = 44,
                FontSize = 16,
                IsCancel = true,
                Background = System.Windows.Media.Brushes.Transparent,
                Foreground = (System.Windows.Media.Brush)FindResource("TextPrimaryBrush"),
                BorderBrush = (System.Windows.Media.Brush)FindResource("BorderBrush")
            };

            var createIdentityButton = new Button
            {
                Content = Texts.T("NewIdentity"),
                Width = 150,
                Height = 44,
                Margin = new Thickness(12, 0, 0, 0),
                FontSize = 16,
                Background = new System.Windows.Media.SolidColorBrush(
                    System.Windows.Media.Color.FromRgb(185, 56, 56)),
                Foreground = System.Windows.Media.Brushes.White,
                BorderBrush = new System.Windows.Media.SolidColorBrush(
                    System.Windows.Media.Color.FromRgb(185, 56, 56))
            };

            var restoreButton = new Button
            {
                Content = Texts.T("RestoreFromVault"),
                Width = 180,
                Height = 44,
                Margin = new Thickness(12, 0, 0, 0),
                FontSize = 16,
                IsDefault = true,
                Background = new System.Windows.Media.SolidColorBrush(
                    System.Windows.Media.Color.FromRgb(34, 197, 94)),
                Foreground = System.Windows.Media.Brushes.White,
                BorderBrush = new System.Windows.Media.SolidColorBrush(
                    System.Windows.Media.Color.FromRgb(34, 197, 94))
            };

            cancelButton.Click += (_, _) => dialog.Close();

            restoreButton.Click += (_, _) =>
            {
                selectedAction = OwnIdentityRecoveryAction.RestoreVaultIdentity;
                dialog.DialogResult = true;
            };

            createIdentityButton.Click += (_, _) =>
            {
                bool confirmed = ConfirmAction(dialog,
                    Texts.T("ConfirmIdentityReplacement"),
                    Texts.T("CreateANewCryptographicIdentity"),
                    Texts.T("NewIdentity"));

                if (!confirmed)
                    return;

                selectedAction = OwnIdentityRecoveryAction.CreateNewIdentity;
                dialog.DialogResult = true;
            };

            buttons.Children.Add(cancelButton);
            buttons.Children.Add(createIdentityButton);
            buttons.Children.Add(restoreButton);

            Grid.SetRow(title, 0);
            Grid.SetRow(message, 1);
            Grid.SetRow(action, 2);
            Grid.SetRow(fingerprints, 3);
            Grid.SetRow(buttons, 5);

            root.Children.Add(title);
            root.Children.Add(message);
            root.Children.Add(action);
            root.Children.Add(fingerprints);
            root.Children.Add(buttons);

            Views.WindowLayout.FitDialog(dialog, root);
            dialog.ShowDialog();

            return selectedAction;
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
                MessageBox.Show(
                    this,
                    operation + Texts.T("TheServerNowHasANew"),
                    Texts.T("IdentityRestored"),
                    MessageBoxButton.OK,
                    MessageBoxImage.Information);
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

        private void ShowDataTamperingWarning(bool removedFromServer)
        {
            var dialog = new Window
            {
                Title = Texts.T("FileIntegrityCompromised"),
                Owner = this,
                Width = 660,
                Height = 390,
                WindowStartupLocation = WindowStartupLocation.CenterOwner,
                ResizeMode = ResizeMode.NoResize,
                ShowInTaskbar = false,
                Background = (System.Windows.Media.Brush)FindResource("AppBackgroundBrush"),
                Foreground = (System.Windows.Media.Brush)FindResource("TextPrimaryBrush")
            };
            dialog.SourceInitialized += (_, _) => ApplyNativeTitleBarColors(dialog);

            var root = new Grid
            {
                Margin = new Thickness(36)
            };

            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            root.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });

            var title = new TextBlock
            {
                Text = Texts.T("PossibleTamperingDetected"),
                FontSize = 27,
                FontWeight = FontWeights.SemiBold,
                Foreground = (System.Windows.Media.Brush)FindResource("NoxErrorTextBrush")
            };

            var message = new TextBlock
            {
                Text = Texts.T("AuthenticationFailed"),
                Margin = new Thickness(0, 20, 0, 0),
                FontSize = 18,
                LineHeight = 27,
                TextWrapping = TextWrapping.Wrap,
                Foreground = (System.Windows.Media.Brush)FindResource("TextPrimaryBrush")
            };

            var action = new TextBlock
            {
                Text = removedFromServer
                    ? Texts.T("TamperedRemoved")
                    : Texts.T("TamperedNotConfirmed"),
                Margin = new Thickness(0, 18, 0, 0),
                FontSize = 19,
                FontWeight = FontWeights.SemiBold,
                TextWrapping = TextWrapping.Wrap,
                Foreground = (System.Windows.Media.Brush)FindResource("NoxErrorTextBrush")
            };

            var closeButton = new Button
            {
                Content = Texts.T("Close"),
                Width = 140,
                Height = 44,
                FontSize = 16,
                HorizontalAlignment = HorizontalAlignment.Right,
                IsDefault = true,
                IsCancel = true,
                Background = (System.Windows.Media.Brush)FindResource("PrimaryBrush"),
                Foreground = System.Windows.Media.Brushes.White,
                BorderBrush = (System.Windows.Media.Brush)FindResource("PrimaryBrush")
            };

            closeButton.Click += (_, _) => dialog.Close();

            Grid.SetRow(title, 0);
            Grid.SetRow(message, 1);
            Grid.SetRow(action, 2);
            Grid.SetRow(closeButton, 3);

            root.Children.Add(title);
            root.Children.Add(message);
            root.Children.Add(action);
            root.Children.Add(closeButton);

            Views.WindowLayout.FitDialog(dialog, root);
            dialog.ShowDialog();
        }

        private async Task SaveVaultAsync(string password)
        {
            if (_session is null || _vault is null || _vaultSession is null)
                throw new InvalidOperationException(Texts.T("TheCryptographicSessionOrVaultIs"));

            // Same encrypted format, key already derived at sign-in (no Argon2 here).
            await _vaultSession.SaveAsync();
        }        

        private void LogoutButton_Click(object sender, RoutedEventArgs e)
        {
            bool confirmed = ConfirmAction(this,
                Texts.T("LogOutOfThisSession"),
                Texts.T("Logout"),
                Texts.T("Logout"));

            if (!confirmed)
                return;

            // The saved password stays (it is forgotten from Settings or by unchecking the box at sign-in): the sign-in
            // screen is filled in again and Windows Hello is asked only when Sign in is pressed.
            Logout();
            _ = PrefillSavedLoginAsync(unlockNow: false);
        }

        private void Logout()
        {
            _session = null;
            _ = StopChatAsync();
            CloseConversation();
            ShowHome();
            IdentityUsername.Text = ContactsStatus.Text = string.Empty;
            IdentityFingerprint.ItemsSource = null;
            TrustedContactsListBox.Items.Clear();
            _sessionPassword = null;
            _vault = null;
            _apiClient.ClearAuthentication();

            SignedInUserTextBlock.Text = string.Empty;
            AuthErrorTextBlock.Text = string.Empty;
            AuthErrorTextBlock.SetResourceReference(TextBlock.ForegroundProperty, "NoxErrorTextBrush");
            ClearPasswordFields();
            ResetServerConnectionState();

            MainShell.Visibility = Visibility.Collapsed;
            AuthScreen.Visibility = Visibility.Visible;
            SetResourceReference(TitleProperty, "NoxText.EndToEndEncryptedFileTransfer");
            LeaveDashboardWindow();
            ResizeAuthWindow(false);
        }

        private sealed record ContactRow(string Username, string[] Groups);

        private void WorkspaceTab_Changed(object sender, SelectionChangedEventArgs e)
        {
            if (e.OriginalSource != WorkspaceTabs || _vault is null || _session is null) return;
            if (!ChatTab.IsSelected && _openConversation is not null)
                CloseConversation();
            if (SettingsTab.IsSelected)
                UpdateSettingsPage();
            else if (IdentityTab.IsSelected)
            {
                IdentityUsername.Text = _session.Username;
                IdentityFingerprint.ItemsSource = OwnFingerprint().Split(' ', StringSplitOptions.RemoveEmptyEntries);
            }
            else if (ContactsTab.IsSelected) RefreshTrustedContactsList();
        }

        private string OwnFingerprint()
        {
            if (_vault is null || _session is null) return string.Empty;
            return IdentityKeys.Fingerprint(_session.Username, _vault);
        }

        private void CopyIdentity_Click(object sender, RoutedEventArgs e)
        {
            if (_vault != null && _session != null)
                Clipboard.SetText(Texts.T("UsernameNFullFingerprint", _session.Username, OwnFingerprint()));
        }

        private void RefreshTrustedContactsList()
        {
            string? selected = (TrustedContactsListBox.SelectedItem as ContactRow)?.Username;
            TrustedContactsListBox.Items.Clear();
            if (_vault == null) return;
            foreach (var contact in GetVisibleTrustedContacts())
            {
                var row = new ContactRow(contact.Username, IdentityKeys.Fingerprint(contact).Split(' '));
                TrustedContactsListBox.Items.Add(row);
                if (row.Username == selected) TrustedContactsListBox.SelectedItem = row;
            }
            int count = TrustedContactsListBox.Items.Count;
            ContactsStatus.Text = count switch { 0 => Texts.T("NoTrustedContacts"), 1 => Texts.T("1TrustedContact"), _ => Texts.T("TrustedContacts", count) };
            RemoveTrustedContactButton.IsEnabled = TrustedContactsListBox.SelectedItem != null;
        }

        private void TrustedContactsListBox_SelectionChanged(object sender, System.Windows.Controls.SelectionChangedEventArgs e)
        {
            RemoveTrustedContactButton.IsEnabled = TrustedContactsListBox.SelectedIndex >= 0;
        }

        private async void RemoveTrustedContactButton_Click(object sender, RoutedEventArgs e)
        {
            if (_vault is null || _sessionPassword is null)
                return;

            if (TrustedContactsListBox.SelectedItem is not ContactRow selectedContact) return;

            bool confirmed = ConfirmAction(this,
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

        private bool ConfirmAction(Window owner, string message, string title, string action)
        {
            var dialog = new Window { Owner = owner, Title = title, Width = 400, SizeToContent = SizeToContent.Height,
                WindowStartupLocation = WindowStartupLocation.CenterOwner, ResizeMode = ResizeMode.NoResize, ShowInTaskbar = false,
                Background = (System.Windows.Media.Brush)FindResource("AppBackgroundBrush"),
                Foreground = (System.Windows.Media.Brush)FindResource("TextPrimaryBrush") };
            dialog.SourceInitialized += (_, _) => ApplyNativeTitleBarColors(dialog);
            var panel = new StackPanel { Margin = new Thickness(18) };
            panel.Children.Add(new TextBlock { Text = message, TextWrapping = TextWrapping.Wrap, FontSize = 15 });
            var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right,
                Margin = new Thickness(0, 14, 0, 0) };
            var cancel = new Button { Content = Texts.T("Cancel"), IsCancel = true };
            var confirm = new Button { Content = action, Margin = new Thickness(8,0,0,0) };
            confirm.Click += (_, _) => dialog.DialogResult = true;
            buttons.Children.Add(cancel);
            buttons.Children.Add(confirm);
            panel.Children.Add(buttons);
            Views.WindowLayout.FitDialog(dialog, panel);
            dialog.Loaded += (_, _) => cancel.Focus();
            return dialog.ShowDialog() == true;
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


        private sealed class PendingEncryptedFile
        {
            public int FileIndex { get; set; }
            public byte[] FileHeader { get; set; } = [];
            public string TempEncryptedFilePath { get; set; } = string.Empty;
            public long CiphertextLength { get; set; }
        }
    }
}
