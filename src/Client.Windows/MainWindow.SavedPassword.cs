using Client.Core.Models;
using Client.Core.Services;
using Client.Windows.Services;
using System.Windows;

namespace Client.Windows;

/// <summary>
/// "Remember the password with Windows Hello": offered only when Windows Hello is backed by a TPM 2.0. At startup
/// the saved account is filled in (server, username and, after Windows Hello, the password); the user still
/// presses Sign in. Signing out, unchecking the box or "Forget the password" removes it.
/// </summary>
public partial class MainWindow
{
    private readonly ISavedPasswordStore _savedPasswords = new WindowsHelloPasswordStore();
    private bool _savedPasswordAvailable;
    private bool _savedLoginPrefillStarted;
    // The password filled in from Windows Hello: signing in with it again does not need to save it again.
    private string? _prefilledPassword;

    private void InitializeSavedPassword()
    {
        ContentRendered += async (_, _) => await PrefillSavedLoginAsync();
    }

    private async Task PrefillSavedLoginAsync()
    {
        if (_savedLoginPrefillStarted) return;
        _savedLoginPrefillStarted = true;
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
