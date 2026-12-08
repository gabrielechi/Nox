import NoxCore
import SwiftUI

@main
struct NoxApp: App {
    @AppStorage(DeviceSettings.themeKey) private var theme = ThemeMode.system
    @AppStorage(DeviceSettings.languageKey) private var language = SettingsStore.systemLanguage
    @State private var sessions: SessionManager

    init() {
        let settings = SettingsStore()
        Texts.apply(settings.values.language)
        _sessions = State(initialValue: SessionManager(settings: settings))
    }

    var body: some Scene {
        WindowGroup {
            ThemedRoot(theme: theme) {
                RootView(sessions: sessions)
                    // A change of language redraws every screen with the new texts.
                    .id(language)
            }
            .onChange(of: language, initial: true) { _, value in Texts.apply(value) }
        }
        .backgroundTask(.appRefresh(BackgroundRefresh.identifier)) { [sessions] in
            await sessions.refreshInBackground()
            await MainActor.run { if sessions.active != nil { BackgroundRefresh.schedule() } }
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

