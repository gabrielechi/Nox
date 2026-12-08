package com.gabrielechi.nox.core.account

import com.gabrielechi.nox.core.i18n.Texts
import com.nulabinc.zxcvbn.Zxcvbn

/** The password rules of the NOX server (ASP.NET Identity options): at least 12 characters, a-z, A-Z, 0-9, a symbol. */
object PasswordRules {
    const val MINIMUM_LENGTH = 12

    /** What is still missing, localized, in the order the desktop clients show it; empty when the password is valid. */
    fun missing(password: String): List<String> = buildList {
        val remaining = MINIMUM_LENGTH - password.length
        if (remaining > 0) add(if (remaining == 1) Texts.t("1MoreCharacterToReach12") else Texts.t("MoreCharactersToReach12", remaining))
        if (password.none { it in 'A'..'Z' }) add(Texts.t("AnUppercaseLetterAZ"))
        if (password.none { it in 'a'..'z' }) add(Texts.t("ALowercaseLetterAZ"))
        if (password.none { it in '0'..'9' }) add(Texts.t("ADigit09"))
        if (password.all { it.isLetterOrDigit() }) add(Texts.t("ASpecialCharacter"))
    }

    fun isValid(password: String): Boolean = missing(password).isEmpty()
}

/**
 * Advisory strength of a password (zxcvbn score 0–4, the same estimator as the desktop clients), never a requirement.
 * Only the first [MAXIMUM_EVALUATED_LENGTH] characters are evaluated, to bound the work on pasted text.
 */
object PasswordStrength {
    const val MAXIMUM_EVALUATED_LENGTH = 128
    private val estimator by lazy { Zxcvbn() }

    /** 0 = nothing typed, 1 = weak, 2 = fair, 3 = good, 4 = strong. */
    fun level(password: String, username: String): Int {
        if (password.isEmpty()) return 0
        val candidate = password.take(MAXIMUM_EVALUATED_LENGTH)
        val score = estimator.measure(candidate, listOf(username, "nox")).score
        return score.coerceIn(1, 4)
    }

    fun label(level: Int): String = when (level) {
        0 -> Texts.t("StrengthEmpty")
        else -> Texts.t("StrengthResult", Texts.t(labelKey(level)))
    }

    fun labelKey(level: Int): String = when (level) {
        1 -> "StrengthWeak"
        2 -> "StrengthFair"
        3 -> "StrengthGood"
        else -> "StrengthStrong"
    }
}
