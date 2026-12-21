package com.gabrielechi.nox.smoke

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.Build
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
private typealias Finder = (List<AccessibilityNodeInfo>) -> AccessibilityNodeInfo?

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
        waitForText(t("Server"), 60_000)
        type("the server field", onlyField, server)
        aboveKeyboard("1-server", t("Connect"))
        submit("the server field", onlyField)

        // Username: new, so the app offers to create the account. On a small screen the title of a step leaves from the
        // top when the keyboard opens: a step is recognized by the label of its first field.
        waitForLabel(t("Username"), 30_000)
        keyboardStillOpen()
        type("the username field", onlyField, username)
        aboveKeyboard("2-username", t("Continue").removeSuffix("→").trim())
        submit("the username field", onlyField)

        // On a phone screen the second field is below the visible area: each field is found under its label.
        waitForLabel(t("Password"), 30_000)
        keyboardStillOpen()
        type("the password field", fieldUnder(t("Password")), password)
        type("the repeated password field", fieldUnder(t("ConfirmPassword")), password)
        aboveKeyboard("3-register", t("Register"))
        submit("the repeated password field", fieldUnder(t("ConfirmPassword")))

        // Registration, sign-in, Argon2id and the prekeys: then the empty chat list, with the "New chat" bar open.
        snapshot("4-unlocking")
        waitForText(t("ChatYourDevicesOnly"), 180_000)
        snapshot("5-home")
        press(t("ChatYourDevicesOnly"))

        // The conversation with oneself: write and send.
        val sendButton: Finder = { all -> all.firstOrNull { it.contentDescription?.toString() == t("Send") }?.clickable() }
        waitFor("the ${t("Send")} button", 30_000, sendButton)
        val text = "Primo messaggio dall'APK pubblicato 🔐"
        type("the composer", onlyField, text)
        act("the ${t("Send")} button", AccessibilityAction.ACTION_CLICK, find = sendButton)

        // The composer empties and the bubble appears, on screen.
        waitFor("the message sent", 30_000) { all ->
            val stillInComposer = all.any { it.isEditable && label(it).contains(text) }
            all.firstOrNull { !it.isEditable && label(it).contains(text) && it.onScreen() }?.takeUnless { stillInComposer }
        }
        snapshot("6-sent")
        // Sent, not failed: no "Retry" under the bubble.
        SystemClock.sleep(3_000)
        snapshot("7-sent-after-3s")
        val retry = t("ChatRetry")
        assertTrue("the message failed:\n${dump()}", nodes().none { label(it).contains(retry) })

        // Kept: back in the chat list the conversation shows it, and opened again it is still there.
        leaveConversation(sendButton)
        waitFor("the chat list with the message", 15_000) { all -> all.firstOrNull { label(it).contains(t("ChatNew")) && it.onScreen() } }
        waitForText(username, 15_000)
        snapshot("8-chat-list")
        press(username)
        waitFor("the message, opening the conversation again", 15_000) { all ->
            all.firstOrNull { !it.isEditable && label(it).contains(text) && it.onScreen() }
        }
        snapshot("9-reopened")
    }

    /**
     * The back arrow on a phone; on a tablet, where the list is beside the conversation, the system's back: once for
     * the keyboard and once for the conversation, because one more would leave the app.
     */
    private fun leaveConversation(composer: Finder) {
        waitFor("the conversation to leave", 15_000, composer)
        val arrow = nodes().firstOrNull { label(it) == t("AndroidBack") }?.clickable()
        if (arrow != null) {
            arrow.performAction(AccessibilityAction.ACTION_CLICK.id)
        } else {
            if (keyboardTop() != null) {
                automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                waitFor("the keyboard closed", 15_000) { all -> all.firstOrNull()?.takeIf { keyboardTop() == null } }
            }
            automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        }
        waitFor("the conversation closed", 15_000) { all -> all.firstOrNull()?.takeIf { composer(all) == null } }
    }

    /**
     * With the keyboard open the button of the step stands whole above it, without scrolling by hand: the tree gives
     * only the visible part of a node, so a covered button is shorter than a button is.
     */
    private fun aboveKeyboard(step: String, button: String) {
        val height = 48 * instrumentation.targetContext.resources.displayMetrics.density
        waitFor("the keyboard, open", 15_000) { keyboardTop() }
        waitFor("the \"$button\" button whole above the keyboard", 5_000) { all ->
            val bounds = all.firstOrNull { label(it) == button }?.clickable()?.let { Rect().also(it::getBoundsInScreen) }
            bounds?.takeIf { it.height() >= height && it.bottom <= (keyboardTop() ?: Int.MAX_VALUE) }
        }
        snapshot(step)
    }

    /** From one step to the next the keyboard never closes: opened again at once, Android sometimes loses it. */
    private fun keyboardStillOpen() = repeat(10) {
        assertTrue("the keyboard closed between two steps:\n${dump()}", keyboardTop() != null)
        SystemClock.sleep(100)
    }

    private fun keyboardTop(): Int? = automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        ?.let { Rect().also(it::getBoundsInScreen).top }

    /** Inside the screen with a size, and not under the keyboard (the tree still holds what the keyboard covers). */
    private fun AccessibilityNodeInfo.onScreen(): Boolean {
        val bounds = Rect().also(::getBoundsInScreen)
        val screen = instrumentation.targetContext.resources.displayMetrics
        val keyboardTop = keyboardTop()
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
        // The device keeps the nodes it has already read, also those of a page that is no longer there.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) automation.clearCache()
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
            val all = nodes()
            if (!postponeUpdate(all)) find(all)?.let { return it }
            if (SystemClock.uptimeMillis() > end) {
                val screen = dump()
                Log.e(TAG, "Not done after ${timeoutMs / 1000} s: $what\n$screen")
                fail("Not done after ${timeoutMs / 1000} s: $what\n$screen")
            }
            SystemClock.sleep(250)
        }
    }

    /** A published version newer than the one under test is offered on the sign-in screen, at any moment: "Later". */
    private fun postponeUpdate(all: List<AccessibilityNodeInfo>): Boolean {
        if (all.none { label(it) == t("UpdateAvailableTitle") }) return false
        all.firstOrNull { label(it) == t("UpdateLater") }?.clickable()?.performAction(AccessibilityAction.ACTION_CLICK.id)
        return true
    }

    private fun waitForText(text: String, timeoutMs: Long) =
        waitFor("\"$text\"", timeoutMs) { all -> all.firstOrNull { label(it).contains(text) } }

    private fun waitForLabel(text: String, timeoutMs: Long) =
        waitFor("the \"$text\" field", timeoutMs) { all -> all.firstOrNull { label(it) == text } }

    /** The screen's only text field: found once the step's animation has ended and the previous step's are gone. */
    private val onlyField: Finder = { all -> all.filter { it.isEditable }.singleOrNull() }

    /** The text field under the label [text], scrolling down to it if it is below the visible area. */
    private fun fieldUnder(text: String): Finder = { all ->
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
    private fun press(text: String) = act("\"$text\"", AccessibilityAction.ACTION_CLICK) { all ->
        val node = all.firstOrNull { label(it).contains(text) }
        if (node == null) scrollDown(all)
        node?.clickable()
    }

    private fun AccessibilityNodeInfo.clickable(): AccessibilityNodeInfo =
        generateSequence(this) { it.parent }.firstOrNull { it.isClickable } ?: this

    /** Taps the field (focus and keyboard, as a person would), then writes in it. */
    private fun type(what: String, field: Finder, text: String) {
        act(what, AccessibilityAction.ACTION_CLICK, find = field)
        act(what, AccessibilityAction.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }, find = field)
    }

    /** The keyboard's action key (Next, Go, Done) on the field. */
    private fun submit(what: String, field: Finder) = act(what, AccessibilityAction.ACTION_IME_ENTER, find = field)

    /**
     * Performs [action] on the node that [find] gives, looked up afresh until it accepts: while the keyboard opens or
     * a step animates, the screen is laid out again and a node can refuse an action for a moment.
     */
    private fun act(what: String, action: AccessibilityAction, arguments: Bundle? = null, find: Finder) {
        val name = action.label ?: actionNames[action.id] ?: action.id.toString()
        waitFor("$what accepting $name", 15_000) { all -> find(all)?.takeIf { it.performAction(action.id, arguments) } }
        SystemClock.sleep(300)
    }

    private val actionNames = mapOf(
        AccessibilityAction.ACTION_CLICK.id to "click",
        AccessibilityAction.ACTION_SET_TEXT.id to "text",
        AccessibilityAction.ACTION_IME_ENTER.id to "keyboard action",
    )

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
