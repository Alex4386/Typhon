[<  Return to Typhon Docs](/DOCS.md)

# Web app
<p align="right">Last Updated: <b>v1</b></p>

The web app at [typhon-web.alex4386.me](https://typhon-web.alex4386.me) shows a server's volcanoes in the
browser. It works with the Paper plugin and the Fabric mod. For now it lists the volcanoes; more comes later.

## Turning it on
It is off by default. On Paper, in `config.yml`:

```yaml
web:
  enabled: true
```

On Fabric, in `config/typhon-web.json`:

```json
{ "enabled": true }
```

Then restart the server. At start it downloads the WebRTC library (libdatachannel, 1 to 4 MB) from
Maven Central, checks it against a checksum built into Typhon, and keeps it in `plugins/Typhon/natives`
(Paper) or `config/typhon/natives` (Fabric). It runs on Linux (x86_64, aarch64), Windows (x86_64) and
macOS. On Linux it needs OpenSSL 3 (`libssl.so.3`) on the system; slim containers and older
distributions may lack it.

## Connecting
1. Open the web app. It shows a command: `/typhon web <code>`.
2. Run that command in the game chat or the server console. You need `typhon.web`.
3. A few seconds later the server replies with a line of text. In the game, click it to copy it.
4. Paste it into the web app, within 3 minutes. The command in the page stays the same once you copy it.

- The browser acts for whoever ran the command:
  - A player's session has the player's permissions, checked at each action. It works only while
    the player is online, and ends when they leave.
  - The console (or RCON) can do everything. Over RCON the reply appears in the server console.
  - Command blocks and datapack functions cannot open a session, also not with `execute as <player>`.
- Seeing the volcanoes needs `typhon.web.view`. Commands run from the web app need their own permissions.
- Paste the reply only into the page that showed you the command. Whoever has the reply and that page
  acts as you.
- A session lasts until the tab is closed, and 12 hours at most.
- `/typhon web list` shows your sessions; `/typhon web revoke <id>` (or `all`) ends them. From the
  console you see and revoke everyone's.

## When it does not connect
The browser and the server connect directly. Nothing else carries the connection, and there is no
fallback.

- A server with a public IP works if UDP can reach it.
- Behind a router or a hosting panel, put all connections on one UDP port and open or forward that port:

  ```yaml
  web:
    enabled: true
    udpPort: 50000
  ```

  On Fabric: `{ "enabled": true, "udpPort": 50000 }`.
- On the same local network it works without anything, also when the browser cannot reach a STUN server.
- If both sides are behind strict NAT (some mobile networks and offices) or UDP is blocked, it does not
  work from there.

The server finds its public address with public STUN servers (Google's and Cloudflare's). Other ones go
under `web.iceServers` (on Fabric, `"iceServers": [...]`).

## Running your own copy of the app
`server-bukkit/web` in this repository holds the web app. `npm install` and
`npm run dev -- --host 127.0.0.1` there serve it on `http://127.0.0.1:5173/web/`. To have the server's
reply point to it, set `web.app` (on Fabric, `"app"`).
