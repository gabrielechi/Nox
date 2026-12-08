import Foundation

/// An error with a localized explanation: `key` is a key of `Texts`, translated when it is shown, so the message
/// follows a language change.
public enum NoxError: Error, Sendable, CustomStringConvertible {
    /// A user-facing error: text key and its arguments.
    case localized(String, [String] = [])
    /// The server could not be reached, or did not answer in time.
    case network(timeout: Bool)
    /// A precondition on the input was not met (programming error or malformed data).
    case invalidArgument(String)
    /// The operation is not possible in the current state.
    case invalidState(String)

    public var description: String {
        switch self {
        case .localized(let key, let args): Texts.t(key, args)
        case .network(let timeout): Texts.t(timeout ? "TheRequestTimedOutTryAgain" : "CannotReachTheServerCheckYour")
        case .invalidArgument(let message): message
        case .invalidState(let message): message
        }
    }

    public var key: String? {
        if case .localized(let key, _) = self { return key }
        return nil
    }
}

/// The text to show for `error`, as the desktop clients do.
public func userFacingError(_ error: Error) -> String {
    switch error {
    case let error as NoxError:
        switch error {
        case .localized, .network: return error.description
        case .invalidArgument(let message):
            return Texts.has(message) ? Texts.t(message) : Texts.t("InvalidOperationData")
        case .invalidState(let message):
            return Texts.has(message) ? Texts.t(message) : Texts.t("OperationUnavailable")
        }
    case is CryptoFailure: return Texts.t("CryptographicVerificationFailed")
    case is JSONError, is DecodingError: return Texts.t("TheServerReturnedInvalidData")
    case let error as URLError:
        switch error.code {
        case .timedOut: return Texts.t("TheRequestTimedOutTryAgain")
        case .fileDoesNotExist: return Texts.t("ChatAttachmentNoLongerAvailable")
        default: return Texts.t("CannotReachTheServerCheckYour")
        }
    case let error as CocoaError where error.isFileError:
        return error.code == .fileNoSuchFile || error.code == .fileReadNoSuchFile
            ? Texts.t("ChatAttachmentNoLongerAvailable") : Texts.t("CouldNotReadOrWriteThe")
    case is CancellationError: return Texts.t("OperationUnavailable")
    default: return Texts.t("AnUnexpectedErrorOccurredTryAgain")
    }
}
