package com.gabrielechi.nox.ui.chats

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.core.chat.ChatFormat
import com.gabrielechi.nox.core.chat.ConversationSummary
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.ConnectionLine
import com.gabrielechi.nox.ui.components.CountBadge
import com.gabrielechi.nox.ui.components.EmptyState
import com.gabrielechi.nox.ui.components.IconCircleButton
import com.gabrielechi.nox.ui.components.LargeHeader
import com.gabrielechi.nox.ui.components.NoxTextField
import com.gabrielechi.nox.ui.components.StatusBanner
import com.gabrielechi.nox.ui.components.Tone
import com.gabrielechi.nox.ui.components.pressScale
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.ControlShape
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.delay

/** One row of the list of chats, already formatted. */
@Immutable
data class ConversationRow(
    val username: String,
    val title: String,
    val preview: String,
    val time: String,
    val unread: Int,
    val verified: Boolean,
    val attention: Boolean,
    val isSelf: Boolean,
    val fingerprint: String?,
) {
    companion object {
        fun from(summary: ConversationSummary, self: String, fingerprints: Map<String, String>, now: Instant = Instant.now()): ConversationRow {
            val conversation = summary.conversation
            val isSelf = conversation.username.equals(self, ignoreCase = true)
            return ConversationRow(
                username = conversation.username,
                title = conversation.displayName,
                preview = ChatFormat.preview(summary.lastMessage),
                time = summary.lastMessage?.let { ChatFormat.shortDate(it.shownAtUtc) } ?: ChatFormat.shortDate(summary.lastActivityUtc),
                unread = summary.unreadCount,
                verified = conversation.verified && !isSelf && conversation.pendingIdentity == null && !conversation.awaitsVerification,
                attention = conversation.pendingIdentity != null || conversation.awaitsVerification,
                isSelf = isSelf,
                fingerprint = fingerprints[conversation.username.lowercase(Locale.ROOT)],
            )
        }
    }
}

@Immutable
data class ChatListUiState(
    val username: String,
    val rows: List<ConversationRow>,
    val query: String = "",
    val connected: Boolean = true,
    val serverWithoutChat: Boolean = false,
    val loading: Boolean = false,
    /** The "New chat" card, when it is open in the list. Without chats it is always there. */
    val newChat: NewChatUiState? = null,
    /** How many times "New chat" was pressed: each time the keyboard opens on the card. */
    val newChatFocus: Int = 0,
)

/** What "New chat" does in the list; the card itself talks to [bar]. */
@Immutable
class NewChatEntry(
    val bar: NewChatActions,
    val onOpen: () -> Unit,
    val onClose: () -> Unit,
    /** On a tablet the card is beside the list: here there is only the button, in the header. */
    val beside: Boolean = false,
)

/**
 * The list of chats: title and connection state, the "New chat" card when it is open, and the conversations, newest
 * first. The search opens in place of the title. [selected] is the conversation open beside it.
 */
@Composable
fun ChatListScreen(
    state: ChatListUiState,
    onQuery: (String) -> Unit,
    onOpen: (String) -> Unit,
    newChat: NewChatEntry,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    selected: String? = null,
    avatar: @Composable (ConversationRow, Modifier) -> Unit = { row, avatarModifier ->
        Avatar(row.username, avatarModifier, fingerprint = row.fingerprint, verified = row.verified, warning = row.attention)
    },
) {
    val colors = NoxTheme.colors
    var searching by rememberSaveable { mutableStateOf(false) }
    val query = if (searching) state.query.trim() else ""
    val filtered = if (query.isEmpty()) state.rows else state.rows.filter {
        it.title.contains(query, ignoreCase = true) || it.preview.contains(query, ignoreCase = true)
    }
    val endSearch = {
        searching = false
        onQuery("")
    }
    BackHandler(enabled = state.newChat != null && state.rows.isNotEmpty()) { newChat.onClose() }
    BackHandler(enabled = searching) { endSearch() }
    val floating = !newChat.beside && state.newChat == null && state.rows.isNotEmpty() && !searching
    val expanded by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex == 0 } }
    // The rows come in one after the other the first time; later the list only moves what changes.
    var entered by rememberSaveable { mutableStateOf(false) }
    if (!entered && !state.loading) LaunchedEffect(Unit) { delay(ENTRANCE_MS); entered = true }

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            AnimatedContent(
                targetState = searching,
                transitionSpec = { fadeIn(NoxMotion.enter(220)) togetherWith fadeOut(NoxMotion.exit(100)) },
                label = "list-header",
            ) { open ->
                if (open) {
                    SearchBar(state.query, onQuery, endSearch)
                } else {
                    LargeHeader(
                        title = tr("AndroidChats"),
                        subtitle = { ConnectionLine(state.connected, if (state.connected) tr("AndroidOnline") else tr("AndroidOffline")) },
                        actions = {
                            if (state.rows.isNotEmpty()) {
                                IconCircleButton(NoxIcons.Search, tr("AndroidSearchChats"), { newChat.onClose(); searching = true }, tint = colors.onSurfaceVariant)
                            }
                            if (newChat.beside) IconCircleButton(NoxIcons.Plus, tr("ChatNew"), newChat.onOpen, tint = colors.primary)
                        },
                    )
                }
            }
            AnimatedVisibility(
                state.newChat != null && !searching,
                enter = expandVertically(NoxMotion.size) + fadeIn(NoxMotion.enter()),
                exit = shrinkVertically(NoxMotion.size) + fadeOut(NoxMotion.exit(140)),
            ) {
                // The last state stays on screen while the card closes.
                val shown = remember { mutableStateOf(NewChatUiState()) }
                state.newChat?.let { shown.value = it }
                NewChatBar(
                    shown.value, newChat.bar, Modifier.padding(start = 20.dp, end = 9.dp, bottom = 14.dp),
                    focus = state.newChatFocus,
                    onClose = newChat.onClose.takeIf { state.rows.isNotEmpty() },
                )
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().imePadding(), state = listState, contentPadding = PaddingValues(bottom = if (newChat.beside) 16.dp else 92.dp)) {
                if (state.serverWithoutChat) {
                    item(key = "no-chat-server") {
                        StatusBanner(tr("ServerDoesNotSupportChat"), Tone.Warning, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), icon = NoxIcons.Server)
                    }
                }
                if (state.rows.isEmpty() && !state.loading) {
                    item(key = "empty") {
                        EmptyState(
                            icon = NoxIcons.Message,
                            title = tr("ChatNoConversations"),
                            text = null,
                            modifier = Modifier.fillMaxWidth().padding(top = 72.dp).animateItem(fadeInSpec = NoxMotion.enter()),
                        )
                    }
                } else if (filtered.isEmpty() && query.isNotEmpty()) {
                    item(key = "no-results") {
                        Text(
                            tr("AndroidNoResults"),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(32.dp).animateItem(),
                        )
                    }
                }
                itemsIndexed(filtered, key = { _, row -> row.username.lowercase(Locale.ROOT) }) { index, row ->
                    ConversationItem(
                        row = row,
                        selected = row.username.equals(selected, ignoreCase = true),
                        onClick = { onOpen(row.username) },
                        avatar = { avatar(row, it) },
                        modifier = Modifier
                            .animateItem(fadeInSpec = NoxMotion.enter(), placementSpec = NoxMotion.offset, fadeOutSpec = NoxMotion.exit())
                            .enterInOrder(index, play = !entered),
                    )
                }
            }
        }
        AnimatedVisibility(
            floating,
            enter = scaleIn(NoxMotion.bouncy()) + fadeIn(),
            exit = scaleOut(NoxMotion.exit(140)) + fadeOut(NoxMotion.exit(140)),
            modifier = Modifier.align(Alignment.BottomEnd).padding(18.dp),
        ) { NewChatButton(expanded, newChat.onOpen) }
    }
}

/** "New chat" over the list: its text folds away while the list scrolls. */
@Composable
private fun NewChatButton(expanded: Boolean, onClick: () -> Unit) {
    val colors = NoxTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val label = tr("ChatNew")
    Row(
        Modifier
            .pressScale(interaction)
            .height(56.dp)
            .clip(ControlShape)
            .background(colors.mint)
            .border(2.dp, colors.inkStep, ControlShape)
            .clickable(interactionSource = interaction, indication = ripple(color = colors.onMint), role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(horizontal = 17.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(NoxIcons.Plus, contentDescription = null, tint = colors.onMint, modifier = Modifier.size(22.dp))
        AnimatedVisibility(expanded, enter = expandHorizontally(NoxMotion.size) + fadeIn(), exit = shrinkHorizontally(NoxMotion.size) + fadeOut()) {
            Text(label, style = MaterialTheme.typography.titleMedium, color = colors.onMint, maxLines = 1, modifier = Modifier.clearAndSetSemantics { }.padding(start = 9.dp))
        }
    }
}

private const val ENTRANCE_MS = 700L

/** Rises into place and fades in, a little after the element before it. */
@Composable
private fun Modifier.enterInOrder(index: Int, play: Boolean): Modifier {
    val progress = remember { Animatable(if (play) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (progress.value < 1f) progress.animateTo(1f, tween(NoxMotion.MEDIUM, NoxMotion.stagger(index), NoxMotion.EmphasizedDecelerate))
    }
    return graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 18.dp.toPx()
    }
}

@Composable
private fun SearchBar(query: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Box(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
        NoxTextField(
            value = query,
            onValueChange = onQuery,
            placeholder = tr("AndroidSearchChats"),
            leadingIcon = NoxIcons.Search,
            focusRequester = focus,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            trailing = { IconCircleButton(NoxIcons.Close, tr("Cancel"), onClose, size = 40.dp, iconSize = 19.dp, tint = NoxTheme.colors.onSurfaceVariant) },
        )
    }
}

@Composable
private fun ConversationItem(
    row: ConversationRow,
    selected: Boolean,
    onClick: () -> Unit,
    avatar: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = NoxTheme.colors
    val unread = row.unread > 0
    val background by animateColorAsState(if (selected) colors.surfaceContainerHigh else colors.surfaceContainerHigh.copy(alpha = 0f), label = "row-selected")
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 1.dp)
            .clip(ControlShape)
            .background(background)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .heightIn(min = 72.dp)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        avatar(Modifier.size(48.dp))
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (row.isSelf) tr("ChatYourselfName", row.title) else row.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (row.attention) {
                    Spacer(Modifier.width(6.dp))
                    Icon(NoxIcons.ShieldAlert, contentDescription = tr("ChatNotVerified"), tint = colors.tertiary, modifier = Modifier.size(15.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(row.time, style = MaterialTheme.typography.labelSmall, color = if (unread) colors.primary else colors.onSurfaceVariant)
            }
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.preview,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (unread) FontWeight.Medium else FontWeight.Normal),
                    color = if (unread) colors.onSurface else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                AnimatedVisibility(unread, enter = scaleIn(NoxMotion.bouncy()) + fadeIn(), exit = scaleOut() + fadeOut()) {
                    CountBadge(row.unread, Modifier.padding(start = 10.dp).animateContentSize())
                }
            }
        }
    }
}
