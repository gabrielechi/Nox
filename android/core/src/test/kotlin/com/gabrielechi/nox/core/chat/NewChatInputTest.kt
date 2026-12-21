package com.gabrielechi.nox.core.chat

import org.junit.Test
import kotlin.test.assertEquals

/** The username typed in the "New chat" bar: same cases as NewChatInputTests.cs. */
class NewChatInputTest {
    @Test
    fun dropsSpacesAndTheLeadingAtSign() {
        val cases = mapOf(
            "" to "",
            "   " to "",
            "@" to "",
            "alice" to "alice",
            "@alice" to "alice",
            "@@alice" to "alice",
            " @ali ce\t" to "alice",
            "ali@ce" to "ali@ce",
        )
        for ((typed, expected) in cases) assertEquals(expected, NewChatInput.clean(typed), "\"$typed\"")
    }
}
