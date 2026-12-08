package com.gabrielechi.nox.smoke

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gabrielechi.nox.core.i18n.Texts
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * The APK as published, release build shrunk by R8 and signed, used from outside like a person would: through the
 * accessibility tree, from this test's own process. Same path as the app's FirstRunTest on the debug build: a new
 * account on a real NOX server, the keys generated and published, a first encrypted message sent and shown. It
 * catches what only the shrunk build can break (serialization, cryptography, anything looked up by name).
 *
 * Arguments: `noxServer` (the server address as the device sees it) and `appPackage` (default com.gabrielechi.nox).
 * The app must be installed and freshly started from nothing: android/smoke/run-on-device.sh does that.
 */
@RunWith(AndroidJUnit4::class)
class PublishedApkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val arguments = InstrumentationRegistry.getArguments()
    private val server = arguments.getString("noxServer").orEmpty()
    private val app = arguments.getString("appPackage") ?: "com.gabrielechi.nox"

    @Before
    fun setUp() {
        assumeTrue("no noxServer argument: skipped", server.isNotBlank())
        // A new installation speaks the device's language: the texts to look for are in that language too.
        Texts.apply(Texts.systemDefault())
        // The windows too (the keyboard's), not only the active one: see onScreen().
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
    }

    private fun t(key: String, vararg args: Any?) = Texts.t(key, *args)

    @Test
    fun registerSignInAndSendTheFirstMessage() {
        val username = "published-" + UUID.randomUUID().toString().take(8)
        val password = "Aa1!" + UUID.randomUUID()
        shell("monkey -p $app -c android.intent.category.LAUNCHER 1")

        // Server. Only what is on screen is in the accessibility tree: the title, not the Connect button below it.
        waitForText(t("AndroidServerTitle"), 60_000)
        fields(1)[0].run {
            type(server)
            submit()
        }

        // Username: new, so the app offers to create the account.
        waitForText(t("AndroidAccountTitle"), 30_000)
        fields(1)[0].run {
            type(username)
            submit()
        }

        // On a phone screen the second field is below the visible area: each field is found under its label.
        waitForText(t("AndroidCreateAccountTitle", username), 30_000)
        fieldUnder(t("Password")).type(password)
        fieldUnder(t("ConfirmPassword")).run {
            type(password)
            submit()
        }

        // Registration, sign-in, Argon2id and the prekeys: then the empty chat list.
        waitForText(t("ChatNew"), 180_000)
        press(t("ChatNew"))
        press(t("ChatYourDevicesOnly"))

        // The conversation with oneself: write and send.
        fun sendButton() = waitFor("the ${t("Send")} button", 30_000) { all -> all.firstOrNull { it.contentDescription?.toString() == t("Send") } }
        sendButton()
        val text = "Primo messaggio dall'APK pubblicato 🔐"
        fields(1)[0].type(text)
        sendButton().clickable().perform(AccessibilityAction.ACTION_CLICK)

        // The composer empties and the bubble appears, on screen.
        waitFor("the message sent", 30_000) { all ->
            val stillInComposer = all.any { it.isEditable && label(it).contains(text) }
            all.firstOrNull { !it.isEditable && label(it).contains(text) && it.onScreen() }?.takeUnless { stillInComposer }
        }
        snapshot("1-sent")
        // Sent, not failed: no "Retry" under the bubble.
        SystemClock.sleep(3_000)
        snapshot("2-sent-after-3s")
        val retry = t("ChatRetry")
        assertTrue("the message failed:\n${dump()}", nodes().none { label(it).contains(retry) })

        // Kept: back in the chat list the conversation shows it, and opened again it is still there.
        press(t("AndroidBack"))
        waitFor("the chat list with the message", 15_000) { all -> all.firstOrNull { label(it).contains(t("ChatNew")) && it.onScreen() } }
        waitForText(username, 15_000)
        snapshot("3-chat-list")
        press(username)
        waitFor("the message, opening the conversation again", 15_000) { all ->
            all.firstOrNull { !it.isEditable && label(it).contains(text) && it.onScreen() }
        }
        snapshot("4-reopened")
    }

    /** Inside the screen with a size, and not under the keyboard (the tree still holds what the keyboard covers). */
    private fun AccessibilityNodeInfo.onScreen(): Boolean {
        val bounds = Rect().also(::getBoundsInScreen)
        val screen = instrumentation.targetContext.resources.displayMetrics
        val keyboardTop = automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?.let { Rect().also(it::getBoundsInScreen).top }
        return bounds.width() > 0 && bounds.height() > 0 && bounds.intersect(0, 0, screen.widthPixels, screen.heightPixels) &&
            (keyboardTop == null || bounds.bottom <= keyboardTop)
    }

    /** A screenshot in /data/local/tmp/nox-smoke on the device (run-on-device.sh collects them). */
    private fun snapshot(name: String) {
        shell("mkdir -p $SNAPSHOTS")
        shell("screencap -p $SNAPSHOTS/$name.png")
    }

    // The app's window as the accessibility tree shows it: a fresh copy at every call.
    private fun nodes(): List<AccessibilityNodeInfo> {
        val root = automation.rootInActiveWindow ?: return emptyList()
        if (root.packageName?.toString() != app) return emptyList()
        val all = mutableListOf<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo) {
            all += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(::walk)
        }
        walk(root)
        return all
    }

    private fun label(node: AccessibilityNodeInfo) = listOfNotNull(node.text, node.contentDescription).joinToString(" ")

    private fun <T : Any> waitFor(what: String, timeoutMs: Long, find: (List<AccessibilityNodeInfo>) -> T?): T {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            find(nodes())?.let { return it }
            if (SystemClock.uptimeMillis() > end) {
                val screen = dump()
                Log.e(TAG, "Not on screen after ${timeoutMs / 1000} s: $what\n$screen")
                fail("Not on screen after ${timeoutMs / 1000} s: $what\n$screen")
            }
            SystemClock.sleep(250)
        }
    }

    private fun waitForText(text: String, timeoutMs: Long) =
        waitFor("\"$text\"", timeoutMs) { all -> all.firstOrNull { label(it).contains(text) } }

    /** Waits for the step's animation to end: then only its own text fields are on screen. */
    private fun fields(count: Int) =
        waitFor("$count text fields", 15_000) { all -> all.filter { it.isEditable }.takeIf { it.size == count } }

    /** The text field under the label [text], scrolling down to it if it is below the visible area. */
    private fun fieldUnder(text: String) = waitFor("the field \"$text\"", 15_000) { all ->
        val at = all.indexOfFirst { label(it) == text }
        val field = if (at < 0) null else all.drop(at + 1).firstOrNull { it.isEditable }
        if (field == null) scrollDown(all)
        field
    }

    private fun scrollDown(all: List<AccessibilityNodeInfo>) {
        all.firstOrNull { it.isScrollable }?.performAction(AccessibilityAction.ACTION_SCROLL_FORWARD.id)
    }

    /**
     * Presses a button by its text: the accessibility click, not a touch, so the keyboard cannot cover it. A button
     * below the visible area is not in the tree yet: the screen is scrolled down until it shows, as a person would.
     */
    private fun press(text: String) = waitFor("\"$text\"", 15_000) { all ->
        val node = all.firstOrNull { label(it).contains(text) }
        if (node == null) scrollDown(all)
        node
    }.clickable().perform(AccessibilityAction.ACTION_CLICK)

    private fun AccessibilityNodeInfo.clickable(): AccessibilityNodeInfo =
        generateSequence(this) { it.parent }.firstOrNull { it.isClickable } ?: this

    /** Taps the field (focus and keyboard, as a person would), then writes in it. */
    private fun AccessibilityNodeInfo.type(text: String) {
        perform(AccessibilityAction.ACTION_CLICK)
        perform(
            AccessibilityAction.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) },
        )
    }

    /** The keyboard's action key (Next, Go, Done) on this field. */
    private fun AccessibilityNodeInfo.submit() = perform(AccessibilityAction.ACTION_IME_ENTER)

    private fun AccessibilityNodeInfo.perform(action: AccessibilityAction, arguments: Bundle? = null) {
        assertTrue("${action.label ?: action.id} refused by \"${label(this)}\" (${className})\n${dump()}", performAction(action.id, arguments))
        SystemClock.sleep(300)
    }

    private fun dump() = nodes().joinToString("\n") { node ->
        val flags = listOfNotNull("editable".takeIf { node.isEditable }, "clickable".takeIf { node.isClickable })
        val bounds = Rect().also(node::getBoundsInScreen).toShortString()
        "${node.className?.toString()?.substringAfterLast('.')} \"${label(node)}\" $flags $bounds"
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes() }
    }

    private companion object {
        const val TAG = "NOX-SMOKE"
        const val SNAPSHOTS = "/data/local/tmp/nox-smoke"
    }
}
