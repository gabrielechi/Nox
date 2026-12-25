package com.gabrielechi.nox.screenshots

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onRoot
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.ui.LocalLanguage
import com.gabrielechi.nox.ui.LocalNotices
import com.gabrielechi.nox.ui.Notices
import com.gabrielechi.nox.ui.chats.ChatListScreen
import com.gabrielechi.nox.ui.chats.ChatListUiState
import com.gabrielechi.nox.ui.chats.NewChatEntry
import com.gabrielechi.nox.ui.chats.NewChatUiState
import com.gabrielechi.nox.ui.contacts.ContactsScreen
import com.gabrielechi.nox.ui.conversation.ChatItems
import com.gabrielechi.nox.ui.conversation.ConversationScreen
import com.gabrielechi.nox.ui.conversation.ConversationUiState
import com.gabrielechi.nox.ui.lock.LockScreen
import com.gabrielechi.nox.ui.main.ChatPanes
import com.gabrielechi.nox.ui.main.StartChatPage
import com.gabrielechi.nox.ui.navigation.Destination
import com.gabrielechi.nox.ui.navigation.HomeTab
import com.gabrielechi.nox.ui.settings.SettingsScreen
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.theme.ThemeMode
import com.gabrielechi.nox.ui.verify.FingerprintCheckState
import com.gabrielechi.nox.ui.verify.VerifyKind
import com.gabrielechi.nox.ui.verify.VerifyTarget
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The signed-in pages in the wider windows: small and large tablets, upright and sideways, and a phone sideways. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class TabletScreenshotTest(private val device: Device) {
    enum class Device(val qualifiers: String, val twoPanes: Boolean, val theme: ThemeMode) {
        SmallTablet("w600dp-h960dp-port-xhdpi", false, ThemeMode.Dark),
        Tablet("w800dp-h1280dp-port-xhdpi", true, ThemeMode.Light),
        TabletSideways("w1280dp-h800dp-land-xhdpi", true, ThemeMode.Dark),
        PhoneSideways("w915dp-h412dp-land-420dpi", true, ThemeMode.Light),
    }

    private val qualifiers = RuntimeEnvironment.setQualifiers(device.qualifiers)

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun setUp() = Texts.apply(Texts.ITALIAN)

    private fun shot(name: String, ready: () -> Boolean = { true }, content: @Composable () -> Unit) {
        compose.setContent {
            val scope = rememberCoroutineScope()
            NoxTheme(mode = device.theme) {
                CompositionLocalProvider(LocalLanguage provides Texts.ITALIAN, LocalNotices provides Notices(scope)) { content() }
            }
        }
        compose.waitUntil(name, 10_000, ready)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/wide_${device.name.lowercase()}_$name.png")
    }

    @Composable
    private fun Chats(open: String?) {
        val list: @Composable () -> Unit = {
            val entry = NewChatEntry(NoNewChat, onOpen = {}, onClose = {}, beside = device.twoPanes)
            ChatListScreen(ChatListUiState("gabriele", Samples.rows), {}, {}, entry, selected = open)
        }
        Home(HomeTab.Chats) {
            if (!device.twoPanes) return@Home list()
            ChatPanes(if (open == null) Destination.Home else Destination.Conversation(open), list) { destination ->
                if (destination is Destination.Conversation) {
                    ConversationScreen(
                        ConversationUiState(
                            username = destination.username, title = destination.username, verified = true, fingerprint = "A1",
                            items = ChatItems.build(Samples.conversation(), Samples.unreadId),
                        ),
                        NoConversation,
                        showBack = false,
                    )
                } else {
                    StartChatPage(NewChatUiState(), NoNewChat, focus = 0)
                }
            }
        }
    }

    @Test
    fun chats() = shot("chats") { Chats(open = null) }

    @Test
    fun conversation() = shot("conversation") { Chats(open = "giulia") }

    /** The fingerprint check of someone new, in place of the composer. */
    @Test
    fun check() = shot("check") {
        val state = ConversationUiState(
            username = "marco.rossi", title = "marco.rossi", preview = true,
            check = FingerprintCheckState(VerifyTarget("marco.rossi", Samples.FINGERPRINT, VerifyKind.FirstUse), code = "B9"),
        )
        Home(HomeTab.Chats) {
            if (!device.twoPanes) return@Home ConversationScreen(state, NoConversation, autoFocus = false)
            val entry = NewChatEntry(NoNewChat, onOpen = {}, onClose = {}, beside = true)
            ChatPanes(Destination.Conversation("marco.rossi"), { ChatListScreen(ChatListUiState("gabriele", Samples.rows), {}, {}, entry) }) {
                ConversationScreen(state, NoConversation, autoFocus = false, showBack = false)
            }
        }
    }

    @Test
    fun contacts() = shot("contacts") { Home(HomeTab.Contacts) { ContactsScreen(Samples.contacts, onSelect = {}) } }

    @Test
    fun settings() = shot("settings") { Home(HomeTab.Settings) { SettingsScreen(Samples.settings(device.theme), NoSettings) } }

    /** Over the list and the conversation. */
    @Test
    fun viewer() {
        val photo = File(folder.root, "tramonto_lago.jpg").apply { writeBytes(Samples.photo()) }
        shot("viewer", { compose.onAllNodesWithContentDescription(photo.name).fetchSemanticsNodes().isNotEmpty() }) {
            Viewer(photo, Samples.photoMessage(), others = 6)
        }
    }

    @Test
    fun lock() = shot("lock") { LockScreen("gabriele") {} }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun devices() = Device.entries.map { arrayOf<Any>(it) }
    }
}
