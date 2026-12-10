``![image](https://github.com/user-attachments/assets/8d9acc34-f98f-4dea-8667-4ccd25bd901e)

## What's new?
### Lava flows rebuilt on physics
Lava is now simulated by Typhon's physics core (thickness, temperature and crust per column) instead of vanilla lava blocks with a countdown. See [Lava](/.github/docs/volcano/lava.md).

- Lava flows while the push of its weight exceeds its yield strength and stops when it has cooled; supply, temperature and silica decide how far it goes.
- Manual and automatic eruptions feed the same lava field. New node `lavaflow:supply` (m³/s) sets the effusion rate of a manual eruption; left at 0 it is the typical real-world rate of the eruption style.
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

### Volcanoes are saved with the world
- Everything Typhon stores is in the folder `typhon` of the world's (dimension's) save folder and is written when the world saves: `world.json`, `volcanoes/<name>/volcano.json` and region files for per-block data. See [Installation](/.github/docs/installation.md).
- The plugin and the Fabric mod read and write the same files: a world moves between them with its volcanoes. A world saved by Paper needs one file copied before Fabric or vanilla opens it (`world_gen_settings.dat`, see [Installation](/.github/docs/installation.md)); that is Paper's world layout, not Typhon's.
- New command `/typhon settings (global | world | volcano) [key] [value]` on both, permission `typhon.settings` on Paper. See [Settings](/.github/docs/settings.md).
- Global settings: section `settings:` of `config.yml` (Paper), `config/typhon-server.json` (Fabric).
- **No migration**: the files of earlier versions (`plugins/Typhon/Volcanoes`, the Fabric mod's `typhon/volcanoes.json`) are not read. Save files are read strictly; one that does not fit is set aside and reported, never guessed at.
- Removed: `/vol <name> start` and `stop` (deprecated aliases), `/typhon timescale` on Fabric (use `/typhon settings`), `autostart.json`.

**Removed**
- Config nodes `lavaflow:flowed` and `lavaflow:delay` (lifetime of a lava block in ticks).
- `lavadome reset`, and the saved `lavaDome` section (`baseLocation`, `baseY`, `plumbedLava`). A dome is now lava of the same field that is too stiff to flow away.
- The automatic dome "ooze" and "explode" dice. `lavadome explode` still triggers a pyroclastic flow by hand.
- Ore generation in cooling lava, the under-fill and lava-extension ("plumbing") mechanics, the lite/pillow fake-fluid modes, and the 10-block offset of bomb lava landing in water.
- Web API fields `plumbedBlocksPerSecond`, `successfulPlumbsPerSecond`, `normalFlowEndBlocks`, `pillowFlowEndBlocks`, `underfillTargets`, `underfillLavaBlocks`, `terminalLavaBlocks`; replaced by `lavaSupplyM3PerS`, `lavaMoltenM3`, `lavaSolidifiedM3`, `lavaLagSeconds`.

**Changed**
- Lava standing in a caldera that starts to collapse freezes instead of vanishing.
- Lava that breaks into a tunnel dug toward the conduit is a plain vanilla lava source.
- Only lava of a vent's field is protected from buckets (`lavaflow:allowPickUp`), not every lava block near a volcano.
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
