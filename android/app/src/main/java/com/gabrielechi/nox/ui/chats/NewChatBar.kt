package com.gabrielechi.nox.ui.chats

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import com.gabrielechi.nox.ui.components.NoxTextField
import com.gabrielechi.nox.ui.components.TextAction
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr

/**
 * "New chat" in the list of chats: a fixed "@", the username and the start button. The state of the check and its
 * problems are shown under the bar, never in a dialog. With [autoFocus] the keyboard opens with the bar.
 */
@Composable
fun NewChatBar(state: NewChatUiState, actions: NewChatActions, modifier: Modifier = Modifier, autoFocus: Boolean = false) {
    val colors = NoxTheme.colors
    val focus = remember { FocusRequester() }
    if (autoFocus) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(modifier) {
        NoxTextField(
            value = state.username,
            onValueChange = actions::usernameChanged,
            label = tr("ChatNew"),
            placeholder = tr("ChatNewPlaceholder"),
            leadingIcon = NoxIcons.AtSign,
            enabled = !state.busy,
            error = state.error,
            supporting = if (state.busy) tr("ChatNewChecking", state.username) else null,
            focusRequester = focus,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Go, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onGo = { actions.start() }),
            trailing = {
                AnimatedContent(state.busy, contentAlignment = Alignment.Center, label = "new-chat-start") { busy ->
                    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        if (busy) {
                            LoadingDots(colors.primary, dot = 5.dp)
                        } else {
                            val ready = state.username.isNotEmpty()
                            IconCircleButton(
                                NoxIcons.ArrowRight, tr("ChatStart"), actions::start,
                                size = 40.dp, iconSize = 20.dp, enabled = ready,
                                tint = colors.onPrimary, container = if (ready) colors.primary else colors.surfaceContainerHigh,
                            )
                        }
                    }
                }
            },
        )
        TextAction(tr("ChatYourDevicesOnly"), actions::startWithSelf, Modifier.padding(top = 4.dp), icon = NoxIcons.Smartphone, color = colors.secondary, enabled = !state.busy)
    }
}
