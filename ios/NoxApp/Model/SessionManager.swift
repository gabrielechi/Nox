import Foundation
import NoxCore
import Observation

/// The signed-in account: chat session, identity and what the settings screen shows about it.
final class ActiveSession: Sendable {
    let chat: ChatSession
    let serverUrl: String
    let username: String
    /// Own fingerprint V2 (post-quantum), formatted in groups.
    let fingerprint: String
    /// Set when this sign-in restored or replaced the identity published on the server.
    let recovery: IdentityChoice?

    init(chat: ChatSession, serverUrl: String, username: String, fingerprint: String, recovery: IdentityChoice?) {
        self.chat = chat; self.serverUrl = serverUrl; self.username = username
        self.fingerprint = fingerprint; self.recovery = recovery
    }

    var service: ChatService { chat.service }
    var store: ChatStore { chat.store }
}

/// A short message at the bottom of the screen (session expired, message rejected…), already localized.
struct Notice: Identifiable, Equatable {
    let id = UUID()
    let text: String
}

/// Owns the session for the whole process: screens come and go, the session (and a message being sent) stays.
/// Sign-in opens the vault and the chat archive; sign-out closes both.
@MainActor @Observable
final class SessionManager {
    let api: ApiClient
    let accounts: AccountService
    let settings: SettingsStore
    let savedPasswords = SavedPasswords()
    private(set) var active: ActiveSession?
    private(set) var notice: Notice?
    /// The sign-in screen's model: kept here, so a change of language (which redraws the screens) keeps what was typed.
    var auth: AuthModel?
    /// Conversation on screen: its messages do not raise a notification.
    var visibleConversation: String? {
        didSet { if let visibleConversation { notifier.cancel(conversation: visibleConversation) } }
    }
    /// A conversation to open (a tapped notification); the signed-in screens take it and set it back to nil.
    var openRequest: String?
    /// True while the app is on screen.
    var isInForeground = true
    @ObservationIgnored let notifier = Notifier()
    @ObservationIgnored private var watchers: [Task<Void, Never>] = []
    /// Called for messages that should raise a notification (set by the notifier, step 4).

    init(settings: SettingsStore, api: ApiClient = ApiClient()) {
        self.settings = settings
        self.api = api
        accounts = AccountService(api: api)
        notifier.onOpen = { [weak self] name in self?.openRequest = name }
    }

    static var archiveDirectory: URL {
        URL.applicationSupportDirectory.appending(path: "chats", directoryHint: .isDirectory)
    }

    /// Downloads go to Documents/NOX, visible in the Files app ("On My iPhone › NOX").
    static var storage: DirectoryAttachmentStorage {
        DirectoryAttachmentStorage(directory: URL.documentsDirectory.appending(path: "NOX", directoryHint: .isDirectory),
                                   workDirectory: URL.cachesDirectory.appending(path: "transfers", directoryHint: .isDirectory))
    }

    func show(_ text: String) { notice = Notice(text: text) }
    func dismissNotice(_ shown: Notice) { if notice == shown { notice = nil } }

    /// Signs in and opens the chat archive. `resolveMismatch` decides about an identity on the server that is not
    /// the vault's; `confirmNewArchive` is asked when the local archive does not open with this account's keys.
    func signIn(serverUrl: String, username: String, password: String,
                resolveMismatch: @escaping @Sendable (IdentityMismatch) async -> IdentityChoice,
                confirmNewArchive: @MainActor () async -> Bool) async throws {
        signOut()
        let signed = try await accounts.signIn(serverUrl: serverUrl, username: username, password: password,
                                               resolveMismatch: resolveMismatch)
        let vault = signed.vault
        do {
            let api = self.api
            let directory = Self.archiveDirectory
            let storage = Self.storage
            let start: @Sendable () async throws -> ChatSession = {
                try await Task.detached {
                    try ChatSession.start(api: api, vault: vault, password: password, archiveDirectory: directory,
                                          storage: storage)
                }.value
            }
            let chat: ChatSession
            do {
                chat = try await start()
            } catch let error as NoxError where error.key == "ChatArchiveWrongKey" || error.key == "ChatArchiveInvalidFile" {
                guard await confirmNewArchive() else {
                    throw NoxError.localized("ChatArchiveBlockedTitle")
                }
                _ = try ChatStore.setAside(ChatSession.archiveFile(directory: directory, vault: vault))
                chat = try await start()
            }
            let name = vault.session.username
            let fingerprint = try await vault.edit { keys in try IdentityKeys.fingerprint(username: name, vault: keys) }
            let session = ActiveSession(chat: chat, serverUrl: vault.session.serverUrl, username: name,
                                        fingerprint: fingerprint, recovery: signed.recovery)
            settings.rememberAccount(serverUrl: session.serverUrl, username: name)
            active = session
            watch(session)
        } catch {
            vault.close()
            api.clearAuthentication()
            throw error
        }
    }

    /// Ends the session: the archive is closed and the background work stops.
    func signOut() {
        guard let session = active else { return }
        for task in watchers { task.cancel() }
        watchers = []
        active = nil
        visibleConversation = nil
        session.chat.close()
        session.chat.vault.close()
        api.clearAuthentication()
        notifier.cancelAll()
    }

    /// A background refresh (BGAppRefreshTask): fetch what arrived, so the notifications go out.
    func refreshInBackground() async {
        guard let chat = active?.chat else { return }
        _ = await chat.receive()
    }

    /// First sign-in: ask once to show notifications.
    func askNotificationPermissionOnce() async {
        guard !settings.notificationPermissionAsked else { return }
        settings.notificationPermissionAsked = true
        _ = await notifier.requestPermission()
    }

    private func notify(_ session: ActiveSession, _ messages: [ChatMessage]) {
        let current = settings.values
        guard current.notifications else { return }
        let incoming = messages.filter { $0.direction == .incoming && $0.isVisible && $0.kind != .notice }
        for (conversation, group) in Dictionary(grouping: incoming, by: { $0.conversation.lowercased() }) {
            let onScreen = isInForeground && visibleConversation?.lowercased() == conversation
            if onScreen || session.service.isSelf(conversation) { continue }
            let name = session.store.find(conversation)?.displayName ?? group[0].conversation
            notifier.show(conversation: group[0].conversation, title: name, messages: group, preview: current.notificationPreview)
        }
    }

    /// Back on screen: fetch what arrived while iOS kept the app asleep.
    func becameActive() {
        guard let chat = active?.chat else { return }
        chat.launch { _ = await chat.receive() }
    }

    private func watch(_ session: ActiveSession) {
        for task in watchers { task.cancel() }
        watchers = [
            Task { [weak self] in
                for await event in session.chat.events.events() {
                    switch event {
                    case .signInExpired:
                        self?.signOut()
                        self?.show(tr("ChatSessionExpiredSignInAgain"))
                    case .serverWithoutChat:
                        self?.show(tr("ServerDoesNotSupportChat"))
                    default: break
                    }
                }
            },
            Task { [weak self] in
                for await event in session.service.events.events() {
                    switch event {
                    case .messagesReceived(let messages): self?.notify(session, messages)
                    case .messageRejected(let name): self?.show(tr("ChatMessageRejected", name))
                    case .deliveryFailed, .identityChanged: break
                    }
                }
            },
        ]
    }
}
