package com.gabrielechi.nox

import android.Manifest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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

    /** Waits for the step's animation to end: then only its own text fields are on screen. */
    private fun fields(count: Int) = compose.waitUntil(15_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == count }

    @Test
    fun registerSignInAndSendTheFirstMessage() {
        val username = "emulator-" + UUID.randomUUID().toString().take(8)
        val password = "Aa1!" + UUID.randomUUID()

        // Server.
        waitForText(t("Connect"))
        fields(1)
        compose.onAllNodes(hasSetTextAction())[0].performTextInput(server)
        compose.onNodeWithText(t("Connect")).performClick()

        // Username: new, so the app offers to create the account.
        waitForText(t("AndroidAccountTitle"), 30_000)
        fields(1)
        compose.onAllNodes(hasSetTextAction())[0].performTextInput(username)
        compose.onNodeWithText(t("Continue"), substring = true).performClick()

        waitForText(t("AndroidCreateAccountTitle", username), 30_000)
        fields(2)
        compose.onAllNodes(hasSetTextAction())[0].performTextInput(password)
        compose.onAllNodes(hasSetTextAction())[1].performTextInput(password)
        compose.onNodeWithText(t("Register")).performClick()

        // Registration, sign-in, Argon2id and the prekeys: then the empty chat list.
        waitForText(t("ChatNew"), 180_000)
        compose.onNodeWithText(t("ChatNew")).performClick()
        waitForText(t("ChatYourDevicesOnly"), 15_000)
        compose.onNodeWithText(t("ChatYourDevicesOnly")).performClick()

        // The conversation with oneself: write and send.
        compose.waitUntilAtLeastOneExists(hasContentDescription(t("Send")), 30_000)
        val text = "Primo messaggio dall'emulatore 🔐"
        compose.onAllNodes(hasSetTextAction())[0].performTextInput(text)
        compose.onNode(hasContentDescription(t("Send"))).performClick()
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
