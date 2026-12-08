import NoxCore
import SwiftUI

/// Text of the current language (the catalogs of the desktop clients, see `Texts`).
func tr(_ key: String, _ args: Any?...) -> String { Texts.t(key, args) }

extension NoxIcon {
    /// The icon at a size, tinted with the foreground style.
    func view(_ size: CGFloat = 22) -> some View {
        image.resizable().renderingMode(.template).scaledToFit().frame(width: size, height: size)
    }
}

extension Color {
    /// Linear mix of two colors in sRGB, like `lerp` of Compose.
    func mixed(with other: Color, by amount: Double) -> Color {
        let a = UIColor(self).rgba, b = UIColor(other).rgba
        func mix(_ x: CGFloat, _ y: CGFloat) -> Double { Double(x + (y - x) * amount) }
        return Color(.sRGB, red: mix(a.0, b.0), green: mix(a.1, b.1), blue: mix(a.2, b.2), opacity: mix(a.3, b.3))
    }
}

private extension UIColor {
    var rgba: (CGFloat, CGFloat, CGFloat, CGFloat) {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        getRed(&r, green: &g, blue: &b, alpha: &a)
        return (r, g, b, a)
    }
}

/// Color of a person, the same on every NOX client (derived from username and fingerprint).
func avatarColor(_ username: String, fingerprint: String? = nil) -> Color {
    Color(argb: 0xFF00_0000 | ChatFormat.avatarColor(username, fingerprint: fingerprint))
}

/// Initials on a gradient of the person's color; badge with a check when verified, amber triangle when the contact
/// needs attention.
struct Avatar: View {
    let username: String
    var size: CGFloat = 52
    var fingerprint: String?
    var verified = false
    var warning = false
    @Environment(\.noxPalette) private var palette

    var body: some View {
        let base = avatarColor(username, fingerprint: fingerprint)
        ZStack(alignment: .bottomTrailing) {
            Circle()
                .fill(LinearGradient(colors: [base.mixed(with: .white, by: 0.22), base, base.mixed(with: .black, by: 0.18)],
                                     startPoint: .topLeading, endPoint: .bottomTrailing))
                .frame(width: size, height: size)
                .overlay {
                    Text(verbatim: ChatFormat.initials(username))
                        .font(Font(NoxFonts.ctFont(.manrope, size: size * 0.36, weight: 800)))
                        .foregroundStyle(.white)
                        .lineLimit(1)
                }
            if verified || warning {
                let badge = size * 0.34
                Circle()
                    .fill(warning ? palette.tertiary : palette.primary)
                    .frame(width: badge, height: badge)
                    .overlay {
                        (warning ? NoxIcon.alert : NoxIcon.check).view(badge * 0.62)
                            .foregroundStyle(warning ? palette.onTertiary : palette.onPrimary)
                    }
                    .padding(2)
                    .background(Circle().fill(palette.background))
                    .offset(x: 2, y: 2)
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

/// A card of NOX: slightly translucent on the dark theme (the aurora shows through), thin border, large radius.
struct NoxCard<Content: View>: View {
    var radius: CGFloat = 28
    var padding: CGFloat = 22
    var elevated = false
    @ViewBuilder var content: () -> Content
    @Environment(\.noxPalette) private var palette

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        VStack(alignment: .leading, spacing: 0, content: content)
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(shape.fill(palette.isDark ? palette.surface.opacity(elevated ? 0.94 : 0.82) : palette.surface))
            .overlay(shape.strokeBorder(LinearGradient(colors: [palette.outline.opacity(0.9), palette.outlineVariant.opacity(0.4)],
                                                       startPoint: .top, endPoint: .bottom), lineWidth: 1))
    }
}

enum Tone { case info, success, warning, danger }

extension NoxPalette {
    func color(_ tone: Tone) -> Color {
        switch tone {
        case .info: secondary
        case .success: primary
        case .warning: tertiary
        case .danger: error
        }
    }
}

/// A banner in a conversation or a form: colored icon, text and up to two actions.
struct StatusBanner<Actions: View>: View {
    let text: String
    let tone: Tone
    var icon: NoxIcon?
    var title: String?
    @ViewBuilder var actions: (Color) -> Actions
    @Environment(\.noxPalette) private var palette

    var body: some View {
        let accent = palette.color(tone)
        let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .top, spacing: 12) {
                if let icon {
                    Circle().fill(accent.opacity(0.18)).frame(width: 32, height: 32)
                        .overlay { icon.view(18).foregroundStyle(accent) }
                }
                VStack(alignment: .leading, spacing: 2) {
                    if let title { Text(title).noxText(.titleSmall).foregroundStyle(palette.onSurface) }
                    Text(text).noxText(.bodyMedium).foregroundStyle(palette.onSurface.opacity(0.86))
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            HStack { Spacer(); actions(accent) }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .background(shape.fill(accent.opacity(palette.isDark ? 0.11 : 0.12)))
        .overlay(shape.strokeBorder(accent.opacity(0.28), lineWidth: 1))
    }
}

extension StatusBanner where Actions == EmptyView {
    init(text: String, tone: Tone, icon: NoxIcon? = nil, title: String? = nil) {
        self.init(text: text, tone: tone, icon: icon, title: title) { _ in EmptyView() }
    }
}

/// A large icon in a glowing circle, a title and a text: empty lists and first steps.
struct EmptyState<Action: View>: View {
    let icon: NoxIcon
    let title: String
    let text: String
    @ViewBuilder var action: () -> Action
    @Environment(\.noxPalette) private var palette

    var body: some View {
        VStack(spacing: 0) {
            ZStack {
                Circle().fill(RadialGradient(colors: [palette.primary.opacity(0.22), .clear], center: .center,
                                             startRadius: 0, endRadius: 66))
                    .frame(width: 132, height: 132)
                RoundedRectangle(cornerRadius: 26, style: .continuous)
                    .fill(LinearGradient(colors: [palette.surfaceContainerHigh, palette.surfaceContainer],
                                         startPoint: .topLeading, endPoint: .bottomTrailing))
                    .overlay(RoundedRectangle(cornerRadius: 26, style: .continuous).strokeBorder(palette.outline.opacity(0.7)))
                    .frame(width: 76, height: 76)
                    .overlay { icon.view(34).foregroundStyle(palette.primary) }
            }
            Text(title).noxText(.titleLarge).foregroundStyle(palette.onSurface).multilineTextAlignment(.center)
                .padding(.top, 12)
            Text(text).noxText(.bodyMedium).foregroundStyle(palette.onSurfaceVariant).multilineTextAlignment(.center)
                .padding(.top, 8)
            action().padding(.top, 24)
        }
        .padding(.horizontal, 32)
    }
}

extension EmptyState where Action == EmptyView {
    init(icon: NoxIcon, title: String, text: String) {
        self.init(icon: icon, title: title, text: text) { EmptyView() }
    }
}

/// A small rounded label ("Verificato", "Post-quantum"…).
struct Chip: View {
    let text: String
    var icon: NoxIcon?
    var color: Color?
    @Environment(\.noxPalette) private var palette

    var body: some View {
        let tint = color ?? palette.primary
        HStack(spacing: 5) {
            if let icon { icon.view(13) }
            Text(text).noxText(.labelSmall).lineLimit(1)
        }
        .foregroundStyle(tint)
        .padding(.horizontal, 10)
        .padding(.vertical, 5)
        .background(Capsule().fill(tint.opacity(0.14)))
    }
}

/// The main action of a screen: a pill with the NOX gradient; the label turns into bouncing dots while loading.
struct PrimaryButton: View {
    let title: String
    var icon: NoxIcon?
    var enabled = true
    var loading = false
    var height: CGFloat = 56
    let action: () -> Void
    @Environment(\.noxPalette) private var palette

    var body: some View {
        Button(action: action) {
            let content = enabled ? palette.onOutgoing : palette.onSurfaceFaint
            ZStack {
                if loading {
                    LoadingDots(color: content).transition(.opacity.combined(with: .scale(scale: 0.8)))
                } else {
                    HStack(spacing: 10) {
                        if let icon { icon.view(20) }
                        Text(title).noxText(.labelLarge).lineLimit(1)
                    }
                    .foregroundStyle(content)
                    .transition(.opacity.combined(with: .scale(scale: 0.8)))
                }
            }
            .animation(NoxMotion.smooth, value: loading)
            .padding(.horizontal, 24)
            .frame(minWidth: 120, minHeight: height)
            .frame(maxWidth: .infinity)
            .background(Capsule().fill(enabled
                ? AnyShapeStyle(LinearGradient(colors: [palette.outgoingStart, palette.outgoingEnd], startPoint: .leading, endPoint: .trailing))
                : AnyShapeStyle(palette.surfaceContainerHigh)))
            .contentShape(Capsule())
        }
        .buttonStyle(PressScaleStyle(scale: 0.97))
        .disabled(!enabled || loading)
        .sensoryFeedback(.impact(weight: .light), trigger: loading) { _, new in new }
        .accessibilityLabel(title)
    }
}

/// A secondary action: tonal pill with a thin border.
struct SecondaryButton: View {
    let title: String
    var icon: NoxIcon?
    var enabled = true
    var tint: Color?
    var height: CGFloat = 52
    let action: () -> Void
    @Environment(\.noxPalette) private var palette

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                if let icon { icon.view(18) }
                Text(title).noxText(.labelLarge).lineLimit(1)
            }
            .foregroundStyle(enabled ? (tint ?? palette.onSurface) : palette.onSurfaceFaint)
            .padding(.horizontal, 20)
            .frame(minHeight: height)
            .frame(maxWidth: .infinity)
            .background(Capsule().fill(palette.surfaceContainerHigh.opacity(palette.isDark ? 0.7 : 1)))
            .overlay(Capsule().strokeBorder(palette.outline.opacity(0.6)))
            .contentShape(Capsule())
        }
        .buttonStyle(PressScaleStyle(scale: 0.97))
        .disabled(!enabled)
    }
}

/// A quiet text action.
struct TextAction: View {
    let title: String
    var icon: NoxIcon?
    var color: Color?
    var enabled = true
    let action: () -> Void
    @Environment(\.noxPalette) private var palette

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                if let icon { icon.view(18) }
                Text(title).noxText(.labelLarge)
            }
            .foregroundStyle(enabled ? (color ?? palette.primary) : palette.onSurfaceFaint)
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .contentShape(Capsule())
        }
        .buttonStyle(PressScaleStyle())
        .disabled(!enabled)
    }
}

/// A round icon button (top bars, composer).
struct IconCircleButton: View {
    let icon: NoxIcon
    let label: String
    var size: CGFloat = 44
    var iconSize: CGFloat = 22
    var tint: Color?
    var container: Color = .clear
    var enabled = true
    let action: () -> Void
    @Environment(\.noxPalette) private var palette

    var body: some View {
        Button(action: action) {
            icon.view(iconSize)
                .foregroundStyle(enabled ? (tint ?? palette.onSurface) : palette.onSurfaceFaint)
                .frame(width: size, height: size)
                .background(Circle().fill(container))
                .contentShape(Circle())
        }
        .buttonStyle(PressScaleStyle(scale: 0.9))
        .disabled(!enabled)
        .accessibilityLabel(label)
    }
}

/// Three dots that bounce in turn: "working".
struct LoadingDots: View {
    let color: Color
    var dot: CGFloat = 7
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        TimelineView(.animation(paused: reduceMotion)) { context in
            let t = context.date.timeIntervalSinceReferenceDate
            HStack(spacing: dot * 0.8) {
                ForEach(0..<3, id: \.self) { index in
                    let value = reduceMotion ? 1 : Self.bounce(t - Double(index) * 0.12)
                    Circle().fill(color).frame(width: dot, height: dot)
                        .offset(y: -value * dot * 0.7)
                        .opacity(0.45 + 0.55 * value)
                }
            }
        }
        .accessibilityLabel(tr("IosLoading"))
    }

    /// 0 → 1 → 0 every 1.12 s (560 ms each way, reversed), eased.
    static func bounce(_ t: Double) -> Double {
        let period = 1.12
        let x = (t.truncatingRemainder(dividingBy: period) + period).truncatingRemainder(dividingBy: period) / (period / 2)
        let linear = x <= 1 ? x : 2 - x
        return linear * linear * (3 - 2 * linear)
    }
}
