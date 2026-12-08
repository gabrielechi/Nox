import NoxCore
import SwiftUI

/// Why the fingerprint is being compared: it decides the texts and what "Verify" does.
enum VerifyKind: Equatable {
    /// A new contact (the keys come from the server).
    case firstUse
    /// A trusted contact whose keys on the server changed.
    case keysChanged
    /// A trusted contact wrote with other keys: messages held.
    case pendingIdentity
    /// Someone not trusted wrote first.
    case firstContact
    /// Already trusted: comparing again.
    case trusted
}

struct VerifyTarget: Equatable {
    var username: String
    var fingerprint: String
    var kind: VerifyKind
}

/// The state of a fingerprint check: the fingerprint is shown with its last 4 characters hidden, the user types them
/// as read by the other person, and only a match trusts the keys.
struct VerifyUiState: Equatable {
    var target: VerifyTarget?
    var code = ""
    var error: String?
    var codeError = false
    var success = false
    var busy = false
}

/// The comparison itself: who, why, the masked fingerprint and the four boxes.
struct VerifyContent: View {
    let target: VerifyTarget
    @Binding var code: String
    var error: String?
    var codeError = false
    var success = false
    var autoFocus = true
    var onDone: () -> Void = {}
    var onIgnore: (() -> Void)?
    @Environment(\.noxPalette) private var palette

    private var changed: Bool { target.kind == .keysChanged || target.kind == .pendingIdentity }

    private var explanation: String {
        switch target.kind {
        case .firstUse: tr("ThisIsTheFirstTimeYou", target.username) + " " + tr("CompareTheFingerprintWithTheRecipient")
        case .keysChanged, .pendingIdentity: tr("VerifyTheNewFingerprintWithThe")
        case .firstContact: tr("ChatUnverifiedSenderBanner", target.username)
        case .trusted: tr("ChatVerifyFingerprintMessage", target.username)
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            Avatar(username: target.username, size: 72, fingerprint: target.fingerprint, verified: success)
                .padding(.bottom, 12)
            Text(target.username).noxText(.headlineSmall).foregroundStyle(palette.onSurface).padding(.bottom, 8)
            Chip(text: changed ? tr("NewFingerprintDetected") : tr("AndroidVerifyTitle"),
                 icon: changed ? .shieldAlert : .fingerprint,
                 color: changed ? palette.tertiary : palette.primary)
                .padding(.bottom, 14)
            Text(explanation).noxText(.bodyMedium).foregroundStyle(palette.onSurfaceVariant)
                .multilineTextAlignment(.center).padding(.bottom, 18)
            FingerprintBlock(fingerprint: target.fingerprint, masked: !success).padding(.bottom, 20)
            Text(tr("EnterTheLast4CharactersProvided")).noxText(.labelLarge).foregroundStyle(palette.onSurface)
                .multilineTextAlignment(.center).padding(.bottom, 12)
            CodeInput(value: $code, error: codeError, success: success, autoFocus: autoFocus, onDone: onDone)
            if let error {
                Text(error).noxText(.bodySmall).foregroundStyle(palette.error).multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity).padding(.top, 10)
                    .transition(.opacity.combined(with: .move(edge: .top)))
            }
            HStack(alignment: .top, spacing: 8) {
                NoxIcon.info.view(16).foregroundStyle(palette.onSurfaceFaint)
                Text(tr("AndroidFingerprintHowTo")).noxText(.bodySmall).foregroundStyle(palette.onSurfaceFaint)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.top, 14)
            if let onIgnore {
                TextAction(title: tr("ChatIgnore"), icon: .trash, color: palette.error, action: onIgnore).padding(.top, 8)
            }
        }
        .animation(NoxMotion.smooth, value: error)
    }
}

struct NewChatActions {
    var usernameChanged: @MainActor (String) -> Void = { _ in }
    var start: @MainActor () -> Void = {}
    var yourDevices: @MainActor () -> Void = {}
    var codeChanged: @MainActor (String) -> Void = { _ in }
}

/// "New chat": the username, then (for someone not yet trusted) the fingerprint check. Shown as a sheet.
struct NewChatSheet: View {
    let username: String
    let state: VerifyUiState
    var actions = NewChatActions()
    @FocusState private var focused: Bool
    @Environment(\.noxPalette) private var palette

    var body: some View {
        ScrollView {
            Group {
                if let target = state.target {
                    VerifyContent(target: target, code: Binding(get: { state.code }, set: { actions.codeChanged($0) }),
                                  error: state.error, codeError: state.codeError, success: state.success)
                        .transition(.asymmetric(insertion: .move(edge: .trailing).combined(with: .opacity),
                                                removal: .move(edge: .leading).combined(with: .opacity)))
                } else {
                    form.transition(.asymmetric(insertion: .move(edge: .leading).combined(with: .opacity),
                                                removal: .move(edge: .leading).combined(with: .opacity)))
                }
            }
            .padding(.horizontal, 24).padding(.top, 28).padding(.bottom, 24)
        }
        .scrollBounceBehavior(.basedOnSize)
        .animation(NoxMotion.smooth, value: state.target)
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.surfaceContainerLow)
        .presentationCornerRadius(NoxRadius.extraLarge)
    }

    private var form: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(tr("ChatNew")).noxText(.headlineSmall).foregroundStyle(palette.onSurface).padding(.bottom, 6)
            Text(tr("ChatNewExplanation")).noxText(.bodyMedium).foregroundStyle(palette.onSurfaceVariant).padding(.bottom, 20)
            NoxTextField(text: Binding(get: { username }, set: { actions.usernameChanged($0.trimmingCharacters(in: .whitespaces)) }),
                         label: tr("Username"), icon: .atSign, error: state.error, contentType: .username,
                         keyboard: .emailAddress, submitLabel: .go, onSubmit: { actions.start() }, focus: $focused)
                .accessibilityIdentifier("newChatUsername")
                .padding(.bottom, 12)
            TextAction(title: tr("ChatYourDevicesOnly"), icon: .smartphone, color: palette.secondary) { actions.yourDevices() }
                .accessibilityIdentifier("yourDevices")
                .padding(.bottom, 16)
            PrimaryButton(title: tr("ChatStart"), icon: .shieldCheck,
                          enabled: !username.trimmingCharacters(in: .whitespaces).isEmpty, loading: state.busy) { actions.start() }
        }
        .onAppear { focused = true }
    }
}

/// "Verify" in a conversation: a loader while the keys are fetched, then the comparison.
struct VerifySheet: View {
    let state: VerifyUiState
    var codeChanged: @MainActor (String) -> Void = { _ in }
    var ignore: @MainActor () -> Void = {}
    @Environment(\.noxPalette) private var palette

    var body: some View {
        ScrollView {
            Group {
                if let target = state.target {
                    VerifyContent(target: target, code: Binding(get: { state.code }, set: { codeChanged($0) }),
                                  error: state.error, codeError: state.codeError, success: state.success,
                                  onIgnore: target.kind == .pendingIdentity ? ({ ignore() } as () -> Void) : nil)
                } else {
                    VStack {
                        if let error = state.error {
                            Text(error).noxText(.bodyMedium).foregroundStyle(palette.error).multilineTextAlignment(.center)
                        } else {
                            LoadingDots(color: palette.primary)
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: 260)
                }
            }
            .padding(.horizontal, 24).padding(.top, 28).padding(.bottom, 24)
        }
        .scrollBounceBehavior(.basedOnSize)
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.surfaceContainerLow)
        .presentationCornerRadius(NoxRadius.extraLarge)
    }
}
