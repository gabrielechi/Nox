import SwiftUI

/// Covers the app until the user authenticates (app lock): the owl, who is signed in and "Unlock".
struct LockScreen: View {
    let username: String
    var fingerprint: String?
    var biometryIcon: NoxIcon = .scanFace
    var unlock: @MainActor () -> Void = {}
    @Environment(\.noxPalette) private var palette

    var body: some View {
        VStack(spacing: 0) {
            Spacer()
            ZStack {
                Circle().fill(RadialGradient(colors: [palette.primary.opacity(0.22), .clear], center: .center,
                                             startRadius: 0, endRadius: 100))
                    .frame(width: 200, height: 200)
                Image("Owl").resizable().scaledToFit().frame(width: 112, height: 112).accessibilityHidden(true)
            }
            Text(tr("AndroidLockedTitle")).noxText(.headlineMedium).foregroundStyle(palette.onSurface)
                .multilineTextAlignment(.center).padding(.top, 20).padding(.bottom, 12)
            Avatar(username: username, size: 36, fingerprint: fingerprint).padding(.bottom, 6)
            Text(tr("AndroidSignedInAs", username)).noxText(.bodyMedium).foregroundStyle(palette.onSurfaceVariant)
            Spacer()
            PrimaryButton(title: tr("AndroidUnlock"), icon: biometryIcon) { unlock() }
        }
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(AuroraBackground(strength: 1.2).ignoresSafeArea())
        .contentShape(Rectangle())
        .onTapGesture {}
    }
}
