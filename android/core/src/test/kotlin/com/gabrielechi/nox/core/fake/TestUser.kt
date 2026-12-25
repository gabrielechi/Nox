package com.gabrielechi.nox.core.fake

import com.gabrielechi.nox.core.account.AccountService
import com.gabrielechi.nox.core.account.IdentityChoice
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.api.SendChatMessageRequest
import com.gabrielechi.nox.core.chat.ChatMessage
import com.gabrielechi.nox.core.chat.ChatService
import com.gabrielechi.nox.core.chat.ThumbnailMaker
import com.gabrielechi.nox.core.chat.TransferKeyExchange
import com.gabrielechi.nox.core.crypto.MessagePadding
import com.gabrielechi.nox.core.crypto.Pqxdh
import com.gabrielechi.nox.core.vault.VaultSession
import java.io.File

/** A NOX user on one device, without an interface: real keys, vault, archive and media folder under [directory]. */
class TestUser private constructor(val name: String, val api: ApiClient, val vault: VaultSession, val chat: ChatService, val directory: File) : AutoCloseable {
    val mediaDirectory: File get() = chat.media.directory

    fun messages(other: TestUser): List<ChatMessage> = chat.store.messages(other.name)
    fun last(other: TestUser): ChatMessage = messages(other).last()

    /** The fingerprint of [other] compared: it can be written to, and what it sends is trusted. */
    suspend fun trust(other: TestUser) {
        chat.startChat(chat.checkRecipient(other.name))
    }

    /** Sends a body written by hand, as another (or a dishonest) client could. */
    suspend fun sendBody(to: TestUser, json: String) {
        val bundle = TransferKeyExchange.bundle(api, to.name)
        val sealed = vault.edit { keys ->
            Pqxdh.seal(TransferKeyExchange.senderIdentity(name, keys), TransferKeyExchange.toPqxdhBundle(bundle), MessagePadding.pad(json.encodeToByteArray()))
        }
        api.sendChatMessage(SendChatMessageRequest(to.name, sealed.serializedHeader, sealed.ciphertext))
    }

    override fun close() {
        chat.store.close()
        vault.close()
    }

    companion object {
        const val PASSWORD = "Correct-Horse-42!"

        suspend fun register(serverUrl: String, name: String, directory: File, thumbnails: ThumbnailMaker? = null): TestUser {
            AccountService(ApiClient()).apply {
                connect(serverUrl)
                register(serverUrl, name, PASSWORD)
            }
            return signIn(serverUrl, name, directory, thumbnails)
        }

        suspend fun signIn(serverUrl: String, name: String, directory: File, thumbnails: ThumbnailMaker? = null): TestUser {
            val api = ApiClient()
            val vault = AccountService(api).signIn(serverUrl, name, PASSWORD) { IdentityChoice.Cancel }.vault
            return TestUser(name, api, vault, openChat(api, vault, directory, serverUrl, name, thumbnails), directory)
        }
    }
}
