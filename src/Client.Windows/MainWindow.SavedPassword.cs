using Client.Core.Models;
using Client.Core.Services;
using Client.Windows.Services;
using System.Windows;

namespace Client.Windows;

/// <summary>
/// "Remember the password with Windows Hello": offered only when Windows Hello is backed by a TPM 2.0. At startup
/// the saved account is filled in (server, username and, after Windows Hello, the password); the user still
/// presses Sign in. An available update comes first: Windows Hello is asked only after its prompt is closed. After
/// signing out the account is filled in again and Windows Hello is asked when Sign in is pressed with the password
/// field empty. Unchecking the box at sign-in or "Forget the password" removes it.
/// </summary>
public partial class MainWindow
{
    private readonly ISavedPasswordStore _savedPasswords = new WindowsHelloPasswordStore();
    private bool _savedPasswordAvailable;
    private bool _savedLoginPrefillStarted;
    private bool _savedLoginPrefillRunning;
    // The password filled in from Windows Hello: signing in with it again does not need to save it again.
    private string? _prefilledPassword;

    private void InitializeSavedPassword()
    {
        ContentRendered += async (_, _) =>
        {
            if (_savedLoginPrefillStarted) return;
            _savedLoginPrefillStarted = true;
            await PrefillSavedLoginAsync(unlockNow: true);
        };
    }

    /// <param name="unlockNow">True at startup: Windows Hello is asked at once. False after signing out: it is asked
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
            RememberPasswordCheckBox.Visibility = Visibility.Visible;

        ClientAppSettings settings = LoadSettingsSafely();
        if (!_savedPasswordAvailable || settings.SavedLoginServerUrl.Length == 0 || settings.SavedLoginUsername.Length == 0 ||
            AuthScreen.Visibility != Visibility.Visible || _authRequestBusy || _isServerConnectionVerified)
            return;

        // Same steps as the user: connect to the server, check the username, then the password.
        ServerUrlTextBox.Text = settings.SavedLoginServerUrl;
        if (!TryGetServerAddress(out string serverUrl)) return;
        await CheckServerConnectionAsync(serverUrl);
        if (!_isServerConnectionVerified || AuthScreen.Visibility != Visibility.Visible) return;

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
        if (UsernameTextBox.Text.Trim() != username || AuthScreen.Visibility != Visibility.Visible) return;
        SetUsernameChoice(true);
        RememberPasswordCheckBox.IsChecked = true;
        if (!unlockNow)
        {
            SignInButton.Focus();
            return;
        }

        // The update prompt has priority: Windows Hello is asked only once it was declined, or when there is none.
        await _startupUpdatePrompt.Task;
        if (UsernameTextBox.Text.Trim() != username || _usernameExists != true || AuthScreen.Visibility != Visibility.Visible) return;

        string? password = await _savedPasswords.LoadAsync(serverUrl, username);
        if (UsernameTextBox.Text.Trim() != username || _usernameExists != true || AuthScreen.Visibility != Visibility.Visible) return;
        if (password is null)
        {
            FocusPasswordField();
            return;
        }
        PasswordBox.Password = _prefilledPassword = password;
        SignInButton.Focus();
    }

    /// <summary>
    /// Sign in pressed with the password field empty: the saved password of this account, after Windows Hello.
    /// Null when there is none, the box is unchecked or the user cancelled.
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
            if (password is not null) PasswordBox.Password = _prefilledPassword = password;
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

    private static bool IsSavedLogin(ClientAppSettings settings, string serverUrl, string username) =>
        settings.SavedLoginUsername.Length != 0 &&
        string.Equals(settings.SavedLoginServerUrl, serverUrl, StringComparison.OrdinalIgnoreCase) &&
        string.Equals(settings.SavedLoginUsername, username.Trim(), StringComparison.OrdinalIgnoreCase);

    private void UpdateSavedPasswordCard()
    {
        bool saved = _session is not null && IsSavedLogin(LoadSettingsSafely(), _session.ServerUrl, _session.Username);
        SavedPasswordCard.Visibility = saved ? Visibility.Visible : Visibility.Collapsed;
    }

    private async void ForgetPasswordButton_Click(object sender, RoutedEventArgs e) => await ForgetSavedPasswordAsync();
}
