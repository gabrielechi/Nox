package com.gabrielechi.nox.ui.navigation

import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.gabrielechi.nox.core.chat.RecipientCheck

/** Something asked from outside the app: a tapped notification or files shared from another app. */
sealed interface LaunchRequest {
    data class OpenConversation(val username: String) : LaunchRequest
    data class Share(val uris: List<Uri>, val text: String?) : LaunchRequest
}

sealed interface Destination {
    data object Home : Destination
    data class Conversation(val username: String) : Destination
}

/**
 * "New chat" with someone not trusted yet: the fingerprint is compared in their conversation. With [preview] that
 * conversation does not exist yet: nothing is stored until the fingerprint matches, and it closes with the check.
 */
data class NewContact(val check: RecipientCheck, val preview: Boolean) {
    val username: String get() = check.username
}

enum class HomeTab { Chats, Contacts, Settings }

/** The back stack of the signed-in app (the activity handles configuration changes itself). */
@Stable
class Navigator {
    val stack = mutableStateListOf<Destination>(Destination.Home)

    val current: Destination get() = stack.last()
    val previous: Destination? get() = stack.getOrNull(stack.size - 2)
    val canGoBack: Boolean get() = stack.size > 1

    /** The check asked by "New chat", while its conversation is open. */
    var newContact by mutableStateOf<NewContact?>(null)
        private set

    /** Counts the back gestures begun and then given up: the page on screen has to run back into place. */
    var cancelledBacks by mutableIntStateOf(0)
        private set

    fun cancelBack() {
        cancelledBacks++
    }

    fun open(destination: Destination) {
        if (current == destination) return
        leaveNewContact()
        stack.remove(destination)
        stack.add(destination)
    }

    fun open(contact: NewContact) {
        open(Destination.Conversation(contact.username))
        newContact = contact
    }

    /** The check of [newContact] is over and its conversation stays open. */
    fun newContactChecked() {
        newContact = null
    }

    fun back() {
        if (stack.size <= 1) return
        newContact = null
        stack.removeAt(stack.lastIndex)
    }

    fun home() {
        newContact = null
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    /** Going elsewhere ends the check: a conversation that was only a preview does not stay in the back stack. */
    private fun leaveNewContact() {
        val contact = newContact ?: return
        newContact = null
        if (contact.preview) stack.remove(Destination.Conversation(contact.username))
    }
}
