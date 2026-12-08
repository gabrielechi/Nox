package com.gabrielechi.nox.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.data.AppSettings
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.Chip
import com.gabrielechi.nox.ui.components.FingerprintBlock
import com.gabrielechi.nox.ui.components.LargeHeader
import com.gabrielechi.nox.ui.components.NoxCard
import com.gabrielechi.nox.ui.components.SettingsDivider
import com.gabrielechi.nox.ui.components.SettingsGroup
import com.gabrielechi.nox.ui.components.SettingsRow
import com.gabrielechi.nox.ui.components.SettingsSwitchRow
import com.gabrielechi.nox.ui.components.StatusBanner
import com.gabrielechi.nox.ui.components.TextAction
import com.gabrielechi.nox.ui.components.Tone
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.theme.ThemeMode
import com.gabrielechi.nox.ui.tr

@Immutable
data class SettingsUiState(
    val username: String,
    val server: String,
    val fingerprint: String,
    val settings: AppSettings,
    val version: String,
    val archiveStats: String? = null,
    val canUseDynamicColor: Boolean = true,
    val canLock: Boolean = true,
    val hasSavedPassword: Boolean = false,
    val notificationsAllowed: Boolean = true,
)

interface SettingsActions {
    fun update(change: (AppSettings) -> AppSettings)
    fun copyFingerprint()
    fun allowNotifications()
    fun forgetPassword()
    fun exportArchive()
    fun importArchive()
    fun licenses()
    fun logout()
}

@Composable
fun SettingsScreen(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier, bottomPadding: Int = 120) {
    val colors = NoxTheme.colors
    val settings = state.settings
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(bottom = bottomPadding.dp),
    ) {
        LargeHeader(tr("Settings"))
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            ProfileCard(state, actions)

            SettingsGroup(tr("Appearance")) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Text(tr("AppearanceExplanation"), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    Segmented(
                        options = listOf(
                            Segment(ThemeMode.Dark, tr("ThemeDark"), NoxIcons.Moon),
                            Segment(ThemeMode.Light, tr("ThemeLight"), NoxIcons.Sun),
                            Segment(ThemeMode.System, tr("AndroidThemeSystem"), NoxIcons.SunMoon),
                        ),
                        selected = settings.theme,
                        onSelect = { mode -> actions.update { it.copy(theme = mode) } },
                    )
                }
                if (state.canUseDynamicColor) {
                    SettingsDivider()
                    SettingsSwitchRow(
                        NoxIcons.Palette, tr("AndroidDynamicColor"), settings.dynamicColor,
                        { value -> actions.update { it.copy(dynamicColor = value) } },
                        subtitle = tr("AndroidDynamicColorExplanation"), tint = colors.secondary,
                    )
                }
                SettingsDivider()
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(NoxIcons.Languages, contentDescription = null, tint = colors.tertiary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(tr("Language"), style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                    }
                    Spacer(Modifier.height(10.dp))
                    Segmented(
                        options = listOf(
                            Segment(Texts.ITALIAN, tr("AndroidLanguageItalian"), null),
                            Segment(Texts.ENGLISH, tr("AndroidLanguageEnglish"), null),
                        ),
                        selected = settings.language,
                        onSelect = { language -> actions.update { it.copy(language = language) } },
                    )
                }
            }

            SettingsGroup(tr("Notifications")) {
                if (!state.notificationsAllowed && settings.notifications) {
                    StatusBanner(
                        tr("AndroidNotificationPermission"), Tone.Warning, Modifier.padding(6.dp), icon = NoxIcons.Bell,
                    ) { accent -> TextAction(tr("AndroidAllow"), actions::allowNotifications, color = accent) }
                }
                SettingsSwitchRow(NoxIcons.Bell, tr("ShowNotifications"), settings.notifications, { value -> actions.update { it.copy(notifications = value) } })
                SettingsDivider()
                SettingsSwitchRow(
                    NoxIcons.Eye, tr("ShowMessagePreview"), settings.notificationPreview,
                    { value -> actions.update { it.copy(notificationPreview = value) } },
                    enabled = settings.notifications, tint = colors.secondary,
                )
                SettingsDivider()
                SettingsSwitchRow(
                    NoxIcons.Refresh, tr("AndroidNotificationChannelService"), settings.backgroundConnection,
                    { value -> actions.update { it.copy(backgroundConnection = value) } },
                    subtitle = tr("AndroidBackgroundExplanation"), tint = colors.tertiary,
                )
            }

            SettingsGroup(tr("AndroidSecurity")) {
                SettingsSwitchRow(
                    NoxIcons.ScanFace, tr("AndroidAppLock"), settings.appLock && state.canLock,
                    { value -> actions.update { it.copy(appLock = value) } },
                    subtitle = tr("AndroidAppLockExplanation"), enabled = state.canLock,
                )
                if (state.hasSavedPassword) {
                    SettingsDivider()
                    SettingsRow(
                        NoxIcons.Key, tr("SavedPasswordTitle"),
                        subtitle = tr("AndroidSavedPasswordBiometric"), tint = colors.secondary,
                        trailing = { TextAction(tr("ForgetPassword"), actions::forgetPassword, color = colors.error) },
                    )
                }
            }

            SettingsGroup(tr("ChatArchive")) {
                Text(
                    tr("ChatArchiveExplanation") + (state.archiveStats?.let { "\n" + it } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
                SettingsDivider()
                SettingsRow(NoxIcons.Upload, tr("AndroidExportArchive"), onClick = actions::exportArchive)
                SettingsDivider()
                SettingsRow(NoxIcons.FolderDown, tr("AndroidImportArchive"), onClick = actions::importArchive, tint = colors.secondary)
            }

            SettingsGroup(tr("AndroidAbout")) {
                SettingsRow(NoxIcons.Info, "NOX", subtitle = tr("AndroidVersion", state.version), trailing = { Chip(tr("AndroidPostQuantumBadge"), icon = NoxIcons.Atom) })
                SettingsDivider()
                SettingsRow(NoxIcons.FileText, tr("AndroidLicenses"), onClick = actions::licenses, tint = colors.secondary)
                SettingsDivider()
                SettingsRow(NoxIcons.LogOut, tr("Logout"), onClick = actions::logout, tint = colors.error, titleColor = colors.error, trailing = null)
            }
        }
    }
}

@Composable
private fun ProfileCard(state: SettingsUiState, actions: SettingsActions) {
    val colors = NoxTheme.colors
    NoxCard(Modifier.fillMaxWidth(), elevated = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(state.username, size = 60.dp, verified = true)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(state.username, style = MaterialTheme.typography.titleLarge, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(NoxIcons.Server, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(state.server, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("AndroidYourFingerprint"), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            TextAction(tr("Copy"), actions::copyFingerprint, icon = NoxIcons.Copy)
        }
        FingerprintBlock(state.fingerprint)
        Spacer(Modifier.height(10.dp))
        Text(tr("AndroidMyFingerprintExplanation"), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

class Segment<T>(val value: T, val label: String, val icon: ImageVector?)

/** A pill with two or three choices; the chosen one fills with the accent color. */
@Composable
fun <T> Segmented(options: List<Segment<T>>, selected: T, onSelect: (T) -> Unit) {
    val colors = NoxTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.8f))
            .border(1.dp, colors.outline.copy(alpha = 0.5f), CircleShape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (option in options) {
            val active = option.value == selected
            val background by animateColorAsState(if (active) colors.primary else colors.surfaceContainerHigh.copy(alpha = 0f), label = "segment-bg")
            val content by animateColorAsState(if (active) colors.onPrimary else colors.onSurfaceVariant, label = "segment-fg")
            Row(
                Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(background)
                    .clickable(role = Role.RadioButton) { onSelect(option.value) }
                    .padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (option.icon != null) {
                    Icon(option.icon, contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Text(option.label, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
            }
        }
    }
}

