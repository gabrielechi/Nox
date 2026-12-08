import SwiftUI

/// The background of NOX: the base color with three soft glows (mint top left, indigo right, teal at the bottom) that
/// drift on a 28-second cycle (positions of Android `Aurora.kt`). `strength` scales them: 1 on the sign-in screen,
/// lower behind lists. With Reduce Motion the glows stand still.
struct AuroraBackground: View {
    var strength: Double = 1
    @Environment(\.noxPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    static let cycle: TimeInterval = 28

    var body: some View {
        TimelineView(.animation(paused: reduceMotion)) { context in
            let phase = reduceMotion ? 0 : Self.phase(at: context.date)
            Canvas { canvas, size in
                canvas.fill(Path(CGRect(origin: .zero, size: size)), with: .color(palette.background))
                for glow in Self.glows(phase: phase, palette: palette) {
                    draw(glow, in: &canvas, size: size)
                }
            }
        }
        .ignoresSafeArea()
        .accessibilityHidden(true)
    }

    struct Glow {
        var color: Color
        var center: CGPoint // fractions of the size
        var radius: CGFloat // fraction of the longer side
    }

    static func phase(at date: Date) -> Double {
        let t = date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: cycle) / cycle
        return t * 2 * .pi
    }

    static func glows(phase: Double, palette: NoxPalette) -> [Glow] {
        [
            Glow(color: palette.auroraPrimary, center: CGPoint(x: 0.15 + 0.06 * cos(phase), y: 0.08 + 0.04 * sin(phase)), radius: 0.85),
            Glow(color: palette.auroraSecondary, center: CGPoint(x: 0.95 + 0.05 * sin(phase), y: 0.32 + 0.05 * cos(phase)), radius: 0.75),
            Glow(color: palette.auroraTertiary, center: CGPoint(x: 0.3 + 0.08 * sin(phase + 1), y: 1.02 + 0.03 * cos(phase)), radius: 0.9),
        ]
    }

    private func draw(_ glow: Glow, in canvas: inout GraphicsContext, size: CGSize) {
        let center = CGPoint(x: size.width * glow.center.x, y: size.height * glow.center.y)
        let radius = max(size.width, size.height) * glow.radius * 0.6
        let gradient = Gradient(stops: [
            .init(color: glow.color.opacity(strength), location: 0),
            .init(color: glow.color.opacity(strength * 0.35), location: 0.5),
            .init(color: .clear, location: 1),
        ])
        let rect = CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2)
        canvas.fill(Path(ellipseIn: rect),
                    with: .radialGradient(gradient, center: center, startRadius: 0, endRadius: radius))
    }
}
