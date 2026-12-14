> This note may be out of date. The source comes first: read the code before acting on anything here.

# Community frameworks for the v1 plan

Survey of 2026-12-11. Versions, licences and dates were checked on that day (Modrinth API, GitHub, Maven, javadoc, local jars).
Owner rule of 2026-12-11: use existing work where it fits; do not reinvent the wheel.

Read with:
- `docs/v1/block-palette.md`, mainly "Owner decisions of 2026-12-11";
- `docs/ai/mod-experience-ideas.md`.

## Owner decisions of 2026-12-11

Answers to this survey's questions. Where a section below differs, this block wins.

- **Polymer for native `typhon:` blocks with vanilla clients (D1):** skipped.
- **Where `palette.cells` lives (D5):** our own core region layer on both hosts. See "Store for `palette.cells`".
- **Optional server resource pack:** offer it.
  - Default host: a release asset of this repository on GitHub.
  - A config option lets an admin host it elsewhere and give that URL.
- **Datapack from the plugin jar:** one small pack is worth it. See "Datapack". Dropping Spigot is fine: 0.9.x already needed Paper.
- **Display entities:** virtual, sent as packets only to players near them. See "Bombs and display-entity models".
- **Do mod blocks become air when the mod is removed on 26.x:** the owner does not know. Test it.
  - Tested in step 13 (game test `aBlockOfAnAbsentModLoadsAsAir`): yes, a saved chunk's unknown palette entry loads as air. See `docs/v1/block-palette.md`.
- Still open: the Stardust licence of Terralith and Continents, and biome painting for ash fog.

### Store for `palette.cells`

A new layer `palette.cells` in core's own region store, the same on Paper and Fabric.

Why:
- One implementation. Core already writes entries from the `BlockWriter` receipt.
- Reconcile on section load already does the expected-id check: the block world wins.
- The `BlockFormEvent` check must read from memory without a lock anyway. A chunk store would need an in-memory copy as well.
- Nothing goes into chunk NBT. After removal only an inert `typhon/` folder is left.

Rejected:
- **Paper chunk PDC:** Paper only, and no hook to write back before a Folia autosave. Its one strength, saving together with the chunk, stays a fallback: a Paper-only mirror, if live tests show wrong read-backs after crashes.
- **Fabric chunk data attachment:** Fabric only. Every change resends the whole chunk value to every watcher, too much during an eruption.

Format:
- Per region file, a table of entry names with their expected vanilla id. No ordinals.
- Per section, a small palette with packed indices; index 0 means "no entry".
- Sent over `typhon:visual` from the published view, to clients that sent the Hello.

The current `LayerStore` needs four changes for this layer:
- **(a)** On column load, load the region if its file exists. Keep an index of existing files, so there is no disk access otherwise. Load off-thread, reconcile on the chunk's thread. Until then, blocks fall back by id.
- **(b)** `keep()` holds a region while any of its columns is loaded. Otherwise idle unload drops cells under a player.
- **(c)** Publish cells per region bucket, not in the `FieldView` map that is copied whole on each publish.
- **(d)** On column unload, save the layer's dirty regions. Otherwise a crash loses up to one autosave interval of entries, and that ash reads by id and can harden.

### Datapack

Ship one small built-in pack, `typhon_datapack/`, with only what the Paper API cannot do:
- a `typhon:haze` world clock;
- a `typhon:sulfate_veil` timeline with sky, fog and cloud colour tracks; keyframe 0 is neutral;
- that timeline added to `#minecraft:in_overworld` (`replace: false`).

Physics sets and pauses the clock from the aerosol load. Vanilla clients see the veil with no mod and no resource pack.

Why only this:
- Paper's `TimelineRegistryEntry.Builder` has no attribute tracks, and there is no biome builder (checked in paper-api 26.3).
- Damage types, dialogs, clocks and game events are in the Paper API. Item models, sounds and translations are resource-pack assets.
- Damage types stay out of the pack, so disabling it cannot remove them: the Paper builder in the bootstrapper and the Fabric mod's own `data/`, both from one core table. Code falls back to vanilla damage sources.

Delivery:
- Paper: `paper-plugin.yml` with a `PluginBootstrap`; `DATAPACK_DISCOVERY` with `autoEnableOnServerStart(true)` and position top.
  - A config switch, read from the data folder in the bootstrapper, skips it.
  - The migration moves the permissions block and turns `softdepend` into `dependencies.server` entries.
- Fabric: `ResourceLoader.registerBuiltinPack(...)` (resource-loader v1) with `DEFAULT_ENABLED`. v0's `ResourceManagerHelper` is deprecated.
- Registry contents load at server start only.

Ash-fog biomes are not in this pack. If biome painting is ever wanted, make the biomes virtual: register them so clients know them, and send them only in packets near the plume, through the same packet layer as the virtual displays. Nothing goes into chunks.

To test live:
- clock scope (per world or server-wide) and what a joining player gets;
- an unknown clock in level data after removal;
- the order of the timeline against biome and weather;
- whether `autoEnableOnServerStart` re-enables a pack an admin disabled.

## Licence note

- The brief judged "GPL fit" against GPL-3.0.
- The repository `LICENSE` is now MIT (commit d872b7d, "relicense to MIT").
- What this changes:
  - MIT, Apache-2.0, BSD and LGPL libraries: fine. They can be dependencies, and LGPL jars can be jar-in-jar'd if they stay separate and replaceable.
  - GPL libraries (PacketEvents, EntityLib, WorldEdit): a compileOnly soft dependency on a separately installed plugin is common practice. Shading one into our jar would make that jar GPL.
  - Copying GPL code (Sound Physics Remastered, Camera Overhaul, FT's Geology) into MIT files is not allowed. Read them for ideas only, or ask the authors.
  - All Rights Reserved APIs (JourneyMap, Simple Voice Chat, LambDynamicLights, Serene Seasons): compileOnly and never shipped. Under MIT there is no GPL linking question.
- See open question 1.

## Palette blocks and vanilla-compatibility mode

Use:
- **Fabric API data generation** (Apache-2.0, already a dependency) for blockstates, models, item model definitions, lang, loot tables and tags of the ~20 mod blocks.
  - Saves hand-written JSON.
  - Tag `base_stone_overworld` only on purpose: it changes ore placement and carvers.
  - Ore on two host textures: draw full textures, or write one custom `ModelTemplate` with an overlay element.
- **Blockbench** (tool) for the charred-log model and any non-cube model. Commit the `.bbmodel` sources.
- **Own** `palette.cells` store, side channel and client-side state swap. Nothing existing maps a vanilla block at a position *up* to a mod block.
  - Polymer, CraftEngine, Nexo/Oraxen/ItemsAdder all do the reverse: their ids are in the save, and they map them *down* for vanilla clients.
- **Own** conversion command `/typhon palette vanilla`. No library gives removal safety for `typhon:` ids.

Skipped by the owner (D1):
- **Polymer Core** (LGPL-3.0, Fabric, 0.18.8+26.3) for a Fabric server that stores *real* `typhon:` blocks and still lets vanilla clients in:
  - `PolymerBlock.getPolymerBlockState(state, PacketContext)` picks the stand-in per player;
  - `PolymerClientDecoded` plus a handshake check gives the real block to clients that have the mod;
  - Polymer rewrites every block packet path and hides the entries from registry sync.
  - Do not use `canSyncRawToClient`: it is for tags. The client-side docs are marked incomplete; read the source.
  - Saves our own packet rewriting and registry hiding for this one case. It saves nothing for Paper or for the vanilla-compat mode.

Do not use:
- **polymer-blocks**, CraftEngine, Nexo, Oraxen, ItemsAdder: they texture note-block or tripwire states through a forced pack. That breaks "vanilla clients see real vanilla blocks".

Proposed design changes for the owner (`docs/v1/block-palette.md`):
- **D1.** Add a third Fabric server setup, "native with vanilla clients", built on Polymer. Skipped by the owner on 2026-12-11.
- **D2.** Keep vanilla-compat mode on our own store and channel. Polymer does not replace them, because the mode keeps vanilla blocks in the save.
- **D3.** The registry-sync question for the mode (modded client with `typhon:` blocks joining a server without them) is *not* answered by `polymer-reg-sync-manipulator`. It only changes what the server sends. Test it with a Fabric client gametest.
- **D4.** Replace the "Each block needs" hand list with datagen providers.

## Paper side channel and pack hosting

Use:
- **Own** `typhon:visual` channel over Bukkit plugin messaging. No Paper API or plugin tells modded clients what a vanilla block really is.
  - Initial send on `PlayerChunkLoadEvent`, deltas on writes. Under Folia it runs on the player's region thread, so it reads the published view and takes no lock.
- **Fabric API networking** (`CustomPacketPayload`, `PayloadTypeRegistry.clientboundPlay()`) for the Fabric side. Already in use.
  - Fabric API has no client block-update event; the swap after single block updates needs a mixin on `ClientLevel` or `ClientPacketListener`.

Store: our own core region layer (D5, settled). See "Store for `palette.cells`".
- **Paper chunk PDC:** rejected as the store. Paper only; no write-back hook before a Folia autosave. Kept as a possible Paper-only mirror if crashes give wrong read-backs.
- **Fabric Data Attachment API:** rejected as store and transport.
  - Checked in the bytecode of fabric-data-attachment-api-v1 2.2.38: `.persistent` goes into chunk NBT; `.syncWith` skips clients without the type and sends right after the chunk packet.
  - But every change resends the whole chunk value to every watcher, and it is Fabric only.

Pack hosting (owner, 2026-12-11: offer an optional pack):
- Default: a release asset of this repository on GitHub. A config option takes another URL.
- Paper: `Player#sendResourcePacks(ResourcePackRequest)` with that URL and its hash. Paper does not host packs.
- Fabric servers send the same URL. `polymer-resource-pack` and `polymer-autohost` were only worth it with D1, which is skipped.

Do not use:
- **ProtocolLib**: not needed. Packet work for virtual displays is in "Bombs and display-entity models". `Player#sendBlockChange` covers small temporary block overrides.

## Ash hardening in water

Use:
- **Paper `BlockFormEvent`** (built in). Paper fires it on all three hardening paths: `onLand`, `getStateForPlacement`, `updateShape` (checked in the 26.3 server jar and in Paper main).
  - Cancel when the position is in `palette.cells`. Match by position, not by type.
  - Keep the listener O(1): `updateShape` fires on every neighbour update next to water.
  - Worldgen placement hardens with no event.
- **Paper `EntityChangeBlockEvent`** for ash that falls:
  - at fall start, move the entry into the `FallingBlock` PDC;
  - at landing, book it at the landing position.
  - Handle `EntityDropItemEvent` and `EntityRemoveEvent` for falls that never land.
  - Do not cancel the landing event: the block is then lost.
- **Fabric:**
  - With our own `typhon:ash` block (native, or D1): no work, as long as it does not extend `ConcretePowderBlock`.
  - With real concrete powder (the mode): one small mixin.
    - Hook `onLand`, and wrap the `touchesLiquid` call in `updateShape`.
    - Also wrap the water check in `FallingBlockEntity.tick`, or ash stops at the water surface.
    - Do not hook the static helpers. No library or Fabric API event exists for this.

Nothing at datapack level: hardening follows the `#minecraft:water` fluid tag, and changing it breaks water.

## Bombs and display-entity models

Owner decision of 2026-12-11 on how a bomb looks:
- Physics gives each bomb its size, shape (spindle, ribbon, bread-crust, cow-dung), spin, drag and in-flight cooling. What lands is written by physics (spatter, scoria, crater).
- The displayed size uses the player scale, 1 m per block, like player buildings. Trajectories stay at world scale. A setting switches the displayed size to true world scale.
- Vanilla: virtual block displays with continuous scale, interpolated spin, brightness from temperature, and `magma_block` turning to dark rock as it cools; squashed on landing. Blockbench models with the optional pack.
- Mod: per-shape models with variation, glow by temperature, crust cracks opening in flight, trails, splat or shatter on impact.

Owner decision of 2026-12-11: display entities are **virtual**.
- Applies to volcanic bombs, ash plume fallbacks and impact markers.
- The server keeps the record in its own state. The simulation already knows each bomb's trajectory.
- Players only get packets: add entity, entity data, move or teleport, remove.
- No real entity in the world: nothing saved, nothing ticked, no entity cap, no chunk binding.
- Vanilla clients see them without any mod. Modded clients get our own data instead, and no entity packets.

Checked on 2026-12-11 (GitHub, raw source, Maven metadata, Spigot Jira, `javap` on paper-api 26.3.build.273).

### Display content (both hosts)

- one `item_display` per bomb with `item_model` if a pack is present;
- otherwise 1 to 4 `block_display` of vanilla blocks;
- explicit view range and width/height;
- brightness 15 for hot bombs, kept fixed.

### Paper: vendored FancySitula

Use **FancySitula** (FancyInnovations/FancyPlugins, `libraries/packets`, MIT):
- Packet wrapper behind FancyHolograms and FancyNpcs.
- Has block, item and text displays with every display data field (interpolation, transform, brightness, view range).
- Finds the `Display.DATA_*` accessors by field name, so no hard-coded indices.
- One NMS impl module per Minecraft version (paperweight-userdev). 26_3 is release-grade; 26_4 is on 26.4 pre-release 1 only.

Why vendor:
- The published Maven artifact is still 0.0.13 (2024-12). No 26.x build is published.
- Take `packets-api` and the 26_3 impl only. Keep the MIT notice.

Vendoring work:
- Replace the FancyAnalytics logger (`IFancySitula.LOGGER`) with our own. Its licence is not confirmed.
- Cut the per-version factories (`PacketFactory`, `EntityFactory`, ...) down to the modules we keep.
- Adds paperweight-userdev and a Java 25 toolchain to the `server-bukkit` build.

Fixes we must make:
- **Entity ids.** `FS_Entity` uses a static counter starting at `Integer.MAX_VALUE / 2`. Every copy starts at the same value, so ids collide with FancyHolograms or FancyNpcs on the same server. The counter is also not atomic.
  - Always set the id from `Bukkit.getUnsafe().nextEntityId(world)` (in the 26.3 jar), or from the NMS counter in our impl.
  - Only after that is creating entities off the main thread safe (Folia).
- **Moves.** FancySitula only has the full teleport packet (about 65 bytes). No `MoveEntity.Pos` or `EntityPositionSync`.
  - Either add one small impl class per version for relative moves (read Polymer's move logic for ideas, do not copy it),
  - or start teleport-only and measure the bandwidth.

Our own code on Paper:
- a small `VirtualDisplay` interface (spawn, update data, move, remove) over FancySitula;
- view tracking: send on entering range and on `PlayerChunkLoadEvent`; remove on leaving, world change and quit;
- skip modded clients: check `Player#getListeningPluginChannels` for our channel;
- defer spawns for a joining player until `PlayerRegisterChannelEvent` or a short grace period. A Fabric client registers its channels after the join.

Maintenance: one impl module per Minecraft release. Upstream has kept pace so far (1_21_6 to 26_4) because FancyHolograms needs it. We pull each update by hand.

Fallbacks:
- If FancySitula is abandoned: our own paperweight-userdev module, started from its MIT 26_3 classes.
- **PacketEvents** (GPL-3.0, 26.4 in v2.15.0): optional second backend only, as a separately installed plugin. Never shaded.
- A real hidden entity (`setPersistent(false)`, `setVisibleByDefault(false)`, `showEntity`): last resort only, on a version where the packet backend is off, and only if the owner accepts it. It still ticks, sits in a chunk, counts toward caps, is seen by limiters and `/kill @e`, and is bound to a region thread on Folia.

Paper has no packet-only entity API. SPIGOT-7662 asks for one and is still open; the maintainers point to the hidden-entity workaround above.

### Fabric: polymer-virtual-entity

Use **polymer-virtual-entity** (LGPL-3.0, 0.18.8+26.3; 0.19.0+26.4-rc-1 out):
- Bundle it unmodified with Jar-in-Jar, together with `polymer-common` (LGPL). Keep the licence text. Do not copy its sources.
- Polymer's environment is `*`, so the nested jars also load on modded clients. Harmless.
- Patbox ports within days. Per-version cost for us is low.

How we use it:
- One `ElementHolder` per bomb (or per burst) with `BlockDisplayElement` / `ItemDisplayElement`.
- Attach it with `ManualAttachment`, position from the simulation. Not `ChunkAttachment`: that is fixed to one chunk, and bombs landing chunks away would be missed.
- `ManualAttachment` tracks nothing. Our tick:
  - computes viewers with `PlayerLookup.around`;
  - calls `startWatching` / `stopWatching`, also on dimension change;
  - calls `holder.tick()` on keyframe ticks.
- Override `startWatching(ServerGamePacketListenerImpl)` to return false when `ServerPlayNetworking.canSend` our payload. Those players get our payload. Defer briefly after join as on Paper.
- `destroy()` when the bomb lands.
- Polymer allocates ids from the vanilla counter, bundles spawn packets, and picks `MoveEntity.Pos` (step under about 8 blocks) or `EntityPositionSync` on its own.

Do not use on Fabric: our own Mojang-mapped packets (private accessors, access wideners, re-implements Polymer; fallback only), real hidden displays, PacketEvents or EntityLib.

### Flight animation (both hosts)

A display cannot draw a parabola from one packet: its position and transform interpolation are linear. Stepped paths only curve living entities.

Chord keyframes:
- Set teleport duration to T in the spawn data, T about 4 to 5 ticks near players, up to 10 far away.
- Every T ticks send the position the simulation predicts for t+T. The client then arrives with the server instead of one segment late.
- Sag error is g′·T²/8, with g′ the gravity the display shows in blocks per tick².
  - Corrected 2026-12-14 (products P4): bombs are not drawn in real time. g′ = g·s²/m, with s the
    physical seconds a display tick stands for and m the metres per block.
  - At the defaults (s = 0.5 s from `display.bombTimeScale` 0.1, m = 10) g′ is 0.25 blocks/tick²:
    about 0.5 blocks at T=4, 2 blocks at T=8. A 1 s flight arcs about 12 blocks high, so the chord
    stays within a few percent of the arc.
  - The 5 cm at T=4 above was real gravity at real time and 1 m per block.
- Tumble: rotation with interpolation duration T, restarted each keyframe, steps under 180 degrees.
- Despawn many bombs with one remove packet.

Rough load per viewer, 300 bombs at T=5: about 15 KB/s with relative moves, about 80 KB/s teleport-only.

To measure on the live test server:
- whether displays interpolate relative moves over the teleport duration like teleports;
- whether the 0 to 59 tick cap on teleport duration applies to synced data (the 26.3 bytecode clamps only when loading NBT);
- packet and bandwidth load, and holder count on Fabric.

### Mod side

- A plain renderer.
  - Baked JSON models from Blockbench, registered with `ExtraModelKey`.
  - Submitted in `LevelRenderEvents.COLLECT_SUBMITS` from the bomb records, not one entity each.
  - Standard render types, so Iris and Sodium stay safe.
- **Blockbench** for the per-shape models. Animated Java or BDEngine only if an artist wants them as editors; convert the output once into our own small format.

Do not use:
- BetterModel, ModelEngine, GeckoLib, AzureLib, Flywheel, BIL. None drives motion from external physics, and most need a pack or a newer port.
- EntityLib: GPL-3.0 and meant to be shaded, no standalone plugin, no stable 26.x release.
- ProtocolLib: GPL-2.0, untyped packets, dev builds only on 26.x.

Saves: no model engine and no packet layer to write. Our own code stays the ballistics, the view tracking and the keyframe scheduler.

## Mod rendering

Base layer:
- **Fabric API rendering modules** (already a dependency):
  - `FluidRenderingRegistry` (model-based on 26.4) for the lava surface;
  - `LevelRenderEvents` for plumes, fountains and lightning;
  - `PictureInPictureRendererRegistry` for 3D views in screens;
  - particles-v1.
  - No sky, fog or cloud hook.

Compatibility:
- **Sodium** (PolyForm Shield; never bundle or copy):
  - honours Fabric fluid handlers and has the renderer API built in;
  - mixins into vanilla fluid rendering or meshing are bypassed;
  - its config API can host a Typhon page.
- **Iris API** (LGPL-3.0), compileOnly behind `isModLoaded`:
  - `assignPipeline` for every custom `RenderPipeline`;
  - `isShaderPackInUse` to switch fog and haze to fallbacks.
  - Iris has no lava program; check that v0.4 methods exist in the 26.3 build.

Optional:
- **Distant Horizons API** (LGPL-3.0, 7.x): tint DH fog with haze. A coarse opaque box-group silhouette for far plumes.
- **LambDynamicLights**: lights from moving glow (bombs, fountain columns, PDC fronts) through `DynamicLightBehavior`. Custom licence, compileOnly only, never bundled.
- **Camera Overhaul**: if present, push our quake into its `ScreenShakes` slots by reflection. Otherwise our own small camera mixin. Do not copy its GPL code into MIT files.
- **Vanilla environment attributes, timelines and world clocks** (our built-in datapack, see "Datapack"):
  - sulfate veil on vanilla clients, scrubbed by setting a custom clock;
  - Paper: discovered from the jar; Fabric: `ResourceLoader.registerBuiltinPack` (resource-loader v1);
  - damage types are not in the pack;
  - registries load at server start only;
  - ash-fog biomes, if ever wanted: virtual, sent by packet only, never painted into chunks.
- **Model `light_emission`** for hot faces on vanilla render types. Check that it works on blocks in 26.3 (MC-280080).

Reference only:
- Better Clouds (MPL-2.0): cloud renderer on Blaze3D, DH and shader-pack presets.
- Polytone (GPL-3.0+): fog and sky colour hooks on 26.3. Read only.
- Particle Rain (MIT): falling ash as particles.

Compatibility test matrix: Bobby, Voxy, SFCR, Dynamic Clouds, Cirrus, Sodium Extra.

Build our own: lava surface, plume and ash volumes, fountains at scale, in-plume lightning, haze and sky colour (mixin), camera shake.

Do not use:
- Veil, Lodestone: 1.21.1 only.
- Flywheel: no 26.3 build; off under Iris.
- AAA Particles: 26.1.2 only.
- Photon and LumenFX: CC BY-NC-SA.
- Simple Clouds.

Vanilla fallbacks:
- `text_display` coloured quads for a coarse plume, virtual like the bombs (see "Bombs and display-entity models");
- `Player#sendPotionEffectChange` (fake, client only) for ash fog;
- `strikeLightningEffect`, rate-limited.
- The world-border vignette is red, not ash grey. Off by default.

## Sound

Use:
- **Fabric API sound module**: `FabricSoundInstance.getAudioStream` with `EMPTY_SOUND` for procedural audio.
  - Streams use the small streaming channel pool.
  - Fill a ring buffer on our own thread.
- **OpenAL EFX through LWJGL** (bundled with Minecraft) for distance low-pass and muffling. One accessor mixin on `Channel`.
- **Paper:** per-player scheduled `playSound` with resource-pack event ids and baked near/mid/far variants.
  - `Player.playSound` has no server range check.
  - For long range, play the sound a few blocks from the player in the vent's direction.
  - Pitch is clamped to 0.5 to 2.0.
- **Recordings (CC0):**
  - Felix Blume, Yasur (Freesound 663040): far and mid booms;
  - Hendrik, Yasur small eruption (176589);
  - e__, Kilauea lava lake (172936);
  - RTB45 seeps (415608, 415609): CO2 seeps, not mud volcanoes.
  - Convert to mono OGG.

Optional:
- **JSyn** (Apache-2.0, JitPack) for synthesis once grains or reverb pay off. Non-real-time mode with our own device manager.

Compatibility:
- **Sound Physics Remastered**: overwrites `AL_DIRECT_FILTER` and the aux sends on every source at play. If it is loaded, do not set them; fold our filtering into gain or baked variants.
- **Audio Improvements**, **Wavefront**, **Distant Thunders**: they delay sounds too. Detect them and avoid double delay. Use our own sound event for volcanic lightning.
- **Presence Footsteps**: give our blocks fitting `SoundType`s; optionally ship a `blockmap.json`.

Build our own:
- the delay queue on our physical clock;
- km-scale absorption and wind shadow (core `AcousticEvent`);
- deafness and muffling;
- the synthesis.

Do not use:
- BBC Sound Effects: non-commercial licence.
- Simple Voice Chat and Plasmo Voice: only reach their own users; SVC is ARR.
- TarsosDSP, AmbientSounds.
- USGS media: little usable audio; good for parameters.

## UI and config

Use:
- **Vanilla `Screen` and widgets** plus `PictureInPictureRendererRegistry` for cross-sections and drum plots.
- **Mod Menu** (MIT), already integrated; bump to 21.0.3.

Optional:
- **YACL** (LGPL-3.0+, 26.3 and 26.4) when the config outgrows the current small screen. It can build a server-settings screen from a schema at runtime; the sync stays ours. Pick YACL or Cloth Config, not both.
- **Sodium config API** for a video-settings page.
- **Paper Dialog API** for settings forms on vanilla clients; `MapCanvas` for simple drum plots.

Do not use:
- owo-lib: no 26.3 build.

## Maps

Use:
- A thin map-marker interface in core, with one adapter per map, all soft dependencies, never bundled:
  - **BlueMap API** (MIT, 26.3 and 26.4, both hosts). Markers are not persistent; rebuild on every `onEnable`.
  - **squaremap** (MIT, 26.3).
  - **Pl3xMap** (MIT, 26.3). No separate API jar; compile against a build.
  - **Dynmap** last (Apache-2.0). 26.x only in community pre-releases.
- **Vanilla filled maps** (Paper `MapRenderer`, Color API) for an in-game hazard map for vanilla players.
- **Vanilla locator bar** for vent markers on vanilla clients: an invisible, non-persistent armor stand with `waypoint_transmit_range`. Not tested.
- **Xaero's**: chat waypoint-share lines only. Works from Paper, no code coupling.

Optional:
- **JourneyMap API** client plugin (ARR) for hazard polygons on the modded client. No 26.3 API artifact on Maven; may need a build from source.

Do not use: FTB Chunks, Surveyor.

## Tectonic setting inference

Use:
- **Vanilla noise router on Fabric** (game code, no mixin). The 26.3 shape differs from older docs:
  - `randomState().createClimateSampler(SamplerContext.EMPTY_UNCACHED).sample(qx, qy, qz)`;
  - `randomState.sampleBlockValueUncached(router.ridges(), x, y, z)`, with the router from `NoiseBasedChunkGenerator.generatorSettings().value().noiseRouter()`.
  - It reads whatever the world really uses (Terralith, Tectonic, Lithostitched).
- **The same classes on Paper** through a small reflective adapter. 26.x is unobfuscated, so the names match Fabric.
- **Biome tags** through `vanillaBiomeProvider().getBiome(...)` as the fallback. Build tag keys from strings. `terralith:volcanic_peaks` and `caldera` are direct hints.
- **Own classifier** in core, on relative values around the vent. No project infers plates from an ordinary world.

Reference:
- FT's Geology `TectonicMap` (GPL-3.0; ideas only under MIT): Voronoi plates with seeded drift; boundary type from relative velocity.
- Terrain Recast (Apache-2.0, archived), TerraFirmaCraft (EUPL).

Compatibility test targets: Tectonic (+ Terratonic), Lithostitched, Terralith, Continents.
- Terralith and Continents carry a licence clause against using them to "test, debug or augment" AI systems. See open question 6.

Not useful: Paper `BiomeParameterPoint` (only during generation, and needs a provider set in `bukkit.yml`).

Proposed design changes:
- **D6.** The noise sampler must be read on the server. The client has no `RandomState`, so the setting goes over the side channel if the client needs it.

## Weather, seasons, sculk, tech mods

Use:
- **Vanilla weather**: rain and thunder state multiply the biome-downfall recharge already in `Groundwater`.
  - Paper has no biome precipitation API: use `Block.getTemperature()` for snow versus rain.
  - Multipliers go in `Settings` with sources.
- **Sculk:** vanilla `resonate_1..15` game events, frequency = felt intensity.
  - Use a null source, so shriekers stay silent.
  - Emit on a 16-block grid in loaded chunks near players, about once per sensor active period.
  - No registration on either host.
  - Optional on Fabric: a real `typhon:earthquake` event with `VibrationFrequencyRegistry`. Not on Paper: there is no frequency API, so frequency would be 0.

Optional:
- **Serene Seasons** (ARR), then **Ecliptic Seasons** (BSD-3 code), on Fabric only, behind one "season source" interface. Read the season phase; poll, do not subscribe to the event.
- **Transfer API** (Fabric API) for hot water or steam, plus **Team Reborn Energy** (MIT) as a soft dependency. Low priority.
- **Create Fly** (unofficial Create, 26.3 beta): register a `BoilerHeater`, or just tag our vent block `create:passive_boiler_heaters`. Official Create has no 26.x build.
- Admin restore: WorldEdit API (pre-eruption clipboard), CoreProtect API v13 or Ledger API with source `#typhon`. Bounded, off by default.

Compatibility:
- **Disasterpiece** (ARR): `/disaster undo` can revert our cells. Treat world changes we did not make as external edits.

Do not use: FAWE (no Folia; async queue), Fabric Seasons, Weather2, Paper season plugins, TFC Volcanoes, Alex's Caves.

## Checked projects

Fit is 1 (no fit) to 5 (exact fit). Licence fit is judged for an MIT project that may also be GPL.

| Project | Platform | 26.x (verified) | Licence | Fit for us | Maintained | Fit | Recommendation |
|---|---|---|---|---|---|---|---|
| Polymer Core (+ client decode) | Fabric | 26.3, 26.4 | LGPL-3.0 | yes | active | 4 | skipped (D1) |
| polymer-reg-sync-manipulator | Fabric | 26.3, 26.4 | LGPL-3.0 / MIT | yes | active | 2 | only as part of Polymer |
| polymer-virtual-entity | Fabric | 26.3, 26.4 rc | LGPL-3.0 | yes, jar-in-jar | active | 5 | use (virtual displays, Fabric server) |
| polymer-resource-pack + autohost | Fabric | 26.3, 26.4 | LGPL-3.0 | yes | active | 2 | skip (D1 skipped) |
| polymer-blocks | Fabric | 26.3, 26.4 | LGPL-3.0 | yes | active | 1 | reject |
| Server Translations API | Fabric | 26.3 only | MIT | yes | lags 26.4 | 2 | watch |
| Fabric API datagen | Fabric build | 26.3, 26.4 | Apache-2.0 | yes | active | 5 | use |
| Fabric API networking | Fabric | 26.3, 26.4 | Apache-2.0 | yes | active | 5 | use (already) |
| Fabric Data Attachment API | Fabric | 26.3 (bytecode) | Apache-2.0 | yes | active | 2 | rejected for `palette.cells` |
| Fabric client gametest API | Fabric | documented to 26.2 | Apache-2.0 | yes | active | – | use for compat tests |
| Paper BlockFormEvent | Paper | 26.3 | host API | yes | active | 5 | use |
| Paper EntityChangeBlockEvent | Paper | 26.3 | host API | yes | active | 4 | use |
| Paper sendBlockChange, ITEM_MODEL, packs | Paper | 26.3 | host API | yes | active | 4 | use |
| Paper real hidden display entities | Paper | 26.3 | host API | yes | active | 1 | reject (last-resort fallback) |
| FancySitula (FancyPlugins) | Paper | 26.3, 26.4 pre | MIT | yes, vendored | active | 4 | use (virtual displays, vendored) |
| Paper chunk PDC | Paper | 26.x | host API | yes | active | 2 | rejected for `palette.cells` (fallback mirror) |
| Paper datapack discovery | Paper | 26.3 (jar) | host API | yes | active | 4 | use (paper-plugin.yml + bootstrapper) |
| PacketEvents | Paper, Fabric | 26.1–26.4 | GPL-3.0+ | soft dep only | active | 3 | optional second backend (Paper) |
| EntityLib | Paper | unclear | GPL-3.0 | shade only, so no | snapshots | 1 | reject |
| ProtocolLib | Paper | dev builds | GPL-2.0+ | soft dep only | active | 1 | reject |
| CraftEngine | Paper | to 26.3 | GPL-3.0 | – | active | 1 | reject |
| Nexo / ItemsAdder / Oraxen | Paper | partly | paid, closed | no | active | 1 | reject |
| Animated Java | tool | 26.3 | AGPL-3.0 (tool) | output ours | active | 2–3 | optional editor |
| BDEngine | tool | to 26.4 | closed EULA | output ours | active | 2 | optional editor |
| Vanilla display entities (virtual, packets only) | both | 26.3 | vanilla | yes | – | 5 | use |
| BetterModel | Paper, Fabric server | to 26.3 | MIT | yes | active | 2 | watch |
| Blockbench | tool | 26.3 format | GPL-3.0 (tool) | output ours | active | 4 | use |
| BIL (Blockbench Import Library) | Fabric | 26.3 | LGPL-3.0 | yes | single dev | 3 (with Polymer) | skip for now |
| GeckoLib | Fabric | 26.3 stable, 26.4 alpha | MIT | yes | active | 2 | reject |
| AzureLib | Fabric | 26.3, 26.4 | MIT | yes | active | 2 | reject |
| Plain Fabric renderer + baked models | Fabric | 26.3 | Apache-2.0 | yes | active | 4 | use |
| ModelEngine 4 | Paper | 26.3 | paid, closed | no | active | 1 | reject |
| Flywheel / Vanillin | Fabric | 26.1 only | MIT | yes | active | 1–2 | watch |
| Fabric API rendering modules | Fabric | 26.3, 26.4 | Apache-2.0 | yes | active | 4 | use |
| Sodium | Fabric | 26.3, 26.4 | PolyForm Shield | compat only | active | 5 | compat target |
| Iris API | Fabric | 26.3, 26.4 | LGPL-3.0 | compileOnly | active | 4 | optional (required for "works with Iris") |
| Distant Horizons API | Fabric | to 26.3 | LGPL-3.0 | compileOnly | active | 3 | optional |
| Veil | Fabric | no | LGPL-3.0 | yes | 1.21.1 only | 2 | watch |
| Lodestone | NeoForge | no | LGPL-3.0 | yes | 1.21.1 only | 1 | reference |
| AAA Particles | Fabric | 26.1.2 only | MIT | yes | active | 2 | watch |
| Photon / LumenFX | NeoForge / Fabric | yes | CC BY-NC-SA | no | active | 2 | reject |
| LambDynamicLights | Fabric | 26.3, 26.4 | Lambda (custom) | compileOnly only | active | 4 | optional |
| Better Clouds | Fabric | 26.3, 26.4 beta | MPL-2.0 | yes | active | 2 | reference |
| Simple Clouds | NeoForge | no | PolyForm Perimeter | no | dormant | 1 | reject |
| SFCR / Dynamic Clouds / Cirrus | Fabric | to 26.3/26.4 | MIT / ARR / ARR | – | active | 1 | compat target |
| Visuality / Particle Rain | Fabric | 26.3, 26.4 | MIT | yes | active | 2 | reference |
| Camera Overhaul | Fabric | to 26.3 | GPL-3.0+ | reflection only | active | 3 | optional |
| Polytone | Fabric | to 26.3 | GPL-3.0+ | read only | active | – | reference |
| Voxy | Fabric | 26.1.x seen | not checked | – | beta | – | compat target |
| Bobby | Fabric | to 26.3 | LGPL-3.0 | – | active | 2 | compat target |
| Env. attributes, timelines, clocks | datapack | 26.x | vanilla | yes | – | 4 | use (built-in pack) |
| Paper visual fallbacks (dialogs, maps, effects) | Paper | 26.3 | host API | yes | – | 4 | use |
| Model light_emission | client assets | not checked | vanilla | yes | – | – | check on 26.3 |
| Sound Physics Remastered | Fabric | 26.3, 26.4 | GPL-3.0 | compat only | active | 3 | compat target |
| Wavefront | Fabric | 26.3 claimed | GPL-3.0, no source | – | new | 2 | watch |
| Audio Improvements | Fabric | to 26.2 | LGPL / GPL mixed | – | active | 2 | detect |
| Distant Thunders | Fabric | 26.3 | MIT (no file) | – | active | 1 | compat check |
| Sound Physics Perfected | Fabric | 26.3, 26.4 | MIT | – | active | 2 | compat target |
| Fabric sound API (getAudioStream) | Fabric | 26.3 | Apache-2.0 | yes | active | 4 | use |
| OpenAL EFX via LWJGL | Fabric | 26.x | BSD / LGPL (bundled) | yes | – | 4 | use |
| JSyn | Java | n/a | Apache-2.0 | yes | active | 3 | optional |
| TarsosDSP | Java | n/a | GPL-3.0 | no for MIT jar | light | 2 | reject |
| sounds.json + playSound | both | 26.x | vanilla | yes | – | 4 | use |
| Simple Voice Chat API | both | 26.x | ARR | no | active | 2 | reject |
| Plasmo Voice | both | 26.x | LGPL-3.0 | yes | active | 2 | watch |
| AmbientSounds | Fabric | 26.3 (Fabric) | LGPL-3.0 | – | active | 1 | compat target |
| Presence Footsteps | Fabric | 26.3 | PolyForm Shield | data only | active | 2 | data-only compat |
| Freesound CC0 recordings | asset | n/a | CC0 | yes | – | 3 | use |
| USGS / HVO media | asset | n/a | public domain | yes | – | 2 | data source |
| BBC Sound Effects | asset | n/a | RemArc (non-commercial) | no | – | 1 | reject |
| Cloth Config + Mod Menu | Fabric | 26.3 (Mod Menu 26.4 rc) | LGPL / MIT | yes | active | 3 | Mod Menu use (already) |
| YACL | Fabric | 26.3, 26.4 | LGPL-3.0+ | yes | active | 4 | optional |
| owo-lib | Fabric | no | MIT | yes | lags | 2 | reject |
| Vanilla noise router (Fabric) | Fabric | 26.3 (jar) | game code | – | – | 4 | use |
| Vanilla noise router (Paper, NMS) | Paper | 26.3 | game code | – | – | 4 | use |
| Paper BiomeParameterPoint | Paper | 26.3 | host API | yes | – | 2 | fallback only |
| Biome tags | both | 26.x | vanilla | yes | – | 3 | use (fallback) |
| Tectonic | both | 26.3 | CC0 / MIT | yes | active | 3 | compat target |
| Lithostitched | Fabric | 26.3, 26.4 | MIT | yes | active | 2 | compat target |
| Terralith | both | 26.3 | Stardust (custom) | no | active | 2 | compat target, human testing |
| Continents | both | 26.3 | Stardust (custom) | no | active | 2 | compat target, human testing |
| FT's Geology | NeoForge | no | GPL-3.0 | ideas only | active | 2 | reference |
| Terrain Recast | Fabric | 26.3 | Apache-2.0 | yes | archived | 1 | reference |
| TerraFirmaCraft | NeoForge | no | EUPL-1.2 | unclear | active | 2 | reference |
| BlueMap API | both | 26.3, 26.4 | MIT | yes | active | 4 | use (soft dep) |
| squaremap | both | 26.3 | MIT | yes | active | 4 | use (soft dep) |
| Pl3xMap | both | 26.3 | MIT | yes | active | 4 | use (soft dep) |
| Dynmap CE | both | pre-release | Apache-2.0 | yes | fork active | 3 | optional, last |
| JourneyMap API | Fabric | 26.3, 26.4 | ARR | compileOnly only | active | 3 | optional, low |
| Xaero's Minimap / World Map | Fabric | 26.3, 26.4 | ARR | no | active | 2 | chat waypoints only |
| FTB Chunks | Fabric | 26.1.2 only | ARR | no | active | 1 | reject |
| Surveyor | Fabric | 26.1.2 only | LGPL-3.0+ | yes | lags | 2 | watch |
| Vanilla filled maps | both | 26.3 | vanilla | yes | – | 3 | use |
| Locator bar waypoints | both | 26.x, not tested | vanilla | yes | – | – | evaluate |
| ConcretePowderBlock mixin | Fabric | 26.3 (jar) | our code | yes | – | 4 | use (mode only) |
| resonate_1..15 game events | both | 26.x | vanilla | yes | – | 4 | use |
| Custom GameEvent registration | both | 26.3 | host API | yes | – | 3 | optional, Fabric |
| Serene Seasons | Fabric | 26.3 | ARR | compileOnly / reflection | active | 3 | optional |
| Ecliptic Seasons: Fabricated | Fabric | 26.3 | BSD-3 code, NC assets | yes | active | 3 | optional, after Serene |
| Vanilla weather | both | 26.3 | vanilla | yes | – | 4 | use |
| WorldEdit API | both | 26.3 | GPL-3.0 | soft dep only | active | 3 | optional |
| FastAsyncWorldEdit | Paper | 26.3, no Folia | GPL-3.0 | soft dep only | active | 2 | watch |
| CoreProtect API v13 | Paper | 26.3 | Artistic-2.0 | yes | active | 3 | optional |
| Ledger | Fabric | 26.3 | LGPL-3.0 | yes | active | 2 | optional, low |
| Transfer API + Team Reborn Energy | Fabric | 26.3, 26.4 | Apache / MIT | yes | active | 3 | optional, low |
| Create Fly | Fabric | 26.3 beta | CC0 + upstream MIT/ARR assets | compileOnly | active | 2 | optional, low |
| Disasterpiece | both | 26.3 | ARR | no | active | 1 | compat target |
| TFC Volcanoes | NeoForge | no | BSD-2, no source | – | active | 1 | reject |
| Alex's Caves | NeoForge | no | LGPL-3.0 | – | dormant | 1 | reject |

## Rejected

- polymer-blocks, CraftEngine, Nexo, Oraxen, ItemsAdder: custom blocks through spare vanilla states and a forced pack.
- ModelEngine 4: paid and closed.
- ProtocolLib: not needed; dev builds only for 26.x.
- EntityLib: GPL-3.0, shade-only, no stable 26.x release.
- Real display entities for bombs, plume fallbacks and markers: against the virtual-entity decision.
- GeckoLib, AzureLib: built for animated mobs, too heavy for rigid bombs.
- Flywheel, Veil, Lodestone, owo-lib, FTB Chunks, Surveyor: no 26.3 build.
- Photon, LumenFX: CC BY-NC-SA.
- Simple Clouds: Forge only, PolyForm, inactive.
- BBC Sound Effects: non-commercial licence.
- Simple Voice Chat: ARR, reaches only its own users.
- TarsosDSP: GPL, analysis-oriented, does not touch OpenAL.
- TFC Volcanoes, Alex's Caves, Terra Vita, June's GeOverhaul, Weather2, Fabric Seasons: wrong loader or no 26.x.
- FAWE: no Folia, async queue races with our writes.
- Terra++, PolyhedralDev Terra: no 26.x, no plate data.

## Open questions for the owner

1. **Licence.** Settled 2026-12-11: MIT. No copying from GPL projects (SPR, Camera Overhaul, FT's Geology); GPL libraries stay separately installed soft dependencies.
2. **D1.** Settled 2026-12-11: skipped.
3. **D5.** Settled 2026-12-11: our own region data on both hosts (see "Store for `palette.cells`").
4. **Optional server pack.** Settled 2026-12-11: offer it, as a GitHub release asset by default, with a config URL for other hosts.
5. **Datapack delivery on Paper.** Settled 2026-12-11: ship the small haze pack (see "Datapack"). Dropping Spigot is fine.
6. **Stardust licence.** Skipped for now (owner, 2026-12-11): no compatibility testing with Terralith or Continents in this phase. Their licence forbids using them to "test, debug or augment" AI systems, so agents stay away from them; revisit with a human tester later.
7. **Display entity limits.** Settled 2026-12-11: display entities are virtual (see "Bombs and display-entity models"). Still to measure on the live test server: bombs and viewers per second, relative-move interpolation, and bandwidth.
10. **Paper build.** Accepted (owner, 2026-12-11): vendor FancySitula (26.3 is not published upstream anyway). Keep it in its own clearly named module/package (vendored code apart from ours, MIT notice kept, our `VirtualDisplay` interface in front) so it is easy to reuse and to update per Minecraft release.
11. **Relative moves on Paper.** Accepted (owner, 2026-12-11): start teleport-only and measure on the live test server first; add the per-version move packet only if the numbers ask for it.
8. **Unknown block states on 26.x.** The owner does not know. Test whether they become air when the mod is removed, before building the conversion command. Tested in step 13: they become air.
9. **Biome painting for ash fog.** Accepted (owner, 2026-12-11). Under the fallout, vanilla clients see a grey-fog biome that also carries ambient falling-ash particles (as basalt deltas carry `white_ash`). Do it virtually: send the biome by packet (chunk biome update) to players near the plume and never write it into chunks, so nothing is left in saves; restore by resending the real biome when the ash clears. The ash-fog biome itself lives in the built-in datapack. Ash cloud plan: mod renders the plume from server data; vanilla gets a few large virtual display entities for column and umbrella (near players, coarser with distance, soft cloud model with the optional pack), this biome under the fallout, and server-sent particles near the column.
