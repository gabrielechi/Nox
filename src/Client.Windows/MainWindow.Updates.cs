using Client.Windows.Services;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Input;
using System.Windows.Media;

namespace Client.Windows;

public partial class MainWindow
{
    private UpdateCheckService? _updateService;
    private AvailableUpdate? _availableUpdate;
    private bool _updateDialogOpen;
    // Completed once the update check at startup is over and its prompt, if any, was closed without installing.
    // The saved password waits for it, so an available update is offered before Windows Hello is asked.
    private readonly TaskCompletionSource _startupUpdatePrompt = new(TaskCreationOptions.RunContinuationsAsynchronously);

    /// <summary>Checks GitHub for a newer release once, in the background, after the window is shown.</summary>
    private void InitializeUpdateCheck()
    {
        ClientVersionLabel.MouseLeftButtonUp += (_, _) => ShowUpdateDialog();
        Closed += (_, _) => _updateService?.Dispose();
        Loaded += async (_, _) => await CheckForUpdatesAsync();
    }

    private async Task CheckForUpdatesAsync()
    {
        bool installing = false;
        try
        {
            Version current = typeof(MainWindow).Assembly.GetName().Version ?? new Version(0, 0);
            _updateService = new UpdateCheckService(current);
            AvailableUpdate? update = await _updateService.CheckAsync();
            if (update is null || !IsLoaded) return;

            _availableUpdate = update;
            ShowUpdateOnVersionLabel();

            if (string.Equals(LoadDismissedUpdateVersion(), update.Version.ToString(), StringComparison.Ordinal)) return;
            // Pop up only on the sign-in screen: installing closes NOX and must never interrupt a session or a transfer.
            // Filling in the saved account at startup is not a sign-in: it waits for this prompt.
            if (AuthScreen.Visibility != Visibility.Visible || (_authRequestBusy && !_savedLoginPrefillRunning)) return;
            installing = ShowUpdateDialog();
        }
        finally
        {
            // When the installer starts NOX closes, and the saved password is never unlocked.
            if (!installing) _startupUpdatePrompt.TrySetResult();
        }
    }

    /// <summary>The version label turns accent green and opens the update prompt when clicked.</summary>
    private void ShowUpdateOnVersionLabel()
    {
        if (_availableUpdate is null) return;
        ClientVersionLabel.SetResourceReference(System.Windows.Controls.TextBlock.ForegroundProperty, "NoxAccentInkBrush");
        ClientVersionLabel.Cursor = Cursors.Hand;
        ClientVersionLabel.IsHitTestVisible = true;
        ClientVersionLabel.ToolTip = Texts.T("UpdateVersionTooltip", UpdateCheckService.Display(_availableUpdate.Version));
    }

    /// <returns>True when the installer was started and NOX is closing.</returns>
    private bool ShowUpdateDialog()
    {
        if (_availableUpdate is null || _updateService is null || _updateDialogOpen) return false;
        AvailableUpdate update = _availableUpdate;
        string version = update.Version.ToString();

        _updateDialogOpen = true;
        var dialog = new Views.UpdateDialog(update, _updateService,
            string.Equals(LoadDismissedUpdateVersion(), version, StringComparison.Ordinal))
        {
            Owner = this
        };
        bool? result;
        try { result = dialog.ShowDialog(); }
        finally { _updateDialogOpen = false; }

        SaveDismissedUpdateVersion(dialog.DontShowAgain ? version : string.Empty);

        return result == true && dialog.InstallerPath is string installer && StartInstallerAndExit(installer);
    }

    private bool StartInstallerAndExit(string installerPath)
    {
        try
        {
            Process.Start(new ProcessStartInfo(installerPath) { UseShellExecute = true });
        }
        catch (Exception ex) when (ex is Win32Exception or InvalidOperationException or FileNotFoundException)
        {
            MessageBox.Show(this, Texts.T("UpdateInstallerStartFailed"), "NOX", MessageBoxButton.OK, MessageBoxImage.Warning);
            return false;
        }
        // Close NOX for real (also from the notification area) so the installer can replace NOX.exe.
        App.ExitApplication();
        return true;
    }

    private string LoadDismissedUpdateVersion()
    {
        try { return _appSettingsService.Load().DismissedUpdateVersion ?? string.Empty; }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.Text.Json.JsonException)
        {
            return string.Empty;
        }
    }

    private void SaveDismissedUpdateVersion(string version)
    {
        try
        {
            var settings = _appSettingsService.Load();
            if (string.Equals(settings.DismissedUpdateVersion, version, StringComparison.Ordinal)) return;
            settings.DismissedUpdateVersion = version;
            _appSettingsService.Save(settings);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.Text.Json.JsonException)
        {
            // Not being able to remember the choice only means the prompt may appear again.
        }
    }
}
