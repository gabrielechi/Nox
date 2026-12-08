# NOX per iOS: guida per l'agente che sviluppa l'app

Questo documento è il punto di partenza per chi (un agente o una persona) deve costruire l'app iOS di NOX. Va letto
tutto prima di scrivere codice. Contiene le regole del progetto, il protocollo da rispettare al byte, il design da
riprodurre, le insidie già incontrate su Android e il piano di lavoro a passi.

Scritto il 2026-12-08, quando NOX per Android 5.2 è già in `main` del repository `gabrielechi/Nox` ed è pubblicato su
https://noxft.it. Il riferimento principale è quindi il codice Android, che a sua volta è stato verificato contro il
server e il client desktop veri.

---

## 0. Come lavorare

1. **Prima leggi, poi scrivi.** Le fonti di verità sono elencate nella sezione 3. Quando questo documento e il
   codice non coincidono, vince il codice in `main` (in particolare `android/core` e `src/Client.Core`), e il
   documento va corretto.
2. **Un passo alla volta, sempre verificato.** Il piano è nella sezione 15. Un passo è finito solo quando i suoi
   test sono verdi e il diario (sezione 16) dice cosa è stato fatto e come è stato verificato.
3. **Il protocollo non si tocca.** L'app iOS si adatta al protocollo di NOX 5.x, mai il contrario. Se una funzione
   sembra richiedere una modifica al server (per esempio le notifiche push), si chiede a Gabriele prima di farla.
4. **Gabriele scrive in italiano** e vuole spiegazioni tecniche rigorose con esempi concreti. Non vuole attese
   silenziose: se un test o un permesso blocca qualcosa, va detto subito.
5. **Tieni il diario** in fondo a questo file (copiato nel repository come `ioshandoff.md` alla radice, accanto a
   `androidhandoff.md`), una voce per passo, nello stesso stile del diario Android.

---

## 1. Obiettivo e criterio di "fatto"

Un client iOS nativo con **le stesse funzioni** dei client Windows, macOS e Android di NOX 5.x e una grafica
**coerente con quella Android** (stessa identità: palette Notte/Carta, menta `#4ADE9A`, Manrope, bolle, aurora, gufo),
ma con i comportamenti che un utente iPhone si aspetta (navigazione a pila con swipe indietro, fogli, Face ID).

"Fatto" significa:

- **Compatibilità al byte**: stesso server, stessi vault, stessi messaggi, stessi allegati, stesso archivio
  `.noxchat` di Windows, macOS e Android. Un account creato su iPhone si apre sul PC e viceversa; un archivio
  esportato da Android si importa su iPhone.
- **Verificato contro il server vero e contro il client desktop vero** (sezione 13), non solo contro un finto server.
- **Tutte le schermate** della sezione 10.6, in tema scuro e chiaro, con screenshot automatici.
- **Nessuna regressione nota di Android ripetuta su iOS** (sezione 12).

---

## 2. Regole del repository (non negoziabili)

Queste regole vengono da Gabriele e valgono per ogni commit, branch, PR e workflow.

| Regola | Dettaglio |
| --- | --- |
| Nessun tag, nessuna release | I tag `v.*` e le GitHub Release sono **riservati ai client Windows e macOS** (`release.yml` su `main`). Per iOS: mai `git tag`, mai release, mai modificare `release.yml`, mai cambiare la `<Version>` in `src/Client.Windows` o `src/Client.MacOS` (un cambio di versione lì fa partire una release). La CI iOS carica solo artefatti dell'esecuzione. |
| Nessuna traccia di un assistente AI | Branch con nomi neutri (`ios`, `ios-crypto`…, **mai** `claude/…` o simili). Nessun trailer `Co-Authored-By` o `…-Session`, nessun "Generated with …" in commit, PR o file. Commit con l'identità `gabrielechi <252227157+gabrielechi@users.noreply.github.com>`. Niente commenti su GitHub a nome di Gabriele. |
| Segreti mai nel repository | Certificati, profili di provisioning, chiavi API App Store Connect, password: mai in git, mai nei log, mai negli artefatti. Se servono in CI, li aggiunge Gabriele come segreti GitHub. |
| Branch di lavoro | `ios` (o sotto-branch neutri), PR verso `main` solo quando Gabriele lo chiede. |
| Codice in `ios/` | Tutto il codice iOS vive in `ios/` alla radice del repo Nox, come Android vive in `android/`. Non toccare `android/`, `src/` o altri progetti se non per leggere. |
| Repo `zk-e2ee` | Solo lettura, e solo come riferimento storico (è sul PC di Gabriele, non su GitHub). Non serve per iOS. |

---

## 3. Fonti di verità da leggere (in quest'ordine)

| Cosa | Dove (repo `gabrielechi/Nox`, branch `main`) |
| --- | --- |
| Diario e decisioni Android | `androidhandoff.md` |
| Primitive crittografiche e formati | `android/core/src/main/kotlin/com/gabrielechi/nox/core/crypto/` (`Primitives.kt`, `PostQuantum.kt`, `KeyAgreement.kt`, `Fingerprints.kt`, `FileCrypto.kt`) |
| Vault, identità, prekey | `android/core/.../core/vault/` (`Vault.kt`, `VaultSession.kt`, `IdentityKeys.kt`, `PreKeyManager.kt`) |
| API HTTP e DTO | `android/core/.../core/api/` (`ApiClient.kt`, `Dtos.kt`), e lato server `src/Shared` + `src/Server` |
| Chat, allegati, archivio, tempo reale | `android/core/.../core/chat/` (`ChatService.kt`, `ChatTransfers.kt`, `ChatStore.kt`, `ChatSession.kt`, `RealtimeClient.kt`, `ChatFormat.kt`, `Attachments.kt`) |
| Accesso e registrazione | `android/core/.../core/account/` (`AccountService.kt`, `Passwords.kt`) |
| Testi (italiano e inglese) | `src/Client.Core/Localization/Strings*.resx` (350 chiavi) + `android/core/.../core/i18n/AndroidStrings.kt`; generatore `android/tools/generate_strings.py` |
| Vettori di test | `android/core/src/test/resources/vectors/zk-e2ee-v3.json` (prodotti dal CryptoEngine .NET) e `fips-reference.json` (ML-KEM/ML-DSA da implementazioni Python indipendenti) |
| Test di riferimento | `android/core/src/test/kotlin/.../` (`CryptoVectorsTest`, `PqxdhTest`, `ChatEndToEndTest`, `ChatFormatsTest`, `RealtimeClientTest`, interop) |
| Design | `android/app/src/main/java/com/gabrielechi/nox/ui/` (`theme/`, `components/`, schermate) e gli screenshot in `android/docs/screenshots/` (13 schermate, scuro a sinistra e chiaro a destra) |
| Font, logo, icone | `android/app/src/main/res/font/` (Manrope e JetBrains Mono variabili), `res/drawable-nodpi/nox_owl.png`, `android/tools/generate_icons.py` (Lucide) |
| Interop | `android/interop/start-server.sh`, `android/interop/DesktopPeer/` |
| Client desktop (comportamento di riferimento) | `src/Client.Core` (logica condivisa da Windows e macOS), `src/CryptoEngine` |

---

## 4. Ambiente e strumenti

### 4.1 Stato al 2026-12-08 (verificalo di nuovo prima di iniziare)

- **Xcode 27.2** stabile (27.3 in beta), compilatore **Swift 6.4**, SDK iOS 27.2; richiede macOS Tahoe 26.6 o
  successivo ([requisiti Xcode](https://developer.apple.com/xcode/system-requirements)).
- **CryptoKit da iOS 26** ha ML-KEM-768 e ML-DSA-65 nativi (`MLKEM768`, `MLDSA65`), con creazione delle chiavi dal
  seme e firme ML-DSA con contesto
  ([guida Apple](https://developer.apple.com/documentation/cryptokit/enhancing-your-app-s-privacy-and-security-with-quantum-secure-workflows),
  [MLDSA65.PrivateKey](https://developer.apple.com/documentation/cryptokit/mldsa65/privatekey),
  [MLKEM768.PrivateKey](https://developer.apple.com/documentation/cryptokit/mlkem768/privatekey)).
  Per questo il **deployment target minimo è iOS 26**.
- Runner GitHub Actions con Xcode 27: etichetta `xcode-27` (macOS 27)
  ([annuncio GitHub](https://github.blog/changelog/2026-10-16-xcode-27-runner-image-generally-available/)).

### 4.2 Dove si compila

- iOS si compila **solo su macOS con Xcode**. Il PC di Gabriele è Windows (`gabrielepc`): se non è disponibile un Mac,
  tutte le build, i test sul simulatore e gli screenshot passano dalla CI su GitHub (`runs-on: xcode-27`), come le
  build lunghe di Android (scelta di Gabriele: build lunghe su GitHub Actions).
- Un agente che lavora in un container Linux nel cloud **non può** compilare l'app. Può però compilare e testare il
  pacchetto `NoxCore` (sezione 5) con Swift per Linux, usando `apple/swift-crypto` (stessa API di CryptoKit; dalla
  5.0 include ML-KEM-768, minimo Swift 6.2). Prima di contarci, verifica che la versione scelta esponga anche
  `MLDSA65` con contesto; in caso contrario i test ML-DSA girano solo sul runner macOS.
- Rete dal cloud: Maven Central/Google erano raggiungibili per Android; per Swift servono GitHub (pacchetti SwiftPM)
  e, sul runner, Homebrew (per XcodeGen). Se un download viene rifiutato dal proxy, non aggirarlo: dillo.

### 4.3 Dipendenze consigliate (poche e motivate)

| Dipendenza | Uso | Perché |
| --- | --- | --- |
| CryptoKit (sistema) | AES-256-GCM, HKDF-SHA256, SHA-256, X25519, ML-KEM-768, ML-DSA-65 | Nativo, accelerato in hardware, nessuna dipendenza |
| `swift-sodium` (libsodium) | Argon2id, Ed25519 | Argon2id non esiste in CryptoKit; Ed25519 di libsodium dà firme deterministiche identiche al desktop (vedi 6.4) |
| `apple/swift-crypto` | Solo per compilare `NoxCore` su Linux | Stessa API di CryptoKit |
| `zxcvbn` (porting Swift o JS via JavaScriptCore) | Misuratore di robustezza della password | Stesso stimatore dei client desktop e di Android; solo consultivo |
| `swift-snapshot-testing` (Point-Free) | Screenshot automatici delle schermate | Equivalente di Roborazzi su Android |
| XcodeGen (strumento, non libreria) | Genera il `.xcodeproj` da `ios/project.yml` | Progetto leggibile e modificabile come testo, anche da Linux |

Niente client SignalR di terze parti: come su Android, si scrive un client minimo (sezione 8.3), il server invia solo
tre segnali.

---

## 5. Architettura consigliata

Stessa separazione di Android (`:core` JVM puro + `:app` Compose), tradotta in Swift:

```
ios/
  project.yml                 # XcodeGen: target app, test, estensioni
  NoxCore/                    # Swift package, nessuna dipendenza da UIKit/SwiftUI
    Package.swift
    Sources/NoxCore/
      Crypto/                 # Bytes, AesGcm, Hkdf, Argon2id, X25519, Ed25519, MlKem768, MlDsa65,
                              # Fingerprints, MessagePadding, Pqxdh, X3dh (solo ricezione), FileKeys, Zktf
      Json/                   # convenzioni .NET (Base64, Guid, date), header PQXDH
      Vault/                  # UserKeyPayload, VaultCodec, VaultSession (actor), VaultMerger, PreKeyManager, IdentityKeys
      Api/                    # ApiClient (URLSession async/await), DTO
      Chat/                   # ChatService, ChatTransfers, ChatStore, ChatSession, RealtimeClient, ChatFormat, Attachments
      Account/                # AccountService, PasswordRules, PasswordStrength
      I18n/                   # Texts + cataloghi generati dai .resx
    Tests/NoxCoreTests/       # vettori, PQXDH, end-to-end con finto server, formati, interop
  NoxApp/                     # SwiftUI
    Theme/ Components/ Screens/ Platform/ Resources/ (font, icone, gufo)
  NoxAppTests/                # snapshot delle schermate
  NoxAppUITests/              # primo avvio sul simulatore contro il server vero
  docs/screenshots/
```

Corrispondenze di concorrenza (importanti, perché su Android hanno evitato bug veri):

| Android | iOS |
| --- | --- |
| `VaultSession.edit { }` con `Mutex` rientrante | `actor VaultSession`: ogni lettura o modifica del vault che attraversa un `await` passa da un metodo dell'actor. Attenzione alla **rientranza degli actor** in Swift: tra due `await` dentro lo stesso metodo un altro chiamante può entrare. Per le sezioni critiche (salva vault, consuma prekey) serializza esplicitamente con una coda di task o un lock asincrono. |
| `ChatStore` thread-safe con `synchronized` | `ChatStore` come actor, oppure classe `Sendable` con lock interno; le viste osservano una `revision` pubblicata sul `MainActor`. |
| `Dispatchers.IO` / `Default` | Argon2id, ML-DSA, ML-KEM, ZKTF e I/O su file sempre fuori dal `MainActor` (`Task.detached` o funzioni `nonisolated` async). Mai calcoli crittografici nel corpo di una `View`. |
| `ChatSession.scope` che sopravvive alle schermate | Un oggetto di sessione posseduto dall'app (non da una vista), con i suoi `Task`: un invio in corso non si perde se l'utente lascia la conversazione. |
| `UiState` + `Actions` senza stato nelle schermate | Viste SwiftUI che ricevono uno stato immutabile e chiusure; i modelli `@Observable` stanno sopra. Così gli snapshot non hanno bisogno di rete. |

Swift 6 in modalità di linguaggio 6 (controllo stretto della concorrenza) fin dall'inizio: correggere gli errori di
`Sendable` dopo è molto più costoso.

---

## 6. Crittografia: primitive e formati esatti

Tutti i valori multi-byte sono **little-endian**; le stringhe sono **UTF-8**; i separatori `‖` indicano
concatenazione. Ogni funzione qui sotto ha un vettore in `zk-e2ee-v3.json` o `fips-reference.json`: il primo
traguardo del lavoro è far passare tutti i vettori.

### 6.1 Byte di utilità

```swift
extension Data {
    static func int32LE(_ v: Int32) -> Data { withUnsafeBytes(of: v.littleEndian) { Data($0) } }
    static func int64LE(_ v: Int64) -> Data { withUnsafeBytes(of: v.littleEndian) { Data($0) } }
}
// Esempio: Data.int32LE(6) == Data([0x06, 0x00, 0x00, 0x00])
```

Insidia di Swift: una `Data` ottenuta per slicing (`blob[12..<28]`, `prefix`, `suffix`) **conserva gli indici
dell'originale**, non parte da 0. Usa sempre `startIndex` o converti con `Data(slice)` prima di indicizzare.

### 6.2 AES-256-GCM: layout `nonce(12) ‖ tag(16) ‖ ciphertext`

Il formato NOX **non** è quello di `AES.GCM.SealedBox.combined` di CryptoKit (`nonce ‖ ciphertext ‖ tag`): va
riordinato.

```swift
enum AesGcm {
    static let overhead = 28  // 12 + 16

    static func seal(_ plaintext: Data, key: Data, ad: Data? = nil) throws -> Data {
        let k = SymmetricKey(data: key)  // 32 byte
        let box = try ad.map { try AES.GCM.seal(plaintext, using: k, authenticating: $0) }
            ?? AES.GCM.seal(plaintext, using: k)
        return Data(box.nonce) + box.tag + box.ciphertext
    }

    static func open(_ blob: Data, key: Data, ad: Data? = nil) throws -> Data {
        let b = Data(blob)  // indici da 0
        guard b.count > overhead else { throw NoxCryptoError.tooShort }
        let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: b[0..<12]),
                                        ciphertext: b[28...], tag: b[12..<28])
        let k = SymmetricKey(data: key)
        return try ad.map { try AES.GCM.open(box, using: k, authenticating: $0) } ?? AES.GCM.open(box, using: k)
    }
}
```

Esempio di dimensioni: "ciao" (4 byte) → blob di 12 + 16 + 4 = **32 byte**. Vettore: `aesgcm` (chiave, blob, testo).

### 6.3 HKDF-SHA256 senza sale

`HKDF(ikm, info, L)` con sale assente. BouncyCastle (Android) e .NET usano un sale di 32 zeri; CryptoKit con
`salt: Data()` è equivalente, perché HMAC riempie di zeri una chiave più corta del blocco (RFC 5869 §2.2 e
RFC 2104).

```swift
func hkdf(_ ikm: Data, info: String, count: Int = 32) -> Data {
    HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: ikm), salt: Data(),
                           info: Data(info.utf8), outputByteCount: count)
        .withUnsafeBytes { Data($0) }
}
```

Vettore: `hkdf`. Etichette usate da NOX (tutte da copiare esattamente):
`NOX-PQXDH-ROOT-V1-WITH-OPK`, `NOX-PQXDH-ROOT-V1-WITHOUT-OPK`, `NOX-CHAT-MESSAGE-KEY-V1`,
`NOX-X3DH-ROOT-V1-WITH-OPK`, `NOX-X3DH-ROOT-V1-WITHOUT-OPK`, `NOX-MLDSA-IDENTITY-SEED-V1`,
`NOX-LOCAL-CHAT-STORE-V1`, `ZKT-FILE-CONTENT-KEY-V1:<id>:<indice>`, `ZKT-FILE-METADATA-KEY-V1:<id>:<indice>`.

### 6.4 Argon2id del vault: 4 passaggi, 32 MiB, 1 corsia

Parametri della forza "Interactive" di **Sodium.Core** (.NET), che sono i valori Argon2**i** di libsodium:

| Parametro | Valore |
| --- | --- |
| Algoritmo | Argon2id versione 1.3 (0x13) |
| Passaggi (opslimit) | **4** |
| Memoria | **32 MiB** = 33 554 432 byte = 32 768 KiB |
| Parallelismo | 1 |
| Sale | 16 byte (`payloadSalt` dal server) |
| Uscita | 32 byte |
| Password | UTF-8 |

**Insidia grave:** le costanti `OPSLIMIT_INTERACTIVE` / `MEMLIMIT_INTERACTIVE` di libsodium **per Argon2id** sono
2 passaggi e 64 MiB, cioè **un'altra chiave**: il vault non si aprirebbe ("password errata" su un account valido).
Passa sempre i numeri espliciti:

```swift
let sodium = Sodium()
let key = sodium.pwHash.hash(outputLength: 32,
                             passwd: Array(password.utf8),
                             salt: Array(payloadSalt),
                             opsLimit: 4,
                             memLimit: 32 * 1024 * 1024,
                             alg: .Argon2ID13)
```

(Controlla la firma esatta dell'API nella versione di swift-sodium scelta.) Vettore: `argon2id`. Argon2id si calcola
**una volta per accesso**: la stessa chiave apre il vault e, via HKDF, l'archivio della chat. Gira fuori dal
`MainActor` e la chiave si azzera quando la sessione si chiude.

### 6.5 X25519 ed Ed25519

- **X25519**: chiavi private grezze di 32 byte (come le salva il vault). CryptoKit:
  `Curve25519.KeyAgreement.PrivateKey(rawRepresentation:)`, `sharedSecretFromKeyAgreement(with:)`, poi i 32 byte con
  `withUnsafeBytes`. Vettore: `x25519` (privA, pubA, privB, pubB, shared).
- **Ed25519 nel formato libsodium**: chiave privata di **64 byte = seme(32) ‖ pubblica(32)**. Le firme devono
  essere identiche byte per byte a quelle del desktop (vettore `ed25519`): usa libsodium
  (`sodium.sign.signature(message:secretKey:)` con i 64 byte). CryptoKit (`Curve25519.Signing`) va bene per
  *verificare*, ma accetta solo il seme da 32 byte e le sue firme possono non essere deterministiche, quindi il
  confronto col vettore fallirebbe.
- Il **seme Ed25519** (primi 32 byte della privata) è anche la radice della chiave ML-DSA (6.6): non perderlo.

### 6.6 ML-DSA-65 (FIPS 204), identità post-quantistica

- La chiave privata **non è salvata nel vault**: si ricava dall'identità Ed25519, così ogni dispositivo
  dell'account ha la stessa chiave.
  `ξ = HKDF(seme Ed25519 (32 byte), "NOX-MLDSA-IDENTITY-SEED-V1", 32)` → `MLDSA65.PrivateKey(seedRepresentation: ξ)`.
- Pubblica **1952 byte**, firma **3309 byte**, ML-DSA "pura" (non HashML-DSA) con **contesto `NOX-MLDSA-V1`** su
  ogni firma.

```swift
let edSeed = Data(ed25519Private64.prefix(32))
let xi = hkdf(edSeed, info: "NOX-MLDSA-IDENTITY-SEED-V1")
let mldsa = try MLDSA65.PrivateKey(seedRepresentation: xi, publicKey: nil)
let publicKey = mldsa.publicKey.rawRepresentation                              // 1952 byte
let signature = try mldsa.signature(for: message, context: Data("NOX-MLDSA-V1".utf8)) // 3309 byte
```

- Android e desktop usano la variante **deterministica**. CryptoKit potrebbe firmare in modo "hedged"
  (randomizzato): le firme restano valide per tutti i peer, che le verificano e non le confrontano. Per il test:
  dal vettore `fips-reference.json → mldsa` controlla che SHA-256 della pubblica ricavata da `ed25519Priv64` sia
  `publicKeySha256` (questo **deve** coincidere), che la firma sia lunga 3309 byte e che verifichi con il contesto.
  Prima di accettare le firme randomizzate, cerca in `src/Server` e `src/Client.Core` che nessuno confronti firme
  byte per byte (oggi i peer le verificano soltanto); se trovi un confronto, serve un'implementazione deterministica.
- La pubblica ML-DSA è lenta da calcolare: tienila in cache per sessione (come `IdentityKeys` su Android).

### 6.7 ML-KEM-768 (FIPS 203)

- Pubblica **1184 byte**, ciphertext **1088 byte**, segreto condiviso **32 byte**.
- Nel vault la privata è salvata **solo come seme di 64 byte `d ‖ z`**; pubblica e firme si ricostruiscono quando
  servono.

```swift
let fresh = try MLKEM768.PrivateKey()             // chiave nuova
let seed = fresh.seedRepresentation               // da salvare nel vault: deve essere 64 byte
let again = try MLKEM768.PrivateKey(seedRepresentation: seed, publicKey: nil)
let pk = again.publicKey.rawRepresentation        // 1184 byte
let shared = try again.decapsulate(kemCiphertext) // SymmetricKey da 32 byte
```

- Non usare `MLKEM768.OneTimePrivateKey`: non si può salvare, e le prekey "monouso" di NOX devono stare nel vault
  finché il messaggio arriva.
- Vettore `fips-reference.json → mlkem`: dal `seed` la pubblica deve avere SHA-256 `publicKeySha256`, e
  `decapsulate(ciphertext)` deve dare `sharedSecret`. (Il vettore contiene anche `m`, la casualità
  dell'incapsulamento: CryptoKit non permette di fissarla, quindi quel controllo si fa solo dal lato
  decapsulamento.) Verifica esplicitamente che `seedRepresentation` sia di 64 byte nel formato `d ‖ z`: se CryptoKit
  usasse un'altra codifica, il vault non sarebbe portabile.
- Android accetta anche la codifica completa della privata (2400 byte, `MlKem768` in `PostQuantum.kt`): quando leggi
  un vault accetta 64 byte (il caso normale) e, per sicurezza, anche 2400.

### 6.8 Impronte (safety number)

```
FP = SHA-256( contesto ‖ int32LE(len(u)) ‖ u ‖ X25519_pub(32) ‖ Ed25519_pub(32) [‖ MLDSA_pub(1952)] )
u  = username senza spazi ai lati, minuscolo (locale invariante), in UTF-8
contesto = "NOX-FINGERPRINT-V2" con ML-DSA (NOX 5.x), "NOX-FINGERPRINT-V1" senza (contatti di NOX 4.x)
```

Esempio: per l'utente `" Giulia "` si usa `u = "giulia"` (6 byte), quindi `int32LE = 06 00 00 00`. Il risultato
(32 byte) si mostra in esadecimale **maiuscolo**, gruppi di 4 cifre separati da spazio: **64 cifre, 16 gruppi**
(`"CD56 EA49 …"`), nella UI su 4 righe da 4 gruppi in carattere monospaziato. Vettore: `fingerprint` (con
`formatted32` e `formatted16`). Per confermare un contatto l'utente confronta l'impronta e **digita le ultime 4
cifre** (`ChatFormat.maskFingerprint`).

### 6.9 Padding dei messaggi (ISO/IEC 7816-4, blocchi di 256 byte)

Si aggiunge sempre `0x80`, poi zeri fino al multiplo di 256 successivo. Esempi:
- JSON di 300 byte → 512 byte: `[0..299]` JSON, `[300] = 0x80`, `[301..511] = 0x00`.
- JSON di 256 byte → **512** byte (c'è sempre almeno un byte di padding).

Rimozione: togli gli zeri finali; il byte che resta deve essere `0x80`, altrimenti errore.

### 6.10 Chiavi dei file e contenitore ZKTF

```
fileKey     = HKDF(rootKey, "ZKT-FILE-CONTENT-KEY-V1:"  + id + ":" + indice, 32)
metadataKey = HKDF(rootKey, "ZKT-FILE-METADATA-KEY-V1:" + id + ":" + indice, 32)
id = Guid in formato "N" di .NET: 32 cifre esadecimali MINUSCOLE senza trattini
```

- `id` è il `messageId` dell'header PQXDH del trasferimento (per i vecchi header X3DH, `transferContextId`), **non**
  il `transferId` assegnato dal server.
- **Insidia:** `UUID().uuidString` di Swift è **maiuscolo** e con trattini. Usa
  `uuid.uuidString.lowercased().replacingOccurrences(of: "-", with: "")`, altrimenti le chiavi sono diverse e gli
  allegati non si decifrano sugli altri client. Vettore: `fileKeys`.
- Metadati: JSON `{"originalFileName", "plaintextLength", "contentType", "lastModifiedUtc"}` cifrato con AES-GCM
  (`metadataKey`, nessun AD); va nel campo `fileHeader` del trasferimento.
- Contenuto: sequenza di blocchi, ognuno
  `"ZKTF" ‖ int32LE(1) ‖ int32LE(indice) ‖ int32LE(lunghezza del blob) ‖ AES-GCM(fileKey, blocco ≤ 1 MiB)`, senza AD
  (non aggiungerlo: romperebbe la compatibilità). Indici consecutivi da 0; un indice inatteso, una lunghezza fuori
  da `(28, 1 MiB + 28]` o un blocco troncato sono manomissione.
- Esempio: file di 2,5 MiB → 3 blocchi (1 MiB, 1 MiB, 0,5 MiB) → dimensione cifrata = 2,5 MiB + 3 × (16 + 28) byte
  = 2,5 MiB + **132 byte**. Il server riceve questa lunghezza (`ciphertextLength`) prima del caricamento.
- Cifra e decifra **in streaming** su file temporanei (1 MiB alla volta), mai l'intero file in memoria. Pubblica il
  file decifrato per l'utente solo dopo aver verificato tutti i blocchi e la lunghezza dichiarata nei metadati.

### 6.11 PQXDH (NOX 4.x/5.x), un accordo nuovo per ogni messaggio

Non c'è ratchet: ogni messaggio (e ogni allegato) fa un accordo nuovo con il bundle del destinatario.

```
Mittente A, destinatario B. IK = identità, SPK = prekey firmata, OPK = prekey monouso, EK = effimera, KEM = prekey ML-KEM
DH1 = X25519(IK_A, SPK_B)
DH2 = X25519(EK_A, IK_B)
DH3 = X25519(EK_A, SPK_B)
DH4 = X25519(EK_A, OPK_B)                  solo se il bundle ha una OPK
(ct, SS) = ML-KEM-768.Encaps(KEM_B)
SK = HKDF(DH1 ‖ DH2 ‖ DH3 [‖ DH4] ‖ SS, "NOX-PQXDH-ROOT-V1-WITH-OPK" | "NOX-PQXDH-ROOT-V1-WITHOUT-OPK", 32)
MK = HKDF(SK, "NOX-CHAT-MESSAGE-KEY-V1", 32)
ciphertext = AES-GCM(MK, pad(JSON del corpo), AD)
```

Dati associati (AD), dove `header` sono **i byte esatti dell'header JSON così come viaggiano**:

```
AD v3 = "NOX-CHAT-V3" ‖ IK_A(X25519) ‖ IK_A(Ed25519) ‖ IK_A(ML-DSA) ‖ IK_B(X25519) ‖ IK_B(Ed25519) ‖ IK_B(ML-DSA) ‖ header
AD v2 = "NOX-CHAT-V1" ‖ IK_A(X25519) ‖ IK_A(Ed25519) ‖ IK_B(X25519) ‖ IK_B(Ed25519) ‖ header
```

(Sì: il contesto della v2 è `NOX-CHAT-V1`.) Il destinatario usa i byte ricevuti, **mai** un header riserializzato:
un JSON con le chiavi in un altro ordine o una spaziatura diversa cambia l'AD e la decifratura fallisce.

Prima di incapsulare, il mittente **verifica tutte le firme del bundle**:

```
msgSPK = "NOX-X3DH-SPK-SIGNATURE-V1"  ‖ int32LE(spkId) ‖ spkPub(32)
msgKEM = "NOX-PQXDH-KEM-SIGNATURE-V1" ‖ tipo(1 byte: 1 = monouso, 2 = last-resort) ‖ int32LE(kemId) ‖ kemPub(1184)
Ed25519.verify(msgSPK) e Ed25519.verify(msgKEM) con IK_B(Ed25519)
ML-DSA.verify(msgSPK) e ML-DSA.verify(msgKEM) con IK_B(ML-DSA), contesto "NOX-MLDSA-V1"
```

NOX 5.x **invia solo con header v3** (identità ibrida). Se il bundle del destinatario non ha chiave ML-DSA o firme
ML-DSA, l'invio si ferma con "il destinatario deve aggiornare NOX". In ricezione: v3 normale, v2 (NOX 4.x) diventa un
avviso "il mittente deve aggiornare NOX", X3DH v1 (NOX 3.x) solo per vecchi trasferimenti di file.

Header JSON (camelCase, Base64 standard con padding, Guid testo "D"; esempio accorciato):

```json
{
  "version": 3,
  "messageId": "6f1c2b9e-4d0a-4c55-9a51-0b7c2f6f1e3a",
  "senderUsername": "gabriele",
  "senderX25519IdentityPublicKey": "q3+…=",
  "senderEd25519IdentityPublicKey": "Zm9…=",
  "senderEphemeralPublicKey": "8Jx…=",
  "recipientSignedPreKeyId": 17,
  "recipientOneTimePreKeyId": 203,
  "recipientKemPreKeyId": 1000042,
  "recipientKemPreKeyKind": 1,
  "kemCiphertext": "…1088 byte in Base64…",
  "senderMlDsaIdentityPublicKey": "…1952 byte in Base64…"
}
```

`recipientKemPreKeyKind` è un **numero** (1 o 2) come un enum .NET; in lettura accetta anche il nome.
`recipientOneTimePreKeyId` vale `null` quando il bundle non aveva OPK; `senderMlDsaIdentityPublicKey` manca negli
header v2. Il destinatario rifiuta l'header se lunghezze o versioni non tornano (vedi `Pqxdh.validateHeader`).

Esempio di test che deve esistere: Alice (iOS) sigilla, Bob (iOS) apre; poi Alice (iOS) sigilla e il **client
desktop vero** apre, e viceversa (sezione 13.3).

### 6.12 Corpo dei messaggi

JSON prima del padding (null omessi, emoji **non** escapate):

```json
{"v":1,"type":"text","id":"3f2a9c1e-…","sentAtUtc":"2026-12-08T15:30:05.123Z","text":"Ciao 🌙"}
{"v":1,"type":"file","id":"…","sentAtUtc":"…","transferId":"…","fileName":"tramonto_lago.jpg","size":2516582,"fileCount":1,"thumb":"/9j/4AAQ…","media":"image"}
```

- `id` è il `localId` scelto dal mittente: uguale sui due lati (deduplicazione, import).
- Testo: massimo **16 000** caratteri; ciphertext massimo **65 536** byte.
- Anteprime (`thumb`): JPEG di massimo **320 px** sul lato lungo e **24 KB**, solo per `media` `"image"` o
  `"video"`; un'anteprima non valida si scarta senza scartare il messaggio.
- Insidia di `JSONEncoder`: per default scrive `/` come `\/`. Usa `.withoutEscapingSlashes`. Le date vanno scritte a
  mano (sezione 7.1).

---

## 7. Dati persistenti

### 7.1 Convenzioni JSON (System.Text.Json di .NET)

- Nomi **camelCase**; campi sconosciuti ignorati in lettura.
- `byte[]` → Base64 **standard** con padding (non URL-safe).
- `Guid` → testo "D" minuscolo con trattini; in lettura accetta anche "N" e "B" (graffe), maiuscolo o minuscolo.
- Date: in scrittura UTC con millisecondi e `Z` (`2026-12-08T15:30:05.123Z`); in lettura da 0 a 7 cifre
  decimali, con offset o senza (senza offset = UTC). `ISO8601DateFormatter` da solo non basta: scrivi un parser
  tollerante e testalo con questi casi.
- Enum: dipende dal campo (header PQXDH numero; stati della chat per nome, vedi `ChatModels.kt`).
- Gli interi .NET `long` (`vaultVersion`) possono superare 2^53: decodificali come `Int64`.

### 7.2 Vault (`UserKeyPayload`)

- Cifrato con AES-GCM (chiave Argon2id della password, nessun AD); il server conserva il blob
  (`encryptedKeyPayload`) e il sale (`payloadSalt`). Vettore: `vault` (password, sale, blob, JSON in chiaro).
- Campi: `version`, `x25519IdentityPublicKey`, `x25519IdentityPrivateKey`, `ed25519IdentityPublicKey`,
  `ed25519IdentityPrivateKey` (64 byte libsodium), `signedPreKey`, `previousSignedPreKeys`, `nextSignedPreKeyId`,
  `oneTimePreKeys`, `nextOneTimePreKeyId`, `trustedContacts`, `kemOneTimePreKeys`, `kemLastResortPreKey`,
  `previousKemLastResortPreKeys`, `nextKemPreKeyId`. Dettagli dei sotto-oggetti in `Vault.kt`.
- **I campi sconosciuti vanno conservati** e riscritti identici: un client più nuovo potrebbe averne aggiunti.
  Con `Codable` questo non avviene da solo: decodifica in un dizionario JSON grezzo, estrai i campi noti, rimetti gli
  altri al salvataggio (test: un vault con un campo inventato sopravvive a un salvataggio).
- Salvataggio con versione (`PUT api/auth/vault` con `expectedVaultVersion`). Se un altro dispositivo ha salvato
  prima, il server risponde **409** con il vault attuale: si decifra, si fonde (`VaultMerger`: contatti per nome,
  vince il più recente; prekey valide di entrambi tranne quelle consumate qui; contatori al massimo) e si riprova,
  fino a 5 volte. Se l'identità del server è diversa, il vault remoto sostituisce quello locale.

### 7.3 Prekey (`PreKeyManager`)

Ad ogni accesso e quando il server segnala `PreKeysLow`:

| Elemento | Regola |
| --- | --- |
| Signed prekey (X25519) | ruota ogni **48 h**, o se il server non ce l'ha, o se manca la firma ML-DSA; le vecchie restano **25 h** per i messaggi in viaggio |
| OPK X25519 | ricarica quando sul server ne restano **≤ 25**, fino a **50** (min 25, max 100 per caricamento) |
| KEM monouso | come sopra (≤ 25 → 50) |
| KEM last-resort | ruota ogni **48 h**; le ritirate restano **7 giorni** |
| Firme | SPK e ogni chiave KEM con Ed25519 **e** ML-DSA-65 |
| Reset KEM | se server e vault non coincidono, o ci sono chiavi KEM senza firma ML-DSA: nuove chiavi con id da un valore casuale alto (≥ 1 000 000) |

Se le OPK del server non coincidono con quelle del vault, si ripubblica l'identità (`api/prekeys/recover-bundle`)
senza disturbare l'utente.

### 7.4 Archivio locale della chat (`.noxchat`)

Mai caricato sul server; stesso formato del desktop e di Android (export/import tra piattaforme).

```
"NOXCHAT1"(8) ‖ versione(1 byte = 1) ‖ StoreId(16 casuali)
‖ int32LE(n) ‖ AES-GCM(StoreKey, "NOX-CHAT-KEYCHECK", AD = StoreId)
‖ record*:  int32LE(n) ‖ AES-GCM(StoreKey, JSON del record, AD = StoreId ‖ int64LE(sequenza))
StoreKey = HKDF(chiave Argon2id del vault, "NOX-LOCAL-CHAT-STORE-V1", 32)
```

- Journal append-only: un ultimo record troncato si scarta; quando la maggior parte dei record è superata il file
  si riscrive (compattazione) e si sostituisce in modo atomico. Record massimo 16 MiB. Tipi di record (`t`): `conv`,
  `msg`, `status`, `read`, `del`, `clear`, `seen`. Leggi `ChatStore.kt` per numerazione delle sequenze e
  compattazione: va replicata esattamente.
- Percorso: `Application Support/<host[_porta]>/<username minuscolo>.noxchat`, escluso dal backup iCloud
  (`isExcludedFromBackup`), protezione file `completeUntilFirstUserAuthentication` (con `complete` le ricezioni in
  background fallirebbero a telefono bloccato).
- Archivio illeggibile (altra password, file rovinato): spostarlo in `<nome>.old-<aaaammgg-hhmmss>.noxchat` e
  dirlo all'utente, come Android.

### 7.5 Impostazioni del dispositivo

Tema (Sistema / Notte / Carta), lingua (italiano predefinito, inglese), notifiche, anteprima nelle notifiche, blocco
dell'app, password salvata, ultimo server e utente. In `UserDefaults`, tranne la password (Keychain, sezione 11.1).
Il vault sul server contiene solo chiavi e contatti, non le preferenze.

---

## 8. Server: API HTTP e tempo reale

### 8.1 Indirizzo del server

`https://host[:porta]` o `http://…` senza `/` finale, senza utente/password, query o frammento
(`ApiClient.normalizeServerUrl`). Il server di default di NOX ascolta in **HTTP sulla rete locale**: deve funzionare
(sezione 11.2), con l'avviso già previsto nella schermata di accesso. La chat richiede un server NOX ≥ 5.0.

### 8.2 Rotte (JSON, `Authorization: Bearer <jwt>` salvo dove indicato)

| Metodo e rotta | Uso |
| --- | --- |
| `GET api/health` (anonima) | controllo del server |
| `POST api/auth/username-exists` (anonima) | `{username}` → `true/false`; decide accesso o registrazione |
| `POST api/auth/login` (anonima) | `{username, password}` → `jwt, payloadSalt, encryptedKeyPayload, x25519PublicKey, ed25519PublicKey, vaultVersion` |
| `POST api/auth/register` (anonima) | `username, password, payloadSalt, encryptedKeyPayload, x25519PublicKey, ed25519PublicKey, mlDsaPublicKey` |
| `GET api/auth/me` | stato dell'account |
| `PUT api/auth/vault` | `{encryptedKeyPayload, expectedVaultVersion}`; 409 = conflitto con vault attuale |
| `GET api/prekeys/status` | conteggi e id delle prekey sul server |
| `POST api/prekeys/signed`, `POST api/prekeys/one-time`, `POST api/prekeys/kem/one-time` | caricamenti |
| `PUT api/prekeys/kem/last-resort`, `PUT api/prekeys/kem/reset`, `PUT api/prekeys/mldsa-identity`, `PUT api/prekeys/recover-bundle` | manutenzione delle chiavi |
| `GET api/users/{username}/prekey-bundle?pq=true&mldsa=true` | bundle del destinatario (consuma una OPK e una KEM monouso) |
| `POST api/messages` | `{recipientUsername, header (Base64), ciphertext (Base64)}` |
| `GET api/messages/pending?limit=100` | casella in arrivo |
| `POST api/messages/ack` | `{messageIds}`: solo **dopo** aver salvato archivio e vault |
| `POST api/transfers` | crea un trasferimento: `recipientUsername, x3dhHeader (header PQXDH), files[{fileIndex, fileHeader, ciphertextLength}], isChatAttachment` |
| `POST api/transfers/{id}/files/{fileId}/content` | caricamento in streaming (`application/octet-stream`) |
| `GET api/transfers/inbox`, `GET api/transfers/{id}`, `GET …/files/{fileId}/content` | ricezione |
| `POST api/transfers/{id}/downloaded`, `POST api/transfers/{id}/tampered` | completamento e segnalazione di manomissione |

Tutti i campi delle risposte hanno un valore predefinito: un campo assente (server più vecchio) diventa il default,
non un errore. Gli errori del server hanno testi propri: riusa le traduzioni del desktop (`ApiClient.error`,
`translateBadRequest`). Timeout: connessione 15 s, lettura/scrittura 60 s; caricamenti e scaricamenti lunghi senza
timeout complessivo.

### 8.3 Tempo reale (SignalR JSON su WebSocket)

Il server **invia soltanto**; il client non invoca metodi. Protocollo:

```
1. POST {server}/hubs/notifications/negotiate?negotiateVersion=1     (Authorization: Bearer <jwt>)
   ← {"connectionToken":"…","availableTransports":[{"transport":"WebSockets",…}]}
2. WebSocket  ws(s)://{host}/hubs/notifications?id=<connectionToken>&access_token=<jwt>
3. → {"protocol":"json","version":1}␞        ← {}␞   (handshake riuscito)
4. → {"type":6}␞ ogni 15 s (ping); se il server tace per 35 s, la connessione è morta
5. ← {"type":1,"target":"MessageReceived","arguments":[{"messageId":"…"}]}␞
   ← {"type":1,"target":"TransferReceived","arguments":[{"transferId":"…"}]}␞
   ← {"type":1,"target":"PreKeysLow","arguments":[{"x25519Available":3,"kemAvailable":10}]}␞
   ← {"type":7, …}␞ chiusura
```

`␞` è il carattere `0x1E`; un frame può contenere più messaggi. Riconnessione dopo 0, 2, 5, 10 s e poi ogni 30 s,
rileggendo il token a ogni tentativo. `URLSessionWebSocketTask` vuole lo schema `ws`/`wss`: converti `http`→`ws` e
`https`→`wss` (Android non ne aveva bisogno, OkHttp lo fa da sé).

### 8.4 Sessione (`ChatSession`)

- Mentre il tempo reale è giù: **polling ogni 30 s** di `api/messages/pending`.
- Controllo delle chiavi (prekey) ogni **30 min** e su `PreKeysLow`.
- Rinnovo silenzioso del token **5 min prima della scadenza** (campo `exp` del JWT) o dopo un 401, rifacendo il login
  con la password tenuta in memoria; se fallisce (password cambiata, account rimosso) si torna all'accesso.
- All'avvio: i messaggi rimasti "in invio" da una chiusura diventano "non inviato" (con "Riprova"); gli allegati
  scaduti (24 h sul server) diventano "scaduto".

### 8.5 Fiducia nelle identità (la parte più delicata)

| Caso | Comportamento |
| --- | --- |
| Primo messaggio a qualcuno | Si scarica il bundle, si mostra l'impronta V2; l'utente la confronta e digita le ultime 4 cifre; solo allora il contatto entra nel vault e il messaggio parte. |
| Contatto fidato, chiavi identiche | Invio diretto. |
| Contatto fidato, chiavi cambiate | **Nulla viene inviato**; banner "identità cambiata"; i messaggi ricevuti con le nuove chiavi restano nascosti (`Blocked`) finché l'utente verifica e accetta. |
| Qualcuno scrive per primo | Messaggi leggibili, compositore disattivato finché l'impronta non è confrontata. |
| Contatto fidato da NOX 4.x (impronta V1, senza ML-DSA) | Va riconfrontata l'impronta V2. |
| Header con mittente diverso da quello che dice il server | Messaggio scartato. |
| Il proprio nome con chiavi non proprie | Scartato. Messaggi a se stessi ("solo i tuoi dispositivi") sono ammessi. |

Ricezione, nell'ordine (non cambiarlo): scarica i pendenti (100 per volta) → per ognuno verifica mittente e fiducia,
decifra, salva nell'archivio → rimuove dal vault le OPK/KEM monouso usate → **salva il vault una volta per lotto** →
solo allora conferma (`ack`). Se l'app muore a metà, il server riconsegna e la deduplicazione per id evita doppioni.

Allegati in invio: bundle → PQXDH (header = `x3dhHeader`) → metadati e ZKTF per ogni file → `POST api/transfers` →
caricamento di ogni file → messaggio di chat `type: "file"` con `transferId`, nome, dimensione, numero di file e
anteprima.

### 8.6 Regole della password (come il server)

Almeno **12 caratteri**, una maiuscola A-Z, una minuscola a-z, una cifra 0-9, un carattere non alfanumerico. I
mancanti si mostrano nell'ordine del desktop. Robustezza zxcvbn (punteggio 1-4, primi 128 caratteri, con `username`
e `"nox"` come parole note) solo indicativa.

---

## 9. Testi e lingue

- Italiano predefinito, inglese come seconda lingua, **cambio lingua dentro l'app** come su Android (non solo dalle
  Impostazioni di iOS): serve un proprio `Texts` con i cataloghi generati, non solo `String(localized:)`.
- Genera i cataloghi dai `.resx` del desktop (adatta `android/tools/generate_strings.py`) più le chiavi solo mobile
  di `AndroidStrings.kt` (aggiungine di proprie solo per iOS con prefisso chiaro). Segnaposto .NET: `{0}`, `{1}`,
  graffe letterali `{{ }}`.
- Test come `TextKeysTest`: ogni chiave usata nell'app esiste in entrambe le lingue.
- Formati di data e ora come `ChatFormat`: bolla `HH:mm`; elenco: ora se oggi, "Ieri", giorno della settimana
  abbreviato se negli ultimi 7 giorni, altrimenti `dd/MM/yy`; separatori "Oggi", "Ieri", "Lunedì 12 novembre"
  (anno solo se diverso). Dimensioni dei file in base 1024 con una cifra decimale ("822,3 KB").

---

## 10. Design: coerente con Android, nativo su iOS

Principio: **stessa identità visiva, comportamenti iOS**. Colori, caratteri, bolle, avatar, aurora, gufo, blocco
dell'impronta e microanimazioni come su Android; navigazione a pila con swipe indietro, fogli nativi, menu
contestuali, Face ID, barra a schede del sistema (su iOS 26+ è già una pillola flottante in Liquid Glass,
quindi è coerente con la pillola Android senza imitarla a mano). Guarda gli screenshot in
`android/docs/screenshots/` prima di disegnare ogni schermata.

### 10.1 Palette

| Ruolo | Notte (scuro) | Carta (chiaro) |
| --- | --- | --- |
| background | `#090C11` | `#F4F0E8` |
| surface | `#10151C` | `#FBF9F4` |
| surfaceContainerLow / Container / High / Highest | `#0D1218` / `#151B24` / `#1B2230` / `#222B3A` | `#F7F3EC` / `#EFEAE0` / `#E8E2D6` / `#E0D9CB` |
| outline / outlineVariant | `#2A3342` / `#1F2733` | `#D9D2C4` / `#E6E0D4` |
| onSurface / onSurfaceVariant / faint | `#E8EDF5` / `#93A0B4` / `#5F6B7E` | `#1B2420` / `#5E6A63` / `#8E978F` |
| primary / onPrimary | **`#4ADE9A`** / `#032015` | `#1F9A63` / `#FFFFFF` |
| primaryContainer / on | `#0F3B2A` / `#9AF5C8` | `#CDEFDD` / `#0B3F27` |
| secondary (indaco) / container | `#8B9CFF` / `#1E2550` | `#4F5BD5` / `#DDE1FF` |
| tertiary (ambra, avvisi) / container | `#FFC46B` / `#3A2A10` | `#B7791F` / `#FBE7C6` |
| error / container | `#FF6B7A` / `#3D1118` | `#D93A4B` / `#FFDDE0` |
| bolla in uscita (gradiente) | `#34D399` → `#14B8A6`, testo `#04130D`, meta 70 % | `#1FA46A` → `#148A74`, testo bianco, meta 80 % |
| bolla in arrivo / bordo / testo | `#171E28` / `#222B38` / `#E8EDF5` | `#FFFFFF` / `#E6E0D4` / `#1B2420` |
| aurora (con alfa) | menta `#34D399` 18 %, indaco `#6366F1` 16 %, teal `#14B8A6` 12 % | menta 16 %, indaco 12 %, ambra `#F59E0B` 14 % |
| scrim | `#050709` 70 % | `#211A10` 40 % |
| robustezza password | `#F56E7A`, `#F0AD4E`, `#D4D15F`, `#40D977` | `#E04F5F`, `#E0962E`, `#B5B23A`, `#27B865` |

Valori completi e nomi esatti in `ui/theme/Color.kt`. Colori degli avatar (8, scelti da SHA-256 di impronta + `|` +
username minuscolo, primo byte modulo 8, così un contatto ha lo stesso colore su ogni dispositivo):
`#2F7D62 #3D6FB6 #8A5CC2 #B4693A #A8486A #3C8A99 #7A8B33 #5967C9` (`ChatFormat.avatarColor`).
Material You di Android non ha equivalente su iOS: l'opzione "colori del dispositivo" non c'è.

### 10.2 Tipografia

Manrope (variabile, 200-800) per l'interfaccia, JetBrains Mono (variabile) per impronte e codici; i file sono in
`android/app/src/main/res/font/` (licenza SIL OFL 1.1, da citare nelle licenze). Registra i font in `UIAppFonts`.
Insidia nota da Android: **l'istanza predefinita del file variabile è la più leggera** (200); controlla negli
screenshot che ogni peso venga davvero applicato.

| Stile | pt | interlinea | peso | tracking (em) |
| --- | --- | --- | --- | --- |
| displayLarge / Medium / Small | 48 / 40 / 34 | 54 / 46 / 40 | 800 | −0,03 / −0,03 / −0,025 |
| headlineLarge / Medium / Small | 30 / 26 / 22 | 36 / 32 / 28 | 800 / 700 / 700 | −0,02 / −0,02 / −0,015 |
| titleLarge / Medium / Small | 20 / 16 / 14 | 26 / 22 / 20 | 700 | −0,01 / −0,005 / 0 |
| bodyLarge / Medium / Small | 16 / 14 / 12 | 23 / 20 / 16 | 500 | 0 / 0 / 0,005 |
| labelLarge / Medium / Small | 15 / 12 / 11 | 20 / 16 / 14 | 700 | 0 / 0,02 / 0,04 |
| impronta | JetBrains Mono 15 | 22 | 600 | 0,06 |
| cifre del codice | JetBrains Mono 26 | 30 | 700 | 0 |

In SwiftUI il tracking in em si converte in punti: `tracking = em × dimensione` (es. −0,03 × 48 = −1,44 pt). Usa
`Font.custom(_:size:relativeTo:)` perché i testi seguano il Dynamic Type.

### 10.3 Forme

Angoli 8 / 12 / 18 / 24 / 32 pt (extraSmall → extraLarge). Bolle: raggio **22**, angolo "unito" **8** tra bolle
consecutive dello stesso mittente, "coda" **6** sull'ultima del gruppo dal lato del mittente
(`BubbleShapes`): in SwiftUI `UnevenRoundedRectangle`. Gradiente della bolla in uscita in diagonale (da
`topLeading` a `bottomTrailing`).

### 10.4 Movimento

Su Android le molle sono `spring(dampingRatio ζ, stiffness k)` con massa 1. In SwiftUI usa
`.spring(response:dampingFraction:)` con `response = 2π / √k` (periodo dell'oscillatore non smorzato) e
`dampingFraction = ζ`:

| Nome | Compose | SwiftUI |
| --- | --- | --- |
| bouncy (pressione, badge) | ζ 0,72, k 420 | `.spring(response: 0.307, dampingFraction: 0.72)` |
| smooth (layout) | ζ 0,90, k 380 | `.spring(response: 0.322, dampingFraction: 0.90)` |
| gentle | ζ 1,0, k 200 | `.spring(response: 0.444, dampingFraction: 1.0)` |
| offset / size | ζ 0,86 / 0,90, k 380 / 420 | response 0.322 / 0.307 |

Esempio di verifica: k = 420 → √420 ≈ 20,49 rad/s → 2π / 20,49 ≈ 0,307 s.

Curve a tempo: Emphasized `(0.2, 0, 0, 1)`, EmphasizedDecelerate `(0.05, 0.7, 0.1, 1)` per gli ingressi,
EmphasizedAccelerate `(0.3, 0, 0.8, 0.15)` per le uscite → `.timingCurve(…, duration:)`; durate 160 / 320 / 480 ms.

Dettagli che fanno la differenza:
- Ogni superficie toccabile si rimpicciolisce alla pressione con la molla bouncy (0,96-0,97; elementi della barra
  0,92).
- **Aurora**: sfondo con tre bagliori radiali (menta in alto a sinistra, indaco a destra, teal in basso) che derivano
  lentamente su un ciclo di **28 s** (posizioni in `Aurora.kt`); intensità 1 nell'accesso, ridotta dietro gli
  elenchi. `TimelineView(.animation)` + `Canvas`; ferma la deriva con "Riduci movimento".
- Transizione condivisa dell'avatar dall'elenco alla conversazione (`matchedGeometryEffect` o la transizione zoom di
  `NavigationStack`).
- Pulsanti che passano a "caricamento" con dissolvenza e scala 0,8; puntini di caricamento animati.
- Inserimento delle 4 cifre dell'impronta con vibrazione (`sensoryFeedback`) su errore e successo.
- Nuove bolle che entrano dal basso con la molla smooth; il contatore "Nuovi messaggi · N" come divisore in primary.

### 10.5 Componenti

| Componente | Specifica (Android di riferimento) |
| --- | --- |
| Avatar | cerchio con iniziali (`ChatFormat.initials`), colore 10.1, 52 pt nell'elenco, distintivo in basso a destra: spunta verde se verificato, triangolo ambra se serve attenzione |
| Riga della chat | nome in grassetto, ora in primary se ci sono non letti, anteprima su una riga ("Tu: …" per i propri, 📎 per gli allegati), badge menta con il numero |
| Bolla | ora **dentro** la bolla in basso a destra (sulla stessa riga dell'ultima riga di testo se c'è spazio), spunta "inviato", orologio "in invio", triangolo rosso + pillola "Riprova" se non inviato |
| Allegato | immagine o video con anteprima e anello di progresso; documenti con icona per tipo (pdf, immagine, video, musica, archivio, tabella, codice, testo, file) in un quadrato arrotondato 46 pt, nome, "822,3 KB · 09:12", pulsante di download circolare |
| Separatore del giorno | pillola centrata "Oggi" |
| Banner | verifica richiesta, identità cambiata (ambra/rosso), server senza chat |
| Blocco impronta | 4 righe da 4 gruppi in JetBrains Mono su card, pulsante copia |
| Campo di testo | riempito, angoli 18, icona a sinistra, mostra/nascondi password |
| Compositore | campo arrotondato "Scrivi un messaggio", graffetta a sinistra (foto o documenti), pulsante invio circolare che si accende quando c'è testo |
| Misuratore password | 4 segmenti con i colori 10.1 e l'elenco dei requisiti mancanti |
| Titolo dell'elenco | "Chat" grande, sotto un punto verde e "Cifrato end-to-end · PQXDH + ML-DSA" (punto acceso quando il tempo reale è connesso) |

Icone: **Lucide** (licenza ISC) come desktop e Android, in SVG nel catalogo degli asset come immagini template
("Preserve Vector Data"). Set usato su Android: arrow-down, arrow-left, arrow-right, at-sign, atom, badge-check,
bell, camera, check, check-check, chevron-right, circle, circle-check, clock-3, copy, download, ellipsis-vertical,
external-link, eye, eye-off, file, file-archive, file-code, file-text, file-type, film, fingerprint-pattern,
folder-down, globe, history, hourglass, image, inbox, info, key-round, key-square, languages, lock-keyhole,
lock-keyhole-open, log-out, message-circle, message-square-plus, moon, music, palette, paperclip, plus, refresh-cw,
rotate-cw, scan-face, search, send-horizontal, server, settings, share-2, sheet, shield, shield-alert, shield-check,
smartphone, sparkles, sun, sun-moon, trash-2, triangle-alert, upload, user-round, user-round-plus, user-round-x,
users-round, wand-sparkles, wifi-off, x. Logo: gufo `nox_owl.png` (occhi e becco riempiti di blu notte).

### 10.6 Schermate (stesse di Android, screenshot `01`-`13`)

1. **Accesso a passi**: server → nome utente → accesso o registrazione (scelto da `username-exists`), con avviso se
   il server è in HTTP, misuratore e regole della password in registrazione.
2. **Sblocco** con Face ID / Touch ID quando la password è salvata; schermata "sblocco in corso" mentre gira
   Argon2id.
3. **Identità del vault diversa da quella del server**: due impronte e tre scelte (annulla, ripristina dal vault,
   crea nuova identità).
4. **Archivio illeggibile**: spiegazione e file messo da parte.
5. **Elenco chat** con ricerca, badge, stato vuoto, pulsante "nuova chat" (dialogo con nome utente → verifica
   impronta).
6. **Conversazione**: barra con avatar, nome e "Verificato", pulsante impronta, menu (verifica, esporta, svuota,
   archivia); bolle raggruppate; allegati; "Nuovi messaggi"; banner; compositore.
7. **Verifica delle impronte** (inserimento delle ultime 4 cifre).
8. **Contatti** (fidati, con stato post-quantistico).
9. **Impostazioni**: tema, lingua, notifiche e anteprima, aggiornamento in background (sezione 11.3), blocco
   dell'app, password salvata, esporta/importa archivio `.noxchat`, licenze, esci.
10. **Blocco dell'app** dopo **2 minuti** in background.

---

## 11. Piattaforma iOS

### 11.1 Password salvata e Face ID

- Password nel **Keychain** con `SecAccessControlCreateWithFlags(…, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly,
  .biometryCurrentSet, …)`: se l'utente aggiunge un volto o un dito, l'elemento si invalida (come la chiave del
  Keystore legata alla biometria su Android). `NSFaceIDUsageDescription` in `Info.plist`.
- Mai salvare la chiave Argon2id o il vault in chiaro sul dispositivo; la password resta in memoria solo per il
  rinnovo del token, e si cancella all'uscita.

### 11.2 Rete locale e HTTP in chiaro

- App Transport Security blocca l'HTTP per default. Per i server in rete locale serve
  `NSAppTransportSecurity → NSAllowsLocalNetworking = YES`; per un server HTTP raggiungibile con un nome pubblico
  servirebbe `NSAllowsArbitraryLoads`, che va motivato in revisione App Store. Decidilo con Gabriele, e intanto
  mostra l'avviso HTTP come Android.
- Su iOS collegarsi a un indirizzo della rete locale fa comparire il permesso **"Rete locale"**:
  `NSLocalNetworkUsageDescription` obbligatoria, e un messaggio chiaro se l'utente lo nega (altrimenti sembra un
  server spento).
- Certificati autofirmati: iOS si fida di una CA installata dall'utente solo dopo averla abilitata in
  Impostazioni → Generali → Info → Impostazioni certificati. Non disattivare mai la validazione TLS nel codice.

### 11.3 Background: differenza vera rispetto ad Android

Android ha un servizio in primo piano facoltativo che tiene aperto il tempo reale. **iOS non lo permette**: a app
sospesa la WebSocket muore. Quindi:

- App aperta: tempo reale + polling di riserva, come Android.
- App in background: `BGAppRefreshTask` per scaricare i pendenti e mostrare notifiche locali. Il sistema decide
  quando eseguirlo (non è garantito né periodico): dillo onestamente nelle impostazioni.
- Notifiche immediate ad app chiusa richiederebbero **APNs**, cioè una modifica al server (che oggi non invia push)
  e una Notification Service Extension per decifrare sul dispositivo. È fuori dal perimetro: proponilo a Gabriele
  come passo separato, non farlo di tua iniziativa.
- Un invio in corso quando l'app va in background: proteggilo con `beginBackgroundTask`; i caricamenti grandi con
  una `URLSession` in background.

### 11.4 Notifiche

`UNUserNotificationCenter`, permesso chiesto una volta dopo il primo accesso, `threadIdentifier` per conversazione,
anteprima nascondibile (solo "Nuovo messaggio da …"), tocco che apre la conversazione.

### 11.5 File e foto

- Scelta: `PhotosPicker` (nessun permesso per leggere) e `.fileImporter` per i documenti; più file in un messaggio.
- Anteprime: immagini con ImageIO (`CGImageSourceCreateThumbnailAtIndex`), video con `AVAssetImageGenerator`;
  HEIC convertito in JPEG per l'anteprima (320 px, ≤ 24 KB, abbassando la qualità finché ci sta).
- Salvataggio: `.fileExporter` / cartella dell'app visibile in File (`UIFileSharingEnabled` e
  `LSSupportsOpeningDocumentsInPlace`), foto nella libreria con permesso di sola aggiunta
  (`NSPhotoLibraryAddUsageDescription`).
- "Condividi con NOX" da altre app: Share Extension con App Group. È un passo successivo (dopo che l'app è
  completa), da segnare nel diario.

### 11.6 Blocco e privacy

Blocco dopo 2 minuti in background (`scenePhase`), Face ID per sbloccare. Copertura con il gufo quando l'app non è
attiva, così lo screenshot del selettore delle app non mostra i messaggi.

---

## 12. Insidie già incontrate (non ripeterle)

| Insidia | Cosa è successo / cosa fare |
| --- | --- |
| Chiamate anonime | Su Android il controllo del server e del nome utente chiedevano un accesso già fatto: l'app non poteva entrare. `api/health`, `username-exists`, `login`, `register` sono **anonime**. |
| Rete sul thread principale | Su Android leggere o chiudere una risposta HTTP sul thread principale bloccava l'app. Su iOS: nessun I/O o crittografia sul `MainActor`; un test che lo sorvegli. |
| Tastiera sopra l'ultimo messaggio | Su Android un messaggio inviato con la tastiera aperta finiva sotto la tastiera (la barra in basso era misurata senza tastiera). Su iOS: il test UI deve esigere la nuova bolla **sopra** la tastiera (frame della bolla vs frame della tastiera). |
| Testi che escono dai bottoni | Sul sito le didascalie lunghe sforavano: prova con l'inglese, Dynamic Type grande e iPhone piccolo. |
| HTTP in chiaro | Su Android l'HTTP era bloccato per default e il server locale non si raggiungeva. Su iOS vale lo stesso (ATS + rete locale, 11.2). |
| Argon2id "Interactive" | Vedi 6.4: 4 / 32 MiB, non le costanti Argon2id di libsodium. |
| AES-GCM | Layout `nonce ‖ tag ‖ ciphertext`, non `combined` di CryptoKit. |
| UUID maiuscoli | Le etichette HKDF dei file vogliono il Guid "N" minuscolo. |
| Slicing di `Data` | Gli indici non partono da 0. |
| `JSONEncoder` | Escapa `/`, date e UUID nel formato sbagliato: configura tutto e testalo contro gli esempi del desktop (`ChatFormatsTest`). |
| AD dell'header | Usa i byte ricevuti, mai un header riserializzato. |
| Conferma prima del salvataggio | `ack` solo dopo archivio e vault salvati, altrimenti si perdono messaggi o chiavi. |
| Vecchia app con stesso id | Su Android la vecchia app MAUI aveva lo stesso id e un'altra firma. Su iOS non c'è un'app precedente: scegli il bundle id con Gabriele (proposta: `com.gabrielechi.nox`) e non cambiarlo più. |

---

## 13. Test

### 13.1 Vettori (passo 1, nel pacchetto `NoxCore`)

Copia i due file JSON in `ios/NoxCore/Tests/NoxCoreTests/Resources/vectors/` e replica `CryptoVectorsTest`: X25519,
Ed25519 (firma identica), Argon2id, AES-GCM (apertura del blob del desktop e round-trip), HKDF, chiavi dei file,
impronte (`formatted32`, `formatted16`), X3DH con e senza OPK (header e root key del desktop), vault del desktop
(decifra `blob` con `password` e `salt` e ottieni esattamente `json`), metadati dei file (`metadata`), ZKTF
(round-trip e manomissione; il file `zktf-vector.bin` citato dal vettore `zktf` non è nel repository, ma il
vettore dà chiave, lunghezza 1 572 864 e SHA-256 del contenuto se Gabriele lo fornisce), ML-KEM (pubblica dal seme,
decapsulamento), ML-DSA (pubblica dal seme Ed25519, firma valida con contesto).

### 13.2 End-to-end con un server finto

Replica gli scenari di `ChatEndToEndTest` (registrazione, password errata, primo contatto e verifica, allegati da 2
MB in due file, allegato manomesso, riconsegna dopo un crash, chiavi cambiate con messaggi trattenuti, identità del
server diversa dal vault, archivio dopo riavvio, vault salvato da due dispositivi) con un server in memoria dietro
un `URLProtocol` personalizzato. Più `RealtimeClientTest` (hub simulato) e `ChatFormatsTest` (JSON compatibile).

### 13.3 Interop con il server vero e con il client desktop vero (obbligatoria)

Sul runner macOS (serve .NET 10, `actions/setup-dotnet`):

```bash
android/interop/start-server.sh 5080 "$RUNNER_TEMP/nox-interop"     # server NOX di src/Server su 127.0.0.1:5080
dotnet build android/interop/DesktopPeer -c Release -o "$RUNNER_TEMP/desktop-peer"
# DesktopPeer usa src/Client.Core, cioè il codice di chat di Windows e macOS:
#   DesktopPeer register  <server> <utente> <cartella>
#   DesktopPeer trust     <server> <utente> <cartella> <altro>         nuova chat, impronta confermata
#   DesktopPeer accept    <server> <utente> <cartella> <altro>         primo contatto accettato
#   DesktopPeer send-text <server> <utente> <cartella> <altro> b64:<testo in Base64 UTF-8>
#   DesktopPeer send-file <server> <utente> <cartella> <altro> <percorso>
#   DesktopPeer receive   <server> <utente> <cartella> <altro>         pendenti, poi la conversazione in JSON
#   DesktopPeer download  <server> <utente> <cartella> <localId> <cartella di uscita>   (con SHA-256 dei file)
```

Test da scrivere (come `RealServerInteropTest` e `DesktopInteropTest` di Android), attivi solo se le variabili
d'ambiente `NOX_SERVER` e `NOX_DESKTOP_PEER` sono impostate:
- due utenti iOS: registrazione, messaggi nei due sensi, allegati da 3 MB in due file, segnale SignalR;
- iOS ↔ desktop: **stessa impronta sui due lati**, primo messaggio in entrambe le direzioni con verifica del primo
  contatto, emoji e caratteri speciali, allegati nei due sensi con **SHA-256 identici**;
- facoltativo ma utile: un archivio `.noxchat` scritto da Android/desktop che si apre su iOS.

### 13.4 Interfaccia

- **Snapshot** (swift-snapshot-testing): le 13 schermate di 10.6 in Notte e Carta, con dati di esempio come
  `Samples.kt` (giulia, marco.rossi, elena_b…). Copie in `ios/docs/screenshots/`. Rivedi il design guardandole,
  affiancate a quelle Android.
- **XCUITest sul simulatore contro il server vero**: primo avvio → server → nuovo account → nuova chat con se
  stessi → invio → la bolla è visibile e sopra la tastiera → torna all'elenco → riapri la conversazione. Il
  simulatore iOS condivide la rete del Mac: il server è `http://127.0.0.1:5080` (su Android era `10.0.2.2`).
  Salva uno screenshot per passo come artefatto: su Android sono stati quelli a trovare il bug della tastiera.

---

## 14. CI: `.github/workflows/ios.yml`

- Trigger: `push` sul branch `ios` (e sotto-branch) con `paths: ["ios/**", "src/Server/**", "src/Shared/**",
  "src/Client.Core/**", "src/CryptoEngine/**", "android/interop/**", ".github/workflows/ios.yml"]`, più
  `workflow_dispatch`.
- `runs-on: xcode-27` (verifica l'etichetta prima; scegli il simulatore con `xcrun simctl list devices available`
  invece di scrivere a mano un modello che domani non c'è più).
- Passi: checkout → `brew install xcodegen` → `xcodegen` in `ios/` → test di `NoxCore` → server + DesktopPeer →
  test di interop → test di snapshot → XCUITest → build per simulatore con `CODE_SIGNING_ALLOWED=NO`.
- Artefatti: `nox-ios-test-results` (`.xcresult`), `nox-ios-screenshots`, `nox-ios-simulator-app`. **Nessun tag,
  nessuna release, nessuna firma** finché Gabriele non decide la distribuzione.
- `concurrency` per annullare le esecuzioni superate. I minuti macOS costano più di quelli Linux: niente job
  ridondanti, cache di SwiftPM.

---

## 15. Piano di lavoro a passi

Ogni passo: branch `ios`, commit piccoli con l'identità di 2, test verdi in CI, voce nel diario.

| Passo | Contenuto | Fatto quando |
| --- | --- | --- |
| 0. Scheletro | `ios/` con `project.yml`, pacchetto `NoxCore`, app vuota con tema e font, `ios.yml` | La CI compila e lancia un test vuoto su `xcode-27` |
| 1. Crittografia | Sezione 6 completa | Tutti i vettori di 13.1 verdi (su Linux con swift-crypto dove possibile, sempre sul runner) |
| 2. Protocollo | API, vault, prekey, chat, allegati, archivio, tempo reale, sessione, account (sezioni 7-8) | 13.2 verde e **13.3 verde contro server e desktop veri** |
| 3. Interfaccia | Design system e le 13 schermate (sezione 10) | Snapshot Notte/Carta rivisti accanto a quelli Android |
| 4. Piattaforma | Keychain/Face ID, ATS/rete locale, notifiche, refresh in background, file e foto, blocco (sezione 11) | Prova manuale descritta nel diario + test dove possibile |
| 5. Prova completa | XCUITest di 13.4 in CI | CI tutta verde, screenshot dei passi come artefatto |
| 6. Distribuzione | **Decisione di Gabriele** (sotto) | Solo dopo il suo sì |

### Distribuzione (da decidere con Gabriele, non dall'agente)

Su iPhone non esiste l'equivalente di "scarica l'APK dal sito": un'app si installa da App Store o TestFlight (serve
l'iscrizione a pagamento all'Apple Developer Program), da un marketplace alternativo dove la legge lo consente
(es. UE), oppure da Xcode su un Mac con un account gratuito (profilo che scade dopo pochi giorni, solo per prove).
Opzioni da presentare a Gabriele con pro e contro; nessun certificato, profilo o chiave nel repository. Quando c'è un
link pubblico (App Store o TestFlight pubblico), il bottone iOS su noxft.it si aggiunge come quello Android: sorgenti
del sito in `C:\Users\gabri\Desktop\SitoNox` (Next.js, costanti in `src/lib/nox.ts`, testi in `src/lib/strings.ts`,
test con `npm test`), pubblicazione con `scripts/deploy-pages.ps1` sul repo `gabrielechi/noxft.it`, commit con la
stessa identità e senza attribuzioni.

---

## 16. Diario

Una voce per passo, con data, cosa è stato fatto, come è stato verificato (test, numero della run CI), cosa resta.

### 2026-12-08: ambiente di lavoro

- Il codice si scrive nel container cloud (senza toolchain Swift: swift.org bloccato dal proxy) e si compila sul Mac
  di Gabriele (macOS 26.6.2, Xcode 26.2, Swift 6.2.3, SDK e simulatore iOS 26.x, xcodegen 2.49, .NET 10) con una
  sessione Remote Control nella cartella `~/Desktop/iOSNOX`: push sul branch `ios`, pull e `swift test`/`xcodebuild`
  sul Mac, rapporto degli errori.
- Il Mac ha Xcode 26.2, non 27: il target minimo iOS 26 basta (CryptoKit ha già ML-KEM-768 e ML-DSA-65). La CI usa
  l'etichetta `xcode-27` (verificata sul changelog di GitHub del 2026-10-16).

### 2026-12-08: passo 1, crittografia

- Pacchetto `ios/NoxCore` (Swift 6.2, modalità di linguaggio 6, iOS 26 / macOS 26). CryptoKit per AES-GCM (layout
  `nonce ‖ tag ‖ ct` ricomposto a mano), HKDF senza sale, X25519, ML-KEM-768 (seme `d ‖ z` di 64 byte), ML-DSA-65
  (seme da HKDF del seme Ed25519, contesto `NOX-MLDSA-V1`); `swift-sodium` (Clibsodium, fissato al commit
  19d6edbb) per Argon2id 4/32 MiB e Ed25519 deterministico.
- Le firme ML-DSA di CryptoKit sono "hedged" (non deterministiche): accettato, perché nessun client confronta i byte
  di una firma, li verifica soltanto (controllato in `src/` e in `android/`).
- Verifica: 31/31 test verdi sul Mac (vettori del desktop e FIPS, PQXDH, JSON).

### 2026-12-08: passo 2, protocollo

- Porting di `android/core`: `ApiClient` (URLSession async, errori con le chiavi di testo del desktop), DTO, vault
  (`UserKeyPayload` con campi sconosciuti conservati, `VaultSession.edit` rientrante con `AsyncLock` e `@TaskLocal`,
  fusione su 409), `PreKeyManager`, `AccountService`, archivio `.noxchat` (`ChatStore`), allegati ZKTF in streaming
  su file, `ChatService`, `RealtimeClient` (SignalR JSON su `URLSessionWebSocketTask`, ping 15 s, timeout 35 s,
  riconnessione 0/2/5/10/30 s), `ChatSession` (polling 30 s, chiavi ogni 30 min, rinnovo del token 5 min prima).
- Test: server NOX finto su un socket locale vero (Network.framework, HTTP/1.1 + WebSocket RFC 6455 + SignalR), al
  posto di un `URLProtocol`, che non vede il corpo degli upload da file. Scenari di `ChatEndToEndTest`, hub, sessione
  (consegna dal tempo reale, rinnovo silenzioso dopo 401), formati, vault, archivio.
- Verifica sul Mac: 59/59 verdi; interop 6/6 verdi con `NOX_SERVER=http://127.0.0.1:5080` (server di `src/Server`
  da `android/interop/start-server.sh`) e `NOX_DESKTOP_PEER` (DesktopPeer): stessa impronta sui due lati, messaggi
  nei due sensi, allegati con SHA-256 identici, segnale SignalR.

### 2026-12-08: passo 0, scheletro dell'app

- `ios/project.yml` (XcodeGen; `Nox.xcodeproj` e `Info.plist` generati, fuori da git), target `Nox`, `NoxAppTests`,
  `NoxAppUITests`. Tema Notte/Carta (`NoxPalette`), font variabili caricati da URL con l'asse `wght` impostato
  esplicitamente (test sui pesi 200-800), molle con `response = 2π/√k`, aurora a 28 s, icona dal gufo Android.
- `.github/workflows/ios.yml` su `xcode-27`: test di NoxCore + interop (fallisce se gli interop non girano),
  test dell'app sul simulatore, build per simulatore senza firma, solo artefatti.
- Bundle id `com.gabrielechi.nox`, confermato da Gabriele il 2026-12-08 (da non cambiare più).

### 2026-12-08: passo 3, schermate e collegamento a NoxCore

- Le 13 schermate di 10.6 (accesso in 4 passi, elenco chat, conversazione, verifica e nuova chat, contatti,
  impostazioni, blocco) con viste che ricevono uno stato e una struttura di azioni, disegnabili senza rete.
- Screenshot Notte/Carta in `ios/docs/screenshots` (`NoxAppTests/ScreenshotTests`): disegnati in una finestra vera
  del simulatore, perché NavigationStack, barre e liste pigre fuori finestra escono vuote. Al posto di
  swift-snapshot-testing (tolto): sono immagini da guardare, non un confronto di pixel. Rivisti uno per uno.
- Il simulatore iOS 26.3 del Mac non disegna le emoji a colori (nemmeno Safari): nei PNG compaiono come "?".
- Swift 6.2.3 va in crash (IRGen) se un valore `@MainActor (T) -> Void` è passato direttamente come setter di un
  `Binding`: sempre `{ f($0) }`.
- Collegamento: `SessionManager` (sessione per tutto il processo), `AuthModel`, `HomeModel`, `ConversationModel`,
  `VerifyFlow`; password nel Portachiavi con `.biometryCurrentSet` e `ThisDeviceOnly`; robustezza con zxcvbn 4.4.2
  (npm, MIT) in JavaScriptCore, con input utente `[username, "nox"]` come Android; archivio esportato e importato
  dall'app File; tab di sistema (Liquid Glass) con le icone Lucide.
- Prova manuale sul simulatore contro il server vero (`http://127.0.0.1:5080`): registrazione, misuratore,
  messaggio a se stessi, due utenti con verifica delle ultime 4 cifre e banner del primo contatto, uscita e
  sblocco con la password salvata. Il Portachiavi richiede un'app firmata (con `CODE_SIGNING_ALLOWED=NO` dà -34018).

### 2026-12-08: passi 4 e 5 (in corso)

- Notifiche locali (nessun APNs, come Android senza FCM), aggiornamento in background `BGAppRefreshTask`
  (`com.gabrielechi.nox.refresh`), blocco dopo 2 minuti in background con Face ID o codice, copertura col gufo nel
  selettore delle app, PhotosPicker e `fileImporter` per gli allegati, anteprima con Quick Look.
- `NoxAppUITests/FirstRunTests`: primo avvio → server → nuovo account → chat con se stessi → invio → bolla e
  composer sopra la tastiera → elenco → riapertura, con uno screenshot per passo; gira se c'è `NOX_SERVER` (in CI
  `TEST_RUNNER_NOX_SERVER`).
- Decisione di Gabriele (2026-12-08): niente notifiche push APNs per ora, come Android; nessuna modifica al server.
- Verifica sul Mac (82dac33, build firmata, server vero): `FirstRunTests` verde (bolla e composer sopra la tastiera),
  notifiche locali con l'app aperta, blocco dopo 2 minuti con Face ID. Con l'app sospesa sul simulatore non arriva
  nulla finché non torna attiva: atteso senza push.

