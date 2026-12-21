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
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.AppGraph
import com.gabrielechi.nox.BuildConfig
import com.gabrielechi.nox.core.chat.ChatFormat
import com.gabrielechi.nox.core.chat.RecipientCheck
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.core.userFacingError
import com.gabrielechi.nox.data.ActiveSession
import com.gabrielechi.nox.platform.Biometrics
import com.gabrielechi.nox.platform.FileActions
import com.gabrielechi.nox.ui.LocalNotices
import com.gabrielechi.nox.ui.chats.ChatListScreen
import com.gabrielechi.nox.ui.chats.ChatListUiState
import com.gabrielechi.nox.ui.chats.ConversationRow
import com.gabrielechi.nox.ui.chats.NewChatModel
import com.gabrielechi.nox.ui.components.AuroraBackground
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.EdgeFade
import com.gabrielechi.nox.ui.components.NavItem
import com.gabrielechi.nox.ui.components.NoxDialog
import com.gabrielechi.nox.ui.components.NoxSheet
import com.gabrielechi.nox.ui.components.PillNavigationBar
import com.gabrielechi.nox.ui.components.TextAction
import com.gabrielechi.nox.ui.components.Tone
import com.gabrielechi.nox.ui.components.pressScale
import com.gabrielechi.nox.ui.contacts.ContactRow
import com.gabrielechi.nox.ui.contacts.ContactSheet
import com.gabrielechi.nox.ui.contacts.ContactsScreen
import com.gabrielechi.nox.ui.conversation.ConversationRoute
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
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** The signed-in app: home with three tabs and the conversations on top, with a shared avatar between them. */
@Composable
fun SignedInApp(graph: AppGraph, session: ActiveSession, launchRequests: MutableStateFlow<LaunchRequest?>) {
    val navigator = remember(session) { Navigator() }
    val drafts = remember(session) { Drafts() }
    val context = LocalContext.current
    val notices = LocalNotices.current
    var tab by rememberSaveable { mutableStateOf(HomeTab.Chats) }
    var shareRequest by remember { mutableStateOf<LaunchRequest.Share?>(null) }

    // The list of chats, kept while a conversation is on top: coming back finds it as it was.
    val listState = rememberLazyListState()
    val rows by rememberArchiveValue(session.store, null as List<ConversationRow>?) {
        val fingerprints = runCatching { session.service.contacts().associate { it.username.lowercase(Locale.ROOT) to it.fingerprint } }.getOrDefault(emptyMap())
        session.store.conversations().map { ConversationRow.from(it, session.username, fingerprints) }
    }

    // Requests from outside: a tapped notification opens its conversation, shared files ask where to send them.
    val request by launchRequests.collectAsState()
    LaunchedEffect(request) {
        when (val current = request) {
            is LaunchRequest.OpenConversation -> navigator.open(Destination.Conversation(current.username))
            is LaunchRequest.Share -> shareRequest = current
            null -> Unit
        }
        launchRequests.value = null
    }

    // First sign-in on Android 13+: ask once to show notifications.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !graph.settings.current.notificationPermissionAsked) {
            graph.settings.update { it.copy(notificationPermissionAsked = true) }
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    BackHandler(enabled = navigator.canGoBack) { navigator.back() }
    BackHandler(enabled = !navigator.canGoBack && tab != HomeTab.Chats) { tab = HomeTab.Chats }

    SharedTransitionLayout(Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = navigator.current,
            transitionSpec = {
                val opening = targetState is Destination.Conversation && initialState is Destination.Home
                if (opening) {
                    (slideInHorizontally(NoxMotion.offset) { it / 4 } + fadeIn(NoxMotion.enter())) togetherWith
                        (scaleOut(NoxMotion.smooth(), targetScale = 0.94f) + fadeOut(NoxMotion.exit(220)))
                } else {
                    (scaleIn(NoxMotion.smooth(), initialScale = 0.94f) + fadeIn(NoxMotion.enter())) togetherWith
                        (slideOutHorizontally(NoxMotion.offset) { it / 4 } + fadeOut(NoxMotion.exit(220)))
                }
            },
            label = "navigation",
        ) { destination ->
            when (destination) {
                Destination.Home -> HomeScreen(
                    graph = graph,
                    session = session,
                    tab = tab,
                    onTab = { tab = it },
                    chats = rows,
                    listState = listState,
                    onOpen = { navigator.open(Destination.Conversation(it)) },
                    // Someone not trusted yet: the fingerprint is compared in the conversation, as on the desktop.
                    onCheck = { check -> navigator.open(NewContact(check, preview = session.store.find(check.username) == null)) },
                    sharedScope = this@SharedTransitionLayout,
                    animatedScope = this@AnimatedContent,
                )
                is Destination.Conversation -> ConversationRoute(
                    session = session,
                    sessions = graph.sessions,
                    username = destination.username,
                    drafts = drafts,
                    onBack = navigator::back,
                    newContact = navigator.newContact?.takeIf { it.username == destination.username },
                    onNewContactChecked = navigator::newContactChecked,
                    avatar = { modifier, state ->
                        with(this@SharedTransitionLayout) {
                            Avatar(
                                state.username,
                                modifier.sharedElement(
                                    rememberSharedContentState("avatar-${state.username.lowercase(Locale.ROOT)}"),
                                    animatedVisibilityScope = this@AnimatedContent,
                                ),
                                size = 42.dp,
                                fingerprint = state.fingerprint,
                                verified = state.verified && !state.isSelf,
                            )
                        }
                    },
                )
            }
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
                navigator.open(Destination.Conversation(username))
            },
        )
    }
}

@Composable
private fun HomeScreen(
    graph: AppGraph,
    session: ActiveSession,
    tab: HomeTab,
    onTab: (HomeTab) -> Unit,
    chats: List<ConversationRow>?,
    listState: LazyListState,
    onOpen: (String) -> Unit,
    onCheck: (RecipientCheck) -> Unit,
    sharedScope: SharedTransitionScope,
    animatedScope: AnimatedVisibilityScope,
) {
    val scope = rememberCoroutineScope()
    var newChatOpen by remember { mutableStateOf(false) }
    val open by rememberUpdatedState(onOpen)
    val check by rememberUpdatedState(onCheck)
    val newChat = remember(session) {
        NewChatModel(
            session.service, scope, session.username,
            onOpen = { newChatOpen = false; open(it) },
            onCheck = { newChatOpen = false; check(it) },
        )
    }
    val rows = chats.orEmpty()
    val unread = rows.sumOf { it.unread }
    val closeNewChat = {
        newChatOpen = false
        newChat.clear()
    }
    BackHandler(enabled = newChatOpen && tab == HomeTab.Chats) { closeNewChat() }

    AuroraBackground(Modifier.fillMaxSize(), strength = 0.55f) {
        AnimatedContent(
            targetState = tab,
            transitionSpec = {
                val forward = targetState.ordinal > initialState.ordinal
                (fadeIn(NoxMotion.enter(260)) + slideInHorizontally(NoxMotion.offset) { if (forward) it / 10 else -it / 10 }) togetherWith
                    (fadeOut(NoxMotion.exit(140)) + slideOutHorizontally(NoxMotion.offset) { if (forward) -it / 10 else it / 10 })
            },
            label = "home-tab",
        ) { current ->
            when (current) {
                HomeTab.Chats -> ChatsTab(session, chats, listState, onOpen, newChat, newChatOpen, onProfile = { onTab(HomeTab.Settings) }, sharedScope, animatedScope)
                HomeTab.Contacts -> ContactsTab(session, onOpen)
                HomeTab.Settings -> SettingsTab(graph, session)
            }
        }

        val navigationInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        EdgeFade(Modifier.align(Alignment.BottomCenter).height(navigationInset + 96.dp), towardsBottom = true)
        val expanded by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 } }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(bottom = 14.dp)) {
            AnimatedVisibility(
                tab == HomeTab.Chats && rows.isNotEmpty() && !newChatOpen,
                enter = scaleIn(NoxMotion.bouncy()) + fadeIn(),
                exit = scaleOut() + fadeOut(),
                modifier = Modifier.align(Alignment.End).padding(end = 20.dp, bottom = 14.dp),
            ) {
                NewChatButton(expanded) {
                    newChatOpen = true
                    scope.launch { listState.animateScrollToItem(0) }
                }
            }
            PillNavigationBar(
                items = listOf(
                    NavItem(HomeTab.Chats.name, tr("AndroidChats"), NoxIcons.Message, badge = if (unread > 0 && tab != HomeTab.Chats) unread else 0),
                    NavItem(HomeTab.Contacts.name, tr("AndroidContacts"), NoxIcons.Users),
                    NavItem(HomeTab.Settings.name, tr("Settings"), NoxIcons.Settings),
                ),
                selected = tab.name,
                onSelect = { onTab(HomeTab.valueOf(it)) },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }

}

@Composable
private fun NewChatButton(expanded: Boolean, onClick: () -> Unit) {
    val colors = NoxTheme.colors
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .pressScale(interaction, 0.92f)
            .shadow(18.dp, CircleShape, spotColor = colors.primary)
            .height(58.dp)
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(colors.outgoingStart, colors.outgoingEnd)))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(NoxIcons.MessagePlus, contentDescription = tr("ChatNew"), tint = colors.onOutgoing, modifier = Modifier.size(24.dp))
        AnimatedVisibility(expanded) {
            Text(tr("ChatNew"), style = MaterialTheme.typography.labelLarge, color = colors.onOutgoing, modifier = Modifier.padding(start = 10.dp, end = 4.dp))
        }
    }
}

@Composable
private fun ChatsTab(
    session: ActiveSession,
    chats: List<ConversationRow>?,
    listState: LazyListState,
    onOpen: (String) -> Unit,
    newChat: NewChatModel,
    newChatOpen: Boolean,
    onProfile: () -> Unit,
    sharedScope: SharedTransitionScope,
    animatedScope: AnimatedVisibilityScope,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val connected by session.chat.realtimeConnected.collectAsState()
    val chatAvailable by session.chat.serverSupportsChat.collectAsState()
    ChatListScreen(
        state = ChatListUiState(
            session.username, chats.orEmpty(), query, connected, !chatAvailable,
            loading = chats == null,
            newChat = newChat.state.takeIf { newChatOpen || chats?.isEmpty() == true },
            newChatFocused = newChatOpen,
        ),
        onQuery = { query = it },
        onOpen = onOpen,
        newChat = newChat,
        onProfile = onProfile,
        listState = listState,
        avatar = { row, modifier ->
            with(sharedScope) {
                Avatar(
                    row.username,
                    modifier.sharedElement(rememberSharedContentState("avatar-${row.username.lowercase(Locale.ROOT)}"), animatedVisibilityScope = animatedScope),
                    fingerprint = row.fingerprint,
                    verified = row.verified,
                    warning = row.attention,
                )
            }
        },
    )
}

@Composable
private fun ContactsTab(session: ActiveSession, onOpen: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val notices = LocalNotices.current
    val clipboard = LocalClipboard.current
    var refresh by remember { mutableStateOf(0) }
    val contacts by rememberArchiveValue(session.store, emptyList<ContactRow>(), refresh) {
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
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable { onChoose(row.username) }.padding(10.dp),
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

