> This note may be out of date. The source comes first: read the code before acting on anything here.

# 3D visualiser and standalone runner

Status: design, written 2026-12-11; owner answers of the same day are folded in. Nothing here is built yet.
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

## Owner decisions of 2026-12-11 (second round)

The owner answered the open questions of the first version of this note. The answers replace the
earlier design; the details of the connection and the RPC are in [web-scaffold.md](web-scaffold.md).

1. No relay or mailbox. The handshake is copy-paste: the page shows `/typhon web <offer>`, the user
   runs it, and pastes the server's reply back into the page.
2. The WebRTC natives are fetched (checksum-pinned, cached) only when `web.enabled` is on. Paper and
   Fabric alike.
3. Viewing the scene needs `typhon.web.view`. Commands keep their own permissions.
4. RPC is Connect, from shared `.proto` files: Connect's WebSocket message mapping over one data
   channel per call. LSP4J and `json-rpc-2.0` go.
5. Event history: NDJSON, append-only, one file per volcano, saved with the world.
6. Runner terrain: real elevation data and random terrain. The runner can sprint and run faster than
   real time.
7. No fallback when WebRTC cannot connect.
8. The web UI works in true metres.
9. Priority: realism of the simulation first; the web is an afterthought and stays lean.

Not answered, and kept as proposed: reuse and extend `VisualProtocol` for the web; sessions capped at
12 h.

## Parts and where they live

| Part | Module | Depends on |
|---|---|---|
| Simulation, command tree, visual wire format | `core` (as now) | nothing of web, HTTP, WebRTC or RPC |
| Handshake codec, WebRTC peer, Connect dispatcher, scene feed | `remote` | `core`, `protobuf-java` |
| Paper adapter | `server-bukkit` | `core`, `remote` |
| Fabric adapter | `fabric` | `core`, `remote` |
| Runner | `runner` (new) | `core`, `remote` |
| SPA | `server-bukkit/web/` | nothing on the Java side |
| The API | `proto/typhon/remote/v1/` | nothing |

Core keeps its rule: no web code. Its `visual` package is a byte format and a per-viewer planner. It does no I/O, so the web view can reuse it (see "Scene data").

## Connection

See [web-scaffold.md](web-scaffold.md) for the details. In short:

1. The page makes a WebRTC offer, gathers its candidates and shows `/typhon web <offer>` (at most
   240 characters; usually about 130).
2. A player or the console runs it. The server answers, gathers, and replies with a blob to copy.
   Whoever ran the command is the session's invoker.
3. The user pastes the reply into the page. ICE, DTLS and SCTP come up.
4. Every call carries the session key from the reply. Permissions are the invoker's, checked live.

Sessions end when the browser goes, at the cap (12 h), with `/typhon web revoke`, when the player
leaves, or when the host stops. There is no fallback when both networks block WebRTC.

Libraries (all MIT-compatible):

- Java peer: `tel.schich:libdatachannel-java` (MPL-2.0); natives fetched when web is enabled.
- Java RPC: `protobuf-java` (BSD-3) and our Connect dispatcher.
- Browser RPC: `@connectrpc/connect` and `@bufbuild/protobuf` (Apache-2.0).
- Browser 3D: `three` (MIT), with its add-ons.

Javalin, Jetty, the REST router, `RawHTTPCodec`, the peerfetch code, the mailbox and every
`web.connect.*`, `web.api.*` and `web.signal` key go.

## The `remote` module

What it holds:

- **Sessions.** Pending peers, expiry, revocation, `/typhon web list|revoke`. Replaces the temp tokens of `TyphonAPIAuth`.
- **Handshake.** The compact offer and answer codec, and the SDP templates.
- **Peer.** One libdatachannel peer per session:
  - one data channel per Connect call, opened by the browser;
  - `scene` (pre-negotiated, binary): scene data.
- **RPC server.** The Connect dispatcher on generated `protobuf-java` messages.
- **Scene feed.** A web viewer per session in core's `VisualFeed`, drained onto the `scene` channel.
- **Event history** is not here: core writes it (see "Event history").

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
| Paper | `TyphonScheduler` (main or region thread); the wait-on-main pattern of today's `ApiController.run` moves here | `Player#hasPermission`, only while online |
| Fabric | `server.execute` | the operator level |
| Runner | its own tick thread | console only: everything |

Handlers read state on the world thread, copy it, and encode it off that thread.
`CommandService/Run` calls the same dispatch a chat command uses, so all changes go through the command tree and its permission nodes.

## RPC surface

Connect services in `proto/typhon/remote/v1/`, package `typhon.remote.v1`. The `.proto` files are the
one source of the schema for Java and TypeScript.

### Methods

Built now: `SessionService/Info`, `VolcanoService/List`, `CommandService/Run`. Later, as the scene
needs them:

| Service / method | Kind | Result |
|---|---|---|
| `SessionService/Info` | unary | invoker, permissions, host kind, versions, protocol version |
| `SessionService/Close` | unary | ends the session |
| `CommandService/Run {line}` | unary | core `Reply`: `ok`, `lines`, `data` |
| `CommandService/Complete {line}` | unary | completions |
| `SceneService/Worlds` | unary | each world: name, `minY`, `maxY`, sea level, scales, clock |
| `SceneService/Volcanoes {world}` | unary | name, uid, summit, vents, alert level, mode |
| `SceneService/View {world, x, y, z, radius, layers}` | unary | sets what the scene channel carries (below) |
| `SceneService/Resync` | unary | sends everything in view again |
| `FieldService/Volume {world, kind, box, lod}` | unary | one coarse volume, sent on the scene channel; returns its key |
| `FieldService/Slice {world, kind, axis, pos, box}` | unary | one plane of a field, same way |
| `HistoryService/Events {volcano, from, to}` | server streaming | quakes, dike and sill events, eruptions, from the NDJSON file |
| `HistoryService/Unrest {volcano, from, to}` | server streaming | quake rate, tremor, uplift, gas flux over time |
| `LiveService/Watch {topics, filter}` | server streaming | live events, unrest samples, session notices, log lines |

Everything but `SessionService/Info` needs `typhon.web.view`; `CommandService` checks the command's
own nodes. Live topics are server-streaming calls; cancelling the call ends the subscription. The
scene does not use them: it has its own channel.

### Snapshot and live updates of the scene

A web session is a viewer like a player, with a virtual position.

- `SceneService/View` sets the viewer's focus (camera target), radius and layers. The core's `VisualFeed` then plans for it as it does for a player: nearest first, within a byte budget per tick.
- The first plan after a change is the snapshot. After that only what changed is sent: `Viewer` already keeps a content hash per key and skips what is unchanged.
- `SceneService/Resync` (or a gap the client finds) clears those hashes, which sends everything again.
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
- Far away, the client asks `FieldService/Volume` at a coarser LOD instead of sections. Each LOD level halves the resolution on each axis.
- Terrain patches use LOD levels the same way: far patches come at 8 or 16 blocks per cell.
- The budget per tick follows the channel: the sender stops when `bufferedAmount` is high and goes on when it falls (libdatachannel reports it; verify the Java API).

## three.js scene

The SPA is React. The scene uses `@react-three/fiber` and `@react-three/drei` (both MIT) around plain three.js objects and add-ons.

Space: true metres, as the physics sees it. One unit is one metre, Y up.

- x and z: block coordinates times the world's horizontal scale, from the volcano's world origin.
- y: metres above sea level. Underground one block can stand for more metres than above ground
  (`CellGrid.dyM`), so y goes through the core's own block-to-metre mapping, not a single factor.
- The server sends what core gives in metres (or the scales with the data), and the client does no
  block arithmetic of its own. Block coordinates show only in tooltips, for use in commands.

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

Camera: `MapControls` or `OrbitControls`. The camera target is sent as the `SceneService/View` focus, so the server sends what is near where the user looks.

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

Terrain, both kinds:

- Random: a height field from noise (FastNoiseLite, single file, MIT), or a plain with a cone.
- Imported: real elevation data.
  - SRTM and NASADEM `.hgt` tiles (public domain): raw big-endian 16-bit heights, 3601 × 3601 per
    1° tile. Our own reader, about 50 lines, no library.
  - GeoTIFF (Copernicus GLO-30, national LiDAR models): TwelveMonkeys `imageio-tiff` (BSD-3) reads
    the float samples; the few GeoTIFF tags (tie point, pixel scale, EPSG code) we read ourselves.
    Apache SIS (Apache-2.0) is the fallback if projected rasters need real reprojection.
  - Not GeoTools (LGPL) and not GDAL (native).
  - Lat/lon to local metres: equirectangular around the centre of the area, good to well under a
    metre over tens of kilometres. Then metres to blocks with the world's scales.
  - Copernicus data needs its attribution in the user doc when a user imports it.
- Each column filled with layers the core reads as crust: soil or sediment on top, rock, dense rock below. Then core's crust column and densities come out as in a game world.
- Sea level as a setting; water placed below it.

Stepping:

- A loop on one thread: `runtime.tick(1, budget)` then `runtime.serveAll()`, as `RuntimeRig` does in the tests.
- 20 ticks a second by default. The world's `scale.time` sets how much simulated time a tick is;
  that stays the one physical clock.
- Commands, as vanilla's `/tick`:
  - `tick rate <n>`: ticks per second (faster than real time at a fixed pace);
  - `tick sprint <duration>`: run as fast as the machine can until that much simulated time has
    passed, then back to the rate; reports ticks per second reached;
  - `tick freeze`, `tick step <n>`.
- Faster than real time changes only the wall-clock pace. Physics per tick is the same, so results
  match a run at normal pace.

Saving:

- The core store saves itself under `saveDirectory()`.
- The runner saves its block sections too, on stop and every few minutes, in one file per region. Core's `store/RegionFile` may fit (verify).

Console: stdin lines go to the command tree as the console. `typhon web` prints the link, with full rights.

What it does not have: the Paper-only engines (bombs, ash, flows, builder, caldera, landslide). Their parts of the scene stay empty.

## Event history

For VEI and statistics later. Design only.

- Core writes it, as part of the world's save: `volcanoes/<name>/events.ndjson`, next to
  `volcano.json`. It moves and dies with the volcano.
- Append-only, one JSON object per line, written by the store's writer thread (never the tick
  thread), flushed at each save.
- Each line: `t` (simulated seconds on the physical clock), `type`, and SI values:
  - `quake`: hypocentre (block and metres), moment magnitude, seismic moment;
  - `dike`, `sill`: start, stop, arrest, volume, overpressure;
  - `eruption.start`, `eruption.end`: vent, erupted volume and mass, column height;
  - `unrest`: periodic samples (quake rate, uplift, gas flux).
- A version field on the first line. Readers skip types they do not know.
- When the file passes 64 MiB, it is renamed `events-<n>.ndjson` and a new one starts.
- The web reads it through `HistoryService` (server streaming), off the simulation thread.

## Implementation steps

1. **Strip the old web UI to its scaffold.** Done on `v1-web-scaffold`.
2. **The `remote` module and the connection.** Done on `v1-web-scaffold` (2026-12-11): copy-paste
   handshake, natives on demand, Connect dispatcher, `.proto` files and generation, on Paper and
   Fabric. The mailbox Worker, LSP4J and `json-rpc-2.0` are gone. See
   [web-scaffold.md](web-scaffold.md), "State of the build".
3. **Scene data.** Web viewers in `VisualFeed`, the `scene` channel, `SceneService/View`, the
   TypeScript decoder with shared fixtures.
4. **First scene.** Terrain from `TERRAIN`, plumbing from `PLUMBING`, heat slices, vents and lava from
   the vent state. In metres.
5. **More data.** `FIELD`, `VOLUME`, `LAVA_TILE`; the event history, `HistoryService`, quakes and
   charts.
6. **Runner.** Promote the test worlds, noise and imported terrain, stepping with `tick`, block
   saving, stdin console.
7. **Isosurfaces and volume rendering** of chambers and fields.

## Interactive interface (owner goal, 2026-12-12)

Not scheduled. It starts once the Minecraft side works properly and core can run on its own.

The owner wants an interactive simulation interface about as capable as Universe Sandbox 2.
Design our own interface; do not copy that game's look.

What it should do:

- A 3D cut-away of the volcano: chamber, conduit, dikes, sills, stress field, isotherms, water
  table and deposit layers (the inspect layers in 3D).
- Select a volcano, body or conduit and see its live physical values: pressure, conduit radius,
  flux, velocity, viscosity, gas fraction, fragmentation depth, margin to flank failure.
- The manual and guided inputs as controls. On a change it shows which lever moved (conduit
  widened, flow turned to a fragmented jet, and so on), and why a combination is impossible.
- A preview before applying, run on the coarse model (forecast, campaign plans).
- Time controls: pause, speed, sprint; rewind from snapshots in the standalone runner.
- Graphs over time: pressure, eruption rate, quake count, deformation.
- Tools: place a volcano, change the supply, set campaign goals.

Until then, products and plumbing work should export the values above through core, so the
interface has its data when it is built.
