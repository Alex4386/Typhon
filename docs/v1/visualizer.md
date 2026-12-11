> This note may be out of date. The source comes first: read the code before acting on anything here.

# 3D visualiser and standalone runner

Status: design, written 2026-12-11 for owner review. Nothing here is built yet.
The work starts on branch `v1-web-scaffold`; the scaffold it builds on is in [web-scaffold.md](web-scaffold.md).

Goal (owner, 2026-12-11): a three.js view of a volcano in the hosted SPA (`typhon-web.alex4386.me`).
It must work in two cases:

- core attached to Minecraft (Paper plugin, Fabric mod);
- core running on its own, in a small runner process with no Minecraft.

Paths below are short forms:

- core: `core/src/main/java/me/alex4386/typhon/core/`;
- Paper: `server-bukkit/src/main/java/me/alex4386/plugin/typhon/`;
- SPA: `server-bukkit/web/`.

Line numbers and sizes are from 2026-12-11. Items marked "verify" were not checked in the source or the library.

## Parts and where they live

| Part | Module | Depends on |
|---|---|---|
| Simulation, command tree, visual wire format | `core` (as now) | nothing of web, HTTP, WebRTC or RPC |
| Link, signalling, WebRTC peer, RPC server, scene feed | `remote` (new) | `core` |
| Paper adapter | `server-bukkit` | `core`, `remote` |
| Fabric adapter | `fabric` | `core`, `remote` |
| Runner | `runner` (new) | `core`, `remote` |
| SPA and signalling mailbox | `server-bukkit/web/` | nothing on the Java side |

Core keeps its rule: no web code. Its `visual` package is a byte format and a per-viewer planner. It does no I/O, so the web view can reuse it (see "Scene data").

## Connection

One step, not a login plus a connection. The link that `/typhon web` hands out is the connection bootstrap, and the same exchange authenticates it.

1. A player or the console runs `/typhon web`. The `remote` module makes a pending link:
   - a random mailbox id and a 256-bit secret `k`;
   - who ran it (console, or a player uuid);
   - 5 minutes to use it, and it works once.
2. The reply is a clickable link: `https://typhon-web.alex4386.me/web/#/connect?s=<id>&k=<k>`.
   The secret is in the fragment, so the static host and the mailbox never see it.
3. The browser makes a WebRTC offer and puts it in the mailbox with `HMAC(k, offer)`.
4. The server polls the mailbox over outbound HTTPS, checks the MAC, answers with `HMAC(k, answer)`, and deletes the entry.
5. The data channels open. The first call is `session.hello` with a proof made from `k`.

The session then carries the permissions of whoever ran the command, checked on every call. A console link has full rights.
Sessions end when the channel closes, at a hard cap (12 h by default), or with `/typhon web revoke`.
A basic setup needs no configuration. Optional settings: `web.iceServers` (TURN) and `web.signal.url` (own mailbox).

The mailbox is a Cloudflare Pages Function with a Durable Object, about 50 lines, kept next to the SPA.
It only stores two SDPs for at most 5 minutes.

Libraries (all MIT-compatible, all bundled):

- Java peer: `tel.schich:libdatachannel-java` (MPL-2.0, data channels only).
- Java RPC: `org.eclipse.lsp4j:org.eclipse.lsp4j.jsonrpc` (used under BSD-3), on the Gson that Paper and Fabric already ship.
- Browser RPC: `json-rpc-2.0` (MIT).
- Browser 3D: `three` (MIT), with its add-ons.

Javalin, Jetty, the REST router, `RawHTTPCodec`, the peerfetch code and every `web.connect.*` and `web.api.*` key go.

## The `remote` module

What it holds:

- **Links and sessions.** The pending-link store, expiry, revocation, `/typhon web list|revoke`. Replaces the temp tokens of `TyphonAPIAuth`.
- **Signalling.** The mailbox client (Java `HttpClient`), the MAC checks.
- **Peer.** One libdatachannel peer per session, with two pre-negotiated channels:
  - `rpc` (id 0, text): JSON-RPC 2.0;
  - `scene` (id 1, binary): scene data.
- **RPC server.** LSP4J `RemoteEndpoint` fed one message per data-channel frame. No `Launcher` (it wants stream framing).
- **Scene feed.** A web viewer per session in core's `VisualFeed`, drained onto the `scene` channel.
- **Event history.** A ring buffer per volcano of plumbing events, quakes and unrest samples (core drains these events and keeps no history).

How a host plugs in:

```java
interface RemoteHost {
    String kind();                          // "paper", "fabric", "standalone"
    CommandHost commands();                 // the core command tree's host
    Executor worldThread(WorldRuntime w);   // where world state may be read
    Sender senderFor(Invoker who);          // console, or the player as a command sender
    boolean hasPermission(Invoker who, String node);
}
```

| Host | World thread | Permissions |
|---|---|---|
| Paper | `TyphonScheduler` (main or region thread); the wait-on-main pattern of today's `ApiController.run` moves here | `Player#hasPermission` while online; else the `typhon.*` set taken when the link was made |
| Fabric | `server.execute` | fabric-permissions-api (MIT), op level as fallback |
| Runner | its own tick thread | console only: everything |

Handlers read state on the world thread, copy it, and encode it off that thread.
`command.run` calls the same dispatch a chat command uses, so all changes go through the command tree and its permission nodes.

## RPC surface

JSON-RPC 2.0 on the `rpc` channel. Java records in `remote` are the one source of the schema; `rpc.discover` serves it as an OpenRPC document.

### Methods

| Method | Result |
|---|---|
| `session.hello {proof}` | ok, or the channel is closed |
| `session.info` | invoker, permissions, host kind, versions, protocol version |
| `session.close` | ends the session |
| `command.run {line}` | core `Reply`: `ok`, `lines`, `data` |
| `command.complete {line}` | completions |
| `command.describe` | the command tree as a schema |
| `scene.worlds` | each world: name, `minY`, `maxY`, sea level, scales, clock |
| `scene.volcanoes {world}` | name, uid, summit, vents, alert level, mode |
| `scene.view {world, x, y, z, radius, layers}` | sets what the scene channel carries (below) |
| `scene.resync` | sends everything in view again |
| `field.volume {world, kind, box, lod}` | one coarse volume, sent on the scene channel; returns its key |
| `field.slice {world, kind, axis, pos, box}` | one plane of a field, same way |
| `events.history {volcano, from, to}` | quakes, dike and sill events, eruptions, from the ring buffer |
| `unrest.series {volcano, from, to}` | quake rate, tremor, uplift, gas flux over time |
| `sub.subscribe {topic, filter}` / `sub.unsubscribe {id}` | live topics, sent as `sub.event {id, seq, data}` |

Topics of `sub.*`: `events`, `unrest`, `session` (revoked, host stopping), `log`.
They are small and stay JSON. The scene does not use `sub.*`: it has its own channel.

### Snapshot and live updates of the scene

A web session is a viewer like a player, with a virtual position.

- `scene.view` sets the viewer's focus (camera target), radius and layers. The core's `VisualFeed` then plans for it as it does for a player: nearest first, within a byte budget per tick.
- The first plan after a change is the snapshot. After that only what changed is sent: `Viewer` already keeps a content hash per key and skips what is unchanged.
- `scene.resync` (or a gap the client finds) clears those hashes, which sends everything again.
- Every message is keyed (section key, volcano uid, patch key). The client keeps a store by key and replaces entries. It needs no request ids for scene data.

Points to check in `VisualFeed` (verify):

- `drain` is meant for a thread that owns the player. A web viewer has no player, so draining from the `remote` sender thread should be safe; `Out.show` and `Out.hide` do nothing for it.
- Viewer ids are uuids. Web sessions get random ones.
- `subscribe` switches all subsurface streams together. Layers per web viewer need a filter on top.

### Scene data format

The `scene` channel carries core's `VisualProtocol` messages as they are: the format the Fabric mod already decodes.

- It already has the vent state (plume, fountain, bombs, ash puffs, PDC fronts, lava cells), `PLUMBING` (reservoirs, dikes as polylines, sills, conduits), `MAGMA_CELLS`, `HEAT_SLICE`, `GAS`, `FEATURES` and `EFFECTS`.
- It already splits messages into `PART`s of 32 KiB. That is below the 64 KiB data-channel limit of Firefox, so no second framing is needed.
- The browser gets a TypeScript decoder of `VisualProtocol` (big-endian `DataView`). A core test writes sample messages to fixture files, and a SPA test decodes them, so the two cannot drift.

Messages to add, raising `VisualProtocol.VERSION` (the mod and the plugin move together; there is no compatibility to keep):

| Message | Content | Source in core |
|---|---|---|
| `TERRAIN` | one 64 × 64 patch of 4-block column cells: `i16` top, `u8` water depth, `u8` top kind; and an LOD level | `field/SurfaceModel` |
| `FIELD` | one section of a field at its cell shift: kind (water saturation, subsurface gas, ...), `u8` per cell | `water/`, `gas/` |
| `VOLUME` | one coarse box: kind, box, dims, `u8` per voxel, value range | the fields, averaged |
| `LAVA_TILE` | lava cells of one chunk, for web viewers that want more than the 2048 nearest cells per vent | `lava/LavaField` |

Values stay `u8` with a fixed mapping, as `VisualProtocol.temperatureByte` and `silicaByte` do now. The client turns them back into °C or wt% for colour maps and legends.

### Sizes and level of detail

`cells = (16 >> shift)² × 16` per 16³ section.

| Data | Size | Note |
|---|---|---|
| `HEAT_SLICE`, one section | 5 KiB at shift 0, 320 B at shift 2 | one byte of temperature plus 2 bits of state per cell |
| `MAGMA_CELLS`, one section | 12 KiB at shift 0, 768 B at shift 2 | magma, crystals, silica per cell |
| `TERRAIN`, one patch (256 × 256 blocks) | about 16 KiB | a 2 × 2 km area is 64 patches, about 1 MiB |
| Vent state | up to about 20 KiB | 2048 lava cells × 9 B plus particles |
| `VOLUME` 64³ | 256 KiB | one `u8` per voxel |

A full box of 512 × 512 × 384 blocks at shift 2 is 24,576 sections, about 8 MB of heat alone. So:

- Sections are only sent where the core holds them (fields keep sections only where something is going on; verify for each field).
- Far away, the client asks `field.volume` at a coarser LOD instead of sections. Each LOD level halves the resolution on each axis.
- Terrain patches use LOD levels the same way: far patches come at 8 or 16 blocks per cell.
- The budget per tick follows the channel: the sender stops when `bufferedAmount` is high and goes on when it falls (libdatachannel reports it; verify the Java API).

## three.js scene

The SPA is React. The scene uses `@react-three/fiber` and `@react-three/drei` (both MIT) around plain three.js objects and add-ons.

Space: one unit is one block, Y up, the same coordinates as the game.
Underground, one block can stand for more metres than above ground (`CellGrid.dyM`). A toggle draws either block space (as in the game) or true metres (as the physics sees it).

What is drawn and how:

| Thing | Drawn as | three.js pieces |
|---|---|---|
| Terrain | one height-field mesh per patch, vertex colours by top kind or elevation; water as a translucent sheet | `BufferGeometry`, `THREE.LOD` per patch |
| Looking underground | clipping planes and a terrain opacity slider; a box cut-away | `renderer.localClippingEnabled`, `material.clippingPlanes` |
| Chambers, mush | isosurfaces of `MAGMA_CELLS`: one at a melt fraction, a fainter one for mush (crystal-rich); colour by silica or temperature | surface nets or marching cubes from the `isosurface` package (MIT) in a Web Worker, or three's `MarchingCubes` add-on (verify which handles non-cubic chunks better) |
| Reservoir boxes | outlines with a label: volume, overpressure, failure pressure | `Box3Helper`, `CSS2DRenderer` |
| Dikes | ribbons along the polyline, width = breadth, colour by state | own ribbon `BufferGeometry`, or `Line2` (fat lines add-on) |
| Sills | flat discs of the given radius and thickness | `CylinderGeometry` |
| Conduits | a tube from the vent down its length | `CylinderGeometry` |
| Field slices | a plane through the box, textured with the slice; moved along x, y or z | `DataTexture`, colour maps from the `Lut` add-on (`blackbody` for heat, `cooltowarm` for anomalies, `grayscale`) |
| Field volumes | direct volume rendering of a coarse box | `Data3DTexture` with `VolumeRenderShader1` (add-on, from the `webgl2_materials_texture3d` example) |
| Lava | instanced boxes per cell, height = thickness, colour by temperature, darker by crust | `InstancedMesh` |
| Vents | markers with labels; plume as a cone, fountain, bombs as instanced spheres, ash puffs as points, PDC fronts as rings | `InstancedMesh`, `Points` |
| Quakes | spheres at the hypocentre, size by magnitude, fading with age | `InstancedMesh` |
| Unrest over time | 2D charts beside the scene | `recharts` (MIT; the shadcn chart component uses it) |

Camera: `MapControls` or `OrbitControls`. The camera target is sent as the `scene.view` focus, so the server sends what is near where the user looks.

## Standalone runner

A Gradle `application` module, `runner`, that runs core with no Minecraft. It is headless; the browser is its only view.

What it implements from core:

- **`Host`**: `world(name)`, `repeat(task, period)` on its tick thread, `globalSettingsFile()`, `log()`.
- **`HostWorld`**: one world in memory.
  - Blocks are `BlockKind` ordinals, one `byte[4096]` per section, over a square of chosen size. Everything outside is "not loaded".
  - `kind`, `loaded`, `open`, `readSection`, `probe` and `place` work on that store. `TerrainWorld` and `TestWorld` in core's test sources already do this and can be promoted.
  - `climate` answers a constant air temperature and downfall, with the core's lapse rate applied by core.
  - `terrain()` returns null: there is no Minecraft noise. The tectonic setting is then set by command.
  - `saveDirectory()` is the runner's folder, so the core store saves volcanoes, fields and lava as it does in a game.
  - `alter` and `setBiome` can stay empty at first.
- **`CommandHost`**: `hostName()` = `"standalone"`, `runtimes()`, `globalSettings()`, `setGlobal()`. Host verbs: only `WEB`.

Terrain at first:

- A height field from noise (a single-file MIT noise such as FastNoiseLite), or a flat plain with a cone.
- Each column filled with layers the core reads as crust: soil or sediment on top, rock, dense rock below. Then core's crust column and densities come out as in a game world.
- Sea level as a setting; water placed below it.

Stepping:

- A loop on one thread: `runtime.tick(1, budget)` then `runtime.serveAll()`, as `RuntimeRig` does in the tests.
- 20 ticks a second by default. The world's `scale.time` already sets how much simulated time a tick is. A faster-than-real-time mode just runs the loop without sleeping.

Saving:

- The core store saves itself under `saveDirectory()`.
- The runner saves its block sections too, on stop and every few minutes, in one file per region. Core's `store/RegionFile` may fit (verify).

Console: stdin lines go to the command tree as the console. `typhon web` prints the link, with full rights.

What it does not have: the Paper-only engines (bombs, ash, flows, builder, caldera, landslide). Their parts of the scene stay empty.

## Implementation steps

The first two steps are the scaffold and RPC stage on `v1-web-scaffold`. The next stage builds on them.

1. **Strip the old web UI to its scaffold.**
   - SPA: keep the app shell, layout, sidebar, `components/ui`, the connect page and the Vite build; remove the 0.9.x pages, tabs, cross-section, login form and HTTP transport.
   - Server: remove Javalin, `TyphonAPI*`, `RawHTTPCodec`, the controllers, long-lived tokens and Basic auth, and their config keys.
   - Fix the link host to `typhon-web.alex4386.me`.
2. **The `remote` module and the connection.**
   - Links, mailbox client, libdatachannel peer, LSP4J endpoint, `session.*` and `command.*`.
   - `RemoteHost` for Paper; `/typhon web`, `web list`, `web revoke`.
   - The mailbox function next to the SPA; `rtc.ts`, `rpc.ts`; the connect page connecting from `s` and `k`; the status hook driven by `session.info`.
   - A console page that runs commands with `command.run` and `command.complete`, as the first end-to-end check.
   - `RemoteHost` for Fabric.
3. **Scene data.** Web viewers in `VisualFeed`, the `scene` channel, `scene.view`, the TypeScript decoder with shared fixtures.
4. **First scene.** Terrain from `TERRAIN`, plumbing from `PLUMBING`, heat slices, vents and lava from the vent state.
5. **More data.** `FIELD`, `VOLUME`, `LAVA_TILE`; the event ring buffer, `events.history`, `unrest.series`, quakes and charts.
6. **Runner.** Promote the test worlds, noise terrain, stepping loop, block saving, stdin console.
7. **Isosurfaces and volume rendering** of chambers and fields.

## Open questions for the owner

1. **Mailbox hosting.** May the mailbox run as a Cloudflare Pages Function with a Durable Object on the account that hosts `typhon-web.alex4386.me`?
2. **Native libraries on Paper.** Download libdatachannel's natives from Maven Central at start (Paper's library loader), or ship them in the jar (about 9 MB more)?
3. **Viewing permission.** Which node lets a session see the scene: a new `typhon.web.view`, or the existing inspect permission? One node for all layers, or one per layer?
4. **Scene format.** Is it fine to reuse and extend `VisualProtocol` for the web, so that adding a message raises the version for the mod too?
5. **Time limits.** Link valid 5 minutes and single-use, session cap 12 h: are these right?
6. **Event history.** Keep it in memory only (lost on restart), or save it with the world?
7. **Runner terrain.** Noise and simple shapes only, or also import real elevation data (a DEM)? An import needs a reader library, and its licence must be checked.
8. **Runner speed.** Should the runner offer faster than real time, given that `scale.time` already exists?
9. **When WebRTC cannot connect** (both sides behind strict NAT, UDP blocked): leave it out of v1, or relay through the mailbox's WebSocket later?
10. **Metres or blocks.** Should the scene open in block space (as in the game) or in true metres?
