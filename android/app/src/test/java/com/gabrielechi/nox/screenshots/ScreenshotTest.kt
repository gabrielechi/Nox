package com.gabrielechi.nox.screenshots

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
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
import com.gabrielechi.nox.ui.chats.NewChatEntry
import com.gabrielechi.nox.ui.chats.NewChatUiState
import com.gabrielechi.nox.ui.components.GraphPaper
import com.gabrielechi.nox.ui.components.NavItem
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
import com.gabrielechi.nox.ui.main.HomeFrame
import com.gabrielechi.nox.ui.navigation.HomeTab
import com.gabrielechi.nox.ui.settings.SettingsActions
import com.gabrielechi.nox.ui.settings.SettingsScreen
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.theme.ThemeMode
import com.gabrielechi.nox.ui.verify.FingerprintCheckState
import com.gabrielechi.nox.ui.verify.VerifyKind
import com.gabrielechi.nox.ui.verify.VerifyTarget
import com.gabrielechi.nox.ui.windowLayout
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import java.util.TimeZone
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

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
    fun chats() = shot("05_chats") { Home(HomeTab.Chats) { ChatListScreen(ChatListUiState("gabriele", Samples.rows), {}, {}, NoNewChat.entry) } }

    @Test
    fun chatsEmpty() = shot("06_chats_empty") {
        Home(HomeTab.Chats) { ChatListScreen(ChatListUiState("gabriele", emptyList(), connected = false, newChat = NewChatUiState()), {}, {}, NoNewChat.entry) }
    }

    @Test
    fun chatsNewChat() = shot("14_chats_new_chat") {
        val bar = NewChatUiState("marco.rosi", error = Texts.t("RecipientNotFoundOrMissingThe"))
        Home(HomeTab.Chats) { ChatListScreen(ChatListUiState("gabriele", Samples.rows, newChat = bar), {}, {}, NoNewChat.entry) }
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
    fun contacts() = shot("11_contacts") { Home(HomeTab.Contacts) { ContactsScreen(Samples.contacts, onSelect = {}) } }

    @Test
    fun settings() = shot("12_settings") { Home(HomeTab.Settings) { SettingsScreen(Samples.settings(mode), NoSettings) } }

    @Test
    fun lock() = shot("13_lock") { LockScreen("gabriele") {} }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun modes() = listOf(arrayOf<Any>(ThemeMode.Dark), arrayOf<Any>(ThemeMode.Light))
    }
}

/** A page of the home with its navigation, laid out for the window of the test. */
@Composable
internal fun Home(tab: HomeTab, page: @Composable () -> Unit) {
    GraphPaper(Modifier.fillMaxSize()) {
        HomeFrame(
            layout = windowLayout(),
            items = listOf(
                NavItem(HomeTab.Chats.name, "Chat", NoxIcons.Message, badge = if (tab != HomeTab.Chats) 3 else 0),
                NavItem(HomeTab.Contacts.name, "Contatti", NoxIcons.Users),
                NavItem(HomeTab.Settings.name, "Impostazioni", NoxIcons.Settings),
            ),
            tab = tab,
            username = "gabriele",
            onTab = {},
        ) { page() }
    }
}

internal object NoAuth : AuthActions {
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

internal object NoNewChat : NewChatActions {
    val entry = NewChatEntry(this, onOpen = {}, onClose = {})
    override fun usernameChanged(value: String) = Unit
    override fun start() = Unit
    override fun startWithSelf() = Unit
}

internal object NoConversation : ConversationActions {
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

internal object NoSettings : SettingsActions {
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
