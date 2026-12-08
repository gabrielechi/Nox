package com.gabrielechi.nox.ui.navigation

import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf

/** Something asked from outside the app: a tapped notification or files shared from another app. */
sealed interface LaunchRequest {
    data class OpenConversation(val username: String) : LaunchRequest
    data class Share(val uris: List<Uri>, val text: String?) : LaunchRequest
}

sealed interface Destination {
    data object Home : Destination
    data class Conversation(val username: String) : Destination
}

enum class HomeTab { Chats, Contacts, Settings }

/** The back stack of the signed-in app (the activity handles configuration changes itself). */
@Stable
class Navigator {
    val stack = mutableStateListOf<Destination>(Destination.Home)

    val current: Destination get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1

    fun open(destination: Destination) {
        if (current == destination) return
        stack.remove(destination)
        stack.add(destination)
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    fun home() {
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
    }
}
