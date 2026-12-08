import NoxCore
import SwiftUI

/// Settings of this device, as Android keeps them: never sent to the server.
struct AppSettings: Equatable {
    var theme = ThemeMode.system
    var language = Texts.italian
    var notifications = true
    var notificationPreview = true
    var appLock = false
}

struct SettingsUiState: Equatable {
    var username: String
    var server: String
    var fingerprint: String
    var settings = AppSettings()
    var version: String
    var archiveStats: String?
    /// False when the device has no passcode or biometrics: the lock cannot be turned on.
    var canLock = true
    var biometryIcon = NoxIcon.scanFace
    var hasSavedPassword = false
    var notificationsAllowed = true
}

struct SettingsActions {
    var update: @MainActor (AppSettings) -> Void = { _ in }
    var copyFingerprint: @MainActor () -> Void = {}
    var allowNotifications: @MainActor () -> Void = {}
    var forgetPassword: @MainActor () -> Void = {}
    var exportArchive: @MainActor () -> Void = {}
    var importArchive: @MainActor () -> Void = {}
    var licenses: @MainActor () -> Void = {}
    var logout: @MainActor () -> Void = {}
}

/// The "Impostazioni" tab: profile and own fingerprint, appearance, notifications, security, archive, about.
struct SettingsScreen: View {
    let state: SettingsUiState
    var actions = SettingsActions()
    @State private var confirmLogout = false
    @Environment(\.noxPalette) private var palette

    private var settings: AppSettings { state.settings }

    private func update(_ change: (inout AppSettings) -> Void) {
        var copy = settings
        change(&copy)
        actions.update(copy)
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                LargeHeader(title: tr("Settings")) { EmptyView() } actions: { EmptyView() }
                VStack(spacing: 22) {
                    ProfileCard(state: state, copy: { actions.copyFingerprint() })
                    appearance
                    notifications
                    security
                    archive
                    about
                }
                .padding(.horizontal, 16)
            }
            .padding(.bottom, 32)
        }
        .background(AuroraBackground(strength: 0.55))
        .confirmationDialog(tr("Logout"), isPresented: $confirmLogout, titleVisibility: .visible) {
            Button(tr("Logout"), role: .destructive) { actions.logout() }
        } message: {
            Text(tr("LogOutOfThisSession"))
        }
    }

    private var appearance: some View {
        SettingsGroup(title: tr("Appearance")) {
            VStack(alignment: .leading, spacing: 12) {
                Text(tr("AppearanceExplanation")).noxText(.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                Segmented(options: [
                    Segment(value: ThemeMode.night, label: tr("ThemeDark"), icon: .moon),
                    Segment(value: .paper, label: tr("ThemeLight"), icon: .sun),
                    Segment(value: .system, label: tr("AndroidThemeSystem"), icon: .sunMoon),
                ], selected: settings.theme) { mode in update { $0.theme = mode } }
            }
            .padding(.horizontal, 12).padding(.vertical, 10)
            SettingsDivider()
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 8) {
                    NoxIcon.languages.view(18).foregroundStyle(palette.tertiary)
                    Text(tr("Language")).noxText(.titleSmall).foregroundStyle(palette.onSurface)
                }
                Segmented(options: [
                    Segment(value: Texts.italian, label: tr("AndroidLanguageItalian")),
                    Segment(value: Texts.english, label: tr("AndroidLanguageEnglish")),
                ], selected: settings.language) { language in update { $0.language = language } }
            }
            .padding(.horizontal, 12).padding(.vertical, 10)
        }
    }

    private var notifications: some View {
        SettingsGroup(title: tr("Notifications")) {
            if !state.notificationsAllowed && settings.notifications {
                StatusBanner(text: tr("AndroidNotificationPermission"), tone: .warning, icon: .bell) { accent in
                    TextAction(title: tr("AndroidAllow"), color: accent) { actions.allowNotifications() }
                }
                .padding(6)
            }
            SettingsSwitchRow(icon: .bell, title: tr("ShowNotifications"), isOn: settings.notifications) { value in
                update { $0.notifications = value }
            }
            SettingsDivider()
            SettingsSwitchRow(icon: .eye, title: tr("ShowMessagePreview"), isOn: settings.notificationPreview,
                              enabled: settings.notifications, tint: palette.secondary) { value in
                update { $0.notificationPreview = value }
            }
        }
    }

    private var security: some View {
        SettingsGroup(title: tr("AndroidSecurity")) {
            SettingsSwitchRow(icon: state.biometryIcon, title: tr("AndroidAppLock"), isOn: settings.appLock && state.canLock,
                              subtitle: tr("AndroidAppLockExplanation"), enabled: state.canLock) { value in
                update { $0.appLock = value }
            }
            if state.hasSavedPassword {
                SettingsDivider()
                SettingsRow(icon: .key, title: tr("SavedPasswordTitle"), subtitle: tr("IosSavedPasswordBiometric"),
                            tint: palette.secondary) {
                    TextAction(title: tr("ForgetPassword"), color: palette.error) { actions.forgetPassword() }
                }
            }
        }
    }

    private var archive: some View {
        SettingsGroup(title: tr("ChatArchive")) {
            Text(tr("ChatArchiveExplanation") + (state.archiveStats.map { "\n" + $0 } ?? ""))
                .noxText(.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 12).padding(.vertical, 10)
            SettingsDivider()
            SettingsRow(icon: .upload, title: tr("AndroidExportArchive"), action: { actions.exportArchive() })
            SettingsDivider()
            SettingsRow(icon: .folderDown, title: tr("AndroidImportArchive"), tint: palette.secondary, action: { actions.importArchive() })
        }
    }

    private var about: some View {
        SettingsGroup(title: tr("AndroidAbout")) {
            SettingsRow(icon: .info, title: "NOX", subtitle: tr("AndroidVersion", state.version)) {
                Chip(text: tr("AndroidPostQuantumBadge"), icon: .atom)
            }
            SettingsDivider()
            SettingsRow(icon: .fileText, title: tr("AndroidLicenses"), tint: palette.secondary, action: { actions.licenses() })
            SettingsDivider()
            SettingsRow(icon: .logOut, title: tr("Logout"), tint: palette.error, titleColor: palette.error,
                        chevron: false, action: { confirmLogout = true })
        }
    }
}

private struct ProfileCard: View {
    let state: SettingsUiState
    let copy: () -> Void
    @Environment(\.noxPalette) private var palette

    var body: some View {
        NoxCard(elevated: true) {
            HStack(spacing: 14) {
                Avatar(username: state.username, size: 60, fingerprint: state.fingerprint, verified: true)
                VStack(alignment: .leading, spacing: 4) {
                    Text(state.username).noxText(.titleLarge).foregroundStyle(palette.onSurface).lineLimit(1)
                    HStack(spacing: 5) {
                        NoxIcon.server.view(13)
                        Text(state.server).noxText(.bodySmall).lineLimit(1)
                    }
                    .foregroundStyle(palette.onSurfaceVariant)
                }
            }
            .padding(.bottom, 18)
            HStack {
                Text(tr("AndroidYourFingerprint")).noxText(.labelMedium).foregroundStyle(palette.onSurfaceVariant)
                    .frame(maxWidth: .infinity, alignment: .leading)
                TextAction(title: tr("Copy"), icon: .copy, action: copy)
            }
            FingerprintBlock(fingerprint: state.fingerprint).padding(.bottom, 10)
            Text(tr("AndroidMyFingerprintExplanation")).noxText(.bodySmall).foregroundStyle(palette.onSurfaceVariant)
        }
    }
}

struct Segment<Value: Hashable>: Identifiable {
    var value: Value
    var label: String
    var icon: NoxIcon?
    var id: Value { value }
}

/// A pill with two or three choices; the chosen one fills with the accent color and slides between them.
struct Segmented<Value: Hashable>: View {
    let options: [Segment<Value>]
    let selected: Value
    let select: (Value) -> Void
    @Namespace private var namespace
    @Environment(\.noxPalette) private var palette

    var body: some View {
        HStack(spacing: 4) {
            ForEach(options) { option in
                let active = option.value == selected
                Button { select(option.value) } label: {
                    HStack(spacing: 6) {
                        if let icon = option.icon { icon.view(16) }
                        Text(option.label).noxText(.labelLarge).lineLimit(1)
                    }
                    .foregroundStyle(active ? palette.onPrimary : palette.onSurfaceVariant)
                    .frame(maxWidth: .infinity).padding(.vertical, 10)
                    .background {
                        if active {
                            Capsule().fill(palette.primary).matchedGeometryEffect(id: "segment", in: namespace)
                        }
                    }
                    .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(active ? [.isSelected] : [])
            }
        }
        .padding(4)
        .background(Capsule().fill(palette.surfaceContainerHigh.opacity(0.8)))
        .overlay(Capsule().strokeBorder(palette.outline.opacity(0.5)))
        .animation(NoxMotion.bouncy, value: selected)
        .sensoryFeedback(.selection, trigger: selected)
    }
}

/// A titled group of settings rows in one rounded card.
struct SettingsGroup<Content: View>: View {
    let title: String?
    @ViewBuilder var content: () -> Content
    @Environment(\.noxPalette) private var palette

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let title {
                Text(title.uppercased(with: Texts.locale)).noxText(.labelSmall).foregroundStyle(palette.onSurfaceVariant)
                    .padding(.leading, 20)
                    .accessibilityAddTraits(.isHeader)
            }
            NoxCard(radius: 24, padding: 6, content: content)
        }
    }
}

struct SettingsDivider: View {
    @Environment(\.noxPalette) private var palette
    var body: some View {
        Rectangle().fill(palette.outlineVariant).frame(height: 1).padding(.leading, 64).padding(.trailing, 12)
    }
}

/// One row: tinted icon, title, optional subtitle and a trailing element (switch, value, chevron).
struct SettingsRow<Trailing: View>: View {
    let icon: NoxIcon
    let title: String
    var subtitle: String?
    var tint: Color?
    var titleColor: Color?
    var chevron = true
    var action: (() -> Void)?
    @ViewBuilder var trailing: () -> Trailing
    @Environment(\.noxPalette) private var palette

    var body: some View {
        if let action {
            Button(action: action) { content(showChevron: chevron && Trailing.self == EmptyView.self) }
                .buttonStyle(RowPressStyle())
        } else {
            content(showChevron: false)
        }
    }

    private func content(showChevron: Bool) -> some View {
        let tint = tint ?? palette.primary
        return HStack(spacing: 14) {
            RoundedRectangle(cornerRadius: 12, style: .continuous).fill(tint.opacity(0.14))
                .frame(width: 38, height: 38)
                .overlay { icon.view(20).foregroundStyle(tint) }
            VStack(alignment: .leading, spacing: 2) {
                Text(title).noxText(.titleSmall).foregroundStyle(titleColor ?? palette.onSurface)
                if let subtitle { Text(subtitle).noxText(.bodySmall).foregroundStyle(palette.onSurfaceVariant) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            trailing()
            if showChevron { NoxIcon.chevronRight.view(20).foregroundStyle(palette.onSurfaceFaint) }
        }
        .frame(minHeight: 60)
        .padding(.horizontal, 12).padding(.vertical, 10)
        .contentShape(Rectangle())
    }
}

extension SettingsRow where Trailing == EmptyView {
    init(icon: NoxIcon, title: String, subtitle: String? = nil, tint: Color? = nil, titleColor: Color? = nil,
         chevron: Bool = true, action: (() -> Void)? = nil) {
        self.init(icon: icon, title: title, subtitle: subtitle, tint: tint, titleColor: titleColor, chevron: chevron,
                  action: action) { EmptyView() }
    }
}

struct SettingsSwitchRow: View {
    let icon: NoxIcon
    let title: String
    let isOn: Bool
    var subtitle: String?
    var enabled = true
    var tint: Color?
    let change: @MainActor (Bool) -> Void
    @Environment(\.noxPalette) private var palette

    var body: some View {
        SettingsRow(icon: icon, title: title, subtitle: subtitle, tint: tint) {
            Toggle("", isOn: Binding(get: { isOn }, set: { change($0) }))
                .labelsHidden()
                .tint(palette.primary)
                .disabled(!enabled)
        }
        .opacity(enabled ? 1 : 0.55)
    }
}
