> This note may be out of date. The source comes first: read the code before acting on anything here.

# S8: stress, permeability, coarse sprint, forecast

Status: finished 2026-12-12 (note moved to `docs/ai/`). Plan written 2026-12-11 at `d50e85e`. Steps 1 to 8 are built, and the review
of steps 1 to 4 is fixed ("Review of steps 1 to 4" below), with the owner decisions of 2026-12-12
on its findings 1 and 19. The review of steps 5 to 8 is fixed too ("Review of steps 5 to 8").

S8 is the follow-up of the subsurface stage. The design is in `docs/ai/subsurface-design.md`, in
the owner-decisions block at the top:

- "Forecast";
- "Where fluids get out: a permeability structure";
- "Fracture comes from stress; quakes and weak ground come from fracture";
- "Coarse sprint", with its "Step S8" bullet.

Other notes that name S8:

- `docs/ai/ore-genesis.md`, "Fluid path": vein sites are built on S8 permeability and stress, not
  on a parallel model.
- `docs/ai/v0-parity.md`: fumarole positions (S8), fissure focusing and retiring dead vents
  ("subsurface follow-up"). The other rows with that tag are listed in "v0-parity rows" at the
  end, each with a step or a deferral.

This note does not repeat the design. It says what exists, what changes, and in which order.

Paths are short: core is `core/src/main/java/me/alex4386/typhon/core/`. Line numbers are from
`d50e85e` and will shift.

## Already done

- **Depth rule.** Done in S3. `scale.underground` is the primary value, 40 m a block by default
  (`settings/Settings.java:47-60`, `DEFAULT_UNDERGROUND`). `scale.meltSourceDepth` is derived
  from it unless it is set. Nothing to do.
- **Paper's `erupt:autoconfig` presets.** Gone: no preset or autoconfig code is left in
  `server-bukkit/src/main` or core. Nothing to do.
- **Forecast command stub.** S6 did not add one. There is no `forecast` node, permission or
  report yet. Step 7 adds all of it.

## What exists now

Quakes:

- Quakes come from two rate formulas, not from failure.
  - The Voight term `background / (1 − P/P_fail)`: `plumbing/Plumbing.java:1280-1298`
    (`unrest`) and `physics/MagmaSystem.java:112-117`.
  - Dike tips: one `SeismicEvent` per `1000 / unrest.hypocentresPerKm` metres of advance,
    `Plumbing.quakes`, `plumbing/Plumbing.java:1695-1708`, with `Dike.quakeDebtM`
    (`plumbing/Dike.java:50`).
  - The felt-quake flag of a poll comes from the rate: `quakeDebt`, `Plumbing.java:319-321`.
- `SeismicEvent` (`plumbing/SeismicEvent.java`) is a position and a magnitude. It has no moment,
  plane or rake.
- Settings `unrest.hypocentresPerKm` and `unrest.backgroundQuakes` (`Settings.java:242-248`).
  The alert levels count multiples of the background rate (`physics/Unrest.java`,
  `driver/EruptionDriver.java:34`).
- Hosts consume `PlumbingEvent.Quake`: Paper in `VolcanoAutoStart.java:214`, Fabric in
  `TyphonMod.java:305`.

Stress and fracture:

- There is no stress field. Rupture is a scalar test: a body ruptures at `ruptureLimitPa`, twice
  the tensile strength at its roof (`plumbing/Reservoir.java:35`).
- `RockTable.tensileStrengthPa` exists (`field/RockTable.java:193`). There is no cohesion or
  friction column.
- A dike's strike is the down-slope direction, else `site.stressAzimuthRad`
  (`Plumbing.java:1470-1473`; the manual dike at `:813`). While it rises it leans down-slope by
  `plumbing.loadDeflection` (`Plumbing.java:1807`, `Settings.java:205`).
- `RoofCollapse` fires on a scalar underpressure, `rock.roofStrength` (`Plumbing.java:1534`).

Deformation:

- `plumbing/Deformation.java` keeps a vector per 16-block column (layer `deform.columns`): Mogi
  for a point source (`mogi`, line 129) and a dislocation for an opening vertical dike (`dike`,
  line 152). Surface only. Nothing writes blocks from it (products stage).

Permeability:

- Groundwater takes K from the kind of the surface block down to `water.weatheredDepth`, then the
  crust's depth curve: `water/Groundwater.java:380-392` (kTop, tDeep), `:757` (`conductivity`),
  `:770` (`pathConductivity`), `:979` (transmissivity).
- Steam: `heat/Hydrothermal.java:113` (`vapourMobility`) and the depth caps at `:179-189`.
- Gas: `gas/GasField.java:481` takes `water.pathConductivity`.
- Nothing reads `lava.ground` (`lava/LavaGround.java`) for permeability. No damage, seal or
  alteration state exists.
- `GasField.acidDosePpmS` exists (`gas/GasField.java:382`). It only drives copper weathering.
- The palette reserves ARGILLIC and SINTER (`docs/v1/block-palette.md`, "Contact and
  hydrothermal rock"). Neither kind exists yet.

Sprint:

- `Plumbing.sprint` (`Plumbing.java:938-990`) runs the full model in place, with the heat field
  at a power-of-two pace (`ScaleDomain.sprint`). It is the exact model; there is no reduced one.
- No `SprintBenchmark`. `PlumbingBenchmark` reports how far a sprint gets in a fixed wall time.
- Commands: `/volcano <v> sprint <years> [through]`, `status`, `cancel`
  (`command/TyphonCommands.java:640-643`); `/typhon sprint` for a world (`:131`).

Other S8 items:

- `StyleSolver.solve` takes `intensityKgPerS` NaN as "deepest inside the style"
  (`physics/StyleSolver.java:103-106`, `:194`).
- No energy-conservation test for the plumbing. `MagmaBudget` books enthalpy per entry
  (`plumbing/MagmaBudget.java`); `HeatBudget` books what reaches the heat field. Nothing checks the
  two together.
- Inspect: layers OVERVIEW to MAGMA (`inspect/InspectLayer.java`); no stress layer, no forecast
  line (`inspect/Inspector.java:340-345`, `:487`).
- Fissures: one equivalent cylinder, open stretch capped at `DikeMechanics.MIN_HEAD_M`
  (`Plumbing.java:1956`). Flank vent records never retire (`world/WorldVolcano.java:80`); Paper's
  legacy vent still has its kill switch (`VolcanoVent.java:84`, `:835`).
- Web: the remote module has three RPCs (`Info`, `List`, `Run`; `proto/typhon/remote/v1`).
  `CommandService.Run` returns a reply's data as a `Struct`.

## Rules for every step

- Every number has a physical reason or a cited source. Calibrations and limits are listed in the
  thresholds table (design 2.12) in the same commit. Sources marked "verify" are checked against
  the paper before they become defaults.
- No per-tick scans. Work is triggered by events and bounded by the engine budget.
- No `java.util.Random`. Ties are broken by a stated physical rule or the flagged coordinate hash.
- Saved formats change freely; bump the layer version, no loaders for old data.
- Settings that are added or deleted change `.github/docs/settings.md`. Commands change the
  generated table (`CommandsDoc`) and `.github/docs/commands.md`.

## Step 1: stress tensor by superposition, failure test and plane

Pure core, no world access. New package `stress`.

- `StressField.at(x, y, z)` returns the full tensor (6 components, SI, tension positive as in
  Okada; say so in the javadoc). It is the sum of:
  - **Lithostatic load.** σ_v from `CrustColumn.pressurePa`. Horizontal stress equal to σ_v
    (Heim's rule, as Pinel & Jaupart 2003 use it). Why: the uniaxial-strain value ν/(1−ν) σ_v
    would put the whole crust past Byerlee friction at a few km and fail everywhere. Flag it.
    Kept as the regional background (owner decision, 2026-12-12; see step 3's deviations).
  - **Topographic load.** The edifice and missing flanks as Boussinesq point loads, one per
    16-block load column (the `Deformation` cell), load `ρ g (h − h_ref)` with `h_ref` the mean
    surface of the patch. Closed form from Johnson (1985), *Contact Mechanics*, ch. 3. Pinel &
    Jaupart (2000) for its effect on dikes.
  - **Reservoirs.** Centre of dilatation in a half-space (Mindlin & Cheng 1950), strength from
    `ΔV = V β ΔP`; the McTigue (1987) finite-size correction near the source. Full-space check:
    σ_rr = −ΔP (a/r)³, σ_θθ = σ_φφ = ΔP/2 (a/r)³.
  - **Dikes and sills.** Okada (1992) internal fields of a rectangular tensile dislocation (DC3D),
    and the point source (DC3D0) beyond two source lengths. Written from the paper's equations.
    Do not port an existing code; several ports are GPL. A sill is the square of equal area
    (flag; Sneddon 1946 penny crack is the alternative).
  - **Regional.** σ_H − σ_h along `site.stressAzimuthRad` (from a hash of the site uid; not a
    setting). New setting
    `stress.regionalDifferential`, default 1 MPa, flagged as a boundary condition.
  - **Pore pressure.** p from the groundwater head (hydrostatic below the table) and, where the
    ground boils, the saturation pressure of the shallow temperature. Terzaghi effective stress.
- `Failure.test(tensor, p, rock)`:
  - Mohr–Coulomb on the effective stress, `τ ≥ c + μ (σ_n − p)`. μ = 0.6 (Byerlee 1978), setting
    `stress.friction`. Cohesion c = 2T from `RockTable.tensileStrengthPa` (Griffith; Jaeger,
    Cook & Zimmerman 2007, ch. 10), reduced by alteration and damage (step 5).
  - Tensile opening where `σ_3 − p < −T`.
  - Returns the margin (strength minus load), the plane (strike, dip) and the sense (rake).
    Shear plane at 45° − φ/2 from σ_1 in the σ_1–σ_3 plane. Tensile plane normal to σ_3.
  - Conjugate planes tie: take the one whose dip direction points away from the largest source
    term at that point (Anderson 1936 ring-fault geometry). Flag it in 2.12. (Replaced: the cascade
    chooses, see "Tie rule" under "Step 1 as built".)
- Tests, against analytic solutions:
  - Mindlin–Cheng surface displacement equals `Deformation.mogi`; Okada surface displacement
    equals Okada (1985) and agrees with `Deformation.dike` where that one is valid.
  - Full-space Lamé limit of the reservoir term.
  - An inflating sphere fails first where the analytic maximum shear is, with the analytic plane.
    A deflating one fails as an inward-dipping ring.
  - A dike gives tensile failure ahead of its tip, along strike.
  - Raising pore pressure alone crosses the criterion.
- Benchmark: `StressBenchmark`, cost of one tensor and one failure test.

### Step 1 as built

Package `stress`: `StressField`, `StressTensor`, `Failure`, `PorePressure`, with `Okada92` and
`HalfSpace` for the closed forms. Settings `stress.friction` and `stress.regionalDifferential`.
`WaterSaturation.saturationPressurePa` (IF97 eq. 30) is new. Nothing calls the field yet; step 2
wires it.

Where it differs from the plan, and why:

- **Derivatives.** The displacement tables (Okada table 6, Mindlin–Cheng, Boussinesq) are written
  once and differentiated forward (`Dual`), instead of writing out Okada's tables 7 and 8 too.
  Fewer hand-copied terms. The tests check the result against finite differences, a traction-free
  surface, equilibrium and Okada (1985).
- **No DC3D0.** The rectangle is exact at every distance and costs about 5 µs a dike
  (`StressBenchmark`). A point source would save little and add a second set of formulas.
- **No McTigue correction.** McTigue (1987) is closed-form only at the surface; its internal
  field is a series. The point source holds to order (a/d)³: at a/d = 0.5 the uplift over the
  centre is about 13 % below McTigue's (verify). Inside the sphere the term is the magma's pressure.
- **Reservoir strength** is a³ ΔP / 4μ from the radius and the overpressure, the cavity's own
  volume change. `V β ΔP` would count the magma's compressibility, which does not strain the rock.
- **Regional term.** σ_H is more compressive by the differential; σ_h stays at the lithostatic
  value. A ±Δ/2 split would pull the surface into tension and break weak deposits (ash, T = 0.5 MPa)
  everywhere from a boundary condition alone.
- **Tie rule.** First built with the sign of the source's volume change: dip away from an
  inflating source, towards a deflating one. Replaced on 2026-12-12 (below).
  - On the shoulder of a shallow deflating sphere, where it fails first, σ1 plunges at about 45°.
    There both conjugates dip outward (about 16° and 75°). So the plan's test "fails as an
    inward-dipping ring" does not hold; `FailureTest` checks the ring and that both conjugates
    dip outward.
  - Owner decision (2026-12-12): follow the literature. Primary collapse ring faults dip outward
    (Anderson 1936; Roche, Druitt & Merle 2000; Acocella 2007). No hand rule breaks the tie; the
    cascade decides which plane slips and links up.
  - Built: `Failure.Result` gives both conjugates, the steeper first (a label only).
    `Seismicity.slipping` chooses when intact rock fails in shear. For each plane it sheds the slip
    to that plane's front cells, as the cascade would (`fronts`, Sneddon's share), and reads their
    margins. The plane whose shed leaves a front cell with the lower margin slips: the rupture runs
    on where the next cell fails first.
  - If those are equal, the larger summed drop of the front cells' margins (their Coulomb stress
    change) decides. If that is equal too, the steeper plane is taken. Flagged: that needs a load
    mirror-symmetric about the cell, where the two outcomes are mirror images.
  - Cost: up to four front cells a plane, each a field sample charged to the budget as a test
    (32 units). Only a failing intact shear cell pays it.
  - `StressField.Sample` now carries only the direction away from the largest source, without
    the sign of its volume change. `Failure.resolveTies` uses it for a tied horizontal pair.
  - Result (`SeismicityTest.aWithdrawingBodyBreaksAnOutwardDippingRingToTheSurface`): a body 800 m
    down, 600 m across, 20 MPa under lithostatic, breaks its roof to the surface. At the surface
    755 shear failures dip outward and 8 inward, all reverse. The broken zone narrows from about
    680 m radius at 460 m down to about 440 m at the surface: an outward-dipping ring around a
    piston that widens downward, as in Roche et al. (2000).
  - The old rule gave almost the same picture there (748 outward, 14 inward): the stress around
    the shoulder makes both conjugates dip outward, so the dip comes from the stress, not the rule.
  - The same body inflating by 20 MPa: the roof breaks on inward-dipping planes (mostly), and only
    tensile cracks reach the surface, out to about 1.4 km. No shear ring links up. Not asserted.
  - Tests changed with it. `FailureTest` gives both conjugates instead of a tie direction.
    `PermeabilityTest.anInflatingBodyBreaksARing` (now `anInflatingBodyBreaksTheGroundOverItsRoof`: no ring
    is asserted) no longer asks the rim to be more permeable than
    the roof: the same columns break, but the rim now has about 0.1 less in log10 (−5.35 against
    −5.23), where the old rule gave it 0.1 more. `PlumbingChamberTest`: 2.2e6 m³ molten in 20 bodies
    of at most 7 cells (was 5.3e5 m³ in 2, the largest 12). This was first put down to the dikes
    meeting other failed planes, and the test was loosened to 4 cells. Wrong: see "Dike cells" below.
  - The new path showed a leak in the volume books: `MagmaCells.intrude` and `remove` booked the
    volume asked for, but the cell keeps its share as a float. A wall that creeps a little magma into
    a full roof cell every step lost the rounding each time (about 3 m³ a step, 670 m³ over five
    years). Both now book what the float holds. The gap of that test fell from 670 m³ to about 1 m³.
- **The edifice.** Above the reference surface the stress is the weight of the rock above the point,
  on all axes, and the bodies are seen as if from the reference surface. The half-space has no
  room for the edifice itself.

Findings for later steps:

- **Dike tips.** Ahead of the tip of a uniform-opening dislocation σ_xx ≈ σ_yy (the hydrostatic
  in-plane field of an edge dislocation). The direction of σ_3 there is not defined by the dike's own
  term. Step 3 should take the path from the field without the dike's own term.
- **`Deformation.dike`, horizontal part.** Its uplift matches the rectangle over a long dike within
  2 %. Its horizontal part lacks the d x / (x² + d²) terms: 320 m from a 2 m dike from 0.5 to 4 km
  it gives 0.31 m, the exact solution 0.07 m. Not changed here; the surface form of `Okada92` can
  replace it. Done in products P20a: `Deformation.dike` is now Okada's (1985) rectangle.

## Step 2: failure cascade, seismic events, `stress.cells`

- **Layer `stress.cells`.** Sparse, keyed like the heat sections, only cells that ever failed:
  damage (u8), strike and dip (one byte each), accumulated slip (f32). A `RegionLayer` like
  `deform.columns`.
- **Re-evaluation, event-driven.**
  - Triggers: a body's pressure or volume changed, a dike tip moved a cell, a cell's pore
    pressure or load changed (lava frozen on it, ground removed).
  - Each evaluated cell keeps its margin. A source change re-tests only the cells whose margin
    the change can cross at that distance (the source term's bound falls as r⁻³). No quantum
    that is not a stress.
  - Cells within a few body radii. There are no coarse levels in the heat grid (the design
    assumed some): sample at a stride that doubles with distance. Say so in the design.
  - Bounded per step by `StepBudget`; the rest goes on in the next step.
- **A failure is the quake.**
  - Stress drop to the residual: Δτ = τ − μ_r σ_n', cohesion lost. `stress.residualFriction`
    (flag; dynamic friction, verify a source).
  - Slip and moment for a circular patch of the cell's half-size r: D = 16 Δτ r / (7 π μ),
    M0 = (16/7) Δτ r³ (Eshelby 1957; Kanamori & Anderson 1975).
  - `SeismicEvent` gains moment, strike, dip and rake. `PlumbingEvent.Quake` stays the carrier.
  - The shed load goes to the cell's in-plane neighbours, conservatively (Olami, Feder &
    Christensen 1992). Flag it: full Coulomb transfer by Okada shear dislocations is exact and
    too slow.
- **Deleted:** the Voight term in `Plumbing.unrest` and `MagmaSystem.step`; `Plumbing.quakes`,
  `Dike.quakeDebtM`, `quakeDebt` in `poll`; settings `unrest.hypocentresPerKm` and
  `unrest.backgroundQuakes`, with `ConduitConfig.backgroundQuakesPerDay`.
  - `Unrest.quakesPerDay` becomes the count of failures, as an exponential average over one day.
  - The poll's quake flag is "a failure happened in the stretch".
  - The alert compares the day's count with the volcano's own mean over a year. Naming only, as
    the ratios are now. The ratio table stays in `Unrest`.
  - Tremor (`unrest.seismicEfficiency`) stays: it comes from flow, not from failure.
- **Slip is displacement.** Each failure adds the surface displacement of its slip to
  `Deformation` by the Okada (1985) point shear source. A new `Deformation.shear(...)`.
  Writing scarps to blocks is the deformation block-writing rule, which is the products stage.
  S8 keeps the vector; it does not write blocks. Done in products P20b–P20e: failed patches that
  break the surface step the block columns at their trace.
- **Tests:**
  - the cascade conserves moment (released = stress drop × volume);
  - identical runs give identical catalogues;
  - a dike's quakes now come from failure ahead of its tip;
  - a pore-pressure rise alone makes a swarm.
- Hosts: Paper and Fabric still read `PlumbingEvent.Quake`; check that they compile and that
  the shaking still works.

### Step 2 as built

`stress.Seismicity` (one per volcano, made by `Plumbing`) and `stress.StressCells` (layer
`stress.cells`, one per world in `PlumbingWorld`). `stress.Okada85` is the point shear source behind
`Deformation.shear`. Setting `stress.residualFriction`. `SeismicEvent` has moment, strike, dip and
rake; a quake a user causes keeps the old constructor (no plane). `Unrest` has the day's rate and
the year's mean; `alertLevel()` compares them. `Groundwater.onPatchStepped` tells the plumbing when
heads changed. Deleted as planned.

How re-evaluation works:

- Bodies go in each step: the deep source and the reservoirs as spheres, dikes and sills as Okada
  rectangles (opening = volume / area).
- A new or removed body, a sphere moved or resized by a cell, a sheet turned or moved across its
  plane: the body before and after is walked. An edge of a sheet that moved a cell in its plane (a
  dike tip): only the strips the edges swept.
- A pressure or opening change in place: the changes are summed. Each tracked cell waits in a heap
  at the summed change that can cross its margin (margin over its bound's shape). Only the cells
  that sum reaches are tested again.
- A water patch that stepped charges its tracked cells with their new pore pressure. A surface
  change (`SurfaceModel` listener) charges the cells around the load that changed.
- Charging takes a bound of the change off the cell's margin: largest eigenvalue times
  μ + √(1 + μ²). A cell whose margin goes below zero is tested.

Where it differs from the plan, and why:

- **Shed load is not split conservatively.** An equal split of the whole drop (Olami, Feder &
  Christensen 1992) never arrests where the stress is above the residual friction everywhere, and
  a shallow crust is. Built: each neighbour takes the share a slipped circular patch puts on it at
  its distance, Sneddon's penny-crack stress outside the crack, 3.4 % at the next cell. The rest is
  carried off by the medium and not followed (`Seismicity.notPassed`). The test checks that the
  offsets of all cells sum to what was not passed.
- **The load goes to the rupture front.** It goes to the first unbroken cell along strike and dip
  both ways. A cell that failed takes no shed load, so each cell fails at most once from it and a
  cascade ends.
- **The layer holds more than planned.** Besides damage, strike, dip, shear slip and opening (kept
  apart since the review) it keeps the rake
  (one byte) and the stress the cascade left on the cell (six floats). The field is a sum of the
  bodies' closed forms; a drop to the residual has to be stored on top of it. Cells that only
  took load are in the layer too.
- **Opening failures** have their own size: mean opening from Sneddon (1946), moment by the norm
  of the tensor (Silver & Jordan 1982). They move the ground as a point tensile crack of their
  plane (Okada 1985, `Deformation.tensile`; was a Mogi source until the review).
- **Magma and air are not rock.** Cells in a reservoir or in the cells a sheet passes through are
  not tested and take no load.
- **Alert floor.** The day's count is compared with the year's mean, but with at least one a day:
  that is the resolution of a one-day count, and a single quake after a silent year is not an
  alert.
- **Pore pressure under standing water** is counted from the ground (the water loads rock and pores
  alike). Without this, every cell under the sea failed in tension.
- **A failed cell fails again only past 0.01 MPa.** Held at its residual by a rising load, a
  failed plane otherwise fails on every change, however small. The floor is the same triggering
  threshold the walks stop at.
- **Open cracks are aseismic.** A failed cell whose plane is in tension has no strength left; more
  load opens and slides it without a new rupture. The bodies' pressure and opening changes no
  longer test it; a moved geometry, a load or the pore pressure do. Without this, the rock beside
  a growing dike failed again every step (4 million events in `GuidedModeTest`, now about 100 000).
- **Determinism** holds for identical runs with the same budget. A slower server leaves part of the
  queue to the next step, where the field may have moved on.

Findings for later steps:

- **Rock strength.** `RockTable` gives intact-rock tensile strengths (15 MPa for rock, so a
  cohesion of 30 MPa). At 40 m cells almost nothing fails but near the surface and at dike edges.
  Rock masses are much weaker than lab samples (Gudmundsson: 0.5–6 MPa in situ). Owner question:
  keep lab values, or use rock-mass values (that also changes dike nucleation, which uses 2T).
  Settled: rock-mass values (owner decision of 2026-12-12, below).
- **First-rupture stress drops.** `stress.residualFriction` 0.5 gives 1–10 MPa drops only when a
  broken cell slips again. A first rupture also sheds the cohesion 2T: Δτ = 2T + (μ − μ_r) σ_n′,
  so at least 30 MPa with lab T, about 35 MPa at 3 km. Slip, moment, ground moves and the cascade
  load of first ruptures are about ten times too large until the question above is settled
  (in-situ T of 0.5–6 MPa gives 1–12 MPa). Settled by the same decision.
- **Dike tips below the grid.** At 40 m cells the tensile zone ahead of a tip is smaller than a
  cell, so dikes break little ahead of their tips. The tests use 10 m cells. Step 3 may take the
  tip's stress intensity instead of the cell-centre stress.
- **Vertical stress under relief.** Under a ridge the field's vertical stress is less than the
  weight of the rock above (the edifice is point loads on a flat half-space). Pore pressure from
  the real ground can then exceed it, and shallow cells there fail in tension. Seen in
  `GeothermalBenchmark`: a handful of failures, not a runaway.
- **Cost.** A new dike 1.2 km long and 1.5 km high walks about 73 000 cells at 40 m (about 1 s of
  tests without the topography term, spread by the budget). A pressure change tests only the
  cells it can break.
- **Event count near big dikes.** `GuidedModeTest` grows a dike several kilometres across with
  metres of opening; it still gives about 100 000 failures over its life, most from 40 m cells
  breaking once. Real dike intrusions give thousands of located events. Cell size sets the count;
  step 3 or 4 may need a magnitude–frequency check against a catalogue.
- **No brittle–ductile limit.** Hot rock near magma fails like cold rock. The heat field could cut
  it off (about 400 °C).

## Step 3: dikes on the stress field

- A dike opens normal to the least compressive stress at its tip and rises in that plane
  (Anderson 1951; Maccaferri et al. 2011). This replaces:
  - the strike rule in `nucleate` (`Plumbing.java:1470-1473`) and in the manual dike (`:813`);
  - the load lean at `Plumbing.java:1807`, and the setting `plumbing.loadDeflection` (deleted;
    the topographic load term does its work).
- A dike re-uses a failed plane when the magma pressure exceeds the normal stress on that plane
  (Delaney et al. 1986), where a new crack needs `σ_3 + T`. So it follows a fault where one lies.
- Its tip stress feeds step 2, so a dike leaves a line of failed cells.
- Tests: on flat ground a dike strikes along the regional azimuth; under an edifice it turns
  radial; with a failed plane nearby it takes that plane.

### Step 3 as built

`stress.DikePlane` chooses the plane; `Seismicity` gives the stress without one body
(`stressWithout`, through `StressField.at(..., skip)`), the failed cell at a point (`failedAt`) and
breaks the cell a tip enters (`opened`). `StressField.lithostaticPa(x, e, z)` is the confining
pressure the magma's overpressure is added to. `Dike.tipStrikeRad` and `Dike.dipRad` (the tip's
plane) are saved with the dike;
`Dike.Arrest.TURNED` is new. `plumbing.loadDeflection` and `LOAD_DEPTH_M` are deleted, and so is
the slope rule in `nucleate`.

When the plane is chosen (no per-tick scan):

- at nucleation, half a cell above the body, with the body's overpressure;
- for the manual dike, at its top, with the pressure that opened it;
- each time the tip enters a new block layer, with the tip's overpressure. Inside a layer it keeps
  its plane. The new plane is taken only when the tip moves: a stalled dike does not turn.

Where σ3 is not resolved the dike keeps its plane. Two principal stresses within the 0.01 MPa
trigger floor count as equal; this is the same cited floor as the step 2 walks. If σ2 = σ3, the
dike takes the plane through σ1 nearest its own. A new dike starts on `site.stressAzimuthRad`,
vertical. On flat ground (Heim's rule, σ_h = σ_v) that is the case, so the dike strikes along the
azimuth.

Deviations:

- **Under an edifice the strike is not radial.** The plan's test does not hold in this field. Under
  a cone the load's shear tilts σ3 out of the horizontal: Heim's rule leaves no σ_v − σ_h to hold
  it there. The plane strikes about circumferentially and dips 55–85° away from the summit, so a
  dike rising in it moves towards the summit. This is the focusing of Pinel & Jaupart (2000) and
  Muller, Ito & Martel (2001). A single Boussinesq point load does the same at r = z.
  - The strike is radial where σ_H is radial, and over a pressurised chamber, whose hoop tension
    sets it (Nakamura 1977).
  - The test checks these three cases. The design text is fixed.
  - Owner decision (2026-12-12): keep Heim's rule (σ_h = σ_v, lithostatic) as the regional
    background. A uniaxial-strain background (σ_h = ν/(1 − ν) σ_v) would keep σ3 horizontal and
    give radial dikes under the edifice, but it puts the crust past Byerlee friction a few km down.
    Dikes focusing towards the summit under an edifice (Pinel & Jaupart 2000, 2003; Muller, Ito &
    Martel 2001) is the accepted consequence. Nothing changed in the code.
- **σ3 + T is not tested again.** A new crack's criterion is the dike's own K_I ≥ K_c at its tip,
  which already decides whether it moves. Only the failed-plane rule (P > σ_n) is new.
- **A plane dipping less than 45° stops the dike** (`TURNED`). It settles, where a sill may open.
  Flagged as a representation limit: the sheet then runs further than it rises, and the sill is the
  closer of the two forms the model has.
- **The blade keeps the strike it started with.** It stays one vertical rectangle between its base
  and its tip; only the tip turns, and moves up the dip of its own plane by the rise over tan(dip).
  The Okada body in `Seismicity` and the deformation are that vertical rectangle (flagged). Turning
  the whole blade with its tip moved a body kilometres long at every layer: each move re-walked
  some 70 000 cells, and `GuidedModeTest` went from seconds to hours.
- **The cascade's offsets do not steer.** The tip's stress is the closed-form field without the
  dike. What failures left on cells (step 2's offsets, which do not conserve stress) is left out; a
  failed cell acts through its plane only. With the offsets in, a dike near the surface in
  `GuidedModeTest` turned flat on a cell's residual alone.
- **How the tip feeds step 2.** Each cell the tip enters breaks open in the dike's plane, one quake
  each (`Seismicity.opened`). This is one cell per layer, at the tip's column, not along the
  breadth.
  - The stress that drops is the rock's tensile strength; the cell keeps no offset, as the dike's
    own Okada term carries that stress while it lives.
  - A cell that had failed already opens without an event, as in step 2.
  - This gives the line of failed cells at any cell size. The step 2 note (at 40 m the tensile zone
    ahead of a tip is smaller than a cell) no longer matters for it.

Tests:

- `DikePlaneTest`: flat ground gives the regional azimuth, from any start plane; no differential
  keeps the plane; under a cone the dike leans to the summit, is radial where σ_H is radial, and
  turns radial over a chamber; a failed plane is taken when P > σ_n, and a fault held shut is not;
  the up-dip move.
- `DikePathTest`: a dike from the deep source on flat ground strikes along the azimuth, rises
  straight and leaves a line of opened cells with a quake each.

### Dike cells (2026-12-14)

After the cascade began to choose the conjugate plane (7bad3f19), `PlumbingChamberTest`'s strong
supply ended in 20 bodies of at most 7 cells instead of 2. The test was loosened from 8 cells to 4.
A dump of every magma cell, before and after that commit, showed what the bodies were.

- Both runs have one big stalled dike from the deep source (1.1e7 to 1.3e7 m³, 1240 m along a
  strike of 29°) and a layer of crystal-locked sill magma at the density step (about 3500 cells
  at -2520 m, not molten).
- Every molten body was a column of wall cells beside that dike, at 0.50 to 0.53 magma: the wall
  rock melted until the cell passed the majority, and then stopped.
- `Dike.Cells` sampled the blade at points one cell apart along the strike. On a strike that is
  not along an axis, some cells got two samples and some got none or one.
- Each body cell was a cell with two samples (47 of 47 deep members after, 16 of 16 before),
  and no cell with one sample melted that far. The doubled cells got twice the heat.
- Before the commit the dike was vertical, so the same cells were doubled in every row: one
  column of 12 cells. After it the dike dips 62°, its trace moves with height, and the doubled
  cells form short columns: 20 small bodies. The plane choice only moved the aliasing.

So neither count was physics. Fixed: each row of the blade follows its trace through the cell
grid (Amanatides & Woo 1987), and each cell gets the share of the blade's area in it. This is
what `Sheet.CellVisitor` says the share is. Heat, hand-over and marks all use it.

With the fix, the dike's walls melt evenly to just under the majority and no body forms in the
first 5 years. Then the sills at the step start to stay molten: 69 cells after 7 y, and one body
of 3500 cells (2.2e8 m³, 2.7 km across, one cell thick) at the step after 8 y.

That is the sequence in the literature:

- Sills stop at a density or rigidity contrast (Menand 2011; Gudmundsson 2012).
- The first ones freeze and warm the host; after this incubation the later ones stay molten
  (Annen & Sparks 2002).
- At a high emplacement rate the sills amalgamate into one body instead of staying apart
  (Schöpa & Annen 2013). The supply here is 0.095 km³/yr, far above their rates, so a few years
  of incubation fits.
- Bodies grow by sheets merging into larger ones (Karlstrom, Paterson & Jellinek 2017). A row of
  separate pockets along one uniform dike has no cause in that picture; its walls melt evenly.

`PlumbingChamberTest` now runs the supply 8 years instead of 5 (the weak supply too), asks again
for a body of at least 8 cells, and asks that the largest body is the sill complex: its top within
two cells of the step, and more than four times as wide as it is high.

## Step 4: permeability columns

- **State.** On each water cell (`WaterPatch`): `damage`, `seal` and `alteration`, saved with the
  patch (layer version bump). `K = K_rock × (1 + damage) × (1 − seal)`.
- **K_rock from the deposits:**
  - `lava.ground`: massive lava tight, the rubble at its top, base and edges open. The edge is a
    column whose neighbour has no lava rock of that flow. Values from Freeze & Cherry (1979),
    table 2.2, and Saar & Manga (1999) (verify). The rubble share of a flow's thickness is a
    calibration (flag).
  - Surface kinds as now (`RockTable`).
- **Damage, where rock broke:**
  - Projected from `stress.cells`. Fracture permeability by the cubic law k = w³ / (12 s)
    (Snow 1969). The aperture comes from slip and a dilation angle (flag; Barton 1976, verify).
    `damage = k_fracture / k_rock`.
  - Anisotropy: the water faces along a fault's strike get the fracture K, faces across it less.
  - Conduits, frozen ones too: breccia K (verify a source).
  - A frozen dike is plutonic rock across its plane. Faces that cross its trace are in series with
    the dike's thickness at plutonic K, so it dams the water table.
- **Wired into the consumers:** `Groundwater.conductivity`, `pathConductivity`, the cached
  transmissivity; `Hydrothermal`'s caps and `vapourMobility`; `GasField` through
  `pathConductivity`. Faces are recomputed only when a column's K changed.
- Geothermal features then sit where heat and a path meet. No placement rule changes in
  `Geothermal`.
- **Tests:**
  - a dike trace gives a line of features along its strike;
  - an inflating body gives a ring;
  - a frozen dike holds the table higher on its uphill side;
  - two identical runs give identical fields.

### Step 4 as built

`field.GroundStructure` is a column's structure and its constants. The water cells hold it, saved
with the patch (`water.columns` version 2):

- fractures: the span from the lowest to the highest failed cell, and the conductivity they add
  along x, z and up;
- lava rock and conduit breccia: their spans;
- `seal` and `alteration` (0 until step 5);
- frozen dikes: per face towards +x and +z, the summed thickness over conductivity, and the highest
  tip.

`K = (K_rock + K_fracture) × (1 − seal)`, with deposits replacing `K_rock` over their span. This is
the plan's `K_rock × (1 + damage) × (1 − seal)`.

How each part is made:

- **Fractures.** `StressCells` tells its listeners when a cell's record changes. The groundwater
  queues the column and projects it at its next step. Each failed cell adds the cubic law of one
  fracture (Snow 1969) as the tensor `k (I − n nᵀ)`, so nothing along its normal. Its spacing is
  the cell's width along the normal.
- **Aperture.** A shear crack keeps its slip × tan 5° (Barton & Choubey 1977, flagged). An opening
  crack counts its opening only while its plane is in tension. `StressCells.Cell.open` is new
  (layer version 2); `Seismicity` sets it at each test of a failed cell. A cell a dike tip opened is
  closed, as the dike fills it.
- **Lava rock.** From `lava.ground` through `Groundwater.Deposits` (`LavaWorld.lavaRock`, cached
  columns only). Rubble is the scoria row, the interior the dolerite row, the rubble a third of the
  thickness (flagged). Side by side horizontally, in series vertically. A cell is an edge where a
  neighbouring cell has no lava rock up to its base; there the rubble runs through.
- **Breccia.** `Plumbing.drop` gives a closing conduit's vent, radius and length to
  `Groundwater.breccia`, at 1e-4 m/s (verify).
- **Dams.** `Plumbing.dam` runs where a dike freezes. Every water face whose two cell middles lie
  on either side of its trace gets the dike's thickness over the conductivity of the coarse row of
  its silica. The face carries the part below the tip in series with the ground:
  `T × dx / (dx + R K)`, with K at the table or the tip.

Consumers:

- `Groundwater`: `conductivity`, `pathConductivity`, the cached transmissivity (now one along x and
  one along z), the faces, the edge exchange, `darcyM3PerS`, recharge. A cell's faces are worked
  out again only when its structure changed.
- `Hydrothermal`: through `Water.structure`. Fractures add past the depth cap; lateral faces use
  the direction and the dams.
- `GasField` reads `pathConductivity` and needs no change; nor does `Geothermal`.

Deviations:

- **The cubic law stops at 0.23 mm.** Openings from step 2 are centimetres at 3 GPa, which gave
  10–1000 m/s and a water step of microseconds. The cubic law is laminar only up to a Reynolds
  number of about 10 (Zimmerman et al. 2004, verify). At a unit gradient, the steepest the ground
  meets, that is an aperture of 0.23 mm. A wider crack carries as one of this width (flagged).
- **A closed opening crack carries nothing.** The plan gave only the shear rule. An opening is
  elastic and goes with the tension that made it; a mated crack's tens of µm add less than stone's
  own 1e-8 m/s. So a dike's tensile cracks are a path only while they gape, and the lasting line
  is the cracks that slipped.
- **The column's sum is spread over its span** of failed cells. This keeps its horizontal
  transmissivity and overstates the vertical path where failed cells lie apart (flagged).
- **The ring is at depth.** An inflating sphere breaks its own wall, so more failed cells stand
  under its rim than over its roof, and the rim columns carry about ten times more. With the lab
  tensile strength (15 MPa) the ground over it does not break, so nothing reaches the surface.
  This ties to the open question of rock-mass strength (step 2).
- **No separate `perm.columns` layer.** The structure lives on the water patches, as the plan's
  state bullet says; the design's layer name is fixed.
- **A frozen dike's rock is the coarse row of its silica**, 1e-10 m/s. Its own block (fine grain)
  is the lava row, 1e-5, which is for vesicular, jointed flows.
- `Groundwater.step` now works out a patch's stable step before it bounds the look. A structure
  change used to leave the old, long step in place, and one look then ran 200 s.
- **A sulfur pool's bed is counted when a later pool digs through it** (`Geothermal.bedsDug`).
  Broken rock moves the hot water, so a pool can now deepen or re-anchor on its old bed. The
  bed's mass stays booked as taken.
- **The geothermal test rig fixes the regional stress direction.** It came from the volcano's
  uid, which is random, so two "identical" runs broke different rock once the water read the
  failures. The rig now sets one direction for every run.

Tests:

- `PermeabilityTest`:
  - a rising dike leaves a line of broken columns along its strike, with more conductivity along
    x than z and the path up open over it; after it freezes, a line of slipped cracks stays;
  - an inflating body breaks a ring;
  - identical runs give identical fields;
  - a frozen dike in basalt between lakes 10 m apart holds the table higher on its uphill side,
    with a step of more than 6 m across it;
  - lava is tight inside and open at its edges, and a forgotten flow is kept;
  - a conduit leaves a breccia pipe;
  - the structure round-trips through the layer.

  The plan's "a dike trace gives a line of features" became "a line of broken columns": no test
  places `Geothermal` features over a trace yet. With lab tensile strengths the lasting cracks
  (those that slipped) may not reach the heated shallow zone, so the parity item "fumarole
  positions" is still open. Step 5's test "a dike pulse under a wet slope makes features along its
  trace" is where it is checked end to end.
- `HydrothermalTest.aBrecciaPipeLetsTheSteamOutOfTightRock`: in stone, a breccia pipe carries a
  source's steam up as a heat pipe.
- `GeothermalTest`: the bed counts take off the dug beds. Burnt trees may now stand one cell past
  the edge of the tight rock (x 60–63).

## Review of steps 1 to 4

A review after step 4 found these; each is fixed as said.

- **Ties of principal stresses** (`Failure.resolveTies`). On flat ground Heim's rule makes σ_h = σ_v
  exactly, and the eigen solver chose the σ3 axis by round-off: a crack came out vertical or
  horizontal cell by cell. Two principal stresses within the 0.01 MPa trigger floor now tie. Of the
  pair, the axis nearest the vertical is the more compressive one (the free surface makes the
  vertical principal, Anderson 1951), so the crack is the vertical plane through σ1, the plane
  `DikePlane` takes for the same tie. A horizontal pair goes by the direction away from the largest
  source (a radial crack), else along x. A rule, flagged. The broken-cell tensile branch uses it too.
- **Opening failures move the ground as a point tensile crack** (Okada 1985 eq. 25, tensile terms;
  `Okada85.pointTensile`, `Deformation.tensile`), not as a Mogi source. Over a vertical crack the
  ground sinks between raised flanks; over a horizontal one it rises twice as much as Mogi gives.
- **Lava is three layers.** Top clinker and base rubble (a sixth of the thickness each) and the
  interior between, which now counts its cooling joints (1e-8 m/s, the low end of Freeze &
  Cherry's fractured igneous rock, flagged). The column is read layer by layer, so rain goes in
  through the clinker: a known flow took in about 5 cm a year before, now all of it, as young
  flows do. `LAVA_H_K` and `LAVA_V_K` are what the layers sum to.
- **Breccia stops 2 km below the vent** (`GroundStructure.BRECCIA_DEPTH_M`: maar-diatreme roots,
  Lorenz 1986; White & Ross 2011, verify). A conduit from a deep body no longer leaves a 1e-4 m/s
  pipe down to the magma. No decay with depth inside the span (flagged).
- **A dike's blade along its strike** is one span, `Dike.alongMinM` to `alongMaxM` (−breadth/2 to
  breadth/2 + lateral), for its cells, its dam, its stress sheet, its ground and the main-vent test
  at arrival. The dam, the stress sheet and the ground were centred on the base–tip line and so
  sat lateral/2 behind the rock.
- **Slip and opening are kept apart** in `stress.cells` (version 3): `shearSlipM` and `openingM`.
  The aperture is slip × tan 5° plus the opening while the plane gapes, whatever failed last.
- **Quakes do not push out other events.** A full queue drops its oldest quake; a collapse, a
  breakout, an eruption or the end of a sprint stays.
- **A NaN margin never enters the trigger heap.** Cells tracked by a shed load have no margin until
  tested; they are left out of the heap, which a NaN at its root used to stop.
- **The stress field keeps its state when the vent's chunk is read again.** `CrustColumn` compares
  by value, and `Plumbing.observed` keeps the old column when the rock is the same. A new
  `Seismicity` gets the bodies at once (`Seismicity.sources`), so a dike asking for a plane in the
  same step sees the reservoirs and the other dikes.
- **Bounded passes.** The tests, the pore-pressure charge (resumable, per patch, in the order they
  stepped) and a lap over the tracked cells' shapes (resumable, after the tests) run within the
  budget. The heap is rebuilt from the cells' levels once stale entries are three in four, without
  the shapes. `byPatch` holds each key once. Walks are bounded too (2026-12-12): a walk is queued
  with its geometry and strength and goes on cube by cube from an explicit stack, in the order the
  recursion had. While a walk is left, no cell is tested and the heap charges nothing; they wait
  for the walks. Left: the tracked set is not pruned; it grows with the volcano's life.
- **Quake rate over long steps.** A step's failures count as spread over it:
  n (1 − e^(−x)) / x with x = dt / day. Steady failures now give the same rate in a sprint as in
  real time. A sprint's failures no longer set the felt-quake flag of the next poll.
- **One shake per player.** Paper (`VolcanoTremor`) and Fabric (`FabricTremor`) keep one shake per
  player; a quake felt during it raises its power to the larger and its length to the longer. On
  Folia the shake runs on the player's own scheduler.
- **Fractures reach patches made or read later.** A water patch that is made, or read from disk,
  where failed cells are stored queues its cells for projection. The queue is not saved, so this
  is also what a restart relies on.
- **Docs.** The changelog no longer names `unrest.backgroundQuakes`; `site.stressAzimuthRad` is
  named instead of a `plumbing.stressAzimuth` setting that never existed; the stress patch size
  and `MAX_FRONT_STEPS` are in 2.12.

Owner questions from the review, decided on 2026-12-12 (below): rock-mass strength (finding 1) and
the size of the stress patch (finding 19).

### Owner decisions of 2026-12-12 on the review

**Rock strength: the rock mass, not a laboratory sample.** The crust breaks with field strength.
`RockTable` derives the rock mass's tensile strength and cohesion from the intact rock with the
generalised Hoek–Brown criterion and GSI (Hoek & Brown 1997; Hoek, Carranza-Torres & Corkum 2002):

- m_b = m_i e^((GSI − 100)/28), s = e^((GSI − 100)/9), a from GSI, D = 0 (undisturbed ground).
- T = s σ_ci / m_b, where the envelope meets the tensile axis.
- c = the envelope's shear strength at zero normal stress (Balmer 1952), the intercept the
  Mohr–Coulomb line of `stress.friction` starts from.
- Damage and alteration reduce both, as before.

σ_ci, m_i and GSI are per kind, with sources, in the thresholds table. The hard rocks come out at
T 0.5–1.9 MPa and c 2–6 MPa.

**Stress area: sized from the deepest body.** A uniform load q outside a circle of radius R gives
q d³/(R² + d²)^(3/2) at depth d under its centre (Boussinesq's circular load). So relief outside R
leaves out the share (1 + (R/d)²)^(−3/2) of its own load there, and R = d √(share^(−2/3) − 1).
At 5 % that is R = 2.52 d. The patch's half-width is the largest, over the bodies, of the body's
horizontal reach from the site plus 2.52 × the depth of its lowest point.

### Decisions as built

- **`RockTable`:** `tensileStrengthPa` and `cohesionPa` are the rock mass's; `intactTensileStrengthPa`
  keeps the laboratory value. `CrustColumn.cohesionPa` is new.
- **Who uses which:**
  - The rock mass: `Failure` (now given c and T apart), `Seismicity` (also the crack a dike tip
    opens), the hydrothermal cap.
  - Intact: the thin-wall check of `BlockExpression`. A septum of a few blocks is thinner than the
    joint spacing.
  - Intact, a deviation: dike nucleation (2T), a dike's path and a manual dike's opening, in the
    live model and the coarse sprint (`CrustColumn.intactTensileStrengthPa`). Tried with the rock
    mass first: the source then ruptures at 2T = 1.6–2.2 MPa, each dike carries a small pulse,
    and the pulses stall and freeze. The fast-fed site of `ForecastTest` (3 m³/s) first erupted
    after about 1500 y instead of 1.15 y, the default site after about 2500–3900 y instead of
    67 y. The cause is in the dike model: a dike takes only its rupture's pulse and is not fed
    on by the reservoir while it rises. Owner decision (2026-12-12): keep dikes on the intact
    strength. A dike tip breaks rock at the scale of its process zone, smaller than the joint
    spacing, so the intact value is the right one there. Feeding dikes from the reservoir while
    they rise is not planned.
  - Loose kinds (scoria, ash, sulfur, argillic, gravel, sand, soil, clay) keep their row, with
    Griffith's c = 2T. Hoek–Brown is for rock.
  - Scoria is treated as loose, a deviation. As breccia (GSI 40) it got T = 0.01 MPa, and the
    whole scoria ground of `GeoRig` failed cell by cell until `DikeFeaturesTest` ran out of memory.
    Its row's 1 MPa is high for a loose deposit (flagged). Hyaloclastite (0.01 MPa) and tuff
    (0.1 MPa) keep Hoek–Brown; a large mass of them may do the same (see "Left").
- **The load patch** (`StressField`): the 32 × 32 inner cells of 16 blocks, then rings. Each ring
  doubles the half-width and has 192 cells a quarter of its inner half-width wide. One ground
  sample at the middle of each ring cell. A lumped cell of side L at distance R is off by about
  (L/R)², at most 6 % of its own term. Loads within two of their own sides of a point are split
  4 × 4, as before.
- **The reference surface** is the area-weighted mean of all the cells.
- **`Plumbing`** counts the rings each step from the bodies (`ringsFor`). The count only grows
  while the plumbing lives; a new count makes the `Seismicity` again (all margins unknown). The
  source sets the size from the start, so this is rare.
- **Budget:** the patch is read once, when the `Seismicity` is made: about 2 ms for 9 rings at 1 m
  blocks. Each tensor costs more, and the clock-based `StepBudget` already counts it.
  `StressBenchmark`:
  - 32 × 32 cells: 33 µs a tensor;
  - 10 m blocks, body 6 km down: 3 rings, 1600 loads, 20 km, 47 µs;
  - 1 m blocks, source 10 km down: 7 rings, 2368 loads, 33 km, 61 µs;
  - 1 m blocks, 30 km down: 9 rings, 2752 loads, 131 km, 69 µs.

Tests:

- `RockMassTest`:
  - the hard rocks' T and c are in range, far below a lab sample;
  - at GSI 100 the cohesion equals Hoek's (1983) closed-form envelope;
  - first shear failures over a body 1 km down drop 4.3–5.4 MPa;
  - a swarm of three rising dikes: M 0.3 to 2.0, median 1.3.
- `StressPatchTest`:
  - the 5 % share, summed on the field's own Boussinesq kernel;
  - ring counts and the ring cells' geometry;
  - coarse rings against fine cells within 6 %.

Other tests: `FailureTest` and `SeismicityLoadTest` pass the cohesion apart (2T where they test
the Griffith case); `BlockExpressionTest` reads the intact strength for the septum.

Tests changed because the weaker rock breaks more:

- `PermeabilityTest`, dike trace: the test dike (about 7 MPa) breaks the rock for about its own
  length around it. The trace is still where most is broken: about one order of magnitude more
  transmissive than the ground beside it, before and after the dike freezes. The test now checks
  that contrast instead of counting broken columns, and reads the crack direction on the trace only.
- `PermeabilityTest`, ring: the body is pressed to 2–14 MPa instead of 10–70 MPa. The roof breaks
  too now, so the rim is ahead of the centre by about 0.1 in log10 instead of 0.3.
- `DikePathTest`: the dike also breaks the shallow ground around it, and the host's event queue
  (256) drops the oldest quakes of the step. The test checks every opening only when nothing was
  dropped, else that the newest are there.
- `PlumbingChamberTest`: under the strong supply the body holds 6e5 m³ in 12 cells instead of
  2.3e6 m³ in 27. Sills and dikes break more rock around them, and later dikes follow the
  near-horizontal planes there sideways (`DikePlane`, Delaney et al. 1986), so less magma gathers.
  The test now asks for more than 3e5 m³ in at least 8 cells. The weak supply still forms nothing.
  (Those bodies were dike-sampling artefacts; see "Dike cells" under step 3.)

Left:

- Dikes on the intact strength: decided, kept (owner, 2026-12-12).
- Weak Hoek–Brown rocks: hyaloclastite 0.01 MPa, tuff 0.1 MPa, sediment 0.12 MPa. A large mass
  of them may fail cell by cell and fill memory as scoria did; nothing bounds the growth of
  `stress.cells` yet.
- A dike that takes a near-horizontal failed plane walks up it as a gentle ramp. It does not open
  a sill there. That spreads the magma of `PlumbingChamberTest` sideways.
- Ring cells take one ground sample each; rough ground kilometres wide aliases.
- A new ring count re-walks every body; the count never shrinks while the plumbing lives.

Tests added: `FailureTest.aTieOfSigma2AndSigma3IsNotBrokenByRoundOff`, `Okada85Test` (tensile
point source against a small Okada 1992 rectangle; subsidence over a vertical crack),
`PermeabilityTest` (clinker takes the rain; slip and opening apart; a patch made later projects
the fractures), `PlumbingEventsTest` (quakes do not evict, rate independent of the step, a lateral
dike's middle, crust equality).

## Step 5: seal, alteration, hydrothermal explosions

- **Seal.**
  - Silica dropped where the fluid cools or boils, by quartz solubility (Fournier & Potter 1982;
    Fournier 1985). It needs per-pass accumulators in `Hydrothermal`: boiled mass and condensed
    steam over the patch's real dt (`ore-genesis.md` already expects these).
  - Sulfur deposited by the gas field counts too.
  - `seal = deposited volume / fracture pore volume`, at most 1. New damage reopens it.
- **Alteration.**
  - From the stored `acidDose`: `alteration = 1 − exp(−dose / D)`. D is a calibration from
    feldspar dissolution rates (Palandri & Kharaka 2004, verify). Flag it.
  - Altered ground is tight (clay K, Freeze & Cherry 1979) and weak. It lowers cohesion and
    tensile strength in step 1's test. Keep the per-column weakness for the products stage's
    flank collapse.
  - Blocks: add the palette kind ARGILLIC (vanilla `clay`, white and light gray `terracotta`;
    mod `typhon:argillic`) and an alteration op that writes it through `AlterationTable`. Paper
    places only vanilla blocks.
- **Hydrothermal explosion.**
  - Where a sealed cap holds boiling water: the saturation pressure of the shallow temperature,
    less the hydrostatic pressure, against the cap's weight plus its tensile strength.
  - Over that, the cap goes: a steam-blast crater and rim written directly (until the products
    stage has ejecta), a `PlumbingEvent`, damage that reopens the ground. Browne & Lawless (2001)
    for the mechanism and crater sizes.
  - Decided by pressure against load; no roll.
- **Ore-genesis fluid path: deferred.** No fluid-path code exists yet (wall-rock ore is not
  built, `ore-genesis.md` "Writing ore blocks"). Building it is the porphyry and epithermal work,
  not a hook. Owner decision (2026-12-12, that note's question 8): porphyry and epithermal ore
  come after the products stage, built on the seal ledger and `stress.cells`.
  - S8 leaves the hooks that work needs: the deposited-mass ledger behind `seal`, and the failure
    plane per cell in `stress.cells`.
- **Tests:**
  - a sealed boiling cell explodes at the analytic pressure and not below;
  - sealing moves a fumarole to the next open path;
  - a dike pulse under a wet slope makes features along its trace that retire in order (geysers,
    then springs, then fumaroles) after the sheet freezes.

### Step 5 as built

The water cells keep a mineral ledger per column, saved with the patch (`water.columns`
version 3): silica mass, the mean and variance of the elevation it dropped at, the pore volume of
its span, the fracture pores, and how deep acid altered the ground.

#### Seal

- `heat.QuartzSolubility` is the Fournier & Potter (1982) curve, held at its 330 °C value above.
- Each `Hydrothermal` pass drops silica where water cools or boils, at equilibrium: what it held
  over the solubility of the cell it enters, and all of what boiled away. This covers rising,
  sinking and sideways flow. A sideways face into the next column books the drop there; into the
  next chunk, on this chunk's side.
- The pass reports per column: steam, boiled and condensed mass, silica and its moments, pores
  and the blast margin (`Hydrothermal.Report`). These are the accumulators `ore-genesis.md`
  expects.
- `Groundwater.reseal`: the seal span is mean ± √3 σ of the dropped silica (one even layer). The
  seal is `(silica / 2650 + sulfur / 2070) / pores`, at most 1. Sulfur comes from the gas field
  (`Groundwater.Gas`).
- The seal acts only over its span: `GroundStructure.sealAt`. New fracture pores
  (`Groundwater.project`) add to the pores and so reopen the seal.
- Steam held under a sealed cell goes sideways to the neighbour that lets it up best
  (`Hydrothermal.aside`), so a fumarole moves to the next open path.

#### Alteration

- `alteration = 1 − exp(−dose / 1e10 ppm·s)` from the gas field's acid dose, from the surface down
  to the deepest water table seen (`Groundwater.ALTERATION_DOSE_PPM_S`, a flagged calibration).
- Altered ground mixes clay K (1e-9 m/s) with the rock's by the geometric mean,
  `k^(1−a) · K_clay^a`, in every direction (`GroundStructure.altered`). Clay spread through rock is
  not a layer; in series (harmonic), 1 % of clay made scoria a cap and overheated `GeothermalTest`.
- `Seismicity.weakness` scales tensile strength (and cohesion 2T) by `1 − alteration`. A column whose
  alteration moved is tested again inside the budget. `Plumbing.weakened(x, z)` keeps the
  per-column weakness for flank collapse.
- Palette kind ARGILLIC: vanilla `white_terracotta`, mod `typhon:argillic`. The op ARGILLIZE turns
  igneous rock, tuff, hyaloclastite, ash, hornfels, `stone` and `deepslate` into it. `Geothermal`
  writes it on the floor block where alteration is ½ or more.

#### Hydrothermal explosion

- `Hydrothermal.blast`, only under a whole seal: a cell under the seal and the table pushes with
  `max(hydrostatic, P_sat(T))` against the air, the rock and pore water over it, and the tensile
  strength of the cap's base, less alteration. This is the plan's `P_sat − P_h` against
  `(σ_v − P_h) + T`. No roll.
- At margin ≥ 0, `Groundwater.explode` resets the seal, puts breccia down to the focus, and emits
  `Groundwater.Explosion`. `Geothermal.crater` digs a cone with 35° walls (radius = depth /
  tan 35°) and lays the dug volume as an argillic apron from one to two radii, over rounds within
  the budget. `PlumbingEvent.HydrothermalExplosion` goes to the volcano there. Both hosts report it.

#### Deviations

- Pores counted are the rock's over the span plus the fractures', not only the fracture pore
  volume: a column with no fractures would otherwise seal at the first gram.
- The seal span is the silica's mass moments, not the union of drop cells: the union reached far
  below where the mass was.
- Steam routing aside a seal (`aside`) is new; the plan's fumarole test needs it. It looks only at
  neighbours in the same chunk.
- ARGILLIC has one stand-in (`white_terracotta`); placement is by kind only, so the stained and
  `clay` variants wait.
- `SubsurfaceWaterGasTest` reads its scrub length before injecting SO2, and compares the inspect
  sample with the current steam flux. Acid alteration wakes the water for passes of a few seconds,
  and a short pass right after a long one boils little (boiling comes in pulses; the operator's
  `boilingM` and flux depend on the pass length). Not changed here.
- The dike test uses line heat sources under a scoria slope, not a plumbing dike, so it does not
  depend on step 3's stress run.
- The ore-genesis fluid path stays deferred, as planned: after the products stage (owner,
  2026-12-12). The ledger and the per-cell failure plane are its hooks.

#### Tests

- `heat.SealTest`: the quartz curve; boiling drops silica that starts to seal; a seal sends steam
  to the next open path; a sealed boiling cell explodes at the analytic pressure (±1 °C) and not
  below.
- `water.PermeabilityTest`: acid turns the ground over the table to tight, weak clay; the ledger
  round-trips the save.
- `express.AlterationTableTest`: argillic rule. `geo.CraterTest`: the cone and apron.
- `geo.DikeFeaturesTest` (about 3 minutes): 17 line sources along a trace for 40 days. More
  features form on the trace than off it, and after the heat goes they retire geysers first, then
  springs, then fumaroles. The spatial result is weak (3 on against 2 off), and springs and
  fumaroles retire the same day.

## Step 6: coarse sprint and the energy test

- **Energy test first,** on the exact model (`PlumbingRig`). The supplied enthalpy equals the
  held, erupted and frozen enthalpy plus the heat delivered to the heat field. This uses
  `MagmaBudget` ENTHALPY and the `HeatBudget` entries the plumbing feeds.
- **Reduced model,** a new class beside `Plumbing`, stepped by events:
  - The clock jumps by the repose `V_s β_s ΔP_c / Q` between source ruptures.
  - Each pulse in closed form: the arrest level from the crust column (neutral buoyancy, tip
    toughness, freezing length), using `DikeMechanics`. Sill radius from `closedRadius`
    (`Plumbing.java:1552`).
  - Heat on a 1D column per site, sill stacking as in Annen et al. (2006). Lateral loss
    analytic, through `field/CylinderConduction`.
  - The body is lumped: volume, enthalpy, composition, crystals, gas. It grows by pulses and
    wall melting.
  - Eruptions inside the sprint come from the lumped pressure balance (the `Decline` closed
    form). They are counted and recorded as `agedEruptions`.
- **Write-back, once at the end:**
  - the body as an ellipsoid of cells at its depth, and the aureole from the 1D profile;
  - frozen sheets as plutonic rock;
  - budgets booked so the energy test still closes;
  - the ore hooks at the freeze events (`ore-genesis.md` line 413);
  - dike traces as damage in `stress.cells`, so a pre-aged site has its faults.
- **Commands:**
  - `sprint <years> [through] [exact]`. Coarse is the default; `exact` is today's model.
  - The reply says "coarse" and gives the tolerances.
  - `/typhon sprint` uses coarse.
- **`SprintBenchmark`.** Target: 10 000 years of the default site in under 10 s of wall time.
- **Acceptance test** against `exact`, a few hundred years of the default site:
  - reservoir volume and depth within a factor of 2;
  - mean temperature within 100 K;
  - eruption count within ±1 or 30 %.

### Step 6 as built

#### Energy test

- `EnergyBooks` (used by the `PlumbingEnergy*Test` classes) closes `in = out + held + field + rock` on the rig:
  - in: supplied, manual and hold input (enthalpy from 0 °C by the field's law);
  - out: erupted, hold output, breached, removed;
  - held: the source, the sheets, the cavity flows, each owned reservoir's excess and `pendingJ`,
    and a coarse excess not yet placed;
  - field: the heat field's `sourceJ + rejectedJ − takenJ`. `materialJ` is the field's own
    relabel and is left out;
  - rock: two new `MagmaBudget` rows. DISPLACED is the rock intruded magma pushed aside, at the
    cell's temperature. REFILLED is rock at the background closing in where magma left.
- It closes to about 1e-9 on the default site, a sill site and an eruption site, and after a coarse
  sprint. The test allows 1e-5.
- Leaks the test found and fixed in the exact model:
  - `cool()` read its weights after giving heat, so they did not sum to one;
  - a dike that fed a sill or a body handed on its supply's enthalpy, not the flushed mix;
  - the re-heat of an erupting dike and the conduit's wall heat were not booked;
  - convective mixing skipped cells within 0.05 K of the pool's mean, which made or lost heat.
    `ReservoirFinder.refresh` still skips them (a write keeps a section awake), but gives their
    share to the cells it writes;
  - a pool's elastic excess is held at the pool's enthalpy: a refresh that moves it books the
    difference into `pendingJ`, and so does a roof that fills a deficit;
  - `MagmaCells.remove` kept the heat of the last removal when it removed nothing.
- Exact fix found on the way: a dike that reached the surface was cooled before its conduit
  stepped, so the exact sprint froze it and recorded no eruption (`stepDike`).

#### Coarse model

- `plumbing.CoarseSprint`. The clock jumps from one source rupture to the next.
- Heat is on an axisymmetric column: up to 24 rings of the world's own cell columns, and the
  world's cell layers, with the field's laws. The base is held at the supply's temperature over
  the source. The loss past the outer ring is `CylinderConduction`.
- Magma stacks, melts rock (assimilation as `evolve`) and freezes by the cells' rules.
- The column's rock, where the field holds no section, is the rock the field would give a section
  it makes there (`HeatField.assumedMaterial`), not the site's crust column. The column is written
  back into the field, and the exact model melts the field's rock. The crust column is still what
  the dikes rise through.
- The body is the column's molten cells under lock-up, with the cells' hysteresis. Its pressure
  is a `Reservoir`'s state equation over the excess. It creeps into its roof and sends dikes at
  its limit.
- A convecting body (`ReservoirFinder.convects`, the cells' Rayleigh test) is one pool, as in
  `ReservoirFinder.refresh`: its cells take the temperature that holds their enthalpy, each by its
  own law, and the pool's composition. The mix makes no heat.
- Pulses are walked up the column a layer at a time with `DikeMechanics`, as `stepDike` does. A
  dike stops by toughness, neutral buoyancy or freezing, joins the body, or erupts. A stopped dike
  opens a sill where `Plumbing.settle` would, sized by `closedRadius`, or freezes as a blade.
- A dike that joins the body keeps the supply flowing into it while the column's base stays above
  the supply's solidus.
- Eruptions: `Decline` from the feed's pressure, style by `EruptionClassifier`, recorded as
  `agedEruptions`. Not through: the sprint stops before the dike, with the source at its limit,
  and the live model sends that dike.

#### Write-back

- Cell by cell within the budget: each cell gets its ring's magma (molten, and frozen as magma
  under its solidus, which the cells then freeze), its ring's composition, and its ring's
  temperature by its own material (fixed in the review of steps 5 to 8).
- The books take the coarse budget. The column's own losses are booked as the field's `deepJ`.
- The excess of the body goes into the largest reservoir once the cells are labelled.
- The dikes' trace is opened in `stress.cells`, on the site's axis in the regional strike.
- Ore hooks: frozen magma is written as magma under its solidus, so the cells' own freeze runs on
  it after the write-back.
- The column is read within the budget too: the rings are laid out a row at a time, then the
  heat and magma sections near the site are read one at a time (`CoarseSprint.prepare`). The
  averages, the start energy, the bodies' excess and the body's cells are taken in the call that
  reads the last section. The forecast's model reads the same way, so the forecast is dated from
  when the read ended.
- The write-back is never forced. A save while the model runs gives the bodies back the excess it
  took; after a load the sprint starts again. A save during the write-back saves the column and
  the cursor that writes the rest (`sprint.writing` in the plumbing's JSON); after a load the
  write-back goes on. Cancelling, a new sprint or a freeze during the write-back lets it finish
  within the budget first: the sprint ends then, and the new sprint or the freeze runs then. A
  volcano deleted during it finishes its write-back in `PlumbingWorld` before it lets its bodies
  go.

#### Commands

- `/volcano <v> sprint <years> [through] [exact]`: coarse unless `exact`. The reply says which,
  and gives the tolerances. `sprint status` says "coarse" or the exact pace.
- `/typhon sprint` and Gaia's site age use coarse.

#### Results

Default site (1e10 m³ source, 0.05 m³/s), with the footprint's sections made from the start (see
"Footprint sections" below):

| Model | Years | Body volume | Roof depth | Mean temperature | Eruptions | Wall time |
|---|---|---|---|---|---|---|
| exact | 300 | 1.22e8 m³ | 5050 m | 1065 °C | 4 | about 2 min |
| coarse | 300 | 1.29e8 m³ | 5050 m | 1066 °C | 4 | under 1 s |
| exact | 600 | 2.54e8 m³ | 4970 m | 1044 °C | 8 | about 5 min |
| coarse | 600 | 2.30e8 m³ | 4970 m | 1074 °C | 8 | under 1 s |

`SprintBenchmark`, 10 000 y of the default site: about 5 s for the model and 0.2–0.5 s for the
write-back (target 10 s). About 780 pulses and 370 eruptions. The books close to 1e-9 (volume)
and 1e-13 (energy).

After the fix of the 600 y gap (2026-12-14), on the same busy desktop, one run each:

| Version | Model | Write-back | Total | Pulses | Eruptions |
|---|---|---|---|---|---|
| before | 9.4 s | 0.9 s | 10.2 s | 784 | 372 |
| the field's rock only | 10.4 s | 1.0 s | 11.3 s | 1224 | 469 |
| and the pool mixed | 15.6 s | 1.3 s | 16.9 s | 1254 | 356 |

The target of 10 s is missed. The mix costs most: each column step works out the enthalpy and
crystals of every cell of the body, which grows large over 10 000 y.

Later the same day the target was met again (7.3 s alone, same pulses and eruptions). Most of the
time went to inverting the enthalpy (`PhaseModel.temperatureC`). The heat field now keeps each
material's solidus, liquidus and melt-curve exponent. Newton takes one `pow` per iteration and
starts at `min(1, h / L)`, which is never below the root.

#### Deviations

- The column is r–z, not 1D: a 1D column cannot hold the footprint's lateral spread.
- The body is the column's molten cells, not a separate lumped store. Its volume, enthalpy and
  composition are theirs.
- The acceptance test ran 600 y at first: the exact model heated the source's footprint only in
  heat sections that already existed, so its body melted late (volume ratio 2.3 to 2.7 at 300 y).
  Decided by the owner on 2026-12-12: the field makes sections over the whole footprint. Built
  below; the test now runs 300 y.
- Gap found in review (2026-12-14), now closed: at 600 y the coarse body was 0.41 of the exact
  one (1.04e8 against 2.54e8 m³) and had stopped growing after 300 y. Before the footprint
  sections the exact model was late and met the coarse one at 600 y by chance.
  - Cause: the coarse column took the rock of cells the field had not made yet from the site's
    crust column (`DENSE_ROCK` at the base, solidus 879 °C). The field makes those cells as its
    generic crust (`ROCK`, solidus 781 °C) until a read of the world says otherwise. The exact
    body melted the `ROCK` over it from about 300 y on (0.30 melt at 818 °C in the second
    layer). The coarse one could not melt its `DENSE_ROCK` at the 850–950 °C its roof reached.
    The rig's field never reads blocks; on a server both take the world's rock where the field
    has read it.
  - The books showed it: the same heat in both (field 4.75e18 J, column 4.86e18 J at 600 y), but
    3.19e8 m³ assimilated in the exact model against 1.43e8 m³ in the coarse one.
  - Fix: the column takes the field's assumed rock. The coarse body also mixes as one pool when
    it convects, as the exact one does; before, each of its cells kept its own temperature.
  - The test runs 600 y again with its old tolerances: volume 0.91, same roof, 30 K, 8 and 8
    eruptions. A second class checks 300 y.
- Not in the coarse model: reservoir kinetics (outgassing, crystal settling, segregation), cavity
  flows, lateral dikes, dike planes from the stress field. Gas is not booked during a coarse
  sprint.
- Gaia sprints are coarse by default now.
- `geo.DikeFeaturesTest`: with mixing that makes no heat, the shallow bodies of its rig keep
  their heat longer. Springs then outlast fumaroles by one day (307 against 306). The test now
  takes one sampled day as "together"; step 5 already found that the two retire the same day.

#### Tests

- `PlumbingEnergy{Dikes,Sills,Eruptions,Coarse}Test`: the default site, a sill site, an eruption site, and a coarse sprint
  followed by the exact model.
- `CoarseSprintAcceptanceTest`: the 600 y acceptance against exact. `CoarseSprintEarlyAcceptanceTest`:
  the same at 300 y (its own class, so the two runs go to separate forks). `CoarseSprintTest`: a
  sprint that is not through stops at the first eruption and the live model sends it; saves never
  hold half a sprint.
- `SprintBenchmark` (tag `benchmark`).
- `ReservoirHeatTest`: after a recharge the refresh leaves pending only what the excess took up as
  the pool warmed.
- `CommandTreeTest`: coarse is the default; `through exact` and `exact` alone parse.
- `HeatFieldTest.theWholeFootprintConductsFromTheStartAndItsSectionsAreMadeWithinTheBudget`: a
  pass under a small budget of units takes several steps, makes exactly the sections with a held
  cell, and they warm and stay; the books close.

#### Footprint sections

Owner decision of 2026-12-12: the exact model gives heat sections to the whole footprint of the
source, coarse first, refined where needed, within the tick budget.

What is built:

- `HeatField.Bottom.footprints` gives the discs where the base is held. `PlumbingWorld` gives one
  per supplied volcano, the disc `Plumbing.overSource` tests.
- `HeatField.cover` makes the bottom row of sections over every disc, in the domain's cells. Only a
  section column with a cell centre inside the disc gets one, the same test the step's boundary
  makes. The rows above are made by the halo as the heat rises.
- It runs within the step's budget, a section column at a time, with a cursor. A pass starts when
  the discs change. A section whose region is on disk is read first; the pass waits for it.
- A section whose base is held counts as fed, so it is never relaxed away. Before this, a new
  bottom section with nothing in it yet could be settled after its first step.
- Energy: nothing new is booked. The base's heat enters as `sourceConductedJ` when a section
  conducts it, as before. A section still pending has not started to conduct, so nothing is owed
  to it. At the default site the pass ends within a few steps.

Coarse first is not built. One domain has one cell shift, and the sections' users take their
cells from the heat section: the magma cells, the reservoir finder (which does not join cells of
another shift), the water and the gas. Dikes leave from the bottom row, so magma cells are made
there often. Faces between two shifts are already exchanged (between domains). Refinement would
need:

- a second domain per volcano at shift 4, for the footprint's interior;
- coarse only where the whole cell lies inside the disc: the base is uniform there, so a coarse
  cell forces no sideways gradient. No constant is needed for that;
- a split when anything other than conduction touches the section (claim, heat added, a material,
  magma): each child cell takes the coarse cell's enthalpy per m³, so the energy is the same, and
  its own material and background;
- the halo above a coarse section in the same domain while it stays inside the disc.

Memory and cost at the default site (40 m cells, 256 per section):

- 248 sections over the footprint (radius 1337 m), about 4 KB each with their peak temperatures:
  about 1 MB.
- 419 heat sections in memory at the end of the exact 300 y run.
- The acceptance test (exact 300 y and coarse) took 117 s before and 138 s after, alone on one
  machine. `:core:test` stays within its 11–20 min.
- Refinement starts to matter for a large source: 1e13 m³ (radius 13 km) gives about 22 000
  sections, about 90 MB.

Refinement is still deferred after products P21: no caldera test needs a source that large.

## Step 7: forecast, inspect stress layer, default intensity

- **Command.**
  - `/volcano <v> forecast [vent]`, permission `typhon.volcano.forecast`, any mode.
  - `Reports.forecast` runs the reduced model of step 6 on a copy of the state. Nothing in the
    world changes.
- **Not erupting:**
  - time to the next rupture;
  - the vent or flank it reaches, by step 3's path rule run on the copy;
  - the style and size from `Conduit.solve` and `EruptionClassifier` on the body's present magma;
  - or why it will not erupt: no supply, body locked up, pressure falling.
- **Erupting:**
  - remaining time and volume;
  - the phase sequence along the decline;
  - peak column height;
  - lava length, cooling-limited by the Graetz number (Pinkerton & Wilson 1994; the existing
    `conduit.criticalGraetz`; verify the form);
  - what ends it.
- **Ranges.** Every figure is a range. Its width comes from the acceptance tolerances of step 6,
  so the range says how good the reduced model is. The reply says it is an estimate.
- **Stressed zones.** The cells with the smallest margins from step 2, grouped and named by
  compass sector and depth ("north flank, 0.8 of strength"). The three closest, a display
  choice.
- **Inspect.**
  - New layer `STRESS`: value = load over strength; line = plane, slip, damage.
  - The `MAGMA` line gains the one-line forecast.
  - The layer ordinal is on the wire, so `VisualProtocol.VERSION` goes up. Fabric gets the
    overlay ramp.
- **Web.** The forecast reply puts its figures as data; `CommandService.Run` already returns
  that `Struct`, so the web gets it with no new RPC. The stress layer is not sent to the web: the
  remote module has no place for field data, and adding one would grow the scaffold.
- **`StyleSolver` default intensity.** When no intensity is given, aim at the geometric middle
  of the style's observed mass-rate range, from a sourced table (Mastin et al. 2009; Carey &
  Sigurdsson 1989; Houghton & Gonnermann 2008; Sherrod et al. 2008 for domes; verify each row).
  This replaces "deepest inside the region".
- **Tests:**
  - on the step 6 cases the live run ends inside the forecast range;
  - the forecast leaves the state unchanged;
  - the inspect stress sample matches `StressField`;
  - the command table is in sync (`CommandsDoc`).

### Step 7 as built

#### Forecast

- `plumbing.Forecast`, made by `Forecast.of(plumbing, vent)` under the world lock.
- Erupting: each erupting conduit's `Decline` from its pressure, capacity and recharge (supply for the
  source, held recharge for a reservoir):
  - time and volume left;
  - the styles at the decline's own samples, with the time each begins;
  - the highest column on the way;
  - lava length (below);
  - what ends it: the pressure spent, the conduit freezing (the flow below the end is too slow), a
    recharge that keeps up, a guided steady or repeating target, a manual hold.
- Not erupting: `CoarseSprint` on the live state, not through, up to `HORIZON_YEARS`. Since the
  review of steps 5 to 8 it runs over the plumbing's steps and takes nothing from the bodies. When it stops at a dike that reaches the surface it now records that eruption's
  conduit, magma, start pressure, volume (its `Decline`) and steady output. The forecast gives:
  - the time to it and to the first rupture;
  - the style, volume and column;
  - where: `Plumbing.path` walks the dike from its base on the stress field by `stepDike`'s rule
    (σ3 plane or a failed plane, up the dip, turned flat below 45°), then main vent within 24
    blocks, else a flank vent by compass and distance.
- No eruption: no supply, pressure falling (an excess and no supply), locked up (the source cannot
  drain, or every body is past lock-up), held (mode or hold), beyond the horizon, or a sprint under
  way.
- Ranges: volumes and times × or ÷ 2 (step 6's volume factor), columns × or ÷ 2^0.241 (Mastin et al.
  2009). Lava length at Q/2, Q and 2Q.
- Lava length: L = u d_e² / (κ Gz_c), Gz_c = 300 (Pinkerton & Wilson 1994), a channel as wide as the
  vent, depth from Jeffreys' sheet speed, slope the steepest drop over 16 blocks.
- Stressed zones: the 64 tracked cells with the smallest margins (`Seismicity.closest`), load over
  strength worked out now (`Seismicity.load`), grouped by flank, the three highest shown.
- Command `/volcano <v> forecast [vent]`, permission `typhon.volcano.forecast`. The reply's data holds
  every figure as `{low, mid, high}`; the web gets it through `CommandService.Run`.

#### Coarse model: stalled dikes

The forecast test found that the coarse model missed the first eruption of a fast-fed site
(dense rock, 3 m³/s): it said 1100 y, the exact model 1.15 y. The source's first dike stopped 250 m
down when its feed ran out; `Plumbing` keeps such a dike STALLED_MOLTEN and the supply pushes it on
within days. The coarse model froze it.

Now a source dike that stops without a sill waits (`CoarseSprint.Stall`): it goes on once the supply
has brought the source to the toughness criterion and holds the magma for the next cell layer,
unless it freezes first. A new source rupture freezes a waiting dike; the end of a sprint writes it
back as magma of its blade. Results of step 6 are unchanged (default site 600 y, energy books).

#### Inspect

- Layer `STRESS`: value = load over strength (`Failure.loadRatio`; a failed cell by friction alone,
  1 for an open crack). Line: plane, then slip, opening and damage, or "intact". Overlay: one sample
  per stress cell, ramp 0 to 1.
- The `MAGMA` line ends with the forecast. `Plumbing.forecast()` keeps it until the mode, supply,
  holds, a sprint, conduits, dikes or bodies change, or the window passes.
- New slots 30 to 38 (stress and forecast); `VisualProtocol.VERSION` is 4. Fabric draws the lines
  from core, so it shows both with no Fabric change. The mod still has no overlay renderer.
- Pins sample the stress layer too.

#### StyleSolver

- With no intensity the solver aims at the style's observed mass-rate range
  (`StyleSolver.observedMassRateKgPerS`, centred on its geometric middle). The decades outside the
  range are taken off the score; inside it the configuration deepest in the style wins. A
  configuration is never refused for it.
- Repeating guided eruptions: the old fixed-point loop for capacity and recharge could give NaN
  (the recharge passed the decline's end flow), and the eruption then never started. The capacity
  is now found by bisection: the decline's length grows from 0 without bound as the recharge nears
  the end flow, so one capacity always fits.

#### Deviations

- Lava length does not use `conduit.criticalGraetz`. That is the conduit's value (10); Pinkerton &
  Wilson found about 300 for open lava channels.
- Width closure: a Hulme yield-strength thickness was tried first. For hot basalt it gives sheets
  centimetres thick and 100 km wide, so the width is the vent's diameter instead (flagged).
- The path keeps the body's overpressure all the way up (flagged; it only matters for failed planes).
- Coarse model: stalled dikes, above. Not in the plan; needed for the forecast test.
- Zones are grouped by flank only, not by depth band; the mean depth is given.
- Aiming at the middle itself (the decades from it off the score) pushed solutions to style
  boundaries; three `GuidedModeTest` cases then missed their duration and steady pressure. So the
  aim is the observed range.
- `GuidedModeTest.anIndefiniteTransientStyleRepeats` now asks for 400 kg/s. In the observed range
  (1e5 kg/s and up) the solved Vulcanian conduit of that test never ends: its wall narrows it, and
  the held recharge then matches its flow at a negative overpressure (a buoyant column). Open
  question: should the repeat sizing use the flow of the narrowed conduit, or should a plug form
  while it still flows?

#### Tests

- `ForecastTest`:
  - next eruption of the default site: forecast 33–133 y, exact 66.7 y;
  - next eruption of the fast-fed site: forecast 0.58–2.3 y, exact 1.15 y;
  - an eruption ends inside its range: 210–840 s and 1.4e7–5.4e7 m³, live 430 s and 2.7e7 m³;
  - making a forecast leaves the volcano's JSON, held volume and excess unchanged;
  - lava length on a 5° slope is kilometres and grows with flux.
- `SeismicityLoadTest`: `Seismicity.load` equals `StressField` plus `Failure` at the cell's middle;
  a failed cell gives its plane and slip; `closest` is in order of margin.
- `InspectorTest`: the stress sample is the volcano's `stressAt`; the magma line has the forecast and
  survives the wire.
- `StyleSolverTest`: the default rate lies inside the style's observed range.
- `CommandTreeTest`: the tree and the commands page; `forecast` runs and puts its data.

## Step 8: fissure segments and vent retirement

- **Segments.**
  - A fissure conduit is split along its strike into segments of one heat cell, over the whole
    stretch the dike opened at the surface. This replaces the `MIN_HEAD_M` cap at
    `Plumbing.java:1956`.
  - Each segment has its own width and the wall heat balance of Bruce & Huppert (1989), which
    `ConduitState` already uses for the cylinder.
  - Flow splits as width³ under the common driving pressure. Narrow segments freeze first; the
    widest grows (Wylie et al. 1999).
  - When one segment is left, the vent record becomes a crater.
- **Hosts.** Each segment feeds its own lava columns: Paper `VolcanoLavaFlow.setSources`, Fabric
  `FabricVolcano.stepLava`.
- **Retirement.** A flank vent record is removed when its conduit is frozen and no reservoir
  connects, the same test as the derived genesis (design 7.2). Delete Paper's kill switch
  (`VolcanoVent.killAt`, `enableKillSwitch`).
- Caldera-floor vents wait for the products stage (they need the caldera and ring faults). Done
  in products P21.3: a vent on the floor goes down with it, and a dike from a body under a linked
  ring starts on the ring.
- **Tests:**
  - a fissure with uneven widths focuses on the widest segment, then becomes a crater;
  - a dead flank vent retires;
  - `:fabric:runGameTest` for the lava columns.

### Step 8 as built

#### Segments

- `Plumbing.arrive` lays the fissure out over the blade's whole stretch (`Plumbing.fissure`,
  `plumbing/Segment.java`). The `MIN_HEAD_M` cap is gone.
  - The count is odd, each segment about one heat cell long, so the middle one is widest.
  - Widths follow the elliptical opening of a pressurised crack (Sneddon 1946; Pollard 1987).
  - Each segment takes the background wall temperature of its own column, at mid-depth.
- The integrator still sees one pipe. Its radius now gives the same conductance as the segments
  (`ConduitState.fitRadius`), not the same cross-section.
- `ConduitState.flow` steps the segments while the conduit erupts:
  - the flow splits as l w³ / η_i;
  - each segment's balance is taken at its top, with the superheat left after e^(−NTU);
  - η_i is the viscosity at the log-mean superheat, with its crystals (Wylie et al. 1999);
  - frozen segments are removed.
- A quiet fissure freezes on half the width of its widest segment (`freezeS`).
- When one segment is left, `PlumbingEvent.FissureFocused` is raised.
  - A flank vent's conduit moves to that segment.
  - Its record becomes a crater there (`WorldVolcano.focused`).
  - The main vent stays where it is.
- Wall heat goes to each segment's own column (`Plumbing.wallHeat`).
- Saved: `strikeRad` and `segments` on each conduit, with the width and fluidity of each segment.
- The coarse sprint uses the pipe of the whole fissure as it opens (`ConduitState.fissureRadiusM`).
  It does not follow the focusing.

#### Hosts

- `ConduitState.sources` gives each segment's block columns and its share of the flow.
  - Columns that two segments share get both shares.
  - Paper `VolcanoLavaFlow.setSources` and Fabric `FabricVolcano.stepLava` use it.
  - Vents a user added keep the old even spread along their line.
- Both hosts handle `FissureFocused` and `VentRetired`.
  - Paper moves the vent and makes it a crater (`VolcanoVent.focus`).
  - On retirement Paper removes the vent without freezing its lava (`VolcanoVent.retire`).
  - Fabric announces both events.

#### Retirement

- `Plumbing.onDead` is called whenever a conduit physics opened is dropped: frozen shut, its body
  gone, or its dike closed.
- `WorldVolcano.dead` removes a flank record when no reservoir lies under it
  (`WorldVolcano.reservoirUnder`, moved from `Reports`, the genesis test). It then raises
  `VentRetired`.
- The lava field of a retired vent stays until it holds nothing. `WorldVolcano.sync` then drops it.
- Paper's kill switch is deleted: `enableKillSwitch`, `killAt`, `kill()` and the `killSwitch`
  config key.

#### Deviations

- **Balance at the segment's top.** With the plan's mean Nusselt form, narrow segments never froze.
  At a fixed Nusselt number the heat a slot brings to its wall grows as 1/w. The plan's form gives
  the mean over the length. A segment closes at its top, where its magma has lost most heat
  (Bruce & Huppert 1989), so that is where the balance is taken. Wylie's viscosity feedback is added.
- **Conductance, not cross-section.** A pipe of the same area carries far more than a slot. The
  pipe is sized to carry the slot's flow instead. Dike-opened conduits are narrower for the
  integrator than before (about 4 m against 8 m for a 1.5 m, 600 m fissure).
- **Focusing needs a feed whose pressure falls.**
  - At a fixed pressure each segment's flow is its own, so several stay open.
  - Competition comes from the widest taking more flow and the pressure falling. This is Wylie
    et al.'s fixed-flux case.
  - The test feeds the source 100 m³/s. 15 segments become one between day 60 and day 70.
  - At a fixed 100 m³/s in the unit test, five segments become one in about 10 days.
- **Main vent.** A dike arriving at the main vent is segmented too. Its lava comes out at the
  segments' columns; the main vent record does not move.
- **Retirement is event-driven.** A polygenetic vent whose reservoir dies later is not checked again.
- **Game test.** Only a dike lays out segments. The game test puts them on a manual conduit by
  reflection.

#### Tests

- `FissureTest`:
  - flow splits as w³;
  - the pipe has the slot's conductance;
  - the shares sum to one;
  - segments survive a save;
  - uneven segments freeze narrowest first and the widest widens and is left;
  - a dike 60 blocks off the summit opens a 15-segment fissure that focuses on its middle segment;
    the vent moves there, and after the supply stops it freezes and is reported dead.
- `VentRetirementTest`:
  - a focused fissure's record is a crater at the segment;
  - a dead flank vent with no reservoir under it retires, and its empty lava field goes at the
    next save;
  - the main vent and a user's vent stay;
  - a flank vent over a reservoir stays.
- Fabric `aFissureFeedsLavaAtEachSegment`: lava comes out at both segments' columns, split as w³.

## Review of steps 5 to 8

A review after step 8 found these; each is fixed as said.

### Craters

- **Pending craters are saved.** The explosion clears the seal and lays breccia at once, and both
  are saved, so a crater lost on a restart was never dug. `world.json` (format 4) now holds
  `craters[]`: the focus, radius, depth, apron, cursor, the open columns as index runs and the
  column written part way. A crater half written when the server stops is finished after the load
  as if there had been no stop (`CraterTest`).
- **A column deeper than the tick's share is split over ticks.** The crater keeps the column it is
  part way through and the next block. It used to need the whole column in one tick, and a column
  over the feature share stalled that crater and every crater after it.
- **No scan of the crater's square.** A step walks only the open columns (`BitSet.nextClearBit`),
  once round at most, each charged to the budget. Columns not read yet still wait; they cost one
  probe each per step, not the whole square.

### Coarse sprint

- **The write-back carries the composition.** Every cell of a ring that holds magma gets the ring's
  silica, water, CO2 and sulfur (`MagmaCells.composition`), whether its volume changed or not. A
  recharged body used to keep its old composition in the cells, and an intruded share was mixed
  into it. A cell of the majority takes the law of its new silica.
- **The write-back keeps each cell's material.** The ring's majority kind is no cell's material:
  it was written over every cell of the stepped layers, sediment and lava flows included. Now the
  cells set a magma law and freeze to rock as they do anywhere else, and the temperature goes in by
  each cell's own material.
- **The column's energy is checked, not closed by a plug.** The column books where a cell takes
  another law (`materialJ`, as the field does). Its change over the sprint is
  `deliveredJ − takenJ + bottomInJ − lostJ + materialJ`, and a test holds it to that. The field
  books `lostJ` as `deepJ`. What the write-back gives the field differs from the column's change by
  its projection (each cell by its own material, over the state the field reached meanwhile); that
  goes into `materialJ`, measured as written less the column's change. So the field's books close
  only if the column kept its energy.
- **Excess of a body that is gone is kept.** The heat field goes on during a sprint, and a body can
  merge or freeze away. The excess the sprint took from it was given back to a dropped object. Now
  a cancel gives it to the plumbing's own excess (`coarseExcessM3`, placed in the largest body), and
  a save writes it there.
- **The benchmark asserts.** `SprintBenchmark` fails above its 10 s target or when the ticked
  sprint's books do not close. It is still tagged `benchmark`, out of the normal test run.

### Forecast

- **The model runs over steps.** `Plumbing.forecast()` and the command no longer run up to
  10 000 y of the model in the call. The model is a job on the plumbing (`Forecast.Job`) that runs
  with what each step leaves of its budget. Until it is done the forecast is `COMPUTING` (the
  inspect line says "being made", the command says how far it has looked). The result is dated
  from when the model read the volcano. The job counts the bodies' excess and takes none of it, so
  the world goes on as it would. `Forecast.now` runs it at once, for tests only.
- Measured by the reviewer: up to about 0.3 to 0.6 s at once where no eruption comes within the
  horizon. The default site's next eruption (about 33 to 133 y) takes one or two steps of 1 ms.

### Fissures, retired vents, docs and tests

- **Wall heat per segment.** Each fissure segment warms its own column, from its own ground (as a
  flank vent is placed) down to the conduit's base, which is the same for all. Heat the field
  rejects is not counted as given, so it stays with the erupted magma.
- **A retired vent's field is kept while lava waits at its vent** (`dropLava` checks `pendingM3`).
  A flank vent in chunks nobody loaded used to lose its erupted volume at the next save.
- **The feature retirement test asserts each class was there.** Geysers, springs and fumaroles must
  each stand after the freeze. Geysers then retire before springs; springs and fumaroles still
  retire within a sampled day of each other (307 against 306).
- **commands.md** says a guided start without `kg/s` stays inside the observed range of mass
  rates, not at its middle.

## Order and dependencies

- 1 → 2 → 3: the field, then what it breaks, then what follows the breaks.
- 4 needs 2 (damage from `stress.cells`). 5 needs 4.
- 6 needs nothing above. Its write-back of damage needs 2.
- 7 needs 6 (reduced model), 2 (margins) and 3 (path).
- 8 is independent. It goes last so the vent records it changes are stable.

## v0-parity rows

Every row of `docs/ai/v0-parity.md` tagged "subsurface follow-up":

- **Fumarole positions:** steps 4 and 5 (checked end to end by step 5's dike-pulse test).
- **Fissure focusing, retiring dead vents:** step 8.
- **Lava underfill of caves:** deferred to the products stage, with lava tubes. It needs a roof
  check of a cave under a surface flow's load; the stress field has the load term, but the
  hand-over from `LavaField` to `CavityFlow` is lava work, not stress work.
- **Columnar-joint axis of frozen dikes and sills:** deferred to the products stage. The column
  axis on `HostWorld.place` exists (`0058c9c`); writing frozen sheets as blocks with it is a
  products-stage write path.
- **Copper golem in gas, rain and contact damage, marine life killed by heat, placed eggs
  destroyed by heat:** deferred to a host-effects pass after S8 (they are S5 host effects, not
  stress or permeability). Rain also needs live weather from `HostWorld`.
