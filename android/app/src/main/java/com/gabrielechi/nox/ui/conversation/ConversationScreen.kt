package com.gabrielechi.nox.ui.conversation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.BAR_ALPHA
import com.gabrielechi.nox.ui.components.EdgeFade
import com.gabrielechi.nox.ui.components.EmptyState
import com.gabrielechi.nox.ui.components.IconCircleButton
import com.gabrielechi.nox.ui.components.NoxTopBar
import com.gabrielechi.nox.ui.components.StatusBanner
import com.gabrielechi.nox.ui.components.TextAction
import com.gabrielechi.nox.ui.components.Tone
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import kotlinx.coroutines.launch
import java.util.UUID

@Immutable
data class ConversationUiState(
    val username: String,
    val title: String,
    val isSelf: Boolean = false,
    val verified: Boolean = false,
    val fingerprint: String? = null,
    val banner: ConversationBanner? = null,
    val canWrite: Boolean = true,
    val items: List<ChatItem> = emptyList(),
    val progress: Map<UUID, Float> = emptyMap(),
    val text: String = "",
    val staged: List<StagedFile> = emptyList(),
)

interface ConversationActions : BubbleActions {
    fun back()
    fun verify()
    fun ignoreIdentity()
    fun text(value: String)
    fun send()
    fun pickMedia()
    fun pickFiles()
    fun removeStaged(file: StagedFile)
    fun clear()
    fun delete()
}

/** A conversation: header, banner, messages from the bottom, the composer (or "verify to reply"). */
@Composable
fun ConversationScreen(
    state: ConversationUiState,
    actions: ConversationActions,
    listState: LazyListState = rememberLazyListState(),
    avatar: @Composable (Modifier) -> Unit = { Avatar(state.username, it, fingerprint = state.fingerprint, verified = state.verified && !state.isSelf) },
) {
    val colors = NoxTheme.colors
    val density = LocalDensity.current
    var topHeight by remember { mutableIntStateOf(0) }
    var bottomHeight by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val atBottom by remember { derivedStateOf { listState.firstVisibleItemIndex <= 1 } }

    Box(Modifier.fillMaxSize().background(colors.background)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val bubbleWidth = maxWidth * 0.8f
            if (state.items.isEmpty()) {
                EmptyState(
                    icon = if (state.isSelf) NoxIcons.Smartphone else NoxIcons.ShieldCheck,
                    title = if (state.isSelf) tr("ChatYourDevicesOnly") else state.title,
                    text = if (state.isSelf) tr("ChatEmptySelf") else tr("ChatEmpty", state.title),
                    modifier = Modifier.align(Alignment.Center).padding(top = with(density) { topHeight.toDp() }),
                )
            }
            LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = with(density) { topHeight.toDp() } + 8.dp,
                    bottom = with(density) { bottomHeight.toDp() } + 8.dp,
                ),
            ) {
                items(state.items, key = { it.key }, contentType = { it::class }) { item ->
                    val itemModifier = Modifier.animateItem(fadeInSpec = NoxMotion.enter(), placementSpec = NoxMotion.offset, fadeOutSpec = NoxMotion.exit())
                    when (item) {
                        is ChatItem.Bubble -> Box(itemModifier.padding(bottom = if (item.last) 6.dp else 0.dp)) {
                            MessageBubble(item, state.progress[item.message.localId], bubbleWidth, actions)
                        }
                        is ChatItem.Day -> Box(itemModifier) { DayRow(item) }
                        is ChatItem.Notice -> Box(itemModifier) { NoticeRow(item) }
                        is ChatItem.UnreadMarker -> Box(itemModifier) { UnreadRow(item) }
                    }
                }
            }
        }

        EdgeFade(Modifier.align(Alignment.TopCenter).offset { IntOffset(0, topHeight) }.height(20.dp))
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(colors.background.copy(alpha = BAR_ALPHA))
                .onSizeChanged { topHeight = it.height },
        ) {
            ConversationTopBar(state, actions, avatar)
            AnimatedVisibility(state.banner != null, enter = expandVertically(NoxMotion.size) + fadeIn(), exit = shrinkVertically(NoxMotion.size) + fadeOut()) {
                state.banner?.let { Banner(it, state.title, actions) }
            }
        }

        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, colors.background.copy(alpha = 0.9f), colors.background)))
                // Measured with the navigation bar and the keyboard: the last message stays above both.
                .onSizeChanged { bottomHeight = it.height }
                .navigationBarsPadding()
                .imePadding(),
        ) {
            if (state.canWrite) {
                Composer(
                    text = state.text,
                    onText = actions::text,
                    staged = state.staged,
                    onRemoveStaged = actions::removeStaged,
                    onPickMedia = actions::pickMedia,
                    onPickFiles = actions::pickFiles,
                    onSend = {
                        actions.send()
                        scope.launch { listState.animateScrollToItem(0) }
                    },
                )
            } else {
                VerifyToReply(
                    text = if (state.banner == ConversationBanner.IdentityChanged) tr("AndroidIdentityChangedReply") else tr("AndroidVerifyToReply"),
                    actionLabel = if (state.banner == ConversationBanner.IdentityChanged) tr("ChatVerifyAndAccept") else tr("ChatVerify"),
                    onVerify = actions::verify,
                )
            }
        }

        AnimatedVisibility(
            !atBottom,
            enter = scaleIn(NoxMotion.bouncy()) + fadeIn(),
            exit = scaleOut() + fadeOut(),
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = with(density) { bottomHeight.toDp() } + 4.dp),
        ) {
            IconCircleButton(
                NoxIcons.ArrowDown,
                tr("AndroidScrollToBottom"),
                { scope.launch { listState.animateScrollToItem(0) } },
                container = colors.surfaceContainerHighest,
                tint = colors.onSurface,
                modifier = Modifier.shadow(12.dp, CircleShape),
            )
        }
    }
}

@Composable
private fun ConversationTopBar(state: ConversationUiState, actions: ConversationActions, avatar: @Composable (Modifier) -> Unit) {
    val colors = NoxTheme.colors
    var menu by remember { mutableStateOf(false) }
    NoxTopBar(
        onBack = actions::back,
        title = {
            Row(
                Modifier.clip(RoundedCornerShape(16.dp)).clickable(enabled = !state.isSelf, onClick = actions::verify).padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                avatar(Modifier.size(42.dp))
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        if (state.isSelf) tr("ChatYourselfName", state.title) else state.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val (label, tint, icon) = when {
                        state.isSelf -> Triple(tr("ChatYourDevicesOnly"), colors.secondary, NoxIcons.Smartphone)
                        state.banner == ConversationBanner.IdentityChanged -> Triple(tr("ChatIdentityChangedShort"), colors.error, NoxIcons.ShieldAlert)
                        state.verified && state.banner == null -> Triple(tr("ChatVerified"), colors.primary, NoxIcons.ShieldCheck)
                        else -> Triple(tr("ChatNotVerified"), colors.tertiary, NoxIcons.Shield)
                    }
                    StatusLine(label, tint, icon)
                }
            }
        },
        actions = {
            if (!state.isSelf) {
                IconCircleButton(NoxIcons.Fingerprint, tr("ChatVerify"), actions::verify, tint = colors.onSurfaceVariant)
            }
            Box {
                IconCircleButton(NoxIcons.More, tr("ChatMoreActions"), { menu = true }, tint = colors.onSurfaceVariant)
                DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(20.dp), containerColor = colors.surfaceContainerHighest) {
                    if (!state.isSelf) MenuItem(NoxIcons.Fingerprint, tr("ChatVerifyFingerprint")) { menu = false; actions.verify() }
                    MenuItem(NoxIcons.History, tr("ChatClear")) { menu = false; actions.clear() }
                    MenuItem(NoxIcons.Trash, tr("ChatDelete"), colors.error) { menu = false; actions.delete() }
                }
            }
        },
    )
}

@Composable
private fun MenuItem(icon: ImageVector, text: String, tint: Color = NoxTheme.colors.onSurface, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text, style = MaterialTheme.typography.titleSmall, color = tint) },
        leadingIcon = { Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp)) },
        onClick = onClick,
    )
}

@Composable
private fun StatusLine(label: String, tint: Color, icon: ImageVector) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = tint, maxLines = 1)
    }
}

@Composable
private fun Banner(banner: ConversationBanner, name: String, actions: ConversationActions) {
    val modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
    when (banner) {
        ConversationBanner.IdentityChanged -> StatusBanner(
            tr("ChatIdentityChangedBanner", name), Tone.Danger, modifier, icon = NoxIcons.ShieldAlert,
        ) { accent ->
            TextAction(tr("ChatIgnore"), actions::ignoreIdentity, color = NoxTheme.colors.onSurfaceVariant)
            TextAction(tr("ChatVerifyAndAccept"), actions::verify, color = accent)
        }
        ConversationBanner.UnverifiedSender -> StatusBanner(tr("ChatUnverifiedSenderBanner", name), Tone.Warning, modifier, icon = NoxIcons.ShieldAlert) { accent ->
            TextAction(tr("ChatVerify"), actions::verify, color = accent)
        }
        ConversationBanner.Reverify -> StatusBanner(tr("ChatReverifyBanner", name), Tone.Warning, modifier, icon = NoxIcons.Atom) { accent ->
            TextAction(tr("ChatVerify"), actions::verify, color = accent)
        }
        ConversationBanner.NewContact -> StatusBanner(tr("ChatNewContactBanner"), Tone.Info, modifier, icon = NoxIcons.Fingerprint) { accent ->
            TextAction(tr("ChatVerify"), actions::verify, color = accent)
        }
    }
}

