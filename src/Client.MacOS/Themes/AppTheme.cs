using Avalonia;
using Avalonia.Styling;

namespace Client.MacOS;

/// <summary>
/// Dark or light theme of NOX. The palettes are the theme dictionaries of Themes/NoxResources.axaml: changing the
/// application's theme variant repaints the open windows at once, Fluent controls included.
/// </summary>
internal static class AppTheme
{
    public const string Dark = "dark";
    public const string Light = "light";

    /// <summary>Theme in use: <see cref="Dark"/> or <see cref="Light"/>.</summary>
    public static string Current { get; private set; } = Dark;

    public static bool IsLight => Current == Light;

    public static void Apply(string? theme)
    {
        Current = theme == Light ? Light : Dark;
        if (Application.Current is { } app)
            app.RequestedThemeVariant = IsLight ? ThemeVariant.Light : ThemeVariant.Dark;
    }
}
