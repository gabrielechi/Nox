import NoxCore
import SwiftUI

/// The signed-in app: three tabs, with the conversations pushed on the chat tab's navigation stack.
struct SignedInView: View {
    let sessions: SessionManager
    let session: ActiveSession
    @State private var home: HomeModel
    @State private var drafts = Drafts()
    @State private var newChat: VerifyFlow
    @State private var tab = HomeTab.chats
    @State private var path: [String] = []
    @State private var newChatOpen = false
    @State private var contact: ContactRow?

    init(sessions: SessionManager, session: ActiveSession) {
        self.sessions = sessions
        self.session = session
        _home = State(initialValue: HomeModel(session: session))
        _newChat = State(initialValue: VerifyFlow(service: session.service))
    }

    private func open(_ username: String) {
        tab = .chats
        path = [username]
    }

    var body: some View {
        HomeTabs(selection: $tab, unread: home.unread) {
            NavigationStack(path: $path) {
                ChatListScreen(
                    state: ChatListUiState(username: session.username, fingerprint: session.fingerprint, rows: home.rows, connected: home.connected,
                                           serverWithoutChat: home.serverWithoutChat, loading: home.loading),
                    actions: ChatListActions(open: open, newChat: { newChatOpen = true }, profile: { tab = .settings }))
                .toolbar(.hidden, for: .navigationBar)
                .navigationDestination(for: String.self) { username in
                    ConversationRoute(sessions: sessions, session: session, username: username, drafts: drafts)
                        .toolbar(.hidden, for: .tabBar)
                }
            }
        } contacts: {
            ContactsScreen(contacts: home.contacts) { contact = $0 }
        } settings: {
            SettingsTab(sessions: sessions, session: session)
        }
        .task {
            home.start()
            try? session.service.failInterruptedSends()
            await sessions.askNotificationPermissionOnce()
        }
        .onChange(of: sessions.openRequest, initial: true) { _, name in
            guard let name else { return }
            sessions.openRequest = nil
            newChatOpen = false
            contact = nil
            open(name)
        }
        .onDisappear { home.stop() }
        .sheet(isPresented: $newChatOpen, onDismiss: {
            newChat.reset()
            newChat.username = ""
        }) {
            NewChatSheet(username: newChat.username, state: newChat.state, actions: NewChatActions(
                usernameChanged: { newChat.username = $0 },
                start: { newChat.start(open: opened) },
                yourDevices: {
                    newChat.username = session.username
                    newChat.start(open: opened)
                },
                codeChanged: { newChat.codeChanged($0, done: opened) }))
        }
        .sheet(item: $contact) { row in
            ContactSheet(contact: row, actions: ContactActions(
                openChat: {
                    contact = nil
                    _ = try? session.service.openConversation(row.username, verified: true)
                    open(row.username)
                },
                copy: {
                    UIPasteboard.general.string = row.fingerprint
                    sessions.show(tr("AndroidCopied"))
                },
                remove: {
                    contact = nil
                    let service = session.service
                    Task {
                        do { try await service.removeContact(row.username) } catch { sessions.show(userFacingError(error)) }
                    }
                }))
        }
    }

    private func opened(_ username: String) {
        newChatOpen = false
        open(username)
    }
}

/// The settings tab with its data: device settings, own fingerprint, archive export and import, sign-out.
private struct SettingsTab: View {
    let sessions: SessionManager
    let session: ActiveSession
    @State private var exporting: ArchiveDocument?
    @State private var importing = false
    @State private var licenses = false
    @State private var passwordForgotten = false
    @State private var notificationsAllowed = true
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        let settings = sessions.settings
        SettingsScreen(
            state: SettingsUiState(
                username: session.username,
                server: AuthModel.displayServer(session.serverUrl),
                fingerprint: session.fingerprint,
                settings: settings.values,
                version: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "",
                archiveStats: archiveStats,
                canLock: Biometrics.canLock,
                biometryIcon: Biometrics.icon,
                hasSavedPassword: !passwordForgotten && sessions.savedPasswords.has(session.serverUrl, session.username),
                notificationsAllowed: notificationsAllowed),
            actions: SettingsActions(
                update: { settings.update($0) },
                copyFingerprint: {
                    UIPasteboard.general.string = session.fingerprint
                    sessions.show(tr("AndroidCopied"))
                },
                allowNotifications: {
                    Task {
                        if await sessions.notifier.requestPermission() {
                            notificationsAllowed = true
                        } else if let url = URL(string: UIApplication.openNotificationSettingsURLString) {
                            openURL(url)
                        }
                    }
                },
                forgetPassword: {
                    sessions.savedPasswords.forget(session.serverUrl, session.username)
                    passwordForgotten = true
                },
                exportArchive: exportArchive,
                importArchive: { importing = true },
                licenses: { licenses = true },
                logout: { sessions.signOut() }))
        .fileExporter(isPresented: Binding(get: { exporting != nil }, set: { if !$0 { exporting = nil } }),
                      document: exporting, contentType: .noxChat, defaultFilename: "NOX-\(session.username).noxchat") { result in
            if case .failure(let error) = result { sessions.show(userFacingError(error)) }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.noxChat, .data]) { result in
            switch result {
            case .success(let url): importArchive(url)
            case .failure(let error): sessions.show(userFacingError(error))
            }
        }
        .sheet(isPresented: $licenses) { LicensesSheet() }
        .task(id: scenePhase) { notificationsAllowed = await sessions.notifier.isAllowed() }
    }

    private var archiveStats: String {
        let store = session.store
        return tr("ChatArchiveStats", ChatFormat.fileSize(store.fileSize), store.conversations().count, store.messageCount)
    }

    private func exportArchive() {
        do {
            let file = URL.temporaryDirectory.appending(path: "NOX-\(session.username).noxchat")
            try? FileManager.default.removeItem(at: file)
            try session.store.export(to: file)
            exporting = ArchiveDocument(file: file)
        } catch {
            sessions.show(userFacingError(error))
        }
    }

    private func importArchive(_ url: URL) {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        do {
            let result = try session.store.importArchive(from: url)
            sessions.show(tr("AndroidImportDone", result.conversations, result.messages))
        } catch {
            sessions.show(userFacingError(error))
        }
    }
}
