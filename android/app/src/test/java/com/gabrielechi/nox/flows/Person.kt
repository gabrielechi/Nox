package com.gabrielechi.nox.flows

import com.gabrielechi.nox.core.account.AccountService
import com.gabrielechi.nox.core.account.IdentityChoice
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.chat.ChatService
import com.gabrielechi.nox.core.fake.FakeNoxServer
import com.gabrielechi.nox.core.fake.openChat
import com.gabrielechi.nox.core.vault.IdentityKeys
import com.gabrielechi.nox.core.vault.VaultSession
import java.io.File

/** Another NOX user, on another device: real keys, vault and archive, no interface. */
class Person private constructor(val name: String, private val vault: VaultSession, val chat: ChatService) : AutoCloseable {
    suspend fun fingerprint(): String = vault.edit { IdentityKeys.fingerprint(name, it) }

    suspend fun writeTo(other: String, text: String) {
        chat.startChat(chat.checkRecipient(other))
        chat.sendText(other, text)
    }

    override fun close() {
        chat.store.close()
        vault.close()
    }

    companion object {
        const val PASSWORD = "Correct-Horse-42!"

        suspend fun register(server: FakeNoxServer, name: String) {
            val api = ApiClient()
            AccountService(api).apply {
                connect(server.url)
                register(server.url, name, PASSWORD)
            }
        }

        suspend fun signIn(server: FakeNoxServer, name: String, directory: File): Person {
            val api = ApiClient()
            val vault = AccountService(api).signIn(server.url, name, PASSWORD) { IdentityChoice.Cancel }.vault
            return Person(name, vault, openChat(api, vault, directory, server.url, name))
        }
    }
}
