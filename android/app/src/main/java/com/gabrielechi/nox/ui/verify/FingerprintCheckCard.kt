package com.gabrielechi.nox.ui.verify

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.components.CodeInput
import com.gabrielechi.nox.ui.components.FingerprintBlock
import com.gabrielechi.nox.ui.components.IconCircleButton
import com.gabrielechi.nox.ui.components.LoadingDots
import com.gabrielechi.nox.ui.components.NoxCard
import com.gabrielechi.nox.ui.components.keepAboveKeyboard
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr

/** The fingerprint check in place of the composer; red when the keys of a contact changed. */
@Composable
fun FingerprintCheckCard(
    username: String,
    state: FingerprintCheckState,
    onCode: (String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = true,
) {
    val colors = NoxTheme.colors
    val target = state.target
    val changed = target?.keysChanged == true
    val accent = if (changed) colors.error else colors.primary
    NoxCard(
        modifier.widthIn(max = CHECK_WIDTH).fillMaxWidth().padding(start = 12.dp, end = 4.dp, bottom = 12.dp),
        padding = 0.dp,
        frame = if (changed) colors.error else colors.ink,
        steps = if (changed) colors.errorContainer else colors.mint,
    ) {
        Column(
            Modifier.fillMaxWidth().animateContentSize(NoxMotion.size).padding(start = 16.dp, end = 16.dp, bottom = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { CheckContent(username, state, accent, changed, onCode, onCancel, autoFocus) }
    }
}

/** Widest the card gets, on a tablet: the fingerprint and the boxes stay close together. */
private val CHECK_WIDTH = 520.dp

@Composable
private fun ColumnScope.CheckContent(
    username: String,
    state: FingerprintCheckState,
    accent: Color,
    changed: Boolean,
    onCode: (String) -> Unit,
    onCancel: () -> Unit,
    autoFocus: Boolean,
) {
    val colors = NoxTheme.colors
    val target = state.target
    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (changed) NoxIcons.ShieldAlert else NoxIcons.Fingerprint, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            tr(if (changed) "ChatIdentityChanged" else "ChatVerifyIdentityOf", username),
            style = MaterialTheme.typography.titleMedium,
            color = accent,
            modifier = Modifier.weight(1f),
        )
        IconCircleButton(NoxIcons.Close, tr("Cancel"), onCancel, Modifier.offset(x = 12.dp), iconSize = 20.dp, tint = colors.onSurfaceVariant)
    }
    if (target == null) {
        Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
            if (state.error == null) {
                LoadingDots(colors.primary)
            } else {
                Text(state.error, style = MaterialTheme.typography.bodyMedium, color = colors.error, textAlign = TextAlign.Center)
            }
        }
        return
    }

    val focus = remember { FocusRequester() }
    if (autoFocus) LaunchedEffect(target) { runCatching { focus.requestFocus() } }
    Text(
        when (target.kind) {
            VerifyKind.FirstUse -> tr("ThisIsTheFirstTimeYou", target.username) + " " + tr("CompareTheFingerprintWithTheRecipient")
            VerifyKind.KeysChanged, VerifyKind.PendingIdentity -> tr("VerifyTheNewFingerprintWithThe")
            VerifyKind.FirstContact, VerifyKind.Trusted -> tr("ChatVerifyFingerprintMessage", target.username)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(12.dp))
    FingerprintBlock(target.fingerprint, masked = !state.success)
    Spacer(Modifier.height(14.dp))
    Column(Modifier.keepAboveKeyboard(margin = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(tr("EnterTheLast4CharactersProvided"), style = MaterialTheme.typography.labelLarge, color = colors.onSurface, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        CodeInput(state.code, onCode, error = state.codeError, success = state.success, focusRequester = focus)
        AnimatedVisibility(state.error != null) {
            Text(
                state.error.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = colors.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            )
        }
    }
}
