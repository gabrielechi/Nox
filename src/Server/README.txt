NOX Server
==========

This folder contains the NOX server, ready to run: there is no need to install .NET.

  appsettings.json   the only configuration file (port, address, data folder...)
  Server.exe         the server on Windows
  Server             the server on Linux
  data/              created on first start: database, encrypted files, token key, logs

STARTING
--------
Windows:  double-click Server.exe (or from a terminal: .\Server.exe)
Linux:    chmod +x Server      (first time only)
          ./Server

At startup the server shows the addresses it is listening on, for example:
  Listening on: http://localhost:5000, http://192.168.1.20:5000
In the NOX client of another computer: protocol HTTP, address 192.168.1.20:5000.
Every request received is shown on screen and written to data/logs/.
The server messages are in English; set "Language": "IT" in appsettings.json for Italian.

CHAT AND REAL-TIME NOTIFICATIONS (NOX 4.0)
------------------------------------------
- Chat messages are end-to-end encrypted (PQXDH: X25519 + ML-KEM-768). The server keeps a message only
  until the recipient's NOX downloads it, at most Messages:RetentionDays (30 days); then it is deleted.
  The chat history is stored only on the users' devices, encrypted. The server never sees message text.
- Notifications reach NOX instantly through SignalR on /hubs/notifications. It prefers WebSockets and
  falls back to Server-Sent Events or long polling: it works without WebSockets, only less efficiently.
- Behind a reverse proxy, enable WebSockets:
    Azure App Service: Configuration > General settings > Web sockets: On.
    nginx: in the "http" block
        map $http_upgrade $connection_upgrade { default upgrade; '' close; }
      and in "location /"
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection $connection_upgrade;
        proxy_read_timeout 120s;
- NOX 3.x clients keep working with this server (sign-in, sending and receiving files); they only have no chat.

SECURITY AND BACKUP
-------------------
- File contents are end-to-end encrypted: the server cannot read them.
- Over HTTP, passwords travel unencrypted on the network: fine at home, not on public networks.
  For HTTPS set HttpsPort and a .pfx certificate in appsettings.json.
- Back up the data folder (with the server stopped). Never share data/jwt-secret.key.
