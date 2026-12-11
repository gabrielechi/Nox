using Avalonia;
using Client.Linux.Platform;
using Client.MacOS;
using Client.MacOS.Platform;

namespace Client.Linux;

internal static class Program
{
    /// <summary>Desktop file id, icon name and window class: the desktop matches the window to its launcher.</summary>
    internal const string AppId = "com.gabrielechi.nox";

    [STAThread]
    public static int Main(string[] args)
    {
        // One NOX per user: a second start brings the running window to the front and exits.
        using SingleInstance? instance = SingleInstance.Acquire();
        if (instance is null) return 0;

        instance.ShowRequested += () => Avalonia.Threading.Dispatcher.UIThread.Post(DesktopIntegration.ShowMainWindow);
        return BuildAvaloniaApp().StartWithClassicDesktopLifetime(args);
    }

    public static AppBuilder BuildAvaloniaApp() =>
        AppBuilder.Configure<App>()
            .UsePlatformDetect()
            .WithInterFont()
            .With(new X11PlatformOptions { WmClass = AppId })
            .LogToTrace();
}
