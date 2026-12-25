package com.gabrielechi.nox.ui.conversation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.core.chat.ChatQuote
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.EmptyState
import com.gabrielechi.nox.ui.components.IconCircleButton
import com.gabrielechi.nox.ui.components.NoxTopBar
import com.gabrielechi.nox.ui.components.StatusBanner
import com.gabrielechi.nox.ui.components.TextAction
import com.gabrielechi.nox.ui.components.Tone
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.ControlShape
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import com.gabrielechi.nox.ui.verify.FingerprintCheckCard
import com.gabrielechi.nox.ui.verify.FingerprintCheckState
import java.util.UUID
import kotlinx.coroutines.launch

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
    /** The message being answered, above the composer. */
    val replyTo: ReplyTarget? = null,
    /** The messages are still being read from the archive: nothing is shown yet, not even "No messages". */
    val loading: Boolean = false,
    /** Someone new, not in the archive yet: only the fingerprint check can start this conversation. */
    val preview: Boolean = false,
    /** The fingerprint check, in place of the composer. */
    val check: FingerprintCheckState? = null,
)

interface ConversationActions : BubbleActions {
    fun back()
    fun verify()
    fun checkCode(value: String)
    fun cancelCheck()
    fun ignoreIdentity()
    fun text(value: String)
    fun send()
    fun pickMedia()
    fun pickFiles()
    fun removeStaged(file: StagedFile)
    fun cancelReply()

    /** A quote was tapped, and the original is not on this device. */
    fun quotedMissing()
    fun clear()
    fun delete()
}

/** Widest column of a conversation, the same as on the desktop. */
val CONVERSATION_WIDTH = 980.dp

/** What is at the bottom of a conversation. */
private sealed interface BottomSlot {
    data class Check(val state: FingerprintCheckState) : BottomSlot
    data object Composer : BottomSlot
    data object VerifyToReply : BottomSlot
    data object Nothing : BottomSlot
}

private fun ConversationUiState.bottomSlot(): BottomSlot = when {
    check != null -> BottomSlot.Check(check)
    preview -> BottomSlot.Nothing
    canWrite -> BottomSlot.Composer
    else -> BottomSlot.VerifyToReply
}

/** A conversation: header, banner, messages from the bottom, the composer (or the fingerprint check in its place). */
@Composable
fun ConversationScreen(
    state: ConversationUiState,
    actions: ConversationActions,
    listState: LazyListState = rememberLazyListState(),
    autoFocus: Boolean = true,
    showBack: Boolean = true,
    avatar: @Composable (Modifier) -> Unit = { Avatar(state.username, it, fingerprint = state.fingerprint, verified = state.verified && !state.isSelf) },
) {
    val colors = NoxTheme.colors
    val density = LocalDensity.current
    var topHeight by remember { mutableIntStateOf(0) }
    var bottomHeight by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val atBottom by remember { derivedStateOf { listState.firstVisibleItemIndex <= 1 } }
    val trail = rememberQuoteTrail(listState)

    // The list stays on the message it was showing, so one added at the end would be left under the composer: whoever
    // is at the end follows it, whoever is reading further up is not moved.
    val newest = state.items.firstOrNull()?.key
    val shown = remember { mutableStateOf(newest) }
    SideEffect {
        if (shown.value == newest) return@SideEffect
        shown.value = newest
        if (atBottom) listState.requestScrollToItem(0)
    }

    Box(Modifier.fillMaxSize().background(colors.background)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // A centred column, also on a wide tablet, as on the desktop.
            val side = ((maxWidth - CONVERSATION_WIDTH) / 2).coerceAtLeast(0.dp)
            val bubbleWidth = (minOf(maxWidth, CONVERSATION_WIDTH) * 0.8f).coerceAtMost(560.dp)
            // The fingerprint's card takes its place too.
            if (state.items.isEmpty() && !state.loading && state.check == null) {
                EmptyState(
                    icon = if (state.isSelf) NoxIcons.Smartphone else NoxIcons.ShieldCheck,
                    title = if (state.isSelf) tr("ChatYourDevicesOnly") else state.title,
                    text = if (state.isSelf) tr("ChatEmptySelf") else tr("ChatEmpty", state.title),
                    modifier = Modifier.align(Alignment.Center).padding(top = with(density) { topHeight.toDp() }, bottom = with(density) { bottomHeight.toDp() }),
                )
            }
            // Drawn once the messages are there, already at the last one: no frame of an empty or half-filled list.
            if (!state.loading) LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = side,
                    end = side,
                    top = with(density) { topHeight.toDp() } + 8.dp,
                    bottom = with(density) { bottomHeight.toDp() } + 8.dp,
                ),
            ) {
                items(state.items, key = { it.key }, contentType = { it::class }) { item ->
                    val itemModifier = Modifier.animateItem(fadeInSpec = NoxMotion.enter(), placementSpec = NoxMotion.offset, fadeOutSpec = NoxMotion.exit())
                    when (item) {
                        is ChatItem.Bubble -> Box(itemModifier.padding(bottom = if (item.last) 6.dp else 0.dp)) {
                            val canReply = state.canWrite && state.check == null && ChatQuote.canQuote(item.message)
                            SwipeToReply(canReply, { actions.onReply(item) }) {
                                MessageBubble(
                                    item, state.progress[item.message.localId], bubbleWidth, actions,
                                    onQuote = {
                                        val original = item.quoted
                                        if (original != null) trail.open(state.items, item.key, original.localId.toString()) else actions.quotedMissing()
                                    },
                                    light = { trail.light(item.key) },
                                )
                            }
                        }
                        is ChatItem.Day -> Box(itemModifier) { DayRow(item) }
                        is ChatItem.Notice -> Box(itemModifier) { NoticeRow(item) }
                        is ChatItem.UnreadMarker -> Box(itemModifier) { UnreadRow(item) }
                    }
                }
            }
        }

        Column(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(colors.background)
                .onSizeChanged { topHeight = it.height },
        ) {
            ConversationTopBar(state, actions, showBack, avatar)
            // While the fingerprint is being compared its card says it all.
            AnimatedVisibility(state.banner != null && state.check == null, enter = expandVertically(NoxMotion.size) + fadeIn(), exit = shrinkVertically(NoxMotion.size) + fadeOut()) {
                state.banner?.let { Banner(it, state.title, actions) }
            }
        }

        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                // Never taller than what is left under the header: the check scrolls on a small screen.
                .padding(top = with(density) { topHeight.toDp() })
                .background(colors.background)
                // Measured with the navigation bar and the keyboard: the last message stays above both.
                .onSizeChanged { bottomHeight = it.height }
                .navigationBarsPadding()
                .imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedContent(
                targetState = state.bottomSlot(),
                contentKey = { it::class },
                transitionSpec = {
                    (slideInVertically(NoxMotion.offset) { it / 3 } + fadeIn(NoxMotion.enter())) togetherWith
                        (slideOutVertically(NoxMotion.offset) { it / 3 } + fadeOut(NoxMotion.exit(140))) using SizeTransform(clip = false)
                },
                contentAlignment = Alignment.BottomCenter,
                label = "bottom-slot",
            ) { slot ->
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (slot == BottomSlot.Composer || slot == BottomSlot.VerifyToReply) HorizontalDivider(thickness = 1.dp, color = colors.outlineVariant)
                    when (slot) {
                        is BottomSlot.Check -> FingerprintCheckCard(
                            username = state.title,
                            state = slot.state,
                            onCode = actions::checkCode,
                            onCancel = actions::cancelCheck,
                            modifier = Modifier.verticalScroll(rememberScrollState()),
                            autoFocus = autoFocus,
                        )
                        BottomSlot.Composer -> Composer(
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
                            modifier = Modifier.widthIn(max = CONVERSATION_WIDTH),
                            replyTo = state.replyTo,
                            onCancelReply = actions::cancelReply,
                        )
                        BottomSlot.VerifyToReply -> VerifyToReply(
                            text = if (state.banner == ConversationBanner.IdentityChanged) tr("AndroidIdentityChangedReply") else tr("AndroidVerifyToReply"),
                            actionLabel = if (state.banner == ConversationBanner.IdentityChanged) tr("ChatVerifyAndAccept") else tr("ChatVerify"),
                            onVerify = actions::verify,
                            modifier = Modifier.widthIn(max = CONVERSATION_WIDTH),
                        )
                        BottomSlot.Nothing -> Unit
                    }
                }
            }
        }

        AnimatedVisibility(
            trail.canGoBack,
            enter = scaleIn(NoxMotion.bouncy()) + fadeIn(),
            exit = scaleOut() + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = with(density) { bottomHeight.toDp() } + 12.dp),
        ) {
            BackToReply { trail.back(state.items) }
        }

        AnimatedVisibility(
            !atBottom,
            enter = scaleIn(NoxMotion.bouncy()) + fadeIn(),
            exit = scaleOut() + fadeOut(),
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = with(density) { bottomHeight.toDp() } + 12.dp),
        ) {
            IconCircleButton(
                NoxIcons.ArrowDown,
                tr("AndroidScrollToBottom"),
                { scope.launch { listState.animateScrollToItem(0) } },
                container = colors.surface,
                tint = colors.onSurface,
                modifier = Modifier.border(1.dp, colors.outline, CircleShape),
            )
        }
    }
}

/** After a quote was followed: back to the reply that quoted it. */
@Composable
private fun BackToReply(onClick: () -> Unit) {
    val colors = NoxTheme.colors
    Row(
        Modifier
            .clip(CircleShape)
            .background(colors.surface)
            .border(1.dp, colors.outline, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .height(44.dp)
            .padding(start = 14.dp, end = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(NoxIcons.Reply, contentDescription = null, tint = colors.primary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(tr("ChatBackToReply"), style = MaterialTheme.typography.labelLarge, color = colors.onSurface, maxLines = 1)
    }
}

@Composable
private fun ConversationTopBar(state: ConversationUiState, actions: ConversationActions, showBack: Boolean, avatar: @Composable (Modifier) -> Unit) {
    val colors = NoxTheme.colors
    var menu by remember { mutableStateOf(false) }
    val canVerify = !state.isSelf && state.check == null && !state.preview
    NoxTopBar(
        onBack = if (showBack) actions::back else null,
        title = {
            Row(
                Modifier.clip(ControlShape).clickable(enabled = canVerify, onClick = actions::verify).padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                avatar(Modifier.size(38.dp))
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
            if (canVerify) {
                IconCircleButton(NoxIcons.Fingerprint, tr("ChatVerify"), actions::verify, tint = colors.onSurfaceVariant)
            }
            if (!state.preview) Box {
                IconCircleButton(NoxIcons.More, tr("ChatMoreActions"), { menu = true }, tint = colors.onSurfaceVariant)
                DropdownMenu(menu, { menu = false }, shape = ControlShape, containerColor = colors.surfaceContainerHigh) {
                    if (canVerify) MenuItem(NoxIcons.Fingerprint, tr("ChatVerifyFingerprint")) { menu = false; actions.verify() }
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

