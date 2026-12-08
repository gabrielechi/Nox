import SwiftUI

/// Motion of NOX: springs for what the finger moves, emphasized curves for what the app moves.
///
/// Android writes springs as `spring(dampingRatio ζ, stiffness k)` with mass 1; SwiftUI as
/// `spring(response:dampingFraction:)`, where `response` is the period of the undamped oscillator: `2π / √k`.
/// Example: k = 420 → √420 ≈ 20.49 rad/s → 2π / 20.49 ≈ 0.307 s.
enum NoxMotion {
    static func response(stiffness: Double) -> Double { 2 * .pi / stiffness.squareRoot() }

    /// Press, badges (ζ 0.72, k 420).
    static let bouncy = Animation.spring(response: response(stiffness: 420), dampingFraction: 0.72)
    /// Layout (ζ 0.90, k 380).
    static let smooth = Animation.spring(response: response(stiffness: 380), dampingFraction: 0.90)
    /// ζ 1.0, k 200.
    static let gentle = Animation.spring(response: response(stiffness: 200), dampingFraction: 1.0)
    static let offset = Animation.spring(response: response(stiffness: 380), dampingFraction: 0.86)
    static let size = Animation.spring(response: response(stiffness: 420), dampingFraction: 0.90)

    static let short: Double = 0.160
    static let medium: Double = 0.320
    static let long: Double = 0.480

    static func emphasized(_ duration: Double = medium) -> Animation { .timingCurve(0.2, 0, 0, 1, duration: duration) }
    /// Entrances.
    static func enter(_ duration: Double = medium) -> Animation { .timingCurve(0.05, 0.7, 0.1, 1, duration: duration) }
    /// Exits.
    static func exit(_ duration: Double = short) -> Animation { .timingCurve(0.3, 0, 0.8, 0.15, duration: duration) }
}

/// Every touchable surface shrinks a little under the finger, with the bouncy spring.
struct PressScaleStyle: ButtonStyle {
    var scale: CGFloat = 0.96

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? scale : 1)
            .animation(NoxMotion.bouncy, value: configuration.isPressed)
    }
}
