import NoxCore
import SwiftUI

@main
struct NoxApp: App {
    @AppStorage(DeviceSettings.themeKey) private var theme = ThemeMode.system
    @AppStorage(DeviceSettings.languageKey) private var language = Texts.italian

    init() {
        Texts.apply(UserDefaults.standard.string(forKey: DeviceSettings.languageKey) ?? Texts.italian)
    }

    var body: some Scene {
        WindowGroup {
            ThemedRoot(theme: theme) {
                RootView()
            }
            .onChange(of: language, initial: true) { _, value in Texts.apply(value) }
        }
    }
}

/// Settings of this device (never on the server): theme, language and, later, notifications and lock.
enum DeviceSettings {
    static let themeKey = "theme"
    static let languageKey = "language"
}

/// Applies the NOX palette of the chosen theme and forces the matching scheme on system views.
struct ThemedRoot<Content: View>: View {
    let theme: ThemeMode
    @ViewBuilder var content: () -> Content
    @Environment(\.colorScheme) private var systemScheme

    var body: some View {
        let palette = theme.palette(for: systemScheme)
        content()
            .environment(\.noxPalette, palette)
            .tint(palette.primary)
            .preferredColorScheme(theme.colorScheme)
    }
}

/// Step 0 of the plan: the empty app with theme, fonts and owl. The screens replace it in step 3.
struct RootView: View {
    @Environment(\.noxPalette) private var palette

    var body: some View {
        ZStack {
            AuroraBackground()
            VStack(spacing: 20) {
                Image("Owl")
                    .resizable()
                    .scaledToFit()
                    .frame(width: 160)
                    .accessibilityHidden(true)
                Text("NOX")
                    .noxText(.displayLarge)
                    .foregroundStyle(palette.onSurface)
                HStack(spacing: 8) {
                    Circle().fill(palette.primary).frame(width: 8, height: 8)
                    Text(verbatim: "PQXDH + ML-DSA")
                        .noxText(.labelMedium)
                        .foregroundStyle(palette.onSurfaceVariant)
                }
                Text(verbatim: "3F2A 91C0 77DE 0B14")
                    .noxText(.fingerprint)
                    .foregroundStyle(palette.onSurface)
            }
            .padding(32)
        }
    }
}
