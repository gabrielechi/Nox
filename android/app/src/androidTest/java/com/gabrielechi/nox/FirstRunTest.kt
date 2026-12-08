package com.gabrielechi.nox

import android.Manifest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToLog
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.gabrielechi.nox.core.i18n.Texts
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.util.UUID

/**
 * The real app on a device, against a real NOX server: first start, new account, the keys generated and published,
 * and a first encrypted message (to the user's own devices) sent and shown. Run by the Android workflow on an
 * emulator with `-Pandroid.testInstrumentationRunnerArguments.noxServer=http://10.0.2.2:5080`.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class FirstRunTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)).around(compose)

    private val server = InstrumentationRegistry.getArguments().getString("noxServer").orEmpty()

    @Before
    fun needsAServer() = assumeTrue("no noxServer argument: skipped", server.isNotBlank())

    private fun t(key: String, vararg args: Any?) = Texts.t(key, *args)

    private fun waitForText(text: String, timeout: Long = 90_000) =
        compose.waitUntilAtLeastOneExists(hasText(text, substring = true), timeout)

    /**
     * Presses a button by its text. Through the semantics action, not a touch: with the keyboard open the button can
     * be below the visible area, where a touch would land on nothing.
     */
    private fun press(text: String) = compose.onNodeWithText(text, substring = true).performSemanticsAction(SemanticsActions.OnClick)

    /** On failure, the semantics tree goes to logcat (tag NOX-TEST): the report shows what was on screen. */
    private fun dumpingScreen(body: () -> Unit) = try {
        body()
    } catch (e: Throwable) {
        runCatching { compose.onRoot(useUnmergedTree = true).printToLog("NOX-TEST") }
        throw e
    }

    /** Waits for the step's animation to end: then only its own text fields are on screen. */
    private fun fields(count: Int) = compose.waitUntil(15_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == count }

    @Test
    fun registerSignInAndSendTheFirstMessage() = dumpingScreen {
        val username = "emulator-" + UUID.randomUUID().toString().take(8)
        val password = "Aa1!" + UUID.randomUUID()

        // Server.
        waitForText(t("Connect"))
        fields(1)
        compose.onAllNodes(hasSetTextAction())[0].performTextInput(server)
        compose.onAllNodes(hasSetTextAction())[0].performImeAction()

        // Username: new, so the app offers to create the account.
        waitForText(t("AndroidAccountTitle"), 30_000)
        fields(1)
        compose.onAllNodes(hasSetTextAction())[0].performTextInput(username)
        compose.onAllNodes(hasSetTextAction())[0].performImeAction()

        waitForText(t("AndroidCreateAccountTitle", username), 30_000)
        fields(2)
        compose.onAllNodes(hasSetTextAction())[0].performTextInput(password)
        compose.onAllNodes(hasSetTextAction())[1].performTextInput(password)
        compose.onAllNodes(hasSetTextAction())[1].performImeAction()

        // Registration, sign-in, Argon2id and the prekeys: then the empty chat list.
        waitForText(t("ChatNew"), 180_000)
        press(t("ChatNew"))
        waitForText(t("ChatYourDevicesOnly"), 15_000)
        press(t("ChatYourDevicesOnly"))

        // The conversation with oneself: write and send.
        compose.waitUntilAtLeastOneExists(hasContentDescription(t("Send")), 30_000)
        val text = "Primo messaggio dall'emulatore 🔐"
        compose.onAllNodes(hasSetTextAction())[0].performTextInput(text)
        compose.onNode(hasContentDescription(t("Send"))).performSemanticsAction(SemanticsActions.OnClick)
        // The composer empties and the bubble appears.
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasSetTextAction().and(hasText(text))).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        // Sent, not failed: no "Retry" under the bubble.
        Thread.sleep(3_000)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText(t("ChatRetry")).fetchSemanticsNodes().isEmpty())
    }
}
