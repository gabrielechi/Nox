package com.gabrielechi.nox.screenshots

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.ui.LocalLanguage
import com.gabrielechi.nox.ui.LocalNotices
import com.gabrielechi.nox.ui.Notices
import com.gabrielechi.nox.ui.auth.AuthBusy
import com.gabrielechi.nox.ui.auth.AuthScreen
import com.gabrielechi.nox.ui.auth.AuthStep
import com.gabrielechi.nox.ui.auth.AuthUiState
import com.gabrielechi.nox.ui.chats.ChatListScreen
import com.gabrielechi.nox.ui.chats.ChatListUiState
import com.gabrielechi.nox.ui.chats.NewChatUiState
import com.gabrielechi.nox.ui.conversation.ConversationScreen
import com.gabrielechi.nox.ui.conversation.ConversationUiState
import com.gabrielechi.nox.ui.main.StartChatPage
import com.gabrielechi.nox.ui.navigation.HomeTab
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.theme.ThemeMode
import com.gabrielechi.nox.ui.verify.FingerprintCheckState
import com.gabrielechi.nox.ui.verify.VerifyKind
import com.gabrielechi.nox.ui.verify.VerifyTarget
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The screens where one types, on phones and tablets, with and without the keyboard: whatever is focused, the field and
 * its button must be whole above the keyboard, without scrolling by hand. Also writes the screenshots `auth_<device>_*`.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class KeyboardLayoutTest(private val device: Device) {
    /** [keyboard] is the height in dp of the keyboard with its suggestions, as Gboard draws it on that screen. */
    enum class Device(val qualifiers: String, val keyboard: Int, val theme: ThemeMode) {
        SmallPhone("w360dp-h640dp-port-xhdpi", 270, ThemeMode.Dark),
        Phone("w412dp-h915dp-port-420dpi", 330, ThemeMode.Dark),
        PhoneSideways("w915dp-h412dp-land-420dpi", 200, ThemeMode.Light),
        Tablet("w800dp-h1280dp-port-xhdpi", 400, ThemeMode.Light),
        TabletSideways("w1280dp-h800dp-land-xhdpi", 390, ThemeMode.Dark),
    }

    private val qualifiers = RuntimeEnvironment.setQualifiers(device.qualifiers)

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(AuthUiState())
    private val signIn = AuthUiState(
        step = AuthStep.SignIn, server = "nox.example.com", serverUrl = "https://nox.example.com",
        username = "gabriele", password = "correct horse", canRemember = true,
    )

    @Before
    fun setUp() = Texts.apply(Texts.ITALIAN)

    private fun show(initial: AuthUiState) {
        state = initial
        show { AuthScreen(state, NoAuth, onLanguage = {}, language = "it") }
    }

    private fun show(content: @Composable () -> Unit) {
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            val scope = rememberCoroutineScope()
            NoxTheme(mode = device.theme) {
                CompositionLocalProvider(LocalLanguage provides Texts.ITALIAN, LocalNotices provides Notices(scope)) {
                    content()
                }
            }
        }
        insets(keyboard = 0)
    }

    private val density get() = compose.activity.resources.displayMetrics.density

    private fun insets(keyboard: Int) {
        compose.runOnUiThread {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, (28 * density).toInt(), 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, (24 * density).toInt()))
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, (keyboard * density).toInt()))
                .setVisible(WindowInsetsCompat.Type.ime(), keyboard > 0)
                .build()
            ViewCompat.dispatchApplyWindowInsets(compose.activity.window.decorView, insets)
        }
        compose.waitForIdle()
    }

    private fun shot(name: String) = compose.onRoot().captureRoboImage("screenshots/auth_${device.name.lowercase()}_$name.png")

    /** Focuses the field, opens the keyboard and requires the field and [button] whole between the status bar and it. */
    private fun typing(field: Int, button: String?) {
        compose.onAllNodes(hasSetTextAction())[field].performSemanticsAction(SemanticsActions.RequestFocus)
        insets(keyboard = device.keyboard)
        requireWhole(field, button)
    }

    private fun requireWhole(field: Int, button: String?) {
        val height = compose.onRoot().fetchSemanticsNode().boundsInRoot.height
        val top = 28 * density
        val bottom = height - device.keyboard * density
        val nodes = listOf(hasSetTextAction() to field) + if (button != null) listOf(hasText(button).and(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)) to 0) else emptyList()
        for ((matcher, index) in nodes) {
            val node = compose.onAllNodes(matcher)[index].fetchSemanticsNode()
            val whole = Rect(node.positionInRoot, androidx.compose.ui.geometry.Size(node.size.width.toFloat(), node.size.height.toFloat()))
            assertTrue("$device: $whole not between $top and $bottom", whole.top >= top - 1 && whole.bottom <= bottom + 1)
        }
    }

    private fun t(key: String) = Texts.t(key)

    @Test
    fun server() {
        show(AuthUiState())
        shot("server")
        typing(0, t("Connect"))
        shot("server_keyboard")
    }

    @Test
    fun username() {
        show(AuthUiState(step = AuthStep.Username, server = "http://192.168.1.10:5080", serverUrl = "http://192.168.1.10:5080", username = "gabriele"))
        typing(0, t("Continue").removeSuffix("→").trim())
        shot("username_keyboard")
    }

    @Test
    fun password() {
        show(signIn)
        shot("password")
        typing(0, t("SignIn"))
        shot("password_keyboard")
    }

    @Test
    fun wrongPassword() {
        show(signIn)
        typing(0, t("SignIn"))
        // The error appears under the field with the keyboard already open: the group grows and stays visible.
        state = signIn.copy(error = "Password errata.")
        compose.waitForIdle()
        typing(0, t("SignIn"))
        shot("password_error")
    }

    @Test
    fun register() {
        show(signIn.copy(step = AuthStep.Register, username = "giulia", password = "Notte-Stellata42", confirm = "Notte-Stellata42", strength = 3))
        shot("register")
        typing(0, null)
        typing(1, t("Register"))
        shot("register_keyboard")
    }

    /** Closed and opened again at once, the keyboard may not come back: the focus goes from field to field. */
    @Test
    fun theKeyboardStaysOpenFromOneStepToTheNext() {
        val server = AuthUiState(server = "http://192.168.1.10:5080")
        show(server)
        typing(0, t("Connect"))
        fun next(busy: AuthUiState, step: AuthUiState, button: String?) {
            state = busy
            compose.waitForIdle()
            compose.onAllNodes(hasSetTextAction())[0].assertIsFocused()
            state = step
            compose.waitForIdle()
            compose.onAllNodes(hasSetTextAction())[0].assertIsFocused()
            requireWhole(0, button)
        }
        val username = server.copy(step = AuthStep.Username, serverUrl = server.server, username = "giulia")
        next(server.copy(busy = AuthBusy.Connecting), username, t("Continue").removeSuffix("→").trim())
        next(username.copy(busy = AuthBusy.Checking), username.copy(step = AuthStep.Register), null)
        state = username
        compose.waitForIdle()
        next(username.copy(busy = AuthBusy.Checking), username.copy(step = AuthStep.SignIn, canRemember = true), t("SignIn"))
    }

    @Test
    fun unlocking() {
        compose.mainClock.autoAdvance = false
        show(signIn.copy(busy = AuthBusy.SigningIn))
        compose.mainClock.advanceTimeBy(900)
        shot("unlocking")
    }

    /** The four boxes of the fingerprint check, at the end of a card taller than the space left on a small phone. */
    @Test
    fun fingerprintCheck() {
        val check = FingerprintCheckState(VerifyTarget("marco.rossi", Samples.FINGERPRINT, VerifyKind.FirstUse), code = "B9E5", codeError = true, error = t("TheCharactersDoNotMatchCheck"))
        show { ConversationScreen(ConversationUiState("marco.rossi", "marco.rossi", preview = true, check = check), NoConversation, autoFocus = false) }
        typing(0, null)
        shot("check_keyboard")
    }

    @Test
    fun newChat() {
        val twoPanes = device.qualifiers.substringAfter('w').substringBefore("dp").toInt() >= 720
        show {
            Home(HomeTab.Chats) {
                if (twoPanes) StartChatPage(NewChatUiState("marco"), NoNewChat, focus = 0)
                else ChatListScreen(ChatListUiState("gabriele", Samples.rows, newChat = NewChatUiState("marco")), {}, {}, NoNewChat.entry)
            }
        }
        typing(0, null)
        shot("new_chat_keyboard")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun devices() = Device.entries.map { arrayOf(it) }
    }
}
