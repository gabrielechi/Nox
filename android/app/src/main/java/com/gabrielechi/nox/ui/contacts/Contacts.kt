package com.gabrielechi.nox.ui.contacts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.core.vault.TrustedContact
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.Chevron
import com.gabrielechi.nox.ui.components.EmptyState
import com.gabrielechi.nox.ui.components.FingerprintBlock
import com.gabrielechi.nox.ui.components.LargeHeader
import com.gabrielechi.nox.ui.components.NoxCard
import com.gabrielechi.nox.ui.components.NoxSheet
import com.gabrielechi.nox.ui.components.PrimaryButton
import com.gabrielechi.nox.ui.components.SecondaryButton
import com.gabrielechi.nox.ui.components.StatusBanner
import com.gabrielechi.nox.ui.components.TextAction
import com.gabrielechi.nox.ui.components.Tone
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.FingerprintStyle
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A trusted contact as the screens show it (a copy: the vault object is changed only inside the vault lock). */
@Immutable
data class ContactRow(val username: String, val fingerprint: String, val trustedAt: Instant, val postQuantum: Boolean) {
    companion object {
        fun from(contact: TrustedContact) = ContactRow(contact.username, contact.fingerprint, contact.trustedAtUtc, contact.mlDsaIdentityPublicKey != null)
    }
}

/** Trusted contacts as retro cards: one column on a phone, as many as fit on a tablet, there with the whole fingerprint. */
@Composable
fun ContactsScreen(contacts: List<ContactRow>?, onSelect: (ContactRow) -> Unit, modifier: Modifier = Modifier, bottomPadding: Dp = 24.dp) {
    val colors = NoxTheme.colors
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 600.dp
        LazyVerticalGrid(
            columns = if (wide) GridCells.Adaptive(330.dp) else GridCells.Fixed(1),
            modifier = Modifier.widthIn(max = 1100.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 9.dp, bottom = bottomPadding),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(if (wide) 12.dp else 6.dp),
        ) {
            item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
                LargeHeader(
                    title = tr("AndroidContacts"),
                    modifier = Modifier.statusBarsPadding().layout { measurable, constraints ->
                        // The header has its own side padding: it takes back the grid's.
                        val start = 20.dp.roundToPx()
                        val placeable = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + start, maxWidth = constraints.maxWidth + start))
                        layout(constraints.maxWidth, placeable.height) { placeable.place(-start, 0) }
                    },
                    subtitle = if (contacts.isNullOrEmpty()) null else ({
                        Text(
                            if (contacts.size == 1) tr("1TrustedContact") else tr("TrustedContacts", contacts.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }),
                )
            }
            if (contacts != null && contacts.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(NoxIcons.Users, tr("NoTrustedContacts"), tr("AndroidContactsEmpty"), Modifier.fillMaxWidth().padding(top = 96.dp))
                }
            }
            items(contacts.orEmpty(), key = { it.username.lowercase() }) { contact ->
                NoxCard(
                    Modifier.animateItem(fadeInSpec = NoxMotion.enter(), placementSpec = NoxMotion.offset, fadeOutSpec = NoxMotion.exit()).fillMaxWidth(),
                    padding = 14.dp,
                    onClick = { onSelect(contact) },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(contact.username, size = 44.dp, fingerprint = contact.fingerprint, verified = contact.postQuantum, warning = !contact.postQuantum)
                        Spacer(Modifier.width(13.dp))
                        Column(Modifier.weight(1f)) {
                            Text(contact.username, style = MaterialTheme.typography.titleMedium, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                if (wide) trustedSince(contact) else contact.fingerprint.split(' ').take(4).joinToString(" "),
                                style = if (wide) MaterialTheme.typography.bodySmall else FingerprintStyle.copy(fontSize = MaterialTheme.typography.labelMedium.fontSize),
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        Chevron()
                    }
                    if (wide) {
                        Spacer(Modifier.height(14.dp))
                        FingerprintBlock(contact.fingerprint, framed = false)
                    }
                }
            }
        }
    }
}

private fun trustedSince(contact: ContactRow): String =
    Texts.t("AndroidTrustedSince", DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Texts.locale).format(contact.trustedAt.atZone(ZoneId.systemDefault())))

/** A contact: full fingerprint, open the chat, remove from the trusted contacts. */
@Composable
fun ContactSheet(contact: ContactRow, onDismiss: () -> Unit, onOpenChat: () -> Unit, onCopy: () -> Unit, onRemove: () -> Unit) {
    val colors = NoxTheme.colors
    NoxSheet(onDismiss) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Avatar(contact.username, size = 64.dp, fingerprint = contact.fingerprint, verified = contact.postQuantum, warning = !contact.postQuantum)
            Spacer(Modifier.height(12.dp))
            Text(contact.username, style = MaterialTheme.typography.headlineSmall, color = colors.onSurface)
            Spacer(Modifier.height(4.dp))
            Text(
                trustedSince(contact),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.height(18.dp))
            if (!contact.postQuantum) {
                StatusBanner(tr("AndroidLegacyFingerprint"), Tone.Warning, icon = NoxIcons.Atom)
                Spacer(Modifier.height(12.dp))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("FullFingerprint"), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
                TextAction(tr("Copy"), onCopy, icon = NoxIcons.Copy)
            }
            FingerprintBlock(contact.fingerprint)
            Spacer(Modifier.height(20.dp))
            PrimaryButton(tr("ChatWriteMessage"), onOpenChat, Modifier.fillMaxWidth(), icon = NoxIcons.Message)
            Spacer(Modifier.height(10.dp))
            SecondaryButton(tr("RemoveContact"), onRemove, Modifier.fillMaxWidth(), icon = NoxIcons.UserX, tint = colors.error)
        }
    }
}

