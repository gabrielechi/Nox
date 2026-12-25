using System.Windows;
using System.Windows.Media;

namespace Client.Windows.Themes
{
    /// <summary>
    /// Dark and light palettes of NOX. The brushes are replaced at application level and the XAML refers to them with
    /// DynamicResource, so switching theme repaints the open windows at once. Both palettes keep the same mint accent;
    /// the light one sits on a warm off-white, like recycled paper.
    /// </summary>
    internal static class AppTheme
    {
        public const string Dark = "dark";
        public const string Light = "light";

        /// <summary>Theme in use: <see cref="Dark"/> or <see cref="Light"/>.</summary>
        public static string Current { get; private set; } = Dark;

        public static bool IsLight => Current == Light;

        public static event Action? Changed;

        private static readonly (string Key, string DarkColor, string LightColor)[] Palette =
        [
            ("NoxWindowBrush", "#0E1116", "#F2EDE3"),
            ("NoxSidebarBrush", "#12171D", "#EAE3D7"),
            // Edge of the pages, carved out of the block of the sidebar and the title bar, and the shadow it casts on them.
            ("NoxCarvedEdgeBrush", "#4F5D70", "#A3957D"),
            ("NoxCarvedShadowBrush", "#99000000", "#4D2B261F"),
            // Window button under the pointer.
            ("NoxTitleBarHoverBrush", "#252E3A", "#D8CEBD"),
            ("NoxCardBrush", "#151A21", "#F8F5EE"),
            ("NoxCardHoverBrush", "#1A2028", "#EFE9DE"),
            ("NoxRaisedBrush", "#1E2630", "#E7E0D3"),
            ("NoxRaisedHoverBrush", "#252E3A", "#DDD5C6"),
            ("NoxBorderBrush", "#2A323D", "#D8CFBF"),
            ("NoxBorderStrongBrush", "#3A4553", "#BEB29F"),
            ("NoxTextBrush", "#E8ECF2", "#2B261F"),
            ("NoxTextMutedBrush", "#9AA4B2", "#6B6255"),
            ("NoxTextDisabledBrush", "#5C6673", "#A39A8C"),
            ("NoxAccentBrush", "#4ADE9A", "#4ADE9A"),
            ("NoxAccentInkBrush", "#4ADE9A", "#1F9A63"),
            ("NoxAccentForegroundBrush", "#07130D", "#07130D"),
            ("NoxAccentSubtleBrush", "#17211F", "#E0EEE2"),
            ("NoxAccentMutedBrush", "#26453A", "#C8E6D3"),
            ("NoxWarningBrush", "#F5B94A", "#C98A1A"),
            ("NoxDangerBrush", "#C42B1C", "#C42B1C"),
            ("NoxErrorTextBrush", "#F87171", "#C0392B"),
            ("NoxDangerSubtleBrush", "#2A1715", "#F6DFD8"),
            ("NoxWarningSubtleBrush", "#1F1B12", "#F6EBD3"),
            ("NoxBannerBrush", "#1F2A1F", "#E7EFE0"),
            ("NoxOverlayBrush", "#CC0E1116", "#CCF2EDE3"),
            ("NoxHoverOverlayBrush", "#FFFFFFFF", "#FF000000"),
            ("NoxBubbleOutTimeBrush", "#B5D8C6", "#4F7A63"),
            // Quoted message inside a bubble: a veil over the colour of the bubble.
            ("NoxQuoteBrush", "#16FFFFFF", "#12000000"),
            ("NoxQuoteHoverBrush", "#28FFFFFF", "#20000000"),
            ("NoxInputBackgroundBrush", "#111827", "#FBF9F4"),
            // Retro cards as on noxft.it: ink frame and the outline of their stepped mint extrusion.
            ("NoxRetroBorderBrush", "#E8EBED", "#141414"),
            ("NoxRetroLineBrush", "#000000", "#141414"),
            // Older keys, still used by XAML and by the dialogs built in code.
            ("AppBackgroundBrush", "#0E1116", "#F2EDE3"),
            ("SidebarBackgroundBrush", "#12171D", "#EAE3D7"),
            ("PanelBackgroundBrush", "#151A21", "#F8F5EE"),
            ("BorderBrush", "#2A323D", "#D8CFBF"),
            ("PrimaryBrush", "#4ADE9A", "#4ADE9A"),
            ("AccentBrush", "#4ADE9A", "#4ADE9A"),
            ("TextPrimaryBrush", "#E8ECF2", "#2B261F"),
            ("TextMutedBrush", "#9AA4B2", "#6B6255"),
        ];

        public static string Normalize(string? theme) => theme == Light ? Light : Dark;

        /// <summary>Puts the palette of <paramref name="theme"/> in the application resources.</summary>
        public static void Apply(string? theme)
        {
            Current = Normalize(theme);
            ResourceDictionary resources = Application.Current.Resources;
            foreach (var (key, dark, light) in Palette)
                resources[key] = Freeze(new SolidColorBrush(Parse(IsLight ? light : dark)));

            var selection = new SolidColorBrush(Parse("#4ADE9A")) { Opacity = .35 };
            resources["NoxSelectionBrush"] = Freeze(selection);

            // Background of the sign-in screen: a hint of mint in the top-left corner fading into the window colour.
            var backdrop = new LinearGradientBrush { StartPoint = new Point(0, 0), EndPoint = new Point(1, 1) };
            backdrop.GradientStops.Add(new GradientStop(Parse(IsLight ? "#E3EEE2" : "#14211C"), 0));
            backdrop.GradientStops.Add(new GradientStop(Parse(IsLight ? "#F2EDE3" : "#0E1116"), .7));
            resources["NoxAuthBackdropBrush"] = Freeze(backdrop);

            Changed?.Invoke();
        }

        /// <summary>Caption and text colours for the native title bar of dialogs.</summary>
        public static (Color Caption, Color Text) TitleBarColors =>
            IsLight ? (Parse("#EAE3D7"), Parse("#2B261F")) : (Parse("#0F172A"), Parse("#F3F6FB"));

        private static Color Parse(string value) => (Color)ColorConverter.ConvertFromString(value);

        private static T Freeze<T>(T freezable) where T : Freezable
        {
            freezable.Freeze();
            return freezable;
        }
    }
}
