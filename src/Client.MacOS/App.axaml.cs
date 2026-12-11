using Avalonia;
using Avalonia.Controls;
using Avalonia.Controls.ApplicationLifetimes;
using Avalonia.Markup.Xaml;
using Avalonia.Media.Imaging;
using Avalonia.Platform;
using Client.Core;
using Client.Core.Models;
using Client.Core.Services;
using Client.MacOS.Platform;

namespace Client.MacOS;

/// <summary>
/// NOX keeps running when its window is closed (Dock and menu bar icon) so chat notifications keep arriving.
/// It quits only with "Quit NOX" (application menu, Cmd+Q, or the menu bar icon). macOS already guarantees a single
/// instance for an .app started from Finder.
/// </summary>
public partial class App : Application
{
    private static TrayIcon? _tray;

    /// <summary>True once the user asked NOX to really quit.</summary>
    internal static bool IsExiting { get; private set; }

    public override void Initialize()
    {
        AvaloniaXamlLoader.Load(this);
        Texts.LanguageChanged += PublishTexts;
        ClientAppSettings settings = new ClientAppSettingsService().Load();
        Texts.Apply(settings.Language);
        AppTheme.Apply(settings.Theme);
        PublishTexts();
    }

    /// <summary>
    /// Exposes every localized string as an application resource ("NoxText.Key"),
    /// so XAML can use {DynamicResource NoxText.Key} and follow language changes.
    /// </summary>
    private void PublishTexts()
    {
        foreach (var (key, value) in Texts.Entries())
            Resources["NoxText." + key] = value;
        foreach (var (key, source) in DesktopIntegration.TextAliases())
            Resources["NoxText." + key] = Texts.T(source);
        if (_tray?.Menu is NativeMenu menu && menu.Items.Count >= 3)
        {
            ((NativeMenuItem)menu.Items[0]).Header = Texts.T("OpenNox");
            ((NativeMenuItem)menu.Items[2]).Header = Texts.T("ExitNox");
        }
    }

    public override void OnFrameworkInitializationCompleted()
    {
        if (ApplicationLifetime is IClassicDesktopStyleApplicationLifetime desktop)
        {
            desktop.ShutdownMode = ShutdownMode.OnExplicitShutdown;
            desktop.MainWindow = new MainWindow();
            desktop.ShutdownRequested += (_, _) => IsExiting = true; // Cmd+Q, logout of the Mac
            CreateTrayIcon();
            CreateApplicationMenu();
        }

        // Click on the Dock icon while the window is hidden: show it again.
        if (TryGetFeature(typeof(IActivatableLifetime)) is IActivatableLifetime activatable)
            activatable.Activated += (_, e) =>
            {
                if (e.Kind is ActivationKind.Reopen or ActivationKind.Background)
                    ShowMainWindow();
            };

        base.OnFrameworkInitializationCompleted();
    }

    private static MainWindow? Main =>
        (Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime)?.MainWindow as MainWindow;

    private static void ShowMainWindow() => Main?.ShowFromBackground();

    /// <summary>Icon in the menu bar with "Open NOX" and "Quit NOX".</summary>
    private void CreateTrayIcon()
    {
        try
        {
            var open = new NativeMenuItem(Texts.T("OpenNox"));
            open.Click += (_, _) => ShowMainWindow();
            var quit = new NativeMenuItem(Texts.T("ExitNox"));
            quit.Click += (_, _) => ExitApplication();
            _tray = new TrayIcon
            {
                Icon = new WindowIcon(new Bitmap(AssetLoader.Open(new Uri("avares://NOX/Assets/NoxAppIcon.png")))),
                ToolTipText = "NOX",
                Menu = new NativeMenu { Items = { open, new NativeMenuItemSeparator(), quit } },
                IsVisible = true
            };
            _tray.Clicked += (_, _) => ShowMainWindow();
            TrayIcon.SetIcons(this, [_tray]);
        }
        catch (Exception)
        {
            _tray = null; // No menu bar icon: the Dock icon still works.
        }
    }

    /// <summary>Application menu of macOS: "Quit NOX" (Cmd+Q) quits for real.</summary>
    private void CreateApplicationMenu()
    {
        var quit = new NativeMenuItem(Texts.T("ExitNox")) { Gesture = new Avalonia.Input.KeyGesture(Avalonia.Input.Key.Q, Avalonia.Input.KeyModifiers.Meta) };
        quit.Click += (_, _) => ExitApplication();
        NativeMenu.SetMenu(this, new NativeMenu { Items = { quit } });
    }

    internal static void UpdateTrayTooltip(string text)
    {
        if (_tray is not null) _tray.ToolTipText = text;
    }

    internal static void ExitApplication()
    {
        IsExiting = true;
        if (Current?.ApplicationLifetime is IClassicDesktopStyleApplicationLifetime desktop)
            desktop.Shutdown();
    }
}
