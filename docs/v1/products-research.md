> This note may be out of date. The source comes first: read the code before acting on anything here.

# Eruption products: pre-research

Pre-research for the products stage, written at `a81a3c0` on branch `v1` (2026-12-12), and
revised the same day after a review. Another workflow was editing code at the time, so line
numbers may have moved.

Rules that shape every item below:

- Realism first. Physics decides start and stop. No dice; every number has a source or is
  flagged as a calibration or an estimate.
- Simulate, then classify. `EruptionClassifier` only names what happened.
- Scales: 10 m per block horizontally (and vertically above the datum), 40 m per block
  underground, 3.6 s per tick. Bombs are drawn at player scale (1 m per block) by default.
- Vanilla clients never need the mod. Paper never places custom blocks.
- Display entities are virtual packet entities: vendored FancySitula on Paper,
  polymer-virtual-entity on Fabric. Ash fog is biome painting by packet, from the built-in
  datapack.
- Never block the tick: 2 ms per tick for all worlds, resumable work or off-thread on
  snapshots. Must pass the tick-guard test (`ScratchTickProbe`, being written now).
- Determinism: no `Random`, no `Math.random`. Ties use a seeded coordinate hash. Rates that
  give whole events (hits, flashes) use an owed accumulator that fires at 1, never a draw.
- Core stays free of web code. Non-physical v0 features go to the off-by-default
  gamification layer.
- Building damage is always on (owner): player blocks use a 1 m apparent scale for
  thresholds.

Sources marked **verify** were seen only as abstracts or from memory. Check them before they
become defaults. Numbers marked *estimate* were not measured.

## What exists now

### Source terms in core

`physics/Conduit.solve` fills one `VentOutput` per conduit (`physics/VentOutput.java`):

- mass rate split into lava, dome, bomb (with the Strombolian burst share), ash and PDC;
- `wetKgPerS` and `waterMagmaRatio` (Sheridan & Wohletz);
- bombs: `bombsPerS`, `bombDiameterM`, `bombSpeedMPerS` (jet and burst mixed by mass);
- `plumeHeightM` (Mastin 2009) and `fountainHeightM` (u²/2g);
- gas species, exit viscosity, density, ascent speed, driving pressure.

Computed but not exported: grain-size parameters, fragmentation depth, exit gas fraction,
exit temperature, collapse fraction, the carried size, separate jet and burst speeds.

Flagged shortcuts in `Conduit`:

- column collapse by a lumped Richardson number (`collapseRichardson` 0.03, `:81-86`);
- the lava/dome split at `domeViscosityPaS` 1e9 and the dome-collapse share
  porosity / fragmentation porosity (`:57-65`);
- the wet split hard-wired at `ratio/(ratio+1)` (`:107-127`);
- the explosivity shape `ratio·exp(1−ratio)` (`:114`): a smooth peak at the optimum ratio,
  not a fitted curve from Sheridan & Wohletz 1983 or Wohletz 1986. Calibration;
- `waterAccessCoefficient` (`:111`): a weir coefficient for water flowing over the rim.
  Calibration, no source;
- Mastin applied to the carried ash only (`:139`), so a full collapse gives no co-PDC plume.

`driver/EruptionDriver.Feed(lavaBlocksPerS, int bombs, boolean ashPlume, boolean pdc)` turns
these rates into a bomb count and two on/off flags for the host. This is what the stage
replaces.

### Per product today

| Product | Core | Paper | Fabric |
|---|---|---|---|
| Column, plume | Mastin height only, no wind (`grep wind` is empty) | legacy `VolcanoAsh` BlockDisplay clouds, `Math.random` | smoke-particle cone in `TyphonClient` |
| Tephra fall | palette `ASH` (concrete powder), `TUFF`; no placer | legacy `VolcanoAsh.fallAsh` random TUFF circles | `FabricAsh` blocks hardening only |
| Bombs | rates, median size, speed; molten split by flight vs cooling time | legacy `VolcanoBomb(s)` MAGMA_BLOCK falling blocks, scripted aim, `createExplosion` | none |
| PDC | `pdcKgPerS`; `BURN_TREE`/`KILL_TREE`; `CHARRED_WOOD` kind | legacy `VolcanoPyroclasticFlow` TUFF piles, random | none |
| Dome | stiff lava piles in `LavaField` | `erupt dome explode` scripted PDC | none |
| Tubes, underfill, columns | insulated sub-crust transport; drained roofs freeze solid; lava axis built | — | — |
| Caldera | `RoofCollapse(reservoirId, volumeM3)` at `Plumbing.java:2082-2086` | legacy `VolcanoVentCaldera`, random | event ignored |
| Flank collapse, blast | inputs only: `Deformation`, `StressCells`, alteration, `PorePressure`, quakes | legacy manual `VolcanoLandslide` | none |
| Ground deformation | `deform.columns` vector, never written to blocks | — | — |
| Steam-blast ejecta | `Geothermal.crater` writes crater and argillic apron directly | log only | chat only |
| Surtseyan | wet split in `Conduit` | legacy `VolcanoVentSurtseyan` | none |
| Vent air blast | — | legacy explosion scheduler, `explosion.size`, `damageSize` | none |
| Succession | — | legacy `VolcanoSuccession` (`Math.random`), `recovery.*` | none |
| Lahars | nothing | nothing | nothing |
| Gas, vog | single 10 m surface layer; no plume injection, no wind | hazard effects | hazard effects |
| Lightning, sound | geothermal sounds only | legacy `TyphonSounds` random picks | vanilla sounds |

Visual protocol is at version 4. `AshPuff[]`, `PdcFront[]` and `Bomb[]` are filled only by
Paper's legacy engines through `VentExtras`, all with temperature NaN.

### Hooks left by subsurface and S8

- Events: `RoofCollapse`, `HydrothermalExplosion` (has `overpressurePa`, but no `rimM`,
  though `Groundwater.Explosion` has it), `Quake`, `FlankBreakout`, `EruptionStarted/Ended`.
- `stress.cells`: failed cells with plane, rake, slip, opening. Intended for ring faults and
  slide surfaces.
- `deform.columns`: (east, north, up) per 16-block column, never written to blocks
  (`subsurface-design.md:80-91`, `s8-design.md:240-247`). Known defect: the horizontal part
  of `Deformation.dike` is about 4× too large.
- `Okada85` (point shear and tensile) and `Okada92` (rectangular tensile) already exist in
  `core/stress`. `StressField` uses `Okada92` for dikes and sills; `Deformation.shear` and
  `Deformation` point sources use `Okada85`. Only `Deformation.dike` still uses its own
  shortcut.
- Alteration weakness: `Groundwater.alteration(x, z[, elev])`.
- `lava.ground`: the accumulate-then-raise ledger deposits should reuse.
- `HeatField.addSurfaceHeat` / `addJ`, meant for ash, bombs and PDCs.
- `SurfaceModel` listeners: deposits that go through them give heat, gas, water and stress
  feedback for free.
- `GroundStructure` already has maar-diatreme breccia roots.
- `Plumbing.AgedEruption(atS, volumeM3, style)`: no vent, position, composition or product
  split, so no edifice can be built from it yet. `CoarseSprint.java:1075` also solves the
  conduit with `VentEnvironment.DRY`, so aged eruptions are never wet.

### Platform gaps that block several products

- `HostWorld.place` does not carry the silica class, so core cannot place `ASH` by kind
  (`block-palette.md:618`).
- Axes exist (`HostWorld.AXIS_*`, `BlockWriter.place(..., axis)` at `:161`), but the
  one-argument `place` at `:157` writes `AXIS_Y`, and dike and sill expression uses it.
- No `BlockWriter` class for deposits or terrain. Today: LAVA 0.5, MAGMA 0.25, FEATURE
  0.125, ALTER 0.125 of `world.blockWrites` (800).
- No `EngineSet` share for products.
- No `BlockKind.BUILT` or placed-block record (needed for building damage).
- No `PUMICE`, `RED_SCORIA` or debris kind.
- No public `StateHash.unit` (only private `SiteSurvey.unit`).
- No `VirtualDisplay`, FancySitula or polymer-virtual-entity in the build.
- No wind or atmosphere model in core.
- No live weather in `HostWorld`.
- No ice or snow cover in `VentEnvironment` or `HostWorld`.

## Time scale and display speed

One tick is 3.6 s of physics and 50 ms of real time at 20 TPS, so the world runs 72× faster
than real time. Real-time speed of each product shown at the world clock:

| Product | Physical | Per tick | Real time on screen |
|---|---|---|---|
| Bomb flight | 5–30 s | 1–8 ticks | 50–400 ms |
| PDC front at 100 m/s | 100 m/s | 36 blocks | 720 blocks/s; a 10 km flow in about 1.4 s |
| Debris avalanche at 50–70 m/s | — | 18–25 blocks | 360–500 blocks/s |
| Lahar at 10 m/s | — | 3.6 blocks | 72 blocks/s |
| Plinian column to 20 km | about 2–4 min (*estimate*) | 35–70 ticks | 2–3.5 s |
| Umbrella spread at 10–50 m/s | — | 4–18 blocks | 72–360 blocks/s |
| 1 mm lapillus falling 20 km at about 5 m/s | about 1 h | about 1100 ticks | about 55 s |
| Fine ash | hours to days | — | minutes to an hour |
| Lava at 1 m/s | — | 0.36 blocks | 7 blocks/s |

So bombs, PDCs, avalanches and the rising column are nearly instant on screen. Spin, glow,
cooling colour and squash on landing cannot be seen in 50–400 ms. This is owner question 4.

## Shared groundwork

These are needed by more than one product. Each is a small commit.

- **Atmosphere and wind.** Per-world `atmosphere.*`: standard lapse 6.5 K/km to a tropopause,
  then isothermal; wind rising linearly to a tropopause jet, then falling (Carey & Sparks
  1986; Bonadonna & Phillips 2003). Feeds column, tephra, bombs, gas.
- **Live weather.** `HostWorld` reports rain and thunder per world: Paper `World.hasStorm` and
  `isThundering`, Fabric `ServerLevel.isRaining` and `isThundering`. Intensity during rain
  comes from biome rainfall statistics (flagged calibration). Needed by wet ash, washout, acid
  rain, succession and lahars.
- **Deposit ledger.** Generalize `lava.ground` (or add `deposit.ground`) so lava, tephra, PDC,
  avalanche and ballistic deposits add into one residual per column. Each cell also keeps age
  since its last deposit and its substrate (for succession), and a below-water flag.
- **One format bump.** The deposit ledger, tube void bounds, `LavaField` crystal fraction and
  porosity, and underfill state all change `lava.ground` or `LavaField`. Do them in one bump in
  step 3. The owner allows breaking compatibility.
- **`DEPOSIT` (or `TERRAIN`) writer class** with its own guaranteed share. Refused writes
  are recomputed from the ledger, as lava does.
- **`HostWorld.place` with silica class**, so `ASH` and `PUMICE` can be placed by kind.
- **New palette kinds:** `PUMICE` (`white_concrete_powder`, decided), `RED_SCORIA`
  (`blackstone`, decided), `DEBRIS`/lithic (proposed). Spatter stays folded into `SCORIA`
  (`block-palette.md:105`).
- **`VentOutput` exports:** jet speed and burst speed separately, grain-size median and σφ,
  carried size, exit gas fraction and temperature, fragmentation depth and porosity, residual
  water.
- **Event fields:** `HydrothermalExplosion.rimM`; `RoofCollapse` ring geometry later.
- **Ice and snow cover.** `VentEnvironment` gains ice thickness; `HostWorld` reports ice and
  snow over a column (see "Subglacial eruptions").
- **`StateHash.unit`** public deterministic hash.
- **Virtual displays.** `VirtualDisplay` interface; FancySitula vendored in its own module
  (MIT notice, our logger, ids from `Bukkit.getUnsafe().nextEntityId`, teleport-only moves
  first, skip `typhon:visual` clients); polymer-virtual-entity with `ManualAttachment` on
  Fabric. Measure viewers and bandwidth (community-frameworks Q7, Q11).
- **Visual protocol v5.** Plume centreline and umbrella, bomb launch records, richer PDC
  fronts, an `ASH_FIELD` message. Fix the javadoc that still says version 3.
- **Eruption record.** Vent, position, composition and the lava/tephra/PDC mass split on
  `AgedEruption`; book column, blast and avalanche so VEI is per event.
- **Products engine share** in `WorldRuntime` (`EngineSet.add`).
- **Off-thread runner.** One worker pool for pure functions on snapshots (tephra sums, PDC,
  avalanche, lahar). Results come back as a queue that the writer drains in budgeted pieces.
  The world never waits for a worker.

## Terrain under unloaded chunks

Products must not depend on loaded chunks (v0-parity: "bombs inert in unvisited chunks").

- Heights for routing PDCs, avalanches and lahars come from `SurfaceModel` (4-block cells,
  40 m). Where a cell was never observed it estimates from neighbours or the patch mean.
- For never-generated land, add an optional `HostWorld.generatorHeight(x, z)` like
  `aquiferLevel`: Fabric `ChunkGenerator.getBaseHeight` without loading; Paper through the
  vendored NMS module. `UNKNOWN` falls back to the `SurfaceModel` estimate.
- Every product books into the deposit ledger by column, loaded or not. The writer writes
  blocks when the chunk is loaded and open, as lava does. Catch-up on load is the same path
  for tephra, PDC, avalanche, lahar and bomb deposits.
- Bomb hits on builds need the placed-block record, which only loaded chunks have. Expected
  hits for an unloaded chunk with builds accumulate as owed hits and fire on load.
- A deposit that changes a column's height feeds `SurfaceModel` through its listener, so later
  flows see it.

## Eruption column and plume

**Model.** 1-D steady integral plume (Morton, Taylor & Turner 1956; Woods 1988; Sparks et al.
1997), with wind entrainment U_e = α|u − V cosφ| + β|V sinφ| (Bursik 2001; α ≈ 0.1,
β ≈ 0.5). Collapse, neutral-buoyancy height H_b and top height H_t all come out of the
equations, so the Richardson shortcut goes. Re-fit 2026-12-15: α is no longer a constant; it
follows the local Richardson number (Kaminski et al. 2005; Carazzo et al. 2008). See P1.

- Partial collapse needs a closure across the Carazzo et al. 2008 regime band (flagged).
- Wet columns: put `wetKgPerS` and water enthalpy into the source; collapse past a
  water/magma ratio of about 0.3 then emerges (Koyaguchi & Woods 1996). Replaces the fixed
  wet split.
- Umbrella: R(t) ∝ (λNq)^{1/3} t^{2/3} (Costa et al. 2013; constants **verify**), drifting
  downwind to a stagnation point.
- Thermals for bursts: z ∝ (B/N²)^{1/4} (Morton 1956; Woods & Kienle 1994; constant
  **verify**).
- Co-PDC plumes: buoyant point-source plume from PDC lofting, H = 8.2 Q^{1/4} with H in m and
  Q the heat release rate in W, for a standard atmosphere (Wilson et al. 1978; Sparks et al.
  1997; **verify**). Run the same integral model when the source is large.
- Stratospheric injection: the mass above the tropopause is booked for the sulfate veil (see
  "Gas").
- Checks, not runtime: Mastin 2009 band, Degruyter & Bonadonna 2012 with wind (also a cheap
  inverse for `Forecast`).

**Inputs.** `VentOutput` plus the new exports, magma temperature, conduit radius, vent
elevation, climate and lapse from `SurfaceModel`, the atmosphere.

**Writes.** No blocks. Fills `plumeHeightM`, a new `neutralHeightM`, `pdcKgPerS`,
`ashKgPerS`, umbrella state per vent (age, radius, drift).

**Display.**
- Vanilla: 4–12 virtual `text_display` impostors along the centreline, 3–8 flat ones for
  the umbrella, near players only, with LOD; `item_display` cloud models with the optional
  pack. Smoke particles at the base.
- Mod: volumetric or impostor plume from centreline samples.
- Real-time speed: a 20 km column rises in 2–3.5 s on screen (see "Time scale").

**Telegraph and counterplay.** The column is its own telegraph; the umbrella shows where ash
and lightning go. Counterplay is distance and staying upwind.

**Cost.** RK4 over 200–500 steps, about 20–60 µs per vent (*estimate*, not measured); cached
on quantised inputs. Protocol about 300 B per vent per update (*estimate*).

## Volcanic lightning

Built with the column (step 8), not with tephra.

**Model.**
- Vent discharges: small 10–100 m sparks at the vent during the explosive onset, at rates up
  to about 10⁴ per second (Thomas et al. 2007; Thomas et al. 2010, USGS PP 1769). They need
  no ice and happen below a −20 °C plume top. Charging by fracture and collision
  (Cimarelli et al. 2022). Visual only.
- Near-vent and plume lightning: rate tied to the ash rate. Kelud 2014 stroke rates rose sharply
  while the plume intensified and fell below 2 per minute once the rate was steady (Hargie et
  al. 2019). Flashes per kg fall with eruption size (Augustine 2006 to Hunga 2022). Ice in
  mature plumes adds charging (Cimarelli et al. 2022; Van Eaton et al. 2020, 2023). As built
  (2026-12-15): a power law of the ash rate fitted to these data, flagged, plus ice charging from
  the column's water (Deierling et al. 2008); the rise is not modelled (products.md P2, "Charging
  model" and its re-check).
- Two phases (Behnke et al. 2012, Redoubt): an explosive phase of small vent discharges from the
  onset (fracture charging), then a plume phase of larger discharges drifting downwind.
- Price & Rind 1992 (F = 3.44e-5·H^4.9 flashes per minute, H the cloud-top height in km) is
  a thunderstorm law. Use it only as a fallback calibration, with H the plume top, and say so.
- Flashes accumulate as "owed" and fire at 1. The position is chosen by the hash inside the
  charged plume footprint.

**Ground strikes.** A packet `lightning_bolt` is visual only: it cannot start fires or hit
lightning rods. Cloud-to-ground strikes must be real host strikes: Paper
`World.strikeLightning`, Fabric `LightningBolt` spawned in the level. They fall under the
charged plume within a few km (punishing-hazards "Volcanic lightning"). Vanilla's highest
point and lightning-rod rules then choose within that area. Intra-plume and vent flashes stay
packet bolts.

**Telegraph and counterplay.** Thunder and in-plume flashes before ground strikes. Lightning
rods; no wooden towers under the plume.

## Tephra fall and ash deposit

**Model.** Tephra2-style analytic advection-diffusion (Suzuki 1983; Bonadonna et al. 2005).
Closed form, deterministic, cheap, evaluable per cell, and matches the owner's "light analytic
model, not 3D grid". Ash3d and FALL3D are too costly.

- Release over height by a Suzuki or Beta profile, mostly near H_b.
- Grain size: 15 φ bins from −6 to +8. Bi-Gaussian TGSD with viscosity-dependent fine mode
  (Costa, Pioli & Bonadonna 2016).
- Settling: Bonadonna et al. 1998 regimes, Ganser 1993 shape drag (Bagheri & Bonadonna
  2016 is better). Particle density by size (Bonadonna & Phillips 2003); clast density from
  (1 − porosity)·ρ_melt instead of the flat 1500.
- Aggregation of fines below 63 µm depends on liquid water in the plume. Water comes from
  `wetKgPerS`, magmatic water and entrained humidity. Aggregates need liquid water; about
  15 wt% gives well-formed accretionary lapilli in experiments (Van Eaton et al. 2012), and
  hail-forming plumes aggregated about 95 % of the fine ash at Redoubt 2009 (Van Eaton et al.
  2015). Use the Costa et al. 2010 aggregation model (**verify**) in place of the fixed
  Cornell et al. 1983 fractions. Wet and co-PDC plumes then give more aggregates.
- Checks: Pyle 1989 exponential thinning; a Tephra2 reference case.
- Re-fit 2026-12-15 (Bonadonna 2005 and 1998, Costa 2016 read): settling takes the slowest of the
  three laws, continuous where they meet; the diffusion law and the single log-normal stay. See
  products.md P6.
- Re-fit 2026-12-15 (Costa 2010, Van Eaton 2012 and 2015 read): aggregation takes each size by
  Van Eaton et al. 2012's coefficients at the aggregates' liquid water, from 15 wt%; the 95 % and
  the 63 µm cut are gone. See products.md P6.

**Airborne concentration.** Tephra2 integrates over height and gives only ground load. The
ash fog, visibility, the inspect tool and PDC suffocation need concentration where a player
stands.
- Near the ground, concentration of size class k is the deposition rate of k divided by its
  settling speed: C_k = Ṁ_k / v_s,k. This comes free from the same sum.
- Aloft, use the same advection-diffusion with the vertical structure kept: each release
  height in the Suzuki profile is a source that falls at v_s while it drifts.
- Compare against FALL3D or Ash3d cases (Folch 2012 review) as a check, not at runtime.
- Inspect: an `AIRBORNE_ASH` layer next to `ASH` and `WIND`.

**Writes.**
- Release phases per vent, closed on a 10 % height change, a wind change, or about 10 min of
  simulated time.
- `ash.ground` raster: thickness, mass per size class, silica, wet fraction.
- Blocks through the deposit ledger: below 2 mm `ASH` by silica. Lapilli 2–64 mm by clast
  type: pumice lapilli `PUMICE`, scoria lapilli `SCORIA`, lithic lapilli `GRAVEL`. This
  changes `block-palette.md:125`, which maps all lapilli to gravel (owner question 18). Loose
  ash beyond repose moves downhill.
- Into water: tephra landing on water settles to the bottom and is booked there; nothing is
  written at the surface (see "Pumice rafts").
- Roof load ρgh against 2.0 / 3.0 / 4.5 / 7.0 kPa (Spence et al. 2005), shedding by pitch
  (Osman 2023). Needs `BUILT` and a `COLLAPSE` alteration.
- Crop and pasture burial by thickness (Craig et al. 2016, 2021; **verify**).
- Soluble fluoride adsorbed on ash, kept as a ledger value per area (see "Gas").

**Effects on people.** Horwell & Baxter 2006 review real respiratory effects: acute
irritation, asthma attacks, and a chronic risk from crystalline silica. The earlier line "ash
fall does not hurt people" misread it. Proposal: concentration-driven effects only.
- Reduced visibility from airborne concentration (the fog level).
- Eye and airway irritation above sourced PM10 levels. WHO 2021 sets the 24-hour PM10
  guideline at 45 µg/m³; heavy ash fall reaches mg/m³ (**verify** values from IVHHN).
- No direct damage. Owner question 30.
- Re-fit 2026-12-15 (Horwell & Baxter 2006, Lock 1995, Gasteiger 2011 read): irritation also above
  Montserrat's hourly mask level, 100 µg/m³ PM10; Q_ext = 2 sourced and checked against the
  Munich ash retrieval. See products.md P9.

Clasts big enough to matter (lapilli and up) use the per-clast energy rule from
`punishing-hazards.md:162`: below about 3 cm nothing breaks; larger lapilli break glass. The
size label does not decide.

**Display.**
- Vanilla: ash-fog biomes by packet (3–4 levels, grey fog and grass, ash particles) from the
  built-in datapack; forced ash particles near players. Biome sending needs NMS in the
  vendored module on Paper; on Fabric the same vanilla packet (`ClientboundChunksBiomesPacket`)
  is sent from the server. Check the 26.3 environment-attribute format.
- Mod: ash curtain, thin-deposit tint, layered `typhon:ash`.
- Inspect: `ASH`, `AIRBORNE_ASH` and `WIND` layers.
- Real-time speed: lapilli land in about a minute on screen, fine ash over minutes to an hour.

**Telegraph and counterplay.** Thin layers shown below one block; roof load in kPa in the
inspect tool; rain on fresh ash visible. Stair roofs, strong roofs, shovelling ash off roofs
(Heimaey 1973).

**Cost and backlog.** About 225 Gaussians per cell per phase. A VEI-4 phase over 50 km at
160 m is about 1e8 multiply-adds (about 100 ms, *estimate*). Spread over 200 ticks, that is 12
minutes of simulated time, longer than a phase lasts. One vent then makes work faster than it
is finished, and several vents or worlds pile up. So:
- Evaluate the Tephra2 sum off-thread on a snapshot of the phase and wind. It is a pure
  function.
- Adaptive raster: fine (160 m or 4×4 blocks) near the vent, coarser with distance (up to
  640 m far out), refined only where the thickness gradient is large.
- Order: cells near loaded chunks first, the rest later as catch-up.
- When the queue grows, merge waiting phases of the same vent into one (sum of masses,
  mass-weighted height and wind).
- Test: the queue stays bounded in a long Plinian run.
- Memory about 1.6 MB for a 50 km domain (*estimate*).

## Ballistic bombs

**Model.**
- Launch: gas-drag acceleration in the jet, so big clasts leave slower (Wilson 1972); slug
  burst speed already in `Conduit`; shock-tube speed for Vulcanian and steam blasts (Woods
  1995; Alatorre-Ibargüengoitia et al. 2011).
- Flight: quadratic drag with air density by altitude, wind, shape-dependent drag and spin
  (owner decision; Mastin 2001 "Eject!"; Bertin 2017 for shapes). Cd also varies with Mach
  near 200 m/s (Mastin 2001).
- So the path does not depend only on θ, v₀²/(gL) and h/L. That holds only for constant air
  density, no wind and a fixed Cd. The baked universal table is dropped.
- Instead, integrate each representative bomb directly. Quadratic drag with RK2 at 0.1 s over
  a 5–30 s flight is 50–300 steps, a few µs per bomb (*estimate*).
- Reduced-drag zone near the vent from the expanded-gas hemisphere (flagged; replaces Eject!'s
  user-set distance).
- Cooling per size class: conduction-limited crust δ ≈ 2√(κt) for large bombs (Bi ≫ 1).
  Conduit's lumped `molten` split overstates cooling and stays only as a forecast.
- State at impact: Deborah number decides ductile or brittle (Dingwell & Webb 1989). Shapes
  (ribbon, spindle, cow-dung, bread-crust, block) by viscosity, spin, residual water (Wright
  et al. 2007; Sumner et al. 2005). Thresholds flagged.
- Landing: hot fast accumulation welds to spatter (agglutinate, written as `SCORIA`), cold
  gives loose `SCORIA` at about 30–33° (Head & Wilson 1989; Wood 1980). Ductile splash goes to
  `LavaField.add`.
- Into water: clasts settle to the bottom; light pumice floats (see "Pumice rafts").
- Impact: E = ½mv² against glass 8–20 J, sheet roof 0.4–1 kJ, reinforced concrete 4–12 kJ
  (Spence 2007; Williams 2017, **verify**); ×3 cushioning at 5 cm ash (Williams 2019).
  Ignition from heat content and contact time (Hadden et al. 2011). Craters by Holsapple
  1993 scaling are sub-block on natural ground.

**Implementation.** Three tiers so cost does not grow with the bomb count:

1. Mass tier: bomb mass per step over a quadrature of size, speed and angle, integrated
   directly and booked into a per-vent ring × sector landing record and the deposit ledger.
   Cones emerge from the landing distribution. Recomputed only when the vent state or wind
   changes by a quantum, resumable. About 3000 trajectories (*estimate*: 8 sizes × 6 speeds ×
   8 angles × 8 azimuths) at a few µs is about 10 ms per recompute, sliced.
   - *Shortcut, flagged:* the mass tier uses the mean Cd of each shape class, no spin and no
     Mach dependence, and interpolates between quadrature nodes. The event and display tiers
     use the full model.
2. Event tier: for each built block and player in reach, expected hits λ = n·A·dt add to an
   owed-hit accumulator. A hit fires when it reaches 1; which bomb and where on the target
   are chosen by the hash. No Poisson draw. The punishing tilt lives here.
3. Display tier: a few representative bombs per vent per tick, capped per viewer. Every
   event-tier bomb is shown.

**Fissure line sources.** A fissure is a set of `Plumbing.fissure` segments, not one vent.
Each segment gets its own line-source launcher, so cones and ramparts form along the strike
(see "Fissure fountains").

**Display.**
- Protocol v5 sends a launch record once (about 48 B, *estimate*); the mod integrates the same
  core function per frame.
- Vanilla: 1–4 virtual `block_display` per bomb, scale per shape, brightness 15 above about
  600 °C, block changing as it cools, squash on landing. Displayed size d × display scale.
- Real-time speed: 50–400 ms per flight at the world clock (owner question 4). The sag
  numbers in `community-frameworks.md` assume real time and must be corrected.

**Telegraph and counterplay** (punishing-hazards "Telegraph", "Counterplay"). Felt swarms,
inflation, rising SO₂ and early short bursts; the drag-based reach ring in the inspect tool.
Distance beyond the ring, strong roofs, a little ash on tile or concrete roofs, shutters.

**Cost.** Mass tier about 10 ms per recompute, sliced. Display about 2 µs per bomb
(*estimate*). Engine share 0.25 is an *estimate* to revisit after the tick guard.

**Steam-blast ejecta** reuse the launcher with cold lithic blocks and the shock-tube speed
from `HydrothermalExplosion.overpressurePa`. This replaces part of `Geothermal.crater`'s
direct apron write.

## Fissure fountains, ramparts and Pele's hair

**Model.**
- Fountain height and structure from gas content and volume flux (Wilson & Head 1981; Head &
  Wilson 1989).
- Most clasts stay in the optically thick core, land hot and join the lava. The outer fountain
  cools more. Where clasts land above the glass transition at a high accumulation rate they
  coalesce into clastogenic lava (`LavaField.add`); at a lower rate they weld into spatter
  ramparts; cold ones build cinder cones (Head & Wilson 1989). The split comes from
  accumulation rate against cooling, not a fixed share.
- Per segment: a line-source launcher, so ramparts grow along the strike.
- Pele's hair and tears: fine glass from low-viscosity fountains. Fast jets favour hair, slow
  jets tears (Shimozuru 1994; Moune et al. 2007 for Masaya samples; **verify**). A fine glass
  size class deposited downwind through the tephra kernel. Mod display only; on vanilla it is
  part of the ash.

**Display.** A curtain-of-fire impostor per segment: glowing virtual displays along the
segment, height from the fountain. Mod: per-segment fountain particles.

**Telegraph and counterplay.** Ground cracks and the dike's quakes along the strike before
the fissure opens. Stay off the strike.

## Pyroclastic density currents

**Model.** Two-layer depth-averaged current (Doyle et al. 2010; Kelfoun et al. 2017).

- Dense layer on the 40 m `SurfaceModel` grid: shallow water with retarding stress
  T = T₀ + ρu²/ξ (Kelfoun 2009, 2011; T₀ a few kPa, ξ 100–1000 m/s², both calibrations).
  Coulomb is rejected: wrong deposit shapes and speeds.
- Dilute layer on 80 m cells: box-model physics (front u = Fr√(g′h), settling, air
  entrainment). Overtops ridges when u²/2g′ > Δh; lofts when lighter than air and hands
  mass to the co-PDC plume (Woods & Wohletz 1991; Bursik & Woods 1996).
- Sources: column collapse (from the column model), dome collapse and Vulcanian blasts
  (dome model), lateral blast (collapse model), wet base surges at about 100 °C.
- Shore: dense part deposits under water and makes steam (littoral explosions via the
  `HydrothermalExplosion` path); dilute part runs on over water (Krakatau 1883).
- Ash concentration in each layer gives suffocation and visibility where an entity stands.
- Checks: energy line H/L (Hayashi & Self 1992; Ogburn & Calder 2017); area ∝ V^{2/3}
  (Widiwijayanti 2009).

**Writes.**
- Per-cell ledger after passage: deposit thickness and temperature, peak P_dyn, peak T, flow
  vector, arrival time.
- Per-event record: volume, runout L, drop H, H/L, area. Replaces v0's flow-length statistics
  and metrics.
- Deposit by the ledger: `TUFF` where it welds (about 600–750 °C, Quane & Russell 2005,
  **verify**), else `ASH` by silica or `PUMICE`. Deposits in water settle to the bottom.
- Deposit heat into `HeatField`, so rootless fumaroles emerge from `Geothermal`.
- Trees: topple when P_dyn > π d² MOR / (16 C_d H²) (Clarke & Voight 2000), along the flow
  vector; char by temperature (below about 250 °C kill, from about 300 °C `CHARRED_WOOD`;
  Scott & Glasspool 2005). New alterations `TOPPLE(dir)` and `CHAR(degree)`; toppled logs use
  `AXIS_X` or `AXIS_Z`.
- Buildings: P_dyn on a 1 m² face against class thresholds 1–20 kPa (Spence 2004; Zuccaro
  2008, **verify**). Wrecked blocks join the load and end in the deposit.
- Entities: burn by heat transfer, push by ½ρu², suffocation by concentration; vanilla
  damage with armour.
- New events `PdcStarted`, `DomeCollapse`. `Forecast` gains an energy-line reach.

**Display.** Vanilla: a few large virtual puffs along the dilute front, smoke particles, ash
fog after passage. Mod: dense ribbon, dilute puffs, phoenix plumes, glowing deposit.
Real-time speed: about 36 blocks per tick, a 10 km flow in about 1.4 s.

**Telegraph and counterplay** (punishing-hazards "PDC pressure and heat"). Dome growth, column
height near collapse, the energy-line reach in the inspect tool. High ridges, solid walls with
few windows facing the vent, shutters, a closed non-flammable room as a partial refuge.

**Cost.** The earlier "10³ cells, 3 ms" was far too small.
- Dense layer: a 10 km × 2 km collapse flow is about 1.25×10⁴ cells at 40 m. Merapi 2010 and
  Pinatubo-sized flows are 10⁴–10⁵. At about 0.2 µs per cell-substep and 15 substeps
  (*estimate*, from the old figure), that is 30–300 ms per tick.
- Dilute layer: a 10 km × 10 km spread at 80 m is about 1.6×10⁴ cells; a lateral blast or
  large Plinian collapse 10⁵. Fewer substeps, so about 10–100 ms per tick (*estimate*).
- The products share of a 2 ms tick is about 1 ms. Slicing with slow motion would stretch a
  100 s flow over many minutes and freeze deposits meanwhile.
- So: run both layers off-thread on a terrain snapshot (heights, ledger, `BUILT` mask) and
  apply results in budgeted pieces: deposits, alterations, entity effects. Entity effects use
  the per-cell peak state when the writer reaches them, at the cell's arrival time.
- Small flows (a few hundred cells) may run on the slice.
- Fallback: Lagrangian parcels on flow paths (Perla et al. 1980) plus a box model per lobe.

## Vent air blast and crater

Step 18 deletes `explosion.size` and `damageSize`. Their effect on entities and blocks near
the vent needs a physical successor.

**Blast wave.**
- Energy from the explosion: the shock-tube or plug-failure overpressure and gas volume
  (Vulcanian, steam blasts), or isentropic expansion for lateral blasts (Kieffer 1981).
- Overpressure against scaled distance Z = R / W^{1/3} (Kinney & Graham 1985, with W as TNT
  equivalent); volcanic burst pressures from microbarograph records (Morrissey & Chouet 1997,
  0.2–7.5 MPa vent pressures, **verify**).
- Effects at the 1 m scale: knockback by the impulse, damage by peak overpressure, glass
  breakage at about 1 kPa (Glasstone & Dolan 1977, **verify**).
- Instant on screen (one tick). The sound arrives later by distance at 340 m/s, which is
  visible in real time beyond about 17 km.

**Crater and conduit erosion.**
- Conduit radius grows by wall erosion during sustained eruptions (Macedonio, Dobran & Neri
  1994, **verify**).
- Crater excavation by explosion energy and scaled depth, the same scaling as maars (below).
- The crater shape changes through the terrain writer: excavation books a negative deposit,
  ejecta go to the launcher. The rim and vent position follow.

**Telegraph and counterplay.** Rising carapace pressure and quakes before a Vulcanian blast.
Distance and cover; glass on the vent side breaks first.

## Phreatomagmatic landforms: maars, diatremes, tuff rings and tuff cones

`subsurface-design.md:3434` gives the tuff ring to this stage. `GroundStructure` already has
maar-diatreme breccia roots.

**Model.**
- Explosion energy from the wet mass (`wetKgPerS`) times its thermal energy and a conversion
  efficiency that peaks near the optimum water/magma ratio (Wohletz 1986, **verify**).
- Crater size by scaled depth d / E^{1/3} (m/J^{1/3}): the depth of the explosion below the
  surface over the cube root of its energy. Crater radius and ejecta reach follow from it,
  with an optimum scaled depth; deeper blasts stay underground and only stir the diatreme
  (Valentine et al. 2014; Graettinger et al. 2014; coefficients **verify**).
- Repeated explosions at varying depth deepen and widen the diatreme; the crater floor drops
  as the breccia column subsides (Valentine & White 2012, **verify**).
- Ring: wet base surges and fall build low, wide tuff rings; more water and steadier
  explosions build steeper tuff cones (Wohletz & Sheridan 1983, **verify**).

**Writes.** Crater excavation through the terrain writer; ring beds as `TUFF` or `ASH`
through the ledger; diatreme breccia into `GroundStructure` under the crater.

**Flagged.** `Conduit`'s `ratio·exp(1−ratio)` and `waterAccessCoefficient` (see "Source terms
in core") should be replaced by the efficiency curve and a sourced inflow law.

## Surtseyan and submarine eruptions

Legacy `VolcanoVentSurtseyan` has no replacement yet.

- Shallow water over the vent (`VentEnvironment.waterDepthM` below the suppression depth):
  cock's-tail jets. The bomb launcher fires wet slurry clasts of ash and water; the wet column
  goes to the column model (Thorarinsson 1967; Kokelaar 1986, **verify**).
- Deeper than `waterSuppressionDepthM` (`ConduitConfig`, 60 m): no atmospheric column. An
  underwater plume shows discoloured water above the vent (mod display; vanilla by particles).
- The tuff cone builds through the ledger under and above water until it emerges; then the
  vent goes dry and the style changes by itself.
- Lava stays pillow lava or hyaloclastite (`LavaRheology` already does this).
- Delete `VolcanoVentSurtseyan` (step 22).

## Pumice rafts and tephra in water

v0-parity ("Pumice cloud") gives rafts to this stage.

- Clasts less dense than water (from the porosity export) float. They drift with wind
  (a windage share) and currents on the sea or a lake (Jutzeler et al. 2014, **verify**).
- They become waterlogged and sink; the time grows with clast size (Whitham & Sparks 1986,
  **verify**). Then they join the bottom deposit.
- Ash, lapilli and PDC deposits that land in water settle to the bottom through the ledger.
  Nothing is written at the surface.
- Vanilla display: virtual `block_display` rafts, never blocks.
- Palette problem: vanilla concrete powder (the `ASH` and `PUMICE` stand-ins) turns into
  concrete next to water. Bottom deposits and wet shores need a stand-in that does not (owner
  question 18).

## Subglacial eruptions

`VentEnvironment` has only liquid water depth and aquifer inflow, so an eruption under ice is
impossible today.

- Add ice and snow thickness to `VentEnvironment` and a `HostWorld` read of ice, packed ice,
  blue ice, snow and powder snow over a column.
- Heat flux melts ice at q / (ρ_ice L_f), L_f = 334 kJ/kg. Meltwater makes the eruption wet
  through the existing water path (Gjálp 1996; Gudmundsson et al. 2004, **verify**).
- Meltwater is stored under the ice until the lake nears flotation, then drains as a
  jökulhlaup. Grímsvötn floods often start some tens of metres below flotation (Björnsson
  2002, 2010; **verify**). The flood goes to the lahar solver.
- The ice cauldron is deformation of the ice blocks above the melt.
- Can be scheduled with lahars.

## Ground deformation written to blocks

`subsurface-design.md:87-91` and `s8-design.md:247` give block writing to this stage.

- Wire `Deformation.dike` to the existing `Okada92` surface solution, as `StressField` already
  does. This fixes the 4× horizontal error. No new Okada code is needed.
- Per column of `deform.columns`, keep the displacement not yet written. When the vertical part
  crosses one block, raise or lower the column by one block (the lava residual rule). When the
  horizontal part crosses one block, shift the column sideways.
- Fault scarps: `Okada85` shear slip from `stress.cells` failures gives a step across the
  fault trace. Write the step where it crosses a block.
- Players and entities on a moving column move with it (entity scheduler on Folia).
- Strain damage to long rigid builds (punishing-hazards "Strain damage"): blocks that span a
  strain or tilt gradient crack. Needs a per-block damage state on built blocks.
- Telegraph: inspect deformation layer, cracked roads first (Leilani 2018). Counterplay:
  short, separate buildings off the strain zone.

## Lava domes

**Model.** Let the dome emerge in `LavaField` instead of a label.

- Remove the `Conduit` lava/dome split and the dome-collapse shortcut. `domeKgPerS` and dome
  PDC mass become observed values.
- Carry vent crystal fraction and porosity into `LavaField` cells; use Costa et al. 2009
  relative viscosity; lift the 0.55 crystal cap to `Magma.MAX_PACKING` so lava can jam.
- `DomePlug` per vent: Iverson et al. 2006 plug ODE with rate-weakening friction (μ 0.4–0.6)
  when the vent lava is jammed. Gives spines and drumbeat quakes.
- Carapace gas pressure by erfc diffusion (Voight & Elsworth 2000; k 1e-14–1e-11 m²).
  Vulcanian trigger Δp > σ_t + ρgd (σ_t 1–10 MPa); fragmenting share by Δp > σ_t/φ
  (Spieler et al. 2004). The same plug-failure model replaces the v0 summit explosions.
- Collapse: infinite-slope FS on margin cells with Hoek-Brown strength, gas pore pressure,
  quake k_h. Cold shallow failures become talus; hot or deep ones raise `DomeCollapse` and
  feed the PDC engine. Talus keeps the dome's own rock kind, since it is broken dome lava
  (design choice, no number).
- Checks: Blake 1990 plastic profile, Huppert 1982 spreading, Fink & Griffiths 1998 regime
  order (thresholds **verify**), Watts et al. 2002 rates.
- Optional later: Barmin, Melnik & Sparks 2002 cycles.

**Writes.** Through `LavaField` (LAVA class). Needs `LavaField.remove(x, z, m³)` for
explosions and collapses. Format change in the single step-3 bump.

**Display.** Lava cells cover the dome. Rockfall as virtual block displays and dust.

**Cost.** Plug and gas O(1) per vent. FS sweep about 1 µs per woken cell, resumable.

**After P16 (2026-12-20).** What the papers read for P16 changed in this model. Details are in
`products.md`, P16.

- Costa et al. 2009 (read) is finite at every crystal fraction, so there is no jam to lift a
  cap to. The 0.55 cap is gone; lava stalls by its yield strength and viscosity. Row 7 of
  their Table 1 is used for every magma and lava.
- The yield strength of dome interiors is 0.4–5e5 Pa (Fink & Griffiths 1998, read). The
  Heymann form as Mueller et al. 2010 give it (read) is calibrated on two of their domes.
- Huppert et al. 1982 (JVGR, read): the Soufrière 1979 dome slowed linearly with its height
  and stopped at hydrostatic balance. The lava over a vent now loads its conduit.
- The dome-collapse shortcut stays until the FS collapse above replaces it (P17).
- Fink & Griffiths' regime ranges (Table 2) are read; the **verify** above is closed.
- Checks run: Soufrière Table II (heights 17 % short by day 90) and the Ψ_B regime order.
  Not read: Blake 1990, Watts et al. 2002, Griffiths & Fink 1993 and 1997. Fink & Griffiths
  quote the dome rates used instead of Watts.

## Lava tubes, underfill and cooling columns

**Scale finding.** Most real tubes (1–10 m) and inflated sheets (1–5 m) are below one 10 m
block. Display scale is owner question 9.

**Model.**
- Roofing: existing drag check plus a beam check σ = (ρgc + q)L²/(2c²) ≤ T with a sub-grid
  channel width (flagged; Peterson et al. 1994; beam is conservative per Blair et al. 2017).
- Tube cooling of 0.5–1 °C/km (Keszthelyi 1995) is expected from the insulated transport but
  untested. Make it a field benchmark.
- Drainage: when supply stops, keep the roof and book the void instead of freezing solid.
  Write lining, air, roof. A failing roof becomes a skylight with rubble.
- Downcutting: Kerr 2001 form, or the Kauahikaua et al. 1998 10 cm/day as a calibration.
- Inflation: lift needs ΔP > ρgc; tumulus clefts by the plate test (Rossi & Gudmundsson 1996).
- Underfill: beam check on the cave roof with Hoek-Brown rock-mass strength; on failure or an
  opening, hand volume to `CavityFlow` with a new SURFACE feed kind.
- Cooling columns of frozen dikes and sills: axis normal to the walls (DeGraff & Aydin 1987).
  Pass the axis from expression through `BlockWriter.place(..., axis)`.
- Ocean entries: laze as a new `HCL` gas from seawater steam (Edmonds & Gerlach 2006,
  numbers **verify**); rootless and littoral cones when P_steam > ρgh + Tc/L, sending clasts
  to the bomb launcher.

**Writes.** LAVA writer class. Void bounds go into the single step-3 format bump. Cave reads
go through the `WorldService` section allowance, never synchronous.

**Cost.** O(1) per cell update.

## Calderas

**Model.** Force balance on the roof: onset at ΔP_c = 4τR with R = H/D and Mohr-Coulomb τ
on the ring fault (Roche & Druitt 2001). Replaces the fixed `rock.roofStrength` 2e7 Pa.

- Style emerges: R below about 1 with a closed ring gives a piston; the ring faults first dip
  outward as in the literature, and the failure cascade sets their direction (owner decision
  of 2026-12-12). A partial ring gives a trapdoor; R above about 1–1.4 (**verify**) gives
  stoping that climbs before the surface drops (Acocella 2007; Lipman 1997).
- Piston subsidence as stick-slip steps δ = (τ_s − τ_d)·2πr_f H·βV/A_p² (Kumagai et al. 2001;
  Segall & Anderson 2021), each a `Quake` and a pressure step back into the reservoir.
- Collapse during the eruption, as at Bárðarbunga 2014 and Kīlauea 2018. The `!erupting`
  gate and the once-only `r.collapsed` must go.
- Downsag and resurgence come from the existing Mogi deformation.
- Ring-fault and caldera-floor vents are ordinary dikes using the opened ring cells. Vents
  over the dropped block move down with it.

**Writes.** New `CalderaSlip` event with ring geometry. Subsidence per column through the
terrain writer, whole-block rule; everything on the column moves down with it, including
players. 1e5–3e5 writes for a 2 km caldera, spread by the slip steps.

**Telegraph and counterplay.** Ring-fault quakes and the subsidence bowl in the inspect tool.
Stay off the caldera floor during an eruption.

## Flank collapse, debris avalanche and lateral blast

**Model.**
- Stability: 3D Bishop on columns (Reid et al. 2000; Scoops3D), with Hoek-Brown strength
  reduced by alteration and damage, pore pressure (including thermal pressurisation, Reid
  2004), intrusion push from the `Okada92` surface solution, quake k_h (Hynes-Griffin &
  Franklin 1984, flagged). Candidate surfaces: connected failed `StressCells` plus seeded trial
  surfaces. Re-test on a quantum change, no timer.
- Avalanche: depth-averaged granular flow with Voellmy (μ 0.05–0.15, ξ 100–1000) or constant
  retarding stress (Kelfoun & Druitt 2005, τ₀ **verify**). Bulking about 20 % (Glicken 1996,
  **verify**). Megablock tracers rest as hummocks keeping source kinds.
- Lateral blast: where unloading gives ΔP > σ_t/φ, energy from isentropic gas expansion
  (Kieffer 1981) plus flashing pore water (IF97 in `WaterSaturation`). Box-model current on
  rays from the scar; dynamic-pressure zones for removal, toppling and searing (Clarke &
  Voight 2000; Valentine 1998; **verify**). The blast wave uses the "Vent air blast" model.
- After: fumaroles on the scar from the damage and permeability path; the vertical column
  only if `Conduit` finds it under the lower load.
- Vent geometry after a slide or collapse: the conduit top moves to the new surface; a vent
  inside the scar moves to the scar floor; the crater rim removed with the scar is gone from
  the summit record. Same for a caldera (v0-parity gap).

**Writes.** New `FlankCollapse` and `LateralBlast` events. Scar removal and deposit through
`SurfaceModel` and the terrain writer.

**Telegraph and counterplay.** Flank bulge, quakes and steaming altered ground. Stay out of
the bulging sector and its valleys.

**Cost.** FS about 1 ms total, resumable. Avalanche 1e7–1e8 cell updates for a large event:
off-thread on a terrain snapshot, results applied in budgeted pieces (same runner as PDCs).

## Lahars

The lahar report was cut short. What it settled:

- Starts: Hortonian runoff on fresh tephra when rain intensity exceeds infiltration (Pierson
  & Major 2014; Jones et al. 2017), shallow slides of wet tephra (Iverson 2000), snow and ice
  melt by PDCs (Ruiz 1985; Pierson et al. 1990), crater-lake breakout, jökulhlaup at
  flotation (see "Subglacial eruptions").
- Flow: local-inertial shallow water (Bates et al. 2010) with Manning for water and Voellmy
  for debris flows; rheology by sediment concentration (Pierson & Costa 1987).
- LAHARZ (Iverson, Schilling & Vallance 1998) as a cheap closed-form check.
- Needs live weather (shared groundwork) and the tephra field. Cost: a Ruiz-sized lahar at
  10 m cells is about 50–100 ms per tick, so it runs on the off-thread runner.
- Telegraph and counterplay (punishing-hazards "Lahar pressure"): rain on fresh ash; high
  ground above the channel; a slab or stair floor counts as a raised floor up to about 0.3 m.

## Gas, acid rain and the sulfate veil

- Inject SO₂ at plume height into a new upper gas layer, advected by the wind.
- SO₂ to sulfate conversion for vog.
- Acid rain: during live rain, wash SO₂, HCl and HF out of the plume and the surface layer
  into the existing acid dose (`GasField.acidDosePpmS`) downwind. Scavenging coefficient from
  Seinfeld & Pandis (**verify**).
- HF adsorbed on ash: soluble fluoride per kg of ash, booked per area with the deposit. Early
  phreatic and phreatomagmatic ash from crater lakes carries the most (Cronin et al. 2003).
  About 2000 sheep died of fluorosis after Ruapehu 1995–96 under 1–3 mm of ash (Cronin et al.
  2003; USGS). Keep it as a ledger value even if no livestock effect is built yet.
- Stratospheric injection: SO₂ carried above the tropopause by the column. Conversion to
  sulfate with an e-folding time of about 35 days (Bluth et al. 1992, via IPCC AR4), aerosol
  removal with an e-folding residence of about 1 year (Robock 2000). This drives the
  `typhon:sulfate_veil` timeline and the `haze` clock. Coupling the veil to world climate
  changes the whole world (owner question 31).
- CO₂ pooling in cellars and tunnels: needs a room-aware 3D gas pool; `GasField` is one 2D
  layer. Out of scope for this stage (owner question 32).
- Ash fall does not burn. The burning ash cloud of v0 is dropped; heat belongs to PDCs.

## Vegetation succession

The owner put succession in this stage (v1-eruption-products-decisions). Today only the legacy
Paper `VolcanoSuccession` exists (`Math.random`, `recovery.*` rolls); Fabric has nothing.

**State.** Per ledger cell: age since the last deposit, and the substrate (lava rock kind,
scoria, ash, PDC deposit, debris). Kept in the deposit ledger, so it costs no new layer.

**Rates.**
- From biome climate: temperature and rainfall from `SurfaceModel`, plus live rain.
- From substrate: ash and scoria colonise faster than lava rock; a'a faster than pāhoehoe
  (del Moral & Grishin 1999; Walker & del Moral 2003; **verify** rates).
- From distance to surviving plants: seed rain falls off with distance to the nearest living
  vegetation (del Moral & Wood 1993, **verify**).
- Suppressed by surface heat (`HeatField`), gas dose (`GasField`) and fresh ash.
- Each rate is a flagged calibration until the full texts are read.

**Stages.** Hot rock → bare → pioneer (the mossy variant if the rock has one, else skipped;
moss carpet or ferns on top) → weathering (gravel or coarse dirt top layer) → grass → shrubs
and trees taken from surviving neighbours. Only the top layer changes.

**Regression.** Thick new ash, heat or gas push a cell back to an earlier stage and reset its
age.

**Catch-up.** The stage is a function of age, rates and a coordinate hash for the exact
threshold of each block. On chunk load it is computed from the age, so unloaded land catches
up without stepping.

**Tree line.** No trees where the growing-season mean air temperature is below about
6.4–6.7 °C (Körner & Paulsen 2004 give 6.7 ± 0.8 °C ground temperature; later work 6.4 °C).
Air temperature from `SurfaceModel` climate with the 6.5 K/km lapse. Grass only above the tree
line up to a lower threshold (flagged).

**Settings.** Biome change off by default, per-world toggle (owner decision). A per-world speed
multiplier, default above 1 (owner question 38).

## Edifice from aged eruptions

Gaia pre-ages every site 10,000 years, and `through` sprints record eruptions without building
anything. New volcanoes stay flat.

- Record vent, position, silica and the lava/tephra/PDC mass split in `CoarseSprint.java:1075`
  (`AgedEruption`). Solve with the real `VentEnvironment`, not `DRY`.
- Build the edifice from that record through the deposit ledger with the bomb and tephra
  kernels, right after they exist (step 13), not at the end.
- It goes through the same writer and catch-up, so it costs nothing extra on unloaded land.
- Re-fit 2026-12-15 (Huppert 1982 read): the lava shield takes the constant-flux shape that goes
  with its 0.715 front, in place of the fixed-volume (1 − r²/R²)^(1/3). See products.md P8.

## Sound

Sounds as `WorldEffect`s from physical events: burst mass, jet mass flux, effusion rate,
crust breakage, slide volume, blast overpressure. Sound arrives by distance at 340 m/s.
Vanilla sounds stay as the fallback; real recordings or synthesis in the mod are still to
research.

## Folia

- Tephra rasters span many regions; PDC, avalanche and terrain writes cross region borders.
  Each block write is scheduled on the owning region (`RegionScheduler`), batched per region.
- Moving entities (caldera, deformation, PDC push, blast knockback) goes through the entity
  scheduler.
- Virtual display packets are sent from the player's region thread.
- Real lightning strikes run on the region of the strike position.
- Each writer gets a Folia test or a guard that refuses a write from the wrong thread.

## Fabric parity

Fabric has no products today. Every step below names its Fabric host work and needs a
gametest in two modes: with the mod on the client, and vanilla-compat (vanilla client on a
Fabric server). Vanilla-compat uses the same vanilla packets as Paper: biome packets,
virtual displays through polymer-virtual-entity, vanilla lightning and sounds.

## v0 parity successors

From v0-parity "Gaps inside rows":

- Builder (`VolcanoVentBuilder`, stop at target Y): the successor is a guided-mode height
  target (S6), where the eruption is plugged once the summit reaches it. Or drop it (owner
  question 33). Deleted in step 28.
- `bombs.baseY`: no successor; bombs land on real terrain. `bombs.maxDistance`: becomes a
  read-only reach readout from the drag model (owner question 34).
- PDC flow-length statistics and metrics: from the per-event PDC record.
- BlueMap hazard markers: bomb reach ring, PDC energy-line reach, ash isopachs, from
  `Forecast` and the ledgers. Lean, after realism work (owner question 35).
- Vent geometry after a slide or collapse: see "Flank collapse" and "Calderas".

## Dependencies

- Column needs atmosphere and wind and the `VentOutput` exports. Lightning needs the column.
- Tephra needs the column, wind, silica-aware `place`, the deposit ledger, `DEPOSIT` writer and
  the off-thread runner.
- Bombs need the exports and the deposit ledger; the event tier needs `BUILT`; display needs
  virtual displays and protocol v5.
- Edifice from aged eruptions needs the record, bombs and tephra.
- PDC needs the column (collapse and co-PDC), the deposit ledger, `BUILT`, the off-thread
  runner and tephra for lofted fines.
- Dome needs `LavaField` crystal state; its collapse and explosions need the PDC engine and
  the bomb launcher.
- Blast wave needs the plug-failure model.
- Ground deformation writes need the terrain writer.
- Caldera needs the ring-fault cascade and the terrain writer.
- Flank collapse needs the `Okada92` wiring, the terrain writer, the PDC engine and the
  off-thread runner.
- Succession needs the ledger's age and substrate, and live weather.
- Lahars need tephra, live weather and the off-thread runner. Subglacial needs ice cover and
  lahars.

## Proposed build order

Commit-sized steps. Each passes the tick guard, has the tests from "Test plan", names its
Fabric work, and deletes the legacy piece it replaces.

1. `StateHash.unit`; `VentOutput` exports; `HostWorld.place` with silica class;
   `HydrothermalExplosion.rimM`; dike and sill expression passes the axis.
   Fabric: `place` with silica class.
2. Palette kinds `PUMICE`, `RED_SCORIA`, `DEBRIS` with vanilla stand-ins and mod blocks; the
   lapilli rule. Fabric: mod blocks.
3. Deposit ledger (generalized `lava.ground`, with age, substrate, below-water flag) and the
   `DEPOSIT` writer class and share; products engine share; the one format bump for ledger,
   voids, crystals and underfill. Off-thread runner. Fabric: none beyond core.
4. `BlockKind.BUILT` and the placed-block record (chunk PDC on Paper, attachment on Fabric).
5. `VirtualDisplay` with vendored FancySitula and polymer-virtual-entity; live measurement of
   viewers and bandwidth.
6. Atmosphere and wind settings; inspect `WIND` layer.
7. Live weather in `HostWorld`. Paper `hasStorm`/`isThundering`; Fabric
   `isRaining`/`isThundering`. `generatorHeight` where cheap.
8. `physics/Column`: plume model, collapse, H_b, umbrella, stratospheric booking; `Forecast`
   uses it. Protocol v5 for the plume. Vanilla and mod plume display. Delete
   `createAshPlume/createAshCloud`.
9. Lightning: vent discharges, plume flashes, real host ground strikes. Fabric:
   `LightningBolt`.
10. Bomb launcher mass tier, direct integration, deposits (scoria cones, spatter, splash);
    per-segment line sources. Delete the `bombs.*` rolls and the bomb count in
    `EruptionDriver.Feed`.
11. Bomb display tier, launch records in protocol, vanilla block-display bombs, mod models.
    Delete `VolcanoBomb(s)`.
12. Bomb event tier with owed hits: impact damage, ignition, player hits. Steam-blast ejecta
    through the launcher.
13. Tephra phases, off-thread sum, adaptive `ash.ground` raster, phase merging, airborne
    concentration; aggregation by water.
14. Tephra block writes, repose slumping, catch-up on load, roof load and `COLLAPSE`, crops,
    fluoride. Inspect `ASH` and `AIRBORNE_ASH`. Delete `fallAsh`.
15. Edifice from aged eruptions: richer `AgedEruption`, built through the ledger.
16. Ash-fog biomes in the built-in datapack and biome packets (Paper NMS, Fabric server
    packet); concentration effects.
17. Fissure fountains: accumulation-rate split, ramparts, curtain-of-fire display, Pele's hair.
18. PDC dense layer off-thread, sources from column collapse and wet surges, deposits and
    welding, heat, per-event record.
19. PDC dilute layer, overtopping, lofting to co-PDC plumes, shore split, deposits in water.
20. PDC effects: trees (`TOPPLE`, `CHAR`), buildings, entities; display. Delete
    `VolcanoPyroclasticFlow` and the PDC flag.
21. Phreatomagmatic landforms: crater scaling, tuff rings and cones, diatreme breccia; replace
    the flagged wet shape.
22. Surtseyan and submarine: cock's-tail jets, underwater plume; pumice rafts and sinking.
    Delete `VolcanoVentSurtseyan`.
23. Dome: remove the `Conduit` split, carry crystals into `LavaField`, lift the cap.
24. Dome plug, carapace gas, Vulcanian explosions, dome collapse to PDC; blast wave and crater
    and conduit erosion. Delete `erupt dome explode`, `explosion.*` and the legacy explosion
    scheduler (`VolcanoExplosion`, `VolcanoExplosionSettings`).
25. Dike and sill column axes. Tube drainage, voids, skylights, inflation.
26. Lava underfill into `CavityFlow`; laze, rootless and littoral cones.
27. Terrain writer for deformation: `Deformation.dike` to `Okada92`; whole-block uplift,
    sideways shift, `Okada85` scarps; entities move with the column; strain damage on builds.
28. Caldera: 4τR onset, ring from the cascade, stick-slip piston, stoping, trapdoor, terrain
    writes. Delete `VolcanoVentCaldera` and the Paper handler. Delete `VolcanoVentBuilder`
    (or keep until the guided successor, owner question 33).
29. Flank stability solver; inspect FS.
30. Debris avalanche off-thread and lateral blast; scar fumaroles and vent relocation. Delete
    `VolcanoLandslide`, `erupt slide|collapse`.
31. Upper gas layer, vog, acid rain washout, sulfate veil and haze.
32. Succession: stages from age, regression, catch-up, tree line, settings. Fabric host
    writes. Delete `VolcanoSuccession` and the `recovery.*` rolls.
33. Lahars off-thread; subglacial melting, ice cauldron, jökulhlaups.
34. Gamification layer: sentient bombs and the PDC player tilt.
35. Eruption sounds; BlueMap hazard markers.

Steps 1–7 can run in any order. Steps 10–12 and 13–16 are independent once 8 is in.
Succession (32) can move earlier, right after 14, if wanted.

## Test plan

Per step, where it applies:

- Determinism: the same seed gives the same deposit, bit for bit.
- Mass conservation: erupted = deposited + airborne + lofted + lost into water.
- Tick guard, worst case: a VEI-5 Plinian with column collapse, tephra and bombs at once,
  over several vents and worlds. The backlog stays bounded.
- Catch-up equivalence: unloaded then loaded gives the same blocks as always loaded.
- Legacy guards: no `Math.random` or `createExplosion` left in product code.
- Gamification k = 0 is bit-identical to the untilted run.
- Protocol v5 round trip in `remote` and Fabric.
- Every new key in the settings.md table.
- Folia: writes, entity moves and packets from the right thread.
- Fabric gametests in mod and vanilla-compat modes.

Field benchmarks:

- Tephra2 reference case and Pyle 1989 thinning.
- Eject! cross-check for bomb ranges.
- PDC runout and H/L for Unzen 1991 or Merapi 2010.
- Kīlauea 2018 caldera step volumes.
- Keszthelyi 1995 tube cooling.
- Kelud 2014 lightning rates (Hargie et al. 2019).

## Gamification layer

Off by default, under `punishing.enabled` (WORLD):

- Sentient bombs: rejection sampling over natural launches, w = 1 + k·Tp, `playerOdds` 0.1,
  at most 1.1× hits; k = 0 must be bit-identical to the untilted launcher. Players only, no
  build tilts.
- PDC player tilt: only among directions physics allows; volume, speed, temperature, runout,
  plume and wind never tilted.
- Amethyst geodes, and the v0 rock picks (amethyst and quartz in silicic lava, crying
  obsidian, netherrack and nether quartz in basaltic bombs).
- `reward.ores` (fertile magma more likely).
- The v0 caldera pumice clouds and delayed bomb explosions (`createExplosion`) are not kept.

Not gamification: charcoal from burnt trees (vanilla `coal_block`, decision 10), hydrothermal
ore (realism, after this stage).

Stale text to fix: `punishing-hazards.md` "Tilt" still has `kB` and `hitMemoryDays`;
`v0-parity.md:140` still calls sentient bombs a drop candidate; rods as counterplay
(`punishing-hazards.md:347`) hold only with real host strikes (step 9), not packet bolts.

## Owner decisions of 2026-12-12

These win over the recommendations below and the text above.

General rules:
- v0 shortcuts and settings existed because no simulation model was possible. Replace them with
  physics; do not ask again for each one.
- Every eruption style (jet, Strombolian, Vulcanian, Plinian, Surtseyan, dome) is fully
  controllable in manual and guided modes. A style that must keep going is held by physics:
  the solver holds the values that keep it cycling (for example the plug re-forming for
  repeated Vulcanian blasts), like ManualHold holds influx equal to outflow.
- Display scales, display speeds and presentation aids are settings, each on its own toggle.

Decisions by question number:
1. Wind: per-world profile with climate defaults, varied by vanilla weather (flagged). Wind,
   rain and pressure come through one atmosphere-input interface with a custom-input API, so a
   weather or climate mod (tornado mods and the like) can drive them.
2. Column height: physics and fallout at true height. First research showing the column and
   ash cloud true-scale with post effects (vanilla resource-pack shaders; Iris or Veil in the
   mod). Only if that fails, a display-compression setting for vanilla impostors.
3. Partial collapse: interpolate across the Carazzo 2008 band (flagged);
   `collapseRichardson` only as a test reference.
4. Fast products: display time dilation as a setting (bombs about 1-3 s by default; PDC,
   avalanche and column honest by default, also adjustable). Display is queued animation
   records per player with foveated priority: near, in view or affecting the player first and
   in full detail; far and out of view at lower detail or dropped under the bandwidth budget.
5. Ash display: `scale.ashDisplayThickness` per world; thinner ash shown by the packet-painted
   ash-fog biome on vanilla and drawn by the mod.
6. Hit area: a setting. On (default): a built block is 1 m², players at their real body size.
   Off: world scale (a block face is 100 m²).
7. PDC: two-layer shallow water, off-thread on a terrain snapshot, applied in budgeted pieces.
   The parcel model only as a fallback setting.
8. Tree size for toppling: a mode setting. Real species sizes (default), apparent (blocks x
   1 m) or world (blocks x 10 m).
9. Tubes and voids: true scale; a presentation setting (default on) shows a void of at least
   X m as a one-block passage; X is a setting.
10. One deposit ledger for lava, tephra, PDC, avalanche and ballistic deposits (layers with
    thickness and temperature, age, substrate). The mod draws the layer sequence
    (stratigraphy) inside blocks and on cut faces.
11. Shares: DEPOSIT writer class 12.5 % taken half from LAVA and half from MAGMA; products
    engine split column 0.1, bombs 0.25, tephra 0.25, off-thread apply 0.4. Re-tune after the
    tick-guard measurements.
12. Off-thread: tephra sums, PDC, avalanche and lahars on a worker pool over snapshots; small
    flows sliced on the tick. Optimize as far as possible (algorithms, adaptive grids,
    incremental recompute, data layout, SIMD-friendly loops, a benchmark per product).
13. Domes emerge: remove the lava/dome split and the dome-collapse shortcut, lift the 0.55
    crystal cap to `MAX_PACKING`, Iverson 2006 plug; spine height limited only by failure.
14. One plug-failure explosion model; drop `explosion.size` and `damageSize`; blast wave by
    scaled distance; no dice.
15. Caldera by 4τR with stick-slip during the eruption; no `!erupting` gate, no fixed
    `rock.roofStrength`.
16. No manual forcing of collapses.
17. Collapse-sector tilt toward player builds: a gamification option, off by default.
18. Palette: spatter folded into SCORIA; RED_SCORIA on blackstone; new DEBRIS (vanilla gravel,
    hummocks keep their source kind); lapilli by type (pumice, scoria, lithic gravel). No
    underwater stand-in: `BlockFormEvent` (Paper) and `ConcretePowderBlockMixin` (Fabric)
    already keep our powder from hardening in water.
19. Jet, Strombolian and steam-blast bombs first; magmatic Vulcanian bombs with the dome plug.
20. No interim Paper bomb path.
21. Rootless and littoral cones, by physics.
22. Laze: HCL gas only where lava meets seawater (ocean biomes).
23. Tube downcutting: Kauahikaua 1998, about 10 cm/day, flagged; replaceable by a thermal
    erosion calculation.
24. Lightning: vent and in-plume flashes as packet bolts; ground strikes as real host strikes
    under the plume; rate fitted to Hargie 2019 and Behnke & McNutt 2014, Price & Rind as
    fallback, flagged; thunder and flashes come first.
25. Upper gas layer with vog, acid rain and the sulfate veil (step 31); the column leaves an
    injection hook. Vanilla shows haze with resource-pack post-processing.
26. Fissures: one line-source plume per cluster at first, per-segment plumes as segments
    separate; one launcher per segment; curtain of fire from the launchers.
    Also: in dynamics, very high chamber pressure opens a flank fissure instead of a crater
    eruption (S8 stress decides where). Guided and manual can hold the eruption at the crater
    (or ask for a flank fissure).
27. Rain: live vanilla weather through `HostWorld`, intensity from biome rainfall statistics
    (flagged), through the same atmosphere-input interface as wind.
28. Tsunami out of this stage (mass entering the sea is recorded); dammed lakes with lahars.
29. Fluorine varies strongly by volcano (Witham et al. 2005; Jones & Gislason 2008). Add F to
    the magma composition like Cl; ash surface F from magma F, gas:ash ratio, grain surface
    area and plume residence; per-cell ledger value; tunable like other magma inputs. No
    livestock effect yet.
30. Ash health: visibility always; mild irritation above the WHO PM10 level, no damage;
    damage only from PDC heat and asphyxia, clast energy and burial. Add respiratory
    protection as realism: a dust mask (particles) and a gas mask with filters (SO2, H2S,
    HCl), both wearing out with exposure. Vanilla: a vanilla base item with item components
    (equippable, name, optional pack model) and a datapack recipe; Fabric: mod items.
31. Sulfate veil computed and shown. Separate toggles: world climate cooling (off by
    default), datapack sky settings, post-process haze. Custom biomes are tinted from their
    own colours; an option turns painting off for them, or a biome allow/deny list.
32. CO2 pooling: a later stage with a terrain- and room-aware dense-gas model.
33. Builder is replaced by a campaign system: a goal (cone height, shield radius, island,
    caldera, volume, VEI, duration, lava reaching a point) plus a planned sequence of
    eruptions and repose run by physics, previewed with the coarse model, with progress,
    retarget and cancel, in manual and guided, with sprint. A one-phase campaign with a stop
    condition is the old limiter. Framework early in the stage; delete `VolcanoVentBuilder`
    when it lands.
34. Delete `bombs.baseY` and `bombs.maxDistance`; show the current maximum bomb reach
    read-only.
35. BlueMap markers (bomb reach, PDC energy line, ash isopachs), late, only with BlueMap;
    core makes the data, the host draws it; the web visualiser uses the same data.
36. Pumice rafts float by density, drift with wind and flowing water, waterlog and sink by
    size, strand on shores as PUMICE blocks. Shown as virtual displays; near players, real
    standable entities (like the Happy Ghast platform) so players can walk on them and the
    server sees ground. Check which 26.x entity gives a solid top without the mod.
37. Subglacial: ice and snow blocks over the vent give ice thickness; heat melts ice; meltwater
    wets the eruption; jokulhlaups with lahars; ice cauldron by sinking the ice blocks.
38. Succession: per-world speed multiplier, default 10 (1 is real); biome change off by
    default; catch-up from age on chunk load.
39. Read the full texts of every **verify** value before each product's commit; values
    without one stay flagged.

Added by the owner:
- A world-global terrain gradient system in the shared groundwork: elevation (block
  resolution where loaded, `SurfaceModel` elsewhere), slope and aspect, flow direction (D8 and
  D-infinity), flow accumulation, depressions and watersheds. Updated incrementally from the
  deposit ledger and block changes, propagated downstream within the budget, snapshot-able for
  off-thread solvers. Lava, PDC, lahars, avalanches, runoff, tephra slumping, raft drift and
  the later dense-gas model all read it.

## Owner questions

Each has a recommended answer.

1. **Wind source.** *Recommend:* per-world profile with climate-derived defaults (Bonadonna &
   Phillips). Variation from vanilla weather (stronger wind in storms, flagged), or an
   exogenous variation that is off by default. No invented hashed weather.
2. **Column display height.** A 20 km column is about 2000 blocks. *Recommend:* true scale
   for physics and fallout; a display compression setting for vanilla impostors, like the
   bomb player scale; the mod draws true scale.
3. **Partial-collapse closure.** *Recommend:* interpolation across the Carazzo 2008 band,
   flagged; keep `collapseRichardson` only as a test reference.
4. **Display time for fast products.** Bomb flights last 50–400 ms on screen, PDC fronts cross
   a valley in about a second, a column rises in 2–3.5 s. Options: (a) a display-only time
   dilation for ballistic visuals, physics staying on the one clock, like the display size
   scale; (b) honest sub-second flights. *Recommend:* (a) for bombs, a setting defaulting to
   flights of about 1–3 s, with the landing block written when the displayed bomb lands;
   PDCs, avalanches and the column at the world clock (honest), since they are large enough
   to read. Correct the `community-frameworks.md` sag numbers.
5. **Ash display thickness.** *Recommend:* a `scale.ashDisplayThickness` setting like lava's,
   with thin ash shown through the ash-fog biome grey grass on vanilla.
6. **Hit area of a built block.** *Recommend:* 1 m² at the 1 m apparent scale.
7. **PDC model.** *Recommend:* two-layer shallow water, off-thread on a terrain snapshot,
   applied in budgeted pieces; the parcel model only as a fallback setting.
8. **Tree size for toppling.** *Recommend:* real tree sizes (d 0.3–1 m, H 20–40 m).
9. **Tube and void display scale.** *Recommend:* true scale plus a presentation setting that
   draws a void of at least X m as one block, default on.
10. **Shared deposit ledger.** *Recommend:* one ledger for lava, tephra, PDC, avalanche and
    ballistic deposits, with age and substrate for succession.
11. **Writer and engine shares.** *Recommend:* one `DEPOSIT`/`TERRAIN` class at 0.125 taken
    equally from LAVA and MAGMA; products engine shares about 0.1 column, 0.25 bombs,
    0.25 tephra, 0.4 apply queue for off-thread results. All *estimates*; revisit after the
    tick-guard numbers.
12. **Off-thread snapshots.** *Recommend:* yes for the tephra sum, PDCs, the avalanche and
    lahars; results applied in budgeted pieces. Slicing on the tick only for small flows.
13. **Dome emergence.** *Recommend:* remove the `Conduit` lava/dome split and lift the 0.55
    crystal cap; spine height limited only by physical failure.
14. **One explosion model.** *Recommend:* one plug-failure model for dome Vulcanian blasts and
    summit explosions; drop `explosion.size` and `damageSize`; the blast wave replaces their
    effect near the vent.
15. **Caldera gate.** *Recommend:* remove `!erupting` and the fixed `rock.roofStrength`;
    collapse by 4τR with stick-slip during the eruption.
16. **Manual collapse.** *Recommend:* no direct forcing; manual mode sets physical inputs and
    physics decides.
17. **Collapse-sector tilt** (punishing Q6). *Recommend:* no; collapse direction stays
    physical.
18. **Palette changes to the 2026-12-11 decisions.** *Recommend:* keep spatter folded into
    `SCORIA` (no `SPATTER` kind); keep `RED_SCORIA` on `blackstone`; add `DEBRIS` with a
    `gravel` stand-in, source kinds kept in hummocks; change `block-palette.md:125` so pumice
    and scoria lapilli are `PUMICE` and `SCORIA` and only lithic lapilli are `GRAVEL`; pick a
    non-powder stand-in for ash and pumice under water (for example `tuff` or `gravel`, to
    test), since concrete powder turns to concrete.
19. **Magmatic Vulcanian bombs before domes?** *Recommend:* ship jet, Strombolian and
    steam-blast launches first; magmatic Vulcanian comes with the dome plug.
20. **Interim Paper path (Q11).** *Recommend:* skip; go straight to the core launcher.
21. **Rootless and littoral cones.** *Recommend:* keep, physics-gated.
22. **Laze.** *Recommend:* accept `HCL` with an ocean-biome seawater rule.
23. **Downcutting.** *Recommend:* Kauahikaua 10 cm/day as a flagged calibration.
24. **Lightning.** *Recommend:* vent discharges and in-plume flashes as packet bolts; ground
    strikes as real host strikes under the plume, so fires and rods work; rate fitted to
    Hargie 2019 and Behnke & McNutt 2014, Price & Rind only as a fallback, all flagged.
25. **Upper gas layer.** *Recommend:* build it with vog (step 31), not with the column.
26. **Fissure plumes and launchers.** *Recommend:* one line-source plume per fissure cluster,
    and one line-source launcher per segment.
27. **Rain intensity.** *Recommend:* live weather in `HostWorld` (step 7); intensity from biome
    rainfall statistics during vanilla rain, flagged.
28. **Tsunami and dammed lakes.** *Recommend:* out of scope for this stage; dammed lakes with
    the lahar work.
29. **Fluorine.** *Recommend:* keep soluble fluoride on ash as a ledger value (Cronin et al.
    2003); no livestock effect until there is one to apply it to.
30. **Ash and health.** *Recommend:* visibility from airborne concentration always; a mild
    irritation effect above a sourced PM10 level, no damage. Or state the omission as a choice.
31. **Climate coupling of the sulfate veil.** *Recommend:* track the veil and drive `haze` and
    the sky; cooling of world climate (and so tree line and succession) off by default, as an
    option.
32. **CO₂ pooling.** *Recommend:* out of scope here; its own stage with a room-aware gas pool.
33. **Builder successor.** *Recommend:* a guided-mode height target in S6; keep the legacy verb
    until then.
34. **`bombs.baseY` and `bombs.maxDistance`.** *Recommend:* drop `baseY`; `maxDistance` becomes
    a read-only reach readout.
35. **BlueMap hazard markers.** *Recommend:* yes, lean and late (step 35): reach ring, energy
    line, isopachs.
36. **Pumice raft display.** *Recommend:* virtual block displays only, never blocks.
37. **Subglacial eruptions.** *Recommend:* ice cover from host blocks; build with lahars.
38. **Succession speed.** *Recommend:* a per-world multiplier, default 10 (*calibration*; real
    succession takes decades to centuries); biome change off by default.
39. **Fetch full texts first.** *Recommend:* yes for the defaults marked **verify** before each
    product's commit: Kelfoun 2009/2011, Clarke & Voight 2000, Valentine 1998, Williams
    2017/2019, Quane & Russell 2005, Roche & Druitt 2001, Edmonds & Gerlach 2006, Costa 2013,
    Price & Rind 1992, Hargie et al. 2019, Behnke & McNutt 2014, Spence 2007, Glicken 1996,
    Craig 2016, Costa 2010, Valentine 2014, Graettinger 2014, Björnsson 2002, Morrissey &
    Chouet 1997, Wohletz 1986, del Moral rates.
