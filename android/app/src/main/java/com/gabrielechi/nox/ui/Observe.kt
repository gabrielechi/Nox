package com.gabrielechi.nox.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.gabrielechi.nox.core.chat.ChatStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A value read from the chat archive, computed again (off the main thread) every time the archive changes or one of
 * [keys] does. [initial] is shown until the first computation ends.
 */
@Composable
fun <T> rememberArchiveValue(store: ChatStore, initial: T, vararg keys: Any?, compute: suspend () -> T): State<T> {
    val revision by store.revision.collectAsState()
    return produceState(initial, store, revision, *keys) {
        value = withContext(Dispatchers.Default) { compute() }
    }
}
