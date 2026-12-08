import NoxCore
import SwiftUI

/// Sign-in or the signed-in app, with the app lock, the privacy cover in the app switcher and the notices.
struct RootView: View {
    let sessions: SessionManager
    @State private var locked = false
    @State private var backgroundAt: Date?
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.noxPalette) private var palette

    /// The app locks after two minutes in the background (as Android).
    static let lockAfter: TimeInterval = 120

    var body: some View {
        ZStack {
            if let session = sessions.active {
                SignedInView(sessions: sessions, session: session)
                    .id(ObjectIdentifier(session))
                    .transition(.opacity.combined(with: .scale(scale: 0.98)))
            } else if let auth = sessions.auth {
                AuthScreen(state: auth.state, actions: auth.actions, language: sessions.settings.values.language)
                    .transition(.opacity)
            }
            if locked, let session = sessions.active {
                LockScreen(username: session.username, fingerprint: session.fingerprint, biometryIcon: Biometrics.icon) { unlock() }
                    .transition(.opacity)
                    .zIndex(2)
            }
            if scenePhase != .active && !locked {
                PrivacyCover().zIndex(3)
            }
        }
        .overlay(alignment: .bottom) { NoticeView(sessions: sessions) }
        .animation(NoxMotion.smooth, value: sessions.active == nil)
        .animation(NoxMotion.smooth, value: locked)
        .onAppear { if sessions.auth == nil { sessions.auth = AuthModel(sessions: sessions) } }
        .onChange(of: sessions.active == nil) { _, signedOut in
            if signedOut {
                locked = false
                sessions.auth = AuthModel(sessions: sessions)
            }
        }
        .onChange(of: scenePhase) { _, phase in
            sessions.isInForeground = phase == .active
            switch phase {
            case .background:
                backgroundAt = backgroundAt ?? Date()
                if sessions.active != nil { BackgroundRefresh.schedule() }
            case .active:
                if let since = backgroundAt, sessions.active != nil, sessions.settings.values.appLock, Biometrics.canLock,
                   Date().timeIntervalSince(since) >= Self.lockAfter {
                    locked = true
                    unlock()
                }
                backgroundAt = nil
                if !locked { sessions.becameActive() }
            default: break
            }
        }
    }

    private func unlock() {
        Task {
            if await Biometrics.authenticate(reason: tr("AndroidUnlock")) {
                locked = false
                sessions.becameActive()
            }
        }
    }
}

/// What the app switcher shows instead of the chats: the owl on the theme's background.
private struct PrivacyCover: View {
    @Environment(\.noxPalette) private var palette

    var body: some View {
        ZStack {
            palette.background
            Image("Owl").resizable().scaledToFit().frame(width: 120).accessibilityHidden(true)
        }
        .ignoresSafeArea()
    }
}

/// The latest notice, as a capsule above the bottom edge, gone after a few seconds.
private struct NoticeView: View {
    let sessions: SessionManager
    @Environment(\.noxPalette) private var palette

    var body: some View {
        ZStack {
            if let notice = sessions.notice {
                Text(notice.text)
                    .noxText(.bodyMedium)
                    .foregroundStyle(palette.onSurface)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 18).padding(.vertical, 12)
                    .background(Capsule().fill(palette.surfaceContainerHighest))
                    .overlay(Capsule().strokeBorder(palette.outline.opacity(0.6)))
                    .shadow(color: .black.opacity(0.25), radius: 16, y: 6)
                    .padding(.horizontal, 24).padding(.bottom, 96)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                    .task(id: notice.id) {
                        try? await Task.sleep(for: .seconds(3.5))
                        sessions.dismissNotice(notice)
                    }
                    .onTapGesture { sessions.dismissNotice(notice) }
                    .accessibilityAddTraits(.isStaticText)
            }
        }
        .animation(NoxMotion.bouncy, value: sessions.notice)
    }
}
