import Foundation

/// Guid text forms of .NET.
public enum Guid {
    public static let empty = UUID(uuid: (0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))

    /// "D" (dashes), "N" (32 digits) or "B" (braces), any case.
    public static func parse(_ text: String) -> UUID? {
        var t = text.trimmingCharacters(in: .whitespaces)
        if t.hasPrefix("{") && t.hasSuffix("}") { t = String(t.dropFirst().dropLast()) }
        if t.count == 32, !t.contains("-") {
            let c = Array(t)
            t = String(c[0..<8]) + "-" + String(c[8..<12]) + "-" + String(c[12..<16]) + "-" + String(c[16..<20]) +
                "-" + String(c[20...])
        }
        return UUID(uuidString: t)
    }

    /// `Guid.ToString()` ("D"): lowercase with dashes. `UUID.uuidString` of Swift is uppercase.
    public static func d(_ id: UUID) -> String { id.uuidString.lowercased() }

    /// `Guid.ToString("N")`: 32 lowercase digits, used in the HKDF labels of file keys.
    public static func n(_ id: UUID) -> String { d(id).replacingOccurrences(of: "-", with: "") }
}

/// Dates of System.Text.Json and of Android's `Instant`.
public enum NoxDate {
    /// UTC, milliseconds, `Z`. Like `Instant.toString()` on Android after truncation to milliseconds: no fraction
    /// when the milliseconds are zero ("2026-12-08T15:30:05Z"), otherwise three digits.
    public static func format(_ date: Date) -> String {
        let millisTotal = Int64((date.timeIntervalSince1970 * 1000).rounded(.down))
        let seconds = Int64((Double(millisTotal) / 1000).rounded(.down))
        let millis = Int(millisTotal - seconds * 1000)
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        let c = calendar.dateComponents([.year, .month, .day, .hour, .minute, .second],
                                        from: Date(timeIntervalSince1970: TimeInterval(seconds)))
        var text = String(format: "%04d-%02d-%02dT%02d:%02d:%02d", c.year!, c.month!, c.day!, c.hour!, c.minute!, c.second!)
        if millis != 0 { text += String(format: ".%03d", millis) }
        return text + "Z"
    }

    /// Lenient: 0 to 9 fractional digits, `Z`, `±hh:mm` or no offset (taken as UTC, like a DateTime of kind Utc).
    public static func parse(_ text: String) -> Date? {
        let s = Array(text.trimmingCharacters(in: .whitespaces).utf8)
        func num(_ from: Int, _ count: Int) -> Int? {
            guard from + count <= s.count else { return nil }
            var value = 0
            for i in from..<(from + count) {
                guard (0x30...0x39).contains(s[i]) else { return nil }
                value = value * 10 + Int(s[i] - 0x30)
            }
            return value
        }
        guard let year = num(0, 4), s.count >= 10, s[4] == 0x2D, let month = num(5, 2), s[7] == 0x2D,
              let day = num(8, 2) else { return nil }
        var hour = 0, minute = 0, second = 0
        var fraction = 0.0
        var offsetSeconds = 0
        var i = 10
        if i < s.count, s[i] == UInt8(ascii: "T") || s[i] == UInt8(ascii: "t") || s[i] == UInt8(ascii: " ") {
            guard let h = num(i + 1, 2), i + 3 < s.count, s[i + 3] == 0x3A, let m = num(i + 4, 2) else { return nil }
            hour = h; minute = m
            i += 6
            if i < s.count, s[i] == 0x3A {
                guard let sec = num(i + 1, 2) else { return nil }
                second = sec
                i += 3
                if i < s.count, s[i] == UInt8(ascii: ".") {
                    i += 1
                    var scale = 0.1
                    let start = i
                    while i < s.count, (0x30...0x39).contains(s[i]) {
                        fraction += Double(s[i] - 0x30) * scale
                        scale /= 10
                        i += 1
                    }
                    guard i > start else { return nil }
                }
            }
            if i < s.count {
                if s[i] == UInt8(ascii: "Z") || s[i] == UInt8(ascii: "z") {
                    i += 1
                } else if s[i] == UInt8(ascii: "+") || s[i] == UInt8(ascii: "-") {
                    let sign = s[i] == UInt8(ascii: "+") ? 1 : -1
                    guard let oh = num(i + 1, 2) else { return nil }
                    var om = 0
                    if i + 3 < s.count, s[i + 3] == 0x3A {
                        guard let m = num(i + 4, 2) else { return nil }
                        om = m; i += 6
                    } else if let m = num(i + 3, 2) {
                        om = m; i += 5
                    } else {
                        i += 3
                    }
                    offsetSeconds = sign * (oh * 3600 + om * 60)
                }
            }
            guard i == s.count else { return nil }
        } else if i != s.count {
            return nil
        }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        let components = DateComponents(year: year, month: month, day: day, hour: hour, minute: minute, second: second)
        guard (1...12).contains(month), (1...31).contains(day), hour < 24, minute < 60, second < 61,
              let base = calendar.date(from: components) else { return nil }
        // Round to whole milliseconds, the precision every client keeps.
        let millis = (fraction * 1000).rounded(.down) / 1000
        return base.addingTimeInterval(millis - TimeInterval(offsetSeconds))
    }
}

extension JSON {
    public static func date(_ value: Date) -> JSON { .string(NoxDate.format(value)) }
    public static func guid(_ value: UUID) -> JSON { .string(Guid.d(value)) }
}
