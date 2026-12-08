import Foundation
import Synchronization

/// Localized texts: Italian (default) and English, as in the desktop clients and Android. The keys of the desktop
/// catalogs are used unchanged, so the same message reads the same on every platform. Placeholders follow .NET
/// composite formatting: `{0}`, `{1}`…, `{{` and `}}` for literal braces. The language changes inside the app,
/// independently of the system language.
public enum Texts {
    public static let italian = "it"
    public static let english = "en"

    private static let current = Mutex(italian)
    private static let it: [String: String] = DesktopStrings.italian.merging(MobileStrings.italian) { $1 }
    private static let en: [String: String] = DesktopStrings.english.merging(MobileStrings.english) { $1 }

    /// "it" or "en".
    public static var language: String { current.withLock { $0 } }

    public static var locale: Locale { Locale(identifier: language == english ? "en_GB" : "it_IT") }

    public static func apply(_ language: String?) {
        current.withLock { $0 = language == english ? english : italian }
    }

    /// Default language for a new installation: Italian if the device speaks Italian, else English.
    public static func systemDefault() -> String {
        Locale.preferredLanguages.first?.hasPrefix(italian) == true ? italian : english
    }

    public static func has(_ key: String) -> Bool { it[key] != nil }

    public static var allKeys: Set<String> { Set(it.keys) }
    public static func hasEnglish(_ key: String) -> Bool { en[key] != nil }

    public static func t(_ key: String, _ args: [Any?]) -> String {
        let catalog = language == english ? en : it
        guard let template = catalog[key] ?? it[key] else { return key }
        return args.isEmpty ? template : format(template, args)
    }

    public static func t(_ key: String, _ args: Any?...) -> String { t(key, args) }

    /// `{n}` and `{n:format}` replaced by the n-th argument; `{{` and `}}` are literal braces.
    static func format(_ template: String, _ args: [Any?]) -> String {
        let chars = Array(template)
        var out = ""
        var i = 0
        while i < chars.count {
            let c = chars[i]
            if c == "{", i + 1 < chars.count, chars[i + 1] == "{" { out.append("{"); i += 2; continue }
            if c == "}", i + 1 < chars.count, chars[i + 1] == "}" { out.append("}"); i += 2; continue }
            if c == "{", let end = chars[i...].firstIndex(of: "}") {
                let inner = String(chars[(i + 1)..<end])
                let indexText = inner.split(separator: ":", maxSplits: 1).first.map(String.init) ?? ""
                let cleaned = (indexText.split(separator: ",", maxSplits: 1).first.map(String.init) ?? "")
                    .trimmingCharacters(in: .whitespaces)
                if let index = Int(cleaned) {
                    if index < args.count, let value = args[index] { out += String(describing: value) }
                    i = end + 1
                    continue
                }
            }
            out.append(c)
            i += 1
        }
        return out
    }
}
