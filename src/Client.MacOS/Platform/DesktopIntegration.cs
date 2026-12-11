using System.Diagnostics;
using Client.Core.Services;

namespace Client.MacOS.Platform;

/// <summary>
/// What the Avalonia client asks of the operating system. The window, the flows and the chat are shared by the
/// macOS and Linux builds; each build compiles one implementation of these members:
/// <c>DesktopIntegration.Mac.cs</c> here (Keychain, User Notifications, Dock, Finder, NOX.app) and
/// <c>src/Client.Linux/Platform/DesktopIntegration.Linux.cs</c> (Secret Service, freedesktop notifications,
/// launcher badge, file manager over D-Bus, the tar.gz install).
/// </summary>
internal static partial class DesktopIntegration
{
    /// <summary>Where the password of the "remember the password" option is kept.</summary>
    public static partial ISavedPasswordStore CreatePasswordStore();

    /// <summary>Notification of new messages; <paramref name="conversation"/> is opened when it is clicked.</summary>
    public static partial void ShowNotification(string title, string text, bool sound, string conversation);

    /// <summary>Number of unread messages on the application icon (0 = no badge).</summary>
    public static partial void SetUnreadBadge(int unread);

    /// <summary>Opens a received file with the default application.</summary>
    public static partial void OpenFile(string path);

    /// <summary>Shows a received file in the file manager, selected when possible.</summary>
    public static partial void RevealInFileManager(string path);

    /// <summary>Opens a web page in the default browser.</summary>
    public static partial void OpenUrl(string url);

    /// <summary>
    /// Localized texts that differ by system: the window uses the key on the left, which is filled in with the text
    /// of the key on the right (for example "Show in Finder" becomes "Show in folder").
    /// </summary>
    public static partial IEnumerable<(string Key, string Source)> TextAliases();

    /// <summary>Last adjustments to the main window once its XAML is loaded (title bar, shortcuts).</summary>
    public static partial void ConfigureMainWindow(MainWindow window);

    // ---------------------------------------------------------------- updates

    /// <summary>Release asset with the application for this system.</summary>
    public static partial string UpdatePackageName { get; }

    /// <summary>Release asset with the script that installs <see cref="UpdatePackageName"/>.</summary>
    public static partial string UpdateInstallerName { get; }

    /// <summary>Product name in the User-Agent of the update check.</summary>
    public static partial string UpdateUserAgent { get; }

    /// <summary>
    /// The installation that an update replaces (NOX.app on macOS, the installed folder on Linux), or null when
    /// NOX does not run from one (for example "dotnet run", or a package managed by the system): the update prompt
    /// then opens the release page instead.
    /// </summary>
    public static partial string? CurrentInstallation();

    /// <summary>The command that runs the downloaded installer over <paramref name="installation"/>.</summary>
    public static partial ProcessStartInfo CreateInstallerStart(string installer, string package, string sha256, string installation);
}
