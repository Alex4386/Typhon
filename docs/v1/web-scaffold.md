# Web scaffold: link, WebRTC and JSON-RPC

> This note may be out of date. The source comes first: read it before acting on anything here.
> Written 2026-12-11 on branch `v1-web-scaffold`. The stage is in progress, so the note stays in
> `docs/v1/`. The next stage, the 3D view and the standalone runner, is in
> [visualizer.md](visualizer.md).

## Where things are

- `remote/`: the shared Gradle module (depends on `core` only). Paper, Fabric and a future
  standalone runner all use it.
  - `Remote`: links and sessions of one host.
  - `RemoteHost`: what a host plugs in (command tree, simulation thread, permission check, log).
  - `Invoker`: who ran `/typhon web` (a player's uuid, or the console). No permission snapshot.
  - `Mailbox`: the signalling client. `Secrets`: random ids and HMACs.
  - `ConsoleOut`: prints the console's link past the logger, so the secret is not in latest.log.
  - `RtcPeer`: the libdatachannel peer. `RemoteSession`: one session (peer, data channel, RPC).
  - `RpcMethods`: the JSON-RPC methods. `RemoteSender`: a session as a core `Sender`.
  - `WebCommand`: `/typhon web [list|revoke <id|all>]`, the same on every host.
- Hosts:
  - Paper: `server-bukkit/.../PaperRemote.java`, called from `PaperActions.web()`, `TyphonPlugin`
    and the quit handler in `TyphonToolEvents`.
  - Fabric: `fabric/.../FabricRemote.java`, called from `FabricActions` and `TyphonMod`.
    `mixin/CommandSourceStackAccessor` reads who really started a command.
- Web app: `server-bukkit/web/`.
  - `src/transport/link.ts` (link, HMAC, mailbox), `rtc.ts` (peer), `rpc.ts` (client),
    `rpc-types.ts` (method types).
  - `src/hooks/useConnectionStatus.tsx`: the session for the whole app.
  - `src/pages/Connect.tsx` (no form) and `src/pages/Overview.tsx` (volcano list).
- Mailbox: `server-bukkit/web/signal/`.
  - `mailbox.ts`: the protocol and an in-memory store.
  - `worker.ts` + `wrangler.toml`: a Cloudflare Worker with one Durable Object per slot.
  - `tsconfig.json`: the Worker's own; `npm run build` type-checks it.
  - `vite.config.ts` serves the same mailbox in memory on `/signal` for `npm run dev`.
- Licences: `THIRD-PARTY-NOTICES.txt` at the root. Both jars carry it as
  `META-INF/THIRD-PARTY-NOTICES.txt` (`checkNotices` in `check`), and the web build copies it to `dist/`.

The core has no web, HTTP, WebRTC or RPC code. Its command tree only declares the `web` node
(`HostActions.Verb.WEB`).

## The link is the bootstrap

One step authenticates and opens the connection. There is no login.

1. `/typhon web` makes a pending link: a short id, a 128-bit slot and a 256-bit secret.
   It prints `<app>#/connect?s=<slot>&k=<secret>[&r=<mailbox>]`. The secret is in the fragment,
   so the static host and the mailbox never see it. `r=` is added whenever the mailbox is not
   `<origin of the app>/signal`, which is where the app looks by default.
2. While the link waits (5 min), the server long-polls `GET <mailbox>/<slot>/offer?wait=25`.
   Only outbound HTTPS; nothing listens on the server.
   - Errors back off: 1 s, doubling, at most 30 s. An empty answer that comes back at once waits 1 s.
   - Three 404s in a row: there is no mailbox; the link is given up with a warning in the log.
3. The browser makes the offer (one `rpc` data channel), gathers candidates (no trickle) and PUTs
   `{sdp, mac}`. MAC = `base64url(HMAC-SHA256(secret, kind + "\n" + slot + "\n" + body))`.
4. The server checks the MAC, removes the link (single use), answers with libdatachannel and PUTs
   the MACed answer. The browser checks that MAC too. So the mailbox cannot swap in its own SDP.
   - An offer with a wrong MAC is dropped (`DELETE <mailbox>/<slot>/offer`) so that the slot takes
     the next one. The browser retries a 409 a few times for this. After three bad offers the
     link is given up.
5. The browser's first call is `session.hello {proof: mac("hello", slot, "")}`. Other methods fail
   with `-32001` until then. A session without hello closes after 60 s.

A session ends when the browser goes, on `/typhon web revoke`, at the 12 h cap, when its player
leaves, or when the host stops. A peer that is "disconnected" (not failed) gets 30 s to recover
(`RtcPeer.Watch`).

## Permissions

- A session acts with the permissions of its invoker, checked live at each call on the simulation
  thread (Bukkit permissions; on Fabric the operator level).
- Console (and RCON) links hold everything.
- A player's session acts only while the player is online. When they leave, the host calls
  `Remote.left`, which ends their sessions and revokes their pending links. `Remote` also checks
  that the player is online when the browser connects.
- Only the real source of the command gets a link: a player, the console or RCON. Not a command
  block, not a function, and not a command block that runs `execute as <player>`.
  - Paper: `CommandSourceStack.getSender()`, not the executor.
  - Fabric: the stack's `CommandSource` (via the accessor), not its entity. A player's is
    `ServerPlayer.commandSource()`, not the player. The console needs the owners' level, so
    functions (which run as the server at level 2) get none. `TyphonGameTest` checks this.
- A player sees and revokes only their own links and sessions; the console sees and revokes all.
- A session cannot hand out new links.

## The console's link

The server console's replies go to the logger, so a link printed there would be in latest.log.
When the process runs in a terminal, `ConsoleOut` prints the link straight to standard output
and the reply only says so. Without a terminal (panels, service managers) the link is in the
reply, with a note that it is in the log too.

## Threads

- The native library loads on its own thread on the first `/typhon web`, never on the server
  thread. The link's waiter waits for it before it answers.
- `RpcMethods.guarded` runs only the work on the simulation thread. The result is completed,
  encoded and sent on `Remote.io` (virtual threads).

## Libraries

| Library | Where | Licence |
|---|---|---|
| `tel.schich:libdatachannel-java` 0.24.1.1 (+ `-arch-detect`) | remote | binding: POM says MIT, repository LICENSE is MPL-2.0 (followed as MPL-2.0); native libdatachannel and libjuice MPL-2.0 |
| `org.eclipse.lsp4j:org.eclipse.lsp4j.jsonrpc` 1.0.0 | remote | EPL-2.0 OR BSD-3-Clause (used under BSD-3) |
| `json-rpc-2.0` 1.8 | web app | MIT |

The natives also hold usrsctp (BSD-3), plog (MIT), and on Windows and macOS OpenSSL 3.6
(Apache-2.0) and zlib. They are built without media, so there is no libsrtp. All are in
`THIRD-PARTY-NOTICES.txt`; update it with the libraries.

- The `-arch-detect` jar holds the natives for Linux x86_64 and aarch64, Windows x86_64 and macOS
  x86_64 and arm64 (about 12 MB compressed). Other platforms get an error from `/typhon web`.
  Dropping platforms would mean repackaging that jar.
- Gson and SLF4J come from the host and are not bundled.
- Paper shades the remote module; minimize keeps it, LSP4J and libdatachannel whole.
- Fabric ships them jar-in-jar.

## JSON-RPC

One JSON-RPC 2.0 message per data channel message (as LSP4J's WebSocket module). LSP4J's
`RemoteEndpoint` and `MessageJsonHandler` on the server; `JSONRPCClient` of json-rpc-2.0 in the app.

| Method | Params | Result |
|---|---|---|
| `session.hello` | `{proof}` | `SessionInfo` |
| `session.info` | none | `SessionInfo {session, invoker, console, host, version, expiresAt}` |
| `volcano.list` | none | `{volcanoes: [Reports.volcanoJson]}`, needs `typhon.list` |
| `command.run` | `{line}` | `{ok, lines, data}`: the core's `Reply` |

All changes to the simulation go through `command.run`, so the command tree keeps the permissions.

## Adding a method

1. Add a `@JsonRequest("area.name")` method to `RpcMethods`. Return a `CompletableFuture` from
   `guarded(permission, work)`: it waits for hello, runs `work` on the simulation thread and checks
   the permission there. Copy state on that thread; do not hand out live core objects.
2. Use records for params and results (Gson serialises them).
3. Add the method to `Methods` in `web/src/transport/rpc-types.ts`.
4. Extend `RemoteTest` if the method has rules of its own.

Keep a result under the data channel's message size (`RemoteSession.send` replaces a larger one
with an error). Bulk data for the 3D view (heightmaps, field volumes) should go on a second,
binary channel; that is not built yet.

## Not done yet

- The mailbox Worker is not deployed. Deploy `server-bukkit/web/signal` with `npx wrangler deploy`
  (route `typhon-web.alex4386.me/signal/*`). Until then links only work with a self-hosted mailbox
  (`web.signal` in config.yml, or `npm run dev`).
- Subscriptions (`sub.subscribe`/`sub.event`), the binary `bulk` channel, scene methods and
  `rpc.discover` are not built.
- No standalone runner yet; it would implement `RemoteHost` around its tick thread.
- No fallback when ICE fails on both sides (no TURN by default).

## Local test

1. `npm run dev -- --host 127.0.0.1` in `server-bukkit/web` (serves the app and a mailbox on `/signal`).
2. Point a server at it: `web.app: http://127.0.0.1:5173/web/` and
   `web.signal: http://127.0.0.1:5173/signal` in the Paper config, or `app` and `signal` in
   `config/typhon-web.json` on Fabric. The link is clickable over http too.
3. Run `/typhon web` and open the link.

The mailbox client uses HTTP/1.1: Java's default h2c upgrade over plain http hangs against Node.
