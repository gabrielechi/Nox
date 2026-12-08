import Foundation
import NoxCore
import Observation

/// What the three tabs show, kept up to date from the archive (`ChatStore.revision`), the real-time connection and
/// the trusted contacts of the vault.
@MainActor @Observable
final class HomeModel {
    let session: ActiveSession
    private(set) var rows: [ConversationRow] = []
    private(set) var contacts: [ContactRow] = []
    private(set) var connected = true
    private(set) var serverWithoutChat = false
    private(set) var loading = true
    @ObservationIgnored private var tasks: [Task<Void, Never>] = []

    var unread: Int { rows.reduce(0) { $0 + $1.unread } }

    init(session: ActiveSession) {
        self.session = session
    }

    /// Follows the archive and the connection until `stop` (the view's `.task`).
    func start() {
        stop()
        let session = self.session
        tasks.append(Task { [weak self] in
            for await _ in session.store.revision.values() {
                let (rows, contacts) = await Self.load(session)
                guard let self, !Task.isCancelled else { return }
                self.rows = rows
                self.contacts = contacts
                self.loading = false
            }
        })
        tasks.append(Task { [weak self] in
            for await value in session.chat.realtimeConnected.values() { self?.connected = value }
        })
        tasks.append(Task { [weak self] in
            for await value in session.chat.serverSupportsChat.values() { self?.serverWithoutChat = !value }
        })
    }

    func stop() {
        for task in tasks { task.cancel() }
        tasks = []
    }

    /// Reads the archive away from the main actor.
    private nonisolated static func load(_ session: ActiveSession) async -> ([ConversationRow], [ContactRow]) {
        let infos = (try? await session.service.contacts()) ?? []
        let fingerprints = Dictionary(infos.map { ($0.username.lowercased(), $0.fingerprint) }, uniquingKeysWith: { a, _ in a })
        let rows = session.store.conversations().map { ConversationRow.from($0, me: session.username, fingerprints: fingerprints) }
        let contacts = infos.map(ContactRow.from).sorted { $0.username.localizedCaseInsensitiveCompare($1.username) == .orderedAscending }
        return (rows, contacts)
    }
}
