package com.gabrielechi.nox.core.fake

import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.chat.ChatMediaStore
import com.gabrielechi.nox.core.chat.ChatService
import com.gabrielechi.nox.core.chat.ChatStore
import com.gabrielechi.nox.core.chat.DirectoryAttachmentStorage
import com.gabrielechi.nox.core.chat.ThumbnailMaker
import com.gabrielechi.nox.core.vault.PreKeyManager
import com.gabrielechi.nox.core.vault.VaultSession
import java.io.File

/** The chat of a signed-in user, everything under [directory]: archive, "media", "downloads" and "work". */
fun openChat(api: ApiClient, vault: VaultSession, directory: File, serverUrl: String, username: String, thumbnails: ThumbnailMaker? = null): ChatService {
    val payloadKey = vault.payloadKey
    val storage = DirectoryAttachmentStorage(File(directory, "downloads"), File(directory, "work"))
    val store = ChatStore.open(ChatStore.defaultFile(directory, serverUrl, username), ChatStore.deriveStoreKey(payloadKey))
    val media = ChatMediaStore(
        ChatMediaStore.defaultDirectory(File(directory, "media"), serverUrl, username), ChatMediaStore.deriveFolderKey(payloadKey), storage,
    )
    return ChatService(api, vault, store, media, PreKeyManager(), storage, thumbnails)
}
