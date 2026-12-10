package com.gabrielechi.nox.core.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidStringsTest {
    private val placeholder = Regex("""\{(\d+)[^}]*}""")

    /** An override of a key the desktop catalogs no longer have would never be shown: it must be renamed with it. */
    @Test
    fun everyOverrideReplacesADesktopText() {
        val desktop = DesktopStrings.italian().keys
        val stale = AndroidStrings.desktopOverrides.map { it.first }.filter { it !in desktop }
        assertTrue("overrides of keys that are not in DesktopStrings: $stale", stale.isEmpty())
    }

    @Test
    fun theOverridesAreTheTextsShown() {
        for ((key, italian, english) in AndroidStrings.desktopOverrides) {
            Texts.apply(Texts.ITALIAN)
            assertEquals(key, italian.replace(placeholder, "x"), Texts.t(key, "x"))
            Texts.apply(Texts.ENGLISH)
            assertEquals(key, english.replace(placeholder, "x"), Texts.t(key, "x"))
        }
        Texts.apply(Texts.ITALIAN)
    }

    /** An override may drop a placeholder (the name is already on screen) but never ask for one the caller lacks. */
    @Test
    fun overridesUseNoNewPlaceholders() {
        val desktopItalian = DesktopStrings.italian()
        val desktopEnglish = DesktopStrings.english()
        for ((key, italian, english) in AndroidStrings.desktopOverrides) {
            val allowed = placeholder.findAll(desktopItalian.getValue(key) + desktopEnglish[key].orEmpty()).map { it.groupValues[1] }.toSet()
            val used = placeholder.findAll(italian + english).map { it.groupValues[1] }.toSet()
            assertTrue("$key uses placeholders ${used - allowed} that the desktop text does not have", (used - allowed).isEmpty())
        }
    }
}
