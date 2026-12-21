package com.gabrielechi.nox.navigation

import com.gabrielechi.nox.core.api.PreKeyBundleResponse
import com.gabrielechi.nox.core.chat.RecipientCheck
import com.gabrielechi.nox.core.chat.RecipientTrust
import com.gabrielechi.nox.ui.navigation.Destination
import com.gabrielechi.nox.ui.navigation.Navigator
import com.gabrielechi.nox.ui.navigation.NewContact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class NavigatorTest {
    private val navigator = Navigator()

    private fun contact(username: String, preview: Boolean) =
        NewContact(RecipientCheck(PreKeyBundleResponse(username = username), "AAAA BBBB", RecipientTrust.FirstUse), preview)

    @Test
    fun aConversationIsInTheBackStackOnce() {
        navigator.open(Destination.Conversation("bob"))
        navigator.open(Destination.Conversation("carol"))
        navigator.open(Destination.Conversation("bob"))
        assertEquals(listOf(Destination.Home, Destination.Conversation("carol"), Destination.Conversation("bob")), navigator.stack.toList())
    }

    @Test
    fun theCheckOfSomeoneNewOpensTheirConversation() {
        val bob = contact("bob", preview = true)
        navigator.open(bob)
        assertEquals(Destination.Conversation("bob"), navigator.current)
        assertSame(bob, navigator.newContact)

        navigator.newContactChecked()
        assertEquals("the conversation stays open", Destination.Conversation("bob"), navigator.current)
        assertNull(navigator.newContact)
    }

    @Test
    fun aPreviewIsNotKeptWhenGoingElsewhere() {
        navigator.open(contact("bob", preview = true))
        navigator.open(Destination.Conversation("carol"))
        assertEquals(listOf(Destination.Home, Destination.Conversation("carol")), navigator.stack.toList())
        assertNull(navigator.newContact)
    }

    @Test
    fun aConversationThatExistsIsKeptWhenGoingElsewhere() {
        navigator.open(contact("bob", preview = false))
        navigator.open(Destination.Conversation("carol"))
        assertEquals(listOf(Destination.Home, Destination.Conversation("bob"), Destination.Conversation("carol")), navigator.stack.toList())
        assertNull(navigator.newContact)
    }

    @Test
    fun backEndsTheCheck() {
        navigator.open(contact("bob", preview = true))
        navigator.back()
        assertEquals(Destination.Home, navigator.current)
        assertNull(navigator.newContact)
        navigator.back()
        assertEquals(listOf(Destination.Home), navigator.stack.toList())
    }
}
