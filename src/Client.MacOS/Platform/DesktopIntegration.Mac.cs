using System.ComponentModel;
using System.Diagnostics;
using Client.Core.Services;
using Client.MacOS.Services;

namespace Client.MacOS.Platform;

/// <summary>
/// macOS implementation of <see cref="DesktopIntegration"/>. The project also runs on Windows, which is how it is
/// developed from a PC: there the Keychain, notifications and the Dock badge are simply not available.
/// </summary>
internal static partial class DesktopIntegration
{
    public static partial ISavedPasswordStore CreatePasswordStore() => new KeychainPasswordStore();

    public static partial void ShowNotification(string title, string text, bool sound, string conversation) =>
        MacNotifications.Show(title, text, sound);

    public static partial void SetUnreadBadge(int unread) => MacNotifications.SetDockBadge(unread);

    public static partial void OpenFile(string path)
    {
        try
        {
            if (OperatingSystem.IsMacOS())
            {
                var start = new ProcessStartInfo("/usr/bin/open") { UseShellExecute = false };
                start.ArgumentList.Add(path);
                Process.Start(start)?.Dispose();
            }
            else
            {
                Process.Start(new ProcessStartInfo(path) { UseShellExecute = true })?.Dispose();
            }
        }
        catch (Exception) { }
    }

    /// <summary>Finder with the file selected (<c>open -R</c>).</summary>
    public static partial void RevealInFileManager(string path)
    {
        try
        {
            if (OperatingSystem.IsMacOS())
            {
                var start = new ProcessStartInfo("/usr/bin/open") { UseShellExecute = false };
                start.ArgumentList.Add("-R");
                start.ArgumentList.Add(path);
                Process.Start(start)?.Dispose();
            }
            else if (OperatingSystem.IsWindows())
            {
                Process.Start("explorer.exe", $"/select,\"{path}\"")?.Dispose();
            }
        }
        catch (Exception) { }
    }

    public static partial void OpenUrl(string url)
    {
        try { Process.Start(new ProcessStartInfo("open") { ArgumentList = { url }, UseShellExecute = false })?.Dispose(); }
        catch (Exception ex) when (ex is Win32Exception or InvalidOperationException) { }
    }

    public static partial IEnumerable<(string Key, string Source)> TextAliases() => [];

    public static partial void ConfigureMainWindow(MainWindow window) { }

    // ---------------------------------------------------------------- updates

    public static partial string UpdatePackageName => "NOX-macOS-arm64.zip";

    public static partial string UpdateInstallerName => "install-nox.sh";

    public static partial string UpdateUserAgent => "NOX-Client-macOS";

    /// <summary>Path of the running NOX.app, or null when NOX does not run from a bundle that can be replaced.</summary>
    public static partial string? CurrentInstallation()
    {
        if (!OperatingSystem.IsMacOS()) return null;
        // AppContext.BaseDirectory is ".../NOX.app/Contents/MacOS/".
        var macOS = new DirectoryInfo(AppContext.BaseDirectory.TrimEnd('/'));
        DirectoryInfo? bundle = macOS.Parent?.Parent;
        if (macOS.Name != "MacOS" || macOS.Parent?.Name != "Contents" || bundle is null || bundle.Name != "NOX.app") return null;
        // A translocated copy (app opened from a quarantined download) lives in a read-only random folder.
        if (bundle.FullName.Contains("/AppTranslocation/", StringComparison.Ordinal)) return null;
        return bundle.FullName;
    }

    /// <summary>install-nox.sh waits for this process to end, replaces NOX.app and opens the new version.</summary>
    public static partial ProcessStartInfo CreateInstallerStart(string installer, string package, string sha256, string installation)
    {
        string logFolder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Library", "Logs", "NOX");
        Directory.CreateDirectory(logFolder);
        var start = new ProcessStartInfo("/bin/bash") { UseShellExecute = false };
        start.ArgumentList.Add(installer);
        start.Environment["NOX_ZIP_FILE"] = package;
        start.Environment["NOX_ZIP_SHA256"] = sha256;
        start.Environment["NOX_INSTALL_DIR"] = Path.GetDirectoryName(installation)!;
        start.Environment["NOX_WAIT_PID"] = Environment.ProcessId.ToString();
        start.Environment["NOX_GUI"] = "1";
        start.Environment["NOX_LOG"] = Path.Combine(logFolder, "update.log");
        return start;
    }
}
