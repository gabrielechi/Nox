package com.gabrielechi.nox.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.data.AppSettings
import com.gabrielechi.nox.ui.components.Avatar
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
import com.gabrielechi.nox.ui.theme.ControlShape
import com.gabrielechi.nox.ui.theme.NoxMotion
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
    /** Photos and videos kept by NOX: space and number. */
    val mediaStats: String? = null,
    val canLock: Boolean = true,
    val hasSavedPassword: Boolean = false,
    val notificationsAllowed: Boolean = true,
    /** A newer version to download. */
    val newVersion: String? = null,
)

interface SettingsActions {
    fun update(change: (AppSettings) -> AppSettings)
    fun copyFingerprint()
    fun allowNotifications()
    fun forgetPassword()
    fun exportArchive()
    fun importArchive()
    fun downloadUpdate()
    fun licenses()
    fun logout()
}

@Composable
fun SettingsScreen(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier, bottomPadding: Dp = 24.dp) {
    val colors = NoxTheme.colors
    val settings = state.settings
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(bottom = bottomPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = PAGE_WIDTH).fillMaxWidth()) {
            LargeHeader(tr("Settings"))
        }
        // The steps of the cards take 11 dp on the right: with 9 more the cards stand 20 dp from both sides.
        Column(Modifier.widthIn(max = PAGE_WIDTH).fillMaxWidth().padding(start = 20.dp, end = 9.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            ProfileCard(state, actions)

            SettingsGroup(tr("Appearance")) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Segmented(
                        options = listOf(
                            Segment(ThemeMode.Dark, tr("ThemeDark"), NoxIcons.Moon),
                            Segment(ThemeMode.Light, tr("ThemeLight"), NoxIcons.Sun),
                        ),
                        selected = settings.theme,
                        onSelect = { mode -> actions.update { it.copy(theme = mode) } },
                    )
                }
                FullDivider()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(tr("Language"), style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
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
                        tr("AndroidNotificationPermission"), Tone.Warning, Modifier.padding(12.dp), icon = NoxIcons.Bell,
                    ) { accent -> TextAction(tr("AndroidAllow"), actions::allowNotifications, color = accent) }
                }
                SettingsSwitchRow(NoxIcons.Bell, tr("ShowNotifications"), settings.notifications, { value -> actions.update { it.copy(notifications = value) } })
                SettingsDivider()
                SettingsSwitchRow(
                    NoxIcons.Eye, tr("ShowMessagePreview"), settings.notificationPreview,
                    { value -> actions.update { it.copy(notificationPreview = value) } },
                    enabled = settings.notifications,
                )
                SettingsDivider()
                SettingsSwitchRow(
                    NoxIcons.Refresh, tr("AndroidNotificationChannelService"), settings.backgroundConnection,
                    { value -> actions.update { it.copy(backgroundConnection = value) } },
                    subtitle = tr("AndroidBackgroundExplanation"),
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
                        subtitle = tr("AndroidSavedPasswordBiometric"),
                        trailing = { TextAction(tr("ForgetPassword"), actions::forgetPassword, color = colors.error) },
                    )
                }
            }

            SettingsGroup(tr("MediaTitle")) {
                SettingsSwitchRow(
                    NoxIcons.Download, tr("MediaAutoDownload"), settings.autoDownloadMedia,
                    { value -> actions.update { it.copy(autoDownloadMedia = value) } },
                    subtitle = tr("MediaExplanation"),
                )
                SettingsDivider()
                SettingsRow(NoxIcons.Image, tr("MediaFolder"), subtitle = state.mediaStats)
            }

            SettingsGroup(tr("ChatArchive")) {
                Text(
                    tr("ChatArchiveExplanation") + (state.archiveStats?.let { "\n" + it } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                )
                FullDivider()
                SettingsRow(NoxIcons.Upload, tr("AndroidExportArchive"), onClick = actions::exportArchive)
                SettingsDivider()
                SettingsRow(NoxIcons.FolderDown, tr("AndroidImportArchive"), onClick = actions::importArchive)
            }

            SettingsGroup(tr("AndroidAbout")) {
                SettingsRow(NoxIcons.Info, "NOX", subtitle = tr("AndroidVersion", state.version))
                if (state.newVersion != null) {
                    SettingsDivider()
                    SettingsRow(NoxIcons.Download, tr("UpdateAvailableTitle"), subtitle = tr("AndroidVersion", state.newVersion), onClick = actions::downloadUpdate)
                }
                SettingsDivider()
                SettingsRow(NoxIcons.FileText, tr("AndroidLicenses"), onClick = actions::licenses)
                SettingsDivider()
                SettingsRow(NoxIcons.LogOut, tr("Logout"), onClick = actions::logout, tint = colors.error, titleColor = colors.error, trailing = null)
            }
        }
    }
}

/** Pages grow with the window up to this width, in the middle, as on the desktop. */
val PAGE_WIDTH = 720.dp

@Composable
private fun FullDivider() = HorizontalDivider(thickness = 1.dp, color = NoxTheme.colors.outlineVariant)

@Composable
private fun ProfileCard(state: SettingsUiState, actions: SettingsActions) {
    val colors = NoxTheme.colors
    NoxCard(Modifier.fillMaxWidth(), padding = 18.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(state.username, size = 52.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(state.username, style = MaterialTheme.typography.titleLarge, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(state.server, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("AndroidYourFingerprint"), style = MaterialTheme.typography.titleSmall, color = colors.onSurface, modifier = Modifier.weight(1f))
            TextAction(tr("Copy"), actions::copyFingerprint, icon = NoxIcons.Copy)
        }
        Spacer(Modifier.height(4.dp))
        FingerprintBlock(state.fingerprint, framed = false)
        Spacer(Modifier.height(14.dp))
        Text(tr("AndroidMyFingerprintExplanation"), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

class Segment<T>(val value: T, val label: String, val icon: ImageVector?)

/** A few choices side by side; the mint plate slides to the chosen one. */
@Composable
fun <T> Segmented(options: List<Segment<T>>, selected: T, onSelect: (T) -> Unit) {
    val colors = NoxTheme.colors
    val index = options.indexOfFirst { it.value == selected }.coerceAtLeast(0)
    val position by animateFloatAsState(index.toFloat(), NoxMotion.bouncy(), label = "segment")
    Row(
        Modifier
            .fillMaxWidth()
            .clip(ControlShape)
            .background(colors.surfaceContainerHigh)
            .border(1.dp, colors.outlineVariant, ControlShape)
            .padding(4.dp)
            .drawBehind {
                val width = size.width / options.size
                drawRoundRect(colors.mint, Offset(width * position, 0f), Size(width, size.height), CornerRadius(8.dp.toPx()))
            },
    ) {
        for (option in options) {
            val active = option.value == selected
            val content by animateColorAsState(if (active) colors.onMint else colors.onSurfaceVariant, label = "segment-fg")
            Row(
                Modifier
                    .weight(1f)
                    .clip(MaterialTheme.shapes.small)
                    .selectable(active, role = Role.RadioButton) { onSelect(option.value) }
                    .heightIn(min = 42.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (option.icon != null) {
                    Icon(option.icon, contentDescription = null, tint = content, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(7.dp))
                }
                Text(option.label, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
            }
        }
    }
}
