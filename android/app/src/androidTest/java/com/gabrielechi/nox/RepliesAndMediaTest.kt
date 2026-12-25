package com.gabrielechi.nox

import android.Manifest
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToLog
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.gabrielechi.nox.core.account.AccountService
import com.gabrielechi.nox.core.account.IdentityChoice
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.chat.ChatMediaStore
import com.gabrielechi.nox.core.chat.ChatMessageStatus
import com.gabrielechi.nox.core.chat.ChatService
import com.gabrielechi.nox.core.chat.ChatStore
import com.gabrielechi.nox.core.chat.DirectoryAttachmentStorage
import com.gabrielechi.nox.core.chat.LocalOutgoingFile
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.core.vault.PreKeyManager
import com.gabrielechi.nox.platform.AndroidThumbnails
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Replies, photos and videos on a device, against a real NOX server: another user writes, and the app shows the quotes,
 * keeps the photo and the video encrypted, plays the video with the player of Android and saves a copy. Needs the same
 * argument as [FirstRunTest].
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class RepliesAndMediaTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(
        // Older versions of Android do not have it, and refuse to grant it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS) else TestRule { base, _ -> base },
    ).around(compose)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val server = InstrumentationRegistry.getArguments().getString("noxServer").orEmpty()
    private val graph get() = (compose.activity.application as NoxApplication).graph
    private val run = UUID.randomUUID().toString().take(8)
    private val password = "Aa1!" + UUID.randomUUID()
    private val folder by lazy { File(compose.activity.cacheDir, "other-$run").apply { mkdirs() } }
    private lateinit var other: ChatService

    @Before
    fun needsAServer() = assumeTrue("no noxServer argument: skipped", server.isNotBlank())

    @After
    fun tearDown() {
        if (server.isBlank()) return
        compose.runOnUiThread { graph.sessions.signOut() }
        folder.deleteRecursively()
    }

    private fun t(key: String, vararg args: Any?) = Texts.t(key, *args)
    private fun waitFor(matcher: SemanticsMatcher, timeout: Long = 60_000) = compose.waitUntilAtLeastOneExists(matcher, timeout)
    private fun waitForNo(matcher: SemanticsMatcher, timeout: Long = 60_000) = compose.waitUntilDoesNotExist(matcher, timeout)

    /** The bar of the video, at a position in milliseconds. */
    private fun position(at: (Float) -> Boolean) = hasContentDescription(t("MediaPosition")) and SemanticsMatcher("position") { node ->
        node.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.let { it.range.endInclusive > 11_000f && at(it.current) } == true
    }

    /** Another user on another device, without an interface. */
    private suspend fun signInOther(name: String): ChatService {
        val api = ApiClient()
        val accounts = AccountService(api)
        accounts.connect(server)
        accounts.register(server, name, password)
        val vault = accounts.signIn(server, name, password) { IdentityChoice.Cancel }.vault
        val storage = DirectoryAttachmentStorage(File(folder, "downloads"), File(folder, "work"))
        val store = ChatStore.open(ChatStore.defaultFile(folder, server, name), ChatStore.deriveStoreKey(vault.payloadKey))
        val media = ChatMediaStore(File(folder, "media"), ChatMediaStore.deriveFolderKey(vault.payloadKey), storage)
        return ChatService(api, vault, store, media, PreKeyManager(), storage, AndroidThumbnails(compose.activity))
    }

    private fun photo(): File {
        val bitmap = Bitmap.createBitmap(2400, 1600, Bitmap.Config.ARGB_8888)
        val sky = Paint().apply { shader = LinearGradient(0f, 0f, 0f, 1600f, 0xFF1E3A8A.toInt(), 0xFFF59E0B.toInt(), Shader.TileMode.CLAMP) }
        Canvas(bitmap).drawRect(0f, 0f, 2400f, 1600f, sky)
        return File(folder, "tramonto.jpg").apply { outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
    }

    private fun video(): File = File(folder, "onde.mp4").apply {
        instrumentation.context.assets.open("video.mp4").use { input -> outputStream().use { input.copyTo(it) } }
    }

    /** The bytes of the newest file of this name in the downloads, as another app sees them. */
    private fun savedCopy(name: String): ByteArray? {
        val resolver = compose.activity.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        return resolver.query(
            collection, arrayOf(MediaStore.Downloads._ID), "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.IS_PENDING} = 0",
            arrayOf(name), "${MediaStore.Downloads._ID} DESC",
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return null
            val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
            resolver.openInputStream(uri)!!.use { it.readBytes() }.also { resolver.delete(uri, null, null) }
        }
    }

    @Test
    fun repliesPhotosAndVideosFromAnotherUser() = try {
        val name = "emulator-$run"
        val otherName = "other-$run"
        runBlocking {
            other = signInOther(otherName)
            AccountService(ApiClient()).register(server, name, password)
            val session = graph.sessions.signIn(server, name, password, { IdentityChoice.Cancel }, { false })
            session.service.startChat(session.service.checkRecipient(otherName))
            other.startChat(other.checkRecipient(name))
            val question = session.service.sendText(otherName, "Domanda iniziale")
            repeat(18) { session.service.sendText(otherName, "messaggio $it") }
            other.receivePending()
            other.sendText(name, "Risposta alla domanda", question.localId)
        }
        val session = graph.sessions.active!!
        waitFor(hasText("Risposta alla domanda", substring = true))
        compose.onNodeWithText("Risposta alla domanda", substring = true).performClick()

        // From the quote to the original, and back.
        val quote = SemanticsMatcher("quote") { it.config.getOrNull(SemanticsActions.OnClick)?.label == t("ChatQuoteOpen") }
        waitFor(quote)
        compose.onNode(quote).performClick()
        waitFor(hasText(t("ChatBackToReply")))
        waitFor(hasText("Domanda iniziale"))
        compose.onNodeWithText(t("ChatBackToReply")).performClick()
        waitForNo(hasText(t("ChatBackToReply")))

        // An answer from here, chosen with a swipe.
        compose.onNodeWithText("Risposta alla domanda").performTouchInput { swipeRight(startX = centerX, endX = centerX + 260f, durationMillis = 400) }
        waitFor(hasText(t("ChatReplyTo", otherName)))
        compose.onNode(hasSetTextAction()).performTextInput("Grazie")
        compose.onNodeWithContentDescription(t("Send")).performClick()
        compose.waitUntil(60_000) { session.store.messages(otherName).last().run { text == "Grazie" && status == ChatMessageStatus.Sent } }
        runBlocking { other.receivePending() }
        assertEquals("Risposta alla domanda", other.store.messages(name).last().replyTo!!.text)

        // A photo and a video arrive, and NOX keeps them encrypted by itself.
        val photo = photo()
        val video = video()
        runBlocking {
            other.sendFiles(name, listOf(LocalOutgoingFile(photo)))
            other.sendFiles(name, listOf(LocalOutgoingFile(video)))
        }
        compose.waitUntil(120_000) { session.store.messages(otherName).count { it.status == ChatMessageStatus.Downloaded } == 2 }
        waitFor(hasText("onde.mp4"))

        // The video plays, and its position moves.
        compose.onNodeWithText("onde.mp4").performClick()
        waitFor(position { it >= 0f }, 90_000)
        // The bars leave while the video plays: a tap brings them back.
        compose.waitUntil(90_000) {
            if (compose.onAllNodes(position { it >= 0f }).fetchSemanticsNodes().isEmpty()) compose.onRoot().performClick()
            compose.onAllNodes(position { it >= 1_500f }).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(t("MediaSaveCopy")).performClick()
        waitFor(hasText(t("MediaCopySaved", "Download/NOX")))
        assertArrayEquals(video.readBytes(), savedCopy("onde.mp4"))

        // The photo before it.
        compose.onRoot().performTouchInput { swipeRight() }
        waitFor(hasContentDescription("tramonto.jpg"))
        waitFor(hasText("1 / 2"))
        compose.onNodeWithContentDescription("tramonto.jpg").performTouchInput { swipeLeft() }
        waitFor(hasText("2 / 2"))
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitForNo(hasText("2 / 2"))
        waitFor(hasContentDescription(t("Send")))
    } catch (e: Throwable) {
        runCatching { compose.onRoot(useUnmergedTree = true).printToLog("NOX-TEST") }
        throw e
    }
}
