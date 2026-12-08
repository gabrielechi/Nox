package com.gabrielechi.nox.i18n

import com.gabrielechi.nox.core.i18n.Texts
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every text the app asks for by key must exist in the catalogs: a missing key would show the key itself on screen.
 * The keys are read from the sources: each literal that looks like a key on a line that calls `tr(` or `Texts.t(`.
 */
class TextKeysTest {
    private val call = Regex("""\btr\(|Texts\.t\(""")
    private val literal = Regex(""""([A-Z][A-Za-z0-9]+)"""")
    private val notKeys = setOf("NOX")

    @Test
    fun everyUsedKeyExists() {
        val sources = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue("sources not found from ${File(".").absolutePath}", sources.isNotEmpty())
        val missing = sources.flatMap { file ->
            file.readLines().withIndex()
                .filter { call.containsMatchIn(it.value) }
                .flatMap { (index, line) -> literal.findAll(line).map { "${file.name}:${index + 1} ${it.groupValues[1]}" } }
        }.filter { it.substringAfterLast(' ') !in notKeys && !Texts.has(it.substringAfterLast(' ')) }
        assertTrue("missing text keys:\n" + missing.joinToString("\n"), missing.isEmpty())
    }
}
