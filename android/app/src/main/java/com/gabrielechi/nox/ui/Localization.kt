package com.gabrielechi.nox.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import com.gabrielechi.nox.core.i18n.Texts

/** The current language: every text read through [tr] recomposes when it changes (Settings → Language). */
val LocalLanguage = compositionLocalOf { Texts.ITALIAN }

/** A localized text of the shared catalogs (same keys as the desktop clients). */
@Composable
@ReadOnlyComposable
fun tr(key: String, vararg args: Any?): String {
    LocalLanguage.current
    return Texts.t(key, *args)
}
