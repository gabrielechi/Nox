package com.gabrielechi.nox.core.i18n

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Localized texts: Italian (default) and English, as in the desktop clients. The keys of the desktop catalogs
 * ([DesktopStrings], generated) are used unchanged; [AndroidStrings] adds the texts that exist only on Android and
 * shortens a few desktop ones for the phone (it comes second, so its texts win). Placeholders follow .NET composite
 * formatting: `{0}`, `{1}`…
 */
object Texts {
    const val ITALIAN = "it"
    const val ENGLISH = "en"

    private val italian: Map<String, String> by lazy { DesktopStrings.italian() + AndroidStrings.italian() }
    private val english: Map<String, String> by lazy { DesktopStrings.english() + AndroidStrings.english() }

    private val current = MutableStateFlow(ITALIAN)

    /** "it" or "en"; the UI recomposes when it changes. */
    val language: StateFlow<String> = current.asStateFlow()

    val locale: Locale get() = if (current.value == ENGLISH) Locale.UK else Locale.ITALY

    fun apply(language: String?) {
        current.value = if (language == ENGLISH) ENGLISH else ITALIAN
    }

    /** Default language for a new installation: English unless the device speaks Italian. */
    fun systemDefault(): String = if (Locale.getDefault().language == ITALIAN) ITALIAN else ENGLISH

    fun has(key: String): Boolean = italian.containsKey(key)

    fun t(key: String, vararg args: Any?): String {
        val catalog = if (current.value == ENGLISH) english else italian
        val format = catalog[key] ?: italian[key] ?: return key
        return if (args.isEmpty()) format else format(format, args)
    }

    /** `{n}` and `{n:format}` replaced by the n-th argument; `{{` and `}}` are literal braces. */
    internal fun format(template: String, args: Array<out Any?>): String = buildString(template.length + 16) {
        var i = 0
        while (i < template.length) {
            val c = template[i]
            when {
                c == '{' && i + 1 < template.length && template[i + 1] == '{' -> { append('{'); i += 2 }
                c == '}' && i + 1 < template.length && template[i + 1] == '}' -> { append('}'); i += 2 }
                c == '{' -> {
                    val end = template.indexOf('}', i)
                    val index = if (end > i) template.substring(i + 1, end).substringBefore(':').substringBefore(',').trim().toIntOrNull() else null
                    if (index != null && end > i) {
                        append(args.getOrNull(index)?.toString() ?: "")
                        i = end + 1
                    } else {
                        append(c); i++
                    }
                }
                else -> { append(c); i++ }
            }
        }
    }
}
