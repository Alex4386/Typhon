> This report may be out of date. The source in both checkouts comes first. Read the code before acting on anything here.

# v0.9.x to v1 phenomenon parity

The inventory comes from a read-only audit of `main` (v0.9.x) against `v1` on 2026-12-11.
The owner notes and the realism check were added afterwards.
Sections 1 to 6 are the audit report as it came out.

## Owner notes of 2026-12-11

### Fissures and the vent system
- The v0.9.x fissure-to-crater switch does not fit the v0.9.x vent system, and it is not a model.
- In v1 a fissure is split into segments that freeze one by one (see "How a fissure works in v1" below).

### Build limit
- A cone that keeps growing past the build limit ends up with a flat top: a plateau.
- This is a known problem, to be solved later. It is not a caldera trigger.

### Caldera and vents inside a caldera
- The v0.9.x caldera only imitated the shape. It has no physical basis.
- New vents on a caldera floor are real, but they need a reworked vent system first:
  vents that open, move and retire with the conduits under them, several per volcano.
- The caldera itself has to be researched before it is built:
  how the roof fails (piston, piecemeal, trapdoor, downsag), ring faults and ring dikes,
  resurgence afterwards.

### Sounds
- v0.9.x imitated eruption sounds with vanilla sounds.
- Vanilla stays as the fallback on servers without the mod.
- With the mod, real eruption sounds should replace them.
- Still to research: how to make the audio. Options are recorded samples (licence),
  synthesis driven by the event (blast energy, mass flux, effusion rate), or both.

### Gamification
- Gameplay features that are not physical are kept on a separate list, not deleted.
- An option turns them on, off by default. When on, they should still act in a believable way.
- On the list so far:
  - bombs aimed at players ("sentient bombs");
  - ore generation, plug enrichment and ore weathering;
  - amethyst geodes;
  - the v0 rock picks of `VolcanoComposition`, removed from the code on 2026-12-11 (block palette, step 7):
    - amethyst and quartz blocks in high-silica lava and bombs;
    - crying obsidian in dacitic lava;
    - netherrack and nether quartz ore in basaltic bombs.
    The old code is in git history before that change.
- Built in products P27, each behind its own option, all off by default:
  - sentient bombs: `punishing.enabled` with `punishing.bombs.playerOdds`;
  - ores: `reward.ores`;
  - geodes: `reward.geodes`;
  - rock picks: `reward.rockPicks`, without netherrack (it burns for ever).
- Not on the list: the coal block for burnt trunks. It is the vanilla stand-in for charcoal
  (palette kind `CHARRED_WOOD`, owner decision 10).

### How a fissure works in v1 (S8 step 8)
- A dike that reaches the surface opens one conduit (`Plumbing.arrive`).
  - Within 24 blocks of the main vent it uses the main vent.
  - Elsewhere it raises `FlankBreakout` and the volcano records a `fissure` vent along the
    dike's strike, as long as the stretch the blade opened.
- The conduit is split along the strike into segments of about one heat cell
  (`Plumbing.fissure`, `Segment`). Their widths follow the elliptical opening of the dike.
- Each segment has its own wall heat balance (`ConduitState.flow`). Flow goes as width³ over
  viscosity, so narrow segments cool, stiffen and freeze first, and the widest takes over.
- When one segment is left, `FissureFocused` is raised and a flank vent's record becomes a crater
  at that segment.
- Lava output: each segment feeds its own columns with its share of the flow
  (`ConduitState.sources`; Paper `VolcanoLavaFlow.setSources`, Fabric `FabricVolcano.stepLava`).
  Vents a user added keep the old even spread along their line.
- A flank vent whose conduit is gone and has no reservoir under it is removed
  (`WorldVolcano.dead`, `VentRetired`). Paper's kill switch is gone.

## Realism check of the missing items

Keep: real, build it physically. Change: real effect, wrong mechanism in v0.9.x. Gameplay: goes on the gamification list.

| v0.9.x | Verdict | v1 form |
|---|---|---|
| Fissure focuses into a crater | Keep | Per-segment conduit heat balance (see above); built in S8 step 8 |
| Caldera at the build limit | Change | Calderas from chamber withdrawal; the build limit plateau is a separate problem |
| New vents on a caldera floor | Keep | Needs the vent system rework and the stress field (ring faults, unloaded floor) |
| Temporary vents | Change | A vent ends when its dike freezes; retire the record then. Built in S8 step 8 |
| Columns along the flow | Change | Column axis normal to the cooling surface, only in thick flows |
| Caves under a flow fill up | Change | Lava drains into connected cavities by gravity and head only |
| Kelp and seagrass cleared by lava | Keep | By water temperature |
| Sounds | Keep | Scaled by the event; real sounds in the mod |
| Longer flows in the Nether | Change | Hot ambient climate in the Nether |
| Summit explosions | Change | Blast size from the energy of a failing plug |
| Bomb trails | Keep | Visual |
| Reddish pumice | Change | Clast type and colour from the magma: pale pumice, dark or red scoria |
| Ash cloud burns everything | Change | Damage from the current's temperature and density; ash fall does not burn |
| PDC at the sea | Change | Dense underflow plus dilute surge over the water |
| Heat kills marine life | Keep | By water temperature |
| Eggs on hot ground | Keep | Above a lethal temperature only |
| Tree line at Y 170 | Change | From climate temperature and a 6.5 °C/km lapse rate; built in P25 |
| Rain speeds up succession | Drop | Rates from biome downfall only, never live rain; built in P25 |
| Rain turns burning into damage | Drop | Contact burn from ground temperature, whatever the weather |
| Copper golem oxidation | Keep | Same gas dose as copper blocks |
| Terrain smoothing | Change | Loose deposits settle to their angle of repose |
| Bombs aimed at players | Gameplay | Gamification list |
| Rootless cones | Keep | Lava over saturated ground |
| Amethyst geodes | Gameplay | Gamification list, with ores |
| Unused eruption settings | Drop | Nothing to carry |

## 1. Counts per status

These are raw inventory rows, duplicates included.

| Status | Rows |
|---|---|
| present | 77 |
| present_changed | 116 |
| planned_in_design | 80 |
| dropped_by_decision | 30 |
| missing_unplanned | 30 |
| unknown | 12 |
| total | 345 |

Notes:
- Seven of the "unknown" rows are only duplicate flags.
- Three rows are not v0 features: hot springs and geysers, fumaroles on slide scars, and the row flagging those two. Without the flags and these rows, 335 rows are left.
- After merging duplicates, 21 distinct missing-and-unplanned phenomena remain (section 2).
- Many rows marked "present", mostly in the commands and web areas, are present only because the legacy Paper engine still runs. That covers bombs, pyroclastic flows, ash, caldera, landslide, succession, builder and surtseyan bombs. Each one becomes missing when the legacy engines are deleted, unless a planned row covers it. The gaps among them are listed at the end of section 2.

## 2. Missing and unplanned

Duplicates are merged. Each entry gives what the player saw in v0.9.x and a proposed v1 replacement with its stage, or marks it as a drop candidate for the owner.

### Eruption and vents

**Fissure focusing into a crater**
- v0: after a fissure had erupted 100 000 blocks, it became a single crater vent: 70 % chance, or always when SiO2 > 50 %.
- Proposal: thermal localisation along strike. Split the fissure conduit into segments, each with its own width.
  - Flow goes as width³, and heat loss per unit flow falls as width grows. So narrow segments cross the freezing criterion first, and wide ones widen by wall melting (Bruce and Huppert 1989; Wylie et al. 1999).
  - When one segment is left, the vent record turns into a crater.
- Stage: subsurface follow-up. It is a `Conduit`/`Plumbing` change, and today the open stretch is fixed at `MIN_HEAD_M`.

**Caldera eruption when the cone reaches the world height**
- v0: a cone at the build limit had a 10 % roll to blow its top into a caldera instead of erupting.
- Proposal: put to the owner as a drop candidate. The build limit is not physical, and v1 has the rule "no world height constant in code".
- The behaviour at the build limit still has to be defined. Under a cone, dikes now lean towards the summit along the σ3 planes of the stress field (S8 step 3; Pinel & Jaupart 2000), so a growing edifice focuses them rather than sending them to its flanks. What is missing is what lava and deposits do when they cannot be written higher. Suggestion: the volume stays in the field and spreads sideways, booked as is.
- Stage: products, as a deposit-writing rule.

**Temporary vents with a kill switch (parasitic vents)**
- v0: in practice the player saw nothing. `generateFlankVent` has no caller, and the rootless cone chance is 0.
- Proposal: a short-lived side vent already arises physically. A dike `FlankBreakout` opens it, and the conduit ends by freezing.
- The only gap is retiring the dead vent record. Retire it when its conduit is frozen and no reservoir connects, the same test as the derived genesis in 7.2. Then delete the kill-switch field.
- Stage: subsurface follow-up (S6 records).

**Bombs aimed at players ("sentient mode")** (2 rows merged)
- v0: intended as about 10 % of each burst aimed at each player in range. `launchBombToDestination` is a no-op, so only a log line appeared.
- Proposal: put to the owner as a drop candidate. It never worked, ballistics do not aim, and it breaks the "no arbitrary switches" rule.
- Decided (owner, 2026-12-11): an option layer, not a drop. Built in products P27b behind `punishing.enabled` (off by default).
  - Bombs are never aimed. The event tier scales the hit rate instead: a player in the open owes λ·(1 + k)/(1 + k·P_S), every other target λ/(1 + k·P_S).
  - k is `punishing.bombs.playerOdds` (0.1). A player out of the bombs' reach is never hit, and the deposits do not change.

### Explosions, bombs and pyroclastic products

**Vent explosion blast at the summit** (`explosion:scheduler:size`, `damagingSize`)
- v0: on every burst tick, two vanilla explosions at the summit: a large one with fire that breaks nothing, and a small one that breaks blocks and hurts entities.
- Proposal: a burst blast driven by overpressure.
  - Energy comes from the burst mass and gas overpressure that `Conduit` already gives (`burstKgPerS`, vent pressure).
  - Effects: an air shock with peak overpressure falling with distance, which damages and knocks back entities near the vent; ignition from hot clasts; vent erosion as conduit radius growth (erosion term), not block-breaking explosions.
  - The `explosion.size` / `explosion.damageSize` nodes then go.
- Stage: products.

**Pumice cloud** (from the caldera eruption)
- v0: 5 % of caldera plume cubes were netherrack and lived twice as long.
- Proposal: pumice as a clast class.
  - Vesicularity at fragmentation comes from the conduit solution. Silicic, highly vesicular clasts fall as a pumice deposit block kind.
  - Pumice with density below that of water floats as rafts on the sea or a lake.
  - The plume tint is a render choice.
- Stage: products (deposit and rafts), visuals (plume look).

**Heat of ash clouds and pyroclastic clouds on entities**
- v0: anything inside an ash cube or PDC cloud was set on fire and left at 0.1 health. Mobs were removed.
- Proposal: read the current's state where the entity stands.
  - Temperature gives burn damage at a rate from heat transfer.
  - Dynamic pressure ½ρu² gives knock-back and damage. Valentine 1998 has thresholds of roughly 1–5 kPa for injury and building damage.
  - Ash concentration gives suffocation and blindness.
  - A plume far above the ground does nothing to the player.
- Stage: products.

**PDC meeting the sea**
- v0: under water the flow left single tuff blocks and stopped counting toward the flow length.
- Proposal: split the current at the shoreline.
  - The dense basal part enters the water: steam explosions, deposit at the shore, and a delta.
  - The dilute part keeps going over the water, losing heat and mass to steam (Krakatau 1883).
- Stage: products.

**Thunder in pyroclastic flows (volcanic lightning)**
- v0: thunder sound on 0.5 % of PDC steps. It was the only stand-in for lightning.
- Proposal: plume electrification.
  - The lightning rate scales with mass eruption rate and plume height. The observed scaling is in McNutt and Williams 2010 and Hargie et al. 2019.
  - It can ignite fires where a strike lands.
  - Also from PDC and ash clouds.
- Stage: products (rate and strikes), visuals (flash and sound).

**Eruption and lava sounds** (merged: lava throat, cooling crackle, Strombolian and Vulcanian burst sounds, plume sound, distant booms, PDC thunder)
- v0: seeded vanilla ambience sounds on bursts, plumes, lava emission, cooling blocks and slide ticks.
- Proposal: emit sound as `WorldEffect`s from physical events, with level from the event size:
  - burst mass gives the blast;
  - mass flux gives the jet roar;
  - effusion rate gives the vent throat;
  - crust breakage or cell freeze gives the crackle;
  - slide volume gives the rumble.
- The 2.10 table covers only steam, fumaroles and tremor today.
- Stage: products (events), visuals (sound palette).

**Rootless cones** (3 rows merged; "littoral" in one row is wrong, since v0 does not tie them to water)
- v0: nothing. The chance was 0.0 ("disable rootless cone for now").
- Proposal:
  - A lava cell over water-saturated ground (`Groundwater` table at the surface, or standing water under the flow) heats the water. When steam pressure beats the crust and the load, a phreatic burst builds a spatter cone at that spot (Fagents and Thordarson 2007).
  - A littoral cone is the same at a sea entry.
  - This uses fields that already exist: heat, groundwater, and lava crust thickness.
- Stage: products. Since it was never active, the owner could also drop it.

**Bombs landing in never-visited chunks stay inert**
- v0: in chunks no player had entered, a bomb became plain rock with no explosion and no lava.
- Proposal: drop candidate for the owner. It is a performance shortcut, not a phenomenon, and it contradicts "simulation never depends on chunks being loaded".

### Lava

**Rock orientation along the flow direction** (2 rows merged)
- v0: basalt, polished basalt and deepslate laid down by a flow had their axis along the way the lava moved.
- Proposal: set the axis from physics, not from the flow vector.
  - Columnar joints grow normal to cooling surfaces. Ponded flows get vertical columns, and dike and sill margins get columns normal to their walls: horizontal columns in a dike.
  - Flow banding in obsidian and rhyolite follows the velocity, which `LavaField` has per cell.
  - `BlockWriter` needs an axis or facing field per write.
- Stage: products (surface flows), subsurface follow-up (frozen dikes and sills).

**Underfill of voids under a flow**
- v0: caves and air pockets under basaltic flows filled with lava, so the edifice stayed solid.
- Proposal: lava can enter a cave below in two ways.
  - Through an opening in the floor: a skylight, or a column open downward.
  - When the cave roof fails under the added load, tested by the stress field's roof check.
  - Either way, hand the volume from `LavaField` to `CavityFlow`/`Breach`, which already fill caves from bodies underground.
- Stage: subsurface follow-up (an extension of S4 `Breach`), together with products lava tubes.

### Environment

**Copper golem oxidises faster in gas** (2 rows merged)
- v0: each gas hit pulled the golem's next oxidation 5 ticks earlier. Waxed golems were not affected.
- Proposal: apply the same acid dose as copper blocks (`effects.copperDose`) to the entity's oxidation stage.
- Stage: subsurface follow-up (S5 host effects).

**Rain turns burning into direct damage**
- v0: in rain, an entity on hot ground took 0.5 fire damage instead of being set alight. Fire-resistant entities and water mobs were handled apart.
- Proposal:
  - Separate contact heat from fire. Standing on ground above a threshold deals contact damage like a magma block, whatever the weather. Fire ticks come only from ignition and are put out by rain as in vanilla.
  - Rain falling on hot ground adds steam flux, so there are more puffs in rain. This needs `HostWorld` to report live weather; 2.12 says "no weather model yet".
- Stage: subsurface follow-up (S5).

**Marine life killed by heat** (merged with "kelp and seagrass removed ahead of pillow lava", status unknown)
- v0: coral turned to sand, and seagrass and sea pickles vanished near submarine heat. Kelp stalks in front of pillow lava became water.
- Proposal: add `AlterationTable` rules driven by the sea-floor water temperature from the heat field:
  - coral becomes dead coral above a sustained threshold (gameplay value, flagged), not sand;
  - seagrass, kelp (whole stalk) and sea pickles are removed;
  - lava contact under water kills water plants.
- Today `Geothermal.sweep` only steams `FIXED_SURFACE` columns.
- Stage: subsurface follow-up (S5).

**Placed animal eggs destroyed by heat**
- v0: turtle and sniffer eggs, frogspawn, dried ghast, dragon egg and coloured eggs on hot ground were removed.
- Proposal: add them to the `KILL_PLANT` class with a soil temperature threshold. Keep the dragon egg out.
- Stage: subsurface follow-up (S5). Minor.

**Tree line and alpine zone**
- v0: no trees above Y 170; grass and flowers only from 170 to 220; nothing above 220.
- Proposal: a climate tree line instead of fixed Y.
  - Air temperature at the column comes from `HostWorld.celsius` with the lapse rate (6.5 K/km).
  - No trees where the growing-season mean is below about 6–7 °C (Körner and Paulsen 2004).
  - Above that, grass only up to a lower threshold.
- Stage: products (succession).
- Built in P25:
  - The growing season comes from a sinusoidal year around the biome's annual mean.
  - Trees need 6.4 °C and 94 days (Körner 2012), herbs and shrubs 45 days.
  - Above the tree line herbs and shrubs grow, not grass only.

**Rain speeds up succession**
- v0: erosion, soil and tree chances were ×1.5 while it rained.
- Proposal: take the weathering and growth rates from precipitation. Use biome downfall × `water.rainMax`, which recharge already uses, plus a live-weather factor once the host reports it.
- Stage: products (succession).
- Dropped in P25:
  - Succession runs over decades and catches up from age when a chunk loads.
  - The weather of that time cannot be replayed, so the rates use biome downfall only.
  - There is no live-weather factor.

**Terrain smoothing helper** (used by ash fall, PDC deposits, dome and soil spread)
- v0: rough ground in a circle was levelled toward the mean of its neighbours. Pits were filled with dirt or tuff, and peaks were cut.
- Proposal: angle-of-repose slumping of loose deposits.
  - Each loose material (ash, scoria, PDC deposit, avalanche debris) has a repose angle of about 30–35°.
  - Where the slope is steeper, volume moves downslope by real volume, using the accumulate-then-raise rule. Soil spread does not reshape terrain.
- Stage: products.

**Amethyst geode generator**
- v0: nothing. The only call is commented out.
- Proposal: drop candidate for the owner, grouped with the ore ruling: it comes back with ore gameplay. A later physical version would fill gas vesicles by hydrothermal deposition over long times.
- Decided: a reward option, `reward.geodes` (products P27d), off by default.
  - Real geodes take millions of years to fill (Arduin-Rode et al. 2025), longer than any clock Typhon runs. So the fill is skipped.
  - Only the position follows the source: the upper part of thick basalt to andesite flows, once cooled below 60 °C.

### Web and commands

**Caldera skip**
- v0: `caldera skip` was documented as "finish instantly without bombs or PDC". In the v0 code it only prints a message.
- Proposal: drop candidate. Once the collapse comes from `RoofCollapse`, there is no separate scripted eruption to skip, and the `BlockWriter` budget already bounds server load.

### Gaps inside rows marked present or planned

These rows lose their behaviour when the legacy engines are deleted, or no section defines their v1 form.

- Builder (stop at target Y): kept only as a Paper legacy verb. No physical version exists, such as a height target for guided eruptions. It disappears with the engines.
- `bombs.baseY`, `bombs.maxDistance`, PDC flow-length statistics, and the flow-length metrics: no successor is defined for after the products rebuild.
- Eruption record: no core structure holds a history of live eruptions. VEI is per eruption only, with no cumulative VEI per vent or per volcano.
- Volcano name generator: lives only in server-bukkit. It has no core home, and Fabric has none.
- BlueMap markers: run on the legacy status. Nothing covers markers for reservoirs, geothermal features or hazard areas.
- BlueMap deep link: design 7.1 `/settings` has no `blueMap.publicUrl` field.
- Bomb trail particles, the `/tps` route and `/v1/version|health|auth`: not mentioned in the design. They are not removed either.
- Vent geometry after a slide or collapse: not written anywhere (see section 6).

## 3. Changed

These exist in v1 but behave differently. Duplicates are merged.

**Eruption control and styles**
- Start and stop: start opens a conduit and stop plugs it. Dynamics mode ends by physics: drain ≤ 0, or ascent below the freezing speed.
- Control modes: `MANUAL` and `DYNAMICS` exist. `GUIDED` is still to come (S6). Known defect: a manual reservoir still erupts by itself.
- Styles (Hawaiian through Plinian, plus cause type): classified afterwards by `EruptionClassifier`, or requested through `StyleSolver`. Nothing is forced.
  - Plinian no longer depends on a caldera.
  - Phreatomagmatic comes from the wet fraction (≥ 50 %).
- Explosion cycle and queue: the bomb count comes from `VentOutput.bombKgPerS`. The legacy engine only renders.
- PDC from explosive styles: from column collapse (Richardson number), dome collapse and wet surges. The 40 % rolls are gone.
- Vent status: derived from unrest. EXTINCT means no melt and no supply. The enum stays as display only.

**Auto-start and plumbing**
- Escalation: supply pressurises bodies, and a dike nucleates at 2× tensile strength. No rolls.
- Fixed eruption length: replaced by physical end. A guided duration is planned.
- Flank eruption: comes from `FlankBreakout` where a dike meets the surface more than 24 blocks from the main vent. The fissure follows the dike's strike and length.
- Grace period: replaced by the real dike ascent time, with quakes and deformation.
- Magma and style evolution: from assimilation, crystallisation and settling in the reservoir, not a ±0.001 drift.
- Volcanic field: emerges from source-fed dikes. There is no `fieldRange`.

**Vents**
- Crater and fissure vents: they have a physical conduit radius. A fissure no longer lengthens with the flow field.
- Vent plug: the conduit freezes to rock of its composition.
- Summit: read from cached terrain. Sea level comes from the world.
- Surtseyan: water depth and aquifer inflow fragment the magma, with depth suppression. The tuff cone deposit is still to come.

**Caldera**
- Trigger: physical. `RoofCollapse` fires when reservoir underpressure exceeds roof strength. The Paper bridge sizes it.
- Lava inside a forming caldera stays as rock instead of vanishing.

**Tremor and records**
- Tremor: quakes come from dike tips. Felt amplitude is 10^M (100 m / r)^1.5.
- VEI: from bulk tephra volume in real m³ and the column-height class. Lava is not included.
- Ejecta: supplied m³ are converted to blocks. There is no per-block record inheritance.

**Persistence**
- `volcano.json` format 3 lives in the world save. Lava is saved, not frozen, at shutdown.
- No v0 compatibility.

**Lava**
- Effusion: supply in m³/s from the magma system, spread over at most 32 sources. No random rate. No particle at the vent.
- Fissure effusion: sources sampled along the line. There is no levee rule.
- Movement: a Bingham cellular automaton with viscosity and yield from temperature and SiO2. Vanilla flow is cancelled.
- Cooling: radiation, convection and conduction with √t crust growth. `flowed` and `delay` are gone.
- Rock type: core splits at 52 and 63 wt% SiO2. On Paper the block still comes from the legacy table, and Fabric has its own mapping.
- Crater fill, stacking gate and support under ledges: all replaced by deposit by real volume on the column floor.
- Lag compensation: owed time up to `maxLagS` (600 s). `/tick rate` is not handled explicitly.
- Pillow lava: buoyancy and boiling loss. Silicic lava becomes obsidian; shallow mafic lava becomes hyaloclastite (ASH); deep mafic lava stays basalt. No branching pillows.
- Vanilla lava-water reaction: cancelled for held lava.
- LITE fake fluid and chunk force-loading: not needed. Lava moving in loaded chunks keeps them; an unloaded column is a wall.
- Bucket pickup: refused only for held flow lava. Magma bodies can be bucketed. No Fabric rule.
- Poured lava: joins the field only in the vent or beside field lava (becomes `lava.acceptPoured`).
- Bomb lava: one block of volume. No flow limit.
- Dome: stiff lava piles up in the same field. The dome engine is gone, and the dome command prints field statistics.
- Flow length: one length from `Stats.lengthM` for all four fields.
- Contact metamorphism: `Alteration.CONTACT` through `BlockWriter`.
- Block queue: one shared budget `world.blockWrites` with class shares.
- Folia: one lock per runtime, writes served per chunk.
- Metrics: plumbing, terminal, pillow and underfill counters are gone. Supply, molten, frozen and lag are added.
- Config nodes: `delay` and `flowed` removed, `supply` added.

**Environment**
- Heat value: replaced by the real 3D temperature field, including caves.
- Lava in caves: pressure-driven `Breach` from real bodies.
- Steam effect: `WorldEffect.STEAM`/`FUMAROLE` exist, but no host draws them yet. The underwater bubble variant is not mentioned.
- Gas: real SO2, H2S and CO2 concentrations, with two levels (nausea, then poison 1 plus damage) instead of poison 1–5. Fire resistance is not mentioned.
- Evaporation: from heat flux and latent heat. Seas are never drained. Cauldrons are no longer emptied.
- Snow: snow becomes air, and ice now melts to water (new).
- Metamorphism: `BAKE` table, extended. No silverfish sound. Stone on lava contact becomes deepslate, not the vent's rock.
- Burnables: removed at ≥ 300 °C. No fire block is placed.
- Trees:
  - `KILL_TREE` and `BURN_TREE` by temperature and SO2.
  - Toppling is Paper only and still points away from the nearest vent.
  - Fabric's flood fill is capped at 256 blocks.
- Plant drying: plants go straight to air. The dry grass and dead bush stages are gone. Ground scorches to dirt.
- Copper blocks: oxidation by acid dose now works (it was dead code in v0).
- Toggles: became world settings `effects.*`.
- `/vol heat`: becomes `/typhon inspect`.

**Gaia and tools**
- Spawn: the new volcano is not started. It is pre-aged by `gaia.siteAge` and its magma comes from a seed hash. The region-coordinate bug is fixed.
- Site: the best observed lava pocket that keeps `gaia.spacing` (`SiteSurvey.choose`); while no pocket is known, a column drawn from the world seed, the number of volcanoes and the attempt (`TyphonGaia.seededLocation`). No `Math.random`.
- `create`: world-stored. Modes are planned instead of styles.
- Scheduler, queue and caches: replaced in core by `BlockWriter` and `WorldReads`.
- Autostart: enables the magma system; it will become `mode`.
- Vent add: flank is made by dikes.
- Dome commands: no reset. `explode` only fires one flow.

**Web**
- Lava tab statistics changed.
- Status counts now mean the derived alert.
- Silica sliders will move to wt%.

## 4. Planned

"Memory only" means the plan exists only in the memory notes, not in a design-note section.

| Feature | Design section | Stage |
|---|---|---|
| Three control modes: GUIDED, duration, extend | Owner decisions "Three control modes" | S6 |
| Style solved, not forced; preset deletion | Owner decisions | S6 commands, S8 deletion |
| Lava dome from dynamics (carapace, overpressure blast, collapse into PDC) | Stage list; memory only for the mechanism | products |
| Manual vent add / main / remove, summit and goto | 7.2, 7.3 | S6 |
| Genesis derived from plumbing | 7.2 | S6 |
| Surtseyan tuff cone and island building | Section 14 review notes | products |
| Builder `build height <y>` (legacy verb) | 7.2 | S6, no physical version |
| Caldera excavation, products, lake, state | 2.6 (`RoofCollapse` hook), stress section (ring fault), 7.1, 7.2 | products |
| Eruption record and aged eruptions in `/volcano <v>` | 7.1, 7.2 | S6 |
| `/typhon near` with field hazards | 7.2 | S6 |
| Flow-length fields in the vent object | 7.1 | S6 |
| Renamed config nodes | 7.3 | S6 |
| Bomb glow, ballistics, range, cone building, slumping, landing, impact craters | 2.12; Owner decisions (permeability, impact craters); memory | products |
| Ash fall (wind, settling, thickness), burial, envelope replacement | memory only | products |
| PDC source, propagation (Voellmy), run-out, deposit, vegetation | 2.10 (`BURN_TREE`); memory | products |
| Caldera eruption bombs, plumes, flows | 2.6; memory | products |
| Landslide direction from deformation or slip | Owner decisions (deformation vector), stress section line ~341, 7.2 | products |
| Scar, removal, debris avalanche, lateral blast, trigger, aftermath | Owner decisions (deformation, permeability, stress); memory | products |
| Crater, flank, lava-margin and caldera-floor fumaroles | 2.9, 2.10, Owner decisions (permeability structure) | S5 core, S8 positions |
| Deep cave cues (warm rock, hiss, rumble) | Section 5 "Approach cues" | S5 |
| Gas hazard and poison-immune mobs | 2.5, 2.10 | S5 |
| Entity burning | 2.10 | S5 |
| Water / powder-snow bucket refusal | 2.10 | S5 |
| Poured-lava handler moved to `TyphonWorlds` | Section 10, 7.3 | S5 |
| No snow on warm ground | 2.9, 2.10 | S5 |
| Mob spawn suppression | 2.10 | S5 |
| Dropped food cooking | 2.10 | S5 |
| Succession scheduler and stages 1–3, warm fringe | Scope note, 2.10 gating, 2.12, 7.3 | S5 gating; rebuilt in P25 (`docs/v1/products.md`) |
| Succession tool `/typhon recover` | 7.2, section 8 | S6, S7; deleted in P25, the inspect tool's `plants` layer replaces it |
| Fumaroles on slide scars (not a v0 feature) | Owner decisions (permeability, stress) | products |
| Geothermal switches as settings | 2.11, 7.3 | S5 |
| `dike` / `magmachamber` placeholders → `plumbing`, `intrude` | 7.3 | S6 |
| Gradual alert decay after an eruption | 2.6, 2.8 | in progress |
| Web: sub-vents, genesis, styles, Plinian, caldera, slide, baseY, gas, copper, vegetation, evaporation, spawn, burns, summit | as the rows above | S5, S6, products |

## 5. Dropped by decision

| Feature | Decision |
|---|---|
| Style presets and autoConfig, per-style multipliers, lava presets | Owner decision: "a requested style is solved for, never forced" (deleted) |
| Manual vent status (command and web selector) | 2.8 and 7.3: the alert is derived, with no stand-in |
| Distance heat value, status scale factor as an effect gate | Section 10 |
| Ore generation, plug enrichment, no-ore-after-eruption, ore weathering | Owner ruling of 2026-12-10: returns later as gameplay |
| Lava extension, plumbing of surplus lava to flow fronts | Owner ruling: replaced by real lava tubes |
| Instant cone growth from leftover lava | Gone with the lava rebuild |
| Random dome explosion, dome oozing | Owner ruling: no random dome events |
| `ash:fullPyroclasticFlowProbability` | 7.3: column collapse comes from `Conduit` |
| Acid corrosion of gear (`doSOxDamage`) | Section 10. The web row says "missing", but the deletion is recorded. It never worked in v0, and v1 user docs must not advertise it |
| Biome reset stub | Section 10 |
| Tuff ring helper (dead code) | Section 10. A phreatomagmatic tuff ring belongs to products |
| `VolcanoConstruction*`, `/typhon constructions` | Section 10, 7.3 |
| Shape and random helpers | Core rule against `Random`; deleted with the engines |
| `/typhon debug test` | 7.3 |
| `updaterate`, `save`, `reload`, `shutdown`, vent `reset`, per-volcano `debug` and `near` | 7.3 |
| Unused `autoStart` config keys | `autostart.json` removed (foundation 6), no status rolls |
| `lavaflow:delay`, `lavaflow:flowed` | Removed: lava stops when it has cooled |

### Status unknown

These need checking in the source.
- New vents inside a caldera: does unloading after a collapse draw dikes into it?
- Stored but unused `maxEruptions` and `createSubVent`: no behaviour existed in v0.
- Kelp and seagrass ahead of underwater lava: merged into marine life in section 2.
- Faster spread in ultrawarm worlds: does the Nether get a hotter ambient in `LavaWorld.ambientC`?
- Bomb trail particles: a visuals item, not named anywhere.

## 6. Landslide and lateral blast

### What v0.9.x did

1. The landslide was manual only. Nothing started it automatically, no eruption caused it, and it did not start, change or stop an eruption.
2. Direction: `landslide setAngle <radians>`.
   - With no value, the player's view is used (-yaw - 90°).
   - `auto` or an unset angle gave a random direction (`Math.random()`).
3. `landslide config` took the geometry from the vent:
   - `initSummitY = summit + ventRadius/√3`
   - `R = (initSummitY − ventY) / 4`
   - rim top = `initSummitY − R`, dropping 1/6 per block
   - floor = rim top − R, dropping 1/12 per block downslope and rising 1:1 behind the vent
   - V-shaped cross-section between floor and rim
   - footprint: a circle of 1.25 R around the vent plus a strip 8 R long and 2.5 R wide
   - The result was a horseshoe amphitheatre with a steep headwall behind the vent.
4. `landslide start` refused unless configured. The state was not saved, so a restart mid-slide lost it.
5. Removal ran every tick, 100 columns per chunk. Every non-air block above the target height became air, or water (lava in the Nether) at or below sea level. One debug line per column went to the console.
6. On the same ticks:
   - a pyroclastic flow started 8 R down the slide axis, offset ±R sideways, heading along the angle ±5°, with radius 5 and the normal distance limits;
   - an ash plume rose from the vent if the current style had ash;
   - a distant boom played on 10 % of ticks.
7. There was no directed explosion, shock, bomb shower or tree blow-down. Damage was only what the flows did.
   - The web docs describe "directed bombs" and a Plinian switch. The inventory's code rows show only flows and plumes. The source decides.
8. No debris was deposited. The removed flank vanished. `getLandslideVolume = 0.5πR³ + 8R³` exists but is unused.
9. After the slide:
   - the vent kept its position, radius and status;
   - summit caches were not refreshed;
   - the bay flooded only below sea level;
   - there were no fumaroles and no later dome;
   - nothing was added to the eruption record.

### What v1 has for it now

- The deformation vector per column (`deform.columns`): a flank pushed outward by a shallow intrusion, with the push direction as the slide direction.
- Alteration weakness per column, stored for the collapse trigger.
- The stress section (S8): "the slide surface is the connected failed surface with the lowest factor of safety, and its direction is the slip direction."
- The trigger (products P22, `docs/v1/products.md`): a 3D Bishop search on spheres (Scoops3D) per volcano, off the tick, with alteration, damage, pore pressure, thermal pressurisation and uplift. F < 1 publishes a `FlankFailure`; nothing is written yet (P23). Quake loading is not built.
- Command: `erupt slide <start [angle|auto]|status|cancel>`, with `slide.angle` where `auto` is the steepest flank. The engine and this trigger are to be deleted in products.
- The blast itself, the deposit and the aftermath are only in the memory sketch of 2026-12-11.

### Physical version (proposal)

**Trigger: slope stability.**
- Factor of safety FS = resisting / driving shear on candidate slip surfaces, evaluated as limit equilibrium (Bishop-type, 3D column method) on the heat grid's coarse cells.
- The failure becomes possible when FS < 1.
- Inputs, all from existing fields:
  - load with real topography, including new lava and deposits on the flank;
  - flank steepening and outward push from a cryptodome or shallow sill (deformation vector);
  - pore pressure from groundwater, and thermal pressurisation from the steam field;
  - cohesion and friction from `RockTable`, lowered by alteration (clay) and damage;
  - pseudo-static seismic loading from nearby `SeismicEvent`s;
  - undercutting by the sea.
- Re-evaluate when load, pore pressure or deformation change by a quantum, the same rule as the stress field. No roll and no timer.

**Failure surface and mass.**
- The connected failed surface with the lowest FS, as in the stress section, gives a real volume.
- The direction is the slip direction, which is the push direction for an intrusion.
- The horseshoe scar is what remains above that surface. No formula is needed.
- A manual start in manual mode could impose FS < 1 on a chosen sector. That is the owner's call.

**Debris avalanche.**
- A depth-averaged granular flow on the lava field's grid, with Voellmy friction (μ plus turbulent drag, already in `realism-physics-notes`) instead of Bingham.
- Run-out grows with volume. Check it against the H/L-versus-volume relation (Legros 2002).
- Bulking of about 20 % on failure.
- Intact flank blocks travel as megablocks and give hummocks.
- The deposit is written by real volume. Valleys it dams hold back groundwater and surface water. Writing a lake needs a rule: today pools are the only water Typhon writes.
- Entering the sea gives a tsunami. Mark it as out of scope, or as an owner decision.

**Lateral blast.**
- Sudden unloading drops the confining pressure on the cryptodome and the hydrothermal system.
- Where gas pressure, plus superheated water flashing to steam, beats the new load, the body fragments. The energy budget is the gas expansion plus the flashing water.
- The blast leaves through the scar opening at a low angle as a fast, dilute density current (order 100–250 m/s). Unlike a valley-following PDC, it crosses ridges.
- Reach and dynamic pressure come from the energy and the entrained mass.
- Zones by dynamic pressure and temperature:
  - inner: trees and soil removed;
  - middle: trees felled, pointing along the local flow direction (reuse the timber routine with the current's vector, not "away from the vent");
  - outer: trees seared and left standing.
- Entities are hurt by dynamic pressure and temperature, as in the cloud heat entry of section 2.
- A thin, laterally graded blast deposit.

**Vertical column after the slide.**
- The removed load lowers the stress on the reservoir and conduit. `Plumbing` and `Conduit` decide whether a dike or conduit reaches the scar floor and whether a Plinian column follows.
- No forced Plinian style.

**What is left behind.**
- Scar geometry is written through `BlockWriter`. Summit caches are invalidated by the block changes.
- The vent record moves to the scar floor if the conduit now exits there. Radius and summit are updated. This step is missing from every design text today.
- The stress field is re-tested under the new load: aftershocks, and secondary failures on the headwall.
- Damage along the slip surface raises permeability, so the hydrothermal system exposed in the scar steams. Fumaroles appear on the headwall and floor where heat and a path meet, and retire as the ground cools, by the "life of the ground" rule.
- Hot, wet material buried under the debris can give phreatic (rootless) explosion pits on the deposit.
- Later, the remaining magma under the reduced load may extrude a dome in the scar. This was the owner's note of 2026-12-11.
- Record: the slide volume, blast and column go into the eruption record. The blast and column count toward VEI; the avalanche volume is booked apart.

**Tests to propose.**
- An intrusion under one flank lowers FS on that side only, and the slide goes in the push direction.
- Debris volume equals scar volume × bulking.
- Blast blow-down directions follow the current.
- Scar fumaroles retire after the heat is gone.
- No `Random` in the chain.