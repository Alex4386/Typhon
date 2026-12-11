[<  Return to Typhon Docs](/DOCS.md)

# Web app
<p align="right">Last Updated: <b>v1</b></p>

The web app at [typhon-web.alex4386.me](https://typhon-web.alex4386.me) shows a server's volcanoes in the
browser. It works with the Paper plugin and the Fabric mod. For now it lists the volcanoes; more comes later.

> The hosted signalling mailbox (the part that passes on the first message, see below) is not
> deployed yet. Until it is, links only work with a mailbox you run yourself: see
> [Running your own mailbox](#running-your-own-mailbox).

## Opening it
Run `/typhon web` in the game or in the server console. It prints a link. Open it within 5 minutes.

- A link works once. For another browser, or after a reload, run `/typhon web` again.
- The browser acts for whoever ran the command:
  - A player's session has the player's permissions, checked at each action. It works only while
    the player is online, and ends when they leave.
  - A link from the console (or RCON) can do everything.
  - Command blocks get no link, also not with `execute as <player>`.
- A session lasts until the tab is closed, and 12 hours at most.
- `/typhon web list` shows your open links and sessions; `/typhon web revoke <id>` (or `all`) ends them.
  From the console you see and revoke everyone's.

From the server console, the link is printed on the terminal only and not written to the server log.
If the server has no terminal (some hosting panels), the link is in the log too; revoke it if others
read that log.

There is no login and no password, and no port needs to be opened: the browser and the server connect
to each other directly (WebRTC). A small mailbox on the site only passes on the first message each way.

## Running your own mailbox
`server-bukkit/web` in this repository holds the web app and the mailbox.

- On Cloudflare: deploy `server-bukkit/web/signal` with `npx wrangler deploy` (edit the route in
  `wrangler.toml` first).
- For a test: `npm install` and `npm run dev -- --host 127.0.0.1` in `server-bukkit/web` serves the app
  and a mailbox on `http://127.0.0.1:5173`.

Then tell the server where they are. On Paper, in `config.yml`:

```yaml
web:
  app: http://127.0.0.1:5173/web/
  signal: http://127.0.0.1:5173/signal
```

On Fabric, in `config/typhon-web.json`:

```json
{ "app": "http://127.0.0.1:5173/web/", "signal": "http://127.0.0.1:5173/signal" }
```

## When it does not connect
Some networks block direct connections. Then a TURN server is needed. On Paper, add it to `config.yml`:

```yaml
web:
  iceServers:
    - stun:stun.l.google.com:19302
    - turn:user:password@turn.example.com:3478
```

On Fabric, the same list goes in `config/typhon-web.json`:

```json
{ "iceServers": ["stun:stun.l.google.com:19302", "turn:user:password@turn.example.com:3478"] }
```

Restart the server after changing either file.
