import SwiftUI

enum HomeTab: Hashable { case chats, contacts, settings }

/// The three tabs of a signed-in user, in the system tab bar (Liquid Glass on iOS 26) tinted with the NOX accent.
/// The icons are the same Lucide ones as Android's pill bar.
struct HomeTabs<Chats: View, Contacts: View, Settings: View>: View {
    @Binding var selection: HomeTab
    var unread = 0
    @ViewBuilder var chats: () -> Chats
    @ViewBuilder var contacts: () -> Contacts
    @ViewBuilder var settings: () -> Settings
    @Environment(\.noxPalette) private var palette

    var body: some View {
        TabView(selection: $selection) {
            Tab(tr("AndroidChats"), image: NoxIcon.message.rawValue, value: HomeTab.chats) { chats() }
                .badge(selection == .chats ? 0 : unread)
            Tab(tr("AndroidContacts"), image: NoxIcon.users.rawValue, value: HomeTab.contacts) { contacts() }
            Tab(tr("Settings"), image: NoxIcon.settings.rawValue, value: HomeTab.settings) { settings() }
        }
        .tint(palette.primary)
    }
}
