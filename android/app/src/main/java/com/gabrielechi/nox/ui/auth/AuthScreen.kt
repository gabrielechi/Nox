package com.gabrielechi.nox.ui.auth

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.gabrielechi.nox.R
import com.gabrielechi.nox.core.account.IdentityChoice
import com.gabrielechi.nox.core.account.PasswordStrength
import com.gabrielechi.nox.ui.components.AuroraBackground
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.FingerprintBlock
import com.gabrielechi.nox.ui.components.NoxCard
import com.gabrielechi.nox.ui.components.NoxDialog
import com.gabrielechi.nox.ui.components.NoxTextField
import com.gabrielechi.nox.ui.components.PrimaryButton
import com.gabrielechi.nox.ui.components.SecondaryButton
import com.gabrielechi.nox.ui.components.StatusBanner
import com.gabrielechi.nox.ui.components.TextAction
import com.gabrielechi.nox.ui.components.Tone
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr

/** The sign-in screen: the owl, a card that changes with the step, and the dialogs of a difficult sign-in. */
@Composable
fun AuthScreen(state: AuthUiState, actions: AuthActions, onLanguage: () -> Unit, language: String) {
    AuroraBackground(Modifier.fillMaxSize(), strength = 1.15f) {
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                LanguagePill(language, onLanguage)
            }
            Spacer(Modifier.height(12.dp))
            Hero(compact = state.step != AuthStep.Server)
            Spacer(Modifier.height(28.dp))
            NoxCard(Modifier.fillMaxWidth().widthIn(max = 480.dp), elevated = true, padding = 24.dp) {
                AnimatedContent(
                    targetState = if (state.busy == AuthBusy.SigningIn || state.busy == AuthBusy.Registering) null else state.step,
                    transitionSpec = { stepTransition(initialState, targetState) },
                    label = "auth-step",
                ) { step ->
                    when (step) {
                        null -> Unlocking(registering = state.busy == AuthBusy.Registering)
                        AuthStep.Server -> ServerStep(state, actions)
                        AuthStep.Username -> UsernameStep(state, actions)
                        AuthStep.SignIn -> SignInStep(state, actions)
                        AuthStep.Register -> RegisterStep(state, actions)
                    }
                }
            }
            Spacer(Modifier.weight(1f).heightIn(min = 24.dp))
            Row(Modifier.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(NoxIcons.ShieldCheck, contentDescription = null, tint = NoxTheme.colors.onSurfaceFaint, modifier = Modifier.size(14.dp))
                Spacer(Modifier.size(6.dp))
                Text(tr("AndroidEncryptedFooter"), style = MaterialTheme.typography.labelSmall, color = NoxTheme.colors.onSurfaceFaint)
            }
        }
    }

    state.mismatch?.let { mismatch ->
        if (state.confirmReplace) {
            NoxDialog(
                title = tr("NewIdentity"),
                text = tr("ConfirmIdentityReplacement"),
                icon = NoxIcons.ShieldAlert,
                tone = Tone.Danger,
                dismissible = false,
                onDismiss = { actions.confirmReplacement(false) },
                confirm = { TextAction(tr("CreateANewCryptographicIdentity"), { actions.confirmReplacement(true) }, color = NoxTheme.colors.error) },
                dismiss = { TextAction(tr("Cancel"), { actions.confirmReplacement(false) }, color = NoxTheme.colors.onSurfaceVariant) },
            )
        } else {
            NoxDialog(
                title = tr("PossibleMITMAttack"),
                text = tr("OwnIdentityMismatch") + "\n\n" + tr("RecoveryExplanation"),
                icon = NoxIcons.ShieldAlert,
                tone = Tone.Danger,
                dismissible = false,
                onDismiss = { actions.resolveMismatch(IdentityChoice.Cancel) },
                confirm = {},
                body = {
                    Text(tr("AndroidVaultFingerprint"), style = MaterialTheme.typography.labelMedium, color = NoxTheme.colors.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    FingerprintBlock(mismatch.vaultFingerprint)
                    Spacer(Modifier.height(12.dp))
                    Text(tr("AndroidServerFingerprint"), style = MaterialTheme.typography.labelMedium, color = NoxTheme.colors.error)
                    Spacer(Modifier.height(6.dp))
                    FingerprintBlock(mismatch.serverFingerprint)
                    Spacer(Modifier.height(20.dp))
                    PrimaryButton(tr("RestoreFromVault"), { actions.resolveMismatch(IdentityChoice.RestoreFromVault) }, Modifier.fillMaxWidth(), icon = NoxIcons.History)
                    Spacer(Modifier.height(10.dp))
                    SecondaryButton(tr("NewIdentity"), { actions.resolveMismatch(IdentityChoice.CreateNewIdentity) }, Modifier.fillMaxWidth(), icon = NoxIcons.Sparkles)
                    Spacer(Modifier.height(4.dp))
                    TextAction(tr("CancelSignIn"), { actions.resolveMismatch(IdentityChoice.Cancel) }, Modifier.align(Alignment.CenterHorizontally), color = NoxTheme.colors.onSurfaceVariant)
                },
            )
        }
    }

    if (state.archiveBlocked) {
        NoxDialog(
            title = tr("ChatArchiveBlockedTitle"),
            text = tr("AndroidArchiveBlockedText"),
            icon = NoxIcons.Archive,
            tone = Tone.Warning,
            dismissible = false,
            onDismiss = { actions.resolveArchive(false) },
            confirm = { TextAction(tr("ChatArchiveStartOver"), { actions.resolveArchive(true) }) },
            dismiss = { TextAction(tr("Cancel"), { actions.resolveArchive(false) }, color = NoxTheme.colors.onSurfaceVariant) },
        )
    }
}

private val stepOrder = listOf(AuthStep.Server, AuthStep.Username, AuthStep.SignIn, AuthStep.Register)

private fun stepTransition(from: AuthStep?, to: AuthStep?): ContentTransform {
    if (from == null || to == null) {
        return (fadeIn(NoxMotion.enter()) + scaleIn(NoxMotion.smooth(), initialScale = 0.94f)) togetherWith
            (fadeOut(NoxMotion.exit()) + scaleOut(NoxMotion.smooth(), targetScale = 0.96f))
    }
    val forward = stepOrder.indexOf(to) >= stepOrder.indexOf(from)
    val direction = if (forward) 1 else -1
    return (slideInHorizontally(NoxMotion.offset) { it / 3 * direction } + fadeIn(NoxMotion.enter())) togetherWith
        (slideOutHorizontally(NoxMotion.offset) { -it / 3 * direction } + fadeOut(NoxMotion.exit()))
}

@Composable
private fun Hero(compact: Boolean) {
    val colors = NoxTheme.colors
    val size by animateFloatAsState(if (compact) 76f else 104f, NoxMotion.smooth(), label = "owl-size")
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size((size * 1.9f).dp)
                .background(Brush.radialGradient(listOf(colors.primary.copy(alpha = 0.20f), colors.secondary.copy(alpha = 0.08f), Color.Transparent)), CircleShape),
        )
        Image(painterResource(R.drawable.nox_owl), contentDescription = null, modifier = Modifier.size(size.dp))
    }
    Text(
        "NOX",
        style = MaterialTheme.typography.displaySmall.copy(letterSpacing = 0.22.em),
        color = colors.onSurface,
    )
    AnimatedVisibility(!compact, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        Text(
            tr("AndroidTagline"),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp).widthIn(max = 300.dp),
        )
    }
}

@Composable
private fun LanguagePill(language: String, onClick: () -> Unit) {
    val colors = NoxTheme.colors
    Row(
        Modifier
            .clip(CircleShape)
            .background(colors.surfaceContainer.copy(alpha = 0.7f))
            .border(1.dp, colors.outline.copy(alpha = 0.6f), CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(NoxIcons.Languages, contentDescription = tr("Language"), tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
        Spacer(Modifier.size(6.dp))
        Text(language.uppercase(), style = MaterialTheme.typography.labelMedium, color = colors.onSurface)
    }
}

@Composable
private fun StepTitle(title: String, text: String?) {
    Text(title, style = MaterialTheme.typography.headlineSmall, color = NoxTheme.colors.onSurface)
    if (text != null) {
        Spacer(Modifier.height(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = NoxTheme.colors.onSurfaceVariant)
    }
    Spacer(Modifier.height(22.dp))
}

@Composable
private fun ServerChip(host: String, onClick: () -> Unit) {
    val colors = NoxTheme.colors
    Row(
        Modifier
            .clip(CircleShape)
            .background(colors.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(NoxIcons.Server, contentDescription = null, tint = colors.primary, modifier = Modifier.size(14.dp))
        Spacer(Modifier.size(6.dp))
        Text(host, style = MaterialTheme.typography.labelMedium, color = colors.onSurface, maxLines = 1)
        Spacer(Modifier.size(6.dp))
        Text(tr("ChangeServer"), style = MaterialTheme.typography.labelMedium, color = colors.primary, maxLines = 1)
    }
}

private fun continueLabel(text: String) = text.removeSuffix("→").trim()

@Composable
private fun ServerStep(state: AuthUiState, actions: AuthActions) = Column {
    StepTitle(tr("AndroidServerTitle"), tr("AndroidServerExplanation"))
    NoxTextField(
        value = state.server,
        onValueChange = actions::serverChanged,
        label = tr("ServerAddress"),
        placeholder = tr("AndroidServerHint"),
        leadingIcon = NoxIcons.Globe,
        error = state.error,
        enabled = state.busy == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onGo = { actions.connect() }),
    )
    Spacer(Modifier.height(24.dp))
    PrimaryButton(tr("Connect"), actions::connect, Modifier.fillMaxWidth(), loading = state.busy == AuthBusy.Connecting, icon = NoxIcons.ArrowRight)
}

@Composable
private fun UsernameStep(state: AuthUiState, actions: AuthActions) = Column {
    state.serverHost?.let {
        ServerChip(it, actions::changeServer)
        Spacer(Modifier.height(18.dp))
    }
    StepTitle(tr("AndroidAccountTitle"), tr("AndroidAccountExplanation"))
    NoxTextField(
        value = state.username,
        onValueChange = actions::usernameChanged,
        label = tr("Username"),
        leadingIcon = NoxIcons.AtSign,
        error = state.error,
        enabled = state.busy == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onNext = { actions.submitUsername() }),
    )
    if (state.insecure) {
        Spacer(Modifier.height(14.dp))
        StatusBanner(tr("AndroidInsecureServer"), Tone.Warning, icon = NoxIcons.Alert)
    }
    Spacer(Modifier.height(24.dp))
    PrimaryButton(continueLabel(tr("Continue")), actions::submitUsername, Modifier.fillMaxWidth(), loading = state.busy == AuthBusy.Checking, icon = NoxIcons.ArrowRight)
}

@Composable
private fun SignInStep(state: AuthUiState, actions: AuthActions) = Column {
    val colors = NoxTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Avatar(state.username, size = 56.dp)
        Spacer(Modifier.size(14.dp))
        Column(Modifier.weight(1f)) {
            Text(tr("AndroidWelcomeBack", state.username), style = MaterialTheme.typography.titleLarge, color = colors.onSurface, maxLines = 2)
            Spacer(Modifier.height(6.dp))
            state.serverHost?.let { ServerChip(it, actions::changeServer) }
        }
    }
    Spacer(Modifier.height(22.dp))
    NoxTextField(
        value = state.password,
        onValueChange = actions::passwordChanged,
        label = tr("Password"),
        leadingIcon = NoxIcons.Key,
        isPassword = true,
        error = state.error,
        enabled = state.busy == null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { actions.signIn() }),
    )
    if (state.canRemember && !state.hasSavedPassword) {
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { actions.rememberChanged(!state.remember) }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = state.remember,
                onCheckedChange = actions::rememberChanged,
                colors = CheckboxDefaults.colors(checkedColor = colors.primary, checkmarkColor = colors.onPrimary, uncheckedColor = colors.outline),
            )
            Text(tr("AndroidRememberPasswordBiometric"), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
    Spacer(Modifier.height(22.dp))
    PrimaryButton(tr("SignIn"), actions::signIn, Modifier.fillMaxWidth(), icon = NoxIcons.LockOpen)
    if (state.hasSavedPassword) {
        Spacer(Modifier.height(12.dp))
        SecondaryButton(tr("AndroidUnlockWithBiometrics"), actions::unlockWithBiometrics, Modifier.fillMaxWidth(), icon = NoxIcons.Fingerprint, tint = colors.primary)
    }
    Spacer(Modifier.height(6.dp))
    TextAction(tr("AndroidUseAnotherAccount"), actions::otherAccount, Modifier.align(Alignment.CenterHorizontally), color = colors.onSurfaceVariant)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RegisterStep(state: AuthUiState, actions: AuthActions) = Column {
    val colors = NoxTheme.colors
    state.serverHost?.let {
        ServerChip(it, actions::changeServer)
        Spacer(Modifier.height(18.dp))
    }
    StepTitle(tr("AndroidCreateAccountTitle", state.username), tr("AndroidCreateAccountExplanation"))
    NoxTextField(
        value = state.password,
        onValueChange = actions::passwordChanged,
        label = tr("Password"),
        leadingIcon = NoxIcons.Key,
        isPassword = true,
        enabled = state.busy == null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
    )
    Spacer(Modifier.height(14.dp))
    StrengthMeter(state.strength)
    Spacer(Modifier.height(12.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val password = state.password
        RuleChip(tr("AndroidRuleLength"), password.length >= 12)
        RuleChip(tr("AndroidRuleUpper"), password.any { it in 'A'..'Z' })
        RuleChip(tr("AndroidRuleLower"), password.any { it in 'a'..'z' })
        RuleChip(tr("AndroidRuleDigit"), password.any { it in '0'..'9' })
        RuleChip(tr("AndroidRuleSpecial"), password.isNotEmpty() && !password.all { it.isLetterOrDigit() })
    }
    Spacer(Modifier.height(18.dp))
    NoxTextField(
        value = state.confirm,
        onValueChange = actions::confirmChanged,
        label = tr("ConfirmPassword"),
        leadingIcon = NoxIcons.KeySquare,
        isPassword = true,
        enabled = state.busy == null,
        error = when {
            state.error != null -> state.error
            state.confirmMismatch -> tr("PasswordsDoNotMatch")
            else -> null
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { actions.register() }),
    )
    Spacer(Modifier.height(24.dp))
    PrimaryButton(
        tr("Register"),
        actions::register,
        Modifier.fillMaxWidth(),
        enabled = state.passwordValid && state.confirm == state.password,
        icon = NoxIcons.UserPlus,
    )
    Spacer(Modifier.height(6.dp))
    TextAction(tr("AndroidUseAnotherAccount"), actions::back, Modifier.align(Alignment.CenterHorizontally), color = colors.onSurfaceVariant)
}

/** Four segments filling with the zxcvbn level, in the desktop colors. */
@Composable
fun StrengthMeter(level: Int) {
    val colors = NoxTheme.colors
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (index in 1..4) {
                val target = if (level >= index) colors.strength[(level - 1).coerceIn(0, 3)] else colors.surfaceContainerHigh
                val color by animateColorAsState(target, NoxMotion.gentle(), label = "strength-$index")
                Box(Modifier.weight(1f).height(6.dp).clip(CircleShape).background(color))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            if (level == 0) tr("PasswordStrength") else tr("StrengthResult", tr(PasswordStrength.labelKey(level))),
            style = MaterialTheme.typography.labelMedium,
            color = if (level == 0) colors.onSurfaceFaint else colors.strength[(level - 1).coerceIn(0, 3)],
        )
    }
}

@Composable
private fun RuleChip(text: String, satisfied: Boolean) {
    val colors = NoxTheme.colors
    val background by animateColorAsState(if (satisfied) colors.primary.copy(alpha = 0.16f) else colors.surfaceContainerHigh, label = "rule-bg")
    val content by animateColorAsState(if (satisfied) colors.primary else colors.onSurfaceVariant, label = "rule-fg")
    Row(
        Modifier.clip(CircleShape).background(background).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedContent(satisfied, transitionSpec = { scaleIn(NoxMotion.bouncy()) togetherWith scaleOut() }, label = "rule-icon") { ok ->
            Icon(if (ok) NoxIcons.Check else NoxIcons.Plus, contentDescription = null, tint = content, modifier = Modifier.size(13.dp))
        }
        Spacer(Modifier.size(5.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = content)
    }
}

/** Shown while Argon2id unlocks the vault: a shield with rings that breathe. */
@Composable
private fun Unlocking(registering: Boolean) {
    val colors = NoxTheme.colors
    val transition = rememberInfiniteTransition(label = "unlock")
    val pulse by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart), label = "pulse")
    val breathe by transition.animateFloat(0.92f, 1.04f, infiniteRepeatable(tween(900, easing = NoxMotion.Emphasized), RepeatMode.Reverse), label = "breathe")
    Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(132.dp).drawBehind {
                for (ring in 0..2) {
                    val progress = (pulse + ring / 3f) % 1f
                    drawCircle(
                        color = colors.primary.copy(alpha = (1f - progress) * 0.45f),
                        radius = size.minDimension / 2f * (0.42f + 0.58f * progress),
                        center = Offset(size.width / 2, size.height / 2),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .graphicsLayer { scaleX = breathe; scaleY = breathe }
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(colors.outgoingStart, colors.outgoingEnd))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(NoxIcons.ShieldCheck, contentDescription = null, tint = colors.onOutgoing, modifier = Modifier.size(30.dp))
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            tr(if (registering) "AndroidRegisteringTitle" else "AndroidSigningInTitle"),
            style = MaterialTheme.typography.titleLarge,
            color = colors.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            tr(if (registering) "AndroidPreparingKeys" else "AndroidDerivingKeys"),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
