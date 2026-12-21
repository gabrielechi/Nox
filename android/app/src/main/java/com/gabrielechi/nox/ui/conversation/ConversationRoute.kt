package com.gabrielechi.nox.ui.conversation

import android.content.ClipData
import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.gabrielechi.nox.core.chat.ChatDirection
import com.gabrielechi.nox.core.chat.ChatMessageKind
import com.gabrielechi.nox.core.chat.ChatMessageStatus
import com.gabrielechi.nox.core.chat.ChatService
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.core.userFacingError
import com.gabrielechi.nox.data.ActiveSession
import com.gabrielechi.nox.data.SessionManager
import com.gabrielechi.nox.platform.FileActions
import com.gabrielechi.nox.platform.UriOutgoingFile
import com.gabrielechi.nox.ui.LocalNotices
import com.gabrielechi.nox.ui.components.NoxDialog
import com.gabrielechi.nox.ui.components.NoxSheet
import com.gabrielechi.nox.ui.components.SettingsRow
import com.gabrielechi.nox.ui.components.TextAction
import com.gabrielechi.nox.ui.components.Tone
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.navigation.NewContact
import com.gabrielechi.nox.ui.rememberArchiveValue
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import com.gabrielechi.nox.ui.verify.FingerprintCheck
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Files waiting in the composer of each conversation, kept while the app runs (also files shared from other apps). */
@Stable
class Drafts {
    val texts = mutableStateMapOf<String, String>()
    val files = mutableStateMapOf<String, List<UriOutgoingFile>>()

    fun key(username: String) = username.lowercase(Locale.ROOT)
}

/**
 * The conversation with its data: archive, sending, downloads, pickers, verification. [newContact] is set when "New
 * chat" opened it to compare the fingerprint; [onNewContactChecked] when that check is over and the conversation stays.
 */
@Composable
fun ConversationRoute(
    session: ActiveSession,
    sessions: SessionManager,
    username: String,
    drafts: Drafts,
    onBack: () -> Unit,
    newContact: NewContact? = null,
    onNewContactChecked: () -> Unit = {},
    showBack: Boolean = true,
    avatar: (@Composable (Modifier, ConversationUiState) -> Unit)? = null,
) {
    val context = LocalContext.current
    val notices = LocalNotices.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val service = session.service
    val store = session.store
    val draftKey = drafts.key(username)
    val listState = rememberLazyListState()

    // The first unread message when the conversation was opened: the "new messages" line stays there.
    val firstUnread = remember(username) {
        val conversation = store.find(username)
        val messages = store.messages(username).filter { it.isVisible }
        val lastRead = conversation?.lastReadMessageId
        val start = if (lastRead == null) 0 else messages.indexOfFirst { it.localId == lastRead } + 1
        messages.drop(start).firstOrNull { it.direction == ChatDirection.Incoming }?.localId
            ?.takeIf { lastRead != null }
    }

    val archive by rememberArchiveValue(store, null as ConversationData?, username) {
        val conversation = store.find(username)
        val fingerprint = runCatching { service.contacts().firstOrNull { it.username.equals(username, ignoreCase = true) }?.fingerprint }.getOrNull()
        ConversationData(
            title = conversation?.displayName ?: username,
            conversation = conversation,
            items = ChatItems.build(store.messages(username), firstUnread),
            fingerprint = fingerprint,
        )
    }

    val downloading = remember { mutableStateListOf<UUID>() }
    val progress = remember { mutableStateMapOf<UUID, Float>() }
    var selected by remember { mutableStateOf<ChatItem.Bubble?>(null) }
    var confirm by remember { mutableStateOf<String?>(null) }
    val check = remember(username) { FingerprintCheck(service, scope).also { if (newContact != null) it.open(newContact.check) } }
    LaunchedEffect(newContact) {
        if (newContact != null && check.state?.target?.check !== newContact.check) check.open(newContact.check)
    }

    // Progress of uploads and downloads, read a few times a second while something moves.
    val transferring = archive?.items?.filterIsInstance<ChatItem.Bubble>()
        ?.filter { it.message.kind == ChatMessageKind.File && it.message.status == ChatMessageStatus.Sending }
        ?.map { it.message.localId }.orEmpty() + downloading
    LaunchedEffect(transferring) {
        while (transferring.isNotEmpty()) {
            for (id in transferring) service.progress(id)?.let { progress[id] = it.fraction.toFloat() }
            progress.keys.retainAll(transferring.toSet())
            delay(120)
        }
        progress.clear()
    }

    // Visible on screen: no notification for this conversation, messages marked as read.
    LifecycleResumeEffect(username) {
        sessions.visibleConversation = username
        onPauseOrDispose { if (sessions.visibleConversation == username) sessions.visibleConversation = null }
    }
    LaunchedEffect(archive?.items?.size) { service.markRead(username) }

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAXIMUM_FILES)) { uris ->
        stage(context, drafts, draftKey, uris, notices::show)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        stage(context, drafts, draftKey, uris, notices::show)
    }

    val data = archive
    // Known before the messages are read, so the composer (or what replaces it) is right from the first frame.
    val opened = remember(username) { store.find(username) }
    val conversation = if (data != null) data.conversation else opened
    val isSelf = service.isSelf(username)
    val banner = conversation?.banner(isSelf)
    val state = ConversationUiState(
        username = conversation?.username ?: username,
        title = data?.title ?: username,
        isSelf = isSelf,
        verified = conversation?.verified == true,
        fingerprint = data?.fingerprint,
        banner = banner,
        canWrite = isSelf || (conversation != null && !conversation.awaitsVerification && conversation.pendingIdentity == null),
        items = data?.items.orEmpty(),
        progress = progress.toMap(),
        text = drafts.texts[draftKey].orEmpty(),
        staged = drafts.files[draftKey].orEmpty().map { StagedFile(it.reference, it.name, it.length) },
        loading = data == null,
        preview = conversation == null && !isSelf,
        check = check.state,
    )

    val currentOnNewContactChecked by rememberUpdatedState(onNewContactChecked)
    val actions = remember(username) {
        object : ConversationActions {
            override fun back() = onBack()
            override fun verify() {
                if (!check.isOpen) check.open(username)
            }
            override fun checkCode(value: String) = check.codeChanged(value, onTrusted = currentOnNewContactChecked)
            override fun cancelCheck() {
                // Someone new who is not in the archive: the conversation closes with its check, and nothing is kept.
                if (store.find(username) == null) {
                    onBack()
                } else {
                    check.close()
                    currentOnNewContactChecked()
                }
            }
            override fun ignoreIdentity() = service.ignorePendingIdentity(username)
            override fun text(value: String) {
                drafts.texts[draftKey] = value
            }
            override fun send() {
                val text = drafts.texts[draftKey].orEmpty().trim()
                val files = drafts.files[draftKey].orEmpty()
                if (text.length > ChatService.MAXIMUM_TEXT_LENGTH) {
                    notices.show(Texts.t("ChatMessageTooLong", ChatService.MAXIMUM_TEXT_LENGTH))
                    return
                }
                drafts.texts.remove(draftKey)
                drafts.files.remove(draftKey)
                session.chat.launch {
                    try {
                        if (files.isNotEmpty()) service.sendFiles(username, files)
                        if (text.isNotEmpty()) service.sendText(username, text)
                    } catch (e: Throwable) {
                        notices.show(userFacingError(e))
                    }
                }
            }
            override fun pickMedia() = mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            override fun pickFiles() = filePicker.launch(arrayOf("*/*"))
            override fun removeStaged(file: StagedFile) {
                drafts.files[draftKey] = drafts.files[draftKey].orEmpty().filterNot { it.reference == file.key }
            }
            override fun clear() {
                confirm = "clear"
            }
            override fun delete() {
                confirm = "delete"
            }
            override fun onLongPress(item: ChatItem.Bubble) {
                selected = item
            }
            override fun onRetry(item: ChatItem.Bubble) {
                session.chat.launch { runCatching { service.retry(item.message.localId) }.onFailure { notices.show(userFacingError(it)) } }
            }
            override fun onDownload(item: ChatItem.Bubble) {
                val id = item.message.localId
                if (id in downloading) return
                downloading += id
                session.chat.launch {
                    try {
                        service.downloadAttachment(id)
                        notices.show(Texts.t("AndroidSaved", "Download/NOX"))
                    } catch (e: Throwable) {
                        notices.show(userFacingError(e))
                    } finally {
                        scope.launch { downloading.remove(id) }
                    }
                }
            }
            override fun onOpen(item: ChatItem.Bubble) {
                val attachment = item.message.attachment ?: return
                val path = attachment.localPath
                when {
                    path != null -> FileActions.open(context, path, attachment.fileName)?.let(notices::show)
                    item.message.direction == ChatDirection.Incoming && item.message.status == ChatMessageStatus.Received -> onDownload(item)
                    item.message.status == ChatMessageStatus.Expired -> notices.show(Texts.t("ChatFileExpired"))
                }
            }
        }
    }

    BackHandler(enabled = check.isOpen) { actions.cancelCheck() }

    ConversationScreen(
        state = state,
        actions = actions,
        listState = listState,
        showBack = showBack,
        avatar = if (avatar != null) ({ modifier -> avatar(modifier, state) }) else ({ modifier ->
            com.gabrielechi.nox.ui.components.Avatar(state.username, modifier, fingerprint = state.fingerprint, verified = state.verified && !isSelf)
        }),
    )

    selected?.let { item ->
        MessageActionsSheet(
            item = item,
            onDismiss = { selected = null },
            onCopy = {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("NOX", item.message.text.orEmpty()))) }
                notices.show(Texts.t("AndroidCopied"))
            },
            onRetry = { actions.onRetry(item) },
            onOpen = { actions.onOpen(item) },
            onShare = {
                val attachment = item.message.attachment
                val path = attachment?.localPath
                if (path != null) FileActions.share(context, path, attachment.fileName)?.let(notices::show)
            },
            onDelete = { store.deleteMessage(item.message.localId) },
        )
    }

    confirm?.let { what ->
        val name = state.title
        NoxDialog(
            title = if (what == "clear") tr("ChatClear") else tr("ChatDelete"),
            text = if (what == "clear") tr("ChatClearConfirm", name) else tr("ChatDeleteConfirm", name),
            icon = NoxIcons.Trash,
            tone = Tone.Danger,
            onDismiss = { confirm = null },
            confirm = {
                TextAction(if (what == "clear") tr("ChatClear") else tr("ChatDelete"), {
                    confirm = null
                    if (what == "clear") {
                        store.clearConversation(username)
                    } else {
                        onBack()
                        store.deleteConversation(username)
                    }
                }, color = NoxTheme.colors.error)
            },
            dismiss = { TextAction(tr("Cancel"), { confirm = null }, color = NoxTheme.colors.onSurfaceVariant) },
        )
    }
}

private class ConversationData(
    val title: String,
    val conversation: com.gabrielechi.nox.core.chat.ChatConversation?,
    val items: List<ChatItem>,
    val fingerprint: String?,
)

const val MAXIMUM_FILES = 20

private fun stage(context: Context, drafts: Drafts, key: String, uris: List<Uri>, notify: (String) -> Unit) {
    if (uris.isEmpty()) return
    val current = drafts.files[key].orEmpty()
    val added = uris.map { UriOutgoingFile.from(context, it) }.filter { file -> current.none { it.reference == file.reference } }
    val all = current + added
    if (all.size > MAXIMUM_FILES) notify(Texts.t("AndroidTooManyFiles", MAXIMUM_FILES))
    drafts.files[key] = all.take(MAXIMUM_FILES)
}

/** Stages files shared from another app in the composer of [username]. */
fun stageShared(context: Context, drafts: Drafts, username: String, uris: List<Uri>, text: String?, notify: (String) -> Unit) {
    val key = drafts.key(username)
    stage(context, drafts, key, uris, notify)
    if (!text.isNullOrBlank()) drafts.texts[key] = (drafts.texts[key].orEmpty() + " " + text).trim()
}

@Composable
private fun MessageActionsSheet(
    item: ChatItem.Bubble,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onRetry: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = NoxTheme.colors
    val message = item.message
    fun run(action: () -> Unit): () -> Unit = { action(); onDismiss() }
    NoxSheet(onDismiss = onDismiss) {
        Column {
            Text(
                message.text?.take(140) ?: message.attachment?.fileName.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = 3,
            )
            Spacer(Modifier.height(12.dp))
            if (message.kind == ChatMessageKind.Text) SettingsRow(NoxIcons.Copy, tr("AndroidCopyText"), onClick = run(onCopy), trailing = null)
            if (message.status == ChatMessageStatus.Failed) SettingsRow(NoxIcons.Retry, tr("ChatRetry"), onClick = run(onRetry), trailing = null)
            if (message.kind == ChatMessageKind.File && message.attachment?.localPath != null) {
                SettingsRow(NoxIcons.Open, tr("AndroidOpen"), onClick = run(onOpen), trailing = null)
                SettingsRow(NoxIcons.Share, tr("AndroidShare"), onClick = run(onShare), trailing = null, tint = colors.secondary)
            }
            SettingsRow(NoxIcons.Trash, tr("AndroidDeleteMessage"), onClick = run(onDelete), trailing = null, tint = colors.error, titleColor = colors.error)
        }
    }
}
