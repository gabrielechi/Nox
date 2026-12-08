import Foundation
import NoxCore
import Observation

/// A file chosen in the composer: copied into the app's temporary folder, so it stays readable until it is sent.
struct DraftFile: Identifiable, Equatable, Sendable {
    let id: String
    let name: String
    let url: URL
    let length: Int64

    var outgoing: OutgoingFile { OutgoingFile(name: name, url: url, length: length, lastModifiedUtc: nil) }
}

/// Text and files waiting in the composer of each conversation, kept while the app runs.
@MainActor @Observable
final class Drafts {
    var texts: [String: String] = [:]
    var files: [String: [DraftFile]] = [:]

    static func key(_ username: String) -> String { username.lowercased() }
}

/// One open conversation: its messages from the archive, the transfer progress, sending, downloads, verification.
@MainActor @Observable
final class ConversationModel {
    let session: ActiveSession
    let username: String
    let drafts: Drafts
    let verify: VerifyFlow
    private(set) var conversation: ChatConversation?
    private(set) var items: [ChatItem] = []
    private(set) var fingerprint: String?
    private(set) var progress: [UUID: Double] = [:]
    private(set) var downloading: Set<UUID> = []
    /// The first unread message when the conversation was opened: the "new messages" line stays there.
    @ObservationIgnored private let firstUnread: UUID?
    @ObservationIgnored private var tasks: [Task<Void, Never>] = []
    @ObservationIgnored private var verifiedWhenFingerprintRead: Bool??

    init(session: ActiveSession, username: String, drafts: Drafts) {
        self.session = session
        self.username = username
        self.drafts = drafts
        verify = VerifyFlow(service: session.service)
        let store = session.store
        let messages = store.messages(username).filter(\.isVisible)
        if let lastRead = store.find(username)?.lastReadMessageId,
           let index = messages.firstIndex(where: { $0.localId == lastRead }) {
            firstUnread = messages[(index + 1)...].first { $0.direction == .incoming }?.localId
        } else {
            firstUnread = nil
        }
    }

    private var key: String { Drafts.key(username) }
    var isSelf: Bool { session.service.isSelf(username) }

    var text: String {
        get { drafts.texts[key] ?? "" }
        set { drafts.texts[key] = newValue.isEmpty ? nil : newValue }
    }

    var state: ConversationUiState {
        ConversationUiState(
            username: conversation?.username ?? username,
            title: conversation?.displayName ?? username,
            isSelf: isSelf,
            verified: conversation?.verified == true,
            fingerprint: isSelf ? session.fingerprint : fingerprint,
            banner: conversation?.banner(isSelf: isSelf),
            canWrite: conversation.map { isSelf || (!$0.awaitsVerification && $0.pendingIdentity == nil) } ?? true,
            items: items,
            progress: progress,
            staged: (drafts.files[key] ?? []).map { StagedFile(id: $0.id, name: $0.name, size: $0.length) })
    }

    func start() {
        stop()
        let session = self.session, username = self.username, firstUnread = self.firstUnread
        tasks.append(Task { [weak self] in
            for await _ in session.store.revision.values() {
                // The archive first and at once (a message being sent shows as "sending" right away); the contact's
                // fingerprint after, since reading the vault waits while a send holds it.
                let conversation = session.store.find(username)
                let items = ChatItems.build(session.store.messages(username), firstUnread: firstUnread)
                guard let self, !Task.isCancelled else { return }
                let grew = items.count != self.items.count
                self.conversation = conversation
                self.items = items
                if grew { try? session.service.markRead(username) }
                if self.fingerprint == nil || conversation?.verified != self.verifiedWhenFingerprintRead {
                    self.verifiedWhenFingerprintRead = conversation?.verified
                    Task { [weak self] in
                        let fingerprint = try? await session.service.contacts()
                            .first { $0.username.caseInsensitiveCompare(username) == .orderedSame }?.fingerprint
                        self?.fingerprint = fingerprint
                    }
                }
            }
        })
        // Progress of uploads and downloads, read a few times a second while something moves.
        tasks.append(Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                let moving = Set(items.compactMap { item -> UUID? in
                    guard case .bubble(let bubble) = item, bubble.message.kind == .file,
                          bubble.message.status == .sending else { return nil }
                    return bubble.message.localId
                }).union(downloading)
                var next: [UUID: Double] = [:]
                for id in moving { if let value = session.service.progress(id)?.fraction { next[id] = value } }
                if next != progress { progress = next }
                try? await Task.sleep(for: .milliseconds(moving.isEmpty ? 500 : 120))
            }
        })
    }

    func stop() {
        for task in tasks { task.cancel() }
        tasks = []
    }

    func send(notify: @escaping @MainActor (String) -> Void) {
        let text = self.text.trimmingCharacters(in: .whitespacesAndNewlines)
        let files = drafts.files[key] ?? []
        if text.count > ChatService.maximumTextLength {
            notify(tr("ChatMessageTooLong", ChatService.maximumTextLength))
            return
        }
        guard !text.isEmpty || !files.isEmpty else { return }
        drafts.texts[key] = nil
        drafts.files[key] = nil
        let service = session.service, username = self.username
        session.chat.launch {
            do {
                if !files.isEmpty { _ = try await service.sendFiles(username, files.map(\.outgoing)) }
                if !text.isEmpty { _ = try await service.sendText(username, text) }
            } catch {
                let message = userFacingError(error)
                await MainActor.run { notify(message) }
            }
        }
    }

    func stage(_ files: [DraftFile]) {
        drafts.files[key, default: []].append(contentsOf: files)
    }

    func removeStaged(_ id: String) {
        let removed = drafts.files[key]?.filter { $0.id == id } ?? []
        drafts.files[key]?.removeAll { $0.id == id }
        for file in removed { try? FileManager.default.removeItem(at: file.url) }
    }

    func retry(_ id: UUID, notify: @escaping @MainActor (String) -> Void) {
        let service = session.service
        session.chat.launch {
            do { _ = try await service.retry(id) } catch {
                let message = userFacingError(error)
                await MainActor.run { notify(message) }
            }
        }
    }

    func download(_ id: UUID, notify: @escaping @MainActor (String) -> Void) {
        guard !downloading.contains(id) else { return }
        downloading.insert(id)
        let service = session.service
        session.chat.launch { [weak self] in
            var message: String
            do {
                _ = try await service.downloadAttachment(id)
                message = tr("AndroidSaved", "NOX")
            } catch {
                message = userFacingError(error)
            }
            await MainActor.run {
                self?.downloading.remove(id)
                notify(message)
            }
        }
    }

    func ignoreIdentity() { try? session.service.ignorePendingIdentity(username) }
    func clear() { try? session.store.clearConversation(username) }
    func delete() { try? session.store.deleteConversation(username) }
    func deleteMessage(_ id: UUID) { try? session.store.deleteMessage(id) }
}
