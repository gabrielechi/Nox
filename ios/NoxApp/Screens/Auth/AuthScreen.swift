import NoxCore
import SwiftUI

enum AuthStep: Int, Comparable {
    case server, username, signIn, register
    static func < (a: AuthStep, b: AuthStep) -> Bool { a.rawValue < b.rawValue }
}

enum AuthBusy { case connecting, checking, signingIn, registering }

/// Everything the sign-in screen shows: a plain value, so the screen can be drawn in a test.
struct AuthUiState: Equatable {
    var step = AuthStep.server
    var server = ""
    var serverUrl: String?
    var username = ""
    var password = ""
    var confirm = ""
    var remember = false
    var canRemember = false
    var hasSavedPassword = false
    var busy: AuthBusy?
    var error: String?
    var strength = 0
    var mismatch: Mismatch?
    var confirmReplace = false
    var archiveBlocked = false

    struct Mismatch: Equatable {
        var vaultFingerprint: String
        var serverFingerprint: String
    }

    var serverHost: String? { serverUrl.map { $0.components(separatedBy: "://").last ?? $0 } }
    var insecure: Bool { serverUrl?.lowercased().hasPrefix("http://") == true }
    var passwordValid: Bool { PasswordRules.isValid(password) }
    var confirmMismatch: Bool { !confirm.isEmpty && confirm != password }
}

struct AuthActions {
    var serverChanged: @MainActor (String) -> Void = { _ in }
    var usernameChanged: @MainActor (String) -> Void = { _ in }
    var passwordChanged: @MainActor (String) -> Void = { _ in }
    var confirmChanged: @MainActor (String) -> Void = { _ in }
    var rememberChanged: @MainActor (Bool) -> Void = { _ in }
    var connect: @MainActor () -> Void = {}
    var changeServer: @MainActor () -> Void = {}
    var submitUsername: @MainActor () -> Void = {}
    var signIn: @MainActor () -> Void = {}
    var unlockWithBiometrics: @MainActor () -> Void = {}
    var register: @MainActor () -> Void = {}
    var back: @MainActor () -> Void = {}
    var otherAccount: @MainActor () -> Void = {}
    var resolveMismatch: @MainActor (IdentityChoice) -> Void = { _ in }
    var confirmReplacement: @MainActor (Bool) -> Void = { _ in }
    var resolveArchive: @MainActor (Bool) -> Void = { _ in }
    var language: @MainActor () -> Void = {}
}

/// The sign-in screen: the owl, a card that changes with the step (server → username → sign in or registration),
/// and the dialogs of a difficult sign-in.
struct AuthScreen: View {
    let state: AuthUiState
    var actions = AuthActions()
    var language = Texts.italian
    @State private var previousStep = AuthStep.server
    @Environment(\.noxPalette) private var palette

    private var working: Bool { state.busy == .signingIn || state.busy == .registering }

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                HStack {
                    Spacer()
                    LanguagePill(language: language, action: actions.language)
                }
                .padding(.top, 8)
                Hero(compact: state.step != .server).padding(.top, 12)
                NoxCard(padding: 24, elevated: true) {
                    ZStack {
                        if working {
                            Unlocking(registering: state.busy == .registering).transition(.scale(scale: 0.94).combined(with: .opacity))
                        } else {
                            stepView.id(state.step)
                                .transition(.asymmetric(
                                    insertion: .move(edge: state.step >= previousStep ? .trailing : .leading).combined(with: .opacity),
                                    removal: .move(edge: state.step >= previousStep ? .leading : .trailing).combined(with: .opacity)))
                        }
                    }
                    .animation(NoxMotion.smooth, value: state.step)
                    .animation(NoxMotion.smooth, value: working)
                }
                .frame(maxWidth: 480)
                .padding(.top, 28)
                HStack(spacing: 6) {
                    NoxIcon.shieldCheck.view(14)
                    Text(tr("AndroidEncryptedFooter")).noxText(.labelSmall)
                }
                .foregroundStyle(palette.onSurfaceFaint)
                .padding(.vertical, 24)
            }
            .padding(.horizontal, 20)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(AuroraBackground(strength: 1.15))
        .onChange(of: state.step) { old, _ in previousStep = old }
        .sheet(isPresented: .constant(state.mismatch != nil && !state.confirmReplace)) {
            if let mismatch = state.mismatch { MismatchSheet(mismatch: mismatch, actions: actions) }
        }
        .alert(tr("NewIdentity"), isPresented: .constant(state.confirmReplace)) {
            Button(tr("CreateANewCryptographicIdentity"), role: .destructive) { actions.confirmReplacement(true) }
            Button(tr("Cancel"), role: .cancel) { actions.confirmReplacement(false) }
        } message: { Text(tr("ConfirmIdentityReplacement")) }
        .alert(tr("ChatArchiveBlockedTitle"), isPresented: .constant(state.archiveBlocked)) {
            Button(tr("ChatArchiveStartOver")) { actions.resolveArchive(true) }
            Button(tr("Cancel"), role: .cancel) { actions.resolveArchive(false) }
        } message: { Text(tr("AndroidArchiveBlockedText")) }
    }

    @ViewBuilder private var stepView: some View {
        switch state.step {
        case .server: ServerStep(state: state, actions: actions)
        case .username: UsernameStep(state: state, actions: actions)
        case .signIn: SignInStep(state: state, actions: actions)
        case .register: RegisterStep(state: state, actions: actions)
        }
    }
}

@MainActor private func binding(_ value: String, _ set: @escaping @MainActor (String) -> Void) -> Binding<String> {
    Binding(get: { value }, set: { set($0) })
}

private struct Hero: View {
    let compact: Bool
    @Environment(\.noxPalette) private var palette

    var body: some View {
        let size: CGFloat = compact ? 76 : 104
        VStack(spacing: 0) {
            ZStack {
                Circle().fill(RadialGradient(colors: [palette.primary.opacity(0.20), palette.secondary.opacity(0.08), .clear],
                                             center: .center, startRadius: 0, endRadius: size * 0.95))
                    .frame(width: size * 1.9, height: size * 1.9)
                Image("Owl").resizable().scaledToFit().frame(width: size, height: size).accessibilityHidden(true)
            }
            Text(verbatim: "NOX").noxText(NoxTextStyle(size: 34, lineHeight: 40, weight: 800, tracking: 0.22, relativeTo: .largeTitle))
                .foregroundStyle(palette.onSurface)
            if !compact {
                Text(tr("AndroidTagline")).noxText(.bodyMedium).foregroundStyle(palette.onSurfaceVariant)
                    .multilineTextAlignment(.center).frame(maxWidth: 300).padding(.top, 8)
                    .transition(.opacity)
            }
        }
        .animation(NoxMotion.smooth, value: compact)
    }
}

private struct LanguagePill: View {
    let language: String
    let action: () -> Void
    @Environment(\.noxPalette) private var palette

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                NoxIcon.languages.view(16).foregroundStyle(palette.onSurfaceVariant)
                Text(language.uppercased()).noxText(.labelMedium).foregroundStyle(palette.onSurface)
            }
            .padding(.horizontal, 12).padding(.vertical, 7)
            .background(Capsule().fill(palette.surfaceContainer.opacity(0.7)))
            .overlay(Capsule().strokeBorder(palette.outline.opacity(0.6)))
        }
        .buttonStyle(PressScaleStyle())
        .accessibilityLabel(tr("Language"))
    }
}

private struct StepTitle: View {
    let title: String
    var text: String?
    @Environment(\.noxPalette) private var palette

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).noxText(.headlineSmall).foregroundStyle(palette.onSurface).accessibilityAddTraits(.isHeader)
            if let text { Text(text).noxText(.bodyMedium).foregroundStyle(palette.onSurfaceVariant) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.bottom, 22)
    }
}

private struct ServerChip: View {
    let host: String
    let action: () -> Void
    @Environment(\.noxPalette) private var palette

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                NoxIcon.server.view(14).foregroundStyle(palette.primary)
                Text(host).noxText(.labelMedium).foregroundStyle(palette.onSurface).lineLimit(1)
                Text(tr("ChangeServer")).noxText(.labelMedium).foregroundStyle(palette.primary).lineLimit(1)
            }
            .padding(.leading, 10).padding(.trailing, 12).padding(.vertical, 6)
            .background(Capsule().fill(palette.surfaceContainerHigh))
        }
        .buttonStyle(PressScaleStyle())
    }
}

private func continueLabel(_ text: String) -> String {
    text.replacingOccurrences(of: "→", with: "").trimmingCharacters(in: .whitespaces)
}

private struct ServerStep: View {
    let state: AuthUiState
    let actions: AuthActions

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            StepTitle(title: tr("AndroidServerTitle"), text: tr("AndroidServerExplanation"))
            NoxTextField(text: binding(state.server, actions.serverChanged), label: tr("ServerAddress"),
                         placeholder: tr("AndroidServerHint"), icon: .globe, error: state.error, contentType: .URL,
                         keyboard: .URL, submitLabel: .go, onSubmit: actions.connect)
                .accessibilityIdentifier("server")
            PrimaryButton(title: tr("Connect"), icon: .arrowRight, loading: state.busy == .connecting, action: actions.connect)
                .padding(.top, 24)
                .accessibilityIdentifier("connect")
        }
    }
}

private struct UsernameStep: View {
    let state: AuthUiState
    let actions: AuthActions

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let host = state.serverHost { ServerChip(host: host, action: actions.changeServer).padding(.bottom, 18) }
            StepTitle(title: tr("AndroidAccountTitle"), text: tr("AndroidAccountExplanation"))
            NoxTextField(text: binding(state.username, actions.usernameChanged), label: tr("Username"), icon: .atSign,
                         error: state.error, contentType: .username, keyboard: .emailAddress, onSubmit: actions.submitUsername)
                .accessibilityIdentifier("username")
            if state.insecure {
                StatusBanner(text: tr("AndroidInsecureServer"), tone: .warning, icon: .alert).padding(.top, 14)
            }
            PrimaryButton(title: continueLabel(tr("Continue")), icon: .arrowRight, loading: state.busy == .checking,
                          action: actions.submitUsername)
                .padding(.top, 24)
                .accessibilityIdentifier("continue")
        }
    }
}

private struct SignInStep: View {
    let state: AuthUiState
    let actions: AuthActions
    @Environment(\.noxPalette) private var palette

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 14) {
                Avatar(username: state.username, size: 56)
                VStack(alignment: .leading, spacing: 6) {
                    Text(tr("AndroidWelcomeBack", state.username)).noxText(.titleLarge).foregroundStyle(palette.onSurface).lineLimit(2)
                }
            }
            .padding(.bottom, 14)
            if let host = state.serverHost { ServerChip(host: host, action: actions.changeServer).padding(.bottom, 18) }
            NoxTextField(text: binding(state.password, actions.passwordChanged), label: tr("Password"), icon: .key,
                         isPassword: true, error: state.error, contentType: .password, submitLabel: .done,
                         onSubmit: actions.signIn)
                .accessibilityIdentifier("password")
            if state.canRemember && !state.hasSavedPassword {
                Toggle(isOn: Binding(get: { state.remember }, set: { actions.rememberChanged($0) })) {
                    Text(tr("AndroidRememberPasswordBiometric")).noxText(.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                }
                .tint(palette.primary)
                .padding(.top, 12)
            }
            PrimaryButton(title: tr("SignIn"), icon: .lockOpen, action: actions.signIn).padding(.top, 22)
                .accessibilityIdentifier("signIn")
            if state.hasSavedPassword {
                SecondaryButton(title: tr("IosUnlockWithFaceID"), icon: .scanFace, tint: palette.primary,
                                action: actions.unlockWithBiometrics)
                    .padding(.top, 12)
            }
            TextAction(title: tr("AndroidUseAnotherAccount"), color: palette.onSurfaceVariant, action: actions.otherAccount)
                .frame(maxWidth: .infinity).padding(.top, 6)
        }
    }
}

private struct RegisterStep: View {
    let state: AuthUiState
    let actions: AuthActions
    @Environment(\.noxPalette) private var palette

    var body: some View {
        let password = state.password
        VStack(alignment: .leading, spacing: 0) {
            if let host = state.serverHost { ServerChip(host: host, action: actions.changeServer).padding(.bottom, 18) }
            StepTitle(title: tr("AndroidCreateAccountTitle", state.username), text: tr("AndroidCreateAccountExplanation"))
            NoxTextField(text: binding(password, actions.passwordChanged), label: tr("Password"), icon: .key,
                         isPassword: true, contentType: .newPassword)
                .accessibilityIdentifier("newPassword")
            StrengthMeter(level: state.strength).padding(.top, 14)
            FlowLayout(spacing: 8) {
                RuleChip(text: tr("AndroidRuleLength"), satisfied: password.count >= 12)
                RuleChip(text: tr("AndroidRuleUpper"), satisfied: password.contains { ("A"..."Z").contains($0) })
                RuleChip(text: tr("AndroidRuleLower"), satisfied: password.contains { ("a"..."z").contains($0) })
                RuleChip(text: tr("AndroidRuleDigit"), satisfied: password.contains { ("0"..."9").contains($0) })
                RuleChip(text: tr("AndroidRuleSpecial"), satisfied: !password.isEmpty && !password.allSatisfy { $0.isLetter || $0.isNumber })
            }
            .padding(.top, 12)
            NoxTextField(text: binding(state.confirm, actions.confirmChanged), label: tr("ConfirmPassword"), icon: .keySquare,
                         isPassword: true, error: state.error ?? (state.confirmMismatch ? tr("PasswordsDoNotMatch") : nil),
                         contentType: .newPassword, submitLabel: .done, onSubmit: actions.register)
                .padding(.top, 18)
                .accessibilityIdentifier("confirmPassword")
            PrimaryButton(title: tr("Register"), icon: .userPlus, enabled: state.passwordValid && state.confirm == password,
                          action: actions.register)
                .padding(.top, 24)
                .accessibilityIdentifier("register")
            TextAction(title: tr("AndroidUseAnotherAccount"), color: palette.onSurfaceVariant, action: actions.back)
                .frame(maxWidth: .infinity).padding(.top, 6)
        }
    }
}

/// Four segments filling with the zxcvbn level, in the desktop colors.
struct StrengthMeter: View {
    let level: Int
    @Environment(\.noxPalette) private var palette

    var body: some View {
        let color = palette.strength[min(max(level - 1, 0), 3)]
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 6) {
                ForEach(1...4, id: \.self) { index in
                    Capsule().fill(level >= index ? color : palette.surfaceContainerHigh).frame(height: 6)
                }
            }
            Text(level == 0 ? tr("PasswordStrength") : tr("StrengthResult", tr(Self.labelKey(level))))
                .noxText(.labelMedium).foregroundStyle(level == 0 ? palette.onSurfaceFaint : color)
        }
        .animation(NoxMotion.gentle, value: level)
        .accessibilityElement(children: .combine)
    }

    static func labelKey(_ level: Int) -> String {
        switch level {
        case 1: "StrengthWeak"
        case 2: "StrengthFair"
        case 3: "StrengthGood"
        default: "StrengthStrong"
        }
    }
}

private struct RuleChip: View {
    let text: String
    let satisfied: Bool
    @Environment(\.noxPalette) private var palette

    var body: some View {
        HStack(spacing: 5) {
            (satisfied ? NoxIcon.check : NoxIcon.plus).view(13).contentTransition(.symbolEffect(.replace))
            Text(text).noxText(.labelMedium)
        }
        .foregroundStyle(satisfied ? palette.primary : palette.onSurfaceVariant)
        .padding(.horizontal, 10).padding(.vertical, 6)
        .background(Capsule().fill(satisfied ? palette.primary.opacity(0.16) : palette.surfaceContainerHigh))
        .animation(NoxMotion.bouncy, value: satisfied)
    }
}

/// Shown while Argon2id unlocks the vault: a shield with rings that breathe.
private struct Unlocking: View {
    let registering: Bool
    @Environment(\.noxPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        VStack(spacing: 0) {
            TimelineView(.animation(paused: reduceMotion)) { context in
                let t = context.date.timeIntervalSinceReferenceDate
                let pulse = (t / 1.8).truncatingRemainder(dividingBy: 1)
                let breathe = 0.98 + 0.06 * sin(t / 0.9 * .pi)
                ZStack {
                    ForEach(0..<3, id: \.self) { ring in
                        let progress = (pulse + Double(ring) / 3).truncatingRemainder(dividingBy: 1)
                        Circle().stroke(palette.primary.opacity((1 - progress) * 0.45), lineWidth: 2)
                            .frame(width: 132 * (0.42 + 0.58 * progress), height: 132 * (0.42 + 0.58 * progress))
                    }
                    Circle().fill(LinearGradient(colors: [palette.outgoingStart, palette.outgoingEnd],
                                                 startPoint: .topLeading, endPoint: .bottomTrailing))
                        .frame(width: 64, height: 64)
                        .overlay { NoxIcon.shieldCheck.view(30).foregroundStyle(palette.onOutgoing) }
                        .scaleEffect(reduceMotion ? 1 : breathe)
                }
                .frame(width: 132, height: 132)
            }
            Text(tr(registering ? "AndroidRegisteringTitle" : "AndroidSigningInTitle")).noxText(.titleLarge)
                .foregroundStyle(palette.onSurface).padding(.top, 18)
            Text(tr(registering ? "AndroidPreparingKeys" : "AndroidDerivingKeys")).noxText(.bodyMedium)
                .foregroundStyle(palette.onSurfaceVariant).multilineTextAlignment(.center).padding(.top, 6)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 18)
    }
}

/// The identity published on the server is not the one of the vault: two fingerprints and three choices.
private struct MismatchSheet: View {
    let mismatch: AuthUiState.Mismatch
    let actions: AuthActions
    @Environment(\.noxPalette) private var palette

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 12) {
                    Circle().fill(palette.error.opacity(0.18)).frame(width: 40, height: 40)
                        .overlay { NoxIcon.shieldAlert.view(22).foregroundStyle(palette.error) }
                    Text(tr("PossibleMITMAttack")).noxText(.titleLarge).foregroundStyle(palette.onSurface)
                }
                Text(tr("OwnIdentityMismatch") + "\n\n" + tr("RecoveryExplanation")).noxText(.bodyMedium)
                    .foregroundStyle(palette.onSurfaceVariant).padding(.top, 14)
                Text(tr("AndroidVaultFingerprint")).noxText(.labelMedium).foregroundStyle(palette.onSurfaceVariant).padding(.top, 18)
                FingerprintBlock(fingerprint: mismatch.vaultFingerprint).padding(.top, 6)
                Text(tr("AndroidServerFingerprint")).noxText(.labelMedium).foregroundStyle(palette.error).padding(.top, 12)
                FingerprintBlock(fingerprint: mismatch.serverFingerprint).padding(.top, 6)
                PrimaryButton(title: tr("RestoreFromVault"), icon: .history) { actions.resolveMismatch(.restoreFromVault) }
                    .padding(.top, 20)
                SecondaryButton(title: tr("NewIdentity"), icon: .sparkles) { actions.resolveMismatch(.createNewIdentity) }
                    .padding(.top, 10)
                TextAction(title: tr("CancelSignIn"), color: palette.onSurfaceVariant) { actions.resolveMismatch(.cancel) }
                    .frame(maxWidth: .infinity).padding(.top, 4)
            }
            .padding(24)
        }
        .background(palette.surface.ignoresSafeArea())
        .interactiveDismissDisabled()
        .presentationDragIndicator(.hidden)
    }
}

/// Lays out its children in rows, wrapping when a row is full.
struct FlowLayout: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let rows = arrange(proposal.width ?? .infinity, subviews)
        let height = rows.map(\.height).reduce(0, +) + spacing * CGFloat(max(rows.count - 1, 0))
        return CGSize(width: proposal.width ?? rows.map(\.width).max() ?? 0, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for row in arrange(bounds.width, subviews) {
            var x = bounds.minX
            for index in row.indices {
                let size = subviews[index].sizeThatFits(.unspecified)
                subviews[index].place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(size))
                x += size.width + spacing
            }
            y += row.height + spacing
        }
    }

    private struct Row { var indices: [Int] = []; var width: CGFloat = 0; var height: CGFloat = 0 }

    private func arrange(_ maxWidth: CGFloat, _ subviews: Subviews) -> [Row] {
        var rows = [Row()]
        for index in subviews.indices {
            let size = subviews[index].sizeThatFits(.unspecified)
            if !rows[rows.count - 1].indices.isEmpty && rows[rows.count - 1].width + spacing + size.width > maxWidth {
                rows.append(Row())
            }
            var row = rows[rows.count - 1]
            row.width += (row.indices.isEmpty ? 0 : spacing) + size.width
            row.height = max(row.height, size.height)
            row.indices.append(index)
            rows[rows.count - 1] = row
        }
        return rows
    }
}
