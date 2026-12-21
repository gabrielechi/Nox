package com.gabrielechi.nox.screenshots

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.core.account.IdentityChoice
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.data.AppSettings
import com.gabrielechi.nox.ui.LocalLanguage
import com.gabrielechi.nox.ui.LocalNotices
import com.gabrielechi.nox.ui.Notices
import com.gabrielechi.nox.ui.auth.AuthActions
import com.gabrielechi.nox.ui.auth.AuthBusy
import com.gabrielechi.nox.ui.auth.AuthScreen
import com.gabrielechi.nox.ui.auth.AuthStep
import com.gabrielechi.nox.ui.auth.AuthUiState
import com.gabrielechi.nox.ui.chats.ChatListScreen
import com.gabrielechi.nox.ui.chats.ChatListUiState
import com.gabrielechi.nox.ui.chats.NewChatActions
import com.gabrielechi.nox.ui.chats.NewChatUiState
import com.gabrielechi.nox.ui.components.AuroraBackground
import com.gabrielechi.nox.ui.components.EdgeFade
import com.gabrielechi.nox.ui.components.NavItem
import com.gabrielechi.nox.ui.components.PillNavigationBar
import com.gabrielechi.nox.ui.contacts.ContactRow
import com.gabrielechi.nox.ui.contacts.ContactsScreen
import com.gabrielechi.nox.ui.conversation.ChatItem
import com.gabrielechi.nox.ui.conversation.ChatItems
import com.gabrielechi.nox.ui.conversation.ConversationActions
import com.gabrielechi.nox.ui.conversation.ConversationBanner
import com.gabrielechi.nox.ui.conversation.ConversationScreen
import com.gabrielechi.nox.ui.conversation.ConversationUiState
import com.gabrielechi.nox.ui.conversation.StagedFile
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.lock.LockScreen
import com.gabrielechi.nox.ui.settings.SettingsActions
import com.gabrielechi.nox.ui.settings.SettingsScreen
import com.gabrielechi.nox.ui.settings.SettingsUiState
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.theme.ThemeMode
import com.gabrielechi.nox.ui.verify.FingerprintCheckState
import com.gabrielechi.nox.ui.verify.VerifyKind
import com.gabrielechi.nox.ui.verify.VerifyTarget
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.TimeZone

/**
 * Screenshots of every screen, dark ("Notte") and light ("Carta"), drawn by Robolectric with the real fonts and
 * icons: `./gradlew :app:recordRoborazziDebug` writes them in app/screenshots.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = RobolectricDeviceQualifiers.Pixel7, application = android.app.Application::class)
class ScreenshotTest(private val mode: ThemeMode) {
    @get:Rule
    val compose = createComposeRule()

    private val suffix get() = mode.name.lowercase()

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Rome"))
        Texts.apply(Texts.ITALIAN)
    }

    private fun shot(name: String, content: @Composable () -> Unit) {
        compose.setContent {
            val scope = rememberCoroutineScope()
            NoxTheme(mode = mode) {
                CompositionLocalProvider(LocalLanguage provides Texts.ITALIAN, LocalNotices provides Notices(scope)) {
                    content()
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/${name}_$suffix.png")
    }

    @Test
    fun authServer() = shot("01_auth_server") {
        AuthScreen(AuthUiState(server = "nox.example.com"), NoAuth, onLanguage = {}, language = "it")
    }

    @Test
    fun authSignIn() = shot("02_auth_sign_in") {
        AuthScreen(
            AuthUiState(step = AuthStep.SignIn, server = "nox.example.com", serverUrl = "https://nox.example.com", username = "gabriele", password = "correct horse", canRemember = true, hasSavedPassword = true),
            NoAuth, onLanguage = {}, language = "it",
        )
    }

    @Test
    fun authRegister() = shot("03_auth_register") {
        AuthScreen(
            AuthUiState(step = AuthStep.Register, server = "nox.example.com", serverUrl = "https://nox.example.com", username = "giulia", password = "Notte-Stellata42", confirm = "Notte-Stellata4", strength = 3),
            NoAuth, onLanguage = {}, language = "it",
        )
    }

    @Test
    fun authUnlocking() = shot("04_auth_unlocking") {
        AuthScreen(
            AuthUiState(step = AuthStep.SignIn, serverUrl = "https://nox.example.com", username = "gabriele", busy = AuthBusy.SigningIn),
            NoAuth, onLanguage = {}, language = "it",
        )
    }

    @Test
    fun chats() = shot("05_chats") { Home { ChatListScreen(ChatListUiState("gabriele", Samples.rows), {}, {}, NoNewChat, {}) } }

    @Test
    fun chatsEmpty() = shot("06_chats_empty") {
        Home { ChatListScreen(ChatListUiState("gabriele", emptyList(), connected = false, newChat = NewChatUiState()), {}, {}, NoNewChat, {}) }
    }

    @Test
    fun chatsNewChat() = shot("14_chats_new_chat") {
        val bar = NewChatUiState("marco.rosi", error = Texts.t("RecipientNotFoundOrMissingThe"))
        Home { ChatListScreen(ChatListUiState("gabriele", Samples.rows, newChat = bar), {}, {}, NoNewChat, {}) }
    }

    @Test
    fun conversation() = shot("07_conversation") {
        val messages = Samples.conversation()
        val items = ChatItems.build(messages, Samples.unreadId)
        val sending = (items.first { it is ChatItem.Bubble && it.message.attachment?.fileName == "Preventivo_2027.pdf" } as ChatItem.Bubble).message.localId
        ConversationScreen(
            ConversationUiState(
                username = "giulia",
                title = "giulia",
                verified = true,
                fingerprint = "A1",
                items = items,
                progress = mapOf(sending to 0.0f).filterValues { false },
                text = "",
            ),
            NoConversation,
        )
    }

    @Test
    fun conversationComposing() = shot("08_conversation_composing") {
        ConversationScreen(
            ConversationUiState(
                username = "marco.rossi",
                title = "marco.rossi",
                banner = ConversationBanner.NewContact,
                items = ChatItems.build(Samples.conversation().take(3), null),
                text = "Ti giro anche la presentazione, è un po' pesante",
                staged = listOf(StagedFile("1", "Presentazione Q1.pptx", 18_400_000), StagedFile("2", "logo.png", 120_000)),
            ),
            NoConversation,
        )
    }

    @Test
    fun conversationIdentityChanged() = shot("09_conversation_identity_changed") {
        ConversationScreen(
            ConversationUiState(
                username = "elena_b",
                title = "elena_b",
                banner = ConversationBanner.IdentityChanged,
                canWrite = false,
                items = ChatItems.build(Samples.conversation().take(2), null),
            ),
            NoConversation,
        )
    }

    /** Someone new: the fingerprint is compared in the conversation, which does not exist yet. */
    @Test
    fun verify() = shot("10_verify") {
        ConversationScreen(
            ConversationUiState(
                username = "marco.rossi",
                title = "marco.rossi",
                preview = true,
                check = FingerprintCheckState(VerifyTarget("marco.rossi", Samples.FINGERPRINT, VerifyKind.FirstUse), code = "B9"),
            ),
            NoConversation,
            autoFocus = false,
        )
    }

    /** The keys of a contact changed, and the characters typed do not match. */
    @Test
    fun verifyChangedKeys() = shot("15_verify_changed_keys") {
        ConversationScreen(
            ConversationUiState(
                username = "elena_b",
                title = "elena_b",
                banner = ConversationBanner.IdentityChanged,
                canWrite = false,
                items = ChatItems.build(Samples.conversation().take(2), null),
                check = FingerprintCheckState(
                    VerifyTarget("elena_b", Samples.FINGERPRINT, VerifyKind.PendingIdentity),
                    code = "B9E5", codeError = true, error = Texts.t("TheCharactersDoNotMatchCheck"),
                ),
            ),
            NoConversation,
            autoFocus = false,
        )
    }

    @Test
    fun authPublicServer() = shot("16_auth_public_server") {
        AuthScreen(AuthUiState(usePublicServer = true, server = "srv2.noxft.it", busy = AuthBusy.Connecting), NoAuth, onLanguage = {}, language = "it")
    }

    @Test
    fun contacts() = shot("11_contacts") {
        Home(selected = "contacts") {
            ContactsScreen(
                listOf(
                    ContactRow("giulia", Samples.FINGERPRINT, Instant.parse("2026-10-02T10:00:00Z"), true),
                    ContactRow("lucab", Samples.OWN_FINGERPRINT, Instant.parse("2026-11-12T10:00:00Z"), true),
                    ContactRow("marco.rossi", "A4C1 0E9B 77D2 5F10 C3A8 E4B6 1D09 F27C", Instant.parse("2025-03-02T10:00:00Z"), false),
                    ContactRow("team-ops", "9B2E 4C7A D1F0 63E8 B5A2 0C9D 7E41 F8B3 26AD 5C0E 91F7 B3D4 E8A6 2C15 7F09 D4B1", Instant.parse("2026-12-01T10:00:00Z"), true),
                ),
                onSelect = {},
            )
        }
    }

    @Test
    fun settings() = shot("12_settings") {
        Home(selected = "settings") {
            SettingsScreen(
                SettingsUiState(
                    username = "gabriele",
                    server = "nox.example.com",
                    fingerprint = Samples.OWN_FINGERPRINT,
                    settings = AppSettings(theme = mode, backgroundConnection = true, appLock = true),
                    version = "5.2.0",
                    archiveStats = "1,2 MB · 6 conversazioni · 418 messaggi",
                    hasSavedPassword = true,
                    newVersion = "5.6.3",
                ),
                NoSettings,
            )
        }
    }

    @Test
    fun lock() = shot("13_lock") { LockScreen("gabriele") {} }

    @Composable
    private fun Home(selected: String = "chats", content: @Composable () -> Unit) {
        AuroraBackground(Modifier.fillMaxSize(), strength = 0.55f) {
            content()
            EdgeFade(Modifier.align(androidx.compose.ui.Alignment.BottomCenter).height(140.dp), towardsBottom = true)
            Box(Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(bottom = 30.dp)) {
                PillNavigationBar(
                    listOf(
                        NavItem("chats", "Chat", NoxIcons.Message, badge = if (selected != "chats") 3 else 0),
                        NavItem("contacts", "Contatti", NoxIcons.Users),
                        NavItem("settings", "Impostazioni", NoxIcons.Settings),
                    ),
                    selected = selected,
                    onSelect = {},
                )
            }
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun modes() = listOf(arrayOf<Any>(ThemeMode.Dark), arrayOf<Any>(ThemeMode.Light))
    }
}

private object NoAuth : AuthActions {
    override fun serverChanged(value: String) = Unit
    override fun usePublicServerChanged(value: Boolean) = Unit
    override fun usernameChanged(value: String) = Unit
    override fun passwordChanged(value: String) = Unit
    override fun confirmChanged(value: String) = Unit
    override fun rememberChanged(value: Boolean) = Unit
    override fun connect() = Unit
    override fun submitUsername() = Unit
    override fun signIn() = Unit
    override fun unlockWithBiometrics() = Unit
    override fun register() = Unit
    override fun back() = Unit
    override fun changeServer() = Unit
    override fun otherAccount() = Unit
    override fun resolveMismatch(choice: IdentityChoice) = Unit
    override fun confirmReplacement(confirmed: Boolean) = Unit
    override fun resolveArchive(startOver: Boolean) = Unit
}

private object NoNewChat : NewChatActions {
    override fun usernameChanged(value: String) = Unit
    override fun start() = Unit
    override fun startWithSelf() = Unit
}

private object NoConversation : ConversationActions {
    override fun back() = Unit
    override fun verify() = Unit
    override fun checkCode(value: String) = Unit
    override fun cancelCheck() = Unit
    override fun ignoreIdentity() = Unit
    override fun text(value: String) = Unit
    override fun send() = Unit
    override fun pickMedia() = Unit
    override fun pickFiles() = Unit
    override fun removeStaged(file: StagedFile) = Unit
    override fun clear() = Unit
    override fun delete() = Unit
    override fun onLongPress(item: ChatItem.Bubble) = Unit
    override fun onRetry(item: ChatItem.Bubble) = Unit
    override fun onDownload(item: ChatItem.Bubble) = Unit
    override fun onOpen(item: ChatItem.Bubble) = Unit
}

private object NoSettings : SettingsActions {
    override fun update(change: (AppSettings) -> AppSettings) = Unit
    override fun copyFingerprint() = Unit
    override fun allowNotifications() = Unit
    override fun forgetPassword() = Unit
    override fun exportArchive() = Unit
    override fun importArchive() = Unit
    override fun downloadUpdate() = Unit
    override fun licenses() = Unit
    override fun logout() = Unit
}
