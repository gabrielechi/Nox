import Foundation
import LocalAuthentication

/// Face ID / Touch ID / Optic ID of the device: what it has, and a prompt for the app lock.
enum Biometrics {
    /// The icon of the buttons that use biometrics.
    static var icon: NoxIcon {
        let context = LAContext()
        _ = context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil)
        return context.biometryType == .touchID ? .fingerprint : .scanFace
    }

    /// True when biometrics are enrolled: needed to keep the password in the Keychain.
    static var canUseBiometrics: Bool {
        LAContext().canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil)
    }

    /// True when the device has a passcode (with or without biometrics): needed for the app lock.
    static var canLock: Bool {
        LAContext().canEvaluatePolicy(.deviceOwnerAuthentication, error: nil)
    }

    /// The system prompt (biometrics, then the device passcode). False when cancelled or failed.
    static func authenticate(reason: String) async -> Bool {
        let context = LAContext()
        context.localizedFallbackTitle = ""
        do {
            return try await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason)
        } catch {
            return false
        }
    }
}
