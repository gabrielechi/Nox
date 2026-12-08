# NOX per Android: diario di lavoro

Registro del lavoro sull'app Android di NOX (branch `claude/project-thread-smfddk`). Ogni passo aggiunge una voce in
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
| Struttura | `android/` con moduli `:core` (JVM puro), `:ui` (Compose Multiplatform: Android + desktop), `:desktop` (anteprima e screenshot), `:app` (APK) | Il protocollo si testa sulla JVM senza emulatore; le schermate si renderizzano anche senza SDK Android |
| Crittografia | BouncyCastle 1.87 (X25519, Ed25519, Argon2id, HKDF, ML-KEM-768, ML-DSA-65), AES-GCM della piattaforma (JCA) | Stesse primitive del CryptoEngine .NET; AES-GCM hardware su Android |
| Rete | OkHttp 5 + kotlinx.serialization; client SignalR minimale su WebSocket | Nessuna dipendenza da librerie Microsoft per Java |
| Build lunghe | GitHub Actions sul branch (scelta di Gabriele) | L'ambiente cloud non raggiunge `dl.google.com` |
| Release | **Nessun tag e nessuna release** per Android: i tag `v.*` sono riservati a Windows e macOS. Il workflow Android pubblica solo artefatti dell'esecuzione | Richiesta di Gabriele |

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
./gradlew :core:test                       # protocollo e crittografia (solo JVM)
./gradlew -Pnox.android=false :desktop:run # anteprima desktop delle schermate (quando esiste)
./gradlew :app:assembleDebug               # APK (richiede Android SDK e Google Maven)
```

`nox.android=false` esclude il modulo `:app` e il target Android di `:ui` dove l'SDK o Google Maven non sono
disponibili.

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

## Prossimi passi

1. `:core`: DTO e client API, vault (con conservazione dei campi sconosciuti e merge sui conflitti 409), prekey,
   chat (sessione, archivio `.noxchat`), trasferimenti, realtime SignalR.
2. Design system e schermate in `:ui`, anteprima desktop.
3. `:app`: Activity, servizio in primo piano, notifiche, selezione/salvataggio file, condivisione, sblocco biometrico.
4. Workflow GitHub Actions: test, APK di debug come artefatto, interop con il server e il CryptoEngine .NET.
