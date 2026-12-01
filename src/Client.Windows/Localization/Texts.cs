using System.Windows;

namespace Client.Windows;

/// <summary>
/// Localized strings of the Windows client. The catalog (Strings.resx / Strings.en.resx) lives in
/// Client.Core and is shared with the services there and with the macOS client: changing language
/// here changes it for Client.Core too, and refreshes the "NoxText.*" resources used by DynamicResource.
/// </summary>
internal static class Texts
{
    public static string Language => Client.Core.Texts.Language;

    public static void Apply(string? language)
    {
        Client.Core.Texts.Apply(language);
        var resources = Application.Current.Resources;
        foreach (KeyValuePair<string, string> item in Client.Core.Texts.Entries())
            resources["NoxText." + item.Key] = item.Value;
    }

    public static string T(string key, params object[] args) => Client.Core.Texts.T(key, args);

    public static string Refresh(string value) => Client.Core.Texts.Refresh(value);

    public static string ErrorOr(string message, string fallbackKey) => Client.Core.Texts.ErrorOr(message, fallbackKey);
}
