import NoxCore
import SwiftUI

/// A trusted contact as the screens show it (a copy: the vault object is changed only inside the vault lock).
struct ContactRow: Identifiable, Equatable {
    var username: String
    var fingerprint: String
    var trustedAt: Date
    var postQuantum: Bool

    var id: String { username.lowercased() }

    static func from(_ contact: TrustedContact) -> ContactRow {
        ContactRow(username: contact.username, fingerprint: contact.fingerprint, trustedAt: contact.trustedAtUtc,
                   postQuantum: contact.mlDsaIdentityPublicKey != nil)
    }
}

extension NoxTextStyle {
    /// The first groups of a fingerprint under a contact's name.
    static let fingerprintShort = NoxTextStyle(family: .mono, size: 12, lineHeight: 16, weight: 600, tracking: 0.06, relativeTo: .caption1)
}

/// The "Contatti" tab: the trusted contacts, each with the start of its fingerprint.
struct ContactsScreen: View {
    let contacts: [ContactRow]
    var select: @MainActor (ContactRow) -> Void = { _ in }
    @Environment(\.noxPalette) private var palette

    private var subtitle: String {
        switch contacts.count {
        case 0: tr("NoTrustedContacts")
        case 1: tr("1TrustedContact")
        default: tr("TrustedContacts", contacts.count)
        }
    }

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                LargeHeader(title: tr("AndroidContacts")) {
                    Text(subtitle).noxText(.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                } actions: { EmptyView() }
                .padding(.bottom, 8)
                if contacts.isEmpty {
                    EmptyState(icon: .users, title: tr("NoTrustedContacts"), text: tr("AndroidContactsEmpty")).padding(.top, 48)
                }
                ForEach(contacts) { contact in
                    Button { select(contact) } label: { ContactItem(contact: contact) }
                        .buttonStyle(RowPressStyle())
                        .transition(.opacity.combined(with: .move(edge: .top)))
                }
            }
            .padding(.bottom, 24)
            .animation(NoxMotion.smooth, value: contacts)
        }
        .background(AuroraBackground(strength: 0.55))
    }
}

private struct ContactItem: View {
    let contact: ContactRow
    @Environment(\.noxPalette) private var palette

    var body: some View {
        HStack(spacing: 14) {
            Avatar(username: contact.username, size: 50, fingerprint: contact.fingerprint,
                   verified: contact.postQuantum, warning: !contact.postQuantum)
            VStack(alignment: .leading, spacing: 3) {
                Text(contact.username).noxText(.titleMedium).foregroundStyle(palette.onSurface).lineLimit(1)
                Text(contact.fingerprint.split(separator: " ").prefix(4).joined(separator: " "))
                    .noxText(.fingerprintShort).foregroundStyle(palette.onSurfaceVariant).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            NoxIcon.chevronRight.view(18).foregroundStyle(palette.onSurfaceFaint)
        }
        .padding(.horizontal, 22).padding(.vertical, 12)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}

struct ContactActions {
    var openChat: @MainActor () -> Void = {}
    var copy: @MainActor () -> Void = {}
    var remove: @MainActor () -> Void = {}
}

/// A contact: full fingerprint, open the chat, remove from the trusted contacts. Shown as a sheet.
struct ContactSheet: View {
    let contact: ContactRow
    var actions = ContactActions()
    @State private var confirmRemove = false
    @Environment(\.noxPalette) private var palette

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                Avatar(username: contact.username, size: 76, fingerprint: contact.fingerprint,
                       verified: contact.postQuantum, warning: !contact.postQuantum)
                    .padding(.bottom, 12)
                Text(contact.username).noxText(.headlineSmall).foregroundStyle(palette.onSurface).padding(.bottom, 4)
                Text(tr("AndroidTrustedSince", contact.trustedAt.formatted(Date.FormatStyle(date: .abbreviated, time: .omitted).locale(Texts.locale))))
                    .noxText(.bodySmall).foregroundStyle(palette.onSurfaceVariant).padding(.bottom, 18)
                if !contact.postQuantum {
                    StatusBanner(text: tr("AndroidLegacyFingerprint"), tone: .warning, icon: .atom).padding(.bottom, 12)
                }
                HStack {
                    Text(tr("FullFingerprint")).noxText(.labelMedium).foregroundStyle(palette.onSurfaceVariant)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    TextAction(title: tr("Copy"), icon: .copy) { actions.copy() }
                }
                FingerprintBlock(fingerprint: contact.fingerprint).padding(.bottom, 20)
                PrimaryButton(title: tr("ChatWriteMessage"), icon: .message) { actions.openChat() }.padding(.bottom, 10)
                SecondaryButton(title: tr("RemoveContact"), icon: .userX, tint: palette.error) { confirmRemove = true }
            }
            .padding(.horizontal, 24).padding(.top, 28).padding(.bottom, 24)
        }
        .scrollBounceBehavior(.basedOnSize)
        .confirmationDialog(tr("RemoveContact"), isPresented: $confirmRemove, titleVisibility: .visible) {
            Button(tr("RemoveContact"), role: .destructive) { actions.remove() }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.surfaceContainerLow)
        .presentationCornerRadius(NoxRadius.extraLarge)
    }
}
