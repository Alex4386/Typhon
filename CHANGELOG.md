``![image](https://github.com/user-attachments/assets/8d9acc34-f98f-4dea-8667-4ccd25bd901e)

## What's new?
### Web app: connect by copy and paste
See [Web app](/.github/docs/web.md).

- Off by default: turn it on with `web.enabled: true` (Fabric: `"enabled": true` in `config/typhon-web.json`).
  Only then the server downloads the WebRTC library (1 to 4 MB, checksum-verified); the jars no longer
  carry it.
- The web app shows a command, `/typhon web <code>`. Run it in the game or the console and paste the
  server's reply (click to copy) back into the page. The browser acts for whoever ran the command: a
  player's session has their permissions while they are online and ends when they leave; the console can
  do everything. Command blocks cannot open a session. `/typhon web list` and `/typhon web revoke <id|all>`
  show and end sessions.
- Seeing the volcanoes needs the new permission `typhon.web.view`.
- The browser and the server connect directly (WebRTC). There is no relay and no fallback: if UDP cannot
  get through, it does not work. `web.udpPort` puts all connections on one UDP port to open or forward.
- The old web dashboard's pages are gone; the app lists the volcanoes, in metres, for now.
- Removed: the HTTP API (`/v1/...`), its login (tokens, username and password), `/typhon web token`, and
  the `web.connect`, `web.ui` and `web.api` keys of `config.yml`.

### Lava flows rebuilt on physics
Lava is now simulated by Typhon's physics core (thickness, temperature and crust per column) instead of vanilla lava blocks with a countdown. See [Lava](/.github/docs/volcano/lava.md).

- Lava flows while the push of its weight exceeds its yield strength and stops when it has cooled; supply, temperature and silica decide how far it goes.
- Manual and automatic eruptions feed the same lava field. New node `lava.supply` (m³/s) sets the effusion rate of a manual eruption; left at 0 it is the typical real-world rate of the eruption style.
- Lava is shown as whole `LAVA` blocks (glowing), `MAGMA_BLOCK` (crusted or under water) and rock (frozen). Vanilla flow of these blocks is switched off.
- Lava no longer loads chunks, and respects WorldGuard regions as walls instead of flowing in and staying liquid.
- Players with the Fabric mod receive the raw lava field (not drawn yet).
- A lava bucket joins a vent's field only when emptied into the vent or on or beside that field's lava. Bomb splashes and buckets no longer count as flow length.
- Fabric mod: the lava of a volcano is simulated and placed as blocks in single-player and on Fabric servers, with the same block rule. The client still shows the blocks only; drawing the raw field is not implemented.
- Lava spreads to all eight neighbours, so a flow on level ground is round instead of a diamond.
- Thin lava is visible: molten lava thinner than a block is drawn thicker than it is (`scale.lavaDisplayThickness`, 2.5 m of real lava shows as one block). Frozen lava is placed by its real volume: a thin flow turns the surface block into lava rock without raising the ground, and repeated flows add up exactly.
- Rock that lava froze to stays warm, and the next lava over it runs further.
- A lava field only works on the part that moves: ponded and stagnant lava costs almost nothing per tick.
- The scales of a volcano are [settings](/.github/docs/settings.md): the config nodes `scale.horizontal`, `scale.time`, `scale.volume` and `scale.lavaDisplayThickness` replace `scale:metresPerBlock`, `scale:secondsPerTick` and `scale:cubicMetresPerBlock`.
- Lava is saved with the world and flows on after a restart. Lava in unloaded chunks waits for its chunk.

### The ground holds heat
First part of the subsurface: a heat field under every volcano. Nothing is drawn or placed from it yet.

- Rock warmed by lava keeps that heat and passes it on: every joule lava loses to the ground is in the rock under it, conducts through the crust and leaves through the surface. Ground far from anything warm costs no memory and no time.
- The ground starts at the temperature of its biome, colder with altitude, and 30 K/km warmer with depth (`heat.geothermalGradient`). Lava cools against that air instead of a fixed 25 °C.
- New settings `speed.plumbing`, `budget.tickMillis`, `heat.geothermalGradient`, `rock.crustSilica`, `rock.deepCrustSilica`. See [Settings](/.github/docs/settings.md).
- `/typhon debug engines` and `/typhon debug cell` print what the engines cost and what the ground holds at a block.
- The heat field is saved with the world (`heat.cells`, `field.surface`). `world.json` is format 2; a format 1 file is set aside like any file this version cannot read.
- Each world has one physical clock that runs whether or not it has lava.

### Geothermal features from the ground's own heat and water
Fumaroles, sulfur, hot springs and geysers now appear where the heat, groundwater and gas of the ground call for them, and nowhere else. See [Geothermal Activity](/.github/docs/volcano/geothermal.md).

- Fumaroles are steam jets with sound. Sulfur builds up as `sulfur` blocks and `sulfur_spike`s. Hot springs and geysers are pools over `potent_sulfur`; the game's own geyser states (periodic over a `magma_block`, continuous over lava) are used. `cinnabar` forms around hot pools. With `world.biomeChanges` on, the ground around a pool becomes `sulfur_caves`.
- A feature goes when its heat or water does: the pool drains and the block under it turns to rock. Sulfur and cinnabar stay.
- Effects follow the real ground temperature and gas: boiling water and refused water buckets, burns on hot ground, nausea and poison from gas, no spawns on hot ground, food cooking on hot ground, copper weathering in acid gas, plants dying, no snow on warm ground, heat shimmer and rumble near warm rock and magma. Earthquakes of the magma system shake the players who feel them.
- The Fabric mod has the same features and effects.
- New settings `scale.sulfurDisplayThickness`, `effects.evaporation`, `effects.burn`, `effects.gasDamage`, `effects.spawnSuppression`, `effects.copperDose`, `effects.cookDose`, `effects.warmRock`, `effects.magmaCueRange`. See [Settings](/.github/docs/settings.md).

**Removed**
- The volcano "heat" value and `/vol <name> heat`; the status scale factor (also from the web API, `statusScaleFactor`).
- The `geothermal:*` config nodes and the `geoThermal` section of `volcano.json`; use the `effects.*` settings.
- The random fumaroles, gas and tremors tied to the volcano status.
- `/typhon constructions` and the construction helper.

### Commands rebuilt, three modes, guided eruptions
The commands are defined once and are the same on the Paper plugin, the Fabric mod, the console and
the web API. Only `/typhon`, `/volcano`, `/vol`, `create`, `start` and `stop` (and the plain words
`list`, `near`, `settings`, `gaia`, `web`, `debug`, `set`, `rename`, `delete`, `help`) keep their
names; everything else is renamed below. Old names are not accepted. See [Commands](/.github/docs/commands.md).

- **Three modes**: `dynamics` (physics starts and ends eruptions), `guided` (supplied, but erupts only
  when you start it with a style; physics runs and ends it) and `manual` (your feed, until `stop`).
  `/volcano <v> mode`. A volcano you create is `guided`; Gaia's are `dynamics`. In `guided` and
  `manual` no body erupts by itself, and a full deep source takes no more supply.
- **Guided starts**: `/volcano <v> start [vent] <style> [kg/s] [for <duration>|indefinite]`. The style
  solver finds the magma, pressure and conduit for the style; the eruption is sized so that physics
  ends it after about the duration (the style's typical one if none is given). `indefinite` holds a
  steady state; Vulcanian and Plinian, which have none, repeat instead. On a reservoir the solver
  adds the recharge the duration needs, booked as held. `/volcano <v> vent <vent> extend <duration|indefinite>`
  changes it, counted from now. Durations: `90m`, `6h`, `3d`, `2y` (physical time) or `12000t` (ticks).
- **Positions**: commands that act at a position take `at <x> <y> <z> [world]`; the console and the
  web must give it, so every command works from both.
- **Permissions**: one node per command, `typhon.<path>`; a parent grants its children and
  `typhon.*` grants all. Only `typhon.list`, `typhon.near` and `typhon.volcano.info` are everyone's.
  `plugin.yml` is generated from the tree.
- **Settings and nodes** share one key space under `set`: `/volcano <v> set [key] [value|inherit]`
  for a volcano's settings and nodes, `/volcano <v> vent <vent> set` for a vent's nodes. A list shows
  where each value comes from. The conduit coefficients are settings now (`conduit.*`, `clast.*`,
  `unrest.seismicEfficiency`).
- **Debugging**: `/typhon debug engines|budget|section|dump|cell|map`, `/volcano <v> plumbing
  [chamber|dikes|conduit|gas|unrest|freeze]`, `/volcano <v> hold …`, `/volcano <v> intrude dike|sill`,
  `/volcano <v> sprint <years> [through]|status|cancel`, `/typhon sprint <years> [world]`.
- **Web API** (since replaced by the [web app](/.github/docs/web.md)): `GET /v1/commands` (the tree), `POST /v1/commands/run {root, args[]}`, `POST /v1/volcanoes`
  (create), `GET|PATCH /v1/volcanoes/{v}/config` and `…/vents/{vent}/config`, `POST /v1/volcanoes/{v}/start|stop|mode`,
  `GET /v1/volcanoes/{v}/plumbing`, `GET /v1/inspect`, `GET|PATCH /v1/settings/{global|world/{w}|volcano/{v}}`,
  `GET /v1/debug/engines`. A token in the web config can carry a `permissions` list. The per-vent
  `metrics`, `status`, `builder` and `record` routes are gone; their data is in the vent object.
  The remote dashboard must be updated together with the plugin.

Behaviour that changed with the names, so that nothing is lost silently:

- Manual products stay per vent (`vent <vent> erupt …`). `erupt flow` starts at your position, or
  the vent's summit from the console and the web. Collapse and slide keep `start`, `status` and
  `cancel`; the slide direction is the node `slide.angle`, and `auto` is the steepest falling flank
  (no longer a random direction). `erupt collapse` takes no water level: it is read from the world.
- Dome statistics and the summit (with direction and distance from you) are part of `/volcano <v> vent <vent>`.
- Teleporting another player is kept: `goto [summit] [player]`.
- Recovery has one switch, the node `recovery.enabled` (volcano, vent override); `/typhon recover`
  gives the tool, `/volcano <v> recover here` runs it once.
- A volcano at your feet without a name is `/typhon gaia spawn here`.
- The per-world volcano list is `/typhon list [world]`.
- The manual vent status is gone: the alert is derived from the unrest of a real body; make a
  restless volcano with `intrude sill <depth>`.
- Genesis is derived: `/volcano <v> vent <vent>` says whether the vent is polygenetic (a reservoir
  lies under it) or monogenetic (fed straight from the source), with the reason.
  A flank vent with no reservoir under it goes extinct when its eruption ends.
- A flank vent opened by a dike is a fissure along the dike's strike and as long as its blade, on
  the plugin and the Fabric mod. Every vent erupts its own lava, also several at once, and lava of a
  vent whose chunk is not loaded comes out when it loads.
- The style presets (`erupt:autoconfig`, the per-style bomb counts and silica) are gone; Gaia sets no
  style and no status on its volcanoes.
- Gaia places a new volcano at the best elevated lava pocket the cave observer has seen (see
  `gaia candidates`), at least `gaia.spacing` from other volcanoes; while none is known, at a column
  drawn from the world seed. The `config.yml` key `gaia.bubbleRadius` is now `gaia.spacing`.

| Old command | New command |
|---|---|
| `/typhon create <name> [style]` | `/typhon create <name> [dynamics\|guided\|manual] [at …]` (a style is asked for at `start`) |
| `/typhon create` (no name) | `/typhon gaia spawn here` |
| `/typhon successor` | `/typhon recover` |
| `/typhon constructions`, `/typhon debug test` | removed |
| `/typhon debug bluemap_rerender` | `/typhon debug map` |
| `/typhon debug inspect` | `/typhon inspect` |
| `/typhon gaia worlds <w> …`, `bubble`, `enable-world`, `disable-world` | `/typhon gaia`, `gaia spacing`, `gaia enable\|disable <w>`, `gaia spawn`, `gaia candidates`; `balance` removed; `gaia worlds <w> volcano` is `/typhon list <w>`; permissions `typhon.gaia.worlds.enable\|disable` are `typhon.gaia.worlds` |
| `/vol <v> mainvent …`, `/vol <v> subvent <vent> …` | `/vol <v> vent <vent> …` (the main vent is `main`) |
| `/vol <v> create <crater\|fissure\|flank\|autovent> <name>` | `/vol <v> vent add <name> [crater\|fissure] [degrees\|auto] [at …]`; flank vents are made by dikes |
| `mainvent start` / `stop` (Paper), `/typhon start\|stop <v>` (Fabric) | `/vol <v> start [vent] [manual\|reservoir\|<style>] …` / `stop [vent]` |
| `autostart [enable\|disable]` | `mode [dynamics\|guided\|manual]`; the report is `plumbing`; the old on/off flag is `pause` / `resume` |
| `mainvent config <node> [value]` | `set` / `vent <vent> set` |
| `mainvent status [STATUS]` | removed (the alert is derived; `vent <vent>` shows it) |
| `mainvent style [value]` | `start <style>` (guided), `vent <vent> set eruption.style`, `vent <vent> set vent.shape` |
| `mainvent info`, `status`, `record`, `summit` | `/vol <v>`, `/vol <v> vent <vent>` (`summit reset` removed) |
| `mainvent help`, `/vol <v> help` | `/vol <v> vent <vent> help`, `/vol <v> help` |
| `heat` | `/typhon inspect` |
| `magmachamber`, `dike` | `plumbing …`, `intrude dike\|sill` |
| `quickcool` | `vent <vent> cool`; `/vol <v> cool` for all vents |
| `teleport [player]` | `goto [summit] [player]`, per volcano and per vent |
| `succession [enable\|disable\|trigger]` | `set recovery.enabled`, `recover here` |
| `lavadome` (no argument) | part of `vent <vent>` |
| `lavadome <…>`, `pyroclast`, `caldera …`, `landslide start\|setAngle\|config\|clear`, `tremor` | `vent <vent> erupt dome <…>`, `erupt flow`, `erupt collapse <start\|status\|cancel>`, `erupt slide <start\|status\|cancel>` with `slide.angle`, `erupt quake` |
| `switch` | `vent <vent> main` |
| `builder` | `vent <vent> build [off\|height <y>]` |
| `genesis` | a readout of `vent <vent>` |
| `updaterate`, `shutdown`, `reload`, `save`, `debug`, `reset`, `near` (per volcano) | removed (`/typhon near` remains; saving follows the world save) |
| `/typhon status <v>`, `/typhon delete <v>` (Fabric) | `/volcano <v>`, `/volcano <v> delete` |

| Old node | New key | Kind |
|---|---|---|
| `erupt:style` | `eruption.style` | vent node (guided mode) |
| `erupt:autoconfig confirm` | removed | |
| `lavaflow:supply` | `lava.supply` (m³/s) | vent node |
| `lavaflow:silicateLevel` (fraction) | `magma.silica` (wt%) | vent node |
| `lavaflow:gasContent` (0..1) | `magma.water` (wt% H2O; no conversion exists: typical values are basalt 0.5–1, andesite 2–4, rhyolite 4–6) | vent node |
| `magma:supplySilicaWt`, `magma:supplyTemperatureC`, `magma:supplyWaterWt` | `source.silica`, `source.temperature`, `source.water`; new `source.co2`, `source.sulfur`. The vent nodes `magma.*` inherit them | volcano nodes |
| `magma:supplyRateM3PerS` | `plumbing.supply` | setting |
| `autostart:enable` | `/volcano <v> mode` | |
| `magma:chamberVolumeM3`, `chamberDepthM`, `hostTemperatureC`, `coolingTimeS`, `crystalSettlingTimeS`, `degassingTimeS`, `wallStrengthPa`, `wallStrengthVariation`, `conduitRadiusM`, `liquidusBasaltC`, `liquidusRhyoliteC`, `liquidusWaterDepressionCPerWt`, `crystallisationIntervalC` | removed (emergent) | |
| `magma:roofStrengthPa`, `shearModulusPa`, `poissonRatio`, `crustDensityKgPerM3` | `rock.roofStrength`, `rock.shearModulus`, `rock.poissonRatio`; crust density from the blocks | settings |
| `magma:compressibilityPerPa`, `crystalSilicaDeficitWt` | `plumbing.meltCompressibility`, `plumbing.crystalSilicaDeficit` | settings |
| `magma:frictionFactor`, `fragmentationPorosity`, `permeabilityM2`, `gasViscosityPaS`, `bubbleDiameterM`, `coalescenceViscosityPaS`, `slugLengthRadii`, `slugEjectaMassRatio`, `thermalDiffusivityM2PerS`, `criticalGraetz`, `brittleStressPa`, `domeViscosityPaS`, `collapseRichardson` | `conduit.friction`, `.fragmentationPorosity`, `.permeability`, `.gasViscosity`, `.bubbleDiameter`, `.coalescenceViscosity`, `.slugLength`, `.slugEjectaRatio`, `.thermalDiffusivity`, `.criticalGraetz`, `.brittleStress`, `.domeViscosity`, `.collapseRichardson` | settings |
| `magma:ashMedianM`, `fluidClastMedianM`, `clastSigmaPhi`, `bombSizeM`, `pdcFinesSizeM`, `clastDensityKgPerM3`, `clastDragCoefficient`, `clastHeatCapacityJPerKgK`, `clastHeatTransferWPerM2K` | `clast.ashMedian`, `.fluidMedian`, `.sigmaPhi`, `.bombSize`, `.pdcFinesSize`, `.density`, `.drag`, `.heatCapacity`, `.heatTransfer` | settings |
| `magma:atmosphericPressurePa`, `airDensityKgPerM3`, `waterDensityKgPerM3` | removed (constants) | |
| `magma:fountainOpacityRateKgPerS` | removed (a fountain shields its clots by its own optical thickness) | |
| `magma:waterAccessCoefficient`, `optimalWaterRatio` | removed: computed from the water's properties | |
| `magma:waterSuppressionDepthM` | removed: the submarine jet's rise through the water (u²/2g) replaces it | |
| `magma:backgroundQuakesPerDay` | removed: quakes are failures of the rock, and the background is the volcano's own one-year mean of them | |
| `magma:seismicEfficiency` | `unrest.seismicEfficiency` | settings |
| `lavaflow:usePouredLava`, `lavaflow:allowPickUp` | `lava.acceptPoured`, `lava.allowPickUp` | volcano nodes |
| `bombs:explosionPower:min\|max`, `bombs:radius:min\|max`, `bombs:delay`, `bombs:baseY` (value or `reset`) | `bombs.power.min\|max`, `bombs.radius.min\|max`, `bombs.interval`, `bombs.baseY` (a Y or `auto`) | vent nodes (Paper) |
| landslide `setAngle`, `config` | `slide.angle` (degrees or `auto`) | vent node (Paper) |
| `explosion:bombs:min\|max`, `explosion:scheduler:size`, `explosion:scheduler:damagingSize` | `bombs.count.min\|max`, `explosion.size`, `explosion.damageSize` | vent nodes (Paper) |
| `vent:craterRadius`, `vent:type`, `vent:fissureLength`, `vent:fissureAngle` (radians) | `vent.radius`, `vent.shape`, `vent.fissure.length`, `vent.fissure.angle` (degrees or `auto`) | vent nodes (Paper) |
| `succession:enable`, `succession [enable\|disable]`, `succession:probability`, `succession:treeProbability` | `recovery.enabled` (volcano node with vent override), `recovery.soilChance`, `recovery.treeChance` | nodes (Paper) |
| `ash:fullPyroclasticFlowProbability` | removed (column collapse comes from the conduit); `erupt flow … full` remains | |
| `geoThermal.doEvaporation`, `doFireTicks`, `deterMobSpawn` | `effects.evaporation`, `effects.burn`, `effects.spawnSuppression` | settings |
| `scale.*`, `speed.*`, `world.biomeChanges` | unchanged | settings |

### Inspect tool, and the mod is sent what is near
See [Inspect tool](/.github/docs/inspect.md).

- `/typhon inspect on` gives a tool (a recovery compass named *Inspect*). Right click: next layer,
  sneaking: previous; left click: pin the block; sneak and scroll: probe deeper. The tool never
  breaks a block.
- Six layers: `overview`, `heat`, `water`, `gas`, `lava`, `magma`. Without the mod: a line above the
  hotbar, a boss bar (the overview's is the chamber pressure against its breaking point) and dust
  around the block and the pins, shown to you only. With the Fabric mod: a panel with every layer
  and the pins with their recent values.
- New subcommands `inspect depth`, `overlay`, `pin`, `unpin`, `pins`, `watch`. The layer names
  `lava`, `magma` and `overview` are new; the S2 debug toggle is gone.
- `/typhon debug cell` and `GET /v1/inspect` return every value the tool shows.
- Visual protocol version 2. A client of version 1 is no longer sent anything; update the mod.
  Long messages are split into parts, so a volcano state is no longer refused for its size.
- What a player with the mod is sent is chosen per player: only volcanoes within their view
  distance plus 64 blocks, the lava cells nearest them, nothing that has not changed, and at most
  `visual.bytesPerTick` (new setting, 4096) a tick. Players with inspect on are also sent the
  plumbing, magma, heat and gas near them, for screens that come later; nobody else is.

### Volcanoes are saved with the world
- Everything Typhon stores is in the folder `typhon` of the world's (dimension's) save folder and is written when the world saves: `world.json`, `volcanoes/<name>/volcano.json` and region files for per-block data. See [Installation](/.github/docs/installation.md).
- The plugin and the Fabric mod read and write the same files: a world moves between them with its volcanoes. A world saved by Paper needs one file copied before Fabric or vanilla opens it (`world_gen_settings.dat`, see [Installation](/.github/docs/installation.md)); that is Paper's world layout, not Typhon's.
- New command `/typhon settings (global | world | volcano) [key] [value]` on both, permission `typhon.settings` on Paper. See [Settings](/.github/docs/settings.md).
- Global settings: section `settings:` of `config.yml` (Paper), `config/typhon-server.json` (Fabric).
- **No migration**: the files of earlier versions (`plugins/Typhon/Volcanoes`, the Fabric mod's `typhon/volcanoes.json`) are not read. Save files are read strictly; one that does not fit is set aside and reported, never guessed at.
- Removed: `/typhon timescale` on Fabric (use `/typhon settings`), `autostart.json`.

**Removed**
- Config nodes `lavaflow:flowed` and `lavaflow:delay` (lifetime of a lava block in ticks).
- `lavadome reset`, and the saved `lavaDome` section (`baseLocation`, `baseY`, `plumbedLava`). A dome is now lava of the same field that is too stiff to flow away.
- The automatic dome "ooze" and "explode" dice. `lavadome explode` still triggers a pyroclastic flow by hand.
- Ore generation in cooling lava, the under-fill and lava-extension ("plumbing") mechanics, the lite/pillow fake-fluid modes, and the 10-block offset of bomb lava landing in water.
- Web API fields `plumbedBlocksPerSecond`, `successfulPlumbsPerSecond`, `normalFlowEndBlocks`, `pillowFlowEndBlocks`, `underfillTargets`, `underfillLavaBlocks`, `terminalLavaBlocks`; replaced by `lavaSupplyM3PerS`, `lavaMoltenM3`, `lavaSolidifiedM3`, `lavaLagSeconds`.

**Changed**
- Lava standing in a caldera that starts to collapse freezes instead of vanishing.
- Lava that breaks into a tunnel dug toward the conduit is a plain vanilla lava source.
- Only lava of a vent's field is protected from buckets (`lava.allowPickUp`), not every lava block near a volcano.
- "Normal" and total flow length are the same number now.

### Updating to latest versions
- Typhon now targets for Minecraft `1.21.9`
  - SoundSeeds updated for `1.21.9`
  - Added support for geothermally affected blocks and newly utilize `dry` variant of `grass` when affected by `geothermal` heat.
  - Added support for `1.21.4` tree variants to be affected by `geothermal` heat.
  - Added support for `1.21.4`'s `creaking_heart` also affected by `geothermal` heat.
  - Added support for `1.21.9`'s `CopperGolem`'s oxidation affected by `geothermal` activity.
- Typhon now targets BluemapAPI `2.7.4`

### New Integrations
- Typhon now supports `WorldGuard` for region protection and management. _(Experimental)_
- Typhon now supports `CoreProtect` for region protection and management. _(Experimental)_

> [!NOTE]  
> **The integration with `WorldGuard` and `CoreProtect` is still in beta and may not work as expected.**  
> Please note that the "bugs" occur and your home region can be devastated by the volcano.  

> [!TIP]  
> The `WorldGuard` integration doesn't prevent the volcano from erupting, but this will only prevent blocks from the volcanic eruption from being placed in the protected region.  
> The `CoreProtect` integration will only make sure that the blocks are properly logged.  


### Fixes
- Fixed BlueMap integration was failing in:
  - New subsidary vent formation
  - Deleting a volcano
- Fixed `TyphonNavigation` for better navigations (This will fix the issue with summit navigation)
- Added missing Tab completion for `/vol <name> mainvent caldera` command
- Fixed ConeBuilding Volcanic Bombs are not working as intended

### New Features
#### More control on Volcanic Lava
* You can now configure vent to decide whether player's lava bucket should be considered as `volcanicLava`. Use `lavaflow:usePouredLava` to configure.
* You can now configure vent to decide whether player can pickup the volcanic lava or not.

* By directly updating `core.json`. You can now change volcano geothermal to be:
  - `doFireTicks`: Whether to burn nearby entity via heatValue (default: `true`)
  - `doEvaporation`: Whether to evaporate water when high heatValue (default: `true`)
  - `deterMobSpawn`: Whether to prevent spawn of Monsters and Animals (default: `true`)

#### Plugin Architecture
- Added `TyphonQueuedHashMap` for better performance on Typhon's internal caches
- The response of volcano commands are more streamlined
- `TyphonNavigation` no longer just posts `wall-of-text`.

#### Lava Dome Eruption
- Implemented Lava Dome Eruption Style
- The lavadome will ooze

#### Volcanic Bombs
- Implemented blackbody radiation (via glowing FallingBlock) for each Volcanic bomb
  Now the bombs will glow in the dark with proper color based on the temperature of the bomb
  - Fixed the issue with underlying scoreboard teams for blackbody radiation isn't properly deleted on reload or shutdown
- Fixed the issue with the Volcanic bombs aren't properly spewing out the lava when landed nearby the vent.

#### Lava flows
- The cooled lava will now reflect the flowing direction of the lava flow.

#### Navigation
- Newly revamped navigation interface:

#### Geothermal
- The geothermal system has been revamped
  - Now the volcano will follow the logrithmic curve for geothermal heat
  - The geothermal rate of the "DORMANT" state of the volcano will have more geothermal heat than previous versions.
    This is in order to make the par with real-life volcanoes where the geothermal heat signatures are still present even when the volcano is dormant.
  - Other geothermal states also have more geothermal heat than previous versions
- The Volcanic Gas will now have proper checks for fire-resistance armors.
- The Volcanic Gas will now deal proper damage to undeads.
- When the volcano is in elevated state, Now the volcanic gas can trigger `"NAUSEA"` effect on players and entities.
- Improved tree detection logic for "killing trees" via geothermal heat and gas release
- Pyroclastic flows will "timber" the trees when it meets on trees. The trees will fall down and burn out, replaced with coal block and covered with ash.
- Fixed timber'd Tree-falls' aren't having correct directions.
- Volcanic Gases now oxidizes copper

#### Pyroclastic Flows
- Fixed pyroclastic flows were not properly directing and doing drifts, causing doing U-turns and other weird behaviors.  
  -> Now the pyroclastic flows will properly follow the direction of the flow direction.
- Revamped pyroclastic flow's ash accumulation system
  - Now the pyroclastic flow will accumulate ash on the ground even more than previous versions.
  - The ash accumulation will create gentle slopes on the ground just like real-life pyroclastic flows.
  - The ash accumulation amount for the pyroclastic flow has been increased drastically (from 1 to 3 blocks) for realistic stratovolcano formations.  
- Pyroclastic flows will now have range checks for the ash accumulation.
  - By default, the pyroclastic flow will flow nearby the vent and will not flow far away from the vent., but will still flow about the size of the volcanic cone of the pyroclasts.
  - But if the random roll and it meets the condition for Full Pyroclastic Flow, it will flow far away from the vent. This can be configured via `"ash:fullPyroclasticFlowProbability"` config node.
- Pyroclastic flows will smooth out the surface when it meets on obstacles.  
- Pyroclastic flows will "timber" the trees when it meets on trees. The trees will fall down and burn out, replaced with coal block and covered with ash.

#### Succession
- Default Volcanic Succession rate has been drastically decreased for more realistic primary succession.
- The Succession rate and probability of each succession cycle can be configured via command via `"succession:probability"` and `"succession:treeProbability"` config nodes.
- The succession can be disabled per vent via `"succession:enabled"` in the vent config node.
