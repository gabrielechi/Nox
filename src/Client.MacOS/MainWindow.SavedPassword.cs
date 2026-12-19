using Avalonia.Interactivity;
using Avalonia.Threading;
using Client.Core.Models;
using Client.Core.Services;
using Client.MacOS.Services;

namespace Client.MacOS;

/// <summary>
/// "Remember the password in the Keychain". At startup the saved account is filled in (server, username and
/// password from the Keychain); the user still presses Sign in. An available update comes first: the Keychain is read
/// only after its prompt is closed. After signing out the account is filled in again and the Keychain is read when
/// Sign in is pressed with the password field empty. Unchecking the box at sign-in or "Forget the password" removes
/// it. Same flow as Client.Windows/MainWindow.SavedPassword.cs.
/// </summary>
public partial class MainWindow
{
    private readonly ISavedPasswordStore _savedPasswords = new KeychainPasswordStore();
    private bool _savedPasswordAvailable;
    private bool _savedLoginPrefillStarted;
    private bool _savedLoginPrefillRunning;
    // The password filled in from the Keychain: signing in with it again does not need to save it again.
    private string? _prefilledPassword;

    private void InitializeSavedPassword()
    {
        Opened += async (_, _) =>
        {
            if (_savedLoginPrefillStarted) return;
            _savedLoginPrefillStarted = true;
            await PrefillSavedLoginAsync(unlockNow: true);
        };
    }

    /// <param name="unlockNow">True at startup: the Keychain is read at once. False after signing out: it is read
    /// when Sign in is pressed (<see cref="UnlockSavedPasswordAsync"/>).</param>
    private async Task PrefillSavedLoginAsync(bool unlockNow)
    {
        _savedLoginPrefillRunning = unlockNow;
        try { await FillInSavedLoginAsync(unlockNow); }
        finally { _savedLoginPrefillRunning = false; }
    }

    private async Task FillInSavedLoginAsync(bool unlockNow)
    {
        _savedPasswordAvailable = await _savedPasswords.IsAvailableAsync();
        if (_usernameExists == true && _savedPasswordAvailable)
            RememberPasswordCheckBox.IsVisible = true;

        ClientAppSettings settings = LoadSettingsSafely();
        if (!_savedPasswordAvailable || settings.SavedLoginServerUrl.Length == 0 || settings.SavedLoginUsername.Length == 0 ||
            !AuthScreen.IsVisible || _authRequestBusy || _isServerConnectionVerified)
            return;

        // Same steps as the user: connect to the server, check the username, then the password.
        // Avalonia raises TextChanged later, through the dispatcher: the protocol and the host are set here, and
        // that handler runs before connecting (it would otherwise find "https://…" in the field and reset the state).
        SetServerAddressFields(settings.SavedLoginServerUrl);
        await Dispatcher.UIThread.InvokeAsync(static () => { }, DispatcherPriority.Background);
        if (!TryGetServerAddress(out string serverUrl)) return;
        await CheckServerConnectionAsync(serverUrl);
        if (!_isServerConnectionVerified || !AuthScreen.IsVisible) return;

        string username = settings.SavedLoginUsername;
        UsernameTextBox.Text = username;
        bool exists;
        SetLoginInputsBusy(true);
        try
        {
            exists = await _apiClient.UsernameExistsAsync(username);
        }
        catch (Exception)
        {
            return;
        }
        finally
        {
            SetLoginInputsBusy(false);
        }
        if (!exists)
        {
            // The account no longer exists on this server (for example, its database was reset).
            await ForgetSavedPasswordAsync();
            return;
        }
        if ((UsernameTextBox.Text ?? string.Empty).Trim() != username || !AuthScreen.IsVisible) return;
        SetUsernameChoice(true);
        RememberPasswordCheckBox.IsChecked = true;
        if (!unlockNow)
        {
            SignInButton.Focus();
            return;
        }

        // The update prompt has priority: the Keychain is read only once it was declined, or when there is none.
        await _startupUpdatePrompt.Task;
        if ((UsernameTextBox.Text ?? string.Empty).Trim() != username || _usernameExists != true || !AuthScreen.IsVisible) return;

        string? password = await _savedPasswords.LoadAsync(serverUrl, username);
        if ((UsernameTextBox.Text ?? string.Empty).Trim() != username || _usernameExists != true || !AuthScreen.IsVisible) return;
        if (password is null)
        {
            PasswordBox.Focus();
            return;
        }
        PasswordBox.Text = _prefilledPassword = password;
        SignInButton.Focus();
    }

    /// <summary>
    /// Sign in pressed with the password field empty: the saved password of this account, from the Keychain.
    /// Null when there is none, the box is unchecked or macOS refused.
    /// </summary>
    private async Task<string?> UnlockSavedPasswordAsync(string serverUrl, string username)
    {
        if (!_savedPasswordAvailable || RememberPasswordCheckBox.IsChecked != true ||
            !IsSavedLogin(LoadSettingsSafely(), serverUrl, username))
            return null;
        SetLoginInputsBusy(true);
        try
        {
            string? password = await _savedPasswords.LoadAsync(serverUrl, username);
            if (password is not null) PasswordBox.Text = _prefilledPassword = password;
            return password;
        }
        finally
        {
            SetLoginInputsBusy(false);
        }
    }

    /// <summary>After a sign-in: saves, keeps or removes the password as the check box says.</summary>
    private async Task UpdateSavedPasswordAsync(string serverUrl, string username, string password, bool remember)
    {
        ClientAppSettings settings = LoadSettingsSafely();
        bool savedForThisAccount = IsSavedLogin(settings, serverUrl, username);
        bool unchanged = savedForThisAccount && password == _prefilledPassword;
        _prefilledPassword = null;

        if (!remember || !_savedPasswordAvailable)
        {
            if (savedForThisAccount) await ForgetSavedPasswordAsync();
            return;
        }
        if (unchanged) return;

        if (settings.SavedLoginUsername.Length != 0 && !savedForThisAccount)
            await _savedPasswords.DeleteAsync(settings.SavedLoginServerUrl, settings.SavedLoginUsername);
        if (!await _savedPasswords.SaveAsync(serverUrl, username, password)) return;

        settings = LoadSettingsSafely();
        settings.SavedLoginServerUrl = serverUrl;
        settings.SavedLoginUsername = username;
        TrySaveSettings(settings);
        UpdateSavedPasswordCard();
    }

    private async Task ForgetSavedPasswordAsync()
    {
        ClientAppSettings settings = LoadSettingsSafely();
        if (settings.SavedLoginUsername.Length == 0) return;
        await _savedPasswords.DeleteAsync(settings.SavedLoginServerUrl, settings.SavedLoginUsername);
        settings = LoadSettingsSafely();
        settings.SavedLoginServerUrl = settings.SavedLoginUsername = string.Empty;
        TrySaveSettings(settings);
        RememberPasswordCheckBox.IsChecked = false;
        UpdateSavedPasswordCard();
    }

    /// <summary>Puts a saved address such as "https://host:port" into the protocol box and the host field.</summary>
    private void SetServerAddressFields(string serverUrl)
    {
        bool http = serverUrl.StartsWith("http://", StringComparison.OrdinalIgnoreCase);
        int prefix = http ? 7 : serverUrl.StartsWith("https://", StringComparison.OrdinalIgnoreCase) ? 8 : 0;
        ServerSchemeBox.SelectedIndex = http ? 1 : 0;
        ServerUrlTextBox.Text = serverUrl[prefix..];
    }

    private static bool IsSavedLogin(ClientAppSettings settings, string serverUrl, string username) =>
        settings.SavedLoginUsername.Length != 0 &&
        string.Equals(settings.SavedLoginServerUrl, serverUrl, StringComparison.OrdinalIgnoreCase) &&
        string.Equals(settings.SavedLoginUsername, username.Trim(), StringComparison.OrdinalIgnoreCase);

    private void UpdateSavedPasswordCard()
    {
        SavedPasswordCard.IsVisible = _session is not null && IsSavedLogin(LoadSettingsSafely(), _session.ServerUrl, _session.Username);
    }

    private async void ForgetPasswordButton_Click(object? sender, RoutedEventArgs e) => await ForgetSavedPasswordAsync();
}
