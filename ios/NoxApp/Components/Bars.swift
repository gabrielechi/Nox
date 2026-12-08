import SwiftUI

/// Big title of a home tab, with an optional line below and actions on the right.
struct LargeHeader<Subtitle: View, Actions: View>: View {
    let title: String
    @ViewBuilder var subtitle: () -> Subtitle
    @ViewBuilder var actions: () -> Actions
    @Environment(\.noxPalette) private var palette

    var body: some View {
        HStack(alignment: .center) {
            VStack(alignment: .leading, spacing: 4) {
                Text(title).noxText(.headlineLarge).foregroundStyle(palette.onSurface).lineLimit(1)
                    .accessibilityAddTraits(.isHeader)
                subtitle()
            }
            Spacer(minLength: 8)
            actions()
        }
        .padding(.leading, 24).padding(.trailing, 16).padding(.top, 12).padding(.bottom, 8)
    }
}

/// A dot and a short text: state of the real-time connection.
struct ConnectionLine: View {
    let connected: Bool
    let text: String
    @Environment(\.noxPalette) private var palette

    var body: some View {
        HStack(spacing: 8) {
            Circle().fill(connected ? palette.primary : palette.tertiary).frame(width: 8, height: 8)
            Text(text).noxText(.bodySmall).foregroundStyle(palette.onSurfaceVariant)
        }
        .animation(NoxMotion.smooth, value: connected)
        .accessibilityElement(children: .combine)
    }
}

/// Opacity of the bars that float over scrolling content.
let barAlpha = 0.95
