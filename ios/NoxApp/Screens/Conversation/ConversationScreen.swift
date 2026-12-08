import NoxCore
import SwiftUI

/// A file chosen for the next message, waiting above the composer.
struct StagedFile: Identifiable, Equatable {
    var id: String
    var name: String
    var size: Int64
}

struct ConversationUiState: Equatable {
    var username: String
    var title: String
    var isSelf = false
    var verified = false
    var fingerprint: String?
    var banner: ConversationBanner?
    var canWrite = true
    var items: [ChatItem] = []
    var progress: [UUID: Double] = [:]
    var staged: [StagedFile] = []
}

struct ConversationActions {
    var verify: () -> Void = {}
    var ignoreIdentity: () -> Void = {}
    var send: (String) -> Void = { _ in }
    var pickMedia: () -> Void = {}
    var pickFiles: () -> Void = {}
    var removeStaged: (StagedFile) -> Void = { _ in }
    var clear: () -> Void = {}
    var delete: () -> Void = {}
    var bubbles = BubbleActions()
}

/// A conversation: header with the contact and the verification state, banner, messages anchored at the bottom and
/// the composer (or "verify to reply"). The composer sits in the bottom safe area inset, so the keyboard pushes it
/// and the last message stays visible above both.
struct ConversationScreen: View {
    let state: ConversationUiState
    var actions = ConversationActions()
    @Binding var text: String
    @State private var atBottom = true
    @State private var position = ScrollPosition(edge: .bottom)
    @Environment(\.noxPalette) private var palette

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                ForEach(state.items) { item in row(item) }
            }
            .padding(.vertical, 8)
            .scrollTargetLayout()
        }
        .scrollPosition($position)
        .defaultScrollAnchor(.bottom)
        .scrollDismissesKeyboard(.interactively)
        .onScrollGeometryChange(for: Bool.self) { geometry in
            // At the bottom when the last 80 pt are in view, or when everything fits: a short conversation anchored
            // at the bottom sits at a negative offset, which the first test alone reads as "scrolled up".
            let insets = geometry.contentInsets.top + geometry.contentInsets.bottom
            let fits = geometry.contentSize.height <= geometry.containerSize.height - insets
            return fits || geometry.contentOffset.y + geometry.containerSize.height - geometry.contentInsets.bottom
                >= geometry.contentSize.height - 80
        } action: { _, value in atBottom = value }
        .overlay {
            if state.items.isEmpty {
                EmptyState(icon: state.isSelf ? .smartphone : .shieldCheck,
                           title: state.isSelf ? tr("ChatYourDevicesOnly") : state.title,
                           text: state.isSelf ? tr("ChatEmptySelf") : tr("ChatEmpty", state.title))
            }
        }
        .safeAreaInset(edge: .top, spacing: 0) {
            if let banner = state.banner {
                BannerView(banner: banner, name: state.title, actions: actions)
                    .padding(.horizontal, 12).padding(.vertical, 4)
                    .background(palette.background)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            // The arrow hangs just above whatever bar is at the bottom (composer or the taller "verify to reply"
            // box), so it never covers the bar's text.
            bottomBar.overlay(alignment: .topTrailing) {
                if !atBottom {
                    IconCircleButton(icon: .arrowDown, label: tr("AndroidScrollToBottom"), container: palette.surfaceContainerHighest) {
                        withAnimation(NoxMotion.smooth) { position.scrollTo(edge: .bottom) }
                    }
                    .shadow(color: .black.opacity(0.25), radius: 12, y: 4)
                    .padding(.trailing, 16)
                    .offset(y: -(44 + 12))
                    .transition(.scale.combined(with: .opacity))
                }
            }
        }
        .animation(NoxMotion.bouncy, value: atBottom)
        .animation(NoxMotion.smooth, value: state.banner)
        .background(palette.background.ignoresSafeArea())
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(palette.background.opacity(barAlpha), for: .navigationBar)
        .toolbarBackgroundVisibility(.visible, for: .navigationBar)
        .toolbar { toolbar }
    }

    @ViewBuilder private func row(_ item: ChatItem) -> some View {
        switch item {
        case .bubble(let bubble):
            MessageBubble(item: bubble, progress: state.progress[bubble.message.localId], actions: actions.bubbles)
                .padding(.bottom, bubble.last ? 6 : 0)
                .id(item.id)
                .transition(.asymmetric(insertion: .move(edge: .bottom).combined(with: .opacity), removal: .opacity))
        case .day(let label, _): DayRow(label: label)
        case .notice(_, let text, _): NoticeRow(text: text)
        case .unreadMarker(let count): UnreadRow(count: count)
        }
    }

    @ViewBuilder private var bottomBar: some View {
        Group {
            if state.canWrite {
                Composer(text: $text, staged: state.staged, actions: actions) {
                    withAnimation(NoxMotion.smooth) { position.scrollTo(edge: .bottom) }
                }
            } else {
                VerifyToReply(text: state.banner == .identityChanged ? tr("AndroidIdentityChangedReply") : tr("AndroidVerifyToReply"),
                              actionLabel: state.banner == .identityChanged ? tr("ChatVerifyAndAccept") : tr("ChatVerify"),
                              onVerify: actions.verify)
            }
        }
        .background(LinearGradient(colors: [.clear, palette.background.opacity(0.9), palette.background],
                                   startPoint: .top, endPoint: .bottom).ignoresSafeArea())
    }

    @ToolbarContentBuilder private var toolbar: some ToolbarContent {
        ToolbarItem(placement: .topBarLeading) {
            Button(action: actions.verify) {
                HStack(spacing: 10) {
                    Avatar(username: state.username, size: 38, fingerprint: state.fingerprint,
                           verified: state.verified && !state.isSelf)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(state.isSelf ? tr("ChatYourselfName", state.title) : state.title)
                            .noxText(.titleMedium).foregroundStyle(palette.onSurface).lineLimit(1)
                        statusLine
                    }
                    .frame(maxWidth: 210, alignment: .leading)
                }
                // A leading bar item is offered only its compressed width: ask for the ideal one (the name and the
                // status line, at most 210 pt, beyond which the name truncates) so it is not squeezed to "…".
                .fixedSize()
            }
            .buttonStyle(PressScaleStyle(scale: 0.97))
            .disabled(state.isSelf)
            .accessibilityElement(children: .combine)
        }
        .sharedBackgroundVisibility(.hidden)
        ToolbarItemGroup(placement: .topBarTrailing) {
            if !state.isSelf {
                Button(action: actions.verify) { NoxIcon.fingerprint.view(22) }
                    .accessibilityLabel(tr("ChatVerify"))
            }
            Menu {
                if !state.isSelf {
                    Button(tr("ChatVerifyFingerprint"), systemImage: "touchid", action: actions.verify)
                }
                Button(tr("ChatClear"), systemImage: "clock.arrow.circlepath", action: actions.clear)
                Button(tr("ChatDelete"), systemImage: "trash", role: .destructive, action: actions.delete)
            } label: {
                NoxIcon.more.view(22)
            }
            .accessibilityLabel(tr("ChatMoreActions"))
        }
    }

    private var statusLine: some View {
        let (label, tint, icon): (String, Color, NoxIcon) =
            if state.isSelf { (tr("ChatYourDevicesOnly"), palette.secondary, .smartphone) }
            else if state.banner == .identityChanged { (tr("ChatIdentityChangedShort"), palette.error, .shieldAlert) }
            else if state.verified && state.banner == nil { (tr("ChatVerified"), palette.primary, .shieldCheck) }
            else { (tr("ChatNotVerified"), palette.tertiary, .shield) }
        return HStack(spacing: 4) {
            icon.view(13)
            Text(label).noxText(.labelMedium).lineLimit(1)
        }
        .foregroundStyle(tint)
    }
}

private struct BannerView: View {
    let banner: ConversationBanner
    let name: String
    let actions: ConversationActions
    @Environment(\.noxPalette) private var palette

    var body: some View {
        switch banner {
        case .identityChanged:
            StatusBanner(text: tr("ChatIdentityChangedBanner", name), tone: .danger, icon: .shieldAlert) { accent in
                TextAction(title: tr("ChatIgnore"), color: palette.onSurfaceVariant, action: actions.ignoreIdentity)
                TextAction(title: tr("ChatVerifyAndAccept"), color: accent, action: actions.verify)
            }
        case .unverifiedSender:
            StatusBanner(text: tr("ChatUnverifiedSenderBanner", name), tone: .warning, icon: .shieldAlert) { accent in
                TextAction(title: tr("ChatVerify"), color: accent, action: actions.verify)
            }
        case .reverify:
            StatusBanner(text: tr("ChatReverifyBanner", name), tone: .warning, icon: .atom) { accent in
                TextAction(title: tr("ChatVerify"), color: accent, action: actions.verify)
            }
        case .newContact:
            StatusBanner(text: tr("ChatNewContactBanner"), tone: .info, icon: .fingerprint) { accent in
                TextAction(title: tr("ChatVerify"), color: accent, action: actions.verify)
            }
        }
    }
}

/// The composer: a floating rounded bar with the attach menu (photos or documents), the text (up to six lines) and
/// the round send button, which lights up as soon as there is something to send. Chosen files wait above as chips.
struct Composer: View {
    @Binding var text: String
    let staged: [StagedFile]
    let actions: ConversationActions
    var didSend: () -> Void = {}
    @FocusState private var focused: Bool
    @Environment(\.noxPalette) private var palette

    private var canSend: Bool { !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !staged.isEmpty }

    var body: some View {
        VStack(spacing: 8) {
            if !staged.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(staged) { file in
                            HStack(spacing: 6) {
                                fileIcon(file.name).view(15)
                                Text(file.name).noxText(.labelMedium).lineLimit(1).truncationMode(.middle)
                                Text(ChatFormat.fileSize(file.size)).noxText(.labelSmall).foregroundStyle(palette.onSurfaceFaint)
                                Button { actions.removeStaged(file) } label: { NoxIcon.close.view(14) }
                                    .accessibilityLabel(tr("Cancel"))
                            }
                            .foregroundStyle(palette.onSurface)
                            .padding(.horizontal, 12).padding(.vertical, 8)
                            .background(Capsule().fill(palette.surfaceContainerHigh))
                            .overlay(Capsule().strokeBorder(palette.outline.opacity(0.6)))
                            .frame(maxWidth: 220)
                            .transition(.scale.combined(with: .opacity))
                        }
                    }
                    .padding(.horizontal, 12)
                }
            }
            HStack(alignment: .bottom, spacing: 8) {
                HStack(alignment: .bottom, spacing: 4) {
                    Menu {
                        Button(tr("AndroidAttachPhoto"), systemImage: "photo.on.rectangle", action: actions.pickMedia)
                        Button(tr("AndroidAttachFile"), systemImage: "doc", action: actions.pickFiles)
                    } label: {
                        NoxIcon.paperclip.view(22).foregroundStyle(palette.onSurfaceVariant).frame(width: 44, height: 44)
                    }
                    .accessibilityLabel(tr("ChatAttach"))
                    TextField("", text: $text, prompt: Text(tr("ChatWriteMessage")).foregroundStyle(palette.onSurfaceFaint),
                              axis: .vertical)
                        .lineLimit(1...6)
                        .noxText(.bodyLarge)
                        .foregroundStyle(palette.onSurface)
                        .tint(palette.primary)
                        .focused($focused)
                        .padding(.vertical, 12)
                        .accessibilityIdentifier("composer")
                }
                .padding(.leading, 4).padding(.trailing, 14)
                .background(RoundedRectangle(cornerRadius: 26, style: .continuous)
                    .fill(palette.surfaceContainerHigh.opacity(palette.isDark ? 0.95 : 1)))
                .overlay(RoundedRectangle(cornerRadius: 26, style: .continuous)
                    .strokeBorder(focused ? palette.primary.opacity(0.6) : palette.outline.opacity(0.6)))

                Button {
                    actions.send(text)
                    didSend()
                } label: {
                    NoxIcon.send.view(22)
                        .foregroundStyle(canSend ? palette.onPrimary : palette.onSurfaceFaint)
                        .frame(width: 50, height: 50)
                        .background(Circle().fill(canSend
                            ? AnyShapeStyle(LinearGradient(colors: [palette.outgoingStart, palette.outgoingEnd],
                                                           startPoint: .topLeading, endPoint: .bottomTrailing))
                            : AnyShapeStyle(palette.surfaceContainerHigh)))
                        .scaleEffect(canSend ? 1 : 0.92)
                }
                .buttonStyle(PressScaleStyle(scale: 0.9))
                .disabled(!canSend)
                .sensoryFeedback(.impact(weight: .light), trigger: staged.count + (text.isEmpty ? 0 : 1))
                .accessibilityLabel(tr("Send"))
                .accessibilityIdentifier("send")
            }
            .padding(.horizontal, 12)
        }
        .padding(.top, 10).padding(.bottom, 8)
        .animation(NoxMotion.bouncy, value: canSend)
        .animation(NoxMotion.smooth, value: staged)
    }
}

/// In place of the composer when the contact must be verified first.
struct VerifyToReply: View {
    let text: String
    let actionLabel: String
    let onVerify: () -> Void
    @Environment(\.noxPalette) private var palette

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 10) {
                NoxIcon.shieldAlert.view(20).foregroundStyle(palette.tertiary)
                Text(text).noxText(.bodyMedium).foregroundStyle(palette.onSurface)
            }
            PrimaryButton(title: actionLabel, icon: .fingerprint, height: 48, action: onVerify)
        }
        .padding(16)
        .background(RoundedRectangle(cornerRadius: 26, style: .continuous).fill(palette.surfaceContainerHigh))
        .overlay(RoundedRectangle(cornerRadius: 26, style: .continuous).strokeBorder(palette.tertiary.opacity(0.35)))
        .padding(.horizontal, 12).padding(.vertical, 8)
    }
}
