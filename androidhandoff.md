# NOX per Android: diario di lavoro

Registro del lavoro sull'app Android di NOX (branch `android`). Ogni passo aggiunge una voce in
fondo: cosa è stato fatto, come è stato verificato, cosa resta.

## Obiettivo

Un client Android con le stesse funzioni dei client Windows/macOS di NOX 5.x, compatibile al byte con il protocollo
(stesso server, stessi vault, stessi messaggi), con un'interfaccia moderna in Jetpack Compose + Material 3 e
animazioni fluide. Il vecchio branch `android` di zk-e2ee (app .NET MAUI, protocollo 3.x, solo trasferimenti) è usato
solo come riferimento: tutto è riscritto.

## Decisioni

| Tema | Scelta | Perché |
| --- | --- | --- |
| Linguaggio/UI | Kotlin, Jetpack Compose, Material 3 | Toolkit nativo moderno, animazioni e temi dinamici |
| Struttura | `android/` con due moduli: `:core` (JVM puro: protocollo) e `:app` (Android, Compose). Le schermate sono composable senza stato (`UiState` + `Actions`) | Il protocollo si testa sulla JVM senza emulatore; le schermate si fotografano con Roborazzi/Robolectric senza dispositivo. Il piano iniziale con Compose Multiplatform e un modulo desktop è caduto quando Google Maven è diventato raggiungibile |
| Toolchain | AGP 9.5.3 (Kotlin integrato), Gradle 9.6.1, Kotlin 2.5.0, Compose BOM 2026.12.00 (Material 3 1.5), `compileSdk` 37.2, `targetSdk` 36, `minSdk` 29 | Compose di dicembre 2026 richiede di compilare con Android 17 QPR2 (API 37.2) |
| Design | Tema "Notte" (scuro, menta `#4ADE9A`, predefinito) e "Carta" (chiaro, come il tema chiaro desktop), scelti nell'app e indipendenti dal sistema, senza colori Material You (tolti nella 5.2.1), Inter + JetBrains Mono, icone Lucide, gufo vettoriale; dal passo 10 carta millimetrata e card "retro" come i client 5.6 | Stessa identità dei client desktop, aspetto Android moderno |
| Rete in chiaro | HTTP consentito (`network_security_config.xml`), con avviso nella schermata di accesso; certificati utente accettati | Il server di default ascolta in HTTP sulla rete locale, come accettano i client desktop |
| Crittografia | BouncyCastle 1.87 (X25519, Ed25519, Argon2id, HKDF, ML-KEM-768, ML-DSA-65), AES-GCM della piattaforma (JCA) | Stesse primitive del CryptoEngine .NET; AES-GCM hardware su Android |
| Rete | OkHttp 5 + kotlinx.serialization; client SignalR minimale su WebSocket | Nessuna dipendenza da librerie Microsoft per Java |
| Build lunghe | GitHub Actions sul branch (scelta di Gabriele), workflow `.github/workflows/android.yml` | Emulatore e build complete; in locale si può fare tutto tranne l'emulatore |
| Release | **Nessun tag e nessuna release** per Android: i tag `v.*` sono riservati a Windows e macOS. Un push su `main` che cambia l'app la pubblica su GitHub Pages di questo repository, a cui punta il bottone di noxft.it | Richiesta di Gabriele |

## Compatibilità di protocollo (verificata)

- AES-256-GCM: `nonce(12) ‖ tag(16) ‖ ciphertext`, come `AesGcmSymmetricService`.
- Argon2id del vault: forza "Interactive" di Sodium.Core = **4 passaggi, 32 MiB**, 1 corsia, chiave 32 byte, sale 16
  byte (confermato dal vettore di test).
- Ed25519 nel formato libsodium (privata 64 byte = seme ‖ pubblica): firme identiche byte per byte.
- ML-KEM-768: privata salvata come seme di 64 byte `d ‖ z`. ML-DSA-65 deterministico con contesto `NOX-MLDSA-V1`,
  seme = HKDF(seme Ed25519, "NOX-MLDSA-IDENTITY-SEED-V1").
- PQXDH v2/v3, X3DH v1 (solo ricezione), impronte V1/V2, chiavi dei file, contenitore ZKTF, metadati dei file.

Vettori di test in `android/core/src/test/resources/vectors/`:
- `zk-e2ee-v3.json`: valori prodotti dal CryptoEngine .NET (libsodium, BouncyCastle C#, AES-GCM/HKDF di .NET).
- `fips-reference.json`: ML-KEM/ML-DSA calcolati con implementazioni Python indipendenti di FIPS 203/204
  (kyber-py, dilithium-py), compresa la derivazione del seme ML-DSA dall'identità Ed25519.

## Come si compila

```bash
cd android
./gradlew :core:test                    # protocollo e crittografia (solo JVM)
./gradlew :app:recordRoborazziDebug     # screenshot di tutte le schermate in app/screenshots (tema scuro e chiaro)
./gradlew :app:assembleDebug            # APK di debug (com.gabrielechi.nox.debug, convive con la release)
./gradlew :app:assembleRelease          # APK ottimizzato (R8); senza NOX_KEYSTORE è firmato con la chiave di debug

# Interop con il server vero e con il client desktop (serve .NET 10):
interop/start-server.sh 5080 /tmp/nox-interop
dotnet build interop/DesktopPeer -c Release -o /tmp/desktop-peer
./gradlew :core:test -Dnox.server=http://127.0.0.1:5080 "-Dnox.desktopPeer=dotnet /tmp/desktop-peer/DesktopPeer.dll"

# Sull'emulatore (il server del PC è 10.0.2.2 visto dall'emulatore):
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.noxServer=http://10.0.2.2:5080
```

Firma di una release compilata in locale: variabili d'ambiente `NOX_KEYSTORE`, `NOX_KEYSTORE_PASSWORD`,
`NOX_KEY_ALIAS`, `NOX_KEY_PASSWORD` (mai nel repository). Le versioni pubblicate le firma il workflow (vedi
"Pubblicare una nuova versione").

Il workflow **Android** (`.github/workflows/android.yml`) parte a ogni push che tocca `android/` o il codice .NET
condiviso: test di `:core`, interop col server vero e col client desktop, screenshot, e sull'emulatore Android 16 il
test della build di debug e poi quello dell'APK di release da pubblicare. Artefatti: `nox-android-apk` (release,
provato sull'emulatore), `nox-android-debug-apk`, `nox-android-screenshots`. Su `main` il job `publish` firma quell'APK
e lo mette online. Non crea tag né release.

## Diario

### 2026-12-08: passo 1, scheletro e nucleo crittografico

- Letti Nox (CryptoEngine, Client.Core, Shared DTO, server, client macOS per i flussi e lo stile) e il branch
  `android` di zk-e2ee (dal PC di Gabriele: il repo non è accessibile da GitHub in questa sessione).
- Creato il progetto Gradle (`android/`, Gradle 8.14.3, Kotlin 2.5.0, catalogo versioni in
  `gradle/libs.versions.toml`).
- `:core` → `crypto/`: `Bytes`, `Primitives` (X25519, Ed25519, HKDF, AES-GCM, Argon2id, padding ISO 7816-4),
  `PostQuantum` (ML-KEM-768, ML-DSA-65), `Fingerprints`, `KeyAgreement` (PQXDH v2/v3, X3DH v1, header JSON),
  `FileCrypto` (chiavi dei file, ZKTF, metadati). `json/NoxJson`: Base64, Guid, date .NET.
- Test: 21/21 verdi (`CryptoVectorsTest`, `PqxdhTest`), compreso il vault cifrato dal client desktop.
- Non disponibile qui: `zktf-vector.bin` (1,5 MiB, solo sul PC); ZKTF è coperto da round-trip e controllo di
  manomissione, e lo sarà dall'interop con il CryptoEngine .NET su GitHub Actions.

### 2026-12-08: passo 2, protocollo client completo

- `i18n/`: tutte le stringhe dei client desktop (350 chiavi, italiano e inglese) generate da
  `src/Client.Core/Localization/Strings*.resx` con `android/tools/generate_strings.py`, più le stringhe solo Android.
  Segnaposto `.NET` (`{0}`, `{{ }}`) gestiti da `Texts`.
- `api/`: DTO e `ApiClient` (stesse rotte, stessi testi d'errore del client desktop, upload/download in streaming).
- `vault/`: `UserKeyPayload` (conserva i campi sconosciuti), `VaultSession` con lock rientrante `edit {}` (tutto ciò
  che tocca il vault passa da lì) e merge automatico sui conflitti 409, `PreKeyManager` (SPK 48 h, OPK/KEM a 50,
  firme Ed25519 + ML-DSA-65), `IdentityKeys`.
- `chat/`: `ChatStore` (archivio `.noxchat` identico al desktop: export/import tra Windows, macOS e Android),
  `ChatService` (invio/ricezione PQXDH v3, verifica delle identità, messaggi trattenuti, allegati, trasferimenti
  della casella), `ChatTransfers` (ZKTF su file temporanei, verifica di lunghezza prima di pubblicare il file,
  segnalazione di manomissione), `RealtimeClient` (client SignalR JSON su WebSocket scritto a mano: negotiate,
  handshake, ping ogni 15 s, riconnessione 0/2/5/10/30 s), `ChatSession` (polling di riserva, rinnovo del token,
  controllo chiavi ogni 30 min), `ChatFormat`.
- `account/`: `AccountService` (accesso, registrazione, identità diversa dal vault → scelta dell'utente,
  ripristino/nuova identità), regole password e robustezza (zxcvbn, come il desktop).
- Differenze volute rispetto al desktop: i messaggi rimasti "in invio" dopo una chiusura dell'app diventano "non
  inviato" (si possono riprovare); gli errori "verifica prima il destinatario" e "chiavi del tuo account cambiate"
  restano visibili sotto il messaggio invece del generico "Messaggio non inviato".
- Test: **38/38 verdi**. Nuovi: `ChatEndToEndTest` (10 scenari con due client veri contro un server NOX finto in
  memoria: registrazione e chiavi, password errata, primo messaggio da sconosciuto e verifica, allegati da 2 MB in due
  file, allegato manomesso, consegna ripetuta dopo un crash, chiavi cambiate con messaggi trattenuti, identità del
  server diversa dal vault, archivio dopo riavvio, vault salvato da due dispositivi), `RealtimeClientTest` (hub
  SignalR simulato), `ChatFormatsTest` (JSON del messaggio compatibile col desktop, emoji non escapate, formati).

### 2026-12-08: passo 3, l'app

- Toolchain aggiornata (vedi Decisioni). Google Maven ora è raggiungibile dal cloud: SDK in `/opt/android-sdk`,
  APK compilato qui. Maven Central a volte risponde 429 dietro il proxy: `./gradlew --stop`, attendere un minuto,
  riprovare con `--max-workers=1`.
- `ui/theme`: palette Notte/Carta, tipografia Manrope (font variabile) e JetBrains Mono per le impronte, forme delle
  bolle, curve e molle delle animazioni (`NoxMotion`). `ui/icons`: 72 icone Lucide generate da
  `android/tools/generate_icons.py`. `ui/components`: sfondo "aurora" animato, pulsanti con pressione a molla, campi,
  avatar con colore dall'impronta, card, banner, blocco impronta e inserimento delle ultime 4 cifre con vibrazione,
  barra di navigazione a pillola flottante, dialoghi e fogli.
- Schermate: accesso a passi (server → utente → accesso o registrazione) con misuratore di robustezza e regole,
  sblocco con impronta digitale (password salvata nel Keystore, legata alla biometria), identità del vault diversa
  dal server, archivio illeggibile; elenco chat con ricerca e badge; conversazione (bolle raggruppate, orario
  dentro la bolla, allegati con anteprima e progresso, messaggi non inviati con "Riprova", banner di verifica e
  identità cambiata, compositore con foto/documenti); verifica delle impronte; contatti; impostazioni (tema, lingua,
  colori del dispositivo, notifiche, connessione in background, blocco app, password salvata, esporta/importa
  archivio `.noxchat`, licenze, esci); schermata di blocco.
- Navigazione propria con `AnimatedContent` e transizione condivisa dell'avatar elenco → conversazione; l'Activity
  gestisce da sé rotazione e cambi di configurazione, quindi lo stato non si perde.
- Piattaforma: notifiche per conversazione (MessagingStyle, anteprima nascondibile), servizio in primo piano
  facoltativo per il tempo reale, WorkManager ogni 15 minuti finché il processo è vivo, file salvati in
  `Download/NOX` con MediaStore, condivisione verso NOX da altre app, blocco dopo 2 minuti in background.
- Screenshot: 13 schermate × 2 temi con Roborazzi (`app/src/test/.../ScreenshotTest.kt`), anteprime in
  `android/docs/screenshots/`. Revisione del design fatta su queste: occhi e becco del gufo riempiti di blu notte,
  barra superiore della conversazione opaca con sfumatura, sfumatura sotto la barra di navigazione.
- `TextKeysTest`: ogni chiave di testo usata nell'app esiste nei cataloghi.

### 2026-12-08: passo 4, verifiche contro il server e il client desktop veri

- `RealServerInteropTest` (3 test): due utenti Android contro il server ASP.NET Core di `src/Server`: registrazione,
  messaggi nei due sensi, allegati da 3 MB in due file, segnale SignalR di nuovo messaggio. Verdi.
- `DesktopInteropTest` (3 test): un utente Android e un utente desktop (`android/interop/DesktopPeer`, riga di comando
  attorno a `src/Client.Core`, il codice di chat di Windows e macOS) attraverso il server vero: stessa impronta sui due
  lati, primo messaggio da Android e da desktop con verifica del primo contatto, emoji e caratteri speciali,
  allegati nei due sensi con SHA-256 identici. Verdi.
- Corretto un difetto trovato preparando il test sull'emulatore: Android blocca l'HTTP in chiaro per default, quindi
  l'app non si collegava a un server in rete locale. Ora è consentito come sui client desktop, con l'avviso già
  presente nella schermata di accesso.
- `FirstRunTest` (strumentato, sull'emulatore): primo avvio, nuovo account, accesso, primo messaggio a se stessi
  dall'interfaccia vera. Al primo giro ha trovato un difetto vero: il controllo del server e quello del nome utente
  chiedevano un accesso già fatto ("Non hai effettuato l'accesso"), quindi dall'app non si poteva entrare. Corretto in
  `ApiClient` (le due chiamate sono anonime, come sul server) e coperto ora anche dai test JVM, che ripetono il primo
  avvio dell'app (controllo server → nome utente → registrazione).
  Al secondo giro un altro difetto vero: chiudere una risposta HTTP o leggerne il corpo d'errore avveniva sul thread
  chiamante, che nell'app è il thread principale, e Android lo vieta (NetworkOnMainThreadException → "errore
  imprevisto"). Ora `ApiClient` e `RealtimeClient` gestiscono le risposte sempre sul dispatcher I/O;
  `MainThreadSafetyTest` sorveglia le letture dal socket su un finto thread principale (fallisce senza la correzione).
- Workflow `android.yml` (nessun tag, nessuna release): tutto verde dalla run 48001742781, emulatore compreso
  (registrazione, accesso e primo messaggio passano dal server vero).
- Test: `:core` 39 + 6 interop, `:app` 27 (26 screenshot + chiavi di testo); APK debug 48 MB, release 8 MB.

### 2026-12-08: passo 5, l'APK pubblicato su noxft.it

- Distribuzione: il sito noxft.it serve l'APK da sé (`public/download/NOX-Android-<versione>.apk` nei sorgenti del
  sito, costante `androidApk` in `src/lib/nox.ts`), bottone "Android" accanto a Windows e macOS. Nessun tag e
  nessuna release GitHub: quelli restano dei client Windows e macOS.
- Firma: chiave dedicata, alias `nox`, RSA 4096, valida fino al 2056, impronta SHA-256 del certificato
  `FF:37:73:E5:35:96:1A:F9:95:CA:32:76:00:71:BC:78:5B:73:1A:1C:B4:F1:28:EE:FC:DC:DF:AA:6D:C7:3A:48`.
  Creata sul PC del manutentore (cartella `_chiave-firma-android` dei sorgenti del sito, fuori da ogni repository)
  e mai uscita da lì. Ogni aggiornamento va firmato con questa chiave, altrimenti Android non lo installa sopra.
  La vecchia app MAUI (stesso applicationId, altra chiave) va disinstallata una volta.
- Nuovo modulo `:smoke` (`PublishedApkTest` + `smoke/run-on-device.sh`): guida dall'esterno, attraverso l'albero di
  accessibilità, l'APK di release così come viene pubblicato (ridotto da R8), con lo stesso percorso di
  `FirstRunTest`. Il workflow lo esegue sull'emulatore dopo `FirstRunTest` e carica proprio quell'APK
  nell'artifact `nox-android-apk`; l'APK di debug è ora in `nox-android-debug-apk`.
- Le schermate di quella prova hanno trovato un difetto vero, corretto: la conversazione misurava la barra in basso
  senza tastiera e barra di navigazione, quindi un messaggio inviato con la tastiera aperta finiva sotto la tastiera.
  Ora `PublishedApkTest` esige il nuovo messaggio sopra la tastiera, poi lo ritrova nell'elenco e riaprendo la chat;
  ogni azione si ripete su un nodo letto di nuovo finché viene accettata (mentre la tastiera si apre può rifiutarla).
- Pubblicato su noxft.it il 2026-12-08: l'APK della run 48069673161 (verde), firmato di nuovo con la chiave NOX
  (stesso contenuto, solo la firma cambia; schemi v2 e v3).
- Se il repository ha i segreti `NOX_KEYSTORE_BASE64` e `NOX_KEYSTORE_PASSWORD`, il workflow firma già con la chiave
  NOX; altrimenti l'APK dell'artifact ha la chiave di debug del runner e va firmato di nuovo prima di pubblicarlo.

(Da qui in poi la pubblicazione è automatica: passo 8.)

### 2026-12-10: passo 6, schermata d'avvio (5.2.1)

- Segnalazione di Gabriele: all'apertura l'icona di NOX compariva "con un quadrato intorno". Causa: la splash di
  Android 12+ usava `Theme.SplashScreen.IconBackground` con uno sfondo blu notte dietro il gufo; il sistema lo disegna
  con la forma delle icone del telefono (cerchio sui Pixel, quadrato arrotondato su molti altri). In più il gufo aveva
  un'ombra nera che sul tema Carta faceva un alone grigio.
- Ora: `Theme.SplashScreen` senza sfondo dell'icona, `drawable/splash_owl.xml` mette il gufo (128 x 100 dp) nel
  cerchio di 192 dp che il sistema mostra; colore di fondo quello del tema (`nox_night` / `nox_paper`). Dal 13 in su
  `MainActivity` chiama `setSplashScreenTheme` con il tema scelto in NOX (Notte o Carta), così l'avvio successivo ha
  già i colori dell'app. `nox_owl.png` senza ombra.
- Barre di sistema: le icone di stato e navigazione seguono il tema di NOX (`NoxTheme`), non quello del sistema; prima
  con Notte scelto e telefono in chiaro restavano scure su fondo scuro.
- Verifica: nuovo `smoke/startup-look.sh`, che sull'emulatore filma l'avvio a freddo (sistema scuro e chiaro, e con la
  build di debug Notte scelto nell'app con il telefono in chiaro) e fotografa l'elenco delle app; artifact
  `nox-android-startup`. Run 48632598012 verde: prima (5.2.0 di noxft.it) il gufo su un disco blu notte, dopo il gufo
  da solo sul fondo del tema; con Notte scelto l'avvio è scuro e le icone di stato chiare.
- Versione 5.2.1 (`versionCode` 50201).

### 2026-12-10: passo 7, testi essenziali e solo Notte/Carta (5.2.1)

- Richiesta di Gabriele: testi asciutti, solo l'essenziale, niente formule come "protetto con…"; via il tema di
  sistema e Material You, restano scuro e chiaro.
- Tolti: lo slogan sotto il logo nell'accesso, il piè di pagina "Cifrato end-to-end · PQXDH + ML-DSA" (accesso ed
  elenco chat, dove ora c'è "Connesso"), il distintivo "Post-quantum" in Informazioni, le spiegazioni che ripetevano la
  schermata (passo server, nuova chat, chat vuota, aspetto). Accorciati gli altri testi di `AndroidStrings`.
- `AndroidStrings.desktopOverrides`: testi del desktop accorciati solo su Android (banner della conversazione,
  verifica, archivio, identità diversa dal vault); "il fingerprint" ovunque. I client desktop non cambiano.
  `AndroidStringsTest` controlla che ogni chiave sovrascritta esista nel desktop e non chieda segnaposto in più.
- Tema: `ThemeMode` ha solo `Dark` e `Light`, predefinito `Dark`; un "System" salvato dalla 5.2.0 si legge come
  Notte. Finestra e splash del manifest sono Notte, `NoxTheme` ridipinge la finestra con Carta; dal 13 in su la splash
  Carta resta scelta per gli avvii successivi. Tolti `values-night`, `withDynamic` e la preferenza `dynamic_color`.
- Run 48659625676 verde. Pubblicata su noxft.it: https://noxft.it/download/NOX-Android-5.2.1.apk (firmata v2+v3 con la
  chiave NOX, voci dello zip identiche all'APK provato da `:smoke`); la 5.2.0 è tolta dal sito.

### 2026-12-21: passo 8, pubblicazione automatica

- Richiesta di Gabriele: a ogni push per Android si compila una versione nuova e il download su noxft.it la segue.
- Vale per i push su `main` che cambiano l'app; gli altri rami compilano e provano, ma non pubblicano.
- L'APK non sta più nel repository del sito: va su GitHub Pages di questo repository, sempre allo stesso indirizzo,
  https://gabrielechi.github.io/Nox/NOX-Android.apk. Il bottone di noxft.it punta lì, quindi il sito non va toccato a
  ogni versione, un suo deploy manuale non rimette online una versione vecchia, la CI non ha bisogno di scrivere nel
  repository del sito e la storia di git non cresce di 8 MB a versione.
- Accanto c'è `android.json` (`versionCode`, `versionName`, `url`, `sha256`, `commit`), pubblicato insieme all'APK.
- Il job `publish` prende l'APK di release provato sull'emulatore, lo firma con la chiave NOX, controlla che il
  certificato sia quello di `android/distribution/certificate.sha256`, pubblica e riscarica il file dall'indirizzo
  pubblico confrontando lo SHA-256. La chiave è usata solo in quel job, lontano da Gradle e dall'emulatore.
- Versione: `android/version.txt` (tre numeri) più i commit che da allora hanno cambiato l'app, contati da
  `android/distribution/build-number.sh`; test, `smoke`, `interop`, `tools` e `distribution` non contano. Lo stesso
  commit dà sempre la stessa versione. `versionCode` = major × 1 000 000 + minor × 10 000 + patch (5.2.1 aveva 50201).
- Provato in locale: APK compilato con `-Pnox.build`, firma con una chiave di prova, chiave sbagliata rifiutata, stessa
  versione già online, versione più vecchia, server irraggiungibile, segreti mancanti.

Pubblicare una nuova versione: push (o merge) su `main` di una modifica all'app. Per cambiare serie, per esempio da 5.2
a 5.6, scrivere il nuovo numero in `android/version.txt`.

Una volta sola, nelle impostazioni del repository su GitHub:

1. Pages → Build and deployment → Source: **GitHub Actions**.
2. Secrets and variables → Actions → `NOX_KEYSTORE_BASE64` (il keystore in base64) e `NOX_KEYSTORE_PASSWORD`. Finché
   mancano, il workflow resta verde con un avviso e non pubblica nulla.

### 2026-12-21: passo 9, le novità dei client desktop dalla 5.3 alla 5.6

- Richiesta di Gabriele: analizzare le modifiche di Windows e macOS e portarle su Android. Confrontato `main` da
  `c5c2108` (Android 5.2.1) a `24a470d` (desktop 5.6): **protocollo e server non cambiano**, le novità sono
  nell'interfaccia. Il ramo `feat/linux-client`, non ancora in `main`, non ha nulla da portare.
- Testi: `DesktopStrings.kt` rigenerato con `tools/generate_strings.py`. In `:core` le classi gemelle di `Client.Core`
  con gli stessi test: `NewChatInput`, `GraphPaper`, `PublicServer`.
- "Nuova chat" è una barra nell'elenco delle chat con la "@" fissa (`NewChatBar`, `NewChatModel`): prende il posto della
  ricerca, senza chat è sempre aperta, gli errori compaiono sotto e il testo resta. Spariti i fogli `NewChatSheet` e
  `VerifySheet`.
- Il fingerprint si confronta dentro la conversazione, al posto del campo di scrittura (`FingerprintCheck`,
  `FingerprintCheckCard`). Con una persona nuova la conversazione è un'anteprima (`NewContact.preview`): chiusa la
  verifica, o aperta un'altra conversazione, non resta nulla nell'archivio. Prima di fidarsi il fingerprint viene riletto:
  se nel frattempo è cambiato, quello nuovo va confrontato da capo.
- Accesso: interruttore "Usa il server pubblico" (srv2.noxft.it, si connette subito e torna spento se il server non
  risponde); "Accedi" senza password sblocca quella salvata.
- La conversazione si disegna quando i messaggi sono pronti, già sull'ultimo. Le righe dell'elenco stanno sopra la
  navigazione, così tornando indietro non si vede un elenco vuoto.
- Avviso di nuova versione (`UpdateCheck`, `Updates`, `UpdateDialog`): legge `android.json` di GitHub Pages (passo 8) al
  massimo una volta l'ora, propone la versione nella schermata di accesso e la tiene nelle impostazioni; l'APK lo scarica
  il browser. Ogni problema di rete vale come "nessuna novità". Spento nelle build di debug.
- Difetto corretto, già presente nella 5.2.1: i messaggi in arrivo in fondo a una conversazione aperta restavano sotto
  il campo di scrittura, perché `LazyColumn` tiene ferma la riga che mostrava. Ora chi è in fondo li segue, chi legge
  più su non viene spostato.
- Test nuovi: `SignedInFlowTest` usa l'app vera, con la sessione vera, contro `FakeNoxServer` e due account
  (`flows/Person.kt`); `PublicServerTest`, `NavigatorTest`, `UpdatesTest`. `FirstRunTest` e `PublishedApkTest` seguono
  la barra nuova; il secondo chiude l'avviso di aggiornamento, che può comparire se è online una versione più recente.

### 2026-12-21: passo 10, nuova interfaccia per telefono e tablet

- Richiesta di Gabriele: interfaccia rifatta, bella e funzionante, con animazioni fluide; campi del login mai coperti
  dalla tastiera; tablet; un caricamento decente dopo il login (su tablet si vedeva "un quadrato brutto").
- Difetti riprodotti prima di cambiare. Il quadrato: la card di accesso era larga quanto il tablet
  (`fillMaxWidth().widthIn(max)` non limita: l'ordine giusto è `widthIn(max).fillMaxWidth()`), e a fine accesso il
  modulo ricompariva per un istante, seguito dal riquadro "Nessuna conversazione" prima che le righe fossero lette. La
  tastiera: Compose tiene in vista solo la riga che si scrive, quindi metà campo e il pulsante restavano sotto.
- Aspetto (`ui/theme`, `ui/components`): colori del desktop 5.6, Inter, carta millimetrata dietro le pagine e mai dietro
  una conversazione (`GraphPaper`), card a spigoli vivi con i tre gradini menta che si alzano alla comparsa (`NoxCard`),
  righello come barra di navigazione con il cursore che scorre (`RulerNavigationBar`, `RulerNavigationRail`), gufo
  vettoriale di 14 facce (`Owl`). Tolti lo sfondo "aurora", la barra a pillola e Manrope.
- Tastiera: `Modifier.keepAboveKeyboard()` va messo sul gruppo campo + pulsante, dentro un contenitore che scorre con
  `imePadding()`; segue ogni passo dell'animazione della tastiera e la crescita del gruppo (un errore sotto il campo).
- Tra un passo e l'altro dell'accesso la tastiera non si chiude mai: mentre il server risponde il campo è `busy` (ignora
  ciò che si scrive ma tiene il focus), non `enabled = false`, e il campo del passo nuovo prende il focus. Chiusa e
  riaperta subito, a volte Android perde la riapertura e la tastiera non compare. Lo stesso vale per "Nuova chat".
- Accesso: il modulo lascia il posto a una pagina intera (`UnlockingPage`) in cui le facce del gufo si accendono a turno;
  il gufo è lo stesso elemento nelle due pagine. `AuthModel.signedIn` evita che il modulo ricompaia.
- Finestre (`WindowLayout`, segue la finestra e non il dispositivo): sotto 600 dp una pagina e navigazione in basso; da
  600 navigazione a sinistra; da 720 elenco e conversazione affiancati (`ChatPanes`), con "Nuova chat" accanto
  all'elenco (`StartChatPage`). Contatti a griglia con il fingerprint intero, impostazioni in una colonna di 720 dp.
- Navigazione: il gesto indietro trascina la pagina (`StackedPages`, `SeekableTransitionState`), schede e conversazioni
  entrano con molle interrompibili, l'avatar passa dall'elenco alla conversazione. `baseline-prof.txt` fa compilare in
  anticipo le schermate di NOX.
- Test: `KeyboardLayoutTest` (5 finestre, tastiera simulata: campo e pulsante interi sopra la tastiera),
  `TabletScreenshotTest`, `SignedInFlowTest` anche su tablet. Sull'emulatore `smoke/device-look.sh` ripete
  `PublishedApkTest` con la tastiera vera su telefono, tablet verticale e tablet orizzontale e filma il percorso
  (artifact `nox-android-device-look`); se un pulsante finisce sotto la tastiera il job fallisce e non si pubblica.

### 2026-12-25: passo 11, risposte con citazione e visualizzatore di foto e video

- Richiesta di Gabriele: portare su Android le due novità dei client desktop (ramo locale, non ancora pubblicate). Server
  e protocollo non cambiano: la citazione è il campo facoltativo `reply` del corpo cifrato, come sul desktop.
- `:core`: `ChatQuote`, `ChatMedia`, `ChatMediaStore` sono le classi gemelle di `Client.Core`, con gli stessi test.
  `ZktfReader` decifra un pezzo qualsiasi di un file ZKTF. Lo stato "in download" è di `ChatService.downloading`, non più
  della schermata, perché NOX scarica anche da solo. Cancellare messaggi e chat passa da `ChatService`
  (`deleteMessage`, `clearConversation`, `deleteConversation`), che elimina anche i file: non chiamare `ChatStore`.
- Risposte (`ui/conversation/Quotes.kt`, `QuoteTrail.kt`): si risponde trascinando il messaggio verso destra o dal menu
  della pressione lunga. Il tocco sulla citazione porta l'originale al centro e lo illumina; "Torna alla risposta" riporta
  indietro, un passo alla volta. Con `reverseLayout` gli offset della lista si contano dal basso, e l'altezza di un
  messaggio lontano si conosce solo dopo un primo `scrollToItem` (stesso fotogramma). La risposta scelta resta con la
  bozza (`Drafts.replies`); con testo e file insieme la citazione va sul primo messaggio spedito, quello dei file.
- Foto e video ricevuti stanno in `filesDir/media/<server>/<utente>/<cartella della chat>/*.noxmedia`, cifrati (ZKTF), con
  la chiave solo nell'archivio. Non finiscono più da soli in Download/NOX: ci va una copia con la freccia del
  visualizzatore o dal menu. Gli altri file si salvano in Download/NOX come prima.
- Visualizzatore (`ui/viewer`): sta nella pagina (`SignedInApp`), non in un `Dialog`, così il blocco dell'app lo copre. Le
  foto si decodificano in memoria (al massimo 4096 px di lato); i video si decifrano mentre il `MediaPlayer` li legge
  (`VideoPlayback.EncryptedSource`, un `MediaDataSource`): in chiaro sul disco non arriva nulla.
- Impostazione `autoDownloadMedia`, accesa all'inizio, solo per i contatti verificati; lascia sempre 1 GB libero. Vale
  anche con la rete mobile.
- Test: `ChatReplyTest`, `ChatMediaTest`, `SignedInFlowTest` (telefono e tablet), `DesktopInteropTest` con citazioni e
  media nei due sensi, `RepliesAndMediaTest` su un dispositivo con il lettore video vero (stesso argomento `noxServer` di
  `FirstRunTest`).

## Prossimi passi

1. Provare l'APK su un telefono vero (notifiche, biometria, condivisione, file grandi, rotazione).
2. Facoltativo: migrazione dei campi di testo a `TextFieldState` (le API basate su `value` sono deprecate ma
   funzionano).
