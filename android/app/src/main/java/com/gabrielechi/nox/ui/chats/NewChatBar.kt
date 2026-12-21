package com.gabrielechi.nox.ui.chats

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.components.IconCircleButton
import com.gabrielechi.nox.ui.components.LoadingDots
import com.gabrielechi.nox.ui.components.NoxCard
import com.gabrielechi.nox.ui.components.NoxTextField
import com.gabrielechi.nox.ui.components.TextAction
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr

/**
 * "New chat": a fixed "@", the username and the start button, in a card of its own. The state of the check and its
 * problems are shown under the field, never in a dialog. [onClose] is null where the card always stays: no chats yet,
 * or beside the list on a tablet. [focus] counts the presses of "New chat": each one opens the keyboard.
 */
@Composable
fun NewChatBar(
    state: NewChatUiState,
    actions: NewChatActions,
    modifier: Modifier = Modifier,
    focus: Int = 0,
    onClose: (() -> Unit)? = null,
) {
    val colors = NoxTheme.colors
    val requester = remember { FocusRequester() }
    if (focus > 0) LaunchedEffect(focus) { runCatching { requester.requestFocus() } }
    NoxCard(modifier, padding = 0.dp) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 6.dp)) {
            Row(Modifier.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("ChatNew"), style = MaterialTheme.typography.titleMedium, color = colors.onSurface, modifier = Modifier.weight(1f))
                if (onClose != null) IconCircleButton(NoxIcons.Close, tr("Cancel"), onClose, Modifier.offset(x = 12.dp), iconSize = 20.dp, tint = colors.onSurfaceVariant)
            }
            NoxTextField(
                value = state.username,
                onValueChange = actions::usernameChanged,
                placeholder = tr("ChatNewPlaceholder"),
                leadingIcon = NoxIcons.AtSign,
                enabled = !state.busy,
                error = state.error,
                supporting = if (state.busy) tr("ChatNewChecking", state.username) else null,
                focusRequester = requester,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onGo = { actions.start() }),
                trailing = { StartButton(state, actions) },
            )
            TextAction(tr("ChatYourDevicesOnly"), actions::startWithSelf, Modifier.offset(x = (-12).dp).padding(top = 2.dp), icon = NoxIcons.Smartphone, enabled = !state.busy)
        }
    }
}

@Composable
private fun StartButton(state: NewChatUiState, actions: NewChatActions) {
    val colors = NoxTheme.colors
    AnimatedContent(state.busy, contentAlignment = Alignment.Center, label = "new-chat-start") { busy ->
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            if (busy) {
                LoadingDots(colors.primary, dot = 5.dp)
            } else {
                val ready = state.username.isNotEmpty()
                IconCircleButton(
                    NoxIcons.ArrowRight, tr("ChatStart"), actions::start,
                    size = 40.dp, iconSize = 20.dp, enabled = ready,
                    tint = if (ready) colors.onMint else colors.onSurfaceVariant, container = if (ready) colors.mint else colors.surfaceContainerHigh,
                )
            }
        }
    }
}
