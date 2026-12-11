<div align="center">

# NOX

**Self-hostable, end-to-end encrypted chat and file transfer with post-quantum key agreement and signatures**

Windows · macOS · Linux · self-hosted server for Windows and Linux

[![CI](https://github.com/gabrielechi/Nox/actions/workflows/ci.yml/badge.svg)](https://github.com/gabrielechi/Nox/actions/workflows/ci.yml)
[![Latest release](https://img.shields.io/github/v/release/gabrielechi/Nox?label=release)](https://github.com/gabrielechi/Nox/releases)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![.NET 10](https://img.shields.io/badge/.NET-10-512BD4.svg)](https://dotnet.microsoft.com/)

[Website](https://noxft.it) · [Releases](https://github.com/gabrielechi/Nox/releases) · [Security policy](SECURITY.md)

<img src="docs/screenshot.png" alt="NOX chat window: a verified conversation with a photo preview and the list of chats" width="720">

</div>

---

NOX is a client–server application for private one-to-one messaging and file exchange. Messages, files and
their previews are encrypted on the sender's device and can be decrypted only on the recipient's device. The
server you run stores and forwards ciphertext: it never holds the keys needed to read it.

NOX started as a thesis prototype and is developed as an academic project. See
[Security model and limitations](#security-model-and-limitations) before relying on it.

## Contents

- [Features](#features)
- [Download and install](#download-and-install)
- [Running your own server](#running-your-own-server)
- [How it works](#how-it-works)
- [Security model and limitations](#security-model-and-limitations)
- [Compatibility](#compatibility)
- [Building from source](#building-from-source)
- [Contributing and security](#contributing-and-security)
- [License](#license)

## Features

- **End-to-end encrypted chat.** One-to-one conversations with text, files, photos and videos. Photos and videos
  show a preview made by the sender and sent *inside* the encrypted message, so the server never sees it.
- **Post-quantum key agreement.** Every message and every file uses **PQXDH**: X25519 combined with
  **ML-KEM-768** (FIPS 203). Content is encrypted with **AES-256-GCM**.
- **Hybrid post-quantum signatures.** Each identity has an Ed25519 key and an **ML-DSA-65** key (FIPS 204).
  Prekeys are signed with both, and NOX accepts them only if both signatures are valid.
- **Identity verification.** Each account has a 64-character fingerprint. You compare it once with your contact
  through another channel. NOX blocks the conversation if the keys change later. Someone who writes to you first
  can be read but not answered until you verify them.
- **History only on your device.** Conversations are stored locally in an encrypted archive tied to your account
  and password. You can export it and import it on another computer. The server keeps a message only until it
  is delivered.
- **Real-time delivery.** Messages arrive instantly through SignalR (WebSockets, with automatic fallbacks).
  System notifications work even with the window closed: NOX keeps running in the notification area on Windows
  and Linux and in the Dock on macOS.
- **Multi-device accounts.** Private keys travel between your devices inside an encrypted vault. The vault is
  protected by a key derived from your password with **Argon2id**.
- **Optional saved password.** The sign-in screen can remember your password, off by default. On Windows this is
  offered only with Windows Hello backed by a TPM 2.0, and every use asks for your PIN, fingerprint or face. On
  macOS the password is kept in the Keychain, on Linux in the system keyring (Secret Service: GNOME Keyring,
  KWallet, KeePassXC…); without a keyring the option is not offered. Signing out keeps it; "Forget the password"
  in Settings removes it.
- **Dark or light theme.** Pick it from the sign-in screen or from Settings: the light theme keeps the mint accent
  on a warm, paper-like background.
- **Self-hostable server.** A single executable for Windows or Linux with one configuration file. It needs no
  .NET installation and no external database.

## Download and install

> [!WARNING]
> The Windows installer and the macOS app are not signed with a paid code-signing certificate. Windows
> SmartScreen or your browser may report them as unrecognised apps. You can continue safely, or
> [build NOX from source](#building-from-source).

| Component | Platform | Version | Download |
| :--- | :--- | :--- | :--- |
| Client | Windows 10/11 (x64) | 5.4 | [`NOX-Setup-5.4.exe`](https://github.com/gabrielechi/Nox/releases/download/v.5.4/NOX-Setup-5.4.exe) |
| Client | macOS (Apple Silicon) | 5.4 | Install script (see below) |
| Client | Linux x64 | from the next release | Install script, `.deb` or AppImage (see below) |
| Server | Linux x64 | 5.0 | [`NOX-Server-linux-x64.zip`](https://github.com/gabrielechi/Nox/releases/download/v.5.0/NOX-Server-linux-x64.zip) |
| Server | Windows x64 | 5.0 | [`NOX-Server-win-x64.zip`](https://github.com/gabrielechi/Nox/releases/download/v.5.0/NOX-Server-win-x64.zip) |

Server 5.0 is the current server release: clients 5.1 to 5.4 changed only the applications, not the protocol. NOX 5.x
clients need a 5.x server: if you run your own server, update it before the clients (see
[Compatibility](#compatibility)).

**Windows.** Run the installer, or install from PowerShell:

```powershell
powershell -c "irm https://raw.githubusercontent.com/gabrielechi/Nox/main/install.ps1 | iex"
```

**macOS.** Open Terminal and run the script. It downloads the newest macOS release, checks its SHA-256
checksum and installs NOX in Applications:

```sh
curl -fsSL https://raw.githubusercontent.com/gabrielechi/Nox/main/install-nox.sh | bash
```

**Linux.** Open a terminal and run the script. It downloads the newest Linux release, checks its SHA-256
checksum and installs NOX for your user only (no root): the application in `~/.local/share/nox`, an entry in the
applications menu and the `nox` command in `~/.local/bin`:

```sh
curl -fsSL https://raw.githubusercontent.com/gabrielechi/Nox/main/install-nox-linux.sh | bash
```

Each release also carries `nox_<version>_amd64.deb` (Debian, Ubuntu and derivatives: installs in `/opt/nox`) and
`NOX-Linux-x64.AppImage` (any distribution: make it executable and run it). NOX for Linux is self-contained and
needs an X11 or XWayland session; on GNOME the tray icon needs the AppIndicator extension (preinstalled on Ubuntu).

NOX checks for new versions at startup and offers to install them (on Linux, the copy installed by the script
updates itself; the `.deb` and the AppImage open the release page).

## Running your own server

1. Download and extract the server package for your system.
2. Edit `appsettings.json` if needed. It is the only configuration file, and every value is documented inside
   it: address and port (default `5000`), optional HTTPS with a `.pfx` certificate, data folder, size limits,
   message retention and rate limits.
3. Start the server:
   - Windows: `Server.exe`
   - Linux: `chmod +x Server && ./Server`
4. In NOX, choose the protocol and type the address the server prints at startup, for example `192.168.1.20:5000`.

On first start the server creates a `data` folder with the SQLite database, the encrypted files waiting to be
downloaded, the sign-in token key and the logs. Back up this folder with the server stopped, and never share
`data/jwt-secret.key`.

**Behind a reverse proxy.** Real-time notifications use WebSockets on `/hubs/notifications`. With nginx, add
this to the `http` block:

```nginx
map $http_upgrade $connection_upgrade { default upgrade; '' close; }
```

Then add this to the `location` that proxies NOX:

```nginx
proxy_http_version 1.1;
proxy_set_header Upgrade $http_upgrade;
proxy_set_header Connection $connection_upgrade;
proxy_read_timeout 120s;
```

Without WebSockets NOX still works: it falls back to Server-Sent Events, long polling and, at worst, a check
every 30 seconds.

Over plain HTTP, passwords travel unencrypted on the network. That is acceptable on a home network, but use
HTTPS anywhere else.

## How it works

### Architecture

The **server** handles accounts, publishes each user's public prekeys and stores ciphertext until it is
delivered. Messages are deleted as soon as the recipient confirms them, and in any case after 30 days. Files
are deleted after download, or after 24 hours. The **clients** do all the cryptography: they generate the keys,
encrypt, decrypt and verify.

```mermaid
sequenceDiagram
    participant A as Alice (NOX)
    participant S as NOX server
    participant B as Bob (NOX)
    A->>S: Request Bob's prekey bundle
    S-->>A: Identity keys, signed prekey, one-time X25519 prekey, signed ML-KEM prekey
    Note over A: Verify Ed25519 + ML-DSA-65 signatures and Bob's trusted fingerprint<br/>PQXDH → message key<br/>AES-256-GCM encryption
    A->>S: Header + ciphertext
    S-->>B: Real-time notification
    B->>S: Fetch pending messages
    S-->>B: Header + ciphertext
    Note over B: PQXDH with own private keys<br/>Authenticated decryption
    B->>S: Delivery confirmation
    Note over S: Ciphertext deleted
```

### Key agreement (PQXDH)

Each account publishes the following keys. The signed prekey and the ML-KEM prekeys carry two signatures, one
with the Ed25519 identity key and one with the ML-DSA-65 identity key. A bundle is used only if both are valid,
so forging a prekey requires breaking **both** Ed25519 and ML-DSA-65.

| Key | Algorithm | Purpose |
| :--- | :--- | :--- |
| Identity key | X25519 + Ed25519 + ML-DSA-65 | Long-term identity; the fingerprint is derived from it |
| Signed prekey | X25519 | Rotated every 48 hours |
| One-time prekeys | X25519 | One per session, deleted after use |
| One-time and last-resort prekeys | ML-KEM-768 | Post-quantum component, one-time when available |

For every message the sender generates an ephemeral key EK_A and combines up to four Diffie–Hellman exchanges
with an ML-KEM-768 encapsulation to Bob's ML-KEM prekey. The shared secret is then derived with HKDF:

```
SK = HKDF( DH(IK_A, SPK_B) ‖ DH(EK_A, IK_B) ‖ DH(EK_A, SPK_B) [‖ DH(EK_A, OPK_B)] ‖ SS_ML-KEM )
```

`DH(EK_A, OPK_B)` is included when a one-time X25519 prekey is available. `SS_ML-KEM` is the secret
encapsulated by Alice and recovered by Bob with his ML-KEM private key.

An attacker would have to break **both** X25519 and ML-KEM-768 to recover the secret. This protects today's
traffic from being recorded now and decrypted later by a quantum computer.

The message key is derived from SK. The message is padded to hide its exact length and encrypted with
AES-256-GCM. The identity keys of both parties (X25519, Ed25519 and ML-DSA-65) and the full header are bound
as associated data.

The ML-DSA-65 identity key is derived deterministically from the Ed25519 identity key, so an account keeps the
same identity on every device and after a vault recovery.

Files use the same agreement: the root key produces a separate key for the content and for the metadata of
each file. The content is encrypted in authenticated chunks, so a modified byte is detected and the file is
discarded.

### Trust and verification

NOX authenticates long-term identity keys with fingerprint verification. The fingerprint is a SHA-256 hash of
the username and of the X25519, Ed25519 and ML-DSA-65 identity keys.

- **When you start a chat**, NOX shows the contact's fingerprint inside the conversation, in place of the message
  box. Compare it through a channel you already trust, such as in person or by phone, and type its last 4
  characters as your contact reads them out. Once confirmed, the contact is saved as trusted.
- **When someone writes to you first**, their messages are shown, but they are not added to your trusted
  contacts. You cannot reply until you verify their fingerprint.
- **If a contact's keys change**, for example after a reinstall or a key substitution by an attacker, NOX holds
  the new messages and asks you to verify again before showing them.

This prevents key-substitution and man-in-the-middle attacks, provided the fingerprint is compared over an
authentic channel.

NOX 5.0 introduced a new fingerprint that includes the ML-DSA-65 key. After updating, every contact verified with
an earlier version has to be verified once more before you can reply.

### Encrypted vault

Private keys are encrypted on the device before being uploaded to the server, which keeps them for multi-device
access. The vault is encrypted with **AES-256-GCM** under a key derived from the user's password with
**Argon2id**. Argon2id is a memory-hard function that makes offline brute-force attacks on GPUs and ASICs
expensive. The local chat archive uses a separate key derived from the same secret.

## Security model and limitations

> [!NOTE]
> NOX is an academic project. It is not intended to be a production-ready alternative to mature, audited
> messengers. The code has not undergone an independent security audit.

**What the server cannot see:**
- the content of messages and files;
- file names;
- photo and video previews;
- your private keys.

**What the server can see (metadata):**
- who talks to whom, and when;
- the approximate size of messages (rounded by padding);
- the size of encrypted files;
- IP addresses and account names.

**Known limitations:**
- There is no Double Ratchet. Each message runs its own PQXDH key agreement, so there is no post-compromise
  security. After the one-time prekeys run out, confidentiality relies on the signed and last-resort prekeys,
  which are rotated periodically.
- Chat history is not synchronised between devices. A message reaches the devices connected when it is
  delivered.
- Verification relies on the user comparing fingerprints over an authentic channel.
- Deleting data on the server is an application-level deletion: it does not prove that no backup or other copy
  exists.

## Compatibility

| | Server 4.x | Server 5.x |
| :--- | :--- | :--- |
| **Client 4.x** | Chat and files | Chat and files with other 4.x clients |
| **Client 5.x** | No chat | Chat and files |

- NOX 5.0 adds ML-DSA-65 signatures to the protocol. Chat and file transfers work only between 5.x clients.
  A message from an older client is discarded, and the recipient is told that the sender must update.
- 5.x clients need a 5.x server. The server stays compatible with 4.x clients, so update the server first and
  the clients afterwards.
- After the update, contacts must be verified again with the new fingerprint (see
  [Trust and verification](#trust-and-verification)).

## Building from source

Requirements: [.NET 10 SDK](https://dotnet.microsoft.com/download). The Windows client requires Windows. The
macOS and Linux clients and the server build on any platform.

```sh
git clone https://github.com/gabrielechi/Nox.git
cd Nox
dotnet build Nox.slnx -c Release
dotnet test Nox.slnx -c Release
```

### Repository layout

| Path | Description |
| :--- | :--- |
| `src/CryptoEngine` | X25519/Ed25519, ML-KEM-768, ML-DSA-65, X3DH/PQXDH, HKDF, AES-GCM, Argon2id, file encryption |
| `src/Shared` | API contracts shared by clients and server |
| `src/Server` | ASP.NET Core server (SQLite, SignalR) |
| `src/Client.Core` | Shared client logic: API, vault, prekeys, chat, local archive, notifications |
| `src/Client.Windows` | Windows client (WPF) |
| `src/Client.MacOS` | macOS client (Avalonia) and its packaging scripts |
| `src/Client.Linux` | Linux client: the Avalonia client of `src/Client.MacOS` with the Linux integration (Secret Service, D-Bus notifications, file manager), and its packaging |
| `tests/` | Unit and integration tests |
| `installer/` | Windows installer (Inno Setup) |
| `install.ps1`, `install-nox.sh`, `install-nox-linux.sh` | Install scripts for Windows, macOS and Linux |

### Packaging

| Package | Command (from the repository root) |
| :--- | :--- |
| Windows installer (needs [Inno Setup](https://jrsoftware.org/isinfo.php) 6 or later) | `pwsh installer/build-installer.ps1` |
| Server for Windows and Linux | `pwsh src/Server/publish-server.ps1` |
| macOS app, built on Windows | `pwsh src/Client.MacOS/macOS/publish-from-windows.ps1` |
| macOS app, built and signed ad hoc on a Mac | `bash src/Client.MacOS/macOS/build-on-mac.sh` |
| Linux tar.gz, `.deb` and AppImage, built on Linux (AppImage only with [appimagetool](https://github.com/AppImage/appimagetool), set `APPIMAGETOOL`) | `bash src/Client.Linux/packaging/build-packages.sh` |

The packages are written to `publish/` (the Windows installer to `installer/Output/`).

### Releases

Client releases are built by GitHub Actions ([`release.yml`](.github/workflows/release.yml)). To publish a new
version, set the same `<Version>` in `src/Client.Windows`, `src/Client.MacOS` and `src/Client.Linux` and push it to
`main`: the workflow runs the tests, builds the Windows installer, the macOS app (signed ad hoc on a macOS runner)
and the Linux packages, and publishes them as release `v.<version>`. Pushes that keep the version of an existing release publish nothing.
The server has its own version (`src/Server`) and its packages are published separately.

## Contributing and security

Issues and pull requests are welcome. Please report security problems privately, as described in the
[security policy](SECURITY.md).

## License

NOX is released under the [MIT License](LICENSE).
