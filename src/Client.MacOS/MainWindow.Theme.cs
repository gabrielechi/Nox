using Avalonia.Automation;
using Avalonia.Controls;
using Avalonia.Interactivity;
using Avalonia.Media;
using Client.Core;
using Client.Core.Models;

namespace Client.MacOS;

/// <summary>Dark or light theme: the icon on the sign-in screen and the Appearance card in Settings.</summary>
public partial class MainWindow
{
    private bool _syncingTheme;

    private void InitializeTheme()
    {
        ShowTheme();
        Texts.LanguageChanged += ShowTheme;
    }

    private void ThemeToggle_Click(object? sender, RoutedEventArgs e) =>
        ChangeTheme(AppTheme.IsLight ? AppTheme.Dark : AppTheme.Light);

    private void ThemeOption_IsCheckedChanged(object? sender, RoutedEventArgs e)
    {
        if (_syncingTheme || sender is not RadioButton { IsChecked: true } option) return;
        ChangeTheme(ReferenceEquals(option, ThemeLightOption) ? AppTheme.Light : AppTheme.Dark);
    }

    private void ChangeTheme(string theme)
    {
        if (theme == AppTheme.Current) return;
        AppTheme.Apply(theme);
        ShowTheme();

        ClientAppSettings settings = _appSettingsService.Load();
        settings.Theme = theme;
        // If the settings cannot be written the theme still changes, until NOX is closed.
        try { _appSettingsService.Save(settings); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
    }

    /// <summary>Shows the theme in use on the sign-in icon and on the Appearance card.</summary>
    private void ShowTheme()
    {
        bool light = AppTheme.IsLight;
        _syncingTheme = true;
        ThemeLightOption.IsChecked = light;
        ThemeDarkOption.IsChecked = !light;
        _syncingTheme = false;

        // The icon shows the theme a click switches to.
        ThemeToggleIcon.Data = (Geometry?)this.FindResource(light ? "NoxIconMoon" : "NoxIconSun");
        AppearanceIcon.Data = (Geometry?)this.FindResource(light ? "NoxIconSun" : "NoxIconMoon");
        string label = Texts.T(light ? "SwitchToDarkTheme" : "SwitchToLightTheme");
        ToolTip.SetTip(ThemeToggleButton, label);
        AutomationProperties.SetName(ThemeToggleButton, label);
        ShowHomeBackdrop(light);
        UnlockingRuler.IsLight = light;
    }

    /// <summary>The graph paper behind "Your chats" follows the theme: black ink on light paper, white on dark.</summary>
    private void ShowHomeBackdrop(bool light) => HomeGraphPaper.IsLight = light;
}
