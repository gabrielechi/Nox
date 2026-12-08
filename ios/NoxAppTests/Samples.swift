import NoxCore
import UIKit
@testable import Nox

/// Realistic data for the screenshots (no server, no keys): the same people and messages as Android `Samples.kt`.
enum Samples {
    static let fingerprint = "3F9A C21E 77B0 5D4E A1C8 09F3 6E2B D45A 8C17 F0E9 2B6D 93A4 5E08 C7D1 4FA2 B9E6"
    static let lucabFingerprint = "7D3A 0B5E C912 F468 2A7C E01D 93B6 5F24 D8E0 4C1A B76F 2E93 0A5D C8B1 6F07 E342"
    static let marcoFingerprint = "A4C1 0E9B 77D2 5F10 C3A8 E4B6 1D09 F27C"
    static let elenaFingerprint = "5B71 E2C0 9A4D 36F8 0C1E B7A2 D659 4E03 F81B 2C7D A0E6 935F 4B28 C1D7 6E90 F3A5"
    static let teamFingerprint = "9B2E 4C7A D1F0 63E8 B5A2 0C9D 7E41 F8B3 26AD 5C0E 91F7 B3D4 E8A6 2C15 7F09 D4B1"
    static let ownFingerprint = "C04D 19E8 A7F2 63B5 0E9C D84A 2F71 B6C3 59AE 07D2 E31B 8F46 A90C 5D27 6BE1 F348"

    static func day(_ iso: String) -> Date { ISO8601DateFormatter().date(from: iso)! }

    static let contacts = [
        ContactRow(username: "giulia", fingerprint: fingerprint, trustedAt: day("2026-10-02T10:00:00Z"), postQuantum: true),
        ContactRow(username: "lucab", fingerprint: lucabFingerprint, trustedAt: day("2026-11-12T10:00:00Z"), postQuantum: true),
        ContactRow(username: "marco.rossi", fingerprint: marcoFingerprint,
                   trustedAt: day("2025-03-02T10:00:00Z"), postQuantum: false),
        ContactRow(username: "team-ops", fingerprint: teamFingerprint,
                   trustedAt: day("2026-12-01T10:00:00Z"), postQuantum: true),
    ]

    static func at(daysAgo: Int, _ hour: Int, _ minute: Int) -> Date {
        let calendar = Calendar.current
        let day = calendar.date(byAdding: .day, value: -daysAgo, to: calendar.startOfDay(for: Date()))!
        return calendar.date(bySettingHour: hour, minute: minute, second: 0, of: day)!
    }

    static let rows: [ConversationRow] = [
        ConversationRow(username: "giulia", title: "giulia", preview: "Perfetto, ci vediamo alle 19 al solito posto 🌙", time: "21:14", unread: 2, verified: true, attention: false, isSelf: false, fingerprint: fingerprint),
        ConversationRow(username: "marco.rossi", title: "marco.rossi", preview: "📎 Contratto_firmato.pdf", time: "18:02", unread: 0, verified: true, attention: false, isSelf: false, fingerprint: marcoFingerprint),
        ConversationRow(username: "gabriele", title: "gabriele", preview: "Tu: Password del Wi-Fi dell'ufficio", time: "Ieri", unread: 0, verified: false, attention: false, isSelf: true, fingerprint: nil),
        ConversationRow(username: "elena_b", title: "elena_b", preview: "Ti ho mandato le foto della gita!", time: "Lun", unread: 5, verified: false, attention: true, isSelf: false, fingerprint: elenaFingerprint),
        ConversationRow(username: "team-ops", title: "team-ops", preview: "Tu: Il deploy di stasera è confermato", time: "Dom", unread: 0, verified: true, attention: false, isSelf: false, fingerprint: teamFingerprint),
        ConversationRow(username: "lucab", title: "lucab", preview: "Grazie mille, davvero 🙏", time: "02/12/26", unread: 0, verified: true, attention: false, isSelf: false, fingerprint: lucabFingerprint),
    ]

    /// A sunset over two hills, as the JPEG thumbnail of a photo.
    static func thumbnail() -> Data {
        let size = CGSize(width: 320, height: 220)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: size, format: format).image { context in
            let cg = context.cgContext
            let space = CGColorSpaceCreateDeviceRGB()
            let sky = CGGradient(colorsSpace: space, colors: [UIColor(red: 0x1E / 255, green: 0x3A / 255, blue: 0x8A / 255, alpha: 1).cgColor,
                                                              UIColor(red: 0xF5 / 255, green: 0x9E / 255, blue: 0x0B / 255, alpha: 1).cgColor] as CFArray,
                                 locations: nil)!
            cg.drawLinearGradient(sky, start: .zero, end: CGPoint(x: 0, y: 220), options: [])
            let sun = CGGradient(colorsSpace: space, colors: [UIColor(red: 0xFD / 255, green: 0xE6 / 255, blue: 0x8A / 255, alpha: 1).cgColor,
                                                              UIColor(red: 0xFD / 255, green: 0xE6 / 255, blue: 0x8A / 255, alpha: 0).cgColor] as CFArray,
                                 locations: nil)!
            cg.drawRadialGradient(sun, startCenter: CGPoint(x: 220, y: 150), startRadius: 0, endCenter: CGPoint(x: 220, y: 150), endRadius: 60, options: [])
            UIColor(red: 0x0F / 255, green: 0x17 / 255, blue: 0x2A / 255, alpha: 1).setFill()
            cg.fillEllipse(in: CGRect(x: 60 - 120, y: 260 - 120, width: 240, height: 240))
            cg.fillEllipse(in: CGRect(x: 260 - 140, y: 290 - 140, width: 280, height: 280))
        }
        return image.jpegData(compressionQuality: 0.8)!
    }

    private static func message(_ direction: ChatDirection, _ text: String?, _ time: Date, status: ChatMessageStatus? = nil,
                                attachment: ChatAttachment? = nil, id: UUID? = nil) -> ChatMessage {
        ChatMessage(localId: id ?? UUID(), conversation: "giulia", direction: direction,
                    kind: attachment != nil ? .file : .text, text: text, attachment: attachment, sentAtUtc: time,
                    receivedAtUtc: direction == .incoming ? time : nil,
                    status: status ?? (direction == .outgoing ? .sent : .received))
    }

    static let unreadId = UUID(uuidString: "00000000-0000-0000-0000-0000000000AA")!

    static func conversation() -> [ChatMessage] {
        [
            message(.incoming, "Ciao! Hai visto il nuovo NOX per iPhone? 👀", at(daysAgo: 1, 20, 41)),
            message(.outgoing, "Sì, l'ho appena installato. Le chiavi sono post-quantum anche qui", at(daysAgo: 1, 20, 43)),
            message(.outgoing, "E il fingerprint corrisponde a quello del Mac ✅", at(daysAgo: 1, 20, 43).addingTimeInterval(20)),
            message(.incoming, nil, at(daysAgo: 1, 20, 50), status: .downloaded,
                    attachment: ChatAttachment(fileName: "tramonto_lago.jpg", size: 2_480_000, localPath: "/tmp/1",
                                               thumbnail: thumbnail(), mediaKind: "image")),
            message(.incoming, "Guarda che tramonto ieri sera", at(daysAgo: 1, 20, 50).addingTimeInterval(5)),
            message(.outgoing, nil, at(daysAgo: 0, 9, 12), attachment: ChatAttachment(fileName: "Preventivo_2027.pdf", size: 842_000, localPath: "/tmp/2")),
            message(.outgoing, "Ecco il preventivo, fammi sapere se va bene così", at(daysAgo: 0, 9, 12).addingTimeInterval(30)),
            message(.incoming, "Lo leggo in pausa pranzo", at(daysAgo: 0, 12, 30), id: unreadId),
            message(.incoming, nil, at(daysAgo: 0, 12, 31), attachment: ChatAttachment(fileName: "Note riunione.docx", size: 48_200, fileCount: 2)),
            message(.incoming, "Perfetto, ci vediamo alle 19 al solito posto 🌙", at(daysAgo: 0, 21, 14)),
            message(.outgoing, "Arrivo! Porto io il vino", at(daysAgo: 0, 21, 15), status: .failed),
        ]
    }
}
