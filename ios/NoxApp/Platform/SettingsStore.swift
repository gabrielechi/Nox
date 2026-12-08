import Foundation
import NoxCore
import Observation

/// Preferences of this device in UserDefaults (never synchronized: the vault on the server holds only keys and
/// contacts). Theme and language share their keys with the `@AppStorage` of the app, so a change shows at once.
@MainActor @Observable
final class SettingsStore {
    private let defaults: UserDefaults
    private(set) var values: AppSettings
    private(set) var serverUrl: String?
    private(set) var username: String?

    private enum Key {
        static let server = "serverUrl"
        static let username = "username"
        static let theme = DeviceSettings.themeKey
        static let language = DeviceSettings.languageKey
        static let notifications = "notifications"
        static let preview = "notificationPreview"
        static let appLock = "appLock"
        static let permissionAsked = "notificationPermissionAsked"
    }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        serverUrl = defaults.string(forKey: Key.server)
        username = defaults.string(forKey: Key.username)
        values = AppSettings(
            theme: defaults.string(forKey: Key.theme).flatMap(ThemeMode.init(rawValue:)) ?? .system,
            language: defaults.string(forKey: Key.language) ?? Self.systemLanguage,
            notifications: defaults.object(forKey: Key.notifications) as? Bool ?? true,
            notificationPreview: defaults.object(forKey: Key.preview) as? Bool ?? true,
            appLock: defaults.bool(forKey: Key.appLock))
    }

    /// Italian on an Italian device, English everywhere else (as the desktop clients).
    static var systemLanguage: String {
        Locale.preferredLanguages.first?.lowercased().hasPrefix("it") == true ? Texts.italian : Texts.english
    }

    var notificationPermissionAsked: Bool {
        get { defaults.bool(forKey: Key.permissionAsked) }
        set { defaults.set(newValue, forKey: Key.permissionAsked) }
    }

    func update(_ new: AppSettings) {
        guard new != values else { return }
        values = new
        defaults.set(new.theme.rawValue, forKey: Key.theme)
        defaults.set(new.language, forKey: Key.language)
        defaults.set(new.notifications, forKey: Key.notifications)
        defaults.set(new.notificationPreview, forKey: Key.preview)
        defaults.set(new.appLock, forKey: Key.appLock)
        Texts.apply(new.language)
    }

    func rememberAccount(serverUrl: String, username: String) {
        self.serverUrl = serverUrl
        self.username = username
        defaults.set(serverUrl, forKey: Key.server)
        defaults.set(username, forKey: Key.username)
    }
}
