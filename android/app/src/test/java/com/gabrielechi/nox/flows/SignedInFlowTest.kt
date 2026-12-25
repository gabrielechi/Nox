package com.gabrielechi.nox.flows

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import com.gabrielechi.nox.AppGraph
import com.gabrielechi.nox.core.account.IdentityChoice
import com.gabrielechi.nox.core.chat.ChatMessageStatus
import com.gabrielechi.nox.core.chat.ChatQuote
import com.gabrielechi.nox.core.chat.LocalOutgoingFile
import com.gabrielechi.nox.core.fake.FakeNoxServer
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.data.ActiveSession
import com.gabrielechi.nox.screenshots.Samples
import com.gabrielechi.nox.ui.LocalLanguage
import com.gabrielechi.nox.ui.LocalNotices
import com.gabrielechi.nox.ui.Notices
import com.gabrielechi.nox.ui.main.SignedInApp
import com.gabrielechi.nox.ui.navigation.LaunchRequest
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.theme.ThemeMode
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The signed-in app, with its real session, against an in-memory NOX server: "alice" uses the app, "bob" does not. On a
 * phone, where a conversation covers the list, and on a tablet, where it stands beside it.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class SignedInFlowTest(private val window: Window) {
    /** [conversationFrom] is where the conversation begins, in dp from the left. */
    enum class Window(val qualifiers: String, val conversationFrom: Int) {
        Phone("w411dp-h914dp-port-420dpi", 0),
        Tablet("w1280dp-h800dp-land-xhdpi", 400),
    }

    private val qualifiers = RuntimeEnvironment.setQualifiers(window.qualifiers)

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val folder = TemporaryFolder()

    private lateinit var server: FakeNoxServer
    private lateinit var graph: AppGraph
    private lateinit var session: ActiveSession
    private lateinit var bob: Person
    private lateinit var notices: Notices
    private val requests = MutableStateFlow<LaunchRequest?>(null)

    @Before
    fun setUp() {
        Texts.apply(Texts.ITALIAN)
        server = FakeNoxServer()
        val application = ApplicationProvider.getApplicationContext<Application>()
        // The periodic check in the background is not part of these tests: its work is accepted and never run.
        if (!WorkManager.isInitialized()) WorkManager.initialize(application, Configuration.Builder().setExecutor { }.setTaskExecutor { }.build())
        graph = AppGraph(application)
        graph.settings.update { it.copy(language = Texts.ITALIAN, notificationPermissionAsked = true) }
        runBlocking {
            Person.register(server, "alice")
            Person.register(server, "bob")
            bob = Person.signIn(server, "bob", folder.newFolder("bob"))
            session = graph.sessions.signIn(server.url, "alice", Person.PASSWORD, { IdentityChoice.Cancel }, { false })
        }
    }

    @After
    fun tearDown() {
        graph.sessions.signOut()
        bob.close()
        server.close()
    }

    private fun show() = compose.setContent {
        val scope = rememberCoroutineScope()
        notices = remember { Notices(scope) }
        NoxTheme(mode = ThemeMode.Dark) {
            CompositionLocalProvider(LocalLanguage provides Texts.ITALIAN, LocalNotices provides notices) {
                SignedInApp(graph, session, requests)
            }
        }
    }

    private fun t(key: String, vararg args: Any?) = Texts.t(key, *args)
    private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(what: String, condition: () -> Boolean) = compose.waitUntil(what, 30_000, condition)
    private fun waitForText(text: String) = waitFor("\"$text\"") { shown(text) }
    private fun field() = compose.onNode(hasSetTextAction())
    private fun button(description: String) = compose.onNodeWithContentDescription(description)
    private fun composerShown() = compose.onAllNodes(hasContentDescription(t("Send"))).fetchSemanticsNodes().isNotEmpty()
    private fun back() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }


    /** [text] in the open conversation: not quoted by a reply, and not in the list that a tablet shows beside it. */
    private fun messages(text: String): List<Int> {
        val from = window.conversationFrom * compose.activity.resources.displayMetrics.density
        return compose.onAllNodesWithText(text).fetchSemanticsNodes().withIndex().filter { it.value.boundsInRoot.left >= from && !isQuote.matches(it.value) }.map { it.index }
    }
    private fun message(text: String) = compose.onAllNodesWithText(text)[messages(text).single()]

    /** The list of chats without a conversation: the only page on a phone, with the "New chat" card beside it on a tablet. */
    private fun waitForTheList() = waitFor("the list") {
        !composerShown() && compose.onAllNodes(hasContentDescription(t("AndroidSearchChats"))).fetchSemanticsNodes().isNotEmpty()
    }

    private fun startChatWith(typed: String) {
        waitForText(t("ChatNew"))
        field().performTextInput(typed)
        button(t("ChatStart")).performClick()
    }

    @Test
    fun aNewContactIsVerifiedInsideTheConversation() {
        show()
        startChatWith(" @bob")
        waitForText(t("ChatVerifyIdentityOf", "bob"))
        assertFalse("no composer before the check", composerShown())

        // Cancelled: back in the list, nothing stored and nobody trusted.
        button(t("Cancel")).performClick()
        waitForText(t("ChatNoConversations"))
        assertNull(session.store.find("bob"))
        assertTrue(runBlocking { session.service.contacts() }.isEmpty())

        startChatWith("bob")
        waitForText(t("ChatVerifyIdentityOf", "bob"))
        val end = runBlocking { bob.fingerprint() }.takeLast(4)
        field().performTextInput(if (end == "0000") "1111" else "0000")
        waitForText(t("TheCharactersDoNotMatchCheck"))
        assertNull(session.store.find("bob"))
        field().performTextReplacement(end.lowercase())
        waitFor("the composer") { composerShown() }
        assertTrue(session.store.find("bob")!!.verified)
        assertEquals(listOf("bob"), runBlocking { session.service.contacts() }.map { it.username })

        // The conversation works, and going back shows it in the list.
        field().performTextInput("Ciao Bob")
        button(t("Send")).performClick()
        waitForText("Ciao Bob")
        back()
        waitForTheList()
        assertTrue(shown("Ciao Bob"))
    }

    @Test
    fun aProblemIsShownUnderTheBarWhichKeepsTheText() {
        show()
        startChatWith("nobody")
        waitFor("the error") { !shown(t("ChatNewChecking", "nobody")) && compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 && shown("nobody") }
        field().assertTextContains("nobody")
        assertTrue(shown(t("ChatNoConversations")))
        assertNull(session.store.find("nobody"))
    }

    @Test
    fun someoneWhoWroteFirstIsVerifiedInPlaceOfTheComposer() {
        runBlocking {
            bob.writeTo("alice", "Ciao Alice")
            session.chat.receive()
        }
        show()
        waitForText("Ciao Alice")
        compose.onNodeWithText("Ciao Alice", substring = true).performClick()
        waitForText(t("AndroidVerifyToReply"))
        compose.onAllNodesWithText(t("ChatVerify"))[0].performClick()
        waitForText(t("ChatVerifyIdentityOf", "bob"))
        assertFalse("the banner gives way to the card", shown(t("ChatUnverifiedSenderBanner", "bob")))

        // Back closes the check, not the conversation; nothing is trusted.
        back()
        waitForText(t("AndroidVerifyToReply"))
        assertTrue(shown("Ciao Alice"))
        assertFalse(session.store.find("bob")!!.verified)

        compose.onAllNodesWithText(t("ChatVerify"))[0].performClick()
        waitForText(t("ChatVerifyIdentityOf", "bob"))
        waitFor("the boxes") { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        field().performTextInput(runBlocking { bob.fingerprint() }.takeLast(4))
        waitFor("the composer") { composerShown() }
        assertTrue(session.store.find("bob")!!.verified)
        assertNull(session.store.find("bob")!!.unverifiedIdentity)
    }

    @Test
    fun openingAnotherConversationEndsTheCheck() {
        runBlocking {
            Person.register(server, "carol")
            Person.signIn(server, "carol", folder.newFolder("carol")).use { it.writeTo("alice", "Sono Carol") }
            session.chat.receive()
        }
        show()
        waitForText("Sono Carol")
        button(t("ChatNew")).performClick()
        startChatWith("bob")
        waitForText(t("ChatVerifyIdentityOf", "bob"))
        requests.value = LaunchRequest.OpenConversation("carol")
        waitForText(t("AndroidVerifyToReply"))
        back()
        // Bob's conversation was only a preview: back leads to the list.
        waitForTheList()
        assertNull(session.store.find("bob"))
        assertNotNull(session.store.find("carol"))
    }

    @Test
    fun aConversationNeverShowsItselfEmptyBeforeItsMessages() {
        runBlocking {
            session.service.startChat(session.service.checkRecipient("bob"))
            repeat(60) { session.service.sendText("bob", "messaggio $it") }
        }
        show()
        waitForText("messaggio 59")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("messaggio 59", substring = true).performClick()
        var frames = 0
        while (messages("messaggio 58").isEmpty()) {
            assertFalse("empty conversation at frame $frames", shown(t("ChatEmpty", "bob")))
            compose.mainClock.advanceTimeByFrame()
            Thread.sleep(5)
            assertTrue("the messages never came", ++frames < 2_000)
        }
        // From the first frame with messages, the last one is on screen.
        message("messaggio 59").assertIsDisplayed()
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun messagesArrivingAtTheEndOfTheConversationAreShownAboveTheComposer() {
        openLongConversationWithBob()
        receive("eccomi", "ci sei?", "rispondimi")
        waitFor("the last message") { messages("rispondimi").isNotEmpty() }
        compose.waitForIdle()
        message("rispondimi").assertIsDisplayed()
        val end = message("rispondimi").fetchSemanticsNode().boundsInRoot.bottom
        assertTrue("left under the composer", end <= field().fetchSemanticsNode().boundsInRoot.top)
        message("eccomi").assertIsDisplayed()
    }

    @Test
    fun messagesArrivingWhileReadingFurtherUpDoNotMoveTheConversation() {
        openLongConversationWithBob()
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToIndex(20)
        val reading = (0 until 40).map { "messaggio $it" }.first { text ->
            compose.onAllNodesWithText(text).fetchSemanticsNodes().any { it.boundsInRoot.top > compose.activity.resources.displayMetrics.heightPixels / 4 }
        }
        val before = compose.onNodeWithText(reading).fetchSemanticsNode().boundsInRoot.top
        receive("eccomi")
        waitFor("the message in the archive") { session.store.messages("bob").any { it.text == "eccomi" } }
        compose.waitForIdle()
        assertEquals(before, compose.onNodeWithText(reading).fetchSemanticsNode().boundsInRoot.top, 1f)
        assertTrue(messages("eccomi").isEmpty())
    }

    @Test
    fun aQuoteLeadsToItsOriginalAndTheButtonBackToTheReply() {
        openLongConversationWithBob()
        reply("messaggio 3", "Per me va bene")
        waitFor("the reply") { messages("Per me va bene").isNotEmpty() }
        assertFalse("the original is far away", visible("messaggio 3"))
        assertFalse(shown(t("ChatBackToReply")))

        quoteOf("messaggio 3").performClick()
        waitForText(t("ChatBackToReply"))
        compose.waitForIdle()
        message("messaggio 3").assertIsDisplayed()
        val original = message("messaggio 3").fetchSemanticsNode().boundsInRoot
        val height = compose.activity.resources.displayMetrics.heightPixels
        assertTrue("not in the middle: $original of $height", original.center.y in height * 0.25f..height * 0.75f)

        compose.onNodeWithText(t("ChatBackToReply")).performClick()
        waitFor("the reply again") { messages("Per me va bene").isNotEmpty() && !shown(t("ChatBackToReply")) }
        message("Per me va bene").assertIsDisplayed()
    }

    @Test
    fun aQuoteOfAReplyIsFollowedBackOneStepAtATime() {
        openLongConversationWithBob()
        reply("messaggio 20", "Prima risposta")
        runBlocking { repeat(30) { session.service.sendText("bob", "altro $it") } }
        reply("Prima risposta", "Seconda risposta", from = bob.chat.store.messages("alice").last { it.text == "Prima risposta" }.localId)
        waitFor("the last reply") { messages("Seconda risposta").isNotEmpty() }

        quoteOf("Prima risposta").performClick()
        waitFor("the first reply") { !moving() && quotes("messaggio 20").isNotEmpty() }
        quoteOf("messaggio 20").performClick()
        waitFor("the original") { !moving() && visible("messaggio 20") }

        compose.onNodeWithText(t("ChatBackToReply")).performClick()
        waitFor("the first reply again") { !moving() && quotes("messaggio 20").isNotEmpty() }
        assertTrue("one more step to go", shown(t("ChatBackToReply")))
        compose.onNodeWithText(t("ChatBackToReply")).performClick()
        waitFor("the last reply again") { !moving() && messages("Seconda risposta").isNotEmpty() }
        waitFor("no button") { !shown(t("ChatBackToReply")) }
    }

    @Test
    fun aQuoteWithoutItsOriginalSaysSo() {
        openLongConversationWithBob()
        reply("messaggio 30", "Questa la ricordo")
        waitFor("the reply") { messages("Questa la ricordo").isNotEmpty() }
        session.service.deleteMessage(session.store.messages("bob").single { it.text == "messaggio 30" }.localId)
        waitForText(t("ChatQuoteNotHere"))
        quoteOf("messaggio 30").performClick()
        waitFor("the explanation") { notices.host.currentSnackbarData?.visuals?.message == t("ChatQuoteNotHereExplanation") }
        assertFalse(shown(t("ChatBackToReply")))
    }

    @Test
    fun aMessageIsAnsweredFromItsMenuOrWithASwipe() {
        openLongConversationWithBob()
        receive("Vieni sabato?")
        waitFor("the question") { messages("Vieni sabato?").isNotEmpty() }
        message("Vieni sabato?").performTouchInput { longClick() }
        waitForText(t("ChatReply"))
        compose.onNodeWithText(t("ChatReply")).performClick()
        waitForText(t("ChatReplyTo", "bob"))

        // Given up, then chosen again with a swipe.
        button(t("ChatReplyCancel")).performClick()
        waitFor("no bar") { !shown(t("ChatReplyTo", "bob")) }
        message("Vieni sabato?").performTouchInput { swipeRight(startX = centerX, endX = centerX + 90.dp.toPx()) }
        waitForText(t("ChatReplyTo", "bob"))
        field().performTextInput("Certo")
        button(t("Send")).performClick()
        waitFor("the answer") { messages("Certo").isNotEmpty() && !shown(t("ChatReplyTo", "bob")) }

        val question = session.store.messages("bob").single { it.text == "Vieni sabato?" }
        assertEquals(ChatQuote(question.localId, fromMe = false, text = "Vieni sabato?"), session.store.messages("bob").last().replyTo)
        waitFor("sent") { session.store.messages("bob").last().status == ChatMessageStatus.Sent }
        runBlocking { bob.chat.receivePending() }
        assertEquals(ChatQuote(question.localId, fromMe = true, text = "Vieni sabato?"), bob.chat.store.messages("alice").last().replyTo)
    }

    @Test
    fun aPhotoIsDownloadedByItselfAndOpensInTheViewer() {
        openLongConversationWithBob()
        sendPhotos("mare.jpg", "monti.jpg")
        waitFor("both downloaded") { session.store.messages("bob").count { it.status == ChatMessageStatus.Downloaded } == 2 }
        assertTrue("kept by NOX", session.store.messages("bob").last().attachment!!.media!!.single().storedName != null)

        waitFor("the bubbles") { messages("monti.jpg").isNotEmpty() }
        message("monti.jpg").performClick()
        waitForText("2 / 2")
        waitFor("the photo") { compose.onAllNodes(hasContentDescription("monti.jpg")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("no question to the user, no other app", notices.host.currentSnackbarData == null)

        // To the one before, and back closes the viewer but not the conversation.
        button("monti.jpg").performTouchInput { swipeRight() }
        waitForText("1 / 2")
        button(t("MediaSaveCopy")).performClick()
        waitFor("the copy") { notices.host.currentSnackbarData?.visuals?.message == t("MediaCopySaved", "Download/NOX") }
        back()
        waitFor("the conversation") { !shown("1 / 2") && composerShown() }
    }

    @Test
    fun withTheAutomaticDownloadOffAPhotoWaitsForATap() {
        graph.settings.update { it.copy(autoDownloadMedia = false) }
        graph.sessions.autoDownloadMediaChanged(false)
        openLongConversationWithBob()
        sendPhotos("mare.jpg")
        waitFor("the bubble") { messages("mare.jpg").isNotEmpty() }
        compose.waitForIdle()
        assertEquals(ChatMessageStatus.Received, session.store.messages("bob").last().status)

        message("mare.jpg").performClick()
        waitFor("downloaded") { session.store.messages("bob").last().status == ChatMessageStatus.Downloaded }
        assertFalse("the first tap only downloads", shown(t("MediaSaveCopy")))
        compose.waitForIdle()
        message("mare.jpg").performClick()
        waitFor("the viewer") { compose.onAllNodes(hasContentDescription(t("MediaSaveCopy"))).fetchSemanticsNodes().isNotEmpty() }
        button(t("Close")).performClick()
        waitFor("closed") { compose.onAllNodes(hasContentDescription(t("MediaSaveCopy"))).fetchSemanticsNodes().isEmpty() }

        // Deleted with its message.
        val files = { session.service.media.directory.walk().count { it.isFile } }
        assertEquals(1, files())
        message("mare.jpg").performTouchInput { longClick() }
        waitForText(t("AndroidDeleteMessage"))
        compose.onNodeWithText(t("AndroidDeleteMessage")).performClick()
        waitFor("deleted") { files() == 0 && session.store.messages("bob").none { it.attachment != null } }
    }

    /** Bob answers the message with this text, or the one with the id [from]. */
    private fun reply(to: String, text: String, from: UUID? = null) = runBlocking {
        bob.chat.receivePending()
        bob.chat.sendText("alice", text, from ?: bob.chat.store.messages("alice").single { it.text == to }.localId)
        session.chat.receive()
    }

    private fun sendPhotos(vararg names: String) = runBlocking {
        for (name in names) {
            bob.chat.sendFiles("alice", listOf(LocalOutgoingFile(File(folder.newFolder(), name).apply { writeBytes(Samples.photo()) })))
            session.chat.receive()
        }
    }

    private fun quotes(text: String) = compose.onAllNodes(isQuote and hasText(text)).fetchSemanticsNodes()
    private fun quoteOf(text: String) = compose.onNode(isQuote and hasText(text))
    private val isQuote = SemanticsMatcher("is a quote") { it.config.getOrNull(SemanticsActions.OnClick)?.label == t("ChatQuoteOpen") }

    private fun visible(text: String): Boolean = messages(text).any { compose.onAllNodesWithText(text)[it].isDisplayed() }

    /** Whether the list is still going somewhere. */
    private fun moving(): Boolean {
        val place = { compose.onAllNodes(hasScrollToIndexAction()).onLast().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() }
        val before = place()
        compose.mainClock.advanceTimeBy(100)
        return place() != before
    }

    private fun openLongConversationWithBob() {
        runBlocking {
            session.service.startChat(session.service.checkRecipient("bob"))
            repeat(40) { session.service.sendText("bob", "messaggio $it") }
            bob.chat.startChat(bob.chat.checkRecipient("alice"))
        }
        show()
        waitForText("messaggio 39")
        compose.onNodeWithText("messaggio 39", substring = true).performClick()
        waitForText("messaggio 38")
    }

    private fun receive(vararg texts: String) = runBlocking {
        for (text in texts) {
            bob.chat.sendText("alice", text)
            session.chat.receive()
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun windows() = Window.entries.map { arrayOf<Any>(it) }
    }
}
