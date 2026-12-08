import Foundation
import LocalAuthentication
import Security

/// The password of an account kept in the Keychain behind biometrics (`.biometryCurrentSet`): the item becomes
/// unreadable as soon as a finger or face is added or removed, as Android invalidates its Keystore key. Only on this
/// device (`ThisDeviceOnly`), never in backups or iCloud Keychain.
struct SavedPasswords: Sendable {
    var service = "com.gabrielechi.nox.password"

    private func account(_ server: String, _ username: String) -> String {
        "\(server.lowercased())|\(username.lowercased())"
    }

    private func base(_ server: String, _ username: String) -> [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: account(server, username)]
    }

    /// True if a password is saved, without asking for biometrics.
    func has(_ server: String, _ username: String) -> Bool {
        let context = LAContext()
        context.interactionNotAllowed = true
        var query = base(server, username)
        query[kSecUseAuthenticationContext] = context
        query[kSecReturnAttributes] = true
        let status = SecItemCopyMatching(query as CFDictionary, nil)
        return status == errSecSuccess || status == errSecInteractionNotAllowed
    }

    func save(_ server: String, _ username: String, password: String) throws {
        forget(server, username)
        var error: Unmanaged<CFError>?
        guard let access = SecAccessControlCreateWithFlags(nil, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly,
                                                          .biometryCurrentSet, &error) else {
            throw error!.takeRetainedValue() as Error
        }
        var item = base(server, username)
        item[kSecAttrAccessControl] = access
        item[kSecValueData] = Data(password.utf8)
        let status = SecItemAdd(item as CFDictionary, nil)
        guard status == errSecSuccess else { throw NSError(domain: NSOSStatusErrorDomain, code: Int(status)) }
    }

    enum ReadResult: Sendable { case password(String), cancelled, invalidated }

    /// Shows the biometric prompt with `reason` and returns the password. `invalidated` when the biometrics changed
    /// (the item is then removed) or the item is gone.
    func read(_ server: String, _ username: String, reason: String) async -> ReadResult {
        let service = self.service
        let account = account(server, username)
        let result: ReadResult = await Task.detached {
            let context = LAContext()
            context.localizedReason = reason
            context.localizedFallbackTitle = ""
            var full: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: service,
                                         kSecAttrAccount: account]
            full[kSecUseAuthenticationContext] = context
            full[kSecReturnData] = true
            var data: CFTypeRef?
            let status = SecItemCopyMatching(full as CFDictionary, &data)
            switch status {
            case errSecSuccess:
                guard let data = data as? Data, let password = String(data: data, encoding: .utf8) else { return .invalidated }
                return .password(password)
            case errSecUserCanceled, errSecAuthFailed: return .cancelled
            default: return .invalidated
            }
        }.value
        if case .invalidated = result { forget(server, username) }
        return result
    }

    func forget(_ server: String, _ username: String) {
        SecItemDelete(base(server, username) as CFDictionary)
    }
}
