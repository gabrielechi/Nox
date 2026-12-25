package com.gabrielechi.nox.ui.main

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.AppGraph
import com.gabrielechi.nox.BuildConfig
import com.gabrielechi.nox.core.chat.ChatFormat
import com.gabrielechi.nox.core.chat.ChatMediaFile
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.core.userFacingError
import com.gabrielechi.nox.data.ActiveSession
import com.gabrielechi.nox.platform.Biometrics
import com.gabrielechi.nox.platform.FileActions
import com.gabrielechi.nox.platform.MediaStoreAttachments
import com.gabrielechi.nox.ui.LocalNotices
import com.gabrielechi.nox.ui.WindowLayout
import com.gabrielechi.nox.ui.chats.ChatListScreen
import com.gabrielechi.nox.ui.chats.ChatListUiState
import com.gabrielechi.nox.ui.chats.ConversationRow
import com.gabrielechi.nox.ui.chats.NewChatActions
import com.gabrielechi.nox.ui.chats.NewChatBar
import com.gabrielechi.nox.ui.chats.NewChatEntry
import com.gabrielechi.nox.ui.chats.NewChatModel
import com.gabrielechi.nox.ui.chats.NewChatUiState
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.GraphPaper
import com.gabrielechi.nox.ui.components.NavItem
import com.gabrielechi.nox.ui.components.NoxDialog
import com.gabrielechi.nox.ui.components.NoxSheet
import com.gabrielechi.nox.ui.components.Owl
import com.gabrielechi.nox.ui.components.TextAction
import com.gabrielechi.nox.ui.components.Tone
import com.gabrielechi.nox.ui.components.keepAboveKeyboard
import com.gabrielechi.nox.ui.components.keyboardVisible
import com.gabrielechi.nox.ui.contacts.ContactRow
import com.gabrielechi.nox.ui.contacts.ContactSheet
import com.gabrielechi.nox.ui.contacts.ContactsScreen
import com.gabrielechi.nox.ui.conversation.ConversationRoute
import com.gabrielechi.nox.ui.conversation.ConversationUiState
import com.gabrielechi.nox.ui.conversation.Drafts
import com.gabrielechi.nox.ui.conversation.stageShared
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.navigation.Destination
import com.gabrielechi.nox.ui.navigation.HomeTab
import com.gabrielechi.nox.ui.navigation.LaunchRequest
import com.gabrielechi.nox.ui.navigation.Navigator
import com.gabrielechi.nox.ui.navigation.NewContact
import com.gabrielechi.nox.ui.rememberArchiveValue
import com.gabrielechi.nox.ui.settings.LicensesSheet
import com.gabrielechi.nox.ui.settings.SettingsActions
import com.gabrielechi.nox.ui.settings.SettingsScreen
import com.gabrielechi.nox.ui.settings.SettingsUiState
import com.gabrielechi.nox.ui.theme.ControlShape
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import com.gabrielechi.nox.ui.viewer.Gallery
import com.gabrielechi.nox.ui.viewer.MediaViewer
import com.gabrielechi.nox.ui.windowLayout
import com.gabrielechi.nox.ui.windowSize
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The signed-in app: the home with its three pages and the conversations. On a phone a conversation covers the home,
 * with the avatar moving from one to the other; on a tablet it stands beside the list of chats ([WindowLayout]).
 */
@Composable
fun SignedInApp(graph: AppGraph, session: ActiveSession, launchRequests: MutableStateFlow<LaunchRequest?>) {
    val navigator = remember(session) { Navigator() }
    val drafts = remember(session) { Drafts() }
    val context = LocalContext.current
    val notices = LocalNotices.current
    var tab by rememberSaveable { mutableStateOf(HomeTab.Chats) }
    var shareRequest by remember { mutableStateOf<LaunchRequest.Share?>(null) }
    var gallery by remember { mutableStateOf<Gallery?>(null) }
    var savingCopies by remember { mutableStateOf(false) }

    // First sign-in on Android 13+: ask once to show notifications.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !graph.settings.current.notificationPermissionAsked) {
            graph.settings.update { it.copy(notificationPermissionAsked = true) }
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Read here and not in the page, so coming back from a conversation the list is already there.
    val rows by rememberArchiveValue(session.store, null as List<ConversationRow>?) {
        val fingerprints = runCatching { session.service.contacts().associate { it.username.lowercase(Locale.ROOT) to it.fingerprint } }.getOrDefault(emptyMap())
        session.store.conversations().map { ConversationRow.from(it, session.username, fingerprints) }
    }
    val listState = rememberLazyListState()
    val layout = windowLayout()
    val twoPanes = layout == WindowLayout.TwoPanes
    // "New chat": a card in the list, open when asked for (or always, without chats); beside the list on a tablet.
    var newChatOpen by rememberSaveable { mutableStateOf(false) }
    var newChatFocus by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val newChat = remember(session) {
        NewChatModel(
            session.service, scope, session.username,
            onOpen = {
                // The conversation opens to be read: the keyboard of the bar leaves with it.
                focus.clearFocus()
                newChatOpen = false
                tab = HomeTab.Chats
                navigator.open(Destination.Conversation(it))
            },
            // Someone not trusted yet: the fingerprint is compared in the conversation, as on the desktop.
            onCheck = { check ->
                newChatOpen = false
                tab = HomeTab.Chats
                navigator.open(NewContact(check, preview = session.store.find(check.username) == null))
            },
        )
    }
    val closeNewChat = {
        newChatOpen = false
        newChatFocus = 0
        newChat.cancel()
    }
    val openChat: (String) -> Unit = { username ->
        closeNewChat()
        tab = HomeTab.Chats
        // Beside the list there is no pile of conversations: back closes the open one.
        if (twoPanes && !username.equals((navigator.current as? Destination.Conversation)?.username, ignoreCase = true)) navigator.home()
        navigator.open(Destination.Conversation(username))
    }

    // The photos kept by NOX are encrypted: a copy in clear goes where the other apps can find it.
    val saveCopies: (List<ChatMediaFile>) -> Unit = { files ->
        savingCopies = true
        session.chat.launch {
            val result = runCatching { withContext(Dispatchers.IO) { files.forEach { graph.attachments.saveCopy(session.service.media, it) } } }
            notices.show(
                when (val error = result.exceptionOrNull()) {
                    null -> Texts.t("MediaCopySaved", MediaStoreAttachments.SHOWN_FOLDER)
                    is FileNotFoundException -> Texts.t("ChatFileNoLongerOnDevice")
                    else -> Texts.t("MediaCopyFailed", userFacingError(error))
                },
            )
            withContext(Dispatchers.Main) { savingCopies = false }
        }
    }

    // Requests from outside: a tapped notification opens its conversation, shared files ask where to send them.
    val request by launchRequests.collectAsState()
    LaunchedEffect(request) {
        when (val current = request) {
            is LaunchRequest.OpenConversation -> {
                gallery = null
                openChat(current.username)
            }
            is LaunchRequest.Share -> {
                gallery = null
                shareRequest = current
            }
            null -> Unit
        }
        launchRequests.value = null
    }

    val chatsPage: @Composable ((@Composable (String, Modifier) -> Modifier)?) -> Unit = { avatarModifier ->
        ChatsTab(
            session, rows, listState, openChat,
            newChat = newChat.state.takeIf { !twoPanes && (newChatOpen || rows?.isEmpty() == true) },
            newChatFocus = newChatFocus,
            entry = NewChatEntry(
                newChat,
                onOpen = {
                    if (twoPanes) navigator.home()
                    newChatOpen = true
                    newChatFocus++
                    scope.launch { listState.animateScrollToItem(0) }
                },
                onClose = closeNewChat,
                beside = twoPanes,
            ),
            selected = if (twoPanes) (navigator.current as? Destination.Conversation)?.username else null,
            avatarModifier = avatarModifier,
        )
    }
    val conversation: @Composable (Destination.Conversation, (@Composable (Modifier, ConversationUiState) -> Unit)?) -> Unit = { destination, avatar ->
        ConversationRoute(
            session = session,
            sessions = graph.sessions,
            username = destination.username,
            drafts = drafts,
            onBack = navigator::back,
            onOpenMedia = { gallery = it },
            onSaveCopies = saveCopies,
            newContact = navigator.newContact?.takeIf { it.username == destination.username },
            onNewContactChecked = navigator::newContactChecked,
            showBack = !twoPanes,
            avatar = avatar,
        )
    }

    val home: @Composable (@Composable () -> Unit) -> Unit = { chats ->
        val unread = rows.orEmpty().sumOf { it.unread }
        GraphPaper(Modifier.fillMaxSize()) {
            HomeFrame(
                layout = layout,
                items = listOf(
                    NavItem(HomeTab.Chats.name, tr("AndroidChats"), NoxIcons.Message, badge = if (tab != HomeTab.Chats) unread else 0),
                    NavItem(HomeTab.Contacts.name, tr("AndroidContacts"), NoxIcons.Users),
                    NavItem(HomeTab.Settings.name, tr("Settings"), NoxIcons.Settings),
                ),
                tab = tab,
                username = session.username,
                onTab = { tab = it },
            ) { page ->
                when (page) {
                    HomeTab.Chats -> chats()
                    HomeTab.Contacts -> ContactsTab(session, openChat)
                    HomeTab.Settings -> SettingsTab(graph, session)
                }
            }
        }
    }

    if (twoPanes) {
        // Before the pages, whose own handlers (a check to close, the search) come first.
        BackHandler(enabled = navigator.canGoBack && tab == HomeTab.Chats) { navigator.back() }
        BackHandler(enabled = tab != HomeTab.Chats) { tab = HomeTab.Chats }
        home {
            ChatPanes(current = navigator.current, list = { chatsPage(null) }) { destination ->
                when (destination) {
                    Destination.Home -> StartChatPage(newChat.state, newChat, newChatFocus)
                    is Destination.Conversation -> conversation(destination, null)
                }
            }
        }
    } else {
        BackHandler(enabled = !navigator.canGoBack && tab != HomeTab.Chats) { tab = HomeTab.Chats }
        StackedPages(navigator) { destination, pageScope ->
            val shared: @Composable (String, Modifier) -> Modifier = { username, modifier ->
                modifier.sharedElement(rememberSharedContentState("avatar-${username.lowercase(Locale.ROOT)}"), animatedVisibilityScope = pageScope)
            }
            when (destination) {
                Destination.Home -> home { chatsPage(shared) }
                is Destination.Conversation -> conversation(destination) { modifier, state ->
                    Avatar(state.username, shared(state.username, modifier), size = 38.dp, fingerprint = state.fingerprint, verified = state.verified && !state.isSelf)
                }
            }
        }
    }

    // Over everything, the list beside the conversation too.
    AnimatedContent(
        targetState = gallery,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = { fadeIn(NoxMotion.enter(NoxMotion.SHORT)) togetherWith fadeOut(NoxMotion.exit()) using null },
        label = "viewer",
    ) { shown ->
        if (shown != null) {
            MediaViewer(
                session.service.media, shown,
                onSave = { saveCopies(listOf(it.file)) },
                onClose = { gallery = null },
                saving = savingCopies,
            )
        }
    }

    shareRequest?.let { share ->
        ShareSheet(
            session = session,
            onDismiss = { shareRequest = null },
            onChoose = { username ->
                shareRequest = null
                stageShared(context, drafts, username, share.uris, share.text, notices::show)
                navigator.home()
                openChat(username)
            },
        )
    }
}

@Composable
private fun ChatsTab(
    session: ActiveSession,
    rows: List<ConversationRow>?,
    listState: LazyListState,
    onOpen: (String) -> Unit,
    newChat: NewChatUiState?,
    newChatFocus: Int,
    entry: NewChatEntry,
    selected: String? = null,
    avatarModifier: (@Composable (String, Modifier) -> Modifier)? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val connected by session.chat.realtimeConnected.collectAsState()
    val chatAvailable by session.chat.serverSupportsChat.collectAsState()
    ChatListScreen(
        state = ChatListUiState(session.username, rows.orEmpty(), query, connected, !chatAvailable, loading = rows == null, newChat = newChat, newChatFocus = newChatFocus),
        onQuery = { query = it },
        onOpen = onOpen,
        newChat = entry,
        listState = listState,
        selected = selected,
        avatar = { row, modifier ->
            Avatar(
                row.username,
                avatarModifier?.invoke(row.username, modifier) ?: modifier,
                size = 48.dp,
                fingerprint = row.fingerprint,
                verified = row.verified,
                warning = row.attention,
            )
        },
    )
}

/** Beside the list of chats when none is open: the card to start one. */
@Composable
internal fun StartChatPage(state: NewChatUiState, actions: NewChatActions, focus: Int) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedVisibility(!keyboardVisible() && windowSize().height >= 480.dp) { Owl(104.dp, Modifier.padding(bottom = 26.dp)) }
        NewChatBar(state, actions, Modifier.widthIn(max = 460.dp).keepAboveKeyboard(), focus = focus)
    }
}

@Composable
private fun ContactsTab(session: ActiveSession, onOpen: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val notices = LocalNotices.current
    val clipboard = LocalClipboard.current
    var refresh by remember { mutableStateOf(0) }
    val contacts by rememberArchiveValue(session.store, null as List<ContactRow>?, refresh) {
        session.service.contacts().filterNot { session.service.isSelf(it.username) }.map(ContactRow::from)
    }
    var selected by remember { mutableStateOf<ContactRow?>(null) }
    var removing by remember { mutableStateOf<ContactRow?>(null) }
    ContactsScreen(contacts, onSelect = { selected = it })
    selected?.let { contact ->
        ContactSheet(
            contact = contact,
            onDismiss = { selected = null },
            onOpenChat = {
                selected = null
                session.service.openConversation(contact.username, verified = false)
                onOpen(contact.username)
            },
            onCopy = {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("NOX", contact.fingerprint))) }
                notices.show(Texts.t("AndroidCopied"))
            },
            onRemove = { removing = contact },
        )
    }
    removing?.let { contact ->
        NoxDialog(
            title = tr("RemoveTrustedContactAlt"),
            text = tr("RemoveTrustedContact", contact.username),
            icon = NoxIcons.UserX,
            tone = Tone.Danger,
            onDismiss = { removing = null },
            confirm = {
                TextAction(tr("RemoveContact"), {
                    removing = null
                    selected = null
                    session.chat.launch {
                        runCatching { session.service.removeContact(contact.username) }.onFailure { notices.show(userFacingError(it)) }
                        refresh++
                    }
                }, color = NoxTheme.colors.error)
            },
            dismiss = { TextAction(tr("Cancel"), { removing = null }, color = NoxTheme.colors.onSurfaceVariant) },
        )
    }
}

@Composable
private fun SettingsTab(graph: AppGraph, session: ActiveSession) {
    val context = LocalContext.current
    val notices = LocalNotices.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.values.collectAsState()
    val updates by graph.updates.values.collectAsState()
    var licenses by remember { mutableStateOf(false) }
    var logout by remember { mutableStateOf(false) }
    var savedPassword by remember { mutableStateOf(graph.savedPasswords.has(session.serverUrl, session.username)) }
    var notificationsAllowed by remember { mutableStateOf(graph.notifier.canNotify) }
    val stats by rememberArchiveValue(session.store, null as String?) {
        val store = session.store
        Texts.t("ChatArchiveStats", ChatFormat.fileSize(store.fileSize), store.conversations().size, store.messageCount)
    }
    val mediaStats by rememberArchiveValue(session.store, null as String?) {
        val usage = withContext(Dispatchers.IO) { session.service.media.usage() }
        Texts.t("MediaStats", ChatFormat.fileSize(usage.bytes), usage.files)
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsAllowed = graph.notifier.canNotify
        if (!granted) {
            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        session.chat.launch {
            try {
                withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "w")!!.use { session.store.exportTo(it) } }
                notices.show(Texts.t("AndroidExportDone"))
            } catch (e: Throwable) {
                notices.show(userFacingError(e))
            }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        session.chat.launch {
            val copy = File(context.cacheDir, "import.noxchat")
            try {
                val result = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)!!.use { input -> copy.outputStream().use { input.copyTo(it) } }
                    session.store.import(copy)
                }
                notices.show(Texts.t("AndroidImportDone", result.conversations, result.messages))
            } catch (e: Throwable) {
                notices.show(userFacingError(e))
            } finally {
                copy.delete()
            }
        }
    }

    val state = SettingsUiState(
        username = session.username,
        server = session.serverUrl.substringAfter("://"),
        fingerprint = session.fingerprint,
        settings = settings,
        version = BuildConfig.VERSION_NAME,
        archiveStats = stats,
        mediaStats = mediaStats,
        canLock = Biometrics.canLock(context),
        hasSavedPassword = savedPassword,
        notificationsAllowed = notificationsAllowed,
        newVersion = updates.available?.versionName,
    )
    val actions = remember(session) {
        object : SettingsActions {
            override fun update(change: (com.gabrielechi.nox.data.AppSettings) -> com.gabrielechi.nox.data.AppSettings) {
                val before = graph.settings.current
                graph.settings.update(change)
                val after = graph.settings.current
                if (before.backgroundConnection != after.backgroundConnection) graph.sessions.backgroundConnectionChanged(after.backgroundConnection)
                if (before.autoDownloadMedia != after.autoDownloadMedia) graph.sessions.autoDownloadMediaChanged(after.autoDownloadMedia)
            }
            override fun copyFingerprint() {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("NOX", session.fingerprint))) }
                notices.show(Texts.t("AndroidCopied"))
            }
            override fun allowNotifications() {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            override fun forgetPassword() {
                graph.savedPasswords.forget(session.serverUrl, session.username)
                savedPassword = false
            }
            override fun exportArchive() = exporter.launch(session.username.lowercase(Locale.ROOT) + ".noxchat")
            override fun importArchive() = importer.launch(arrayOf("*/*"))
            override fun downloadUpdate() {
                graph.updates.values.value.available?.let { FileActions.browse(context, it.url)?.let(notices::show) }
            }
            override fun licenses() {
                licenses = true
            }
            override fun logout() {
                logout = true
            }
        }
    }
    SettingsScreen(state, actions)

    if (licenses) LicensesSheet { licenses = false }
    if (logout) {
        NoxDialog(
            title = tr("Logout"),
            text = tr("LogOutOfThisSession"),
            icon = NoxIcons.LogOut,
            tone = Tone.Danger,
            onDismiss = { logout = false },
            confirm = { TextAction(tr("Logout"), { logout = false; graph.sessions.signOut() }, color = NoxTheme.colors.error) },
            dismiss = { TextAction(tr("Cancel"), { logout = false }, color = NoxTheme.colors.onSurfaceVariant) },
        )
    }
}

/** "Send with NOX": the conversation that receives the shared files. */
@Composable
private fun ShareSheet(session: ActiveSession, onDismiss: () -> Unit, onChoose: (String) -> Unit) {
    val colors = NoxTheme.colors
    val rows by rememberArchiveValue(session.store, emptyList<ConversationRow>()) {
        session.store.conversations().map { ConversationRow.from(it, session.username, emptyMap()) }
            .filter { row -> session.store.find(row.username)?.let { !it.awaitsVerification && it.pendingIdentity == null } ?: false }
    }
    NoxSheet(onDismiss) {
        Text(tr("AndroidChooseConversation"), style = MaterialTheme.typography.headlineSmall, color = colors.onSurface)
        Spacer(Modifier.height(12.dp))
        LazyColumn(Modifier.heightIn(max = 480.dp)) {
            items(rows, key = { it.username.lowercase(Locale.ROOT) }) { row ->
                Row(
                    Modifier.fillMaxWidth().clip(ControlShape).clickable { onChoose(row.username) }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(row.username, size = 44.dp, verified = row.verified)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        if (row.isSelf) tr("ChatYourselfName", row.title) else row.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

