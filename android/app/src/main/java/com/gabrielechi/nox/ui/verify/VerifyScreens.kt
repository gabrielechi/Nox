package com.gabrielechi.nox.ui.verify

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.Chip
import com.gabrielechi.nox.ui.components.CodeInput
import com.gabrielechi.nox.ui.components.FingerprintBlock
import com.gabrielechi.nox.ui.components.LoadingDots
import com.gabrielechi.nox.ui.components.NoxSheet
import com.gabrielechi.nox.ui.components.NoxTextField
import com.gabrielechi.nox.ui.components.PrimaryButton
import com.gabrielechi.nox.ui.components.TextAction
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr

/** The comparison itself: who, why, the masked fingerprint and the four boxes. */
@Composable
fun VerifyContent(
    target: VerifyTarget,
    code: String,
    onCode: (String) -> Unit,
    error: String?,
    codeError: Boolean,
    success: Boolean,
    onIgnore: (() -> Unit)?,
    autoFocus: Boolean = true,
) {
    val colors = NoxTheme.colors
    val focus = remember { FocusRequester() }
    if (autoFocus) LaunchedEffect(target) { runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Avatar(target.username, size = 72.dp, verified = success)
        Spacer(Modifier.height(12.dp))
        Text(target.username, style = MaterialTheme.typography.headlineSmall, color = colors.onSurface)
        Spacer(Modifier.height(8.dp))
        val changed = target.kind == VerifyKind.KeysChanged || target.kind == VerifyKind.PendingIdentity
        Chip(
            if (changed) tr("NewFingerprintDetected") else tr("AndroidVerifyTitle"),
            icon = if (changed) NoxIcons.ShieldAlert else NoxIcons.Fingerprint,
            color = if (changed) colors.tertiary else colors.primary,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            when (target.kind) {
                VerifyKind.FirstUse -> tr("ThisIsTheFirstTimeYou", target.username) + " " + tr("CompareTheFingerprintWithTheRecipient")
                VerifyKind.KeysChanged, VerifyKind.PendingIdentity -> tr("VerifyTheNewFingerprintWithThe")
                VerifyKind.FirstContact -> tr("ChatUnverifiedSenderBanner", target.username)
                VerifyKind.Trusted -> tr("ChatVerifyFingerprintMessage", target.username)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        FingerprintBlock(target.fingerprint, masked = !success)
        Spacer(Modifier.height(20.dp))
        Text(tr("EnterTheLast4CharactersProvided"), style = MaterialTheme.typography.labelLarge, color = colors.onSurface, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        CodeInput(code, onCode, error = codeError, success = success, focusRequester = focus)
        AnimatedVisibility(error != null) {
            Text(error.orEmpty(), style = MaterialTheme.typography.bodySmall, color = colors.error, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.Top) {
            Icon(NoxIcons.Info, contentDescription = null, tint = colors.onSurfaceFaint, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(tr("AndroidFingerprintHowTo"), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceFaint)
        }
        if (onIgnore != null) {
            Spacer(Modifier.height(8.dp))
            TextAction(tr("ChatIgnore"), onIgnore, color = colors.error, icon = NoxIcons.Trash)
        }
    }
}

/** "New chat": the username, then (for someone not yet trusted) the fingerprint check. */
@Composable
fun NewChatSheet(flow: VerifyFlow, onDismiss: () -> Unit, onOpen: (String) -> Unit, selfName: String) {
    NoxSheet(onDismiss = onDismiss) {
        NewChatContent(
            flow = flow,
            onOpen = onOpen,
            selfName = selfName,
        )
    }
}

@Composable
fun NewChatContent(flow: VerifyFlow, onOpen: (String) -> Unit, selfName: String) {
    val colors = NoxTheme.colors
    AnimatedContent(
        targetState = flow.target,
        transitionSpec = {
            val forward = targetState != null
            (slideInHorizontally(NoxMotion.offset) { if (forward) it / 2 else -it / 2 } + fadeIn(NoxMotion.enter())) togetherWith
                (slideOutHorizontally(NoxMotion.offset) { if (forward) -it / 2 else it / 2 } + fadeOut(NoxMotion.exit()))
        },
        label = "new-chat",
    ) { target ->
        if (target == null) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            Column(Modifier.fillMaxWidth()) {
                Text(tr("ChatNew"), style = MaterialTheme.typography.headlineSmall, color = colors.onSurface)
                Spacer(Modifier.height(6.dp))
                Text(tr("ChatNewExplanation"), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(20.dp))
                NoxTextField(
                    value = flow.username,
                    onValueChange = { flow.username = it.trim() },
                    label = tr("Username"),
                    leadingIcon = NoxIcons.AtSign,
                    error = flow.error,
                    focusRequester = focus,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onGo = { flow.check(onOpen) }),
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextAction(tr("ChatYourDevicesOnly"), { flow.username = selfName; flow.check(onOpen) }, icon = NoxIcons.Smartphone, color = colors.secondary)
                }
                Spacer(Modifier.height(16.dp))
                PrimaryButton(tr("ChatStart"), { flow.check(onOpen) }, Modifier.fillMaxWidth(), enabled = flow.username.isNotBlank(), loading = flow.busy, icon = NoxIcons.ShieldCheck)
            }
        } else {
            VerifyContent(
                target = target,
                code = flow.code,
                onCode = { flow.codeChanged(it, onOpen) },
                error = flow.error,
                codeError = flow.codeError,
                success = flow.success,
                onIgnore = null,
            )
        }
    }
}

/** "Verify" in a conversation. */
@Composable
fun VerifySheet(flow: VerifyFlow, onDismiss: () -> Unit) {
    NoxSheet(onDismiss = onDismiss) {
        val target = flow.target
        if (target == null) {
            Column(Modifier.fillMaxWidth().height(260.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                if (flow.error != null) {
                    Text(flow.error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = NoxTheme.colors.error, textAlign = TextAlign.Center)
                } else {
                    LoadingDots(NoxTheme.colors.primary)
                }
            }
        } else {
            VerifyContent(
                target = target,
                code = flow.code,
                onCode = { flow.codeChanged(it) { onDismiss() } },
                error = flow.error,
                codeError = flow.codeError,
                success = flow.success,
                onIgnore = if (target.kind == VerifyKind.PendingIdentity) ({ flow.ignore(onDismiss) }) else null,
            )
        }
    }
}
