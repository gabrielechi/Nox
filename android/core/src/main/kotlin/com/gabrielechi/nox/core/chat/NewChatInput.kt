package com.gabrielechi.nox.core.chat

/** The username typed in the "New chat" bar, which shows a fixed "@" in front of it (as NewChatInput.cs on desktop). */
object NewChatInput {
    /**
     * The username without spaces (usernames have none, as in the sign-in screen) and without the "@" in front, which
     * people often type, or paste, out of habit.
     */
    fun clean(text: String): String = text.filterNot { it.isWhitespace() }.trimStart('@')
}
