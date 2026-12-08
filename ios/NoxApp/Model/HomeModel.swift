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
                // The rows at once with the fingerprints known so far; the contacts after, since reading the vault
                // waits while a send holds it.
                guard let self, !Task.isCancelled else { return }
                let fingerprints = Dictionary(contacts.map { ($0.id, $0.fingerprint) } + [(session.username.lowercased(), session.fingerprint)], uniquingKeysWith: { a, _ in a })
                rows = session.store.conversations().map { ConversationRow.from($0, me: session.username, fingerprints: fingerprints) }
                loading = false
                refreshContacts()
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
        contactsTask?.cancel()
        for task in tasks { task.cancel() }
        tasks = []
    }

    @ObservationIgnored private var contactsTask: Task<Void, Never>?

    /// Reads the trusted contacts of the vault, then gives the rows their fingerprints (avatar colours).
    private func refreshContacts() {
        contactsTask?.cancel()
        let session = self.session
        contactsTask = Task { [weak self] in
            guard let infos = try? await session.service.contacts(), !Task.isCancelled, let self else { return }
            let contacts = infos.map(ContactRow.from)
                .sorted { $0.username.localizedCaseInsensitiveCompare($1.username) == .orderedAscending }
            guard contacts != self.contacts else { return }
            self.contacts = contacts
            let fingerprints = Dictionary(contacts.map { ($0.id, $0.fingerprint) } + [(session.username.lowercased(), session.fingerprint)], uniquingKeysWith: { a, _ in a })
            rows = session.store.conversations().map { ConversationRow.from($0, me: session.username, fingerprints: fingerprints) }
        }
    }
}
