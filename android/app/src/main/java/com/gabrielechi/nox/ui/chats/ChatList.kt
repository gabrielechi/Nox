package com.gabrielechi.nox.ui.chats

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.core.chat.ChatFormat
import com.gabrielechi.nox.core.chat.ConversationSummary
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.ConnectionLine
import com.gabrielechi.nox.ui.components.EmptyState
import com.gabrielechi.nox.ui.components.IconCircleButton
import com.gabrielechi.nox.ui.components.LargeHeader
import com.gabrielechi.nox.ui.components.NoxTextField
import com.gabrielechi.nox.ui.components.StatusBanner
import com.gabrielechi.nox.ui.components.Tone
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import java.time.Instant
import java.util.Locale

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
    /** The "New chat" bar, when open: it takes the place of the search. Without chats it is always there. */
    val newChat: NewChatUiState? = null,
    /** Opened by the "New chat" button: the keyboard opens with the bar. */
    val newChatFocused: Boolean = false,
)

/** The list of chats: big title, connection state, search and the conversations, newest first. */
@Composable
fun ChatListScreen(
    state: ChatListUiState,
    onQuery: (String) -> Unit,
    onOpen: (String) -> Unit,
    newChat: NewChatActions,
    onProfile: () -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    bottomPadding: Int = 120,
    avatar: @Composable (ConversationRow, Modifier) -> Unit = { row, avatarModifier ->
        Avatar(row.username, avatarModifier, fingerprint = row.fingerprint, verified = row.verified, warning = row.attention)
    },
) {
    val colors = NoxTheme.colors
    val filtered = if (state.query.isBlank()) state.rows else state.rows.filter {
        it.title.contains(state.query.trim(), ignoreCase = true) || it.preview.contains(state.query.trim(), ignoreCase = true)
    }
    LazyColumn(
        modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(bottom = bottomPadding.dp),
    ) {
        item(key = "header") {
            Column(Modifier.statusBarsPadding()) {
                LargeHeader(
                    title = tr("AndroidChats"),
                    subtitle = {
                        ConnectionLine(
                            connected = state.connected,
                            text = if (state.connected) tr("AndroidOnline") else tr("AndroidOffline"),
                        )
                    },
                    actions = {
                        Box(Modifier.clip(CircleShape).clickable(onClick = onProfile).padding(4.dp)) {
                            Avatar(state.username, size = 40.dp)
                        }
                    },
                )
                AnimatedContent(
                    targetState = state.newChat,
                    contentKey = { it != null },
                    transitionSpec = { fadeIn(NoxMotion.enter()) togetherWith fadeOut(NoxMotion.exit(120)) },
                    label = "new-chat",
                ) { bar ->
                    val field = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                    when {
                        bar != null -> NewChatBar(bar, newChat, field, autoFocus = state.newChatFocused)
                        state.rows.isNotEmpty() -> NoxTextField(
                            value = state.query,
                            onValueChange = onQuery,
                            placeholder = tr("AndroidSearchChats"),
                            leadingIcon = NoxIcons.Search,
                            modifier = field,
                            trailing = {
                                AnimatedVisibility(state.query.isNotEmpty(), enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
                                    IconCircleButton(NoxIcons.Close, tr("Cancel"), { onQuery("") }, size = 36.dp, iconSize = 18.dp, tint = colors.onSurfaceVariant)
                                }
                            },
                        )
                    }
                }
                if (state.serverWithoutChat) {
                    StatusBanner(tr("ServerDoesNotSupportChat"), Tone.Warning, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), icon = NoxIcons.Server)
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (state.rows.isEmpty() && !state.loading) {
            item(key = "empty") {
                EmptyState(
                    icon = NoxIcons.MessagePlus,
                    title = tr("ChatNoConversations"),
                    text = null,
                    modifier = Modifier.fillMaxWidth().padding(top = 48.dp).animateItem(),
                )
            }
        } else if (filtered.isEmpty() && state.query.isNotBlank()) {
            item(key = "no-results") {
                Text(
                    tr("AndroidNoResults"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(32.dp).animateItem(),
                )
            }
        }
        items(filtered, key = { it.username.lowercase(Locale.ROOT) }) { row ->
            ConversationItem(
                row = row,
                onClick = { onOpen(row.username) },
                avatar = { avatar(row, it) },
                modifier = Modifier.animateItem(fadeInSpec = NoxMotion.enter(), placementSpec = NoxMotion.offset, fadeOutSpec = NoxMotion.exit()),
            )
        }
    }
}

@Composable
private fun ConversationItem(
    row: ConversationRow,
    onClick: () -> Unit,
    avatar: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = NoxTheme.colors
    val unread = row.unread > 0
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onClick)
            .heightIn(min = 76.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        avatar(Modifier.size(54.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (row.isSelf) tr("ChatYourselfName", row.title) else row.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (row.attention) {
                    Spacer(Modifier.width(6.dp))
                    Icon(NoxIcons.ShieldAlert, contentDescription = tr("ChatNotVerified"), tint = colors.tertiary, modifier = Modifier.size(15.dp))
                }
                Spacer(Modifier.weight(0.01f))
                Spacer(Modifier.width(8.dp))
                Text(
                    row.time,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (unread) colors.primary else colors.onSurfaceFaint,
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.preview,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (unread) colors.onSurface else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                AnimatedVisibility(unread, enter = scaleIn(NoxMotion.bouncy()) + fadeIn(), exit = scaleOut() + fadeOut()) {
                    Box(
                        Modifier
                            .padding(start = 10.dp)
                            .heightIn(min = 22.dp)
                            .widthIn(min = 22.dp)
                            .clip(CircleShape)
                            .background(colors.primary)
                            .padding(horizontal = 7.dp)
                            .animateContentSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (row.unread > 99) "99+" else row.unread.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onPrimary,
                        )
                    }
                }
            }
        }
    }
}

