import NoxCore
import SnapshotTesting
import SwiftUI
import Testing
@testable import Nox

/// Screenshots of every screen in Notte and Carta, drawn in a real window of the simulator with the bundled fonts
/// and icons. They are written to ios/docs/screenshots (`<screen>.<theme>.png`) to be reviewed next to the Android
/// ones; they are pictures to look at, not a pixel comparison, so every run records them again.
@MainActor
@Suite(.serialized) struct ScreenshotTests {
    static let directory: String = {
        URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("docs/screenshots").path
    }()

    func shoot<V: View>(_ name: String, theme: ThemeMode, @ViewBuilder _ view: @escaping () -> V) {
        Texts.apply(Texts.italian)
        let root = ThemedRoot(theme: theme) { view() }
        let controller = UIHostingController(rootView: root)
        let style: UIUserInterfaceStyle = theme == .paper ? .light : .dark
        controller.overrideUserInterfaceStyle = style
        let failure = verifySnapshot(
            of: controller,
            as: .image(on: .iPhone13Pro, precision: 1, traits: UITraitCollection(userInterfaceStyle: style)),
            named: theme == .paper ? "carta" : "notte",
            record: true,
            snapshotDirectory: Self.directory,
            testName: name)
        // With `record: true` the library reports every write as a failure: only a missing file is a problem.
        let file = "\(Self.directory)/\(name).\(theme == .paper ? "carta" : "notte").png"
        #expect(FileManager.default.fileExists(atPath: file), "\(failure ?? "")")
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func authServer(theme: ThemeMode) {
        shoot("01_auth_server", theme: theme) {
            AuthScreen(state: AuthUiState(step: .server, server: "nox.example.org"))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func authSignIn(theme: ThemeMode) {
        shoot("02_auth_sign_in", theme: theme) {
            AuthScreen(state: AuthUiState(
                step: .signIn, server: "nox.example.org", serverUrl: "https://nox.example.org",
                username: "gabriele", password: "secret-pass", canRemember: true, hasSavedPassword: true))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func authRegister(theme: ThemeMode) {
        shoot("03_auth_register", theme: theme) {
            AuthScreen(state: AuthUiState(
                step: .register, server: "nox.example.org", serverUrl: "https://nox.example.org",
                username: "gabriele", password: "Notte-di-luna-7", confirm: "Notte-di-luna-7", strength: 3))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func authUnlocking(theme: ThemeMode) {
        shoot("04_auth_unlocking", theme: theme) {
            AuthScreen(state: AuthUiState(
                step: .signIn, server: "nox.example.org", serverUrl: "https://nox.example.org",
                username: "gabriele", password: "secret-pass", busy: .signingIn))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func chats(theme: ThemeMode) {
        shoot("05_chats", theme: theme) {
            ChatListScreen(state: ChatListUiState(username: "gabriele", rows: Samples.rows))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func chatsEmpty(theme: ThemeMode) {
        shoot("06_chats_empty", theme: theme) {
            ChatListScreen(state: ChatListUiState(username: "gabriele", rows: []))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func conversation(theme: ThemeMode) {
        shoot("07_conversation", theme: theme) {
            ConversationPreview(state: ConversationUiState(
                username: "giulia", title: "giulia", verified: true, fingerprint: "A1",
                items: ChatItems.build(Samples.conversation(), firstUnread: Samples.unreadId)))
        }
    }

    @Test(arguments: [ThemeMode.night, .paper])
    func identityChanged(theme: ThemeMode) {
        shoot("09_conversation_identity_changed", theme: theme) {
            ConversationPreview(state: ConversationUiState(
                username: "elena_b", title: "elena_b", fingerprint: "C3", banner: .identityChanged, canWrite: false,
                items: ChatItems.build(Array(Samples.conversation().prefix(5)), firstUnread: nil)))
        }
    }
}

/// A conversation inside its navigation stack, as in the app.
private struct ConversationPreview: View {
    let state: ConversationUiState
    @State private var text = ""

    var body: some View {
        NavigationStack { ConversationScreen(state: state, text: $text) }
    }
}
