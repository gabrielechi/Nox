package com.gabrielechi.nox.ui.auth

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.core.account.IdentityChoice
import com.gabrielechi.nox.core.account.PasswordStrength
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.FingerprintBlock
import com.gabrielechi.nox.ui.components.GraphPaper
import com.gabrielechi.nox.ui.components.LocalFormScroll
import com.gabrielechi.nox.ui.components.NoxCard
import com.gabrielechi.nox.ui.components.NoxDialog
import com.gabrielechi.nox.ui.components.NoxSwitch
import com.gabrielechi.nox.ui.components.NoxTextField
import com.gabrielechi.nox.ui.components.Owl
import com.gabrielechi.nox.ui.components.PrimaryButton
import com.gabrielechi.nox.ui.components.SecondaryButton
import com.gabrielechi.nox.ui.components.StatusBanner
import com.gabrielechi.nox.ui.components.TextAction
import com.gabrielechi.nox.ui.components.Tone
import com.gabrielechi.nox.ui.components.keepAboveKeyboard
import com.gabrielechi.nox.ui.components.keyboardVisible
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.ControlShape
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import com.gabrielechi.nox.ui.windowSize

/**
 * The sign-in screen: the owl and a card that changes with the step, side by side on a wide screen. While the vault
 * opens the whole page becomes [UnlockingPage]. Dialogs of a difficult sign-in come on top.
 */
@Composable
fun AuthScreen(state: AuthUiState, actions: AuthActions, onLanguage: () -> Unit, language: String) {
    val beside = windowSize().let { it.width >= SIDE_BY_SIDE && it.width > it.height }
    val working = state.busy == AuthBusy.SigningIn || state.busy == AuthBusy.Registering
    BackHandler(enabled = !working && state.step != AuthStep.Server) { actions.back() }
    GraphPaper(Modifier.fillMaxSize()) {
        SharedTransitionLayout(Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = working,
                transitionSpec = {
                    if (targetState) fadeIn(NoxMotion.enterAfter(NoxMotion.SHORT, 420)) togetherWith (fadeOut(NoxMotion.exit()) + slideOutVertically(NoxMotion.offset) { it / 12 })
                    else (fadeIn(NoxMotion.enterAfter(NoxMotion.SHORT)) + slideInVertically(NoxMotion.offset) { it / 12 }) togetherWith fadeOut(NoxMotion.exit())
                },
                label = "auth-page",
            ) { unlocking ->
                val owl: @Composable (Modifier) -> Modifier = {
                    it.sharedElement(rememberSharedContentState("owl"), animatedVisibilityScope = this@AnimatedContent, boundsTransform = { _, _ -> NoxMotion.bouncy() })
                }
                if (unlocking) {
                    UnlockingPage(tr(if (state.busy == AuthBusy.Registering) "AndroidPreparingKeys" else "AndroidDerivingKeys"), owl(Modifier))
                } else {
                    SignInPage(state, actions, beside, owl)
                }
            }
        }
        AnimatedVisibility(
            !working && !keyboardVisible(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(if (beside) Alignment.TopStart else Alignment.TopEnd).safeDrawingPadding().padding(12.dp),
        ) { LanguageButton(language, onLanguage) }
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

private fun AnimatedContentTransitionScope<AuthStep>.stepTransition(): ContentTransform {
    val direction = if (stepOrder.indexOf(targetState) >= stepOrder.indexOf(initialState)) 1 else -1
    return (slideInHorizontally(NoxMotion.offset) { it / 4 * direction } + fadeIn(NoxMotion.enter())) togetherWith
        (slideOutHorizontally(NoxMotion.offset) { -it / 4 * direction } + fadeOut(NoxMotion.exit())) using
        SizeTransform { _, _ -> NoxMotion.size }
}

/** From this width on, a screen wider than tall shows the owl beside the card instead of above it. */
private val SIDE_BY_SIDE = 700.dp

@Composable
private fun SignInPage(state: AuthUiState, actions: AuthActions, beside: Boolean, owl: @Composable (Modifier) -> Modifier) {
    Box(Modifier.fillMaxSize()) {
        if (beside) {
            Row(Modifier.fillMaxSize()) {
                Column(
                    Modifier.weight(0.9f).fillMaxHeight().safeDrawingPadding(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val typing = keyboardVisible()
                    val width by animateDpAsState(if (typing) 116.dp else 176.dp, NoxMotion.smooth(), label = "owl-width")
                    Owl(width, owl(Modifier))
                    Spacer(Modifier.height(18.dp))
                    Text("NOX", style = MaterialTheme.typography.displayLarge, color = NoxTheme.colors.onSurface)
                }
                FormColumn(Modifier.weight(1.1f)) { StepCard(state, actions) }
            }
        } else {
            FormColumn {
                val typing = keyboardVisible()
                val width by animateDpAsState(if (typing) 58.dp else 112.dp, NoxMotion.smooth(), label = "owl-width")
                Owl(width, owl(Modifier))
                AnimatedVisibility(
                    !typing,
                    enter = fadeIn(NoxMotion.enter()) + expandVertically(NoxMotion.size),
                    exit = fadeOut(NoxMotion.exit(100)) + shrinkVertically(NoxMotion.size),
                ) {
                    Text("NOX", style = MaterialTheme.typography.displayMedium, color = NoxTheme.colors.onSurface, modifier = Modifier.padding(top = 12.dp))
                }
                Spacer(Modifier.height(if (typing) 6.dp else 18.dp))
                StepCard(state, actions)
            }
        }
    }
}

/** Centres the form in the space that the keyboard leaves, and scrolls when it does not fit. */
@Composable
private fun FormColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    CompositionLocalProvider(LocalFormScroll provides scroll) {
        Column(
            modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(scroll)
                .safeDrawingPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )
    }
}

@Composable
private fun StepCard(state: AuthUiState, actions: AuthActions) {
    // The steps of the card stick out on the right: the same room on the left keeps the card in the middle.
    NoxCard(Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(start = 11.dp), padding = 0.dp) {
        AnimatedContent(targetState = state.step, transitionSpec = { stepTransition() }, label = "auth-step") { step ->
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                when (step) {
                    AuthStep.Server -> ServerStep(state, actions)
                    AuthStep.Username -> UsernameStep(state, actions)
                    AuthStep.SignIn -> SignInStep(state, actions)
                    AuthStep.Register -> RegisterStep(state, actions)
                }
            }
        }
    }
}

/**
 * The field of a step reached while typing takes the focus, so the keyboard stays open from one step to the next. Not
 * [wanted] where typing is not the first choice, as with a saved password.
 */
@Composable
private fun rememberStepFocus(wanted: Boolean = true): FocusRequester {
    val focus = remember { FocusRequester() }
    val typing = keyboardVisible()
    LaunchedEffect(Unit) { if (typing && wanted) runCatching { focus.requestFocus() } }
    return focus
}

@Composable
private fun LanguageButton(language: String, onClick: () -> Unit) {
    val colors = NoxTheme.colors
    Row(
        Modifier
            .clip(ControlShape)
            .background(colors.background)
            .border(1.dp, colors.outlineVariant, ControlShape)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(NoxIcons.Languages, contentDescription = tr("Language"), tint = colors.onSurfaceVariant, modifier = Modifier.size(17.dp))
        Spacer(Modifier.size(7.dp))
        Text(language.uppercase(), style = MaterialTheme.typography.labelMedium, color = colors.onSurface)
    }
}

@Composable
private fun StepTitle(title: String, text: String? = null) {
    Text(title, style = MaterialTheme.typography.headlineSmall, color = NoxTheme.colors.onSurface)
    if (text != null) {
        Spacer(Modifier.height(4.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = NoxTheme.colors.onSurfaceVariant)
    }
    Spacer(Modifier.height(18.dp))
}

/** The server in use, with the way to change it. */
@Composable
private fun ServerLine(host: String, onClick: () -> Unit) {
    val colors = NoxTheme.colors
    Row(
        Modifier.clip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(NoxIcons.Server, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(15.dp))
        Spacer(Modifier.size(7.dp))
        Text(host, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Spacer(Modifier.size(8.dp))
        Text(tr("ChangeServer"), style = MaterialTheme.typography.labelMedium, color = colors.primary, maxLines = 1)
    }
}

private fun continueLabel(text: String) = text.removeSuffix("→").trim()

@Composable
private fun ServerStep(state: AuthUiState, actions: AuthActions) = Column {
    StepTitle(tr("Server"))
    PublicServerSwitch(state.usePublicServer, actions::usePublicServerChanged, enabled = state.busy == null)
    Spacer(Modifier.height(12.dp))
    Column(Modifier.keepAboveKeyboard()) {
        NoxTextField(
            value = state.server,
            onValueChange = actions::serverChanged,
            label = tr("ServerAddress"),
            placeholder = tr("AndroidServerHint"),
            leadingIcon = NoxIcons.Globe,
            error = state.error,
            busy = state.busy != null,
            focusRequester = rememberStepFocus(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onGo = { actions.connect() }),
        )
        Spacer(Modifier.height(18.dp))
        PrimaryButton(tr("Connect"), actions::connect, Modifier.fillMaxWidth(), loading = state.busy == AuthBusy.Connecting)
    }
}

@Composable
private fun PublicServerSwitch(checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(ControlShape)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tr("UsePublicServer"), style = MaterialTheme.typography.titleSmall, color = NoxTheme.colors.onSurface, modifier = Modifier.weight(1f))
        NoxSwitch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun UsernameStep(state: AuthUiState, actions: AuthActions) = Column {
    StepTitle(tr("AndroidAccountTitle"), tr("AndroidAccountExplanation"))
    if (state.insecure) {
        StatusBanner(tr("AndroidInsecureServer"), Tone.Warning, icon = NoxIcons.Alert)
        Spacer(Modifier.height(16.dp))
    }
    Column(Modifier.keepAboveKeyboard()) {
        NoxTextField(
            value = state.username,
            onValueChange = actions::usernameChanged,
            label = tr("Username"),
            leadingIcon = NoxIcons.AtSign,
            error = state.error,
            busy = state.busy != null,
            focusRequester = rememberStepFocus(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onNext = { actions.submitUsername() }),
        )
        Spacer(Modifier.height(18.dp))
        PrimaryButton(continueLabel(tr("Continue")), actions::submitUsername, Modifier.fillMaxWidth(), loading = state.busy == AuthBusy.Checking)
    }
    state.serverHost?.let {
        Spacer(Modifier.height(12.dp))
        ServerLine(it, actions::changeServer)
    }
}

@Composable
private fun SignInStep(state: AuthUiState, actions: AuthActions) = Column {
    val colors = NoxTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Avatar(state.username, size = 48.dp)
        Spacer(Modifier.size(14.dp))
        Column(Modifier.weight(1f)) {
            Text(tr("AndroidSignInTitle", state.username), style = MaterialTheme.typography.titleLarge, color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            state.serverHost?.let { ServerLine(it, actions::changeServer) }
        }
    }
    Spacer(Modifier.height(16.dp))
    Column(Modifier.keepAboveKeyboard()) {
        NoxTextField(
            value = state.password,
            onValueChange = actions::passwordChanged,
            label = tr("Password"),
            leadingIcon = NoxIcons.Key,
            isPassword = true,
            error = state.error,
            enabled = state.busy == null,
            focusRequester = rememberStepFocus(wanted = !state.hasSavedPassword),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { actions.signIn() }),
        )
        // A phone held sideways has room only for the field and the button while typing.
        if (state.canRemember && !state.hasSavedPassword && !(keyboardVisible() && windowSize().height < 480.dp)) {
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).toggleable(state.remember, role = Role.Checkbox, onValueChange = actions::rememberChanged).heightIn(min = 44.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = state.remember,
                    onCheckedChange = null,
                    colors = CheckboxDefaults.colors(checkedColor = colors.mint, checkmarkColor = colors.onMint, uncheckedColor = colors.outline),
                    modifier = Modifier.padding(start = 2.dp, end = 10.dp),
                )
                Text(tr("AndroidRememberPasswordBiometric"), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            Spacer(Modifier.height(10.dp))
        } else {
            Spacer(Modifier.height(18.dp))
        }
        PrimaryButton(tr("SignIn"), actions::signIn, Modifier.fillMaxWidth())
    }
    if (state.hasSavedPassword) {
        Spacer(Modifier.height(10.dp))
        SecondaryButton(tr("AndroidUnlockWithBiometrics"), actions::unlockWithBiometrics, Modifier.fillMaxWidth(), icon = NoxIcons.Fingerprint, tint = colors.primary)
    }
    Spacer(Modifier.height(6.dp))
    TextAction(tr("AndroidUseAnotherAccount"), actions::otherAccount, Modifier.align(Alignment.CenterHorizontally), color = colors.onSurfaceVariant)
}

@Composable
private fun RegisterStep(state: AuthUiState, actions: AuthActions) = Column {
    val colors = NoxTheme.colors
    StepTitle(tr("AndroidCreateAccountTitle", state.username), tr("AndroidCreateAccountExplanation"))
    Column(Modifier.keepAboveKeyboard()) {
        NoxTextField(
            value = state.password,
            onValueChange = actions::passwordChanged,
            label = tr("Password"),
            leadingIcon = NoxIcons.Key,
            isPassword = true,
            enabled = state.busy == null,
            focusRequester = rememberStepFocus(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        Spacer(Modifier.height(12.dp))
        StrengthMeter(state.strength)
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val password = state.password
            RuleChip(tr("AndroidRuleLength"), password.length >= 12)
            RuleChip(tr("AndroidRuleUpper"), password.any { it in 'A'..'Z' })
            RuleChip(tr("AndroidRuleLower"), password.any { it in 'a'..'z' })
            RuleChip(tr("AndroidRuleDigit"), password.any { it in '0'..'9' })
            RuleChip(tr("AndroidRuleSpecial"), password.isNotEmpty() && !password.all { it.isLetterOrDigit() })
        }
    }
    Spacer(Modifier.height(16.dp))
    Column(Modifier.keepAboveKeyboard()) {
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
        Spacer(Modifier.height(18.dp))
        PrimaryButton(tr("Register"), actions::register, Modifier.fillMaxWidth(), enabled = state.passwordValid && state.confirm == state.password)
    }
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
                val target = if (level >= index) colors.strength[(level - 1).coerceIn(0, 3)] else colors.surfaceContainerHighest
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
    val background by animateColorAsState(if (satisfied) colors.primaryContainer else colors.surfaceContainerHigh, label = "rule-bg")
    val content by animateColorAsState(if (satisfied) colors.primary else colors.onSurfaceVariant, label = "rule-fg")
    Row(
        Modifier.clip(MaterialTheme.shapes.small).background(background).padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedContent(satisfied, transitionSpec = { scaleIn(NoxMotion.bouncy()) togetherWith scaleOut() }, label = "rule-icon") { ok ->
            Icon(if (ok) NoxIcons.Check else NoxIcons.Plus, contentDescription = null, tint = content, modifier = Modifier.size(13.dp))
        }
        Spacer(Modifier.size(5.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = content)
    }
}
