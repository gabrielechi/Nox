import Foundation

/// How the chat shows times, sizes, names and previews: the same rules as the desktop clients and Android.
public enum ChatFormat {
    /// Avatar colours (RGB), picked from the fingerprint and name so a contact keeps its colour on every device.
    public static let avatarColors: [UInt32] = [
        0x2F7D62, 0x3D6FB6, 0x8A5CC2, 0xB4693A, 0xA8486A, 0x3C8A99, 0x7A8B33, 0x5967C9,
    ]

    private static func calendar(_ zone: TimeZone) -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        calendar.locale = Texts.locale
        return calendar
    }

    private static func formatter(_ pattern: String, _ zone: TimeZone) -> DateFormatter {
        let formatter = DateFormatter()
        formatter.locale = Texts.locale
        formatter.calendar = calendar(zone)
        formatter.timeZone = zone
        formatter.dateFormat = pattern
        return formatter
    }

    /// Time of a bubble: "14:05".
    public static func time(_ utc: Date, zone: TimeZone = .current) -> String { formatter("HH:mm", zone).string(from: utc) }

    /// Date of the conversation list: the time today, "Ieri", the weekday this week, otherwise "dd/MM/yy".
    public static func shortDate(_ utc: Date, now: Date = Date(), zone: TimeZone = .current) -> String {
        let cal = calendar(zone)
        let days = cal.dateComponents([.day], from: cal.startOfDay(for: utc), to: cal.startOfDay(for: now)).day ?? 0
        switch days {
        case 0: return time(utc, zone: zone)
        case 1: return Texts.t("ChatYesterday")
        case 2..<7:
            let weekday = formatter("EEE", zone).string(from: utc).trimmingCharacters(in: CharacterSet(charactersIn: "."))
            return capitalize(weekday)
        default: return formatter("dd/MM/yy", zone).string(from: utc)
        }
    }

    /// Day separator of a conversation: "Oggi", "Ieri", "Lunedì 12 novembre" (with the year when not this year).
    public static func day(_ utc: Date, now: Date = Date(), zone: TimeZone = .current) -> String {
        let cal = calendar(zone)
        let days = cal.dateComponents([.day], from: cal.startOfDay(for: utc), to: cal.startOfDay(for: now)).day ?? 0
        if days == 0 { return Texts.t("ChatToday") }
        if days == 1 { return Texts.t("ChatYesterday") }
        let sameYear = cal.component(.year, from: utc) == cal.component(.year, from: now)
        return capitalize(formatter(sameYear ? "EEEE d MMMM" : "EEEE d MMMM yyyy", zone).string(from: utc))
    }

    /// Start of the local day of `utc`, to group bubbles by day.
    public static func localDay(_ utc: Date, zone: TimeZone = .current) -> Date { calendar(zone).startOfDay(for: utc) }

    /// Base-1024 size with one decimal in the language of the app: "822,3 KB".
    public static func fileSize(_ bytes: Int64) -> String {
        let units = [Texts.t("Bytes"), "KB", "MB", "GB", "TB"]
        var size = Double(bytes)
        var unit = 0
        while size >= 1024 && unit < units.count - 1 {
            size /= 1024
            unit += 1
        }
        if unit == 0 { return "\(bytes) \(units[0])" }
        let formatter = NumberFormatter()
        formatter.locale = Texts.locale
        formatter.minimumFractionDigits = 0
        formatter.maximumFractionDigits = 1
        formatter.usesGroupingSeparator = false
        formatter.roundingMode = .halfUp
        return "\(formatter.string(from: NSNumber(value: size)) ?? String(size)) \(units[unit])"
    }

    public static func initials(_ username: String) -> String {
        let parts = username.split(whereSeparator: { ".-_ @".contains($0) })
        let result: String
        if parts.count >= 2 {
            result = parts[0].prefix(1).uppercased() + parts[1].prefix(1).uppercased()
        } else if username.count >= 2 {
            result = username.prefix(1).uppercased() + String(username.dropFirst().prefix(1)).lowercased()
        } else {
            result = username.uppercased()
        }
        return result.isEmpty ? "?" : result
    }

    /// RGB colour of the avatar of `username` (same choice as the desktop clients).
    public static func avatarColor(_ username: String, fingerprint: String?) -> UInt32 {
        let hash = Bytes.sha256(Data(((fingerprint ?? "") + "|" + username.lowercased()).utf8))
        return avatarColors[Int(hash[hash.startIndex]) % avatarColors.count]
    }

    /// Icon of a file by extension: pdf, image, video, music, archive, table, code, text or file.
    public static func fileIconKey(_ fileName: String) -> String {
        switch (fileName as NSString).pathExtension.lowercased() {
        case "pdf": "pdf"
        case "jpg", "jpeg", "png", "webp", "gif", "svg", "bmp", "ico", "heic": "image"
        case "mp4", "mov", "mkv", "avi", "webm": "video"
        case "mp3", "wav", "ogg", "flac", "m4a": "music"
        case "zip", "rar", "7z", "gz", "tar": "archive"
        case "csv", "xlsx", "xls", "ods", "numbers": "table"
        case "cs", "js", "py", "html", "json", "xml", "kt", "swift": "code"
        case "txt", "md", "doc", "docx", "odt", "rtf", "pages": "text"
        default: "file"
        }
    }

    /// One line of preview for the list of chats.
    public static func preview(_ message: ChatMessage?) -> String {
        guard let message else { return Texts.t("ChatNoMessagesYet") }
        var text: String
        switch message.kind {
        case .file: text = "📎 " + (message.attachment.map(attachmentTitle) ?? "")
        case .notice: text = notice(message)
        case .text: text = message.text ?? ""
        }
        text = text.replacingOccurrences(of: "\r\n", with: " ").replacingOccurrences(of: "\n", with: " ")
            .replacingOccurrences(of: "\r", with: " ")
        if message.direction == .outgoing && message.kind != .notice { text = Texts.t("ChatYouPrefix", text) }
        return text.count > 120 ? String(text.prefix(120)) : text
    }

    /// "photo.jpg", or "photo.jpg +2" for an attachment of three files.
    public static func attachmentTitle(_ attachment: ChatAttachment) -> String {
        attachment.fileCount > 1 ? "\(attachment.fileName) +\(attachment.fileCount - 1)" : attachment.fileName
    }

    public static func notice(_ message: ChatMessage) -> String {
        guard let key = message.noticeKey else { return "" }
        return message.noticeArgument.map { Texts.t(key, $0) } ?? Texts.t(key)
    }

    /// Fingerprint in rows of `groupsPerRow` groups ("ABCD  EF01 …"), for a monospaced block.
    public static func fingerprintRows(_ fingerprint: String, groupsPerRow: Int = 4) -> [String] {
        let groups = fingerprint.split(separator: " ").map(String.init)
        return stride(from: 0, to: groups.count, by: groupsPerRow).map {
            groups[$0..<min($0 + groupsPerRow, groups.count)].joined(separator: "  ")
        }
    }

    /// The fingerprint with its last 4 characters hidden, and those characters (to be typed by the user).
    public static func maskFingerprint(_ fingerprint: String) throws -> (masked: String, lastFour: String) {
        let compact = fingerprint.replacingOccurrences(of: " ", with: "")
        try require(compact.count >= 4, "Fingerprint too short.")
        return (String(fingerprint.dropLast(4)) + "••••", String(compact.suffix(4)))
    }

    private static func capitalize(_ value: String) -> String {
        guard let first = value.first else { return value }
        return first.uppercased() + value.dropFirst()
    }
}
