> This note may be out of date. The source comes first: read the code before acting on anything here.

# Eruption products: pre-research

Pre-research for the products stage, written at `a81a3c0` on branch `v1` (2026-12-12).
Another workflow was editing code at the time, so line numbers may have moved.

Rules that shape every item below:

- Realism first. Physics decides start and stop. No dice; every number has a source or is
  flagged as a calibration.
- Simulate, then classify. `EruptionClassifier` only names what happened.
- Scales: 10 m per block horizontally (and vertically above the datum), 40 m per block
  underground, 3.6 s per tick. Bombs are drawn at player scale (1 m per block) by default.
- Vanilla clients never need the mod. Paper never places custom blocks.
- Display entities are virtual packet entities: vendored FancySitula on Paper,
  polymer-virtual-entity on Fabric. Ash fog is biome painting by packet, from the built-in
  datapack.
- Never block the tick: 2 ms per tick for all worlds, resumable work or off-thread on
  snapshots. Must pass the tick-guard test (`ScratchTickProbe`, being written now).
- Determinism: no `Random`, no `Math.random`. Ties use a seeded coordinate hash.
- Core stays free of web code. Non-physical v0 features go to the off-by-default
  gamification layer.
- Building damage is always on (owner): player blocks use a 1 m apparent scale for
  thresholds.

Sources marked **verify** were seen only as abstracts or from memory. Check them before they
become defaults.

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
| Steam-blast ejecta | `Geothermal.crater` writes crater and argillic apron directly | log only | chat only |
| Lahars | nothing | nothing | nothing |
| Gas, vog | single 10 m surface layer; no plume injection, no wind | hazard effects | hazard effects |
| Lightning, sound | geothermal sounds only | legacy `TyphonSounds` random picks | vanilla sounds |

Visual protocol is at version 4. `AshPuff[]`, `PdcFront[]` and `Bomb[]` are filled only by
Paper's legacy engines through `VentExtras`, all with temperature NaN.

### Hooks left by subsurface and S8

- Events: `RoofCollapse`, `HydrothermalExplosion` (no `rimM`, though
  `Groundwater.Explosion` has it), `Quake`, `FlankBreakout`, `EruptionStarted/Ended`.
- `stress.cells`: failed cells with plane, rake, slip, opening. Intended for ring faults and
  slide surfaces.
- `deform.columns`: (east, north, up) per 16-block column, never written to blocks.
  Known defect: `Deformation.dike` horizontal part is about 4× too large; `Okada92` should
  replace it before anything uses it as a push direction.
- Alteration weakness: `Groundwater.alteration(x, z[, elev])`.
- `lava.ground`: the accumulate-then-raise ledger deposits should reuse.
- `HeatField.addSurfaceHeat` / `addJ`, meant for ash, bombs and PDCs.
- `SurfaceModel` listeners: deposits that go through them give heat, gas, water and stress
  feedback for free.
- `Plumbing.AgedEruption(atS, volumeM3, style)`: has no position, so no edifice can be built
  from it yet.

### Platform gaps that block several products

- `HostWorld.place` does not carry the silica class, so core cannot place `ASH` by kind
  (`block-palette.md:618`).
- No `BlockWriter` class for deposits or terrain. Today: LAVA 0.5, MAGMA 0.25, FEATURE
  0.125, ALTER 0.125 of `world.blockWrites` (800).
- No `EngineSet` share for products.
- No `BlockKind.BUILT` or placed-block record (needed for building damage).
- No `PUMICE`, `RED_SCORIA`, spatter or debris kind.
- No public `StateHash.unit` (only private `SiteSurvey.unit`).
- No `VirtualDisplay`, FancySitula or polymer-virtual-entity in the build.
- No wind or atmosphere model in core.

## Shared groundwork

These are needed by more than one product. Each is a small commit.

- **Atmosphere and wind.** Per-world `atmosphere.*`: standard lapse 6.5 K/km to a tropopause,
  then isothermal; wind rising linearly to a tropopause jet, then falling (Carey & Sparks
  1986; Bonadonna & Phillips 2003). Feeds column, tephra, bombs, gas.
- **Deposit ledger.** Generalize `lava.ground` (or add `deposit.ground`) so lava, tephra, PDC
  and avalanche deposits add into one residual per column.
- **`DEPOSIT` (or `TERRAIN`) writer class** with its own guaranteed share. Refused writes
  are recomputed from the ledger, as lava does.
- **`HostWorld.place` with silica class**, so `ASH` and `PUMICE` can be placed by kind.
- **New palette kinds:** `PUMICE` (`white_concrete_powder`, decided), `RED_SCORIA`,
  `SPATTER`/agglutinate, `DEBRIS`/lithic.
- **`VentOutput` exports:** jet speed and burst speed separately, grain-size median and σφ,
  carried size, exit gas fraction and temperature, fragmentation depth and porosity, residual
  water.
- **`StateHash.unit`** public deterministic hash.
- **Virtual displays.** `VirtualDisplay` interface; FancySitula vendored in its own module
  (MIT notice, our logger, ids from `Bukkit.getUnsafe().nextEntityId`, teleport-only moves
  first, skip `typhon:visual` clients); polymer-virtual-entity with `ManualAttachment` on
  Fabric. Measure viewers and bandwidth (community-frameworks Q7, Q11).
- **Visual protocol v5.** Plume centreline and umbrella, bomb launch records, richer PDC
  fronts, an `ASH_FIELD` message. Fix the javadoc that still says version 3.
- **Eruption record.** Position and vent on `AgedEruption`; book column, blast and avalanche
  so VEI is per event.
- **Products engine share** in `WorldRuntime` (`EngineSet.add`).

## Eruption column and plume

**Model.** 1-D steady integral plume (Morton, Taylor & Turner 1956; Woods 1988; Sparks et al.
1997), with wind entrainment U_e = α|u − V cosφ| + β|V sinφ| (Bursik 2001; α ≈ 0.1,
β ≈ 0.5). Why: collapse, neutral-buoyancy height H_b and top height H_t all come out of the
equations, so the Richardson shortcut goes.

- Partial collapse needs a closure across the Carazzo et al. 2008 regime band (flagged).
- Wet columns: put `wetKgPerS` and water enthalpy into the source; collapse past a
  water/magma ratio of about 0.3 then emerges (Koyaguchi & Woods 1996). Replaces the fixed
  wet split.
- Umbrella: R(t) ∝ (λNq)^{1/3} t^{2/3} (Costa et al. 2013; constants **verify**), drifting
  downwind to a stagnation point.
- Thermals for bursts: z ∝ (B/N²)^{1/4} (Morton 1956; Woods & Kienle 1994; constant
  **verify**).
- Co-PDC plumes: buoyant plume from PDC lofting, H ≈ 8.2 Q^{1/4}.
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

**Cost.** RK4 over 200–500 steps, about 20–60 µs per vent; cached on quantised inputs.
Protocol about 300 B per vent per update.

**Volcanic lightning** (same commit series). Plume lightning needs the top above the −20 °C
level (McNutt & Williams 2010). No validated rate law exists; Price & Rind 1992
(F = 3.44e-5·H^4.9 per minute, height above −20 °C) is a flagged calibration. Flashes
accumulate as "owed" and fire at 1, placed by the hash. Vanilla: packet `lightning_bolt`
plus thunder.

## Tephra fall and ash deposit

**Model.** Tephra2-style analytic advection-diffusion (Suzuki 1983; Bonadonna et al. 2005).
Why: closed form, deterministic, cheap, evaluable per cell lazily, matches the owner's "light
analytic model, not 3D grid". Ash3d and FALL3D are too costly.

- Release over height by a Suzuki or Beta profile, mostly near H_b.
- Grain size: 15 φ bins from −6 to +8. Bi-Gaussian TGSD with viscosity-dependent fine mode
  (Costa, Pioli & Bonadonna 2016).
- Settling: Bonadonna et al. 1998 regimes, Ganser 1993 shape drag (Bagheri & Bonadonna
  2016 is better). Particle density by size (Bonadonna & Phillips 2003); clast density from
  (1 − porosity)·ρ_melt instead of the flat 1500.
- Aggregation of fines below 63 µm (Cornell et al. 1983 fractions, flagged).
- Checks: Pyle 1989 exponential thinning; a Tephra2 reference case.

**Inputs.** `ashKgPerS`, column output, wind, silica, vent position.

**Writes.**
- Release phases per vent (closed on a 10 % height change, a wind change, or about 10 min).
- `ash.ground` raster (16×16 or 4×4 blocks): thickness, mass per size class, silica, wet
  fraction.
- Blocks through the deposit ledger: below 2 mm `ASH` by silica; 2–64 mm `PUMICE` (felsic)
  or `SCORIA` (mafic). Loose ash beyond repose moves downhill. Catch-up on chunk load.
- Roof load ρgh against 2.0 / 3.0 / 4.5 / 7.0 kPa (Spence et al. 2005), shedding by pitch
  (Osman 2023). Needs `BUILT` and a `COLLAPSE` alteration.
- Crop and pasture burial by thickness (Craig et al. 2016, 2021; **verify**).

**Display.**
- Vanilla: ash-fog biomes by packet (3–4 levels, grey fog and grass, ash particles) from the
  built-in datapack; forced ash particles near players. Biome sending needs NMS in the
  vendored module. Check the 26.3 environment-attribute format.
- Mod: ash curtain, thin-deposit tint, layered `typhon:ash`.
- Inspect: new `ASH` and `WIND` layers.

**Cost.** About 225 Gaussians per phase. A VEI-4 phase over 50 km at 160 m is about 1e8
multiply-adds (about 100 ms), spread over about 200 ticks as a resumable cursor. Memory about
1.6 MB for a 50 km domain. Ash fall does not hurt people (Horwell & Baxter 2006); lapilli go
through the bomb impact rule.

## Ballistic bombs

**Model.**
- Launch: gas-drag acceleration in the jet, so big clasts leave slower (Wilson 1972); slug
  burst speed already in `Conduit`; shock-tube speed for Vulcanian and steam blasts (Woods
  1995; Alatorre-Ibargüengoitia et al. 2011).
- Flight: quadratic drag with altitude density and wind (Mastin 2001 "Eject!"; Bertin 2017
  for shapes). With constant air density the path depends only on θ, v₀²/(gL), h/L, so one
  baked universal table serves all sizes and vents.
- Reduced-drag zone near the vent from the expanded-gas hemisphere (flagged; replaces Eject!'s
  user-set distance).
- Cooling per size class: conduction-limited crust δ ≈ 2√(κt) for large bombs (Bi ≫ 1).
  Conduit's lumped `molten` split overstates cooling and stays only as a forecast.
- State at impact: Deborah number decides ductile or brittle (Dingwell & Webb 1989). Shapes
  (ribbon, spindle, cow-dung, bread-crust, block) by viscosity, spin, residual water (Wright
  et al. 2007; Sumner et al. 2005). Thresholds flagged.
- Landing: hot fast accumulation welds to spatter/agglutinate, cold gives loose `SCORIA` at
  about 30–33° (Head & Wilson 1989; Wood 1980). Ductile splash goes to `LavaField.add`.
- Impact: E = ½mv² against glass 8–20 J, sheet roof 0.4–1 kJ, reinforced concrete 4–12 kJ
  (Spence 2007; Williams 2017, **verify**); ×3 cushioning at 5 cm ash (Williams 2019).
  Ignition from size and interior temperature (Hadden et al. 2011). Craters by Holsapple
  1993 scaling are sub-block on natural ground.

**Implementation.** Three tiers so cost does not grow with the bomb count:

1. Mass tier: bomb mass per step over a quadrature of size, speed population and angle, read
   from the table, booked into a per-vent ring × sector landing record and the deposit
   ledger. Cones emerge from the landing distribution.
2. Event tier: for each built block and player in reach, expected hits λ = n·A·dt, then a
   hashed Poisson draw; only those are sampled as full bombs. The punishing tilt lives here.
3. Display tier: a few representative bombs per vent per tick from the same draws, capped
   per viewer. Every event-tier bomb is shown.

**Display.**
- Protocol v5 sends a launch record once (about 48 B); the mod integrates the same core
  function per frame.
- Vanilla: 1–4 virtual `block_display` per bomb, scale per shape, brightness 15 above about
  600 °C, block changing as it cools, squash on landing. Displayed size d × display scale.
- Time scale: at 3.6 s per tick, g is about 12.7 blocks/tick². Flights last 1–8 ticks, so
  vanilla needs per-tick keyframes. The sag numbers in `community-frameworks.md` assume real
  time and must be corrected.

**Cost.** Table about 30 ms once (resumable or baked). Mass tier about 0.1 ms per vent per
step. Display about 2 µs per bomb. Suggested share 0.25.

**Steam-blast ejecta** reuse the launcher with cold lithic blocks and the shock-tube speed
from `HydrothermalExplosion`'s overpressure. This replaces part of `Geothermal.crater`'s
direct apron write.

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
- Shore: dense part deposits and makes steam (littoral explosions via the
  `HydrothermalExplosion` path); dilute part runs on over water (Krakatau 1883).
- Checks: energy line H/L (Hayashi & Self 1992; Ogburn & Calder 2017); area ∝ V^{2/3}
  (Widiwijayanti 2009).

**Writes.**
- Per-cell ledger after passage: deposit thickness and temperature, peak P_dyn, peak T, flow
  vector, arrival time.
- Deposit by the ledger: `TUFF` where it welds (about 600–750 °C, Quane & Russell 2005,
  **verify**), else `ASH` by silica or `PUMICE`.
- Deposit heat into `HeatField`, so rootless fumaroles emerge from `Geothermal`.
- Trees: topple when P_dyn > π d² MOR / (16 C_d H²) (Clarke & Voight 2000), along the flow
  vector; char by temperature (below about 250 °C kill, from about 300 °C `CHARRED_WOOD`;
  Scott & Glasspool 2005). New alterations `TOPPLE(dir)` and `CHAR(degree)`.
- Buildings: P_dyn on a 1 m² face against class thresholds 1–20 kPa (Spence 2004; Zuccaro
  2008, **verify**). Wrecked blocks join the load and end in the deposit.
- Entities: burn by heat transfer, push by ½ρu², suffocation by concentration; vanilla
  damage with armour.
- New events `PdcStarted`, `DomeCollapse`. `Forecast` gains an energy-line reach.

**Display.** Vanilla: a few large virtual puffs along the dilute front, smoke particles, ash
fog after passage. Mod: dense ribbon, dilute puffs, phoenix plumes, glowing deposit.

**Cost.** About 3 ms per tick for a 10³-cell valley flow at 15 substeps, so it must use debt
and `maxLagS` (slow motion) like `LavaField`, sleep thin cells and sweep only the front.
Fallback: Lagrangian parcels on flow paths (Perla et al. 1980) plus a box model per lobe.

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
  feed the PDC engine.
- Checks: Blake 1990 plastic profile, Huppert 1982 spreading, Fink & Griffiths 1998 regime
  order (thresholds **verify**), Watts et al. 2002 rates.
- Optional later: Barmin, Melnik & Sparks 2002 cycles.

**Writes.** Through `LavaField` (LAVA class). Needs `LavaField.remove(x, z, m³)` for
explosions and collapses. Layer version bump.

**Display.** Lava cells cover the dome. Rockfall as virtual block displays and dust.

**Cost.** Plug and gas O(1) per vent. FS sweep about 1 µs per woken cell, resumable.

## Lava tubes, underfill and cooling columns

**Scale finding.** Most real tubes (1–10 m) and inflated sheets (1–5 m) are below one 10 m
block. Display scale is owner question 9.

**Model.**
- Roofing: existing drag check plus a beam check σ = (ρgc + q)L²/(2c²) ≤ T with a sub-grid
  channel width (flagged; Peterson et al. 1994; beam is conservative per Blair et al. 2017).
- Tube cooling 0.5–1 °C/km (Keszthelyi 1995) should already emerge; test it.
- Drainage: when supply stops, keep the roof and book the void instead of freezing solid.
  Write lining, air, roof. A failing roof becomes a skylight with rubble.
- Downcutting: Kerr 2001 form, or the Kauahikaua et al. 1998 10 cm/day as a calibration.
- Inflation: lift needs ΔP > ρgc; tumulus clefts by the plate test (Rossi & Gudmundsson 1996).
- Underfill: beam check on the cave roof with Hoek-Brown rock-mass strength; on failure or an
  opening, hand volume to `CavityFlow` with a new SURFACE feed kind.
- Cooling columns of frozen dikes and sills: axis normal to the walls (DeGraff & Aydin 1987).
  Pass the axis from expression; `BlockWriter.place` writes `AXIS_Y` today (`:157`).
- Ocean entries: laze as a new `HCL` gas from seawater steam (Edmonds & Gerlach 2006,
  numbers **verify**); rootless and littoral cones when P_steam > ρgh + Tc/L, sending clasts
  to the bomb launcher.

**Writes.** LAVA writer class. `lava.ground` gains void bounds (format bump). Cave reads go
through the `WorldService` section allowance, never synchronous.

**Cost.** O(1) per cell update.

## Calderas

**Model.** Force balance on the roof: onset at ΔP_c = 4τR with R = H/D and Mohr-Coulomb τ
on the ring fault (Roche & Druitt 2001). Replaces the fixed `rock.roofStrength` 2e7 Pa.

- Style emerges: R below about 1 with a closed outward-dipping ring gives a piston (owner
  decision of 2026-12-12); a partial ring gives a trapdoor; R above about 1–1.4 (**verify**)
  gives stoping that climbs before the surface drops (Acocella 2007; Lipman 1997).
- Piston subsidence as stick-slip steps δ = (τ_s − τ_d)·2πr_f H·βV/A_p² (Kumagai et al. 2001;
  Segall & Anderson 2021), each a `Quake` and a pressure step back into the reservoir.
- Collapse during the eruption, as at Bárðarbunga 2014 and Kīlauea 2018. The `!erupting`
  gate and the once-only `r.collapsed` must go.
- Downsag and resurgence come from the existing Mogi deformation.
- Ring-fault and caldera-floor vents are ordinary dikes using the opened ring cells.

**Writes.** New `CalderaSlip` event with ring geometry. Subsidence per column through the
terrain writer, whole-block rule; everything on the column moves down with it, including
players. 1e5–3e5 writes for a 2 km caldera, spread by the slip steps.

## Flank collapse, debris avalanche and lateral blast

**Model.**
- Stability: 3D Bishop on columns (Reid et al. 2000; Scoops3D), with Hoek-Brown strength
  reduced by alteration and damage, pore pressure (including thermal pressurisation, Reid
  2004), intrusion push from `Okada92`, quake k_h (Hynes-Griffin & Franklin 1984, flagged).
  Candidate surfaces: connected failed `StressCells` plus seeded trial surfaces. Re-test on a
  quantum change, no timer.
- Avalanche: depth-averaged granular flow with Voellmy (μ 0.05–0.15, ξ 100–1000) or constant
  retarding stress (Kelfoun & Druitt 2005, τ₀ **verify**). Bulking about 20 % (Glicken 1996,
  **verify**). Megablock tracers rest as hummocks keeping source kinds.
- Lateral blast: where unloading gives ΔP > σ_t/φ, energy from isentropic gas expansion
  (Kieffer 1981) plus flashing pore water (IF97 in `WaterSaturation`). Box-model current on
  rays from the scar; dynamic-pressure zones for removal, toppling and searing (Clarke &
  Voight 2000; Valentine 1998; **verify**).
- After: fumaroles on the scar from the damage and permeability path; the vertical column
  only if `Conduit` finds it under the lower load; vent moves to the scar floor.

**Writes.** New `FlankCollapse` and `LateralBlast` events. Scar removal and deposit through
`SurfaceModel` and the terrain writer.

**Cost.** FS about 1 ms total, resumable. Avalanche 1e7–1e8 cell updates for a large event,
about 4× slower than real time on the slice, so off-thread on a terrain snapshot (owner
question) or a coarse 8-block grid.

## Lahars

The lahar report was cut short. What it settled:

- Starts: Hortonian runoff on fresh tephra when rain intensity exceeds infiltration (Pierson
  & Major 2014; Jones et al. 2017), shallow slides of wet tephra (Iverson 2000), snow and ice
  melt by PDCs (Ruiz 1985; Pierson et al. 1990), crater-lake breakout, jökulhlaup at
  flotation.
- Flow: local-inertial shallow water (Bates et al. 2010) with Manning for water and Voellmy
  for debris flows; rheology by sediment concentration (Pierson & Costa 1987).
- LAHARZ (Iverson, Schilling & Vallance 1998) as a cheap closed-form check.
- Blockers: rain intensity (vanilla weather is on or off, biome downfall alone gives rain too
  light to start a lahar), the tephra deposit field, and cost (a Ruiz-sized lahar at 10 m
  cells is about 50–100 ms per tick, so it cannot run on the slice as is).

Lahars are best planned as a follow-up within the stage, after the tephra field and live
weather.

## Gas and vog

- Inject SO₂ at plume height into a new upper gas layer, advected by the wind.
- SO₂ to sulfate conversion for vog; the `sulfate_veil` timeline and `haze` clock are not
  built yet.
- Ash fall does not burn. The burning ash cloud of v0 is dropped; heat belongs to PDCs.

## Sound

Sounds as `WorldEffect`s from physical events: burst mass, jet mass flux, effusion rate,
crust breakage, slide volume. Vanilla sounds stay as the fallback; real recordings or
synthesis in the mod are still to research.

## Dependencies

- Column needs atmosphere and wind and the `VentOutput` exports.
- Tephra needs the column, wind, silica-aware `place`, the deposit ledger and `DEPOSIT`
  writer.
- Bombs need the exports and the deposit ledger; the event tier needs `BUILT`; display needs
  virtual displays and protocol v5.
- PDC needs the column (collapse and co-PDC), the deposit ledger, `BUILT` for buildings, and
  tephra for lofted fines.
- Dome needs `LavaField` crystal state; its collapse and explosions need the PDC engine and
  the bomb launcher.
- Caldera needs the ring-fault cascade (pending in the other workflow) and the terrain writer.
- Flank collapse needs `Okada92`, the terrain writer, the PDC engine (blast as a source) and
  the off-thread or coarse-grid decision.
- Lahars need tephra, live weather and a cheap flow solver.
- Edifice from aged eruptions needs the eruption record with position.

## Proposed build order

Commit-sized steps. Each passes the tick guard and deletes the legacy piece it replaces.

1. `StateHash.unit`; `VentOutput` exports; `HostWorld.place` with silica class.
2. Palette kinds `PUMICE`, `RED_SCORIA`, `SPATTER`, `DEBRIS` with vanilla stand-ins and mod
   blocks.
3. Deposit ledger (generalized `lava.ground`) and the `DEPOSIT` writer class and share;
   products engine share.
4. `BlockKind.BUILT` and the placed-block record (chunk PDC on Paper, attachment on Fabric).
5. `VirtualDisplay` with vendored FancySitula and polymer-virtual-entity; live measurement of
   viewers and bandwidth.
6. Atmosphere and wind settings; inspect `WIND` layer.
7. `physics/Column`: plume model, collapse, H_b, umbrella; `Forecast` uses it. Protocol v5
   for the plume. Vanilla and mod plume display. Delete `createAshPlume/createAshCloud`.
8. Bomb launcher mass tier and deposits (scoria cones, spatter, splash). Delete the
   `bombs.*` rolls and the bomb count in `EruptionDriver.Feed`.
9. Bomb display tier, launch records in protocol, vanilla block-display bombs, mod models.
   Delete `VolcanoBomb(s)`.
10. Bomb event tier: impact damage, ignition, player hits. Steam-blast ejecta through the
    launcher.
11. Tephra phases and `ash.ground` raster, resumable.
12. Tephra block writes (`ASH`, `PUMICE`, `SCORIA`), repose slumping, catch-up on load,
    roof load and `COLLAPSE`, crops. Inspect `ASH` layer. Delete `fallAsh`.
13. Ash-fog biomes in the built-in datapack and biome packets. Lightning.
14. PDC dense layer, sources from column collapse and wet surges, deposits and welding,
    heat.
15. PDC dilute layer, overtopping, lofting to co-PDC plumes, shore split.
16. PDC effects: trees (`TOPPLE`, `CHAR`), buildings, entities; display. Delete
    `VolcanoPyroclasticFlow` and the PDC flag.
17. Dome: remove the `Conduit` split, carry crystals into `LavaField`, lift the cap.
18. Dome plug, carapace gas, Vulcanian explosions (also the summit-explosion parity item),
    dome collapse to PDC. Delete `erupt dome explode`, `explosion.*`.
19. Dike and sill column axes. Tube drainage, voids, skylights, inflation.
20. Lava underfill into `CavityFlow`; laze, rootless and littoral cones.
21. Caldera: 4τR onset, ring from the cascade, stick-slip piston, stoping, trapdoor, terrain
    writes. Delete `VolcanoVentCaldera` and the Paper handler.
22. `Okada92` for the horizontal push; flank stability solver; inspect FS.
23. Debris avalanche and lateral blast; scar fumaroles and vent relocation. Delete
    `VolcanoLandslide`, `erupt slide|collapse`.
24. Upper gas layer and vog.
25. Lahars (after live weather).
26. Gamification layer: sentient bombs and the PDC player tilt.
27. Eruption sounds; edifice from aged eruptions.

Steps 1–5 can run in any order. Steps 8–10 and 11–13 are independent once 7 is in.

## Gamification layer

Off by default, under `punishing.enabled` (WORLD):

- Sentient bombs: rejection sampling over natural draws, w = 1 + k·Tp, `playerOdds` 0.1, at
  most 1.1× hits; k = 0 must be bit-identical to the untilted launcher. Players only, no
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
`v0-parity.md:140` still calls sentient bombs a drop candidate.

## Owner questions

Each has a recommended answer.

1. **Wind source.** Fixed per-world profile, hashed slow variation, or vanilla weather?
   *Recommend:* per-world profile with climate-derived defaults (Bonadonna & Phillips), plus
   an optional deterministic synoptic variation by `StateHash`, flagged as exogenous forcing.
2. **Column display height.** A 20 km column is about 2000 blocks. *Recommend:* true scale
   for physics and fallout; a display compression setting for vanilla impostors, like the
   bomb player scale; the mod draws true scale.
3. **Partial-collapse closure.** *Recommend:* interpolation across the Carazzo 2008 band,
   flagged; keep `collapseRichardson` only as a test reference.
4. **Bomb flight on vanilla.** Flights last 1–8 ticks. *Recommend:* honest per-tick
   keyframes on vanilla, smooth arcs in the mod; no slow motion. Fix the
   `community-frameworks.md` sag numbers.
5. **Ash display thickness.** *Recommend:* a `scale.ashDisplayThickness` setting like lava's,
   with thin ash shown through the ash-fog biome grey grass on vanilla.
6. **Hit area of a built block.** *Recommend:* 1 m² at the 1 m apparent scale, consistent
   with the damage thresholds.
7. **PDC model.** *Recommend:* two-layer shallow water as the default, running in slow motion
   with `maxLagS` when over budget; the parcel model only as a fallback setting.
8. **Tree size for toppling.** *Recommend:* real tree sizes (d 0.3–1 m, H 20–40 m), like the
   1 m apparent scale for builds.
9. **Tube and void display scale.** *Recommend:* true scale plus a presentation setting that
   draws a void of at least X m as one block, default on.
10. **Shared deposit ledger.** *Recommend:* one ledger for lava, tephra, PDC and avalanche
    deposits.
11. **Writer and engine shares.** *Recommend:* one `DEPOSIT`/`TERRAIN` class at 0.125 taken
    equally from LAVA and MAGMA; products engine shares about 0.1 column, 0.25 bombs,
    0.25 tephra, 0.5 PDC. Revisit after the tick-guard numbers.
12. **Off-thread snapshots.** May the avalanche and large PDCs run off-thread on a terrain
    snapshot? *Recommend:* yes for the avalanche (self-contained after failure); PDCs stay
    sliced with slow motion.
13. **Dome emergence.** Remove the `Conduit` lava/dome split and lift the 0.55 crystal cap?
    *Recommend:* yes; spine height limited only by physical failure.
14. **One explosion model.** *Recommend:* one plug-failure model for dome Vulcanian blasts
    and summit explosions; drop `explosion.size` and `damageSize`.
15. **Caldera gate.** *Recommend:* remove `!erupting` and the fixed `rock.roofStrength`;
    collapse by 4τR with stick-slip during the eruption.
16. **Manual collapse.** May manual mode force FS < 1 or a caldera? *Recommend:* no direct
    forcing; manual mode sets physical inputs (pressure, gas, withdrawal) and physics decides.
17. **Collapse-sector tilt** (punishing Q6). *Recommend:* no; collapse direction stays
    physical.
18. **New palette kinds and stand-ins.** *Recommend:* `RED_SCORIA` red nether bricks or
    `red_terracotta` (to test in game), `SPATTER` blackstone variant, `DEBRIS` gravel with
    source kinds kept in hummocks, talus as the silica rock.
19. **Magmatic Vulcanian bombs before domes?** *Recommend:* ship jet, Strombolian and
    steam-blast launches first; magmatic Vulcanian comes with the dome plug.
20. **Interim Paper path (Q11).** *Recommend:* skip; go straight to the core launcher.
21. **Rootless and littoral cones.** *Recommend:* keep, physics-gated.
22. **Laze.** *Recommend:* accept `HCL` with an ocean-biome seawater rule.
23. **Downcutting.** *Recommend:* Kauahikaua 10 cm/day as a flagged calibration until a
    better source appears.
24. **Lightning.** *Recommend:* packet bolt plus thunder; ground strikes may ignite (real
    physics); Price & Rind accepted as a flagged calibration.
25. **Upper gas layer.** *Recommend:* build it with vog (step 24), not with the column.
26. **Fissure plumes.** *Recommend:* one line-source plume per fissure cluster.
27. **Rain for lahars and wet ash.** *Recommend:* add live weather to `HostWorld` first;
    lahar intensity from biome rainfall statistics during vanilla rain, flagged.
28. **Tsunami and dammed lakes.** *Recommend:* out of scope for this stage; dammed lakes with
    the lahar work.
29. **Halogens for fluorosis.** *Recommend:* drop the effect for now.
30. **Fetch full texts first.** *Recommend:* yes for the defaults marked **verify** (Kelfoun
    2009/2011, Clarke & Voight 2000, Valentine 1998, Williams 2017/2019, Quane & Russell 2005,
    Roche & Druitt 2001, Edmonds & Gerlach 2006, Costa 2013) before each product's commit.
