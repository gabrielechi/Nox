import SwiftUI

extension Color {
    /// `0xAARRGGBB`, as the colors of the Android theme are written (alpha first).
    init(argb: UInt32) {
        self.init(.sRGB,
                  red: Double((argb >> 16) & 0xFF) / 255,
                  green: Double((argb >> 8) & 0xFF) / 255,
                  blue: Double(argb & 0xFF) / 255,
                  opacity: Double((argb >> 24) & 0xFF) / 255)
    }
}

/// The NOX palette, the same as Android (`ui/theme/Color.kt`). "Notte" (dark) is the identity of the app: a deep
/// blue-black with a mint accent, indigo and teal glows; "Carta" (light) is a warm paper white with a deeper green.
struct NoxPalette: Sendable {
    let isDark: Bool
    let background: Color
    let surface: Color
    let surfaceContainerLow: Color
    let surfaceContainer: Color
    let surfaceContainerHigh: Color
    let surfaceContainerHighest: Color
    let outline: Color
    let outlineVariant: Color
    let onSurface: Color
    let onSurfaceVariant: Color
    let onSurfaceFaint: Color
    let primary: Color
    let onPrimary: Color
    let primaryContainer: Color
    let onPrimaryContainer: Color
    let secondary: Color
    let onSecondary: Color
    let secondaryContainer: Color
    let onSecondaryContainer: Color
    let tertiary: Color
    let onTertiary: Color
    let tertiaryContainer: Color
    let onTertiaryContainer: Color
    let error: Color
    let onError: Color
    let errorContainer: Color
    let onErrorContainer: Color
    let success: Color
    let outgoingStart: Color
    let outgoingEnd: Color
    let onOutgoing: Color
    let outgoingMeta: Color
    let incoming: Color
    let onIncoming: Color
    let incomingBorder: Color
    let auroraPrimary: Color
    let auroraSecondary: Color
    let auroraTertiary: Color
    let scrim: Color
    /// Password strength meter: weak, fair, good, strong (the colors of Windows and macOS).
    let strength: [Color]

    /// Avatar colors: chosen by `ChatFormat.avatarColor`, the same on every device.
    static let avatarColors: [UInt32] = [0x2F7D62, 0x3D6FB6, 0x8A5CC2, 0xB4693A, 0xA8486A, 0x3C8A99, 0x7A8B33, 0x5967C9]

    static let night = NoxPalette(
        isDark: true,
        background: Color(argb: 0xFF090C11),
        surface: Color(argb: 0xFF10151C),
        surfaceContainerLow: Color(argb: 0xFF0D1218),
        surfaceContainer: Color(argb: 0xFF151B24),
        surfaceContainerHigh: Color(argb: 0xFF1B2230),
        surfaceContainerHighest: Color(argb: 0xFF222B3A),
        outline: Color(argb: 0xFF2A3342),
        outlineVariant: Color(argb: 0xFF1F2733),
        onSurface: Color(argb: 0xFFE8EDF5),
        onSurfaceVariant: Color(argb: 0xFF93A0B4),
        onSurfaceFaint: Color(argb: 0xFF5F6B7E),
        primary: Color(argb: 0xFF4ADE9A),
        onPrimary: Color(argb: 0xFF032015),
        primaryContainer: Color(argb: 0xFF0F3B2A),
        onPrimaryContainer: Color(argb: 0xFF9AF5C8),
        secondary: Color(argb: 0xFF8B9CFF),
        onSecondary: Color(argb: 0xFF0B1240),
        secondaryContainer: Color(argb: 0xFF1E2550),
        onSecondaryContainer: Color(argb: 0xFFC9D0FF),
        tertiary: Color(argb: 0xFFFFC46B),
        onTertiary: Color(argb: 0xFF2B1A00),
        tertiaryContainer: Color(argb: 0xFF3A2A10),
        onTertiaryContainer: Color(argb: 0xFFFFDDA8),
        error: Color(argb: 0xFFFF6B7A),
        onError: Color(argb: 0xFF3B0710),
        errorContainer: Color(argb: 0xFF3D1118),
        onErrorContainer: Color(argb: 0xFFFFC2C8),
        success: Color(argb: 0xFF4ADE9A),
        outgoingStart: Color(argb: 0xFF34D399),
        outgoingEnd: Color(argb: 0xFF14B8A6),
        onOutgoing: Color(argb: 0xFF04130D),
        outgoingMeta: Color(argb: 0xB304130D),
        incoming: Color(argb: 0xFF171E28),
        onIncoming: Color(argb: 0xFFE8EDF5),
        incomingBorder: Color(argb: 0xFF222B38),
        auroraPrimary: Color(argb: 0x2E34D399),
        auroraSecondary: Color(argb: 0x296366F1),
        auroraTertiary: Color(argb: 0x1F14B8A6),
        scrim: Color(argb: 0xB3050709),
        strength: [Color(argb: 0xFFF56E7A), Color(argb: 0xFFF0AD4E), Color(argb: 0xFFD4D15F), Color(argb: 0xFF40D977)])

    static let paper = NoxPalette(
        isDark: false,
        background: Color(argb: 0xFFF4F0E8),
        surface: Color(argb: 0xFFFBF9F4),
        surfaceContainerLow: Color(argb: 0xFFF7F3EC),
        surfaceContainer: Color(argb: 0xFFEFEAE0),
        surfaceContainerHigh: Color(argb: 0xFFE8E2D6),
        surfaceContainerHighest: Color(argb: 0xFFE0D9CB),
        outline: Color(argb: 0xFFD9D2C4),
        outlineVariant: Color(argb: 0xFFE6E0D4),
        onSurface: Color(argb: 0xFF1B2420),
        onSurfaceVariant: Color(argb: 0xFF5E6A63),
        onSurfaceFaint: Color(argb: 0xFF8E978F),
        primary: Color(argb: 0xFF1F9A63),
        onPrimary: Color(argb: 0xFFFFFFFF),
        primaryContainer: Color(argb: 0xFFCDEFDD),
        onPrimaryContainer: Color(argb: 0xFF0B3F27),
        secondary: Color(argb: 0xFF4F5BD5),
        onSecondary: Color(argb: 0xFFFFFFFF),
        secondaryContainer: Color(argb: 0xFFDDE1FF),
        onSecondaryContainer: Color(argb: 0xFF151C63),
        tertiary: Color(argb: 0xFFB7791F),
        onTertiary: Color(argb: 0xFFFFFFFF),
        tertiaryContainer: Color(argb: 0xFFFBE7C6),
        onTertiaryContainer: Color(argb: 0xFF4A2F05),
        error: Color(argb: 0xFFD93A4B),
        onError: Color(argb: 0xFFFFFFFF),
        errorContainer: Color(argb: 0xFFFFDDE0),
        onErrorContainer: Color(argb: 0xFF5C0B15),
        success: Color(argb: 0xFF1F9A63),
        outgoingStart: Color(argb: 0xFF1FA46A),
        outgoingEnd: Color(argb: 0xFF148A74),
        onOutgoing: Color(argb: 0xFFFFFFFF),
        outgoingMeta: Color(argb: 0xCCFFFFFF),
        incoming: Color(argb: 0xFFFFFFFF),
        onIncoming: Color(argb: 0xFF1B2420),
        incomingBorder: Color(argb: 0xFFE6E0D4),
        auroraPrimary: Color(argb: 0x2934D399),
        auroraSecondary: Color(argb: 0x1F6366F1),
        auroraTertiary: Color(argb: 0x24F59E0B),
        scrim: Color(argb: 0x66211A10),
        strength: [Color(argb: 0xFFE04F5F), Color(argb: 0xFFE0962E), Color(argb: 0xFFB5B23A), Color(argb: 0xFF27B865)])
}

/// Theme chosen in the settings.
enum ThemeMode: String, CaseIterable, Sendable {
    case system, night, paper

    func palette(for scheme: ColorScheme) -> NoxPalette {
        switch self {
        case .system: scheme == .dark ? .night : .paper
        case .night: .night
        case .paper: .paper
        }
    }

    /// The color scheme forced on the system views (sheets, menus, keyboard); nil follows the device.
    var colorScheme: ColorScheme? {
        switch self {
        case .system: nil
        case .night: .dark
        case .paper: .light
        }
    }
}

extension EnvironmentValues {
    @Entry var noxPalette: NoxPalette = .night
}
