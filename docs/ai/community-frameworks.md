> This note may be out of date. The source comes first: read the code before acting on anything here.

# Community frameworks for the v1 plan

Survey of 2026-12-11. Versions, licences and dates were checked on that day (Modrinth API, GitHub, Maven, javadoc, local jars).
Owner rule of 2026-12-11: use existing work where it fits; do not reinvent the wheel.

Read with:
- `docs/v1/block-palette.md`, mainly "Owner decisions of 2026-12-11";
- `docs/ai/mod-experience-ideas.md`.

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

Optional:
- **Polymer Core** (LGPL-3.0, Fabric, 0.18.8+26.3) for a Fabric server that stores *real* `typhon:` blocks and still lets vanilla clients in:
  - `PolymerBlock.getPolymerBlockState(state, PacketContext)` picks the stand-in per player;
  - `PolymerClientDecoded` plus a handshake check gives the real block to clients that have the mod;
  - Polymer rewrites every block packet path and hides the entries from registry sync.
  - Do not use `canSyncRawToClient`: it is for tags. The client-side docs are marked incomplete; read the source.
  - Saves our own packet rewriting and registry hiding for this one case. It saves nothing for Paper or for the vanilla-compat mode.

Do not use:
- **polymer-blocks**, CraftEngine, Nexo, Oraxen, ItemsAdder: they texture note-block or tripwire states through a forced pack. That breaks "vanilla clients see real vanilla blocks".

Proposed design changes for the owner (`docs/v1/block-palette.md`):
- **D1.** Add a third Fabric server setup, "native with vanilla clients", built on Polymer. Today the doc has only "mode" (no `typhon:` blocks on the server) and "native" (rejects vanilla clients). Decision 12 names Polymer; this is the one place it fits.
- **D2.** Keep vanilla-compat mode on our own store and channel. Polymer does not replace them, because the mode keeps vanilla blocks in the save.
- **D3.** The registry-sync question for the mode (modded client with `typhon:` blocks joining a server without them) is *not* answered by `polymer-reg-sync-manipulator`. It only changes what the server sends. Test it with a Fabric client gametest.
- **D4.** Replace the "Each block needs" hand list with datagen providers.

## Paper side channel and pack hosting

Use:
- **Own** `typhon:visual` channel over Bukkit plugin messaging. No Paper API or plugin tells modded clients what a vanilla block really is.
- **Paper chunk PersistentDataContainer** as a possible store for `palette.cells` on Paper:
  - saved in the chunk NBT, ignored when the plugin is gone;
  - a natural send point on `PlayerChunkLoadEvent`.
  - It is an alternative to "saved with the region data"; check size for dense ash fields and batch writes.
- **Fabric API networking** (`CustomPacketPayload`, `PayloadTypeRegistry.clientboundPlay()`) for the Fabric side. Already in use.
  - Fabric API has no client block-update event; the swap after single block updates needs a mixin on `ClientLevel` or `ClientPacketListener`.
- **Fabric Data Attachment API** (Apache-2.0, Fabric API) as a possible store and transport for `palette.cells` on Fabric:
  - a chunk attachment with `.persistent(Codec)` and `.syncWith(...)`;
  - Fabric orders it with the chunk, so our own "buffer cells until CHUNK_LOAD" goes away.
  - Not checked: ordering against the chunk packet, removal of the mod, vanilla clients on a Fabric server, and whole-attachment resync cost.

Pack hosting:
- Not needed: vanilla clients need no pack.
- If an optional pack is ever offered: Paper `Player#sendResourcePacks(ResourcePackRequest)` plus our own HTTP host or an external URL. Paper does not host packs.
- On Fabric servers, `polymer-resource-pack` and `polymer-autohost` (LGPL-3.0) would build and serve it. Only worth it with D1.

Do not use:
- **PacketEvents**, **ProtocolLib**: no per-player packet rewriting is needed. `Player#sendBlockChange` covers small temporary overrides.

Proposed design changes:
- **D5.** Decide the store per host: chunk PDC on Paper, chunk data attachment on Fabric, or our region data on both. The doc says "saved with the region data" today.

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

Use:
- **Vanilla display entities from the plugin** (Paper API, already in use for ash and PDC clouds):
  - one `item_display` per bomb with `ITEM_MODEL` if a pack is present;
  - otherwise 1 to 4 `block_display` of vanilla blocks;
  - `setPersistent(false)`, explicit view range and width/height;
  - brightness 15 for hot bombs;
  - `setVisibleByDefault(false)` plus `showEntity` so modded clients do not see the rig.
  - Limits: teleport duration 0 to 59 ticks and non-linear when long; use short durations. Rotation steps under 180 degrees per update; restart the tween each update.
- **Mod side:** a plain renderer.
  - Baked JSON models from Blockbench, registered with `ExtraModelKey`.
  - Submitted in `LevelRenderEvents.COLLECT_SUBMITS` from the bomb records, not one entity each.
  - Standard render types, so Iris and Sodium stay safe.
- **Blockbench** for the per-shape models. Animated Java or BDEngine only if an artist wants them as editors; convert the output once into our own small format.
- **polymer-virtual-entity** (LGPL-3.0), optional, for vanilla clients on a Fabric server. Packet-only display elements; override `startWatching` to skip modded clients.

Do not use:
- BetterModel, ModelEngine, GeckoLib, AzureLib, EntityLib, Flywheel, BIL. None drives motion from external physics, and most need a pack or a newer port.
- Revisit PacketEvents entity packets only if profiling shows display entities are the bottleneck.

Saves: no model engine to write. Our own code stays the ballistics and a spawner.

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
- **Vanilla environment attributes, timelines and world clocks** (our own datapack):
  - sulfate veil on vanilla clients, scrubbed by setting a custom clock;
  - ash-fog biomes painted under the plume (must be restored: removal risk).
  - Biomes and dimension types do not reload with `/reload`.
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

Vanilla fallbacks (Paper API):
- `TextDisplay` coloured quads for a coarse plume;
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
| Polymer Core (+ client decode) | Fabric | 26.3, 26.4 | LGPL-3.0 | yes | active | 4 | optional (D1) |
| polymer-reg-sync-manipulator | Fabric | 26.3, 26.4 | LGPL-3.0 / MIT | yes | active | 2 | only as part of Polymer |
| polymer-virtual-entity | Fabric | 26.3, 26.4 | LGPL-3.0 | yes | active | 4 | optional, Fabric server |
| polymer-resource-pack + autohost | Fabric | 26.3, 26.4 | LGPL-3.0 | yes | active | 2 | optional, with D1 |
| polymer-blocks | Fabric | 26.3, 26.4 | LGPL-3.0 | yes | active | 1 | reject |
| Server Translations API | Fabric | 26.3 only | MIT | yes | lags 26.4 | 2 | watch |
| Fabric API datagen | Fabric build | 26.3, 26.4 | Apache-2.0 | yes | active | 5 | use |
| Fabric API networking | Fabric | 26.3, 26.4 | Apache-2.0 | yes | active | 5 | use (already) |
| Fabric Data Attachment API | Fabric | expected 26.3 | Apache-2.0 | yes | active | – | evaluate (D5) |
| Fabric client gametest API | Fabric | documented to 26.2 | Apache-2.0 | yes | active | – | use for compat tests |
| Paper BlockFormEvent | Paper | 26.3 | host API | yes | active | 5 | use |
| Paper EntityChangeBlockEvent | Paper | 26.3 | host API | yes | active | 4 | use |
| Paper sendBlockChange, displays, ITEM_MODEL, packs | Paper | 26.3 | host API | yes | active | 4 | use |
| Paper chunk PDC | Paper | 26.x | host API | yes | active | – | evaluate (D5) |
| Paper datapack discovery | Paper | to 26.2 docs | host API | yes | active | – | optional, needs paper-plugin.yml |
| PacketEvents | Paper, Fabric | 26.1–26.4 | GPL-3.0+ | soft dep only | active | 2 | watch |
| EntityLib | Paper | unclear | GPL-3.0 | soft dep only | snapshots | 2 | watch |
| ProtocolLib | Paper | dev builds | GPL-2.0+ | soft dep only | active | 1 | reject |
| CraftEngine | Paper | to 26.3 | GPL-3.0 | – | active | 1 | reject |
| Nexo / ItemsAdder / Oraxen | Paper | partly | paid, closed | no | active | 1 | reject |
| Animated Java | tool | 26.3 | AGPL-3.0 (tool) | output ours | active | 2–3 | optional editor |
| BDEngine | tool | to 26.4 | closed EULA | output ours | active | 2 | optional editor |
| Vanilla display entities | both | 26.3 | vanilla | yes | – | 5 | use |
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
| Env. attributes, timelines, clocks | datapack | 26.x | vanilla | yes | – | 3 | use (fallback) |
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

1. **Licence.** The repo is MIT now, but the brief said GPL-3.0. Which applies? Under MIT: no copying from GPL projects (SPR, Camera Overhaul, FT's Geology), and GPL libraries stay separately installed soft dependencies.
2. **D1.** Do we want a third Fabric server setup, "native `typhon:` blocks with vanilla clients", built on Polymer? It adds a dependency and a second client decode path next to our channel.
3. **D5.** Where does `palette.cells` live: chunk PDC (Paper), chunk data attachment (Fabric), or our own region data on both?
4. **Optional server pack.** Ever offer one, for example `item_model` bomb shapes and eruption sounds? If yes, who hosts it on Paper?
5. **Datapack delivery on Paper.** Shipping our veil, fog and tag datapack from the jar needs `paper-plugin.yml` with a bootstrapper. That drops Spigot support. Accept?
6. **Stardust licence.** Terralith and Continents forbid using their works to "test, debug or augment" AI systems. Should agent sessions stay away from them, with compat testing done by a human?
7. **Display entity limits.** No published benchmarks exist. Agree to measure count, update rate and viewers on the live test server before fixing caps?
8. **Unknown block states on 26.x.** Do they really become air when the mod is removed? Test before building the conversion command.
9. **Biome painting for ash fog** leaves custom biome ids in saves if not restored. Allow it, or use the dimension timeline only?
