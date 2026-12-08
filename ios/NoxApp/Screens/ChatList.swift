import NoxCore
import SwiftUI

/// One row of the list of chats, already formatted.
struct ConversationRow: Identifiable, Equatable, Sendable {
    var username: String
    var title: String
    var preview: String
    var time: String
    var unread: Int
    var verified: Bool
    var attention: Bool
    var isSelf: Bool
    var fingerprint: String?

    var id: String { username.lowercased() }

    static func from(_ summary: ConversationSummary, me: String, fingerprints: [String: String], now: Date = Date()) -> ConversationRow {
        let conversation = summary.conversation
        let isSelf = conversation.username.caseInsensitiveCompare(me) == .orderedSame
        return ConversationRow(
            username: conversation.username,
            title: conversation.displayName,
            preview: ChatFormat.preview(summary.lastMessage),
            time: ChatFormat.shortDate(summary.lastMessage?.shownAtUtc ?? summary.lastActivityUtc, now: now),
            unread: summary.unreadCount,
            verified: conversation.verified && !isSelf && conversation.pendingIdentity == nil && !conversation.awaitsVerification,
            attention: conversation.pendingIdentity != nil || conversation.awaitsVerification,
            isSelf: isSelf,
            fingerprint: fingerprints[conversation.username.lowercased()])
    }
}

struct ChatListUiState: Equatable {
    var username: String
    var fingerprint: String?
    var rows: [ConversationRow]
    var connected = true
    var serverWithoutChat = false
    var loading = false
}

struct ChatListActions {
    var open: (String) -> Void = { _ in }
    var newChat: () -> Void = {}
    var profile: () -> Void = {}
}

/// The list of chats: big title, connection state, search and the conversations, newest first.
struct ChatListScreen: View {
    let state: ChatListUiState
    var actions = ChatListActions()
    @State private var query = ""
    @Environment(\.noxPalette) private var palette

    private var filtered: [ConversationRow] {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { return state.rows }
        return state.rows.filter { $0.title.localizedCaseInsensitiveContains(q) || $0.preview.localizedCaseInsensitiveContains(q) }
    }

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                header
                if state.rows.isEmpty && !state.loading {
                    EmptyState(icon: .messagePlus, title: tr("ChatNoConversations"), text: tr("ChatNewExplanation")) {
                        PrimaryButton(title: tr("ChatNew"), icon: .plus, action: actions.newChat).fixedSize()
                    }
                    .padding(.top, 48)
                } else if filtered.isEmpty && !query.isEmpty {
                    Text(tr("AndroidNoResults")).noxText(.bodyMedium).foregroundStyle(palette.onSurfaceVariant)
                        .frame(maxWidth: .infinity).padding(32)
                }
                ForEach(filtered) { row in
                    Button { actions.open(row.username) } label: { ConversationItem(row: row) }
                        .accessibilityIdentifier("row-\(row.id)")
                        .buttonStyle(RowPressStyle())
                        .transition(.opacity.combined(with: .move(edge: .top)))
                }
            }
            .padding(.bottom, 24)
            .animation(NoxMotion.smooth, value: filtered)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(AuroraBackground(strength: 0.55))
    }

    private var header: some View {
        VStack(spacing: 0) {
            LargeHeader(title: tr("AndroidChats")) {
                ConnectionLine(connected: state.connected,
                               text: state.connected ? tr("AndroidEncryptedFooter") : tr("AndroidOffline"))
            } actions: {
                HStack(spacing: 4) {
                    IconCircleButton(icon: .messagePlus, label: tr("ChatNew"), action: actions.newChat)
                        .accessibilityIdentifier("newChat")
                    Button(action: actions.profile) { Avatar(username: state.username, size: 40, fingerprint: state.fingerprint).padding(4) }
                        .buttonStyle(PressScaleStyle(scale: 0.92))
                        .accessibilityLabel(tr("Settings"))
                }
            }
            if !state.rows.isEmpty {
                NoxTextField(text: $query, placeholder: tr("AndroidSearchChats"), icon: .search, submitLabel: .search)
                    .padding(.horizontal, 20).padding(.vertical, 8)
            }
            if state.serverWithoutChat {
                StatusBanner(text: tr("ServerDoesNotSupportChat"), tone: .warning, icon: .server)
                    .padding(.horizontal, 20).padding(.vertical, 8)
            }
            Spacer().frame(height: 8)
        }
    }
}

/// Rows highlight under the finger and shrink a little.
struct RowPressStyle: ButtonStyle {
    @Environment(\.noxPalette) private var palette

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(RoundedRectangle(cornerRadius: 24, style: .continuous)
                .fill(palette.onSurface.opacity(configuration.isPressed ? 0.06 : 0)))
            .padding(.horizontal, 10)
            .scaleEffect(configuration.isPressed ? 0.985 : 1)
            .animation(NoxMotion.bouncy, value: configuration.isPressed)
    }
}

private struct ConversationItem: View {
    let row: ConversationRow
    @Environment(\.noxPalette) private var palette

    var body: some View {
        let unread = row.unread > 0
        HStack(spacing: 14) {
            Avatar(username: row.username, size: 54, fingerprint: row.fingerprint, verified: row.verified, warning: row.attention)
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 6) {
                    Text(row.isSelf ? tr("ChatYourselfName", row.title) : row.title)
                        .noxText(.titleMedium).foregroundStyle(palette.onSurface).lineLimit(1)
                    if row.attention {
                        NoxIcon.shieldAlert.view(15).foregroundStyle(palette.tertiary)
                            .accessibilityLabel(tr("ChatNotVerified"))
                    }
                    Text(row.time).noxText(.labelSmall)
                        .foregroundStyle(unread ? palette.primary : palette.onSurfaceFaint)
                        .padding(.leading, 2)
                    Spacer(minLength: 0)
                }
                HStack(spacing: 10) {
                    Text(row.preview)
                        .noxText(NoxTextStyle(size: 14, lineHeight: 20, weight: unread ? 600 : 500, relativeTo: .callout))
                        .foregroundStyle(unread ? palette.onSurface : palette.onSurfaceVariant)
                        .lineLimit(1)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    if unread {
                        Text(row.unread > 99 ? "99+" : String(row.unread)).noxText(.labelSmall)
                            .foregroundStyle(palette.onPrimary)
                            .padding(.horizontal, 7)
                            .frame(minWidth: 22, minHeight: 22)
                            .background(Capsule().fill(palette.primary))
                            .transition(.scale.combined(with: .opacity))
                    }
                }
            }
        }
        .padding(.horizontal, 12).padding(.vertical, 10)
        .frame(minHeight: 76)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}
