// Platform part of the Avalonia client: state, window layout, language, pickers, drag and drop,
// navigation and the members whose WPF version depended on WPF-only APIs.
// The flows themselves are in MainWindow.Flows.cs (ported 1:1 from Client.Windows).
using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Media;
using Avalonia.Platform.Storage;
using Avalonia.Threading;
using Avalonia.VisualTree;
using Client.Core;
using Client.Core.Interfaces;
using Client.Core.Models;
using Client.Core.Services;
using Client.MacOS.Views;
using CryptoEngine.Interfaces;
using CryptoEngine.Services;
using Shared.DTO.Transfers;
using Shared.DTO.X3DH;

namespace Client.MacOS
{
    public partial class MainWindow : Window
    {

        private const int MaximumFilesPerTransfer = 20;
        private const double AuthDesignWidth = 432;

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
        private bool _authRequestBusy;
        private int _currentPage;




        private const int FingerprintGroupsPerRow = 4;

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
            InitializeComponent();
            var version = typeof(MainWindow).Assembly.GetName().Version!;
            ClientVersionLabel.Text = "v." + version.ToString(version.Build > 0 ? 3 : 2);

            LoadClientAppSettings(settings);
            _suppressRememberServerChange = false;
            InitializeAuthLayout();
            InitializePasswordStrength();
            InitializeAccountMenu();
            InitializeUpdateCheck();
            InitializeChatUi();
            ShowAuthWindow();
            // The screen is known only once the window is open: apply its height limit again.
            Opened += (_, _) => { if (AuthScreen.IsVisible) ShowAuthWindow(); };
        }

        // ---------------- resources and text ----------------

        /// <summary>Theme brush by key; also accepts the legacy WPF key names used by the ported flows.</summary>
        private IBrush Res(string key)
        {
            string mapped = key switch
            {
                "TextMutedBrush" => "NoxTextMutedBrush",
                "TextPrimaryBrush" => "NoxTextBrush",
                "AccentBrush" or "PrimaryBrush" => "NoxAccentBrush",
                "AppBackgroundBrush" => "NoxWindowBrush",
                "BorderBrush" => "NoxBorderBrush",
                _ => key
            };
            return this.TryFindResource(mapped, ActualThemeVariant, out object? value) && value is IBrush brush
                ? brush
                : Brushes.Transparent;
        }

        private static void SetTextResource(TextBlock textBlock, string key) =>
            textBlock.Bind(TextBlock.TextProperty, textBlock.GetResourceObservable(key));

        // ---------------- window layout ----------------

        private void ShowAuthWindow()
        {
            LeaveDashboardWindow();
            SizeToContent = SizeToContent.Height;
            Width = AuthDesignWidth;
            // Never taller than the usable screen (menu bar and Dock excluded): the card scrolls instead.
            Avalonia.Platform.Screen? screen = Screens.ScreenFromWindow(this) ?? Screens.Primary;
            MaxHeight = screen is null ? double.PositiveInfinity : Math.Max(400, screen.WorkingArea.Height / screen.Scaling - 24);
            Background = new LinearGradientBrush
            {
                StartPoint = new RelativePoint(0, 0, RelativeUnit.Relative),
                EndPoint = new RelativePoint(1, 1, RelativeUnit.Relative),
                GradientStops = { new GradientStop(Color.Parse("#14211C"), 0), new GradientStop(Color.Parse("#0E1116"), 0.7) }
            };
        }

        private void ApplyScaledWindowSize(double designWidth, double designHeight)
        {
            SizeToContent = SizeToContent.Manual;
            MaxHeight = double.PositiveInfinity;
            Width = designWidth;
            Height = designHeight;
            Background = Res("NoxWindowBrush");
        }

        // The WPF client animates its sign-in window height; Avalonia sizes it to content instead.
        private static void PrepareAuthTransition() { }
        private static void RequestAuthWindowResize(bool animate) { }
        private static void StopAuthWindowAnimation() { }

        private void ResizeAuthWindow(bool animate)
        {
            if (AuthScreen.IsVisible) ShowAuthWindow();
        }

        private void InitializeAuthLayout()
        {
            // Compact protocol box: the Fluent template keeps 32 px for the arrow; 24 px leave room for "HTTPS".
            ServerSchemeBox.TemplateApplied += (_, e) =>
            {
                if (e.NameScope.Find<PathIcon>("DropDownGlyph") is not { } glyph) return;
                glyph.Margin = new Thickness(0, 0, 8, 0);
                if (glyph.Parent is Grid { ColumnDefinitions.Count: 2 } grid)
                    grid.ColumnDefinitions[1].Width = new GridLength(24);
            };

            AuthErrorTextBlock.PropertyChanged += (_, e) =>
            {
                if (e.Property == TextBlock.TextProperty)
                    AuthNotice.IsVisible = !string.IsNullOrWhiteSpace(AuthErrorTextBlock.Text);
            };
        }

        // ---------------- settings and language ----------------

        private void LoadClientAppSettings(ClientAppSettings settings)
        {
            SyncLanguageSelectors();

            if (settings.RememberServer && !string.IsNullOrWhiteSpace(settings.RememberedServerUrl))
            {
                RememberServerCheckBox.IsChecked = true;
                ServerUrlTextBox.Text = settings.RememberedServerUrl;
            }

            UseDefaultDownloadDirectoryCheckBox.IsChecked = settings.UseDefaultDownloadDirectory;
            SetDefaultDownloadDirectoryText(settings.DefaultDownloadDirectory);
        }

        private bool _syncingLanguage;

        private void SyncLanguageSelectors()
        {
            _syncingLanguage = true;
            LoginLanguageBox.SelectedIndex = Texts.Language == "en" ? 1 : 0;
            _syncingLanguage = false;
            LanguageItCheck.Opacity = Texts.Language == "it" ? 1 : 0;
            LanguageEnCheck.Opacity = Texts.Language == "en" ? 1 : 0;
            LanguageItButton.Classes.Set("selected", Texts.Language == "it");
            LanguageEnButton.Classes.Set("selected", Texts.Language == "en");
        }

        private void LoginLanguageBox_SelectionChanged(object? sender, SelectionChangedEventArgs e)
        {
            if (_syncingLanguage || LoginLanguageBox.SelectedItem is not ComboBoxItem { Tag: string code }) return;
            ChangeLanguage(code);
        }

        private void LanguageMenu_Click(object? sender, RoutedEventArgs e)
        {
            if (sender is Button { Tag: string code }) ChangeLanguage(code);
        }

        private async void ChangeLanguage(string code)
        {
            if (code == Texts.Language) return;

            string directory = GetDefaultDownloadDirectoryFromTextBox();
            var settings = _appSettingsService.Load();
            settings.Language = code;
            try { _appSettingsService.Save(settings); }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                SyncLanguageSelectors();
                await ShowInfoAsync(Texts.T("CannotSaveLanguage"), "NOX");
                return;
            }
            Texts.Apply(code);
            SyncLanguageSelectors();
            SetDefaultDownloadDirectoryText(directory);
            foreach (var label in new[] { AuthErrorTextBlock, SignedInUserTextBlock, ContactsStatus })
            {
                string old = label.Text ?? string.Empty;
                string next = Texts.Refresh(old);
                if (next != old) label.Text = next;
            }
            foreach (var button in new[] { SignInButton, CreateAccountButton })
                if (button.Content is string old)
                {
                    string next = Texts.Refresh(old);
                    if (next != old) button.Content = next;
                }
            UpdateRegistrationHint();
            UpdatePasswordStrengthVisuals();
            RefreshUpdateTooltip();
            if (_currentPage == 3) RefreshTrustedContactsList();
            string archiveStatus = Texts.Refresh(ChatArchiveStatus.Text ?? string.Empty);
            if (archiveStatus != ChatArchiveStatus.Text) ChatArchiveStatus.Text = archiveStatus;
            RelocalizeChat();
        }

        private void RememberServerCheckBox_Changed(object? sender, RoutedEventArgs e)
        {
            if (_suppressRememberServerChange || RememberServerCheckBox.IsChecked == true)
                return;

            _appSettingsService.ClearRememberedServer();
        }

        private async void ChooseDefaultDownloadDirectoryButton_Click(object? sender, RoutedEventArgs e)
        {
            string currentDirectory = GetDefaultDownloadDirectoryFromTextBox();
            string? folder = await PickFolderAsync(Texts.T("ChooseTheDefaultFolder"),
                Directory.Exists(currentDirectory) ? currentDirectory : null);
            if (folder is null)
                return;

            SetDefaultDownloadDirectoryText(folder);
            UseDefaultDownloadDirectoryCheckBox.IsChecked = true;

            ClientAppSettings settings = _appSettingsService.Load();
            settings.UseDefaultDownloadDirectory = true;
            settings.DefaultDownloadDirectory = folder;
            _appSettingsService.Save(settings);
        }

        // The folder is shown as text; the watermark covers the empty state.
        private void SetDefaultDownloadDirectoryText(string? directory) =>
            DefaultDownloadDirectoryTextBox.Text = string.IsNullOrWhiteSpace(directory) ? string.Empty : directory;

        private string GetDefaultDownloadDirectoryFromTextBox() =>
            (DefaultDownloadDirectoryTextBox.Text ?? string.Empty).Trim();

        // ---------------- pickers ----------------

        private async Task<string?> PickFolderAsync(string title, string? startDirectory)
        {
            var options = new FolderPickerOpenOptions { Title = title, AllowMultiple = false };
            if (startDirectory is not null)
                options.SuggestedStartLocation = await StorageProvider.TryGetFolderFromPathAsync(startDirectory);

            IReadOnlyList<IStorageFolder> folders = await StorageProvider.OpenFolderPickerAsync(options);
            return folders.Count == 0 ? null : folders[0].TryGetLocalPath();
        }

        // ---------------- drop zone ----------------

        // Drag and drop uses the Avalonia 11 IDataObject API (still supported, marked obsolete in 11.3).
#pragma warning disable CS0618

#pragma warning restore CS0618

        // In WPF this forced colours set by code; here the button styles follow IsEnabled.
        // ---------------- recipient ----------------

        // The WPF field drew its placeholder as text; Avalonia uses the TextBox watermark instead,
        // so the placeholder helpers have nothing to do and the field is empty when nothing was typed.
        // ---------------- navigation ----------------

        private void Nav_Click(object? sender, RoutedEventArgs e)
        {
            if (sender is Button { Tag: string tag } && int.TryParse(tag, out int page))
                SelectPage(page);
        }

        /// <summary>0 start page, 2 fingerprint, 3 trusted contacts, 4 settings, 5 the open conversation.</summary>
        private void SelectPage(int page)
        {
            _currentPage = page;
            Button?[] nav = [null, null, NavIdentity, NavContacts, NavSettings];
            Control?[] pages = [HomePage, null, IdentityPage, ContactsPage, SettingsPage, ChatPage];
            for (int i = 0; i < pages.Length; i++)
            {
                if (i < nav.Length) nav[i]?.Classes.Set("selected", i == page);
                if (pages[i] is { } shown) shown.IsVisible = i == page;
            }
            if (page != 5 && _openConversation is not null)
                CloseConversation();
            if (page == 4)
                UpdateSettingsPage();

            if (_vault is null || _session is null) return;
            if (page == 2)
            {
                IdentityUsername.Text = _session.Username;
                IdentityFingerprint.ItemsSource = OwnFingerprint().Split(' ', StringSplitOptions.RemoveEmptyEntries);
            }
            else if (page == 3) RefreshTrustedContactsList();
        }

        // ---------------- inbox ----------------

        // ---------------- identity and contacts ----------------

        private sealed record ContactRow(string Username, string[] Groups);

        private async void CopyIdentity_Click(object? sender, RoutedEventArgs e)
        {
            if (_vault == null || _session == null || Clipboard is null)
                return;
            await Clipboard.SetTextAsync(Texts.T("UsernameNFullFingerprint", _session.Username, OwnFingerprint()));
        }

        private void RefreshTrustedContactsList()
        {
            string? selected = (TrustedContactsListBox.SelectedItem as ContactRow)?.Username;
            TrustedContactsListBox.Items.Clear();
            if (_vault == null) return;
            foreach (var contact in GetVisibleTrustedContacts())
            {
                byte[] hash = _fingerprintService.ComputeFingerprint(contact.Username, contact.X25519IdentityPublicKey, contact.Ed25519IdentityPublicKey);
                var row = new ContactRow(contact.Username, _fingerprintService.FormatFingerprint(hash, hash.Length).Split(' '));
                TrustedContactsListBox.Items.Add(row);
                if (row.Username == selected) TrustedContactsListBox.SelectedItem = row;
            }
            int count = TrustedContactsListBox.Items.Count;
            ContactsStatus.Text = count switch { 0 => Texts.T("NoTrustedContacts"), 1 => Texts.T("1TrustedContact"), _ => Texts.T("TrustedContacts", count) };
            RemoveTrustedContactButton.IsEnabled = TrustedContactsListBox.SelectedItem != null;
        }

        // ---------------- logout ----------------

        private void Logout()
        {
            _session = null;
            _ = StopChatAsync();
            CloseConversation();
            SelectPage(0);
            IdentityUsername.Text = ContactsStatus.Text = string.Empty;
            IdentityFingerprint.ItemsSource = null;
            TrustedContactsListBox.Items.Clear();
            _sessionPassword = null;
            _vault = null;
            _apiClient.ClearAuthentication();

            SignedInUserTextBlock.Text = string.Empty;
            AuthErrorTextBlock.Text = string.Empty;
            AuthErrorTextBlock.Foreground = Brushes.IndianRed;
            ClearPasswordFields();
            ResetServerConnectionState();

            MainShell.IsVisible = false;
            AuthScreen.IsVisible = true;
            ShowAuthWindow();
        }

        // ---------------- dialogs ----------------

        private Task ShowInfoAsync(string message, string title) =>
            NoxDialogs.ShowInfoAsync(this, message, title);

        private Task<bool> ConfirmActionAsync(Window owner, string message, string title, string action) =>
            NoxDialogs.ConfirmAsync(owner, message, title, action);

        private Task<bool> ShowFingerprintTrustDialogAsync(
            string windowTitle,
            string heading,
            string message,
            string fingerprintLabel,
            string formattedFingerprint,
            string verificationText,
            bool isWarning) =>
            NoxDialogs.FingerprintTrustAsync(this, windowTitle, heading, message, fingerprintLabel,
                FormatFingerprintRows, formattedFingerprint, verificationText, isWarning);

        private async Task<OwnIdentityRecoveryAction> ShowOwnIdentityMismatchWarningAsync(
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

            return await NoxDialogs.OwnIdentityMismatchAsync(this, vaultFingerprint, serverFingerprint) switch
            {
                NoxDialogs.IdentityChoice.RestoreVaultIdentity => OwnIdentityRecoveryAction.RestoreVaultIdentity,
                NoxDialogs.IdentityChoice.CreateNewIdentity => OwnIdentityRecoveryAction.CreateNewIdentity,
                _ => OwnIdentityRecoveryAction.Cancel
            };
        }

        private Task ShowDataTamperingWarningAsync(bool removedFromServer) =>
            NoxDialogs.DataTamperingAsync(this, removedFromServer);

        private sealed class PendingEncryptedFile
        {
            public int FileIndex { get; set; }
            public byte[] FileHeader { get; set; } = [];
            public string TempEncryptedFilePath { get; set; } = string.Empty;
            public long CiphertextLength { get; set; }
        }
    }
}
