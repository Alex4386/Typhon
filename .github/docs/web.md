[<  Return to Typhon Docs](/DOCS.md)

# Web app
<p align="right">Last Updated: <b>v1</b></p>

The web app at [typhon-web.alex4386.me](https://typhon-web.alex4386.me) shows a server's volcanoes in the
browser. It works with the Paper plugin and the Fabric mod. For now it lists the volcanoes; more comes later.

## Opening it
Run `/typhon web` in the game or in the server console. It prints a link. Open it within 5 minutes.

- A link works once. For another browser, or after a reload, run `/typhon web` again.
- The browser has the permissions of whoever ran the command. A link from the console can do everything.
- A session lasts until the tab is closed, and 12 hours at most.
- `/typhon web list` shows your open links and sessions; `/typhon web revoke <id>` (or `all`) ends them.
  From the console you see and revoke everyone's.

There is no login and no password. Nothing needs to be set up on the server, and no port needs to be
opened: the browser and the server connect to each other directly (WebRTC). The site only passes on
the first message each way.

## When it does not connect
Some networks block direct connections. Then a TURN server is needed. Add it to `config.yml` of the
Paper plugin:

```yaml
web:
  iceServers:
    - stun:stun.l.google.com:19302
    - turn:user:password@turn.example.com:3478
```
