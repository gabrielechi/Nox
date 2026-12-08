package com.gabrielechi.nox.ui.contacts

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.core.vault.TrustedContact
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.Chevron
import com.gabrielechi.nox.ui.components.EmptyState
import com.gabrielechi.nox.ui.components.FingerprintBlock
import com.gabrielechi.nox.ui.components.LargeHeader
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

@Composable
fun ContactsScreen(contacts: List<ContactRow>, onSelect: (ContactRow) -> Unit, modifier: Modifier = Modifier, bottomPadding: Int = 120) {
    val colors = NoxTheme.colors
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomPadding.dp)) {
        item(key = "header") {
            Column(Modifier.statusBarsPadding()) {
                LargeHeader(
                    title = tr("AndroidContacts"),
                    subtitle = {
                        Text(
                            when (contacts.size) {
                                0 -> tr("NoTrustedContacts")
                                1 -> tr("1TrustedContact")
                                else -> tr("TrustedContacts", contacts.size)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    },
                )
                Spacer(Modifier.height(8.dp))
            }
        }
        if (contacts.isEmpty()) {
            item(key = "empty") {
                EmptyState(NoxIcons.Users, tr("NoTrustedContacts"), tr("AndroidContactsEmpty"), Modifier.fillMaxWidth().padding(top = 48.dp))
            }
        }
        items(contacts, key = { it.username.lowercase() }) { contact ->
            Row(
                Modifier
                    .animateItem(fadeInSpec = NoxMotion.enter(), placementSpec = NoxMotion.offset, fadeOutSpec = NoxMotion.exit())
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .clickable { onSelect(contact) }
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(contact.username, size = 50.dp, fingerprint = contact.fingerprint, verified = contact.postQuantum, warning = !contact.postQuantum)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(contact.username, style = MaterialTheme.typography.titleMedium, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        contact.fingerprint.split(' ').take(4).joinToString(" "),
                        style = FingerprintStyle.copy(fontSize = MaterialTheme.typography.labelMedium.fontSize),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Chevron()
            }
        }
    }
}

/** A contact: full fingerprint, open the chat, remove from the trusted contacts. */
@Composable
fun ContactSheet(contact: ContactRow, onDismiss: () -> Unit, onOpenChat: () -> Unit, onCopy: () -> Unit, onRemove: () -> Unit) {
    val colors = NoxTheme.colors
    NoxSheet(onDismiss) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Avatar(contact.username, size = 76.dp, fingerprint = contact.fingerprint, verified = contact.postQuantum, warning = !contact.postQuantum)
            Spacer(Modifier.height(12.dp))
            Text(contact.username, style = MaterialTheme.typography.headlineSmall, color = colors.onSurface)
            Spacer(Modifier.height(4.dp))
            Text(
                tr("AndroidTrustedSince", DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Texts.locale).format(contact.trustedAt.atZone(ZoneId.systemDefault()))),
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

