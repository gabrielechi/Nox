package com.gabrielechi.nox.core.i18n

/**
 * Texts of the Android app (Italian, English): short and plain, only what the screen needs.
 *
 * [entries] are the texts that exist only on Android. [desktopOverrides] replace, on Android only, some texts of the
 * desktop catalogs ([DesktopStrings]) that are too long for a phone or that repeat what the screen already says; the
 * Windows and macOS clients keep theirs.
 */
internal object AndroidStrings {
    private val entries: List<Triple<String, String, String>> = listOf(
        // Onboarding and sign-in
        Triple("AndroidServerHint", "es. nox.example.com", "e.g. nox.example.com"),
        Triple("AndroidAccountTitle", "Account", "Account"),
        Triple("AndroidAccountExplanation", "Se non esiste ancora, potrai crearlo.", "If it does not exist yet, you can create it."),
        Triple("AndroidSignInTitle", "Accedi come {0}", "Sign in as {0}"),
        Triple("AndroidCreateAccountTitle", "Crea l'account {0}", "Create the account {0}"),
        Triple("AndroidCreateAccountExplanation", "La password non si può recuperare.", "The password cannot be recovered."),
        Triple("AndroidDerivingKeys", "Apertura del vault…", "Opening the vault…"),
        Triple("AndroidPreparingKeys", "Generazione delle chiavi…", "Generating the keys…"),
        Triple("AndroidUnlockWithBiometrics", "Sblocca con l'impronta o il volto", "Unlock with fingerprint or face"),
        Triple("AndroidRememberPasswordBiometric", "Sblocca con la biometria la prossima volta", "Unlock with biometrics next time"),
        Triple("AndroidSavedPasswordBiometric", "Sblocco con la biometria", "Unlock with biometrics"),
        Triple("AndroidBiometricPromptTitle", "Sblocca NOX", "Unlock NOX"),
        Triple("AndroidBiometricPromptSubtitle", "Accedi come {0}", "Sign in as {0}"),
        Triple("AndroidUseAnotherAccount", "Usa un altro account", "Use another account"),
        // Navigation and chat list
        Triple("AndroidChats", "Chat", "Chats"),
        Triple("AndroidContacts", "Contatti", "Contacts"),
        Triple("AndroidSearchChats", "Cerca nelle chat", "Search chats"),
        Triple("AndroidOnline", "Connesso", "Connected"),
        Triple("AndroidOffline", "Offline, riconnessione…", "Offline, reconnecting…"),
        Triple("AndroidNoResults", "Nessun risultato", "No results"),
        // Conversation
        Triple("AndroidAttachPhoto", "Foto e video", "Photos and videos"),
        Triple("AndroidAttachFile", "Documento", "Document"),
        Triple("AndroidCopied", "Copiato", "Copied"),
        Triple("AndroidCopyText", "Copia testo", "Copy text"),
        Triple("AndroidDeleteMessage", "Elimina da questo dispositivo", "Delete from this device"),
        Triple("AndroidShare", "Condividi", "Share"),
        Triple("AndroidShareTo", "Invia con NOX", "Send with NOX"),
        Triple("AndroidChooseConversation", "Scegli a chi inviare", "Choose who to send to"),
        Triple("AndroidOpenWith", "Apri con…", "Open with…"),
        Triple("AndroidNoAppToOpen", "Nessuna app può aprire questo file.", "No app can open this file."),
        Triple("AndroidNoAppToOpenLink", "Nessuna app può aprire questo link.", "No app can open this link."),
        Triple("AndroidSaved", "Salvato in {0}", "Saved to {0}"),
        Triple("AndroidSendingProgress", "Invio {0}%", "Sending {0}%"),
        Triple("AndroidDownloadingProgress", "Download {0}%", "Downloading {0}%"),
        Triple("AndroidScrollToBottom", "Vai in fondo", "Scroll to bottom"),
        // Fingerprint verification
        Triple("AndroidYourFingerprint", "Il tuo fingerprint", "Your fingerprint"),
        Triple("AndroidShowMyFingerprint", "Mostra il mio fingerprint", "Show my fingerprint"),
        // Settings
        Triple("AndroidAbout", "Informazioni", "About"),
        Triple("AndroidVersion", "Versione {0}", "Version {0}"),
        Triple("AndroidSecurity", "Sicurezza", "Security"),
        Triple("AndroidAppLock", "Blocca l'app con la biometria", "Lock the app with biometrics"),
        Triple("AndroidAppLockExplanation", "Dopo 2 minuti in background.", "After 2 minutes in the background."),
        Triple("AndroidBackgroundExplanation", "Messaggi in tempo reale, con una notifica fissa. Spento: un controllo ogni 15 minuti circa, se Android non chiude NOX.", "Real-time messages, with a persistent notification. Off: a check about every 15 minutes, unless Android closes NOX."),
        Triple("AndroidBackgroundNotificationTitle", "NOX è attivo", "NOX is running"),
        Triple("AndroidBackgroundNotificationText", "Ricezione dei messaggi attiva.", "Receiving messages."),
        Triple("AndroidNotificationChannelMessages", "Messaggi", "Messages"),
        Triple("AndroidNotificationChannelService", "Connessione in background", "Background connection"),
        Triple("AndroidNotificationPermission", "Notifiche non consentite.", "Notifications not allowed."),
        Triple("AndroidAllow", "Consenti", "Allow"),
        Triple("AndroidDownloadFolderAndroid", "Cartella dei download", "Download folder"),
        Triple("AndroidDownloadFolderDefault", "Download/NOX", "Download/NOX"),
        Triple("AndroidSignedInAs", "Accesso come {0}", "Signed in as {0}"),
        Triple("AndroidLanguageItalian", "Italiano", "Italian"),
        Triple("AndroidLanguageEnglish", "English", "English"),
        Triple("AndroidBack", "Indietro", "Back"),
        Triple("AndroidDone", "Fatto", "Done"),
        Triple("AndroidMore", "Altro", "More"),
        Triple("AndroidContactsEmpty", "Compaiono qui dopo la verifica del fingerprint.", "They appear here once you verify their fingerprint."),
        // Sign-in details
        Triple("AndroidSigningInTitle", "Accesso in corso", "Signing in"),
        Triple("AndroidRegisteringTitle", "Creazione dell'account", "Creating the account"),
        Triple("AndroidRuleLength", "12+ caratteri", "12+ characters"),
        Triple("AndroidRuleUpper", "Maiuscola", "Uppercase"),
        Triple("AndroidRuleLower", "Minuscola", "Lowercase"),
        Triple("AndroidRuleDigit", "Numero", "Digit"),
        Triple("AndroidRuleSpecial", "Simbolo", "Symbol"),
        Triple("AndroidVaultFingerprint", "Fingerprint nel vault", "Fingerprint in the vault"),
        Triple("AndroidServerFingerprint", "Fingerprint sul server", "Fingerprint on the server"),
        Triple("AndroidArchiveBlockedText", "L'archivio chat di questo account non si apre con le chiavi attuali, ad esempio perché l'account è stato ricreato. Puoi iniziarne uno nuovo: il vecchio file resta sul dispositivo.", "This account's chat archive cannot be opened with its current keys, for example because the account was created again. You can start a new one: the old file stays on the device."),
        Triple("AndroidBiometricChanged", "La biometria del dispositivo è cambiata: inserisci di nuovo la password.", "The device biometrics changed: enter the password again."),
        Triple("AndroidInsecureServer", "Connessione HTTP non cifrata: solo per prove locali.", "Unencrypted HTTP connection: for local tests only."),
        // Conversation details
        Triple("AndroidVerifyToReply", "Verifica il fingerprint per rispondere.", "Verify the fingerprint to reply."),
        Triple("AndroidIdentityChangedReply", "Chiavi cambiate: verifica il nuovo fingerprint per rispondere.", "Keys changed: verify the new fingerprint to reply."),
        Triple("AndroidTooManyFiles", "Puoi inviare al massimo {0} file alla volta.", "You can send at most {0} files at a time."),
        Triple("AndroidOpen", "Apri", "Open"),
        // Settings and contacts details
        Triple("AndroidExportArchive", "Esporta l'archivio", "Export the archive"),
        Triple("AndroidImportArchive", "Importa un archivio", "Import an archive"),
        Triple("AndroidExportDone", "Archivio esportato.", "Archive exported."),
        Triple("AndroidImportDone", "Importate {0} conversazioni e {1} messaggi.", "Imported {0} conversations and {1} messages."),
        Triple("AndroidLicenses", "Licenze open source", "Open source licenses"),
        Triple("AndroidLockedTitle", "NOX è bloccato", "NOX is locked"),
        Triple("AndroidUnlock", "Sblocca", "Unlock"),
        Triple("AndroidMyFingerprintExplanation", "Chi ti verifica ti chiederà gli ultimi 4 caratteri.", "Whoever verifies you will ask for the last 4 characters."),
        Triple("AndroidTrustedSince", "Fidato dal {0}", "Trusted since {0}"),
        Triple("AndroidNotificationsBlocked", "Le notifiche di NOX sono disattivate nelle impostazioni di Android.", "NOX notifications are turned off in the Android settings."),
        Triple("AndroidOpenSettings", "Apri impostazioni", "Open settings"),
        Triple("AndroidLegacyFingerprint", "Fingerprint precedente a NOX 5.0: verificalo di nuovo.", "Fingerprint older than NOX 5.0: verify it again."),
    )

    /** Desktop keys with a shorter text on Android. Every key must exist in [DesktopStrings] (tested). */
    internal val desktopOverrides: List<Triple<String, String, String>> = listOf(
        // Chat list and conversation
        Triple("ChatNoConversations", "Nessuna conversazione", "No conversations"),
        Triple("ChatEmpty", "Nessun messaggio", "No messages"),
        Triple("ChatEmptySelf", "Scrivi una nota o salva un file.", "Write a note or save a file."),
        Triple("ChatNewContactBanner", "Nuovo contatto: verifica il fingerprint.", "New contact: verify the fingerprint."),
        Triple("ChatUnverifiedSenderBanner", "{0} non è tra i tuoi contatti: verifica il fingerprint per rispondere.", "{0} is not among your contacts: verify the fingerprint to reply."),
        Triple("ChatIdentityChangedBanner", "L'identità di {0} è cambiata: verifica il nuovo fingerprint per vedere i suoi messaggi.", "{0}'s identity changed: verify the new fingerprint to see their messages."),
        Triple("ChatReverifyBanner", "Il fingerprint di {0} è cambiato con NOX 5.0: verificalo di nuovo per rispondere.", "{0}'s fingerprint changed with NOX 5.0: verify it again to reply."),
        Triple("ChatClearConfirm", "Eliminare da questo dispositivo tutti i messaggi con {0}, comprese le foto e i video ricevuti? Non si possono recuperare.", "Delete from this device all the messages with {0}, including the photos and videos received? They cannot be recovered."),
        Triple("ChatDeleteConfirm", "Eliminare da questo dispositivo la chat con {0}, comprese le foto e i video ricevuti? Non si possono recuperare.", "Delete from this device the chat with {0}, including the photos and videos received? They cannot be recovered."),
        Triple("ChatQuoteNotHereExplanation", "Il messaggio citato non è su questo dispositivo: è stato eliminato, oppure è solo su un altro tuo dispositivo.", "The quoted message is not on this device: it was deleted, or it is only on another device of yours."),
        Triple("MediaCannotShow", "NOX non riesce a mostrare questo file. Salvane una copia con la freccia in alto per aprirlo con un'altra app.", "NOX cannot show this file. Save a copy with the arrow at the top to open it with another app."),
        // Fingerprint verification ("il fingerprint" everywhere, as in the Android texts)
        Triple("ThisIsTheFirstTimeYou", "Primo contatto con {0}.", "First contact with {0}."),
        Triple("CompareTheFingerprintWithTheRecipient", "Confronta il fingerprint con il destinatario su un canale separato.", "Compare the fingerprint with the recipient over a separate channel."),
        Triple("VerifyTheNewFingerprintWithThe", "Verifica il nuovo fingerprint con il destinatario su un canale separato.", "Verify the new fingerprint with the recipient over a separate channel."),
        Triple("FullFingerprint", "Fingerprint completo", "Full fingerprint"),
        Triple("EnterTheLast4CharactersProvided", "Inserisci gli ultimi 4 caratteri del suo fingerprint", "Enter the last 4 characters of their fingerprint"),
        Triple("TheCharactersDoNotMatchCheck", "I caratteri non corrispondono.", "The characters do not match."),
        // Settings
        Triple("MediaAutoDownload", "Scarica automaticamente", "Download automatically"),
        Triple("MediaExplanation", "Vale per i contatti verificati; per gli altri, o se è spento, basta un tocco. NOX conserva i file cifrati, con una cartella per ogni chat: si aprono solo qui.", "For verified contacts; for the others, or when it is off, tap the file. NOX keeps the files encrypted, with one folder per chat: they open only here."),
        Triple("MediaFolder", "Cartella di NOX", "NOX folder"),
        Triple("ChatArchiveExplanation", "Le chat sono salvate solo su questo dispositivo. Il file esportato si apre solo con questo account e questa password.", "Chats are stored only on this device. An exported file opens only with this account and this password."),
        // Keys that do not match at sign-in
        Triple("OwnIdentityMismatch", "Le chiavi del tuo account sul server non corrispondono a quelle nel vault di questo dispositivo: potrebbe essere un attacco man-in-the-middle.", "Your account's keys on the server do not match those in this device's vault: this may be a man-in-the-middle attack."),
        Triple("RecoveryExplanation", "Puoi ripristinare sul server le chiavi del vault oppure creare una nuova identità, che i tuoi contatti dovranno verificare di nuovo.", "You can restore the vault's keys on the server or create a new identity, which your contacts will have to verify again."),
        Triple("ConfirmIdentityReplacement", "La vecchia identità viene eliminata dal vault. Messaggi e file ancora in arrivo per le vecchie chiavi potrebbero non essere più leggibili e i contatti dovranno verificare il nuovo fingerprint. Continuare?", "The old identity is deleted from the vault. Messages and files still on their way to the old keys may no longer be readable, and your contacts will have to verify the new fingerprint. Continue?"),
        Triple("CreateANewCryptographicIdentity", "Crea nuova identità", "Create a new identity"),
    )

    fun italian(): Map<String, String> = (entries + desktopOverrides).associate { it.first to it.second }
    fun english(): Map<String, String> = (entries + desktopOverrides).associate { it.first to it.third }
}
