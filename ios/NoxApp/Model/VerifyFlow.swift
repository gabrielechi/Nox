import Foundation
import NoxCore
import Observation

/// The fingerprint check of NOX: the fingerprint is shown with its last 4 characters hidden, the user types them as
/// read by the other person, and only a match trusts the keys. Used by "New chat" and by "Verify" in a conversation.
@MainActor @Observable
final class VerifyFlow {
    private let service: ChatService
    var username = ""
    private(set) var state = VerifyUiState()
    @ObservationIgnored private var check: RecipientCheck?

    init(service: ChatService) { self.service = service }

    /// "New chat": checks the keys of `username`; a trusted contact opens at once through `open`.
    func start(open: @escaping @MainActor (String) -> Void) {
        let name = username.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty, !state.busy else { return }
        if service.isSelf(name) {
            if let conversation = try? service.openConversation(name, verified: true) { open(conversation.username) }
            return
        }
        run { [self] in
            let check = try await service.checkRecipient(name)
            if case .trusted = check.trust {
                open(try await service.startChat(check).username)
            } else {
                show(check)
            }
        }
    }

    /// "Verify" in the conversation with `name`.
    func load(_ name: String) {
        run { [self] in
            switch try await service.verification(name) {
            case .pendingIdentity(let fingerprint): show(VerifyTarget(username: name, fingerprint: fingerprint, kind: .pendingIdentity))
            case .firstContact(let fingerprint): show(VerifyTarget(username: name, fingerprint: fingerprint, kind: .firstContact))
            case .trustedContact(let fingerprint): show(VerifyTarget(username: name, fingerprint: fingerprint, kind: .trusted))
            case .fromServer: show(try await service.checkRecipient(name))
            case .none: break
            }
        }
    }

    func codeChanged(_ value: String, done: @escaping @MainActor (String) -> Void) {
        guard !state.success else { return }
        state.code = value
        state.codeError = false
        guard value.count >= 4 else {
            state.error = nil
            return
        }
        guard let target = state.target else { return }
        guard fingerprintEndMatches(target.fingerprint, value) else {
            state.codeError = true
            state.error = tr("TheCharactersDoNotMatchCheck")
            return
        }
        state.success = true
        let check = self.check
        run { [self] in
            try await Task.sleep(for: .milliseconds(650))
            if let check {
                _ = try await service.startChat(check)
            } else {
                switch target.kind {
                case .pendingIdentity: try await service.acceptPendingIdentity(target.username)
                case .firstContact: try await service.acceptUnverifiedIdentity(target.username)
                default: try service.markVerified(target.username)
                }
            }
            done(target.username)
        }
    }

    /// "Ignore" of a changed identity: the held messages are discarded.
    func ignore(done: () -> Void) {
        guard let target = state.target else { return }
        try? service.ignorePendingIdentity(target.username)
        done()
    }

    func reset() {
        state = VerifyUiState()
        check = nil
    }

    private func show(_ check: RecipientCheck) {
        let kind: VerifyKind = switch check.trust {
        case .firstUse: .firstUse
        case .keysChanged: .keysChanged
        case .trusted: .trusted
        }
        show(VerifyTarget(username: check.username, fingerprint: check.fingerprint, kind: kind))
        self.check = check
    }

    private func show(_ target: VerifyTarget) {
        check = nil
        state = VerifyUiState(target: target)
    }

    private func run(_ block: @escaping @MainActor () async throws -> Void) {
        state.busy = true
        state.error = nil
        Task { [self] in
            defer { state.busy = false }
            do {
                try await block()
            } catch {
                state.error = userFacingError(error)
                state.success = false
            }
        }
    }
}
