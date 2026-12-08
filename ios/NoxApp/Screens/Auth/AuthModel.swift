import Foundation
import NoxCore
import Observation

/// Sign-in and registration, as on the desktop: server → username → password (or a new account). The work outlives
/// the screen change, so the biometric prompt that saves the password after signing in is not cut short.
@MainActor @Observable
final class AuthModel {
    private(set) var state: AuthUiState
    private let sessions: SessionManager
    @ObservationIgnored private var job: Task<Void, Never>?
    @ObservationIgnored private var strengthJob: Task<Void, Never>?
    @ObservationIgnored private var mismatchAnswer: CheckedContinuation<IdentityChoice, Never>?
    @ObservationIgnored private var archiveAnswer: CheckedContinuation<Bool, Never>?

    init(sessions: SessionManager) {
        self.sessions = sessions
        let settings = sessions.settings
        let canRemember = Biometrics.canUseBiometrics
        if let server = settings.serverUrl, let username = settings.username {
            state = AuthUiState(step: .signIn, server: Self.displayServer(server), serverUrl: server, username: username,
                                canRemember: canRemember,
                                hasSavedPassword: sessions.savedPasswords.has(server, username))
        } else {
            state = AuthUiState(server: settings.serverUrl.map(Self.displayServer) ?? "", canRemember: canRemember)
        }
    }

    /// The server address as the user typed it, without "https://".
    static func displayServer(_ url: String) -> String {
        (url.lowercased().hasPrefix("https://") ? String(url.dropFirst(8)) : url).lowercased()
    }

    var actions: AuthActions {
        AuthActions(
            serverChanged: { [weak self] value in self?.edit { $0.server = value.trimmingCharacters(in: .whitespaces) } },
            usernameChanged: { [weak self] value in self?.edit { $0.username = value.trimmingCharacters(in: .whitespaces) } },
            passwordChanged: { [weak self] in self?.passwordChanged($0) },
            confirmChanged: { [weak self] value in self?.edit { $0.confirm = value } },
            rememberChanged: { [weak self] value in self?.state.remember = value },
            connect: { [weak self] in self?.connect() },
            changeServer: { [weak self] in self?.changeServer() },
            submitUsername: { [weak self] in self?.submitUsername() },
            signIn: { [weak self] in self?.signIn() },
            unlockWithBiometrics: { [weak self] in self?.unlockWithBiometrics() },
            register: { [weak self] in self?.register() },
            back: { [weak self] in self?.back() },
            otherAccount: { [weak self] in self?.otherAccount() },
            resolveMismatch: { [weak self] in self?.resolveMismatch($0) },
            confirmReplacement: { [weak self] in self?.confirmReplacement($0) },
            resolveArchive: { [weak self] in self?.resolveArchive($0) },
            language: { [weak self] in self?.toggleLanguage() })
    }

    /// A text field changed: store the value and clear the error.
    private func edit(_ change: (inout AuthUiState) -> Void) {
        change(&state)
        state.error = nil
    }

    private func passwordChanged(_ value: String) {
        state.password = value
        state.error = nil
        guard state.step == .register else { return }
        let username = state.username
        strengthJob?.cancel()
        strengthJob = Task { [weak self] in
            let level = await PasswordStrength.shared.level(value, username: username)
            guard let self, !Task.isCancelled, state.password == value else { return }
            state.strength = level
        }
    }

    private func toggleLanguage() {
        var values = sessions.settings.values
        values.language = values.language == Texts.italian ? Texts.english : Texts.italian
        sessions.settings.update(values)
    }

    private func connect() {
        work(.connecting) { [self] in
            let typed = state.server.trimmingCharacters(in: .whitespaces)
            if typed.isEmpty { throw NoxError.localized("ServerAddressIsRequired") }
            let url = typed.contains("://") ? typed : "https://\(typed)"
            let normalized = try await sessions.accounts.connect(url)
            state.serverUrl = normalized
            state.step = .username
        }
    }

    private func submitUsername() {
        work(.checking) { [self] in
            let username = state.username.trimmingCharacters(in: .whitespaces)
            if username.isEmpty { throw NoxError.localized("UsernameIsRequired") }
            let exists = try await sessions.accounts.usernameExists(username)
            guard let server = state.serverUrl else { return }
            state.step = exists ? .signIn : .register
            state.password = ""
            state.confirm = ""
            state.strength = 0
            state.hasSavedPassword = exists && sessions.savedPasswords.has(server, username)
        }
    }

    private func signIn() {
        let password = state.password
        if password.isEmpty {
            state.error = tr("PasswordIsRequired")
            return
        }
        work(.signingIn) { [self] in try await signIn(with: password, saved: false) }
    }

    private func unlockWithBiometrics() {
        guard let server = state.serverUrl, state.busy == nil else { return }
        let username = state.username
        job?.cancel()
        job = Task { [self] in
            let result = await sessions.savedPasswords.read(server, username, reason: tr("AndroidBiometricPromptSubtitle", username))
            switch result {
            case .cancelled: return
            case .invalidated:
                state.hasSavedPassword = false
                state.error = tr("AndroidBiometricChanged")
            case .password(let password):
                state.busy = .signingIn
                state.error = nil
                defer { state.busy = nil }
                do {
                    try await signIn(with: password, saved: true)
                } catch {
                    // A password changed on another device no longer opens the vault: forget it here.
                    if (error as? ApiError)?.isUnauthorized == true {
                        sessions.savedPasswords.forget(server, username)
                        state.hasSavedPassword = false
                    }
                    state.error = userFacingError(error)
                }
            }
        }
    }

    private func register() {
        let current = state
        if !current.passwordValid {
            state.error = tr("StillNeeded", PasswordRules.missing(current.password).joined(separator: ", "))
        } else if current.confirm != current.password {
            state.error = tr("PasswordsDoNotMatch")
        } else if let server = current.serverUrl {
            work(.registering) { [self] in
                try await sessions.accounts.register(serverUrl: server, username: current.username, password: current.password)
                state.busy = .signingIn
                try await signIn(with: current.password, saved: false)
            }
        }
    }

    private func signIn(with password: String, saved: Bool) async throws {
        guard let server = state.serverUrl else { return }
        let username = state.username
        let remember = state.remember && !saved && state.canRemember
        try await sessions.signIn(
            serverUrl: server, username: username, password: password,
            resolveMismatch: { [weak self] mismatch in
                guard let self else { return .cancel }
                return await self.askMismatch(mismatch)
            },
            confirmNewArchive: { [weak self] in await self?.askArchive() ?? false })
        state.password = ""
        state.confirm = ""
        if remember {
            do { try sessions.savedPasswords.save(server, username, password: password) } catch {
                sessions.show(tr("IosPasswordNotSaved", userFacingError(error)))
            }
        }
    }

    private func askMismatch(_ mismatch: IdentityMismatch) async -> IdentityChoice {
        let choice = await withCheckedContinuation { continuation in
            mismatchAnswer = continuation
            state.mismatch = AuthUiState.Mismatch(vaultFingerprint: mismatch.vaultFingerprint,
                                                  serverFingerprint: mismatch.serverFingerprint)
        }
        state.mismatch = nil
        state.confirmReplace = false
        return choice
    }

    private func askArchive() async -> Bool {
        let answer = await withCheckedContinuation { continuation in
            archiveAnswer = continuation
            state.archiveBlocked = true
        }
        state.archiveBlocked = false
        return answer
    }

    private func back() {
        job?.cancel()
        switch state.step {
        case .server: break
        case .username:
            state.step = .server
            state.error = nil
        case .signIn, .register:
            state.step = .username
            state.password = ""
            state.confirm = ""
            state.error = nil
            state.busy = nil
        }
    }

    private func changeServer() {
        job?.cancel()
        state.step = .server
        state.password = ""
        state.confirm = ""
        state.error = nil
        state.busy = nil
    }

    private func otherAccount() {
        job?.cancel()
        state.step = .username
        state.username = ""
        state.password = ""
        state.error = nil
        state.busy = nil
        state.hasSavedPassword = false
    }

    private func resolveMismatch(_ choice: IdentityChoice) {
        if case .createNewIdentity = choice {
            state.confirmReplace = true
        } else {
            mismatchAnswer?.resume(returning: choice)
            mismatchAnswer = nil
        }
    }

    private func confirmReplacement(_ confirmed: Bool) {
        if confirmed {
            mismatchAnswer?.resume(returning: .createNewIdentity)
            mismatchAnswer = nil
        } else {
            state.confirmReplace = false
        }
    }

    private func resolveArchive(_ startOver: Bool) {
        archiveAnswer?.resume(returning: startOver)
        archiveAnswer = nil
    }

    private func work(_ busy: AuthBusy, _ block: @escaping @MainActor () async throws -> Void) {
        guard state.busy == nil else { return }
        job?.cancel()
        state.busy = busy
        state.error = nil
        job = Task { [self] in
            defer { state.busy = nil }
            do {
                try await block()
            } catch is CancellationError {
            } catch {
                state.error = userFacingError(error)
            }
        }
    }
}
