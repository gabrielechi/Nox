package com.gabrielechi.nox.core

import com.gabrielechi.nox.core.crypto.CryptoFailure
import com.gabrielechi.nox.core.i18n.Texts
import kotlinx.serialization.SerializationException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException

/**
 * An error with a localized explanation: [key] is a key of [Texts], translated when it is shown, so the message
 * follows a language change.
 */
open class NoxException(
    val key: String,
    vararg val args: Any?,
    cause: Throwable? = null,
) : Exception(key, cause) {
    override val message: String get() = Texts.t(key, *args)
}

/** The server could not be reached, or did not answer in time. */
class NetworkException(timeout: Boolean, cause: Throwable) :
    NoxException(if (timeout) "TheRequestTimedOutTryAgain" else "CannotReachTheServerCheckYour", cause = cause)

/** The text to show for [error], as the desktop clients do. */
fun userFacingError(error: Throwable): String = when (error) {
    is NoxException -> error.message
    is CryptoFailure -> Texts.t("CryptographicVerificationFailed")
    is SerializationException -> Texts.t("TheServerReturnedInvalidData")
    is UnknownHostException -> Texts.t("CannotReachTheServerCheckYour")
    is InterruptedIOException -> Texts.t("TheRequestTimedOutTryAgain")
    is FileNotFoundException -> Texts.t("ChatAttachmentNoLongerAvailable")
    is IOException -> Texts.t("CouldNotReadOrWriteThe")
    is IllegalArgumentException -> error.message?.takeIf { Texts.has(it) }?.let(Texts::t) ?: Texts.t("InvalidOperationData")
    is IllegalStateException -> error.message?.takeIf { Texts.has(it) }?.let(Texts::t) ?: Texts.t("OperationUnavailable")
    else -> Texts.t("AnUnexpectedErrorOccurredTryAgain")
}
