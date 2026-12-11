using System.ComponentModel;
using System.Diagnostics;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Controls.ApplicationLifetimes;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Threading;
using Client.Core.Services;
using Client.Linux;
using Client.Linux.Platform;

namespace Client.MacOS.Platform;

/// <summary>
/// Linux implementation of <see cref="DesktopIntegration"/>: Secret Service for the saved password, freedesktop
/// notifications and launcher badge over D-Bus, xdg-open and the FileManager1 interface for files, and updates of the
/// folder installed by install-nox-linux.sh. The tray icon (StatusNotifierItem) is Avalonia's, shared with macOS.
/// </summary>
internal static partial class DesktopIntegration
{
    /// <summary>File written by install-nox-linux.sh into the folder it installs: only that folder updates itself.</summary>
    internal const string InstallMarker = ".nox-install";

    private const string DesktopFile = Program.AppId + ".desktop";

    static DesktopIntegration()
    {
        FreedesktopBus.NotificationClicked += conversation =>
            Dispatcher.UIThread.Post(() => MainWindowOrNull?.ShowFromBackground(conversation));
    }

    private static MainWindow? MainWindowOrNull =>
        (Application.Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime)?.MainWindow as MainWindow;

    /// <summary>A second start of NOX, or the launcher clicked again: the window comes back to the front.</summary>
    public static void ShowMainWindow() => MainWindowOrNull?.ShowFromBackground();

    public static partial ISavedPasswordStore CreatePasswordStore() => new SecretServicePasswordStore();

    public static partial void ShowNotification(string title, string text, bool sound, string conversation) =>
        Forget(FreedesktopBus.ShowNotificationAsync(title, text, sound, conversation, NotificationIcon(), Program.AppId,
            Client.Core.Texts.T("OpenNox")));

    public static partial void SetUnreadBadge(int unread) => Forget(FreedesktopBus.SetLauncherCountAsync(DesktopFile, unread));

    public static partial void OpenFile(string path) => XdgOpen(path);

    public static partial void RevealInFileManager(string path) => Forget(RevealAsync(path));

    public static partial void OpenUrl(string url) => XdgOpen(url);

    public static partial IEnumerable<(string Key, string Source)> TextAliases() =>
    [
        ("ChatShowInFolderMac", "ChatShowInFolder"),
        ("KeepRunningExplanationMac", "KeepRunningExplanationLinux"),
        ("RememberPasswordKeychain", "RememberPasswordSecretService"),
        ("SavedPasswordKeychain", "SavedPasswordSecretService")
    ];

    /// <summary>
    /// The window keeps the title bar of the desktop: the space the macOS layout leaves for its traffic lights goes
    /// away. Ctrl+Q quits NOX for real, also when the desktop has no tray to offer "Quit NOX".
    /// </summary>
    public static partial void ConfigureMainWindow(MainWindow window)
    {
        window.ExtendClientAreaToDecorationsHint = false;
        window.AppRoot.RowDefinitions[0].Height = new GridLength(0);
        Thickness sidebar = window.SidebarLayout.Margin;
        window.SidebarLayout.Margin = new Thickness(sidebar.Left, 0, sidebar.Right, sidebar.Bottom);
        Thickness brand = window.AuthBrand.Margin;
        window.AuthBrand.Margin = new Thickness(brand.Left, brand.Top + 12, brand.Right, brand.Bottom);
        Thickness pages = window.PagesHost.Margin;
        window.PagesHost.Margin = new Thickness(pages.Left, Math.Max(0, pages.Top - 34), pages.Right, pages.Bottom);
        window.AddHandler(InputElement.KeyDownEvent, (_, e) =>
        {
            if (e.Key == Key.Q && e.KeyModifiers == KeyModifiers.Control)
            {
                e.Handled = true;
                App.ExitApplication();
            }
        }, RoutingStrategies.Tunnel);
    }

    // ---------------------------------------------------------------- updates

    public static partial string UpdatePackageName => "NOX-Linux-x64.tar.gz";

    public static partial string UpdateInstallerName => "install-nox-linux.sh";

    public static partial string UpdateUserAgent => "NOX-Client-Linux";

    /// <summary>
    /// The folder installed by install-nox-linux.sh, when NOX runs from it and may write there. The AppImage and the
    /// .deb package are not replaced by NOX: for them the update prompt opens the release page.
    /// </summary>
    public static partial string? CurrentInstallation()
    {
        if (!OperatingSystem.IsLinux() || Environment.GetEnvironmentVariable("APPIMAGE") is { Length: > 0 }) return null;
        string folder = AppContext.BaseDirectory.TrimEnd('/');
        if (!File.Exists(Path.Combine(folder, InstallMarker))) return null;
        try
        {
            var info = new DirectoryInfo(folder);
            if ((info.UnixFileMode & UnixFileMode.UserWrite) == 0) return null;
            return info.FullName;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            return null;
        }
    }

    /// <summary>install-nox-linux.sh waits for this process to end, replaces the folder and starts the new version.</summary>
    public static partial ProcessStartInfo CreateInstallerStart(string installer, string package, string sha256, string installation)
    {
        string state = Environment.GetEnvironmentVariable("XDG_STATE_HOME") is { Length: > 0 } xdgState
            ? xdgState
            : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), ".local", "state");
        string logFolder = Path.Combine(state, "nox");
        Directory.CreateDirectory(logFolder);
        var start = new ProcessStartInfo("/bin/bash") { UseShellExecute = false };
        start.ArgumentList.Add(installer);
        start.Environment["NOX_TAR_FILE"] = package;
        start.Environment["NOX_TAR_SHA256"] = sha256;
        start.Environment["NOX_INSTALL_DIR"] = installation;
        start.Environment["NOX_WAIT_PID"] = Environment.ProcessId.ToString();
        start.Environment["NOX_GUI"] = "1";
        start.Environment["NOX_LOG"] = Path.Combine(logFolder, "update.log");
        return start;
    }

    // ---------------------------------------------------------------- helpers

    /// <summary>The icon next to the executable (packages put it there), otherwise the icon theme name.</summary>
    private static string NotificationIcon()
    {
        string file = Path.Combine(AppContext.BaseDirectory, Program.AppId + ".png");
        return File.Exists(file) ? file : Program.AppId;
    }

    private static async Task RevealAsync(string path)
    {
        if (await FreedesktopBus.ShowItemInFileManagerAsync(path).ConfigureAwait(false)) return;
        // No FileManager1 service: open the folder that contains the file.
        XdgOpen(Directory.Exists(path) ? path : Path.GetDirectoryName(path) ?? path);
    }

    /// <summary>Default application for a file or a link, with the path passed as an argument (no shell).</summary>
    private static void XdgOpen(string target)
    {
        try
        {
            var start = new ProcessStartInfo("xdg-open") { UseShellExecute = false };
            start.ArgumentList.Add(target);
            Process.Start(start)?.Dispose();
        }
        catch (Exception ex) when (ex is Win32Exception or InvalidOperationException) { }
    }

    /// <summary>Desktop services are best effort: a missing service never interrupts the chat.</summary>
    private static async void Forget(Task task)
    {
        try { await task.ConfigureAwait(false); }
        catch (Exception) { }
    }
}
