# Security policy

NOX is an academic project that implements end-to-end encryption. Reports about weaknesses in the
cryptography, the protocol, the server or the clients are very welcome.

## Supported versions

| Version | Supported |
| :--- | :--- |
| Clients 5.8, server 5.0 | Yes |
| Older versions | No: please update to the latest release |

## Reporting a vulnerability

Please **do not open a public issue** for security problems.

Report them privately through GitHub: open the **Security** tab of this repository and choose
**Report a vulnerability**. Include the affected version, the steps to reproduce the problem and,
if possible, its impact.

You will receive an answer as soon as possible. Once a fix is available, a new release is published
and the report is credited, unless you prefer to stay anonymous.

## Scope

In scope:

- the key agreement (X3DH, PQXDH), the encryption of messages, files and previews, and the
  encrypted vault;
- identity verification and the detection of changed keys;
- authentication, authorisation and data handling of the server;
- the install scripts and the update mechanism of the clients.

Out of scope: denial-of-service through traffic volume, issues that require a compromised device,
and the known limitations listed in the README (for example the absence of post-compromise security).
