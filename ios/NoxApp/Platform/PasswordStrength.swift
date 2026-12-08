import Foundation
import JavaScriptCore

/// Advisory strength of a password: zxcvbn 4.4.2 (the estimator of the desktop clients and, as zxcvbn4j, of Android)
/// run in JavaScriptCore. Never a requirement. Only the first 128 characters are evaluated, to bound the work on
/// pasted text.
actor PasswordStrength {
    static let shared = PasswordStrength()
    static let maximumEvaluatedLength = 128

    private var context: JSContext?
    private var measure: JSValue?

    private func load() -> JSValue? {
        if let measure { return measure }
        guard let url = Bundle.main.url(forResource: "zxcvbn", withExtension: "js"),
              let source = try? String(contentsOf: url, encoding: .utf8),
              let context = JSContext() else { return nil }
        context.evaluateScript("var window = this;")
        context.evaluateScript(source, withSourceURL: url)
        self.context = context
        measure = context.objectForKeyedSubscript("zxcvbn")
        return measure?.isUndefined == false ? measure : nil
    }

    /// 0 = nothing typed, 1 = weak, 2 = fair, 3 = good, 4 = strong (the zxcvbn score, at least 1).
    func level(_ password: String, username: String) -> Int {
        if password.isEmpty { return 0 }
        guard let zxcvbn = load() else { return 1 }
        let candidate = String(password.prefix(Self.maximumEvaluatedLength))
        let result = zxcvbn.call(withArguments: [candidate, [username, "nox"]])
        let score = Int(result?.objectForKeyedSubscript("score")?.toInt32() ?? 0)
        return min(max(score, 1), 4)
    }
}
