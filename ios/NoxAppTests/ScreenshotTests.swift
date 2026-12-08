import NoxCore
import SwiftUI
import Testing
@testable import Nox

/// Screenshots of every screen in Notte and Carta, drawn in a real window of the simulator with the bundled fonts
/// and icons. They are written to ios/docs/screenshots (`<screen>.<theme>.png`) to be reviewed next to the Android
/// ones; they are pictures to look at, not a pixel comparison, so every run draws them again.
@MainActor
@Suite(.serialized) struct ScreenshotTests {
    static let directory: String = {
        URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("docs/screenshots").path
    }()

    /// Logical size of the shots: an iPhone 13/14/15/16 at 3x (1170 × 2532 pixels), the size of the Android ones.
    static let size = CGSize(width: 390, height: 844)

    /// Draws the screen in a real key window of the host app and lets the run loop turn for a moment before taking
    /// the picture: a NavigationStack, its toolbar and a lazy scroll view only lay out once they are in a window
    /// and the first transaction has been committed, so a view drawn off-screen comes out empty.
    func shoot<V: View>(_ name: String, theme: ThemeMode, @ViewBuilder _ view: @escaping () -> V) throws {
        Texts.apply(Texts.italian)
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.frame = CGRect(origin: .zero, size: Self.size)
        let style: UIUserInterfaceStyle = theme == .paper ? .light : .dark
        window.overrideUserInterfaceStyle = style
        window.rootViewController = UIHostingController(rootView: ThemedRoot(theme: theme) { view() })
        window.makeKeyAndVisible()
        defer { window.isHidden = true; window.rootViewController = nil }
        for _ in 0..<6 {
            window.layoutIfNeeded()
            RunLoop.main.run(until: Date().addingTimeInterval(0.25))
        }
        let format = UIGraphicsImageRendererFormat()
        format.scale = 3
        format.opaque = true
        let image = UIGraphicsImageRenderer(size: Self.size, format: format).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        try FileManager.default.createDirectory(atPath: Self.directory, withIntermediateDirectories: true)
        let file = "\(Self.directory)/\(name).\(theme == .paper ? "carta" : "notte").png"
        try #require(image.pngData()).write(to: URL(fileURLWithPath: file))
        #expect(FileManager.default.fileExists(atPath: file))
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func authServer(theme: ThemeMode) throws {
        try shoot("01_auth_server", theme: theme) {
            AuthScreen(state: AuthUiState(step: .server, server: "nox.example.org"))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func authSignIn(theme: ThemeMode) throws {
        try shoot("02_auth_sign_in", theme: theme) {
            AuthScreen(state: AuthUiState(
                step: .signIn, server: "nox.example.org", serverUrl: "https://nox.example.org",
                username: "gabriele", password: "secret-pass", canRemember: true, hasSavedPassword: true))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func authRegister(theme: ThemeMode) throws {
        try shoot("03_auth_register", theme: theme) {
            AuthScreen(state: AuthUiState(
                step: .register, server: "nox.example.org", serverUrl: "https://nox.example.org",
                username: "gabriele", password: "Notte-di-luna-7", confirm: "Notte-di-luna-7", strength: 3))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func authUnlocking(theme: ThemeMode) throws {
        try shoot("04_auth_unlocking", theme: theme) {
            AuthScreen(state: AuthUiState(
                step: .signIn, server: "nox.example.org", serverUrl: "https://nox.example.org",
                username: "gabriele", password: "secret-pass", busy: .signingIn))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func chats(theme: ThemeMode) throws {
        try shoot("05_chats", theme: theme) {
            ChatListScreen(state: ChatListUiState(username: "gabriele", rows: Samples.rows))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func chatsEmpty(theme: ThemeMode) throws {
        try shoot("06_chats_empty", theme: theme) {
            ChatListScreen(state: ChatListUiState(username: "gabriele", rows: []))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func conversation(theme: ThemeMode) throws {
        try shoot("07_conversation", theme: theme) {
            ConversationPreview(state: ConversationUiState(
                username: "giulia", title: "giulia", verified: true, fingerprint: Samples.fingerprint,
                items: ChatItems.build(Samples.conversation(), firstUnread: Samples.unreadId)))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func identityChanged(theme: ThemeMode) throws {
        try shoot("09_conversation_identity_changed", theme: theme) {
            ConversationPreview(state: ConversationUiState(
                username: "elena_b", title: "elena_b", fingerprint: Samples.elenaFingerprint, banner: .identityChanged, canWrite: false,
                items: ChatItems.build(Array(Samples.conversation().prefix(5)), firstUnread: nil)))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func conversationComposing(theme: ThemeMode) throws {
        try shoot("08_conversation_composing", theme: theme) {
            ConversationPreview(state: ConversationUiState(
                username: "marco.rossi", title: "marco.rossi", fingerprint: Samples.marcoFingerprint, banner: .newContact,
                items: ChatItems.build(Array(Samples.conversation().prefix(3)), firstUnread: nil),
                staged: [StagedFile(id: "1", name: "Presentazione Q1.pptx", size: 18_400_000),
                         StagedFile(id: "2", name: "logo.png", size: 120_000)]),
                text: "Ti giro anche la presentazione, è un po' pesante")
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func verify(theme: ThemeMode) throws {
        try shoot("10_verify", theme: theme) {
            VerifyPreview()
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func contacts(theme: ThemeMode) throws {
        try shoot("11_contacts", theme: theme) {
            HomePreview(tab: .contacts)
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func settings(theme: ThemeMode) throws {
        try shoot("12_settings", theme: theme) {
            HomePreview(tab: .settings, theme: theme)
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func lock(theme: ThemeMode) throws {
        try shoot("13_lock", theme: theme) {
            LockScreen(username: "gabriele")
        }
    }
}

/// A conversation pushed on its navigation stack, as in the app, so the bar has its back button.
private struct ConversationPreview: View {
    let state: ConversationUiState
    @State var text = ""
    @State private var path = [1]

    var body: some View {
        NavigationStack(path: $path) {
            Color.clear.navigationDestination(for: Int.self) { _ in ConversationScreen(state: state, text: $text) }
        }
    }
}

/// The fingerprint check of a new contact, in its sheet over the chat list.
private struct VerifyPreview: View {
    @State private var code = "E6"
    @Environment(\.noxPalette) private var palette

    var body: some View {
        ChatListScreen(state: ChatListUiState(username: "gabriele", rows: Samples.rows))
            .sheet(isPresented: .constant(true)) {
                ScrollView {
                    VerifyContent(target: VerifyTarget(username: "elena_b", fingerprint: Samples.elenaFingerprint, kind: .keysChanged),
                                  code: $code, autoFocus: false)
                        .padding(.horizontal, 24).padding(.top, 28).padding(.bottom, 24)
                }
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
                .presentationBackground(palette.surfaceContainerLow)
            }
    }
}

/// The signed-in tabs with sample data, as Android's `Home` of the screenshot tests.
private struct HomePreview: View {
    @State var tab: HomeTab
    var theme = ThemeMode.night

    var body: some View {
        HomeTabs(selection: $tab, unread: 3) {
            ChatListScreen(state: ChatListUiState(username: "gabriele", rows: Samples.rows))
        } contacts: {
            ContactsScreen(contacts: Samples.contacts)
        } settings: {
            SettingsScreen(state: SettingsUiState(
                username: "gabriele", server: "nox.example.org", fingerprint: Samples.ownFingerprint,
                settings: AppSettings(theme: theme, appLock: true), version: "5.2.0",
                archiveStats: "1,2 MB · 6 conversazioni · 418 messaggi", hasSavedPassword: true))
        }
    }
}
