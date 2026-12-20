> This note may be out of date. The source comes first: read the code before acting on anything here.

# Typhon v1 — subsurface stage design

Status: design, built through S7 (the "as built" notes in section 12 say where the code differs). Branch `v1`. This document is the contract for the seven
implementation steps in section 12 (S1 to S7). It builds on `docs/ai/foundation-design.md`
(settings layering, `GeoScale`, `Keys`, `HostWorld`, `WorldReads`, `WorldStore`/`RegionLayer`,
`LavaWorld`, `WorldRuntime`) and duplicates none of it. Where it says "decision", the choice is
made; where it says "open", the implementing step must verify and may adjust, saying so in its
commit and in an "as built" note appended to the section.

Scope: heat field, groundwater, steam, gas, magma plumbing with chamber formation, block
expression, geothermal features and effects, the command system, the inspect tool, protocol v2
(now v3, see section 9).
Out of scope (hooks only): ash/bomb/pyroclastic-flow rebuild, vegetation succession redesign, mod
rendering of lava and plumes, in-mod cross-section screens, resource pack work.

Rules that apply everywhere (in addition to the foundation rules):

- Physics in SI. Blocks appear only at the boundary through `GeoScale`. No world height, sea level
  or lava level constant in code. Surface height may be unknown; load checks are per 16³ section.
- Behaviour is emergent: simulate, then classify. No switch, timer or random roll decides whether
  something starts or stops. `java.util.Random`/`RandomGenerator` do not appear in the new core
  packages (a test greps for it). That test only proves that nothing is drawn per event: values
  derived once from a hash of the world seed and coordinates (Gaia site properties,
  the regional stress direction `site.stressAzimuthRad`) are random boundary conditions and are
  listed as such in 2.12. Every remaining threshold is in the table of section 2.12 with a reason.
- One physical clock (`WorldRuntime.clockS`). `speed.*` multipliers scale transport coefficients,
  never elapsed time. Each multiplier is applied to exactly one coefficient family (table in 2.11);
  nothing is multiplied twice.
- The simulation is authoritative and never depends on chunks being loaded (one stated exception:
  a dike arriving at a surface nobody has seen yet waits for that column, 2.6). Block writes are
  rate-limited, go only to loaded, open sections, and catch up on load. Engines never call
  `HostWorld` from the simulation step: world access is requested and served on a thread that owns
  the chunk (1.1), so the same code runs on Paper, Folia and Fabric.
- Speed over memory: packed keys, fastutil primitive maps, active lists and due heaps, no boxing
  and no full scans on a tick path. Every engine reports its cost and has a benchmark.
- No backward compatibility: file formats and command/config names change without loaders or aliases.

## Owner decisions of 2026-12-10

These were made after the design was written. Where the text below differs, this section wins,
and the step that touches the differing text corrects it.

**Pace: sprint instead of a built-in speed-up.**

- `speed.plumbing` defaults to 1 (real pace). It stays a setting for an admin who wants a
  permanently faster underground, with the meaning of 2.6 "Pace". Every "1000", "x1000" and
  "owner to confirm" about it below is void, including the example output.
- The way to make time pass is a sprint: fast-forward a volcano's slow system by a number of years
  on demand. It is the "Ageing" job of 2.6 under a new name and command:
  `/volcano <v> sprint <years> [through]`, `/volcano <v> sprint status`, `/volcano <v> sprint cancel`
  (permission `typhon.volcano.sprint`). `/volcano <v> plumbing age …` does not exist.
- A sprint started by a user stops at the moment a dike reaches the surface, and says so: the
  eruption then happens live, in the world, at normal speed. With `through` it does not stop;
  eruptions inside the sprint are recorded as in 2.6 (no blocks; the products stage builds from
  the record).
- `/typhon sprint <years> [world]` sprints every dynamics volcano of a world, each stopping at its
  own first eruption.
- Gaia still pre-ages a new site by `gaia.siteAge` (10 000 years), running through.
- Reply texts name the sprint where they named ageing ("No reservoir yet. Use
  "/volcano Etna sprint <years>" to run its history ahead, or wait.").

**Depth follows the world.** 5 km is only what a vanilla world comes to; it is not a target.

- The primary value is the underground scale, not the depth: `scale.underground` defaults to
  40 m per block in every world. The depth of the melt source is then what the world has:
  `scale.meltSourceDepth` = `scale.underground` × (datum − lava level), about 4.7 km in a vanilla
  world and proportionally deeper in a height-extended one, where deep systems then fit at the
  same resolution.
- This reverses the foundation's derivation (depth fixed at 5000 m, scale derived). Precedence:
  an explicit `scale.underground` wins; else an explicit `scale.meltSourceDepth` derives the scale
  as before; else the 40 m default. A world with no finite bottom still needs an explicit depth.
- S3 makes the change in `Settings`/`GeoScale` with its tests and the row in
  `.github/docs/settings.md`. The foundation's rule that a world with fewer than 8 blocks of
  underground needs an explicit value stays.

**Deformation is a vector, and large deformation moves blocks.**

- `Deformation` returns the displacement vector at a surface point (east, north, up), not only
  uplift: Mogi for reservoirs, the dislocation solution for dikes and sills (opening pushes the
  walls apart sideways), plus the booked intrusion volume.
- Unrest readouts use it as before. The horizontal part is kept per surface column next to the
  uplift, because the next stage needs it: a flank pushed outward and steepened by a shallow
  intrusion is what fails as a landslide or lateral blast, and the push direction is the slide
  direction.
- Writing it to blocks is not in this stage. The rule is fixed here so that state is kept for it:
  terrain is raised or lowered when the accumulated vertical displacement of a column crosses a
  whole block (the lava residual rule), and shifted sideways when the horizontal part does. This
  stage accumulates and persists the per-column vector (layer `deform.columns`, 2D) and shows it
  in the inspect tool; the products stage writes the blocks and wires the collapse triggers.

**Holds: constraints a user imposes on the plumbing.**

A hold is an explicit boundary condition set by a user, in either mode. Physics keeps running
around it. Every hold is listed in `/volcano <v>` and `/volcano <v> plumbing`, is saved in
`volcano.json` (`plumbing.holds[]`), and whatever magma, heat or gas it adds or removes is booked
in `MagmaBudget` as `heldIn` / `heldOut`, so budgets still close and the dumps show what was
imposed. Nothing is held unless a user asked for it.

| Command | Effect |
|---|---|
| `/volcano <v> hold dikes [on\|off]` | no new dike nucleates from this volcano's bodies or source. Excess pressure stays in the body, in already molten paths and in wall creep (the behaviour of the `maxMoltenDikes` cap, chosen on purpose). Molten dikes keep moving and freezing |
| `/volcano <v> hold conduit <vent> [on\|off]` | the vent's conduit cannot close: its radius is not allowed to shrink and the freezing end criterion is not applied. The eruption continues for as long as the feed's pressure drives any flow, and resumes by itself when pressure returns |
| `/volcano <v> hold pressure <reservoir> <MPa\|off>` | the reservoir's overpressure is kept at the value: an imposed-pressure boundary. Volume, enthalpy and volatiles needed to keep it there enter or leave at the reservoir's current composition and are booked as held |
| `/volcano <v> hold state <reservoir> [on\|off]` | the reservoir's temperature, crystal fraction and composition are kept as they are now (no cooling, settling or assimilation change of the pool); pressure still evolves |
| `/volcano <v> hold` | lists the holds; `/volcano <v> hold clear` removes all |

- Permission `typhon.volcano.hold`. The web API exposes the same list and switches.
- A sustained eruption is therefore one of: a high enough `plumbing.supply` (the physical way: an
  open conduit stays open while the flux through it beats its wall heat loss, 2.6 "Conduit"),
  `hold pressure` with `hold conduit` on a real reservoir, or a manual-mode `start`
  (`ManualHold`, see "Manual start" below). `/volcano <v> plumbing conduit` prints the flux the conduit needs to stay open
  beside the flux it has, so a user can see how far a volcano is from being persistent.
- `plumbing.maxMoltenDikes` stays as the performance cap; `hold dikes` is the same mechanism with
  the cap at zero for new fractures.
- S3 implements the holds in core with tests (each hold: the constrained quantity stays fixed,
  the rest evolves, the budget closes with the held terms); S6 adds the commands.

**A requested style is solved for, never forced.**

The legacy idea of a style (a preset that tells the old engines what to throw) is dropped. The
only thing that produces an eruption is the conduit calculation. When a user asks for a style,
core works backwards to a configuration under which the physics gives that style, applies it, and
says what it chose. This replaces "Style: forced by the user" in 2.8 and the sentence that the
forced style decides how the host engines turn the flux into products.

- `StyleSolver.solve(target, cause, intensity, environment, conduit, start)` returns a
  `StyleSolution(magma, overpressurePa, fluxM3PerS, radiusM, margin, predicted VentOutput, notes)`
  or `Infeasible(reason, what would be needed)`.
  - `target` is an `EruptionClassifier.Style`; `cause` optional (phreatomagmatic needs water at the
    vent or an aquifer inflow, else infeasible with that reason); `intensity` optional (mass rate,
    or column height), default the middle of the range the style allows there.
  - Forward model: `Conduit.solve` at steady state, then the classifier's own rule. The rule in
    `EruptionClassifier.style()` moves to a pure function over product shares, viscosity and
    column height, used by both, so the solver and the observer cannot disagree.
  - Unknowns: magma (silica, temperature, water, CO2, sulfur, crystals), feed overpressure and
    conduit radius. Admissible box: temperature between solidus and liquidus of the silica
    (`PhaseModel`), volatiles at or below solubility at the feed pressure, overpressure below the
    wall's rupture limit, radius within what the conduit heat balance can hold open.
  - Choice among solutions ("happy configuration"): the one deepest inside the style's region,
    i.e. the largest margin to the nearest style boundary in normalised parameters, with the
    smallest departure from `start` (the vent's `magma.*` nodes, or the site's `source.*`) as the
    tie-break. Deterministic: coarse scan of the box, then local refinement; no random numbers.
  - Tests: for every style the solution, run forward for a classifier window, is classified as
    that style; margins are positive; an impossible request (Plinian from a conduit too short to
    fragment, phreatomagmatic on dry ground) is `Infeasible` with a reason; the solve is
    reproducible. `StyleSolverBenchmark` reports the cost of one solve.
- Manual mode (superseded: `eruption.style` is not a node in manual mode, and a manual start no
  longer has a magma of its own, see "Manual start" below):
  `/volcano <v> vent <vent> set eruption.style <style>` runs the solver and writes the
  solution into the vent's `ManualFeed` (magma, flux, radius). The reply lists the chosen values
  and the margin. `magma.*` and `lava.supply` set afterwards by hand are respected: the next solve
  starts from them, and the status line shows the requested style beside the observed one.
- `eruption.keepStyle` (vent node, default on in manual mode): when the observed style over the
  classifier window differs from the requested one (the sea reached the vent, the cone grew), the
  solver runs again from the current state. It is a controller the user switched on, listed with
  the holds; off means the request is solved once.
- On a real reservoir (dynamics mode, or `start … reservoir`):
  `/volcano <v> vent <vent> style <style> [apply]` solves for overpressure and radius only, with
  the reservoir's actual magma, and prints the result. `apply` sets the matching holds (`hold
  pressure`, `hold conduit`). If the reservoir's magma cannot give the style, the reply says what
  the magma would have to be; a real body's composition is not rewritten.
- Legacy engines. The owner is considering dropping them entirely, so nothing new may depend on
  them. In this stage the Paper engines for bombs, ash, pyroclastic flows and domes only render
  the conduit's `VentOutput`; the style presets (`erupt:autoconfig`, per-style constants) are
  deleted now. The engines themselves and the manual triggers `erupt dome|flow|collapse|slide|quake`
  are marked for deletion in the products stage, where each is replaced by its physical cause.
  They are not ported or extended.
- S3 implements `StyleSolver`, the pure classifier rule and the `ManualFeed` change; S6 the
  commands and the node.

**Three control modes (owner, 2026-12-11).** This replaces the two modes of 2.8.

| | `dynamics` | `guided` | `manual` |
|---|---|---|---|
| Who starts and stops an eruption | physics | the user | the user |
| Site supply | applied | applied | not applied |
| New dikes and conduits opened by physics | yes | no | no |
| What the user gives | nothing | a style, optionally an intensity | the flux (`lava.supply`) |
| How the eruption runs | conduit calculation on the real reservoir | `StyleSolver` finds the configuration, then the conduit calculation runs on it | a held steady state on the real body under the vent (`ManualHold`, "Manual start" below) |
| How it ends | physics | physics, or `stop` | only `stop` |

- In `guided` and `manual` a body never erupts by itself: no dike nucleates and no conduit opens
  unless the user asked. The bodies still exist, cool, crystallise and pressurise; excess pressure
  stays in the body and in wall creep. This is `hold dikes` implied by the mode, shown as such in
  the status line. The S3 behaviour "a reservoir in a manual-mode volcano still ruptures and
  erupts by itself" was a defect against this rule; S6 fixed it (`dikesHeld()`), and a body a
  manual eruption holds sends no dike in any mode.
- `guided`: `start [vent] <style> [intensity]` solves on the real reservoir if one is connected
  (pressure and radius, as `vent <vent> style … apply`), else on a solved feed. `eruption.keepStyle`
  belongs to this mode. `manual`: `start` holds `lava.supply` on the body under the vent;
  `eruption.style` is not a node in manual mode.
- `/volcano <v> mode [dynamics|guided|manual]`; `/typhon create <name> [dynamics|guided|manual]`.
  Default for a volcano a user creates: `guided`. Gaia creates `dynamics`.
- S6 implements the third mode in core (`ControlMode.GUIDED`, the no-self-eruption rule for
  `guided` and `manual`, tests) together with the commands.

**Manual start (owner, 2026-12-11).** A manual start keeps the "happy values": between `start`
and `stop` the eruption conditions are met, and for that as much has to come in from below as
leaves. It no longer creates magma at the vent.

- The conduit opens on the real body under the vent: the shallowest reservoir under the column,
  else the deep source. Its length runs from the body's top to the vent.
- The body is held at the overpressure at which the conduit carries `lava.supply` with the body's
  own magma (bisection, as `ManualFeed` did; 0 = the flux at 10 MPa). It is solved again when the
  body's magma or the vent's surroundings change. The radius is held too.
- Every step the same volume of the site's supply magma comes in as the conduit erupted. It is
  booked as `manualIn`; the erupted volume is booked as `erupted` with the body's magma. In a
  reservoir the influx mixes in like recharge, so the erupted magma is the body's own (with what
  it assimilated) and drifts towards the supply over a long eruption.
- Why the supply and not the vent's `magma.*`: the deep source holds the supply magma, so the
  influx into it can only be that; the same rule for a reservoir keeps one meaning. `magma.*` stays
  the magma of intrusions and of a guided start without a reservoir.
- The eruption cannot end by itself (no decline, no freezing shut). The "not self-sustaining" note
  stays as a warning.
- A held body sends no dike or sill, also above its rupture limit and in dynamics mode.
- `stop` closes the conduit and lets the body go in the same step, at the pressure it was held at
  (the difference to its stored volume is booked as held). The body keeps its state.
- `start … reservoir` and guided mode are unchanged.
- A manual start works only in manual mode (command check). Leaving manual mode, to guided or
  dynamics, closes a manual eruption: held, the deep source takes no supply and sends no dike.
- Only this volcano's own bodies (`ownerUid`): another volcano's reservoir under the vent is not
  held or drawn on by any user start (`reservoirUnder`).
- A body a manual eruption holds is that eruption's: a reservoir, guided or second manual start
  on it from another vent is refused (`Plumbing.whyNotOpen`). A manual start on a reservoir under
  `hold pressure` is refused too, so stop never deletes a user's hold.
- If the held reservoir merges into a larger one and loses its id, the eruption follows the heir
  with its hold and is solved again (`ReservoirFinder.heirs`, `Plumbing.followHeirs`). It ends only
  where the heir is another volcano's or under a user hold.
- Saved as the conduit's `manual` object (flux, held pressure, style, keepStyle, the hold's mode,
  the flux solved) and the body's hold (`pressureHeld` on the reservoir or the source).
- A second mode, the supply hold (setting `manual.hold`, products step hold-modes, 2026-12-19):
  the asked flux comes in from below and the body is not held. The pressure solved above is then
  only the steady state the body settles at. See `docs/v1/products.md`, "As built, hold-modes".

**Duration of a guided eruption, and forecasts (owner, 2026-12-11).**

- `start [vent] <style> [intensity] [for <duration>|indefinite]` in `guided` mode. The duration is
  a third target of `StyleSolver`, beside style and intensity.
  - No duration given: the typical duration of that style, from a table with sources kept beside
    the intensity table (order of magnitude: Strombolian and Hawaiian episodes hours to days,
    Vulcanian minutes to hours with repeats, Plinian hours to a day, dome growth months to
    years). The reply states the duration chosen.
  - `for <duration>` (`90m`, `6h`, `3d`, `2y`; simulated time, shown also as uptime at the current
    `scale.time`): the solver sizes the feed so that the physics ends the eruption after about
    that long. On a solved feed that is the eruptible volume `V = Q × duration` at a capacity
    `V β` that keeps the pressure inside the style's region over the whole decline. On a real
    reservoir the volume is what it is, so the solver adds the recharge needed (a held supply to
    that reservoir, booked as held) and says how much.
  - `indefinite`: the solver finds a steady state: recharge equal to the eruption rate, at a flux
    above what the conduit needs to stay open against its wall heat loss (2.6 "Conduit"). The
    eruption then has no physical end and runs until `stop`. If no steady state exists for the
    style (a Vulcanian or Plinian eruption is transient by nature), the reply says so and offers
    the repeating form: the solver sets a recharge that brings the reservoir back to rupture
    every so often, and reports the expected interval.
- `/volcano <v> vent <vent> extend <duration|indefinite>` changes the target of a running guided
  eruption: the solver runs again from the current state. `extend` with a shorter time than has
  passed ends it by letting the pressure fall, not by plugging.
- `extend` always counts from now: `extend 2d` on an eruption of any target, `indefinite`
  included, means "ends about two days from this moment". `extend indefinite` removes the end.
- Unit of a duration: the world's physical clock (`clockS`), which advances `scale.time` seconds
  per world tick. At the default 3.6 s per tick one simulated day is 24 000 ticks, exactly one
  Minecraft day, so `1d` is one in-game day and `6h` a quarter of one. With another `scale.time`
  the two differ and the physical clock is the one meant. Suffixes `s m h d y` are physical time;
  `t` is world ticks (`for 12000t`). The clock follows ticks, not wall time: a lagging server
  stretches it. Replies show the duration as physical time, in-game days and ticks.
- What a duration target adds or holds is a hold like the others: listed, saved, booked.

**Forecast.** `/volcano <v> forecast [vent]` (permission `typhon.volcano.forecast`), any mode.

- It runs the coarse model (the reduced model of the coarse sprint, below, on a copy of the
  current state) forward and prints what it expects; nothing in the world changes.
- Not erupting: time to the next rupture at the present supply and pressure, with the vent or
  flank it is most likely to reach, and the style and size the reservoir's present magma would
  give. A volcano that will not erupt as it stands says why (no supply, body locked up, pressure
  falling).
- Erupting: remaining time, remaining volume, the expected sequence of phases (for example an
  explosive opening, then effusion as the pressure falls), peak column height, how far lava is
  expected to run on the present terrain (from the flux, the rheology and the slope; a length,
  not a map), and what ends it (pressure spent, conduit freezing, held supply ending).
- Every figure is given as a range. The forecast is an estimate from a reduced model: the reply
  says so, and it does not steer the simulation. Tests: on the cases used for the coarse sprint,
  the live run ends inside the forecast range.
- The inspect tool's `magma` layer shows the one-line forecast of the volcano under the pinned or
  looked-at point. The web API serves the same data.
- S6 adds the commands and the solver's duration target; the forecast needs the reduced model, so
  it lands with S8.

**Where fluids get out: a permeability structure (2026-12-11, for S8).**

S2 takes permeability from the surface block kind and a generic depth curve, so geothermal ground
comes out as a round patch over the heat source. Real fields follow structure. The structure is
already in the simulation; this makes the fluids see it. The water cells hold it (`water.columns`,
`field.GroundStructure`): fractures, lava rock and breccia spans, `seal` (0..1), `alteration`
(0..1) and frozen dikes across faces. The conductance used by groundwater, steam and gas becomes
`K = (K_rock + K_fracture) × (1 − seal)`, that is `K_rock × (1 + damage) × (1 − seal)`. As built
in `docs/ai/s8-design.md`, step 4.

`K_rock` from what the ground is made of, not only its top block:

- the lava field's deposits (`lava.ground`): massive lava is tight, its rubbly margins and flow
  fronts are open (springs and steam come out at the toe and the edges of a flow), scoria and
  ash are open;
- loose sediment open, clay tight, as now.

`damage` is added where rock actually broke, at the position it broke:

- each failed cell of `stress.cells` adds one fracture by the cubic law along its plane, so the
  trace of a dike that came up under a flank becomes a line of broken ground (a rift). A shear
  crack keeps its slip times a dilation; an opening crack counts only while it gapes;
- an inflating body breaks its own wall, so more broken rock stands under the rim of the body than
  over its roof: a ring, without anyone drawing one. With the rock mass's strength the roof breaks
  too, so the ring stands out only a little;
- conduits, including frozen ones: a brecciated pipe stays permeable, so an old crater keeps
  steaming long after its eruption;
- breach and thin-wall failures, flank breakouts, and (products stage) collapse faults and
  impact craters.

`seal` and `alteration` grow where fluids pass:

- minerals deposited by boiling and cooling fluid (the sulfur and silica the gas and water carry)
  close the paths they use: `seal` rises with the deposited mass per area;
- acid gas turns rock to clay: `alteration` rises with the stored `acidDose`. Altered ground is
  written as blocks (clay, white and light gray terracotta, calcite at the fringe: the bleached
  ground of a real field), is tight, and is weak. The weakness is kept per column for the flank
  collapse trigger of the products stage.
- new damage reopens sealed ground.

What follows without further rules:

- zoning: dry fumaroles and sulfur high up where steam reaches the surface above the water table,
  steam-heated acid pools lower, hot springs where the water table meets the ground at the foot
  of slopes and at the margins of lava flows;
- features move: a vent seals itself, the steam finds the next open path, a quake opens a new one;
- hydrothermal explosions: where a sealed cap holds boiling water, steam pressure under it
  (`T_sat⁻¹` of the shallow temperature) rises; when it exceeds the weight and strength of the cap,
  the cap is thrown out: a steam-blast crater with a debris apron, a `PlumbingEvent`, and damage
  that reopens the ground. Decided by pressure against load; no roll. Until the products stage
  the ejecta are written directly as a crater and rim.

Cost: one more 2D layer on the water patches; the damage sources are events, not scans. Tests:
a dike trace gives a line of features along its strike; an inflating body gives a ring; a sealed
boiling cell explodes at the analytic pressure and not below; two identical runs give identical
fields.

**Fracture comes from stress; quakes and weak ground come from fracture (owner, 2026-12-11, for S8).**

This corrects the causal order of the permeability structure above and of "Unrest" in 2.6. There,
quakes were generated from dike advance and a rate formula, and damage was added where quakes
were. The owner's point: the forces the bodies put on the rock are known, with their directions,
so compute where the rock fails. A failure is the event; the quake, the broken ground and the
fault are what it leaves.

- Stress at a point is a superposition of closed forms, as a full tensor:
  - lithostatic load with the real topography above (the edifice loads its base and unloads where
    a flank is missing);
  - each reservoir as a pressurised cavity (Mogi/McTigue stress, not only its surface uplift);
  - each dike and sill as an opening dislocation (Okada), which compresses its walls and pulls its
    tip region apart;
  - the regional term (`site.stressAzimuthRad`, from a hash of the site uid, with a small
    differential stress, flagged);
  - pore pressure from the groundwater and steam fields, which lowers the effective normal stress.
- Failure test per cell: Mohr–Coulomb on the effective stress, `τ ≥ c + μ (σ_n − p)`, and tensile
  opening where `σ_3 − p < −T`. Cohesion and tensile strength are the rock mass's, from `RockTable`
  (Hoek–Brown with GSI, owner decision of 2026-12-12 in `docs/ai/s8-design.md`), reduced by `alteration`
  and by existing damage. The criterion also gives the plane: strike and dip of the
  failure plane, normal, reverse or strike-slip sense. Cracks ahead of a dike follow from the
  stress. A shear plane has a conjugate at the same margin, so Mohr–Coulomb cannot choose between
  them. The cascade does: the plane whose slip, shed to the next cells along it, brings one of them
  nearest to failure slips (owner decision 2026-12-12; "Tie rule" in `docs/ai/s8-design.md`). Over
  a withdrawing body this gives outward-dipping reverse ring faults, as in Roche, Druitt & Merle
  (2000).
- A failing cell drops its shear stress to the residual. That is one `SeismicEvent` at the cell,
  with moment `μ × area × slip` from the stress drop and the cell size, and the mechanism
  (strike, dip, rake) attached. The drop is passed to the neighbouring cells along the plane, so
  one failure can trigger the next (S8 step 2: each takes Sneddon's penny-crack share at its
  distance, not all of it; an equal split of all of it runs away in a shallow crust): swarms, mainshocks with aftershocks and the size distribution
  come from the cascade. The Voight rate term and `unrest.hypocentresPerKm` are deleted; the quake
  count shown in `plumbing unrest` is the count of failures.
- What a failure leaves, stored sparsely on the heat sections (layer `stress.cells`, only cells
  that ever failed or took load from one): damage, the plane's strike, dip and the rake of its last
  slip (a byte each), accumulated shear slip and tensile opening apart (f32 each), whether the plane
  gapes, and the stress the cascade left on the cell (six f32). Connected failed cells with a common plane are a fault. The water
  cells hold the projection of this (S8 step 4), so fluid comes out along the trace of the fault,
  and `K` is larger along the plane than across it.
- Slip is displacement. A fault's accumulated slip is added to the per-column deformation vector;
  when it crosses a whole block the terrain is offset there (a scarp), by the block-writing rule
  of the deformation decision.
- Consumers, each reading the same field:
  - dikes: a dike's tip opens normal to σ3 of this field (without the dike's own term) and rises
    in that plane; it takes a failed plane instead where the magma pressure exceeds the normal
    stress on it (a dike re-uses a fault). Each cell its tip enters fails in tension (S8 step 3);
  - geothermal ground: fumaroles, springs and sulfur line up on fault traces;
  - caldera: `RoofCollapse` drops the block bounded by the ring fault that actually formed;
  - flank collapse and lateral blast (products stage): the slide surface is the connected failed
    surface with the lowest factor of safety, and its direction is the slip direction;
  - forecast and inspect: `/volcano <v> forecast` lists the stressed zones close to failure
    ("north flank, 0.8 of strength"), and the inspect tool gets a `stress` layer (how close to
    failure, plane, slip).
- Life of the ground over an intrusion (owner, 2026-12-11). Activity needs two things at one
  place: a path and heat. A rising dike makes both: failed cells above and beside it, and its
  own heat. So features appear centred on the intrusion's trace while it is molten. When the
  sheet freezes its heat flux falls as `1/√t` (2.6), the steam stops, features retire in the
  order of their thresholds (geysers, then springs cool, then fumaroles), and the paths seal.
  The broken, altered ground and the sulfur stay as the record. A frozen dike is itself tight
  rock (`K` of plutonic rock across its plane), so it dams groundwater: the table stands higher
  on its uphill side and cold springs can remain along it. A new intrusion re-uses the damaged
  plane and the field wakes there first. Test: one dike pulse under a wet slope gives features
  along its trace that all retire after the sheet freezes, in that order.
- When it is evaluated: not every tick. Each tested cell keeps its margin. A body that appears,
  goes or changes its geometry by a cell (a dike tip moved a cell) walks the cells around the
  change; a pressure or opening change in place re-tests only the cells whose margin the summed
  change can cross (a heap by that level); a failed cell fails again only past 0.01 MPa, and one
  whose plane is open (in tension) slides and opens without new events; a water patch that stepped charges its cells with their new pore
  pressure; a surface change charges the cells around its load. The heat grid has no coarse
  levels: cells are sampled at a stride that doubles with distance. Work is bounded per step by
  the engine budget and continues in the next. Details in `docs/ai/s8-design.md`, step 2.
- Limits, flagged: elastic half-space solutions superposed, so no stress shadowing between bodies
  beyond superposition and no plastic flow; the edifice enters as a load, not as geometry; one
  plane per cell.
- Tests: an inflating sphere gives failure first where the analytic solution has its maximum
  shear, with the analytic plane; a shallow withdrawing one breaks an outward-dipping ring to the surface; a dike gives
  tensile failure ahead of its tip along strike; raising pore pressure alone triggers failure
  (swarm without magma movement); the cascade conserves moment (released = stress drop × volume);
  identical runs give identical catalogues.

**Coarse sprint (owner, 2026-12-11).** A sprint does not need the live model's accuracy; it needs
the state a volcano would plausibly be in after the years asked for.

- `Plumbing.sprint` gets a reduced model and uses it by default. The live model stays available as
  `sprint <years> exact`.
- Reduced model: step by events, not by time. Between two source ruptures nothing fast happens, so
  the clock jumps by the closed-form repose `V_s β_s ΔP_c / Q`. Each pulse is resolved in closed
  form: arrest level from the crust column (neutral buoyancy, toughness, freezing length), sill
  volume and thickness from the pulse volume. Heat is carried on a coarse 1D column per site
  (depth only, the sill-stacking incubation of Annen et al. 2006) with the lateral loss as an
  analytic term. The body is a lumped reservoir (volume, enthalpy, composition, crystals, gas)
  that grows by pulses and wall melting and loses heat through the column. Eruptions inside a
  sprint are counted from the lumped pressure balance.
- At the end the lumped state is written back into the cells once: the body as an ellipsoid at its
  depth with the aureole from the 1D profile, the frozen sheets as plutonic rock, budgets booked.
  From then on the live model runs.
- Target, to be reported by `SprintBenchmark`: 10 000 years of the default site in under 10 s of
  wall time. Acceptance against `exact` on a short case (a few hundred years): reservoir volume and
  depth within a factor of 2, mean temperature within 100 K, number of eruptions within ±1 or 30 %.
  The tolerances are stated in the doc and in the command's reply ("coarse").
- Step S8, after this stage's review and fix: coarse sprint; `StyleSolver` default intensity taken
  from the middle of each style's observed range (Hawaiian 1e4–1e6 kg/s and so on, table with
  sources) instead of the point deepest inside the region; Paper's `erupt:autoconfig`
  presets are already deleted (review fix of S7); the depth rule (underground scale 40 m per block as the primary value) if S3 left it
  out; an energy-conservation test for the plumbing.

**Earlier additions of the same day**, already in place below: approach cues and thin-wall failure
(section 5), genesis as a derived readout (7.2).

## 0. Decisions between the three proposals

| Question | Decision | Why |
|---|---|---|
| Whose geometry does a world field use? | Per section: the `ScaleDomain` (pinned `GeoScale` + cell shift) of the volcano that first claimed the section. | Keeps the foundation decision that geometry is pinned per volcano; a world-scope scale would reverse it. Faces use each side's own half-length, so exchange across a domain seam is well defined and conservative. |
| Cell shape | `2^s × 1 × 2^s` blocks, `s = clamp(round(log2(underground / horizontal)), 0, 4)`; vanilla defaults give s = 2 (40 × 42.7 × 40 m below the datum). | Near-isotropic cells underground, 16× fewer cells than per-block, full vertical block resolution. |
| What is a chamber? | Not a placed object. One sparse enthalpy + composition field; a reservoir is a connected set of cells whose crystal fraction is below lock-up, found by labelling. The convecting interior of a reservoir is held as one pool (one enthalpy, one composition) so its cost does not grow with its cell count (2.6). | Wall melting, assimilation, mush, plutons and incubation all follow from conservation; nothing is placed and heat is never counted twice. |
| Sheets thinner than a cell | A dike or sill keeps its own enthalpy and crystal state while it is thinner than half a cell, and exchanges heat with the host cells by the analytic Stefan solution. It is handed to the cells when it freezes or when the cell becomes majority magma. | A 1–5 m sheet averaged into a 40 m cell would read as frozen at once; one owner of the molten state at any time (2.6). |
| Lava ↔ heat field | The lava field's own half-space ground loss stays the only ground-cooling model; the joules it removes are delivered into the heat field (`LavaWorld` is a `HeatSource`). No Dirichlet face. | Energy is booked once; no column is read from inside a heat step (2.2). |
| Threads (Folia) | The simulation runs under the world lock on any thread and never touches the world. Reads, writes and observations are queued per chunk and served by a thread that owns the chunk; listeners read lock-free snapshots. | Folia's global tick thread owns no chunk; the same hand-off costs nothing on Paper and Fabric (1.1, 3). |
| Stepping | Per-section power-of-two rate classes in a due heap; a face between two sections is exchanged pairwise by the slower side over its span. | Event-driven cost (the conduction limit is ~1e8 s); pairwise exchange is exactly conservative without a flux register. |
| Reconcile of magma blocks | Blocks win against what was *written* (`shown` mask); the difference between `shown` and the current desired state is ordinary catch-up. | Matches `RegionLayer.reconcile` (blocks win, nothing written to repair) and makes digging or bucketing really remove magma; unloaded regions still catch up. |
| Blocks per cell | Count-true: `round(m × blocksPerCell)` blocks, filled in the order of the interpolated magma fraction. | Volume-true (reconcile can book one block's share) and still smooth. |
| Metamorphism table | Core `AlterationTable` of namespaced block-id rules, applied by `HostWorld.alter`; tree routines stay in hosts. | One table for both hosts without inflating `BlockKind` to ~40 values. |
| Slow chamber formation and pace | Supply is a boundary condition (`plumbing.supply`). One multiplier `speed.plumbing` (default 1000, **owner to confirm**) scales the supply and every slow thermal and kinetic coefficient of the volcano's domain together, so the incubation ratio (supply against conduction) is unchanged; fast flow (dike ascent, conduit, eruption) stays in real physical time. A site can also be aged ahead (`plumbing age`, `gaia.siteAge`). | At speed 1 a source pulse comes every ~66 simulated years, about 11 months of uptime at the default `scale.time`: a dynamics volcano would be static for players. A multiplier on supply alone would change the incubation ratio silently; scaling both sides does not (2.6 "Pace"). |
| Lock-up | Crystal fraction 0.5 (setting `plumbing.lockUp`); `Magma.MAX_PACKING` 0.6 is the packing of a settled cumulate only. The viscosity law (Costa et al. 2009, products P16a) has no divergence. | One flagged rheological threshold; the viscosity's steep rise near φ* 0.592 is a different quantity. |
| Commands on Paper | Paper Brigadier lifecycle registration generated from the core tree (open: S6 verifies; fallback is a `BasicCommand` walker over the same tree). | Client-side argument hints for free; the tree stays host-neutral so the web API can use it. |
| Config nodes | Tunables that make sense at every layer become core `Setting`s; per-object values become core `ConfigNode`s that a host binds to its engines. | Inherited/overridden display for free; nodes of engines a host lacks are reported, not faked. |

Claims checked while writing this document:

- `WorldRuntime.tick` only calls `lava.advance`; drivers and lava fields are stepped by the hosts
  (confirmed in `core/.../world/WorldRuntime.java`). `Clock.seconds(layer, ticks, speed)` scales time.
- hephaestus has a crystal fraction (`MagmaChamber.MAX_CRYSTAL_FRACTION = 0.58`, `SOLIDUS_C = 700`),
  no chamber formation, no sills, no sulfur budget, no gas transport. Dike constants
  (`shearModulusPa 3e9`, `fractureToughnessMPaSqrtM 10`, `minCharacteristicHeight 200`,
  `deflectionStrength 3`, `hypocentersPerKm 25`) are as the analyst map says.
- Vanilla 26.3 potent sulfur, read from the deobfuscated 26.3 jar in the Loom cache
  (`PotentSulfurBlock`, `PotentSulfurBlockEntity`, block tags):
  - The block state is **derived by vanilla** from its neighbours in `updateShape`, `onPlace` and
    `getStateForPlacement` (`validBlockState`): no water *source* directly above → `DRY`; else a
    *source* block of tag `causes_continuous_geyser_eruptions` (= `minecraft:lava`) directly below →
    `CONTINUOUS`; else a block of `causes_periodic_geyser_eruptions` (= `minecraft:magma_block`)
    below → `DORMANT`/`ERUPTING`, alternating on a block-entity countdown; else `WET`.
  - `ALLOWED_WATER_BLOCKS_ABOVE = 4`. Nausea: every 10 ticks, 80 ticks long, `EFFECT_RANGE = 3`
    blocks, with a line-of-sight test. The countdown is decremented when `gameTime % 20 == 0`; a
    dormant geyser waits a positional-random 15 to 30 counts, an eruption lasts 1 to 2 counts
    (S5 game test: the counts are seconds, see "S5 as built").
  - `SulfurSpikeBlock` is a `SpeleothemBlock` with `MAX_GROWING_LENGTH = 2`; tag
    `sulfur_spike_replaceable_blocks` and worldgen feature `rooted_sulfur_spring` exist; biome
    `sulfur_caves` exists.
  - Consequence: Typhon never sets the potent-sulfur state. It writes the supporting blocks
    (water sources above, magma block or a held lava source below) and vanilla does the rest.
- Settled in S5 (game test): a `SULFUR_SPIKE` standing on the ground never grows by itself; only a
  spike hanging under a `SULFUR` block grows (random tick). Typhon places both segments, see 2.9.
- Not verified: literature coefficients marked *(verify)*. They must be checked against the paper
  by the step that implements them before user docs cite them as sourced.

## 1. Package and type layout

All new code is in `core` (`me.alex4386.typhon.core`), host-free as before.

```
engine     Engine, EngineStats, EngineSet, StepBudget, BlockWriter, WorldService, Diagnostics
field      CellGrid, ScaleDomain, Domains, SurfaceModel, RockTable, PhaseModel, WaterSaturation,
           CylinderConduction, CrustColumn, Fields (read facade), FieldSample, FieldView (lock-free snapshot)
heat       HeatField, HeatSection, HeatLayer, HeatSource, HeatSink
water      Groundwater, WaterPatch, WaterLayer, CaveObserver, WaterBudget, Shallow
gas        GasField, GasPatch, GasLayer, GasSpecies, GasBudget, GasHazard
plumbing   PlumbingWorld, Plumbing, Site, MeltSource, Dike, Sill, Sheet, Reservoir, Pool, ReservoirFinder,
           ConduitState, AgeJob, MagmaBudget, MagmaCells, MagmaLayer, DikeMechanics, MagmaTransfer, MagmaFeed,
           ManualFeed, Deformation, Seismicity, SeismicEvent, PlumbingEvent, ControlMode, SiteSurvey
express    BlockExpression, Breach, AlterationTable, Alteration
geo        Geothermal, Feature, FeatureKind, FeatureLayer, EffectRules, WorldEffect
command    CommandTree, Node, Arg, Sender, Reply, Permission, TyphonCommands, ConfigNode, ConfigNodes
inspect    Inspector, InspectSession, InspectLayer, InspectSample, Pin, InspectView
visual     (extended) VisualFeed, Viewer, Chunker, Reassembler, new messages
```

### 1.1 Engines and the runtime

```java
public interface Engine {
    String id();                                    // "caves", "plumbing", "lava", "heat", "water", "gas", "geo", "express"
    /** Resumable: returns when the work due at {@code clockS} is done or the budget is spent. Never calls HostWorld. */
    void step(double clockS, StepBudget budget);
    void blockChanged(int x, int y, int z);         // only called for sections the engine claimed
    void sectionObserved(long sectionKey, byte[] kinds4096);   // a served bulk read: materials, reconcile, catch-up
    void sectionUnloaded(long sectionKey);
    void beforeSave();                              // mark dirty regions, prune
    EngineStats stats();
}
public record EngineStats(long lastNanos, long avgNanos /*EMA*/, int activeCells, int sleepingCells,
                          double lagS, double skippedS, long blocksWritten, int cellsAwaitingLoad) {}
public final class StepBudget {                     // System.nanoTime sampled every 64 work units
    public boolean spent(); public long remainingNanos(); public void work(int units);
}
public final class EngineSet {                      // fixed order, nanoTime around each step
    public void add(Engine e, double share);        // share of this world's slice; unused share rolls on;
                                                    // an overrun takes from later engines, never below 1/4 of their share
    public void step(double clockS, long budgetNanos);
    public List<Engine> engines();
}
/** Everything that touches the world, queued per chunk by the engines and run by a thread that owns the chunk. */
public final class WorldService {
    public void requestSection(long sectionKey, int priority);   // bulk read wanted (observer, reconcile, materials)
    public void pendingChunks(LongConsumer chunkKeys);            // chunks with queued reads, writes or alterations
    /** Serves one chunk: flushes its writes and alterations, performs its reads, refreshes its WorldReads columns. */
    public void serve(int chunkX, int chunkZ, HostWorld world, StepBudget budget);
    public void serveAll(HostWorld world, StepBudget budget);     // hosts with one world thread
}
```

`WorldRuntime` gains (all public final): `double clockS()`, `EngineSet engines`, `BlockWriter writes`,
`WorldService service`, `HeatField heat`, `Groundwater water`, `GasField gas`, `PlumbingWorld plumbing`,
`BlockExpression express`, `Geothermal geo`, `Fields fields`, `Inspector inspect`, `VisualFeed feed`,
and the lock-free `FieldView view()` (3 "Threading").

```java
public void tick(long ticks, long budgetNanos) {    // simulation only; any thread, under the world lock
    clockS += Clock.seconds(settings, ticks);       // always runs; LavaWorld reads it, no longer owns it
    reads.step(++tickCount);
    engines.step(clockS, budgetNanos);              // order below; engines queue world work in `service`/`writes`
    inspect.tick(tickCount); feed.tick(tickCount);  // from viewer snapshots, no world access
    view.publish();                                 // swaps the snapshots of patches and sections that changed
}
public void serve(int chunkX, int chunkZ);          // world access for one chunk; the caller owns the chunk
public void serveAll();                             // Paper (non-Folia) and Fabric call this right after tick()
```

Host tick, the only per-tick entry points:

- Paper without Folia, Fabric: `synchronized (runtime) { runtime.tick(1, slice); runtime.serveAll(); }`
  on the server thread.
- Folia: the global tick task runs `tick` under the lock, then asks `service.pendingChunks` and
  schedules one `RegionScheduler.run(world, cx, cz, …)` task per pending chunk (at most one task in
  flight per chunk); the task takes the lock and calls `serve(cx, cz)`. Work for a chunk that is not
  loaded stays queued as a per-section flag and costs nothing per tick. Viewer positions and look
  targets come from per-player snapshots that each player's `EntityScheduler` task refreshes;
  entity effects (cooking, burning, gas hazard) run in entity or region tasks and read `FieldView`
  without the lock.
- A read that misses in `WorldReads` on a thread that does not own the chunk returns `UNKNOWN` (the
  foundation's `chunkOpen` rule) and files a column request in `service`; the value is cached when
  served. On hosts with one world thread nothing changes.

Lava: S4 moves lava-field stepping into the `lava` engine. On Folia the field then steps on the
global thread and sees other regions' columns through the cache and served requests, one tick late
at the flow front. Open: S4 tests the front advance on a two-region set-up; if the latency changes
flow fronts measurably, the fallback is the present arrangement (the vent's region steps the field
through `EngineSet.stepOnly("lava")`), and nothing else in this design depends on which is used.

Engine order (one tick): `caves` (observer) → `plumbing` (sources, dikes, sills, reservoirs,
conduits, then per-volcano `EruptionDriver`) → `lava` → `heat` → `water` → `gas` → `geo` → `express`.
`blockChanged(x,y,z)` goes to `reads` and then to each engine that has claimed the block's section
(one hash probe each). Budgets: `budget.tickMillis` (GLOBAL, default 2 ms, the total for all
subsurface engines of **all** worlds; the host gives each world a slice in proportion to its due
work of the last tick, with a floor of 5 %) and `world.blockWrites` (WORLD, default 800 blocks/tick
shared by every writer). Served bulk reads are charged to the `caves` share.

Owner rule (2026-12-12): the simulation never blocks the server. Work that does not fit the budget
goes on in the next tick; nothing is skipped to save time. Passes made resumable so far:

- Heat: a change of a sprint's pace steps nothing at once. Each section keeps the pace its step
  was scheduled with (`heat.Paces`), steps no further than the change, and takes up the new pace
  from there; the domain's sections are made due at the change in budgeted pieces. The reshape
  queue, the re-basing after a change of the geotherm, and the delivery of the sources (each with
  its own time delivered up to) are budgeted too. A marked section is reshaped and re-based before
  it steps.
- Plumbing: a coarse sprint reads its column within the budget (`CoarseSprint.prepare`), and so
  does the forecast's model. The write-back is never forced: a save keeps the column and the
  cursor, and a cancel, new sprint, freeze or delete waits for it.
- Stress: the seismicity walks go on cube by cube from a queue; tests wait for them.
  `Seismicity.closest` keeps the n lowest margins in a heap; the heap compaction keeps its live
  entries in place and heapifies.
- Gas: the layer step goes over the patches one at a time, with a fixed step and direction, and
  resumes in the next tick; the rise and the publishing are budgeted and go round the patches.
- Geothermal: the touched features are worked off from a cursor.
- Lava: the sweeps stop where the engine's budget ends; the time not stepped is owed.
- Store: a synchronous read waits only for the writes queued for that path; closing one world
  does not wait for the writer (only stopping the server does). Listing the volcanoes waits only
  for their own folder.
- Forecast: building a job reads nothing. The model, the dike's path to the surface and the
  stressed zones run in the plumbing's step within its budget. `Forecast.immediate` shows the
  last zones and asks for new ones; they are worked out a load at a time.
- Deformation: a failure's or a body's ground movement is added row by row within the budget.
- Inspect: takes what the engines left of the world's slice (at least an eighth). Samples wait
  for the next tick when it is spent, and the overlay square is filled a cell at a time and sent
  when complete.
- Groundwater: the patches heat reaches are claimed within the budget.
- Dikes: the tip rises a cell layer per pass while the budget lasts (at least one pass a step).
  The time it has not risen through is kept on the dike (`pendingS`, saved) and used first in the
  next step; an exact sprint slows down while a dike is behind.
- Stress: a lap of shapes goes in the tracked map's own order, with no sort of every cell.
- Reservoirs: the labelling floods into scratch labels a budget's worth of cells at a time and is
  taken over in one go when complete; until then the old bodies stay. Refreshes go one reservoir
  at a time, round the stale ones, each summing and mixing in budgeted pieces. After a load the
  marks are drawn again a section at a time before the plumbing's clock moves.

- Serve: block writes go in batches within the serve budget; the rest wait for the next serve.
- Host work runs as jobs (`core.job`, see foundation-design 4.1): the v0 block queue and caldera
  rings, Gaia's site search (async chunk loads), the palette conversion, `debug section` and
  `debug dump` (files written on the store's writer), and remote calls.
- Water: a cap explosion clears the caps in memory at once; the claims and the breccia of its
  disc are worked within the budget.

Budgeted since (2026-12-12):

- Lava level: `create` no longer looks. It starts a look that is worked off a few columns per
  serve. A volcano made before the level is known is re-pinned to the world's geometry when it
  is found. Hosts start the look around the spawn when the world opens.
- Lava after a load: stored cells are taken up chunk by chunk within a share as large as the
  serve's. Unparking and re-showing a field go a budget's worth at a time.
- Freezing a field in a runtime only marks its cells; the rock is written by the serve.
- Coarse trace: a coarse dike's trace is marked one cell layer per pass (saved as `sprint.trace`).
- Guided start: the style solver runs on a worker (see foundation-design 4.1).
- Save: the heat and magma arrays are copied on the tick and encoded on the store's writer.
- Water: a patch's hydrothermal pass goes chunk by chunk within the budget. A save in the middle
  of a pass followed by a restart loses the rest of that pass.

Budgeted later the same day:

- Sheets: a delivery of a sheet's heat (`CoolPass`) weighs the walls, gives the heat and draws
  the marks again within the budget. The heat leaves the sheet cell by cell as it lands. A save
  in the middle owes the rest to the next delivery (`owedJ`).
- Hand-over: an ended sheet leaves its list at once and is handed to the cells a cell at a time
  (`HandOver`). The magma not yet handed over stays the sheet's, and is saved (`leftover`).
- Freeze: the plumbing's freeze queues the hand-overs and cools the cells a cell at a time
  (`PlumbingWorld.FreezeSweep`). The live model waits for it, as for a write-back. A volcano
  deleted meanwhile finishes it in `PlumbingWorld.leaving`.
  The domain's pools are not mixed during the sweep: a mix writes back the temperatures it read
  before, and would undo the cooling. The sweep runs passes until one finds no cell above its
  solidus.
- Water: a patch is derived a row at a time. A patch heat reached has its cells and the
  estimates past its edges derived before it is part of the field. Its edges and stability read
  the neighbours, so they come after it is linked. A sync `claim` finishes the derive at once.
  A derive the budget cut off is finished before the patch steps.
- Stress: a rebuilt Seismicity reads its ground patch and rings a row at least each step, then
  cell by cell while the budget lasts. The old field serves until then. With none (after a load) the first is read the same way, and the live model
  waits for it. A stress reader outside the step gets nothing until then.
- Region reads: the engines' load queues read and inflate region files on the store's writer
  (`LayerStore.request`, at most four at once). The parse stays on the tick. Under a budget
  without a clock (tests) the queue waits for the read, so runs stay deterministic. Heat sections of a
  read region are taken up a few per step; a section asked for before its turn is taken up then.
- Style: a kept style is solved again on a worker, and so is `vent <x> style`. The conduit goes
  on as it is until the solve is back.
- The worker also finds the range of aquifer inflow over which the solved configuration keeps the
  style (`StyleSolver.holds`). A result is taken while the inflow is still in that range, and no
  new check runs while it stays there. Before, the inflow had always drifted by the time a solve
  was back, so a kept style never took effect.
- Delete no longer saves the world; the next save writes it.
- Create no longer saves the world either: it writes only the new `volcano.json`, on the store's
  writer (`WorldRuntime.writeVolcano`).

Budgeted on 2026-12-13:

- Express: a sheet's new footprint is built a row at a time; the old shape stays drawn until it
  is complete. The sections it left or took are wanted again a budget's worth at a time.
- Water: a hydrothermal chunk does its lateral flow a level of cells at a time and then its
  columns one at a time; the lateral flow of the whole chunk ends before its first column. The
  sweep reads the clock at every chunk. A broken column whose patch is not there yet waits until
  the patch is derived within the budget. A patch's cells are derived one at a time.
- Sheets: the list of cells a delivery or a hand-over works on is built a piece at a time, from
  the sheet's geometry when the job began.
- Serve: the clock is read at every section of a chunk, since what the engines do with a section
  is not counted in work units.

Budgeted later on 2026-12-13, found by `TickGuardTest` (foundation-design.md, section 8):

- Conduits: a conduit's step is solved sub-step by sub-step (`MagmaSystem.begin`/`advance`). A
  step cut by the budget goes on at the next tick. Until it is done the plumbing world does nothing
  else and its clock waits, so no time is lost and the sub-steps are the same.
  An exact sprint's step could take thousands of sub-steps (about 15 to 25 ms).
- Water: a patch's edges, classing and stability go row by row; the heads' sub-steps resume.
  The claims of a patch are split from the work after them. A patch over failed rock queues its
  cells for projection a row at a time.
- The save: the engines' `beforeSave`, each volcano's file and the store's regions go a piece at
  a time; region and volcano snapshots are copies, encoded on the writer. A save finishes the
  conduit steps under way and prunes the magma cells' regions within the budget.
- Serve: the lava's terrain refresh and the world reads' flush go in batches.
- The coarse sprint's final read of the column resumes by layer.
- Region reads: a timed plumbing step does not wait for the disk. A magma section whose heat is
  still on disk, and the first stress field's ground, wait for a read off the world's thread
  (`HeatField.onDisk`, `SurfaceModel.onDisk`). Heat regions are parsed a section at a time.

Still unbudgeted (2026-12-13, measured by `TickGuardTest` on the owner's desktop). The owner
accepted the present level: the usual ticks stay within the budget and these are occasional
spikes. They wait for a later optimisation pass. Worst single call in brackets.

Steps of the engines done in one go:

- `Groundwater.explode` clears its whole disc at once (up to 46 ms).
- A blast claims and derives a whole water patch at once (5–11 ms).
- The groundwater's whole-patch transmissivity refresh (4–5 ms).
- One step of the expression engine in an exact sprint (up to 29 ms).
- `GasField.sweep` (20 ms); gas regions are parsed whole (2.5–4 ms).
- The tail of a plumbing step: `kinetics` / `MagmaCells.remove`, `stepDike`, `seismic`
  (4–10 ms). Also seen: `CoarseSprint.membership`, `Seismicity` / `StressField`, `GasField.face`.

Serve:

- `WorldReads.flushChunk` scans the whole pending column queue for every chunk it serves
  (3–4 ms, dozens of times in a save and reload). Needs the queue indexed by chunk.

Save:

- Save pieces done whole: `Plumbing.toJson`, `CoarseSprint.writingJson` (7–14 ms),
  `CoarseSprint.numbers`, `Geothermal.cratersToJson`, `MagmaCells.beforeSave` /
  `MagmaCells.drawn`, `LayerStore.saveIndex` (5–9 ms).
- The snapshot of a magma or surface region (`MagmaLayer.snapshot`, 5–9 ms). Copy-on-write
  would remove it.

Open and close:

- World open: the lava and settings are read on the calling thread (about 140 ms). Needs an
  asynchronous open phase.
- The ticks after an open: region reads and parses of the other layers (up to about 13 ms).
- World close: the rest of the save at once.

Structure:

- The engines' own resumable passes are not yet jobs on the shared `core.job` scheduler.
- `PlumbingWorld.leaving` has no minimum progress when the budget is spent (the same kind of
  bug as the first stress field had).
- `requestStyle` and the sync `styleOnReservoir` (no command uses them).

Test side:

- `TickGuardTest` fails on a busy desktop. Stalls of the whole process (8–20 ms, the watcher
  thread stands still too) break its one-outlier rule about once a run. Open question for the
  owner: excuse calls in which the watcher also stood still (reported, not failed), or run the
  guard only on an idle machine.
- The Fabric game tests share one world that grows from run to run. Budgeted work then does not
  finish within their 400-tick waits. Run them in a fresh world each time.
- Gradle hands test classes to forks without knowing their length, so one fork can get a long
  chain (`:core:test` 11–20 min). Balancing the slow classes would help.
- The engine floor (each engine gets at least a quarter of its share, `EngineSet.FLOOR`) stays:
  starving an engine drops physics for as long as an overload lasts.

`Diagnostics` (S1) is a host-free class of pure text reports — `cell(x, y, z)` (every raw value of
`Fields.sample`) and `engines()` (the `EngineStats` table) — so that the steps before the command
system can be debugged in game: until S6 each host calls it from a two-line hook in its existing
debug command; S6 binds the same methods to `/typhon debug cell|engines`.

### 1.2 Field geometry

```java
public record ScaleDomain(long ownerUid, GeoScale scale, int shift /*s*/) {}
public final class CellGrid {                       // pure maths on a ScaleDomain
    public CellGrid(ScaleDomain d);
    public int cellsPerSection();                   // (16 >> s)² × 16
    public int cell(int x, int y, int z);           // (y&15) << 2(4-s) | ((z&15)>>s) << (4-s) | (x&15)>>s
    public double dxM();                            // 2^s × horizontalMetresPerBlock
    public double dyM(int y);                       // elevationM(y+1) − elevationM(y): underground below the datum
    public double volumeM3(int y);                  // dx² × dy × volumeScale
    public double areaTopM2();                      // dx² × volumeScale
    public double areaSideM2(int y);                // dx × dy × volumeScale
    public int blocksPerCell();                     // 4^s
    public double blockVolumeM3(int y);             // volumeM3 / blocksPerCell
}
```

`GeoScale.cubicMetresPerBlock()` is never used below the datum. A face between cells a and b has
conductance `G = A_face / (d_a/(2 k_a) + d_b/(2 k_b))` with each side's own half-length, so faces
across the datum and across two domains are defined.

Domains outlive volcanoes. `Domains` is a table in `world.json` (`domains[]`: id, the pinned
`GeoScale` values, shift, the uid of the volcano that created it or 0); a section header stores the
domain **id**, which never changes, so a section always has a defined geometry. A section is
claimed with the domain of the nearest site at allocation. Deleting a volcano clears the owner uid
of its domains and nothing else: the sections keep their geometry and relax as ordinary rock, and a
domain row is dropped when no section refers to it (reference count kept per row). A re-scale of a
volcano (`WorldVolcano.set` of a pinned scale) freezes its magma to rock at the current temperature
and gives the volcano a new domain for sections claimed from then on; the old sections keep the old
domain and their heat (state is never reprojected and no energy is dropped). Flagged approximation:
where sections of different domains meet, a source is converted through the receiving section's
domain.

`SurfaceModel` — the top of the ground per column cell, needed where chunks were never seen:

```java
public final class SurfaceModel {                   // i16 per column cell, persisted in the layer field.surface
    public int topY(int x, int z);                  // observed floor, else the estimate below
    public boolean observed(int x, int z);
}
```

An observed floor (`WorldReads` floors, written through on every observation and kept across
unloads) always wins. Where no floor was ever observed the estimate is the nearest observed column
cell of the same 64 × 64 patch, else `scale.datumY` of the domain (a setting, not a constant).
Cells above `topY` are void. When an observation corrects the estimate: a cell that turns out to be
air gives its enthalpy above the background to the budget entry `lostToAirJ` (it would have been
lost through the surface) and is cleared; a cell that turns out to be rock starts at the
background. Both corrections are counted in `/typhon debug budget heat`.

### 1.3 Read facade

```java
public final class Fields {                         // O(1), allocation-free, background where no data
    public double temperatureC(int x, int y, int z);         // trilinear between cell centres
    public double surfaceTemperatureC(int x, int z);         // Shallow.shallowC, else lava rock, else climate
    public double peakC(int x, int y, int z);
    public double meltFraction(int x, int y, int z);  public double crystalFraction(int x, int y, int z);
    public double magmaFraction(int x, int y, int z); public double silicaWt(int x, int y, int z);
    public double ppm(GasSpecies s, int x, int y, int z);
    public double waterTableDepthM(int x, int z);     public double saturation(int x, int y, int z);
    public double steamFluxKgPerM2S(int x, int z);
    public long volcanoAt(int x, int z);              // uid of the nearest site whose plumbing or heat reaches the column, or 0
    public void sample(int x, int y, int z, FieldSample out);  // everything at once, for inspect
}
/** Immutable snapshots for listeners and entity tasks: no lock, at most one tick old. */
public final class FieldView {
    public boolean holds(int x, int y, int z);        // per-section bitset (lava field, expression, features)
    public float groundC(int x, int z);               // per column cell: Shallow.shallowC or lava rock
    public float airC(int x, int y, int z);           // groundC decayed with height; for buckets, items, spawns
    public int gasLevel(int x, int y, int z);         // GasHazard level 0..3 of the column cell
    public float acidDose(int x, int z);
}
```

`Fields` is used under the world lock (engines, commands, inspect). `FieldView` holds one volatile
reference per 64 × 64 patch and per section; `view.publish()` replaces the arrays of what changed
in this tick (copy on write, a few kB per changed patch), so a spawn or flow event costs two array
reads and never waits for a simulation step.

Other signatures are given with their models in section 2.

## 2. Models

Symbols: ρ density (kg/m³), c specific heat (J/kg/K), k conductivity (W/m/K), κ = k/(ρc), L latent
heat, K hydraulic conductivity (m/s), g = 9.81 m/s².

### 2.1 Materials and phase model (`field`)

`RockTable` — static arrays indexed by `BlockKind` ordinal; values from the hephaestus
`MaterialTable`:

The tensile column is the intact rock's (a laboratory sample). The crust breaks with the rock
mass's strength, derived from it by Hoek–Brown and GSI (`RockTable.tensileStrengthPa`,
`cohesionPa`; S8).

| Kind | ρ | k | c | log10 K | porosity | SiO2 wt% | H2O wt% | tensile MPa |
|---|---|---|---|---|---|---|---|---|
| BASALT | 2600 | 1.7 | 840 | −5 | 0.10 | 50 | 0.5 | 15 |
| ANDESITE | 2600 | 2.0 | 840 | −7 | 0.08 | 58 | 0.5 | 15 |
| RHYOLITE | 2450 | 2.5 | 850 | −8 | 0.05 | 72 | 0.5 | 15 |
| OBSIDIAN | 2400 | 1.3 | 840 | −10 | 0.01 | 72 | 0.3 | 15 |
| GRANITE | 2650 | 3.0 | 790 | −10 | 0.01 | 72 | 0.5 | 15 |
| DIORITE | 2800 | 2.5 | 820 | −10 | 0.01 | 58 | 0.5 | 15 |
| GABBRO | 3000 | 2.2 | 840 | −10 | 0.01 | 50 | 0.3 | 15 |
| ROCK (stone family, the generic crust) | 2650 | 2.5 | 800 | −8 | 0.03 | `rock.crustSilica` (66) | 1.0 | 15 |
| DENSE_ROCK (deepslate family) | 2850 | 2.5 | 800 | −10 | 0.01 | `rock.deepCrustSilica` (58) | 0.5 | 15 |
| SEDIMENT (sandstone, tuff, terracotta) | 2400 | 2.5 | 900 | −6 | 0.15 | 66 | 3.0 | 5 |
| SCORIA | 1500 | 0.5 | 900 | −3 | 0.50 | 50 | 0.5 | 1 |
| ASH | 1000 | 0.3 | 900 | −4 | 0.55 | 60 | 1.0 | 0.5 |
| GRAVEL | 2000 | 1.5 | 900 | −3.5 | 0.30 | 66 | 1.0 | 0 |
| SAND | 1800 | 1.2 | 900 | −4 | 0.35 | 80 | 0.5 | 0 |
| SOIL | 1500 | 0.8 | 1200 | −5 | 0.45 | 66 | 5.0 | 0 |
| CLAY | 1800 | 1.2 | 1100 | −9 | 0.40 | 60 | 8.0 | 0 |
| SULFUR, POTENT_SULFUR, SULFUR_SPIKE | 2000 | 0.27 | 710 | −8 | 0.10 | — | — | 1 |
| CINNABAR | 2700 | 2.0 | 800 | −8 | 0.03 | — | — | 10 |
| LAVA, MOLTEN_CRUST (`magma_block`) | from the magma cell | | | no water | 0 | | | |
| AIR, WATER, VEGETATION, OTHER, ICE, SNOW | void: k 0, K 0, porosity 0 (insulate, carry no groundwater) | | | | | | | |

Rows for DIORITE, ROCK, DENSE_ROCK, SAND and CINNABAR are not in hephaestus and are chosen here
from its neighbours (flagged); SEDIMENT and OBSIDIAN are the hephaestus rows. The SiO2 and H2O
columns (bound water that assimilation mixes into the melt) are not in hephaestus at all: chosen,
flagged. The generic crust decides where every vanilla chamber evolves, so its silica is a WORLD
setting, not a table constant: `rock.crustSilica` 66 wt% (upper continental crust, Rudnick & Gao
2003, *(verify)*) and `rock.deepCrustSilica` 58 wt%. Consequence, stated: a basaltic body in stone
drifts towards andesite and dacite as it assimilates, at a rate limited by heat; S3 reports the
silica drift of the default site over `gaia.siteAge`, and a server that wants basaltic volcanoes to
stay basaltic lowers `rock.crustSilica`. The stone/deepslate density step (2650 → 2850) is what
gives a level of neutral buoyancy in a vanilla crust; S3 has a parameter-sweep test on it (section
11). Deeper than `water.weatheredDepth` (default 50 m, flagged) hydraulic K follows
`log10 k[m²] = −14 − 3.2 log10(z_km)` (Manning & Ingebritsen 1999, *(verify)*), capped by the
table value.

`BlockKind` after this stage — writable: `AIR, WATER, LAVA, MOLTEN_CRUST, BASALT, ANDESITE, RHYOLITE,
SCORIA, ASH, OBSIDIAN, GABBRO, DIORITE, GRANITE, SULFUR, POTENT_SULFUR, SULFUR_SPIKE,
CINNABAR`; read-only: `ORE, ROCK, DENSE_ROCK, SEDIMENT, SOIL, SAND, GRAVEL, CLAY, ICE, SNOW, VEGETATION,
OTHER`. Both `ground()` switches (`HostWorld.ground`, `LavaWorld.ground`) become exhaustive with no
`default`, and a core test asserts every kind is classified. Host palette (flagged choice, one table
line per host): `GABBRO → minecraft:smooth_basalt` (blackstone is `SCORIA` already, and a block
reads back as one kind), `DIORITE → diorite`, `GRANITE → granite`; mush is `MOLTEN_CRUST`, which is
`magma_block` already (no separate `MAGMA_BLOCK` kind, see "S4 as built").

`PhaseModel` — the one phase diagram. `LavaRheology` and `MagmaSystemConfig` delegate to it from S3
(their own liquidus/solidus fields and constants are deleted; tests are re-baselined on purpose).

```
T_liq(S, w) = 1250 − 11.1 (clamp(S, 45, 77) − 48) − ΔT_w(w)        [°C]   (existing MagmaSystemConfig curve)
T_sol(S, w) = clamp(1000 − 11.1 (S − 48), 700, 1000) − 0.5 ΔT_w(w)
ΔT_w(w)     = 40.4 w − 2.97 w² + 0.0761 w³,  w = dissolved H2O wt%  (Médard & Grove 2008, (verify))
f_melt(T)   = clamp((T − T_sol)/(T_liq − T_sol), 0, 1)^b,  b = 1 − 0.5 felsic(S)   (Huber et al. 2009 form, (verify))
X           = 1 − f_melt                                           crystal fraction
H(T)        = ρ c T + ρ L f_melt(T),  L = 4e5 J/kg                 volumetric enthalpy [J/m³]
```

```java
public final class PhaseModel {
    public static double liquidusC(double silicaWt, double waterWt);
    public static double solidusC(double silicaWt, double waterWt);
    public static double meltFraction(double tC, double silicaWt, double waterWt);
    public static double enthalpyJPerM3(double tC, double rhoC, double rho, double silicaWt, double waterWt);
    /** Inverse of enthalpy: closed form where b = 1, three Newton steps otherwise; monotone. */
    public static double temperatureC(double hJPerM3, double rhoC, double rho, double silicaWt, double waterWt);
    public static BlockKind plutonic(double silicaWt);   // < 52 GABBRO, < 63 DIORITE, else GRANITE (the TAS limits LavaRheology.rock uses)
}
```

This removes the hephaestus 0.58 crystal cap: a body can lock up and freeze. `WaterSaturation`
(IAPWS-IF97 region 4 backward equation, standard atmosphere), `CylinderConduction` (Carslaw &
Jaeger table and asymptotes) and `CrustColumn` (layered lithostatic pressure, inverse, mean density)
are ported from hephaestus unchanged as pure static functions.

### 2.2 Heat field (`heat`)

State per cell: volumetric enthalpy `h` **above the enthalpy of the cell's background
temperature** (float, J/m³; stored bit-exact, never quantised; as built in S1, see "S1 as built"
in section 12 for why it is not the absolute enthalpy), host
material (`byte`, `BlockKind` ordinal of the majority of the cell's blocks), `peakC` (float; highest temperature reached). Temperature is
derived: `T = PhaseModel.temperatureC(h, …)` with the cell's composition (rock silica from
`RockTable`, or the magma cell's bulk values).

```
∂h/∂t = ∇·(k_eff ∇T) − ρ_w c_w u·∇T + q_src − q_boil + q_condense
k_eff  = σ_κ × harmonic(k_i, k_j) × Nu,     σ_κ = speed.heatConduction × speed.plumbing
ρc     = ρ c_rock + porosity × sat × (1 − steam) × ρ_w c_w
```

`σ_κ` is read through one accessor, `ScaleDomain.conductionSpeed()`, and every analytic user of a
diffusivity in the slow domain takes it from there too: the solidification of stalled sheets and
their wall flux, the freezing of a quiet conduit, `CylinderConduction` and the reservoir wall flux.
Fast events are solved wholly in real physical time with the plain κ (2.6 "Pace"). Flagged: σ_κ
applies to the whole domain, so ground warmed by surface lava also relaxes faster in the heat field
(the lava field itself is not scaled). `Nu` already
contains the hydraulic conductivity, which carries `speed.hydrothermal` once (2.4); it is not
multiplied again.

- Conduction: explicit, flux form over the six faces with the conductance of 1.2. Stability
  `Δt ≤ 0.4 / (2 κ_eff (2/dx² + 1/dy²))`, about 1e8 s at vanilla scale and speed 1; it only binds
  when the speed knob or the Nusselt factor is large, and then sets the section's rate class.
- Background: `T_bg(x,y,z) = T_surface(x,z) + heat.geothermalGradient × depthM`, default 30 K/km
  (hephaestus). `T_surface` = `HostWorld.climate` temperature of the column minus 6.5 K/km above the
  datum. Unallocated cells read as background and cost no memory. `LavaConfig.ambientC` (25 °C
  constant) is replaced by `T_surface` for new lava ground entries.
- Top boundary, at `SurfaceModel.topY`: Robin, 20 W/m²/K to air, 500 W/m²/K under standing water
  (hephaestus values).
- Surface lava is a source, not a boundary value. `LavaField` keeps its half-space ground loss (the
  flux `k ΔT / √(π κ t)` it already integrates per column; a 40 m cell cannot resolve that boundary
  layer), and `LavaWorld` implements `HeatSource`: the joules each column removed from its lava since
  the last delivery are added to the rock cell under it, summed over the cell's block columns, so
  there is no question of which column is sampled and nothing is read from inside a heat step. A
  column covered by lava or by a slab still above the cell temperature has its Robin face closed
  (the lava field already books that loss to air or water). When a column freezes, the slab becomes
  rock of the cell: its sensible heat above the cell temperature is delivered once. From then on
  `LavaGround`'s erf profile is only the sub-cell **readout** of where that heat sits
  (`LavaWorld.rockTemperatureC`, used by `Fields.surfaceTemperatureC`), not a second energy path.
  The lava field's `groundC` (how warm the ground under new lava is) reads
  `max(slab readout, heat cell temperature)`. `LavaWorld.sections()` reports the sections under
  columns that delivered heat, so they are allocated and woken. Flagged: the cell-mean temperature
  under-estimates the early loss of a fresh slab to air; the readout hides this from players.
- Bottom boundary, at the melt-source level (the bottom of the generated world): Dirichlet. Outside
  a supplied site it is the background value, so unallocated cells stay exact. Inside the footprint
  of a `MeltSource` (2.6) it is the supply magma's temperature; the joules that enter are booked as
  `sourceConductedJ`. The crust above a supplied site is therefore pre-heated from below, which
  dikes then travel through. The field makes the bottom row of sections exist over the whole
  footprint (`Bottom.footprints`, S8), so all of it conducts from the start.
- Sources (`HeatSource`), all in joules so that energy is booked:

```java
public interface HeatSource {                       // S1's source interface; S3 implements it for plumbing
    /** Adds what the source delivered between two clock times into the field through {@code sink}. */
    void deliver(double fromS, double toS, HeatSink sink);
    /** Sections the source touches, so they are allocated and kept awake. */
    void sections(LongConsumer sectionKeys);
}
public interface HeatSink { void addJ(int x, int y, int z, double joules); double temperatureC(int x, int y, int z); }
```

  Conduit wall loss `q = k ΔT / r × CylinderConduction.flux(κ t / r²) × 2π r dy` per cell along the
  conduit; thin sheets (dikes and sills) by their Stefan flux (2.6); lava (above);
  `addSurfaceHeat(x, z, J)` for ash, bombs and pyroclastic flows later. Resolved magma is not a
  source: magma cells are cells of the same field.
- Advection, Nusselt, boiling and steam are added by S2 (section 2.4).

`HeatField` API: `temperatureC`, `peakC`, `addJ`, `addSource(HeatSource)`, `removeSource`,
`claim(sectionKey, ScaleDomain)`, `section(key)`, `profile(x, z, yFrom, yTo, double[] out)`,
`sectionsActive()`, `stats()`.

### 2.3 Groundwater (`water`)

One head per column cell (the 2^s × 2^s footprint), Dupuit unconfined:

```
S_y ∂h/∂t = ∇·(T ∇h) + R − Q_boil − Q_spring − Q_conduit
T_face    = harmonic(K_a, K_b) × mean saturated thickness    (K carries speed.hydrothermal, 2.4)
S_y       = porosity of the near-surface material (RockTable), 0.1 where unknown
```

Inputs in priority order (decision 6):

1. Surface water: a column cell is `FIXED_SURFACE` (fixed head at the water surface) when at least
   half of its block columns have `reads.water(x,z) > 0` **and** it belongs to a connected cluster
   of at least `water.minBodyCells` such cells (default 4, about 64 blocks of water surface;
   flagged). Smaller water — a puddle, a player's bucket, a farm channel — is ignored: it is neither
   a fixed head nor a source.
2. Vanilla aquifers: `CaveObserver` (below) found water under the surface floor of the column. A
   water run with air above it is an exact water surface → fixed head at that level
   (`FIXED_AQUIFER`). A fully flooded cave (rock above the highest water block, the common vanilla
   case) only proves that the head is at least that high → a one-sided constraint
   `head ≥ level` (`AQUIFER_FLOOR`), applied in the solver as a projection after each sweep. Both
   are cached in the `WorldReads` channel `aquiferY` (with the flag) and persisted in the layer so
   they survive unload. Fabric may answer the optional
   `HostWorld.aquiferLevel(x, y, z)` from the generator (default `UNKNOWN`; open: only if cheap).
3. Otherwise: initial head `datum + f (surface − datum) − water.initialDepth` with the topography
   factor `f` of Haitjema & Mitchell-Bruker 2005 (hephaestus `waterTableTopographyFactor`), then
   relaxed under recharge `R = precipitation × infiltration`, `infiltration = min(1, K_top / rate)`.
   `precipitation` = `HostWorld.climate` downfall (0..1) × `water.rainMax` (default 2 m/yr, flagged
   mapping). The surface is `SurfaceModel.topY`; a column whose floor was never observed uses the
   estimate and is flagged `ASSUMED` until an observation replaces it (its head is then re-seated
   by the same formula; the difference is booked in `WaterBudget`).

Permeability comes from the heat lattice's material column where a section is allocated, else from
`reads.surfaceKind` down to `water.weatheredDepth` and the generic crust below. Bottom-of-world lava
is world-gen decoration: `LAVA` at or below the observed lava level is treated as impermeable crust
unless the column belongs to a `MeltSource`. Since S8 step 4 the column's structure (fractures, lava
rock, breccia, seal, dams) changes that, with one transmissivity along x and one along z.

Solver (as built in S2, see "S2 as built"): explicit flux-form steps with the transmissivity frozen
over a look, on active patches only; patch step interval half of `S_y dx² / ΣT_face` of the
tightest cell, in the same due heap/rate-class scheme as heat. A patch whose largest |Δh| is below
1 mm doubles its step and wakes on a boundary change, boiling, a conduit or a new observation. Columns never
observed keep their initial head. There is no global solve. A `WaterBudget` (rain, fixed-head
exchange, boiled, conduit, spring, pools) is kept per patch; its imbalance is printed by
`/typhon debug budget water`.

Groundwater never floods anything: the only water blocks ever written are feature pools (2.9),
debited from the head.

```java
public final class Groundwater implements Engine {
    public double headM(int x, int z);               public double tableDepthM(int x, int z);   // real floor of the block column − head
    public double saturation(int x, int y, int z);   // 1 below the table, capillary ramp above
    public double darcyM3PerS(long cellA, long cellB);
    public void withdrawKg(int x, int z, double kg);  // boiling, conduit, pools
    public Aquifer conduitAquifer(int x, int z, double topM, double bottomM); // the wetted ground a conduit crosses, 2.6
    public WaterBudget budget(long patchKey);
}
```

`CaveObserver` (engine `caves`) is the **only** place bulk block reads come from. It files
`WorldService.requestSection` for loaded sections near sites, active patches, heat sections and
sections awaiting reconcile (these first), at most `water.scanSectionsPerTick` (default 4) per tick
and inside the `caves` time share, whichever binds first (as built the limit is enforced in
`WorldService` on every bulk section read of the tick, whoever asked). The served read
(`HostWorld.readSection(sx, sy, sz, byte[] kinds4096)`) is passed to every engine through
`Engine.sectionObserved`, so one read serves: the heat section's material bytes, `SurfaceModel`,
magma reconcile (section 5), flooded-cave levels (highest water run under the surface floor, with
the exact/floor flag of input 2), and lava pockets above the world lava level (LAVA with
`y > lavaLevelY`, where the lava level is known), recorded as Gaia candidates.

Host cost of `readSection` (the present Paper `BukkitWorld.kind` is a `getBlockAt` per block, far
too slow for 4096 blocks): Paper takes one `ChunkSnapshot` per chunk and tick (requests are served
chunk by chunk, so the sections of one chunk share it) and maps `Material.ordinal()` through a
prebuilt `byte[]` kind table; an empty section is answered from `isSectionEmpty`. Fabric reads the
`LevelChunkSection` palette directly with a per-palette-entry kind cache and the `hasOnlyAir`
shortcut. `ExpressionBenchmark` and `/typhon debug engines` report the cost per section on both.

`Shallow` — per column cell, the sub-cell near-surface state that features and effects read
(hephaestus resolves the top metres with thin levels; a 10–40 m cell cannot):

```
shallowC   steady balance at the shallow depth R = geo.reservoirDepth (10 m):
           k (T_cell − T_s)/(d/2) + L_v × steamCondensed = h_top (T_s − T_surface)
sat        liquid saturation w = clamp(0.5 + (R − d_table)/(2R), 0, 1)     (hephaestus ramp, flagged in 2.12)
steamFlux  kg/m²/s leaving the ground (2.4)
```

### 2.4 Hydrothermal advection, boiling and steam (in `heat`, S2)

`speed.hydrothermal` multiplies the hydraulic conductivity `K`, the vapour mobility and the
recharge, once; Darcy flux, transmissivity, boiling resupply and the conduit inflow use that `K`
and are not scaled again. The Rayleigh number is computed from the unscaled `K` (whether a column
convects does not depend on the pace) and the multiplier is applied to the convective part
`(Nu − 1)` of the conductance (as built in S2).

- Lateral advection: Darcy flow per face from groundwater heads, `q = −K ∇h`,
  upwind `ρ_w c_w q A (T_j − T_i)`, only below both water tables and outside melt; clamped to 0.2 of
  the smaller cell's heat capacity per step (hephaestus). The net converging volume of a column is
  routed up or down its saturated segment so converging flow rises.
- Convection: porous Rayleigh number over the contiguous saturated permeable span of a column,
  `Ra = ρ_w c_w α K ΔT H / λ` (α = 7e-4 1/K, water near 100 °C; flagged in 2.12), `Nu = clamp(Ra / 40, 1, 200)` (Lapwood criterion
  4π² ≈ 40; cap 200 flagged) applied to the vertical conductance of those cells.
- Boiling: a saturated cell with `T > T_bp = WaterSaturation.boilingPointC(p_atm(elevation of the table) + ρ_w g d)`
  makes steam `m = min(pore water, Darcy resupply ρ_w K A Δt, (h − h(T_bp)) V / L_v)`, `L_v = 2.26e6 J/kg`.
  No boiling at or above the critical point (373.946 °C, 22.064 MPa), in cells with melt, or above
  the table.
- Steam heat pipe: the steam rises through the column and condenses in the first cell below its
  boiling point, releasing `L_v` there (never raising that cell above its boiling point; the rest
  rises on); what reaches the top leaves as `steamFlux`. The rate is capped by the vapour mobility
  `ṁ ≤ k_perm ρ_s (ρ_w − ρ_s) g / μ_s × A`.
- Who steps it: boiling and the steam and gas pass are a **column operator of the water engine**,
  run at the step of the column's patch, not inside a heat-section step. It reads the current `h`
  of the column's cells and applies its result as booked additions and removals through `HeatSink`
  (the same primitive as any source), waking the sections it touched. A column may therefore cross
  sections of different rate classes without touching their pairwise face exchange; the boiling
  resupply time enters the rate class of the patch and of the sections it boils in. This, not conduction, is what
  makes a surface anomaly appear in hours to days. Boiled mass goes to `Groundwater.withdrawKg`.
- Gas rides the same upward pass (2.5).

### 2.5 Gas (`gas`)

Species: `H2O` (budget only; visible as steam), `CO2`, `SO2`, `H2S`. `GasBudget` per volcano in kg
per species: exsolved in reservoirs, leaked through roofs, vented by conduits, scrubbed, deposited
as sulfur, released to air, ventilated. `/typhon debug budget gas` prints it and the imbalance.

Subsurface path (inside the steam pass): gas injected at a cell (`GasField.injectSubsurface`) rises
through the column. In saturated cells below boiling SO2 is scrubbed,
`m_scrub = m (1 − exp(−L_sat / gas.scrubLength))` (default 100 m; Symonds et al. 2001 concept,
value flagged); scrubbed sulfur accumulates as `sulfurKgPerM2` of the column, the source of sulfur
deposits and potent sulfur. Sulfur speciation where the gas leaves the ground:
`SO2/(SO2 + H2S) = clamp((T_path − 100)/300, 0, 1)` on the mean path temperature (hephaestus lerp,
empirical, flagged).

Surface field: one ground-hugging layer of height `H = gas.layerHeight` (default 10 m, flagged) per
column cell, `float` kg/m³ per species, active patches only:

```
∂C/∂t = D ∇²C − ∇·(C u_d) + E/(A H) − C w_e / H
D     = gas.eddyDiffusivity (5 m²/s, flagged)
u_d   = −sqrt(g' H) × slope_hat × min(1, |slope| / 0.05),   g' = g (ρ_mix − ρ_air)/ρ_air
w_e   = gas.entrainment (0.01 m/s, flagged; later from weather)
```

`speed.gasDiffusion` ("speed of gas moving through the ground") scales the **subsurface** path only.
Gas that is not carried by steam crosses the column at the buoyant Darcy speed
`v_g = k_perm (ρ_w − ρ_g) g / μ_g × speed.gasDiffusion`; it is held per column as mass in transit
and released at `inTransit × v_g / L` (one box per column and species, O(1)). The surface layer is air and runs in
real physical time, so a steady surface concentration is the same at every speed; only the delay
between exsolution and arrival changes. The slope for `u_d` comes from `SurfaceModel` (zero where
neighbours are only estimated).

The dense-gas drift replaces the hephaestus pooling multiplier: CO2 fills hollows by transport.
`ppm(species, x, y, z)`: layer value within `H` of the floor, `exp(−(y − floor)/H)` above; in a cave
under the column, the column's subsurface flux converted with the same `H` (flagged as coarse).
A patch with no source and a maximum below 1 ppm is freed.

```java
public final class GasField implements Engine {
    public void injectSubsurface(int x, int y, int z, GasSpecies s, double kg, long volcanoUid);
    public void injectSurface(int x, int z, GasSpecies s, double kg, long volcanoUid);
    public double ppm(GasSpecies s, int x, int y, int z);   public double sulfurKgPerM2(int x, int z);
    public double acidDosePpmS(int x, int z);               public GasBudget budget(long volcanoUid);
}
```

### 2.6 Magma plumbing (`plumbing`)

Per volcano, `Plumbing` holds: one `Site`, an optional `MeltSource`, lists of `Dike`, `Sill` (molten
only) and `ConduitState`, links to the `Reservoir`s it feeds or erupts from, the `ControlMode`.
Reservoirs belong to the world (`PlumbingWorld`), because the magma lives in the world's field:
`MagmaCells` of heat sections, per cell `m` (volume fraction of resolved magma, 0..1), bulk
`silica`, `h2o`, `co2`, `s` (wt%), `sheetM` (volume fraction held by thin sheets crossing the cell,
display and volume booking only), `bodyId` (short), flags, `shown` mask (S4). The enthalpy of
resolved magma is the heat field's `h`: one field, one temperature.

```java
public final class Plumbing {                        // one per WorldVolcano; stepped by PlumbingWorld
    public ControlMode mode();          public void mode(ControlMode m);
    public Site site();                 public MeltSource source();          // null: no supply here
    public List<Dike> dikes();          public List<Sill> sills();
    public List<Reservoir> reservoirs();public List<ConduitState> conduits();
    public double supplyRateM3PerS();   // measured: volume delivered by dikes, running mean
    public double reposeEstimateS();    // V_s β_s ΔP_c / Q of the source, shown in dumps
    public EruptionDriver.Tick lastTick();
    public void intrude(Intrusion kind /*DIKE, SILL*/, double volumeM3, double depthM);   // by hand, both modes
    public ConduitState open(String vent, FeedChoice feed);   public void close(String vent);   // start / stop, 2.8
    public AgeJob age(double years);    // "Ageing"
    public MagmaBudget budget();        // mass, enthalpy and volatiles: supplied, manual, erupted, frozen, assimilated, breached, removed by players
    public void drainEvents(Consumer<PlumbingEvent> to);
}
public sealed interface PlumbingEvent {
    record FlankBreakout(int x, int y, int z, double strikeRad, int lengthBlocks, String ventName) implements PlumbingEvent {}
    record EruptionStarted(String vent) implements PlumbingEvent {}
    record EruptionEnded(String vent) implements PlumbingEvent {}
    record RoofCollapse(int reservoirId, double volumeM3) implements PlumbingEvent {}
    record Quake(SeismicEvent event) implements PlumbingEvent {}
}
```

**Site and melt source.** `Site(uid, x, z, supplyM3PerS, Magma supply, stressAzimuthRad)`. The
world-bottom lava layer is the top of the deep melt everywhere, but it is a source only at a site.
`MeltSource` sits at the bottom of the domain, elevation −`scale.meltSourceDepth`. That is block
`WorldProfile.lavaLevelY` where a lava level was observed; the source itself is simulation state
and needs no lava blocks, so in a world without a lava layer (superflat, nether-like, custom) the
foundation's `GeoScale` rule for the bottom applies, and where it cannot derive one (`scale.underground`
must be explicit) creating a site is refused with a message naming that setting. Its footprint, for
the heat bottom boundary (2.2) and for where dikes leave it, is a disc of the equivalent-sphere
radius of `V_s`.

```
dP/dt = (Q_supply − Q_dikes) / (V_s β_s),   V_s = plumbing.sourceVolume (1e10 m³, unobservable, flagged)
β_s   = plumbing.meltCompressibility (1e-10 /Pa) + 3/(4 μ) (cavity, McTigue 1987),  μ = rock.shearModulus
Q_supply = plumbing.supply × speed.plumbing
```

`plumbing.supply` (m³/s) is a boundary condition of the site, like the composition; 0 means no
source. A dike nucleates when `P_over ≥ 2 × tensile(rock at the source top)` (hoop stress, Tait et
al. 1989), so supply arrives as discrete, physics-timed pulses of `V_s β_s ΔP_c` (about 1e8 m³ at
the defaults). `plumbing.sourceVolume` therefore sets the pulse size and, with the supply, the
repose `V_s β_s ΔP_c / Q`: it is the one unobservable parameter with that much influence, it is
flagged as such in 2.12, and `plumbing` dumps print the repose it implies so that nobody mistakes
it for a hidden timer. The supply rate shown in dumps is the measured mean of the delivered volume.
The Gaussian wall-strength roll is deleted.

**Pace.** With the defaults one pulse leaves the source every 2.1e9 s, 66 simulated years; at the
default `scale.time` (3.6 s per tick, 72 × real time) that is about 11 months of server uptime, and
one heat cell warms through in `d²/κ` ≈ 50 simulated years. Left alone, a dynamics volcano would do
nothing a player ever sees, and the baked aureole of decision 4 would exist only as an ageing
product. Decision (**owner to confirm the default**): `speed.plumbing` (VOLCANO, LIVE, default
1000) multiplies, together,

- the supply `Q_supply`;
- the conduction coefficient of the volcano's domain (`σ_κ`, 2.2) and every slow analytic user of
  it: solidification of stalled sheets, their wall flux, reservoir wall flux, freezing of a quiet
  conduit;
- the slow kinetics inside a body: crystal settling velocity, wall creep rate, bubble outgassing.

All of these are rates of the same slow system, so scaling them by one factor is exactly a faster
clock for that system: the incubation ratio (heat supplied against heat conducted away), the
compositions and the eruption sizes are those of speed 1. Not scaled, because they are fast and
compete only with each other: dike and sill propagation including the freezing test of a moving
tip, magma flow through connections, conduit flow and its wall heat balance while erupting, the
eruption itself, elastic response, and everything outside plumbing (groundwater and gas have their
own multipliers). Stated consequences: repose shrinks by the factor while an eruption lasts as long
and erupts as much as before; at 1000 a pulse comes every ~8 hours of uptime and a cell of aureole
bakes in about 6; a reservoir still needs many pulses, which is what `gaia.siteAge` covers.
`speed.heatConduction` alone still exists and does change the incubation ratio; its description
says so. Flagged assumption: separation of time scales (a fast event is short against the scaled
slow times); S3 reports the ratio for the default site.

**Thin sheets.** A dike or sill is far thinner than a cell (1–5 m against 40 m). Averaged into the
cell it would be below the solidus at once, while its object still said "molten". So a `Sheet`
(the common state of `Dike` and `Sill`) owns its magma while it is thin: volume, area, mean
thickness, composition and its **own** enthalpy, hence its own temperature and crystal fraction
through `PhaseModel`. It is a `HeatSource`:

```
flux per face   q(t) = k (T_sheet − T_wall) / sqrt(π κ t_age)        (half-space; Carslaw & Jaeger)
delivered       2 q A Δt leaves the sheet's enthalpy and enters the crossed cells by area share
solidification  t_s = (w/2)² / (4 κ λ²),  λ from exp(−λ²)/(λ(1 + erf λ)) = L√π/(c (T_m − T_wall))   (Turcotte & Schubert 4.18)
```

`T_wall` is the heat-field temperature of the crossed cells, so each sheet warms its walls and the
next one loses heat more slowly; when the wall approaches the solidus `t_s` grows without bound and
sheets stop freezing. That is thermal incubation (Annen et al. 2006) with no rule of its own, and
it is also the freezing criterion of sills, which the first draft lacked. Deliveries follow the
`√t` decay on a geometric schedule (about 30 per sheet life), not every tick. A sheet has exactly
one of three ends, and the magma has one owner at any time:

1. Its crystal fraction passes lock-up → it stops being a connection; below the solidus → `FROZEN`:
   its volume and remaining enthalpy are handed to the cells as plutonic `m`, the object is dropped.
2. In a cell where molten sheets fill at least half the cell (`sheetM ≥ 0.5`), or whose rock has
   itself passed its solidus, that part of the sheet (volume, enthalpy, composition) is handed to
   the cell through `MagmaCells.intrude`: the cell is now resolved magma and can join a reservoir.
3. It merges into a reservoir it reached (below).

S3 reports the simulated incubation time beside the closed form
`t_inc = π k² (T_sol − T_0)² / (4 q² κ)`, `q = ρ v (c ΔT + L)/2`.

**Dike** (parametric sheet; hephaestus `DikePropagation` port in `DikeMechanics`): path polyline in
metres, tip, breadth `b`, opening `w`, state
`{PROPAGATING, LATERAL, ARRIVING, STALLED_MOLTEN, FEEDING_SILL, FROZEN, ERUPTING}`, arrest cause,
`stalledS`.

```
drive      ∫ (1 − ρ_m(P)/ρ_rock) dP along the path, 8-point Gauss–Legendre;
           ρ_rock from a CrustColumn built from block kinds (persisted per site as a layered profile,
           so ascent under unloaded chunks works); ρ_m with closed-system exsolution of H2O, CO2, S
opening    w = (1 − ν) P_mean b / μ                                   (Pollard 1987)
speed      min(laminar (πw/4)² G / (12 η), turbulent Blasius)         (Lister & Kerr 1991)
TOUGHNESS  K_I = ΔP sqrt(π b / 2) < K_c = plumbing.fractureToughness (10 MPa·m^0.5)
NEUTRAL    tip buoyancy drive ≤ 0 (level of neutral buoyancy)
FROZE      speed < H / t_s with the plain κ (a moving tip is a fast event);  T_wall = mean of 8 HeatField samples along the path
```

Because the wall temperature is read from the heat field, earlier intrusions pre-heat the path and
later dikes travel further. The tip advances in distance sub-steps of at most one cell (a tip
crosses a block in seconds on the default clock), bounded by `speed × Δt`.

Where a dike starts and which way it goes are computed, not fixed:

- Nucleation point: the boundary cell of the body where the excess of magma pressure over the
  wall's confining stress, `P_ref − ρ_m g (z − z_ref) − σ_lith(z) − tensile`, is largest. For
  buoyant magma that is the roof; for magma denser than its wall rock (a body sitting above its
  neutral level) it is the floor or the side, and the dike leaves sideways.
- Direction: up while the buoyancy drive is positive. At the neutral level with pressure to spare
  but not enough to lift the roof, the dike turns `LATERAL`: a blade propagating along strike at
  that level, driven by the source pressure minus the viscous loss, along the strike its tip
  last took. It erupts where falling terrain meets it, which is how vents far down a flank arise.
- Plane and path (S8 step 3, `stress.DikePlane`): at the body and at each cell the tip enters, the
  dike opens normal to σ3 of the stress field without its own term (Anderson 1951; Maccaferri et
  al. 2011), and rises up the dip of that plane. A failed plane is taken instead where the magma
  pressure exceeds the normal stress on it (Delaney et al. 1986). Where σ3 is not resolved (σ2 and
  σ3 within the 0.01 MPa trigger floor) the dike keeps the nearest plane; a new one starts on
  `site.stressAzimuthRad`. On flat ground that is a vertical dike along the azimuth. Under an
  edifice the load's shear tilts σ3, so the dike leans towards the summit (Pinel & Jaupart 2000;
  Muller et al. 2001); over a pressurised chamber its hoop tension makes the strike radial
  (Nakamura 1977). A plane dipping less than 45° stops the dike (it settles; a sill may open).
  The blade keeps the strike it started with, one vertical rectangle between its base and its
  tip; only the tip turns (flagged).
- Starting breadth: the horizontal extent of the nucleating boundary patch whose excess is within
  10 % of the maximum, at least one cell (flagged closure).
- Which path takes new excess: the one that needs the least overpressure. An open molten dike
  needs only its viscous loss, so it takes excess before a new fracture forms; this is the rule,
  not a preference written into code.
- `plumbing.maxMoltenDikes` (default 8) is a performance cap. When it is reached no new fracture
  opens: the excess is **not** discarded, it stays as overpressure of the body, goes into the
  existing molten paths and into wall creep, and `EngineStats`/`plumbing` report `dikeCapHits`. A
  volcano that reports hits is being distorted by the cap; the documentation says to raise it.

Outcomes (all decided by the above):

1. The tip enters a cell that belongs to a reservoir (of any volcano) → the dike merges; its volume
   and enthalpy recharge that reservoir. While molten the dike is a connection (below).
2. Stalled molten with magma pressure above `σ_v + tensile` → becomes a `Sill`.
3. Stalled otherwise → `STALLED_MOLTEN`, retried with new excess each step, until the sheet freezes.
4. The tip reaches the surface (`SurfaceModel.topY`) → a `ConduitState` opens there. Inside the main
   vent's crater it feeds that vent; elsewhere core raises `PlumbingEvent.FlankBreakout` and adds a
   vent record (`EruptionDriver.opensOnFlank`, `MagmaSystem.reachesSummit` and Paper's
   `canDoFlankEruption` are deleted). If the surface of that column was never observed, the tip
   holds one cell below the estimate as `ARRIVING` (it keeps losing heat and can freeze) and breaks
   out when the column is first observed. This is the one place where the simulation waits for the
   world, as the foundation's lava does for an unloaded vent; the alternative is erupting onto
   terrain nobody has seen. The tip reaching an air cavity underground hands over to `Breach`
   (section 5).

**Sill** (penny crack at the arrest level): grows while `K_I = 2 ΔP sqrt(R/π) ≥ K_c`;
`V = 8 (1 − ν) ΔP R³ / (3 μ)`, `w0 = 4 (1 − ν) ΔP R / (π μ)` (standard LEFM; Menand 2011 for the
criteria, *(verify)*). `ΔP` is the pressure delivered through the feeding dike by `MagmaTransfer`,
so it falls as the pulse is spent; the rim is a moving tip with the same `FROZE` test. Hand check:
a whole 1e8 m³ pulse at a constant 5 MPa would give a disc about 3 km in radius and 5 m thick,
600 blocks wide; the falling pressure and the rim freezing make it smaller, and when the radius
exceeds the depth the roof bends instead (laccolith; clamped circular plate
`w = ΔP R⁴ / (64 D)`, `D = E d³ / (12 (1 − ν²))`, Pollard & Johnson 1973 *(verify)*) so further
volume thickens it. A large sill touches on the order of 1e4 cells (about 1000 sections, 1–2 MB);
`PlumbingBenchmark` reports the cost of one such pulse.

**Deposition into cells.** `MagmaCells.intrude(cell, volumeM3, Magma, enthalpyJ)`: `x = V/V_cell`,
`m += x (1 − m)`, composition and volatiles mix by mass, `h = h (1 − x) + h_magma x`; the displaced
rock volume is booked to `Deformation` (uplift readout; the column is not moved — flagged). A cell
that is full passes the excess to the cell above.

**Wall and roof melting, assimilation, crystallisation.** A rock cell heated above its own solidus
(`RockTable` silica and H2O through `PhaseModel`) gains `m` by its melt fraction; the latent heat is
already in `h`; its silica and water mix into the bulk, moving the body towards silica and costing
heat (energy-constrained assimilation falls out of conservation). Where loss wins, `T` falls and
`X` rises; below the solidus the cell's magma part is plutonic rock and the body has shrunk.

**Reservoir** (derived, world-level): connected component (6 neighbours) of cells with `m ≥ 0.5`
and crystal fraction below lock-up, whoever's dikes put the magma there. Two volcanoes whose bodies
touch share one reservoir; each `Plumbing` lists the reservoirs it has a dike, connection or
conduit on, and budgets are split by delivered volume. `ReservoirFinder` labels incrementally and
never rebuilds for a routine change: a cell joins at `X < lockUp − 0.05` and leaves at
`X ≥ lockUp` (numerical hysteresis, flagged), a joining cell is a union, and a leaving cell starts
a split check only if its molten neighbours are not connected to each other inside its 3 × 3 × 3
neighbourhood (then a budgeted breadth-first search over that component only). A stable id follows
the component with the largest overlap. Reservoirs merge when they touch and split when a neck
freezes.

Cost must not grow with the body. A reservoir above the convection threshold
(`Ra = g α ΔT L³ / (κ ν) > 1e3`) holds its interior as one `Pool`: one enthalpy, one bulk
composition, one volatile budget, total volume. Its member cells are flagged `POOLED` and are not
stepped as heat cells: a neighbouring section treats them as a boundary at the pool temperature and
adds the energy it exchanged to the pool's accumulator when it commits its step (O(1) per face,
exactly conservative, and it does not disturb the rate classes, because nothing writes into a
section outside its own step). The pool then does its own bookkeeping per plumbing step in O(1) plus
the cells that change state. Below the threshold (a small or very viscous body) there is no pool:
the cells keep their own values and step as ordinary heat cells, and the reservoir's totals are
kept incrementally as cells change. Mixing to the mean on pooling erases compositional zoning inside
a convecting body (flagged in 2.12).

```
wall flux      F = 0.1 ρ c (g α κ² / ν)^(1/3) ΔT^(4/3)   (Huppert & Sparks 1988, (verify)) is the conductance used on
               the faces between the pool and its boundary cells, capped at what conduction through the
               boundary cell can carry away
margins        a boundary cell that passes its solidus and lock-up joins the pool with its mass and enthalpy
               (wall and roof melting); pool crystals settle at v = Δρ g d² / (18 η) × (1 − X)^4.65,
               d = plumbing.crystalSize (2 mm), and fill the lowest pooled cells at the packing fraction: those
               cells leave the pool as cumulate mush and later freeze to plutonic rock (the body shrinks from
               its floor and its cold margins); crystals carry plumbing.crystalSilicaDeficit (6 wt% below the
               melt), so the melt gains silica and volatiles
pressure       dP/dt = (Q_in − Q_out + dV_phase/dt + dV_gas/dt) / (V β),  β = plumbing.meltCompressibility + 3/(4 μ) + φ_gas / P
volatiles      dissolved H2O ≤ 0.411 sqrt(P_MPa) wt% (Wilson & Head 1981); CO2 ≤ 5e-4 P_MPa wt% (Dixon 1997, (verify));
               S_melt = S_tot / (1 + x_gas (D − 1)), D from 30 (mafic) to 300 (silicic), log-interpolated
               (Wallace & Edmonds 2011, (verify), flagged); exsolved gas by ideal gas per species
outgassing     exsolved gas leaves through the roof with e-folding time 2R / v_Stokes(bubble) into
               GasField.injectSubsurface at the roof cells; through an open conduit in proportion to its openness
wall creep     τ_r = η_wall(T_shell, ΔP) / ΔP, η = σ/(3 dε/dt), dε/dt = A exp(−G/RT) σ^n of wet Westerly granite at
               σ = 3/2 ΔP (Hansen & Carter 1983 as Jellinek & DePaolo 2003, eqs. 19 and 21);
               the share τ_c/(τ_c + τ_r) of an excess is absorbed as inelastic growth (booked as uplift)
rupture        P_over ≥ 2 × tensile(wall) at the nucleation point defined above → a dike nucleates there;
               under a linked ring it starts on the ring plane the magma opens most (products P21.3)
roof collapse  (products P21.1) no scalar test: the ring the cascade breaks is traced by Caldera; the slip is P21.2's,
               the floor written to blocks P21.3's
death          when the pool passes lock-up its cells are un-pooled once with the mean state and the reservoir
               leaves the list; the cells cool as mush, then plutonic rock
```

**Connections.** A molten dike joining source and reservoir, or two reservoirs, moves magma by the
hephaestus `MagmaTransfer` exact pairwise relaxation with slot conductance `C = w³ l / (12 η L)`:
`moved = |ΔP₀| (1 − exp(−C (1/S_f + 1/S_t) Δt)) / (1/S_f + 1/S_t)`, `S = V β`; stable at any step.
It ends when the sheet locks up or freezes.

**Conduit.** `ConduitState(feedId, ventX, ventY, ventZ, lengthM, radiusM, quietS)`. The radius starts
from the dike opening and follows the wall heat balance (Bruce & Huppert 1989):
`dr/dt = (q_adv − q_cond) / (ρ (L + c ΔT))`, replacing the 2..25 m interpolation by composition.
Openness `1 − sqrt(quiet/freeze)`, `freeze = (r²/κ)(1 + L/(c ΔT))`; reopening needs plug failure
`2 C δ / r` (hephaestus). Groundwater enters as into a well screen (Hvorslev 1951),
`F = 2π L / ln(L/2r + sqrt(1 + (L/2r)²))`, driven by the aquifer's head against the conduit's.
As built (products P14, hvorslev-pressure): the inflow is `F/L · Σ K (P_w − P_m) dz / g` over the
samples where the water's pressure is over the magma's (`Aquifer`, `ConduitPressure`); none where
the magma's is higher. The
conduit is also in the cells: the cells along its path carry its cross-section as `sheetM` with the
flag `CONDUIT`, so it is drawn as blocks, can be dug into and breaches into caves it crosses
(section 5).

**Unrest** (per volcano, from real sources, deterministic accumulators): quakes = failures of the
crust (S8: `stress.Seismicity`; this replaced the dike-tip count and the Voight term); uplift = Mogi per reservoir
(`dV = V β_c ΔP` + inelastic growth) + `DikeDislocation` per molten dike + intrusion volume (readout
only, never written to blocks); tremor = `seismicEfficiency × drain × drivingPressure`; gas flux
from `GasBudget`. Felt amplitude at a player `10^M (100 m / r)^1.5` (hephaestus presentation
heuristic, flagged).

**Ageing.** `Plumbing.age(years)` computes the site's history before the player met it; it does not
move `clockS`. It is the same plumbing and heat code, run on a **private copy** of the volcano's
domain (its own `HeatField` instance and plumbing objects; faces to other domains held at their
current values) on the store's worker thread, and merged into the world under the lock when it
ends. This is the one place a second thread runs engine code; it touches no world and no shared
state. What ageing does differently, each flagged:

- Hydrothermal transport is not time-stepped (its steps are 100 to 1000 times shorter than
  conduction's): groundwater is held at steady state and convection enters as the Nusselt factor of
  2.4; boiling, steam and gas transport are spun up live after the merge.
- Eruptions happen (a dike reaches the surface, the conduit drains the reservoir with the normal
  sub-stepping, which is short). Their products have nowhere to go: no block is written and the
  terrain stays the world's. Each is recorded in the volcano file (`aged.eruptions[]`: time, dense
  volume, style) and totalled in `/volcano <v>`; building an edifice from that record is a hook for
  the products stage, not done here.
- The surface and the groundwater inputs are those of the moment the job started.

The job is resumable: `plumbing.age { targetS, doneS }` is in the volcano file, the private state
is checkpointed into the normal layers when the world saves, and an interrupted job continues on
open. Its time budget is its own (`budget.ageMillis`, GLOBAL, default 10 ms per tick of worker time)
and its progress is shown by `plumbing age`. Hand estimate (not simulated): a reservoir needs
thousands of years of supply; `gaia.siteAge` therefore defaults to 10 000 years (boundary
condition, flagged; open: S3 prints time-to-first-reservoir and the ageing cost for the defaults and
may change it).

### 2.7 The eruption end of the plumbing: replacing the lumped `MagmaSystem`

```java
public interface MagmaFeed {                        // what MagmaSystem/Conduit need from whatever feeds a vent
    Magma magma();                                  // eruptible magma at the conduit inlet
    double overpressurePa();   void overpressurePa(double pa);
    double capacityM3PerPa();                       // V β incl. exsolved gas
    double inflowM3PerS();                          // what refills it now (connections, source)
    double conduitLengthM();   double conduitRadiusM();   double meanCrustDensityKgPerM3();
    boolean open();                                 // a conduit reaches the surface
    void withdraw(double m3, VentOutput out);       // removes volume top-down from member cells; books gas
}
```

Implemented by `Reservoir`, by `MeltSource` (deep-fed vents with no reservoir on the way) and by
`ManualFeed` (an imposed-flux boundary, 2.8; replaced by the manual start of 2026-12-11, which
holds a real body). `MagmaSystem` shrinks to the per-conduit integrator:
`Step step(double dtS, MagmaFeed feed, VentEnvironment env)`. It keeps the adaptive sub-stepping
(`MAX_CHANGE_PER_SUBSTEP`, numerical), the exact relaxation of the pressure on the drain's local slope, the classifier
and the Voight term (the Voight term went in S8: quakes are failures). What changes:

| Lumped part today | Replaced by |
|---|---|
| `chamberVolumeM3`, `chamberDepthM` (also the conduit length) | reservoir volume from cells; `ConduitState.lengthM` along the real path |
| `supplyRateM3PerS` straight into the chamber, recharge mixing `1 − exp(−Q dt/V)` | `MeltSource` → dikes → cells; `MagmaFeed.inflowM3PerS` |
| `hostTemperatureC`, `coolingTimeS` exponential cooling | the heat field (no lumped cooling anywhere) |
| `crystalSettlingTimeS`, equilibrium crystals per step | `PhaseModel` per cell + hindered settling |
| `degassingTimeS`, gas reported straight as surface flux | Stokes outgassing into `GasField` |
| `wallStrengthPa` + Gaussian `wallStrengthVariation`, start at `P ≥ wall` | start = `feed.open()` (a dike reached the surface) and `Conduit.solve` gives drain > 0 above the freezing speed |
| "bleeds the excess into dikes that freeze" (pressure clamp) | real dikes and sills with volume and heat |
| `conduitRadiusM`, `forMagma` 2..25 m interpolation | `ConduitState.radiusM` |
| `reachesSummit`, `opensOnFlank`, host picks the flank spot | where the dike arrives |
| Mogi uplift from one point | `Deformation` over reservoirs and dikes |
| liquidus fields, `equilibriumCrystals`, `liquidusC` | `PhaseModel` |

`Conduit.solve(ConduitInput in, Magma, overpressurePa, VentEnvironment)` takes
`ConduitInput(lengthM, radiusM, crustDensityKgPerM3, config)`. `VentEnvironment` becomes
`(waterDepthM, aquiferInflowKgPerS)`; the wet branch uses weir inflow + aquifer inflow, so
phreatomagmatic behaviour follows from the water table and is then named by the existing
classifier. `Magma` becomes `Magma(silicaWt, temperatureC, waterWt, co2Wt, sulfurWt,
crystalFraction)` (all call sites, tests and JSON updated; density from the hephaestus `MeltDensity`
(Ochs & Lange 1999), viscosity unchanged). `VentOutput` gains `h2oKgPerS, co2KgPerS, so2KgPerS,
h2sKgPerS` (`gasKgPerS` stays their sum). The end of an eruption is unchanged (drain ≤ 0 or ascent
below the freezing speed), now on the real length and radius; it is not applied to a `ManualFeed`
conduit, which only `stop` ends (2.8). `EruptionDriver.feed`, `Placed` and
`EruptionClassifier` are unchanged. Driver stepping moves from the hosts into the `plumbing`
engine; hosts read `Plumbing.lastTick()` (`EruptionDriver.Tick`) and `PlumbingEvent`s.

### 2.8 Control modes

Superseded in part by the owner decision "Three control modes" at the top (S6 built it:
`ControlMode { DYNAMICS, GUIDED, MANUAL }`, `volcano.json` format 4). What follows is the
two-mode text of S3. Its `ManualFeed` part is replaced by "Manual start (owner, 2026-12-11)" at
the top: a manual start now holds the real body under the vent.

`ControlMode { MANUAL, DYNAMICS }` in `VolcanoRecord` (format 2). Both modes feed the same engines
and **neither switches physics off**: a body that exists keeps cooling, crystallising, pressurising
and, if it ruptures, sending dikes, in either mode (no longer so: see "Three control modes"). The only thing the mode changes is who supplies
magma and who opens conduits.

| | DYNAMICS | MANUAL |
|---|---|---|
| Site supply | applied | not applied (`Q_supply = 0`) |
| Conduits | opened by dikes; the user may also open or close one | opened and closed by the user; a dike from an existing body can still open one |
| Feed of a user-opened conduit | the reservoir under the vent | `ManualFeed`, or the reservoir if the user says so |
| Style | classified from the conduit solution | forced by the user (`eruption.style`); the classification is shown beside it |

One meaning per verb, in both modes:

- `start [vent] [manual|reservoir]` opens a conduit at the vent (`Plumbing.open`). The default feed
  is `manual` in manual mode and `reservoir` in dynamics mode. With `reservoir` the conduit is
  opened by hand on the shallowest reservoir connected to the vent's column and physics runs and
  ends the eruption; with no eruptible magma below, the reply says so and nothing opens.
- `stop [vent]` closes the conduit (`Plumbing.close`): the user plugs it. An eruption that physics
  started can be stopped this way too.
- `pause` / `resume` set the volcano's `enabled` flag: its plumbing and its sources stop being
  stepped (the heat already in the ground keeps relaxing). This is the old `enabled` pause and the
  only switch that halts physics; it is the user's explicit act and is shown in every status line.

`ManualFeed` is an imposed boundary condition at the conduit inlet, not a reservoir:

- The user gives the magma (`magma.*` vent nodes) and the dense-rock volume flux (`lava.supply`,
  0 = the style's typical rate). That flux is imposed for every style, effusive or explosive; the
  forced style decides how the host engines turn it into lava, bombs, ash and flows, as today.
- `Conduit.solve` still runs on it, with the overpressure found by bisection to match the flux. Its
  result is used for the classification shown to the user, for conduit heat, gas and groundwater
  inflow, and for a warning when the flux cannot be matched or would freeze ("not self-sustaining").
  It never ends the eruption: the radius is held and the physical end criteria are not applied.
  A manual eruption ends only on `stop`.
- It does not draw on an existing reservoir. Its mass, enthalpy and volatiles are booked in
  `MagmaBudget` as `manualIn`, so budgets close and the dumps show how much magma the user created.
- Core gets the conduit's heat, gas and groundwater inflow, so a manual volcano grows an aureole and
  fumaroles too.

Other manual actions, available in both modes: `intrude` places a dike or sill pulse through the
same sheet and `MagmaCells.intrude` path; `plumbing freeze` turns all magma of the volcano to rock
at its current temperature (the user's way to make a volcano safe, and what `delete` does first).
The legacy manual status (`vent status <STATUS>`) is gone and has no stand-in: "active but not
erupting" is now a real shallow body, made with `intrude sill <depth>` or by ageing, and the alert
level is derived from its unrest.

Switching mode never resets field state. Switching to manual while a physics-opened conduit is
erupting leaves it open on its reservoir until physics ends it or the user stops it. Switching to
dynamics while a `ManualFeed` conduit is open closes that conduit (its feed has no physical
source), with a message.

Gaia: `SiteSurvey` scores candidate columns from `CaveObserver` records (already-loaded data only):
an elevated lava-filled cave above the candidate raises the score, as does distance from other
sites; the best candidate wins, ties by coordinate order. As built (review fix of S7): every
observed pocket at least `gaia.spacing` from the other sites is a candidate (`SiteSurvey.choose`);
only while there is none is the column a hash of the seed (`TyphonGaia.seededLocation`).
`gaia spawn here` skips the survey and uses the sender's column. Gaia creates a volcano in dynamics
mode with a site (supply and composition) and ages it by `gaia.siteAge`; it sets no overpressure.
Which area Gaia searches and which supply and composition a site gets are world generation: a hash
of the world seed and the site coordinates, i.e. a random draw made once per site and never per
event. Flagged as boundary conditions; the "no `Random`" test does not cover them and does not
claim to.

### 2.9 Geothermal features (`geo`)

Evaluated for active column cells only (steam flux > 0, `shallowC` more than 5 K above climate, gas
above 1 ppm, or spring discharge), when a shallow value changes by a quantum. One feature per cell.
`boil_s = T_sat(p_atm(elevation))`; `boil_r = T_sat` at the pressure at depth `R` below the table.
Placement inside the cell is deterministic and uses block-level data, so features do not line up
with the cell grid: the shallow fields are interpolated bilinearly between cell centres to each
block column; springs, pools and geysers go to the column where interpolated head minus the real
floor is largest (not under a sulfur spike; a crust block the water takes goes back to the
ground's sulfur), fumaroles to the column where interpolated steam flux × the surface kind's K is
largest. Only exact ties fall back to coordinate order (flagged closure).
A scaled block is thousands of m³, so "one block of sulfur = one block volume of sulfur" would need
thousands of tonnes and never appear; a real fumarole crust is centimetres thick, hence the display
thickness (S5 reports the time to the first sulfur block in its reference scenario).
There are no rolls, count caps or spacing rules: a feature takes heat (advective discharge) and
water (`Q_spring`, boil-off) out of its own cell, which is what spaces features.

| Kind | Condition (fields only) | Expression |
|---|---|---|
| WARM_GROUND | `shallowC` > 0 °C and above climate | snow and ice melt, no snow forms (effects) |
| FUMAROLE | steam flux > what the soil condenses, `k (boil_s − T_surface)/R / L_v`; table below the floor | `WorldEffect.FUMAROLE(intensity = flux)`: particles and sound, no blocks |
| SULFUR_DEPOSIT | deposit thickness `sulfurKgPerM2 / ρ_S ≥ scale.sulfurDisplayThickness` (default 0.02 m, a display scale like `scale.lavaDisplayThickness`) | one `SULFUR` block per display thickness (that mass is debited); `SULFUR_SPIKE` on sulfur once its neighbours are sulfur. Vanilla does not grow a standing spike (S5 game test), so Typhon places the second segment from the next display thickness |
| HOT_SPRING | head ≥ ground (spring discharge > 0), 37 °C ≤ `shallowC` < `boil_s` | pit 1 to 4 deep (depth = head excess in blocks, at most vanilla's 4), water sources; the floor becomes `POTENT_SULFUR` once the column has scrubbed sulfur (vanilla: bubbling pool with nausea) |
| GEYSER (periodic) | `boil_s ≤ shallowC ≤ boil_r`, saturation ≥ 0.6, resupply < boil-off | pool as above + `MOLTEN_CRUST` (`magma_block`) under the potent sulfur |
| GEYSER (continuous) | `shallowC > boil_r`, Darcy resupply ≥ boil-off | pool + a held `LAVA` source under the potent sulfur |
| CINNABAR | 80–160 °C, saturation ≥ 0.5, a spring or geyser in the cell or a neighbour, scrubbed sulfur present | `CINNABAR` converts pool-rim rock |
| biome | `world.biomeChanges` on and a POTENT_SULFUR feature exists | `HostWorld.setBiome(x, y, z, SULFUR_CAVES)` (optional host method) |
| retire | the condition is false and the stored water or mass has drained | pool water removed, the hidden magma/lava block becomes rock; sulfur and cinnabar stay |

Found in S5 (game test `sulfurStatesAndSpikesAreTheGames`):

- A `SULFUR_SPIKE` standing on the ground never grows by itself. Vanilla grows a spike only when
  it hangs under a `SULFUR` block (`canGrow`: the block above is sulfur; `isStalactiteStartPos`:
  tip down). So the core places both segments (`SPIKE_SEGMENTS` = 2).
- The geyser countdown counts seconds: the ticker runs when `gameTime % 20 == 0`. A periodic
  geyser under one block of water erupted 15 to 30 seconds after it was placed. The wait is
  `10 (water blocks − 1) + 15…30` s, an eruption `(water blocks − 1) + 1…2` s.
- Vanilla derives the potent sulfur state only in `getStateForPlacement` and `updateShape`. A
  plain `setBlock` of the default state stays `DRY`. So a host places a feature block with its
  shape updated: Fabric runs `Block.updateFromNeighbourShapes`; Paper sets the state by the same
  rule (`TyphonHost.settlePotentSulfur`), since Bukkit has no shape update. Later changes of the
  neighbours are vanilla's again.

The magma block and lava source under a geyser are the expression of "liquid above boiling at
depth", not heat sources: they are excluded from the heat field and from magma reconcile, and
`geo.holds(x, y, z)` covers the lava. Pools are the only water Typhon writes. Lava cover buries a
feature (the block is taken by the lava field).

### 2.10 Effects kept from the legacy plugin, now on real quantities

Core decides where and when (`EffectRules`, pure functions over `Fields`); hosts apply. Event-type
effects are host listeners that ask `EffectRules`; area effects are produced by `Geothermal` for
active cells near viewers and delivered as `WorldEffect`s (particles, sounds, tremor) or
`Alteration`s (block changes through `BlockWriter` and `HostWorld.alter`).

| Effect | Driver | Notes |
|---|---|---|
| Steam puffs and sound | `steamFlux > 0`; puff count from a deterministic accumulator (kg per puff) | also lava sea entry (`LavaField.steam`) |
| Water evaporation | standing water in a cell with `shallowC ≥ boil_s`, removed at `flux / (ρ L_v)` | never where the column is `FIXED_SURFACE` with water ≥ 2 blocks deep (sea, rivers and lakes only steam) |
| Water / powder-snow bucket refusal | `EffectRules.boils(T at the target block, altitude)` | |
| No snow, snow and ice melt | ground temperature > 0 °C | checks the *forming* state (the legacy check read the old block) |
| Vegetation die-off | soil > 60 °C, or SO2 dose | `Alteration.SCORCH`/`KILL_PLANT`/`KILL_TREE`, budgeted |
| Burnt trees | lava contact or > 300 °C | `Alteration.BURN_TREE`; flood-fill and timbering stay host code |
| Rock metamorphism | visible within hours of uptime only because of `speed.plumbing` (2.6 "Pace"); at speed 1 one cell takes ~50 simulated years. `peakC` ≥ 300 °C baked (dirt family → coarse dirt → stone, sand → sandstone, red sand → red sandstone, clay → terracotta, gravel/cobblestone/infested → stone); lava or magma contact: stone → rock of the intruding composition | `AlterationTable` (the legacy `VolcanoMetamorphism.metamorphoseBlock` table with its unreachable stone and copper branches made reachable); applied once per block (baked bit) |
| Copper oxidation | one stage per `effects.copperDose` of acid dose (default 3.6e5 ppm·s of SO2, i.e. 100 ppm for an hour; gameplay value, flagged) | waxed copper skipped; the host scans the cell on crossing |
| Gas hazard | `GasHazard.effect(so2, h2s, co2)` → nausea, poison level, damage per second | the host applies potion effects and damage; poison-immune mobs take the damage directly (legacy rule) |
| Entity burning | ground > 120 °C or in a fumarole jet | fire ticks proportional to the excess (the legacy formula grew with distance) |
| Dropped food cooking | item entity position, dose `∫(T − 70 °C) dt` ≥ `effects.cookDose` (default 3000 K·s: 10 s of game time at 370 °C, the time a furnace takes; counted in game seconds, gameplay value, flagged) | the host scans item entities in active cells only, in entity tasks on Folia |
| Mob spawn suppression | spawn block > 50 °C or gas at nausea level | |
| Lava seeping into caves | `Breach` (section 5), for conduits, dikes, sills and reservoirs | replaces the random seep and the cone formula; happens where the section is loaded and is caught up on load |
| Tremor | `SeismicEvent`s, felt amplitude by distance | every event is shown; no status roll |
| Succession gating | `EffectRules.plantsTolerate(soilC, so2ppm)` | replaces every `getHeatValue`/`scaleFactor` test in `VolcanoSuccession`; nothing else there changes |

### 2.11 Settings added

All are registered in a class loaded together with `Settings`, and listed in
`.github/docs/settings.md` (`SettingsDocTest`).

| Key | Default | Scope / apply | Meaning |
|---|---|---|---|
| `budget.tickMillis` | 2 | GLOBAL, LIVE | wall time per tick for the subsurface engines of all worlds together (sliced per world by due work) |
| `budget.ageMillis` | 10 | GLOBAL, LIVE | worker-thread time per tick for ageing jobs |
| `speed.plumbing` | 1000 (owner to confirm) | VOLCANO, LIVE | pace of the slow magmatic system: supply, domain conduction, slow kinetics (2.6 "Pace") |
| `world.blockWrites` | 800 | WORLD, LIVE | blocks written per tick by all engines |
| `heat.geothermalGradient` | 30 K/km | WORLD, LIVE | background geotherm |
| `water.initialDepth` | 20 m | WORLD, LIVE | initial table depth under high ground |
| `water.rainMax` | 2 m/yr | WORLD, LIVE | precipitation at biome downfall 1 |
| `water.weatheredDepth` | 50 m | WORLD, LIVE | depth to which the surface kind sets permeability |
| `water.scanSectionsPerTick` | 4 | WORLD, LIVE | upper bound of bulk section reads per tick (the `caves` time share also binds) |
| `water.minBodyCells` | 4 | WORLD, LIVE | smallest cluster of wet column cells that counts as a water body |
| `rock.crustSilica`, `rock.deepCrustSilica` | 66, 58 wt% | WORLD, LIVE | SiO2 of the stone and deepslate families (what chambers assimilate) |
| `scale.sulfurDisplayThickness` | 0.02 m | VOLCANO, LIVE | real sulfur crust shown as one `SULFUR` block |
| `scale.sheetDisplayThickness` | 1 m | VOLCANO, LIVE | real thickness of a dike, sill or conduit from which it is drawn as a one-block sheet |
| `gas.layerHeight`, `gas.eddyDiffusivity`, `gas.entrainment`, `gas.scrubLength` | 10 m, 5 m²/s, 0.01 m/s, 100 m | WORLD, LIVE | surface gas layer and scrubbing |
| `geo.reservoirDepth` | 10 m | WORLD, LIVE | shallow depth that features read |
| `plumbing.supply` | 0.05 m³/s | VOLCANO, LIVE | deep supply of the site (0 = none) |
| `plumbing.sourceVolume` | 1e10 m³ | VOLCANO, LIVE | elastic volume of the deep source |
| `plumbing.fractureToughness` | 1e7 Pa·m^0.5 | VOLCANO, LIVE | K_c |
| `plumbing.maxMoltenDikes` | 8 | VOLCANO, LIVE | performance budget |
| `plumbing.lockUp` | 0.5 | VOLCANO, LIVE | crystal fraction where a mush stops flowing |
| `plumbing.crystalSize` | 0.002 m | VOLCANO, LIVE | settling |
| `plumbing.meltCompressibility`, `plumbing.crystalSilicaDeficit` | 1e-10 /Pa, 6 wt% | VOLCANO, LIVE | melt compressibility; silica of crystals below the melt (were `MagmaSystemConfig` fields) |
| `conduit.friction`, `.fragmentationPorosity`, `.permeability`, `.gasViscosity`, `.bubbleDiameter`, `.coalescenceViscosity`, `.slugLength`, `.slugEjectaRatio`, `.thermalDiffusivity`, `.criticalGraetz`, `.brittleStress`, `.domeViscosity`, `.collapseRichardson` (13; `.fountainOpacityRate` deleted by products P10, `.waterAccess` and `.optimalWaterRatio` by products P14a, `.waterSuppressionDepth` by products P15a) | the present default of the `MagmaSystemConfig` field each replaces (7.3) | VOLCANO, LIVE | conduit model coefficients; registered in S6 when the reflected nodes go |
| `clast.ashMedian`, `.fluidMedian`, `.sigmaPhi`, `.bombSize`, `.pdcFinesSize`, `.density`, `.drag`, `.heatCapacity`, `.heatTransfer` (9) | as above | VOLCANO, LIVE | fragment sizes and properties; registered in S6 |
| `unrest.seismicEfficiency` | as above | VOLCANO, LIVE | registered in S6 (`unrest.backgroundQuakes` and `unrest.hypocentresPerKm` were deleted in S8) |
| `stress.friction`, `stress.residualFriction`, `stress.regionalDifferential` | 0.6, 0.5, 1e6 Pa | VOLCANO, LIVE | failure of the crust (S8) |
| `rock.shearModulus`, `rock.poissonRatio` | 3e9 Pa, 0.25 | VOLCANO, LIVE | elastic crust (tensile strength comes from `RockTable`); `rock.roofStrength` deleted in products P21.2 |
| `caldera.rateStateA`, `caldera.rateStateBMinusA`, `caldera.slipWeakeningM` | 0.008, 2.5e-3, 1 mm | VOLCANO, LIVE | rate-and-state friction of a caldera's ring fault (products P21.2); f0 is `stress.friction` |
| `gaia.siteAge` | 10000 yr | WORLD, LIVE | history simulated for a Gaia site |
| `effects.evaporation`, `effects.burn`, `effects.gasDamage`, `effects.spawnSuppression`, `effects.breach` | on | WORLD toggles | server-admin switches for what touches players' worlds; they gate the host effect, never the physics |
| `effects.copperDose`, `effects.cookDose` | 3.6e5 ppm·s, 3000 K·s | WORLD, LIVE | gameplay doses (2.10) |
| `inspect.updateTicks` | 5 | GLOBAL, LIVE | inspect refresh |
| `visual.bytesPerTick` | 4096 | GLOBAL, LIVE | per-viewer protocol budget |

What each multiplier scales — each coefficient family has exactly one owner, and a test per
multiplier checks that a pure case of its family runs that many times faster and reaches the same
steady state:

| Multiplier | Scales | Does not scale |
|---|---|---|
| `speed.heatConduction` | rock conduction `k` everywhere it is used in the slow domain (through `ScaleDomain.conductionSpeed()`) | supply (so, alone, it changes the incubation ratio: said in its description) |
| `speed.plumbing` | supply, the same conduction accessor, settling, wall creep, bubble outgassing | dike and sill propagation, connections, conduit flow, eruptions, elastic response |
| `speed.hydrothermal` | hydraulic conductivity `K` and vapour mobility, once at the `RockTable` read | conduction; `Nu`, Darcy flux, resupply and conduit inflow are not scaled a second time |
| `speed.gasDiffusion` | buoyant gas transit through the ground | the surface gas layer, sources |

`Clock.seconds(layer, ticks, speed)` is deleted.

### 2.12 Remaining thresholds and chosen constants

Everything not derived. Material properties and published law coefficients are not listed.

| Value | Where | Kind | Reason it remains |
|---|---|---|---|
| crystal fraction 0.5 (`plumbing.lockUp`) | reservoir membership, lava vs magma block | rheological | Marsh 1981: a crystal mush stops behaving as a liquid near 50–60 %; a sharp limit stands in for a steep viscosity rise. Setting. |
| `m ≥ 0.5` | a cell counts as magma for reservoirs | numerical | majority rule of a mixed cell |
| Costa et al. 2009 Table 1 row 7 for every magma and lava: φ* 0.592, γ 7.462, ξ 4.75e-4, δ = 13 − γ, B 2.5; read from a 4096-step table (within 1e-4 of the law) | `Magma.relativeViscosity` (products P16a) | published fit, flag | Costa et al. 2009 eqs. 1–2 (read in full). Flags: row 7 is one material (haplogranite with quartz, Caricchi et al. 2007) at one strain rate; the strain-rate form (their eqs. 6–7) needs Caricchi et al. 2007, not read, and the paper is not consistent on which way γ moves with strain rate; above the crystal frame's percolation threshold the authors call the curve an extrapolation, 1–2 orders uncertain |
| surface lava's crystals = max(those it brought from the vent, 1 − melt fraction at its temperature): growth taken as instant | `LavaRheology.crystalFraction` (products P16b) | shortcut, flag | equilibrium crystallisation; microlite kinetics (Hammer & Rutherford 2002, not read) would lag it. Replaces the old cap of 0.55 at the solidus |
| surface lava's melt viscosity at its bulk silica, not that of the melt left between its crystals | `LavaRheology.viscosityPaS` (products P16b) | shortcut, flag | the residual melt is richer in silica (Huppert et al. 1982: 55 wt% bulk, 65.9 wt% glass at Soufrière 1979); no source read gives the crystals' composition |
| surface lava's vesicles carried only: they change neither its density nor its viscosity | `LavaField.Cell.porosity` (products P16b) | shortcut, flag | carried for the dome plug (P17); no bubble viscosity law is used yet |
| a splash (bomb, clot, bucket) joins the lava field without vesicles | `LavaField.add` (products P16b) | shortcut, flag | the clots coalesce as they land; their real porosity is not tracked |
| τ* 1.25e4 Pa in τ0 = τ* ((1 − φ/φ*)^−2 − 1), φ* 0.592; 1e8 Pa from φ* on | `LavaRheology.crystalYieldPa` (products P16c) | calibration, flag | Heymann et al. 2002 form as Mueller et al. 2010 eq. 4.1 give it (read). τ* set on Fink & Griffiths 1998 (read): Soufrière 45 % at 0.4–2.0e5 Pa, Redoubt 42 % at 1.4–3.0e5 Pa; no single τ* fits both inside, each within 5 %. Too strong for basalt: 3.4e4 Pa at 28 % (FLOWGO data 1e-3–1e2 Pa near the vent); owner question. The cap is numerical |
| a dome's height grows as isothermal Bingham (t^0.16), not as the strong carapace (t^1/4): the Soufrière replay is 17 % short at day 90 | `LavaField` (products P16c, `SoufriereDomeTest`) | known gap | Fink & Griffiths 1998 sec. 5 (σc about 1e8 Pa); the crust of `LavaField` never holds the front. P18 did not close it: its crust stands as a tube roof, not as a dome's carapace; Griffiths & Fink 1993 not read |
| all of an unfragmented exit is lava; a stiff exit loses main · η/(η + `conduit.domeViscosity`) · porosity/fragmentation porosity to dome collapses, the rest is lava. Whether lava piles up as a dome is the lava field's (`LavaField.pile`) | `Conduit.flow` (products P16e) | shortcut, flag | the lava/dome split is gone (no dome product). The collapse share has no physical model: kept, with `conduit.domeViscosity` as its only weighting, until P17's slope-stability collapse replaces both (owner question 2: pending review) |
| the observed dome: the molten pile over the vent, ended where the lava thins under a block; its radius centre to centre; frozen dome rock is ground and not counted | `LavaField.pile` (products P16e) | shortcut, flag | an observer's measure; the block is the resolution of the field |
| a crust over moving lava stays up as a tube roof where it stands against the drag (crust × T ≥ driving stress × cell length) and passes a clamped-beam check σ = (ρ g c + q) L² / (2 c²) ≤ T, T the hot jointed crust's 1 MPa (`LavaConfig.crustTensileStrengthPa`); a roof over headspace that fails the beam falls in as a skylight, its crust back in the melt at the solidus | `TubeRoof`, `LavaField.flow`, `LavaField.skylight` (products P18a) | closure, flag | not a published relation: Blair et al. 2017 (lunar finite elements, read as summarised by Williams 2021) find cold elastic roofs far stronger; young roofs over active tubes fail because they are hot and jointed. Peterson et al. 1994 (not read) is the plan's source for how roofs form |
| a tube inside one cell is 4 m wide (`LavaConfig.tubeWidthM`, never more than the cell): the span of a roof with no roofed neighbour across it; a wider roof spans the shorter run of roofed cells along x or z, times the cell | `TubeRoof.spanM` (products P18a) | closure, flag | low-slope Hawaiian tubes are commonly 3–5 m wide, rarely 10 m (Kauahikaua et al. 2003, USGS PP1676 ch. 6, read). Owner question 3 of P18, pending review |
| the span scan counts at most 8 roofed cells on each side | `TubeRoof.MAX_SPAN_CELLS` (products P18a) | numerical | bounds the work per check; 17 cells of 10 m would need a roof of hundreds of metres, so a longer run fails as surely |
| under a roof with headspace the melt that freezes is booked to the roof's underside (the headspace stays, also where the last of the melt froze) | `LavaField.cool` (products P18a, P18c) | shortcut, flag | the floor's own chilled lining is not grown apart; what is left of the melt when the cell freezes lines the floor (P18c) |
| a drained tube's void lower than a block is drawn as one block where `display.tubePassages` is on and the void is at least `display.tubePassageMin` (1 m) high: inside the rock where the column stands two blocks or more, else in the floor block under a one-block roof, which then stands ahead of its rock (negative residual); a floor a player built is never carved. A void of a block or more is drawn true to scale (the blocks whose centres lie in it, under the top block) | `LavaField.hollow`, `LavaField.sync` (products P18c) | presentation, flag | decision D9; 1 m keeps most Hawaiian tubes, 1–4 m tall (Keszthelyi 1994 Table 5-1). Placement and default are owner questions 1 and 2 of P18, pending review. The ledger keeps the void in metres either way |
| a pond drained back into its vent keeps its crust as a roof where the crust stands as a tube roof does (lone cell: the 4 m tube); else the crust sinks onto the floor | `LavaField.drain` (products P18c) | closure, flag | the same beam as the tube roof; a vent pond's real span is its own width, which the cell does not know |
| a column of the ledger keeps one void: a later tube over it takes its place | `DepositLedger.lavaFroze` (products P18c) | storage, flag | stacked tubes are rare; P18e and P19 read the void kept |
| melt that moved in its last update under a crust that stands (a roof over headspace, or a crust holding against the drag of a full tube) gives the crust's underside q = Nu k ΔT / (2 × melt depth), ΔT the core over the solidus, Nu 4.86 (`LavaConfig.streamNusselt`); the core pays it, the crust grows by its top's loss less q or melts back. Still melt gives none | `TubeRoof.streamWPerM2`, `LavaField.cool` (products P18b) | closure, flag | the laminar, fully developed Nusselt number of a wide duct with one wall at a uniform temperature and the other insulated (Shah & London 1978, textbook value, not read: verify, listed in REQUESTS.md); Kerr 2001 (not available) replaces it. Tube lava is laminar and its thermal entry length is far longer than a tube, so this is the low side. Owner question 6 of P18, pending review. Benchmark: `LavaTubeTest` cools 0.81 °C/km after ten days against Keszthelyi 1994 Table 5-2's 0.44–1.2 (0.4 without this heat; 1.18 with P18d's downcutting), with a steady roof of 1.2–1.3 m (Table 5-1: 1–3 m) |
| conductivity of the molten lava 0.9 W/m/K (`LavaConfig.meltConductivityWPerMK`) | `TubeRoof.streamWPerM2` (products P18b) | material | Keszthelyi 1994 thesis appendix A.1.1, fit to Touloukian et al. 1989, at 1450 K (read) |
| no viscous heating of moving lava | `LavaField` (products P18b) | shortcut, flag | Keszthelyi 1994 eq. 5.10: Ψ ρ g ∂z/∂x, about +0.2 °C/km at 3 m³/s on 5 %; the benchmark is within its band without it |
| a tube cuts its floor at 10 cm/day (`LavaConfig.tubeDowncutMPerS`), over the tube's width of its cell (a lone 4 m tube in a 10 m cell: 4 cm/day of the cell's floor) | `TubeRoof.cutM`, `LavaField.cool` (products P18d) | calibration, flag | decision D23: one field measurement over several months (Kauahikaua et al. 1998, owner: no access; read as cited in Kauahikaua et al. 2003, USGS PP1676 ch. 6). Kerr 2001's thermal erosion from the stream's heat replaces it (not available) |
| a tube cuts only where it had headspace when the cell's update began, its vent's melt moved, and the melt went to a lower bed; no deeper than the lowest bed the melt went to (base level) | `TubeRoof.cuts`, `LavaField.flow` (products P18d) | closure, flag | Kauahikaua et al. 2003: tubes on slopes over a few degrees have headspace and cut down, tubes on flat ground stay full and inflate. The model's full tubes let a crust stand for an instant when a cell passes melt on before it is fed again; the update-start and lower-bed conditions keep such flat sheets from cutting |
| the eroded rock joins the melt at the solidus (its latent heat paid by the melt); the heat that warmed it is not taken back from the ground's books, and the deposit ledger's layers under the floor are not shortened | `LavaField.cool`, `LavaWorld.deposit` (products P18d) | shortcut, flag | Keszthelyi 1994 eq. 5.11 books thermal erosion as ρ D L dh/dt. Benchmark: 1.18 °C/km with the cut, 0.81 without, inside 0.44–1.2 |
| a tube that cuts through its whole floor block moves down onto the block under it; the block is converted to the lava shown, never a player's block (the cut stops there) | `LavaField.lower`, `LavaField.sync` (products P18d) | design, flag | owner question 4 of P18, pending review |
| the roof of a void the deposit ledger keeps is checked by the same beam each time a load is booked on its column (tephra and every other deposit, lava rock, a player's roof load of P7), and by molten lava standing on it: q = the weight of what was laid on the roof since the void formed, at each kind's density, plus the P7 roof load; the span is the run of neighbouring columns with a roofed void, or the 4 m tube | `DepositLedger.roofSparePa`, `DepositLedger.loaded`, `LavaField.roofGives` (products P18e) | closure, flag | the beam and strength of the tube roof row above: a cold roof is far stronger (Williams 2021), so the hot jointed 1 MPa is the weak side. Neighbours in a region not in memory end the span's run (never reads the disk on the world's thread) |
| a roof that fails falls in whole: its rock becomes DEBRIS where it lay in the layers, the rubble fills the void from its floor by the roof's volume, and the column comes down by the void's height (in blocks, the void's blocks are filled from the lowest by as many as the roof had and as many as the void had are taken off the top). The column keeps no void: what the rubble does not fill is open sky over it | `DepositLedger.fall` (products P18e) | shortcut, flag | no bulking of the rubble, no partial collapse, no stoping of the roof; the void beyond, under the next columns, stays. Peterson et al. 1994 and Blair et al. 2017 not read |
| molten lava over a failing roof takes the room of the void in its own column: its floor drops by the void's height, its volume the same; only where that stays within its floor block (a void drawn as one block at most, its rock under the lava shown at most a block ahead of itself). Otherwise the roof falls when the lava's rock is booked on it | `LavaField.roofGives`, `DepositLedger.roofUnderLava` (products P18e) | representation, flag | lava pouring on into the voids under the columns around is products P19 (CavityFlow). At 10 m a block every Hawaiian tube void is under a block; the deferred case is for finer scales |
| the load a molten cell's lava may reach before its void's roof is asked again is taken when the lava first reaches the column (`Cell.voidRoofPa`); a roof that falls under a neighbouring column later does not widen it for the lava already there | `LavaField.look`, `LavaField.roofGives` (products P18e) | shortcut, flag | the rock's booking asks the ledger again with the span of the moment |
| an inflating tube never breaks out and opens no tumulus clefts: no breakout pressure is checked; inflation itself comes from the crust's weight in the head | `LavaField` (products P18d, P18f) | known gap | Rossi & Gudmundsson 1996 and Hon et al. 1994 not read (D39, REQUESTS.md); the 2–4 bar breakout pressure quoted by Kauahikaua et al. 2003 is not used. Owner question 5 of P18, pending review |
| Ra > 1708 for mixing, with α 5e-5 /K, κ 1e-6 m²/s and ΔT = the cells' spread, at least 1 K (`MIN_DRIVING_K`) | `ReservoirFinder.convects`: reservoir convection and `CoarseSprint` pools | physical criterion, one closure | 1708 is the onset between rigid boundaries (Chandrasekhar 1961); α and κ of silicate melt (Lange & Carmichael 1990, Spera 2000, *(verify)*). The cells' spread stands in for the ΔT that drives it, and misses the cold boundary layer under the roof that a body in cooler rock always has: 1 K is taken as its least (flag). Without it a uniform body stopped settling and outgassing, and a game test's breach no longer extruded |
| Nu cap 200, Ra_c 40 | hydrothermal convection | 40 is the Lapwood value; 200 bounds the explicit step | the cap is numerical |
| 2 × tensile strength (intact rock; flagged, see the next table row on the rock mass) | dike nucleation | physical criterion | hoop stress at a pressurised cavity (Tait et al. 1989) |
| `plumbing.sourceVolume` 1e10 m³ | melt source | unobservable | sets the pulse size and, with the supply, the repose (`V_s β_s ΔP_c / Q`, printed in dumps); nothing in a Minecraft world constrains it. The parameter with the most influence in this table |
| `speed.plumbing` 1000 | pace | scale knob | chosen so that a pulse comes within hours of uptime; owner to confirm |
| join at lock-up − 0.05, leave at lock-up | reservoir labelling | numerical hysteresis | keeps a mushy margin from relabelling every step |
| mix to the mean when pooled | reservoir | closure | a convecting body is taken as well mixed; zoning inside it is lost |
| sheet hand-over at `sheetM ≥ 0.5` | thin sheets | numerical | majority rule, the same as `m ≥ 0.5` |
| dike plane from σ3 of the stress field, `site.stressAzimuthRad` where σ3 is not resolved; breadth = patch within 10 % of the maximum excess; excess to the path needing least overpressure | dike geometry | geometric closures | σ3 comes from the S8 stress field (Anderson 1951); the site azimuth is only the fallback boundary condition; breadth and excess are closures with a physical reading (2.6) |
| laccolith transition at R > depth | sills | physical criterion | roof bending overtakes elastic opening (Pollard & Johnson 1973, *(verify)*) |
| ring trace: as many azimuth sectors as the ring's circumference at the ground holds cell diagonals (fewer than 3: no ring) | `Caldera.Trace` (products P21.1) | numerical | a ring of cells that touch each other then puts a cell in every sector; the cell is the resolution of the cascade |
| ring trace reach: failures up to the body's radius plus its centre's depth from the axis (a 45° cone), not below the body's lowest point | `Caldera` (products P21.1) | numerical, flag | outward reverse rings (about 73°, Roche, Druitt & Merle 2000) and the inward normal faults outside them are steeper; failures along a dike further out are not the ring's |
| a cell is on the ring's path if its last failure was a slip that let the side toward the axis down; paths join over the 26 neighbouring cells | `Caldera.Trace` (products P21.1) | numerical, flag | a tensile crack carries no piston, and a slip that lifted the inside is inflation's; only the last slip's rake is kept, so a cell that slipped both ways counts by its last. The trace adds no strength test of its own |
| caldera block: a vertical cylinder of the ring's radius where it leaves the body, from there to the ground over the axis | `Caldera.advance` (products P21.2) | geometric closure, flag | Segall & Anderson 2021 use vertical faults (Kīlauea's steepen to vertical a few hundred metres down); the traced ring's dip is not used in the balance |
| ring friction f0 = `stress.friction` 0.6 at v* = 1 µm/s | `RateStateFriction` (products P21.2) | physical, flag | Byerlee; Segall & Anderson's posterior 0.27-0.79. v* from Marone 1998 fig. 2; theirs is not given |
| ring friction a 0.008 | `caldera.rateStateA` (products P21.2) | calibration, flag | not resolved by Segall & Anderson; Beeler et al. 1994 on granite (Marone 1998, fig. 3) |
| ring friction b − a 2.5e-3 | `caldera.rateStateBMinusA` (products P21.2) | calibration, flag | inside Segall & Anderson's posterior 0.9-6e-3. Chosen so the Kīlauea rig gives their 3 MPa steps: 3.2 MPa, where the planned 3e-3 gives 3.8 MPa |
| ring friction dc 1 mm | `caldera.slipWeakeningM` (products P21.2) | calibration, flag | Segall & Anderson: 10 mm or less, likely much less |
| aging law, not the slip law | `RateStateFriction` (products P21.2) | choice, flag | the form of Segall & Anderson's integrated equations (eq. 13c); their eq. 4 as printed is Ruina's slip law. Beeler et al. 1994 favour aging (Marone 1998, pp. 654-655) |
| σ' on the ring: lithostatic by the crust over the body less the pore pressure, averaged over 16 depths per linked sector, when a trace finishes | `Plumbing.ringSigmaPa` (products P21.2) | closure, flag | Segall & Anderson's a priori (lithostatic less hydrostatic); on a vertical fault it is the horizontal stress, taken as lithostatic. The stress field's own stress is not read |
| a ring that links starts at rest, its friction state as old as the step it linked in | `Caldera.advance` (products P21.2) | initial condition, flag | the ring just broke. Segall & Anderson start theirs near steady state and drop the first event, which the start shapes |
| an event is the time the block slips faster than 0.1 m/s; its slip is the drop since the last event | `Caldera` (products P21.2) | report threshold | Segall & Anderson's measure of an event's duration. The equations do not read it |
| an arc (trapdoor): friction on the linked share of the ring only, the hinge holds nothing; the lumped drop is the block's mean | `Caldera.advance` (products P21.2) | estimate, flag | no sourced hinge model (Lipman 1997 and Acocella 2007 are closed) |
| the fields inside the block (heat, stress, water) do not move with it; the body loses the block's volume at its top cells | `Plumbing.press` (products P21.2) | simplification, flag | shifting fields by fractions of a 40 m underground block costs much and changes little |
| a body held at a pressure keeps its block still | `Plumbing.piston` (products P21.2) | consequence of the hold | the hold fixes the pressure that a drop would raise, which is what stops a falling block |
| the block's drop raises the vent's head (eq. 2's ρ g u) only through the conduit | `Plumbing` (products P21.2, P21.3) | follows from the conduit | a vent on the floor goes down with it by whole blocks as the writer moves its column (P21.3); the conduit keeps its base, so its head follows |
| caldera floor: the ground over the block drops by the block's drop, rigid, over the ring's outline at the ground (per sector, taken between sector centres by azimuth; an unlinked sector at the mean radius); nothing outside | `Deformation.caldera`, `Caldera.Floor` (products P21.3) | geometric closure, flag | Segall & Anderson's cylinder. The volume at the ground (outline area × drop) is not the volume pressed out of the body (πR² at the root × drop): an outward ring is narrower at the ground, and the gap is the ring's |
| trapdoor floor: share 1 + s / R̄ toward the arc's direction, clamped to 0..2 (mean 1); the hinge a straight line at R̄ on the far side | `Caldera.Floor` (products P21.3) | estimate, flag | as the arc's balance above; no sourced hinge model |
| the floor is booked once the block is a quarter of a surface block from what was booked | `Plumbing.FLOOR_LAG_BLOCKS` (products P21.3) | cost limit, flag | each booking goes over the whole ring; the stick phase creeps by fractions of a millimetre. A Kīlauea step (3.6 m at 10 m a block) is booked at once |
| the cells the block presses out of the body book no Mogi source | `Plumbing.piston` (products P21.3) | follows from the floor | the floor is that volume's movement at the ground; booking both counted it twice |
| caldera floor cost: 60 ns a cell, 10 ns a column passed by, 400 ns a column near the ring | `Deformation.FLOOR_*_NS` (products P21.3) | estimate, flag | not measured; charged per row like the other sources |
| smooth sinking counts toward a campaign's caldera goal by whole blocks of drop (πR² at the root × drop) | `Caldera.quietDrop` (products P21.3) | owner question of P21.2, recommended answer | events count by their volume as before |
| a dike leaving a body under a linked ring starts at the ring's root, in the linked sector whose failed plane the magma opens by the most; the failed cell looked for at the root's radius and sector centre, then in the 8 cells round it at that level | `Plumbing.ringRoot` (products P21.3) | physical rule (Delaney et al. 1986), search flag | a failed plane has no tensile strength. The ring keeps the root's radius per sector, not its cell |
| `plumbing.crystalSize` 2 mm | settling | uncertain coefficient | typical phenocryst; setting |
| wall creep by the power law of wet Westerly granite (A = 2e-4 MPa^−1.9 s^−1, G = 141 kJ/mol, n = 1.9), η = σ/(3 dε/dt) at the flow stress σ = 3/2 ΔP and the roof's temperature | reservoir growth, `Plumbing.wallViscosityPaS`, `Seismicity.creepViscosityPaS` (step 5g-wall-creep; owner decision 5f item 6, 2026-12-20) | physical relation, flag | Jellinek & DePaolo 2003 eqs. 4, 19 and 21 and p. 370 (the law from Hansen & Carter 1983, measured at 546–740 °C), read in full. Flags: the granite law for every wall rock and outside 546–740 °C; the roof's temperature for the whole wall. Replaces 1e19 Pa s at 700 °C with 300 kJ/mol, which the paper does not give |
| 0.5 × ΔT_w in the solidus, solidus clamp 700–1000 °C | `PhaseModel` | chosen fit | water lowers the solidus less than the liquidus; the clamp is the hephaestus 700 °C floor and the dry basalt solidus |
| exponent b = 1 − 0.5 felsic(S) | melt-fraction curve | chosen fit | Huber et al. 2009 form *(verify)* |
| Huppert–Sparks coefficient 0.1 | wall flux | published coefficient, unverified | *(verify)* |
| `rock.crustSilica` 66, `rock.deepCrustSilica` 58, `RockTable` H2O column | assimilation | chosen | vanilla stone has no composition; upper-crust average; setting |
| `water.initialDepth` 20 m, S_y 0.1 where unknown, `infiltration = min(1, K/rate)` | groundwater | initial condition / closure | relaxed away by recharge within the first simulated years |
| `water.minBodyCells` 4 | fixed heads | chosen | separates a lake from a puddle or a bucket |
| saturation ramp `0.5 + (R − d)/(2R)` | shallow state | closure | hephaestus capillary ramp |
| α = 7e-4 1/K | porous Rayleigh number | material constant | water near 100 °C; varies 2e-4 to 1e-3 |
| advection clamp 0.2 of a cell's heat capacity per step | hydrothermal | numerical | hephaestus stability bound |
| lazy catch-up after more than 8 owed steps | heat stepping | numerical | below that, stepping is cheaper than the closed form |
| 5 K feature evaluation quantum | features | numerical | re-evaluation trigger only |
| `scale.sulfurDisplayThickness` 0.02 m, `scale.sheetDisplayThickness` 1 m | expression | display | a scaled block is far larger than the real thing it stands for |
| `effects.copperDose`, `effects.cookDose` | effects | gameplay | no physical single value at block scale |
| write shares 50 / 25 / 12.5 / 12.5 %, world slice floor 5 %, engine floor 1/4 of its share | budgets | performance | keep every writer, every world and every engine moving |
| dike stops rising where its plane dips under 45° | dike path (S8) | representation limit | the sheet then runs further than it rises; the sill is the closer of the two forms the model has |
| a dike tip's broken cell drops the rock's tensile strength, no offset kept | `Seismicity.opened` (S8) | closure | the rock failed at T; the dike's own Okada term carries the stress while it lives |
| `site.stressAzimuthRad` from a hash of the site uid (not a setting) | regional term, dike strike on flat ground | boundary condition | regional tectonics is not modelled; fixed per site, not drawn per event |
| `plumbing.maxMoltenDikes` 8 | plumbing | performance | not physics; when hit the excess stays as overpressure and `dikeCapHits` is reported |
| Gaia site choice, supply, composition, `gaia.siteAge` | Gaia | boundary conditions | world generation: one seeded draw per site, never per event |
| sulfur partition D 30–300 | volatiles | uncertain coefficient | literature range, *(verify)* |
| SO2 share `(T − 100)/300` | gas speciation | empirical | hephaestus fit; a gas equilibrium model is out of scope |
| `gas.scrubLength` 100 m | scrubbing | uncertain coefficient | concept from Symonds et al. 2001, value chosen |
| `gas.layerHeight` 10 m, `eddyDiffusivity` 5 m²/s, `entrainment` 0.01 m/s, slope 0.05 | gas field | closure of a 2D layer model | no weather or wind model yet |
| water: step = 0.5 × `S_y dx² / ΣT_face` (`STABILITY`); at most 4 base steps per look (`STEPS_PER_LOOK`) | groundwater stepping (S2) | numerical / performance | half the explicit limit; a patch that is late advances four steps and drops the rest (`skippedS` when it was not quiet), so one patch cannot take the slice |
| water: a patch with boiling or heated columns is looked at every 2^12 s, sooner by log2 of `speed.hydrothermal` (`HEATED_RATE`) | boiling cadence (S2) | numerical | about an hour of physical time; boiling comes in pulses of that length, the energy and mass are exact |
| water: saturated thickness never below 0.25 m in the transmissivity (`TRANS_M`) | groundwater (S2) | numerical | keeps a drained cell able to refill from its neighbours |
| water: downfall 0.5 where no climate was seen (`UNKNOWN_DOWNFALL`); topography factor with L = the patch side (256 blocks) | groundwater initial state (S2) | initial condition | replaced by the first observation; the factor needs a drainage length and the patch is the only one known |
| water: far-field head = the initial estimate, held one cell beyond a patch edge with no neighbour | groundwater boundary (S2) | closure | the world beyond what is simulated; its exchange is booked (`edgeKg`) |
| water: crust below `water.weatheredDepth` is ROCK (K 1e-8 m/s at the surface) with the Manning–Ingebritsen depth curve | transmissivity (S2) | chosen | vanilla stone has no permeability; closed-form depth integral |
| hydrothermal: columns within 0.05 K of background are skipped (`QUIET_K`) | hydrothermal pass (S2) | numerical tolerance | the heat field's sleep tolerance |
| gas: transit looked at every 1/64 of the fastest e-fold, at most 4096 s (`RISE_SHARE`, `MAX_RISE_STEP_S`); a rest worth under 1e-3 ppm in the layer is released at once (`SPREAD_PPM`) | gas subsurface path (S2) | numerical | bounds the error of the exponential release to 1/64 and ends its tail; all of it booked |
| gas: layer exchange at most 0.25 (diffusion) and 0.2 (drift) of a cell per step | gas layer (S2) | numerical | explicit stability with margin |
| gas: a full-drift slope of 0.05 (`FULL_DRIFT_SLOPE`), patch freed under 1 ppm (`CLEAR_PPM`); what it held is booked as ventilated | gas layer (S2) | closure / tolerance | as the rows above; nothing is dropped unbooked |
| transit density 2 kg/m³, viscosity 1.8e-5 Pa·s for every species | gas subsurface path (S2) | simplification | one buoyant Darcy speed per column; the species differ by a few 10 % |
| lithostatic horizontal = vertical (Heim's rule) | `StressField` (S8) | closure | Pinel & Jaupart 2003 use it; the uniaxial-strain value ν/(1 − ν) σ_v would put the crust past Byerlee friction a few km down. Kept (owner decision 2026-12-12); dikes focusing under an edifice is the accepted consequence |
| `stress.regionalDifferential` 1 MPa, σ_H more compressive by it, σ_h lithostatic | `StressField` (S8) | boundary condition | regional tectonics are not modelled; the split keeps the regional term from pulling the surface into tension |
| the regional differential is held only up to frictional equilibrium on planes at the sliding friction: at most (F − 1) σ3′, F = (√(1 + μ_r²) + μ_r)², μ_r at most μ, σ3′ the effective weight of the rock column over the point | `StressField.regional`, `Seismicity.regional` (products, step bugs) | physical relation, flag | Townend 2003 eq. 3.7 (after Jaeger & Cook 1979; read). Boreholes fit it with μ 0.6–1.0; μ_r is our choice: the ground's own slips leave planes there, and at μ the shallow ground would stand at failure, so any shed stress ran on through it without end (the out of memory of `MaarLandformTest`). Acts only in the top tens of metres at 1 MPa |
| rock-mass T and c by generalised Hoek–Brown, D = 0: T = s σ_ci / m_b, c = the envelope's shear strength at σ_n = 0 | `RockTable.hoekBrown` (S8) | physical relation | Hoek, Carranza-Torres & Corkum (2002); Balmer (1952) for the envelope; owner decision of 2026-12-12 |
| σ_ci, m_i and GSI per kind (lavas GSI 70, pillows 50, obsidian 60, intrusions and crust 75, sediment and tuff 55, hyaloclastite 45) | `RockTable.mass` (S8) | calibration | m_i from Hoek & Brown (1997) and Marinos & Hoek (2000); σ_ci the middle of each rock's lab range (Schultz 1995 for basalt); GSI from the Marinos & Hoek chart, lava cores of Tenerife 55–80 (del Potro & Hürlimann 2008; verify). Gives T 0.5–1.9 MPa and c 2–6 MPa for the hard rocks |
| loose kinds (scoria, ash, sulfur, argillic, gravel, sand, soil, clay) keep their row's T, cohesion 2T | `RockTable` (S8) | closure | Hoek–Brown is for rock; Griffith's relation for the rest. Scoria's 1 MPa and ash's 0.5 MPa are high for loose tephra (verify); at Hoek–Brown's 0.01 MPa for scoria the whole deposit failed and `DikeFeaturesTest` ran out of memory |
| the loose kinds (no rock-mass GSI) are velocity strengthening (a − b > 0) and slip stably: a cell of them past failure relaxes to its sliding friction μ σ_n′ (an opening one to no tension), with no rupture, no quake and no shed to its neighbours; the rocks are velocity weakening | `RockTable.velocityStrengthening`, `Seismicity.test` (products aseismic-sediment; owner decision 2026-12-19) | physical relation, flag | Scholz 1998 box 2 (velocity strengthening is intrinsically stable, no quake nucleates, a rupture entering it stops), Marone & Scholz 1988 (a − b +0.002 to +0.006 for thick quartz gouge; the upper cutoff of seismicity follows unconsolidated sediment, not depth), Marone 1998 (unconsolidated sediment velocity strengthening, lithified rock velocity weakening); all read in full. Flags: clay and argillic rows follow the loose kinds (not read for clay); localisation that turns gouge velocity weakening is not modelled; the conditionally stable field (σ̄ under k L / (b − a)) is not modelled; the relaxed stress goes on as afterslip and hot rock creeps (next rows) |
| a loose cell past failure slips stably and passes the stress it relaxes, all of it, to the next cell along its plane each way (strike and dip), a quarter each, broken or not; a way into the air, the bottom or magma loses its quarter. The stress is given up over time: the share done at an age t since the slip is ln(1 + t/t_c) / ln(1 + Y/t_c), t_c = f²/(Y − 2f) ≈ 0.58 d (f a fortnight, Y a year); pending stress is kept per cell across saves | `Seismicity.afterslip`, `Seismicity.relax`, `Seismicity.afterslipShare`, `StressCells.Cell.pending` (products quakes, hot-rock-relax; owner decisions 15 and 16, 2026-12-19, and hot-rock-relax, 2026-12-20) | physical relation, flag | Scholz 1998 p. 40 and Marone 1998 (afterslip relaxes the stress a rupture left on velocity-strengthening ground; fig. 16: u_p = α ln(βt/α + 1); half the first year's afterslip in the first fortnight); read in full. Flags: t_c is set from the fortnight observation, not from a − b, the stiffness and the slip rate; the afterslip is taken to be over at one year (records go on past it); a re-test replaces the pending stress and keeps the clock of the first slip; the equal quarters are chosen; it runs on the volcano's clock (`Plumbing.ageS`), the one the bodies grow by; without a clock (tests) it is passed on at once |
| a cell of rock (not loose) past failure at or above its plastic onset creeps and does not break: no quake, no damage; the stress above its sliding friction relaxes in place over its Maxwell time t = η/E, η = σ/(3 dε/dt), dε/dt = A exp(−G/RT) σ^n of wet Westerly granite (A = 2e-4 MPa^−1.9 s^−1, G = 141 kJ/mol, n = 1.9), σ the cell's differential stress; what it gives up goes to no cell. Onset: 300 °C for rock at or above 64.5 wt% SiO2 (quartz-bearing), else 450 °C; the crust's own rock by `rock.crustSilica`, the lower crust by `rock.deepCrustSilica` | `RockTable.plasticOnsetC`, `RockTable.QUARTZ_BEARING_SILICA_WT`, `Seismicity.heat`, `Seismicity.silica`, `Seismicity.maxwellS` (products quakes, hot-rock-relax; owner decision hot-rock-relax, 2026-12-20) | physical relation, flag | Scholz 1998 fig. 1 and p. 39 (quartz plastic at about 300 °C, feldspar about 450 °C); Jellinek & DePaolo 2003 eqs. 12 and 19 (Maxwell time; the granite law from Hansen & Carter 1983, measured at 546–740 °C; effective viscosities 1e17–1e22 Pa s at 300–600 °C); Pallister et al. 1996 (Pinatubo dacite, 64.5 wt%, has quartz phenocrysts; its 59–60 wt% andesite has quartz only as grains from the dacite); all read in full. Flags: the granite law for every rock and below 546 °C; the flow stress as last tested; relaxation down to the sliding friction, not to zero; the silica boundary between 60 and 64.5 wt% in the source (TAS: 63 wt%, Le Bas et al. 1986, not read, verify); massive ore on the feldspar row; the onsets are for geological strain rates (Boettcher et al. 2007, abstract only); a dike tip still opens hot rock as a failure |
| a septum a few blocks thick breaks at the intact (lab) tensile strength | `BlockExpression` thin-wall check | closure | thinner than the joint spacing, so no rock-mass reduction |
| dikes nucleate, rise and open against the intact (lab) tensile strength | `Plumbing`, `CoarseSprint` (S8) | limit (model) | with the rock mass a dike carries only a small rupture pulse and freezes: a 3 m³/s site first erupted after 1500 y instead of 1.15 y. Kept (owner decision 2026-12-12 in `docs/ai/s8-design.md`): a dike tip breaks rock at the scale of its process zone; feeding dikes from the reservoir is not planned |
| conjugate tie: the plane whose shed leaves a front cell with the lower margin; then the larger summed margin drop; then the steeper | `Seismicity.slipping` (S8) | physical relation, last step a rule | Mohr–Coulomb gives both conjugates the same margin; the cascade chooses (owner decision 2026-12-12). The last step only acts under a load mirror-symmetric about the cell |
| `stress.residualFriction` 0.5 | `Seismicity` (S8) | calibration | sets the drop of a broken cell slipping again, (μ − μ_r) σ_n′: about 5 MPa at 50 MPa, inside the 1–10 MPa of Kanamori & Anderson (1975); laboratory friction at seismic slip rates is lower (Di Toro et al. 2011; verify). A first rupture also sheds the rock mass's cohesion: 4–6 MPa over a body 1 km down (`RockMassTest`) |
| tied principal stresses (within 0.01 MPa): the axis nearest the vertical is the more compressive of the pair; a horizontal tied pair by the direction away from the largest source, else along x | `Failure.resolveTies` (S8) | rule | the stress cannot choose; the vertical is principal at a free surface (Anderson 1951); the same plane `DikePlane` takes for the same tie; without it the eigen solver chose by round-off on flat ground |
| relief outside the load patch may leave out 5 % of the topographic stress at a body (`StressField.NEGLECTED_LOAD_SHARE`): half-width = reach of each body + 2.52 × its lowest point's depth | `Plumbing.ringsFor` (S8) | chosen limit | a uniform load outside radius R gives (1 + (R/d)²)^(−3/2) of itself at depth d (Boussinesq); 5 % is below the spread of the crust's density and of Heim's rule |
| load patch: 32 × 32 cells of 16 blocks, then rings that double the half-width, in cells of a quarter of the ring's inner half-width (192 a ring); one ground sample at a ring cell's middle | `StressField` (S8) | numerical | a lumped cell of side L at distance R is off by about (L/R)², at most 6 % of its own term (`StressPatchTest`: within 6 % of fine cells); a single sample aliases rough ground in a cell kilometres wide |
| the rings grow with the deepest body and do not shrink while the plumbing lives; a new ring count makes the `Seismicity` again | `Plumbing.seismic` (S8) | rule | the source sets the size from the start, so this is rare; after a reload the size is taken from the bodies then |
| a shed share crosses at most 256 broken cells (`Seismicity.MAX_FRONT_STEPS`) | `Seismicity.shed` (S8) | numerical guard | past it the share is lost like one shed into the air (counted in `notPassed`); a broken patch that wide (10 km at 40 m) is not reached in the tests |
| a change is followed to where its bound falls below 0.01 MPa | `Seismicity` (S8) | cited limit | static stress change below which triggering is not seen (King, Stein & Lin 1994) |
| bound constants 4 (reservoir, (a/r)³ ΔP), 2 (sheet, μ w min(1/d, A/d³)), 1 (load, F/d²) | `Seismicity` (S8) | numerical | largest eigenvalue over the form, measured over the half-space by `SeismicityBoundsTest` (3.15, 1.31, 0.48) with room |
| sample stride ≤ a quarter of the distance that sets the bound | `Seismicity` (S8) | numerical | the bound changes by less than a factor of two between samples |
| a failure's patch is a circle of the cell's half-size (the smaller of width and height) | `Seismicity` (S8) | closure | one plane per cell |
| shed stress: Sneddon's penny-crack share at the receiving cell's distance (3.4 % next door), to the first unbroken cell along strike and dip both ways | `Seismicity` (S8) | closure | in the spirit of Olami, Feder & Christensen (1992); the shear case differs from the opening one by a Poisson factor of order one (verify); the rest is carried off by the medium and not followed |
| a failed cell has no cohesion or tensile strength left, friction μ on its plane | `Seismicity` (S8) | closure | a fault slips by friction |
| opening failure: mean opening 8(1 − ν)Δσ r/(3πμ), moment by the norm of its tensor | `Seismicity` (S8) | physical relations | Sneddon (1946); Silver & Jordan (1982) |
| opening failures move the ground as a point tensile crack of their plane | `Deformation.tensile` (S8) | physical relation | Okada (1985) eq. (25), tensile terms: the ground over a vertical crack sinks between raised flanks |
| a failed patch whose shallowest point is within one patch side of the surface moves the ground as the square of its area, cut at the surface (Okada 1985 eqs. 25–27); deeper patches stay point sources | `Deformation.shear`, `tensile` (products P20a) | numerical | a point source leaves no step at the surface, a patch that reaches it does; further down the two agree. The distance of one side is not from a paper |
| dikes and sills move the ground as the same rectangles `StressField` takes for them | `Deformation.dike`, `sill` (products P20a) | physical relation | Okada (1985) eq. (27), checked against `Okada92` at z = 0 to 1e-9; replaces the 2D dike shortcut (4× too much sideways) and Mogi for sills |
| a cell of a deformation source costs 30, 200 and 500 ns (Mogi, point source, rectangle) | `Deformation.drain` (products P20a) | performance | measured on the development machine (25, 180, 450 ns); hardware differs |
| a block column owes a move once what it wants differs from what is written by a whole block or more on an axis; the move is the whole blocks of the difference, towards zero | `DeformationWriter` (products P20b) | physical relation | blocks come in whole only; a field that swings by less than a block writes nothing |
| at a trace, each column books its side's half of the jump less what the interpolated cell centres give; the half fades to 0 one cell (16 blocks) from the trace and stops at the patch's ends | `Deformation.trace` (products P20b) | presentation | the jump is Okada's (1992, p. 1034); the fade and the sharp ends are not from a paper: near a tip the real field turns round it, which 16-block cells cannot hold |
| a tensile trace books its opening on the columns whose centre is within half a column's width of the trace | `Deformation.trace` (products P20b) | presentation | the columns the trace runs through, without gaps on a diagonal |
| written offsets held as a short (up) and bytes (east, north, ±127 blocks); owed moves kept within them | `DeformationWriter` (products P20b) | storage limit | 1.27 km sideways at 10 m a block |
| the writer's scan costs a step-budget unit per row of 16 columns; a trace's column 120 ns | `DeformationWriter.scan`, `Deformation.trace` (products P20b) | performance | estimates, not measured |
| a column moves from its insertion point: the highest natural, convertible block at or under the ground below its deposits, past builds, plants and block entities, never through a drawn magma body; rising copies that block into the gap, sinking removes the blocks from it down | `BlockWriter.move`, `HostWorld.shiftColumn` (products P20c) | presentation | keeps deposit layers, builds and magma bodies whole; which block of natural ground gives or takes is not from a paper |
| the insertion point is looked for over 64 blocks under the ground; a column with none that near is refused and waits for its chunk to load again | `BlockWriter.MOVE_SEARCH` (products P20c) | presentation | a build taller than that over natural ground is not moved |
| one queued move shifts a column by at most 127 blocks; the rest stays owed | `BlockWriter.MOVE_MAX` (products P20c) | storage limit | the byte the write queue keeps per write |
| a column with live lava on it, or deposit blocks owed, waits; its move stays owed | `DeformationWriter.drain` via `WorldRuntime` (products P20c) | presentation | nothing of the field is dropped; the lava's and the ledger's own blocks are written first |
| a move is charged the blocks between its start and the floor plus its length; what stands on the floor is paid in flush time | `DeformationWriter.drain`, `BlockWriter.flush` (products P20c) | performance | the true count is only known to the host at the flush |
| the ground's load on the crust is the observed top less the offset the deformation wrote | `PlumbingWorld.loadSurfaceM` (products P20c) | physical relation | a rise of the crust is its own elastic response, not mass added on it |
| a moved column takes along the entities whose feet are in it, at or over the insertion point and less than two blocks over its old top; hanging entities only when they hang from the column's floor or ceiling | `TyphonColumnMoves`, `FabricColumnMoves` (products P20d) | presentation | what stands on or in the column; a mob jumping higher, or a frame on a wall beside, stays |
| the sideways part is booked as written in whole blocks, never shifted; only the difference between neighbouring columns is written | `DeformationWriter` (products P20e) | presentation | owner decision P20-1: a uniform shift cannot be seen in blocks and would rewrite whole areas |
| a gap of w blocks between neighbours opens a crack on the w columns centred on their boundary, the odd one on the west or north side; at most 16 blocks wide | `DeformationWriter.crackPass` (products P20e) | presentation | the width is the gap; where it sits and the cap are not from a paper |
| a crack goes down to the topmost failed open stress cell under it, else one block, at most 127 blocks; set when it opens | `DeformationWriter.crackDepthOver`, `failures` (products P20e) | presentation | owner decision P20-6; no paper gives the depth of an open ground crack |
| a closure of c blocks between neighbours adds c blocks of rise, ⌈c/2⌉ to the west or north column and the rest to the other | `DeformationWriter.crackPass` (products P20e) | physical relation | volume kept (owner decision P20-1); the split is not from a paper |
| a crack opens in natural ground only and waits while deposits lie on its column; a closing crack is filled where its air still is, with the ground at its bottom (soil, sand, gravel, clay, sediment, rock), else rock | `DeformationWriter.drain`, `WorldRuntime` (products P20e) | presentation | builds, deposit layers and magma bodies stay whole; the fill is what the reads see under the crack |
| a crack's blocks are booked when queued; one refused at the flush stays as it is | `DeformationWriter.receipt` (products P20e) | presentation | a block that is no longer natural ground or air is the world's own now |
| a crack pass costs 40 step-budget units per quad, a look at the failed cells under a crack 16 | `DeformationWriter` (products P20e) | performance | estimates, not measured |
| the ground's load on the crust adds back the depth of the crack written at the observed column | `PlumbingWorld.loadSurfaceM` (products P20e) | physical relation | the rock of a crack moved aside, it did not leave |
| a column is not moved, and its move stays owed, where a block of the moved range cannot be broken by anyone (bedrock, portals, end gateways), where a sink would remove a block entity, or on Paper where WorldGuard protects a block | `TyphonColumnMoves`, `FabricColumnMoves` (products P20d) | presentation | the game's own unbreakable blocks and a player's protected or stored things stay; the field is kept, not dropped |
| pore pressure counted from the ground under standing water | `PorePressure` (S8) | physical relation | the water above loads rock and pores alike |
| alert: the day's quakes against the year's mean, at least one a day | `Unrest` (S8) | naming | the ratios 2, 5, 20 as before; one a day is the resolution of a one-day count |
| sill as the square of its area | `StressField` (S8), `Deformation.sill` (products P20a) | geometric closure | Okada's source is a rectangle; Sneddon's (1946) penny crack is the alternative |
| edifice above the reference surface: its own weight, isotropic; bodies seen from the reference surface | `StressField` (S8) | closure | the half-space has a flat surface at the mean of the patch |
| point loads split 4 × 4 within 2 cells, depth floored at half the split spacing | `StressField` topography (S8) | numerical | a point load stands for a spread one; nearer than its spacing the spread matters |
| no McTigue correction; magma pressure inside the sphere | `StressField` reservoirs (S8) | limit | the correction is closed-form only at the surface; error of order (a/d)³, about 13 % of the uplift at a/d = 0.5 (verify) |
| pore pressure at the critical pressure above 374 °C; 0 above the water table | `PorePressure` (S8) | limit / closure | the boiling line ends at the critical point; steam above the table is taken as open to the air |
| lava rubble the scoria row, the interior the dolerite row (1e-9 m/s) plus 1e-8 m/s of cooling joints, rubble a third of the thickness (half on top, half at the base), every flow aa | `GroundStructure` (S8) | calibration | Freeze & Cherry (1979) table 2.2 (joints: the low end of fractured igneous rock); Saar & Manga (1999); Macdonald (1953) for the clinker share (verify). The top clinker takes in the rain, as young flows do |
| a flow's edge: a neighbouring water cell without lava rock up to its base | `Groundwater.edges` (S8) | resolution | the edge at the size of a cell |
| a flow the lava field forgot stays in its water cell while the ground is not below its top | `Groundwater.lava` (S8) | closure | `deposit.ground` drops cold lava entries; the rock is still there |
| conduit breccia 1e-4 m/s over the conduit's length, at most 2 km below the vent, cells within its radius | `GroundStructure`, `Plumbing.breccia` (S8) | calibration / limit | top of Freeze & Cherry's (1979) range for fractured igneous rock (verify); maar-diatreme roots end at about 2 km (Lorenz 1986; White & Ross 2011, verify); no decay with depth inside that span (flag) |
| one fracture per failed cell, spaced by the cell's width along its normal | `Groundwater.project` (S8) | closure | the cubic law k = w³/12s as the tensor k(I − nnᵀ) (Snow 1969) |
| aperture: shear slip × tan 5°, plus the tensile opening while in tension (nothing of it once closed); slip and opening kept apart | `GroundStructure.apertureM` (S8) | calibration / closure | Barton & Choubey (1977) dilation at JRC 10, JCS 100 MPa, σn′ 10 MPa (verify); a mated crack's tens of µm add less than stone's own K |
| aperture at most 0.23 mm | `GroundStructure.LAMINAR_APERTURE_M` (S8) | limit | the cubic law is laminar up to Re ≈ 10 (Zimmerman et al. 2004, verify), here at a unit gradient; a Darcy model cannot carry turbulent flow |
| a column's fractures spread over the span of its failed cells | `Groundwater.project` (S8) | closure | keeps the horizontal transmissivity; overstates the vertical path where failed cells lie apart |
| frozen dike: thickness over the coarse row of its silica, in series below its tip at the K of the table or tip | `Plumbing.dam`, `Groundwater.faceT` (S8) | closure | a dike is unvesicular crystalline rock; one conductivity for the column below the tip |
| silica drops at equilibrium with quartz: what water held over the solubility of the cell it enters, and all of what boiled away; no kinetics, no dissolution where water warms | `Hydrothermal`, `QuartzSolubility` (S8) | closure | Fournier & Potter (1982) fit, 20–330 °C (verify); quartz precipitates slowly below about 200 °C (Rimstidt & Barnes 1980), so low-temperature drops come too early |
| quartz solubility held at its 330 °C value above it | `QuartzSolubility` (S8) | limit | the fit's range; near the critical point the solubility on the boiling curve turns down |
| a column's minerals lie in one layer: mean ± √3 σ of the dropped mass's elevation; the seal is even over it | `WaterPatch.sealTop` (S8) | representation | the water cells are columns; a little silica dropped far off moves the layer little |
| seal = (silica / 2650 + sulfur / 2070) / pores of the layer, at most 1; sulfur counted in the silica's layer | `Groundwater.reseal` (S8) | closure | the plan's deposited volume over pore volume, with the rock's pores as well as the fractures' (a column without fractures would otherwise seal at once) |
| a column's conductivity is worked out again when its open share (1 − seal) or its unaltered share moved by 1 % of itself | `Groundwater.RESTRUCTURE_SHARE` (S8) | limit (cost) | far inside what a conductivity is known to |
| alteration = 1 − exp(−dose / 1e10 ppm·s), from the ground down to the deepest water table seen | `Groundwater.ALTERATION_DOSE_PPM_S` (S8) | calibration | albite in acid (Palandri & Kharaka 2004, verify) at 100 °C and pH 2, 1 mm grains: about 30 years; that time taken at 10 ppm of acid gas over the ground |
| altered ground: clay (1e-9 m/s) and rock mixed by the geometric mean, `k^(1−a) K_clay^a`, in every direction | `GroundStructure.altered` (S8) | closure | effective K of ground that varies at random (Matheron 1967; Gelhar 1993); the series bound would make 1 % of clay a cap |
| altered rock's tensile strength and cohesion × (1 − alteration) | `Seismicity.tensilePa` (S8) | closure | clay has none (the CLAY row); its few kPa of cohesion left out. Disagrees with the altered-rock data (Reid et al. 2001: 28° and 300 kPa left when highly altered; Reid et al. 2010): the flank search uses them instead (P22 alteration row below) |
| a block is written argillic where the column's alteration is ½ or more | `Geothermal.ARGILLIC_SHARE` (S8) | rule | the block shows what most of it is |
| steam held under a sealed cell goes to the side cell (same chunk) that lets it up best, else back below | `Hydrothermal.aside` (S8) | closure | steam travels under a cap to the next open path; a side in the next chunk is not looked at |
| explosion: only a whole seal (1) holds pressure; P_sat(T) of a cell under it against the air, the rock and pore water over it, and the tensile strength of the cap's base | `Hydrothermal.blast` (S8) | physical criterion / limit | Browne & Lawless (2001); a partly sealed cap leaks, and the pressure between is not followed |
| crater walls at 35°, radius depth / tan 35°; the crater's volume thrown out as ejecta (products P5; the direct apron write is gone), argillic deposit | `Groundwater.explode`, `Geothermal.crater`, `BombField.blast` | calibration | angle of repose of loose debris; craters 5 m to 2 km across from foci down to about 450 m (Browne & Lawless 2001, verify); their deposits are clay-rich breccia of the cap |
| coarse sprint column: at most 24 rings (`MAX_RINGS`), none narrower than a cell; reach the source's radius plus 3 diffusion lengths √(κ t) of the sprint with κ 1e-6 m²/s (`DIFFUSION_LENGTHS`, `REACH_DIFFUSIVITY`) | `CoarseSprint` (S8) | numerical | resolution against cost; heat that leaves the footprint stays inside the column, with κ the usual rock value |
| coarse column stepped up to the highest layer with magma or more than 0.25 K off its background (`RELAXED_K`) | `CoarseSprint` (S8) | numerical | the heat field's own relaxed limit |
| coarse loss past the outer ring: a cylinder's flux at the sprint's elapsed time | `CoarseSprint` (S8) | closure | `CylinderConduction` for a column that was hot since the sprint began; the field's books take it as `deepJ` |
| coarse dikes: vertical blades in the regional strike, rising on the site's axis; no lateral dikes | `CoarseSprint.pulse` (S8) | representation limit | the coarse model does not ask the stress field for a plane; a dike that would run sideways freezes where it stands |
| coarse supply goes into the body through the dike that joined it while the column's base is above the supply's solidus | `CoarseSprint.advance` (S8) | physical criterion | `Plumbing` keeps such a dike CONNECTED until it freezes |
| coarse tolerances against exact: volume and depth × 2, mean temperature 100 K, eruptions ±1 or 30 %, checked at 600 y and 300 y of the default site | `Plumbing.COARSE_*`, `CoarseSprintAcceptanceTest`, `CoarseSprintEarlyAcceptanceTest` (S8) | acceptance limits | the plan's; the coarse column steps the rock the field assumes where it holds no section, so both bodies melt the same roof (600 y: volume 0.91, same roof; s8-design.md step 6) |
| a mixing pool does not write cells within 0.05 K of its mean (`ReservoirFinder.MIX_SKIP_K`); their share goes to the written cells by volume | `ReservoirFinder.refresh` (S8) | numerical | a write keeps a heat section awake; the share keeps mixing from making heat |
| a stalled coarse dike (stopped without a sill, still attached to the source) waits for the supply to bring the feed to K_c / √(π b / 2) less its buoyancy and to the magma for its next cell layer, unless it freezes first (its opening's solidification time); one stalled dike at a time | `CoarseSprint.Stall` (S8 step 7) | closure | `Plumbing` keeps such a dike STALLED_MOLTEN and tries it again each step; without it the coarse model missed the eruption of a fast-fed source (1100 y against 1.15 y) |
| forecast horizon 10 000 years (`Forecast.HORIZON_YEARS`) | `Forecast` (S8 step 7) | limit (performance) | the span `SprintBenchmark` holds the reduced model to; past it the forecast says "none within" |
| forecast ranges: volumes and times × or ÷ 2, a column height × or ÷ 2^0.241 | `Forecast` (S8 step 7) | acceptance limits | step 6's volume tolerance; H ∝ Q^0.241 (Mastin et al. 2009) |
| a forecast dike's path keeps the overpressure it left the body with | `Plumbing.path` (S8 step 7) | closure | the live tip's overpressure falls as it rises; it only decides whether a failed plane is taken |
| forecast lava: Graetz number 300 at the stop (`LAVA_CRITICAL_GRAETZ`), a channel as wide as the vent, Jeffreys depth; slope the steepest drop over 16 blocks | `Forecast.lavaLengthM` (S8 step 7) | closure | Pinkerton & Wilson 1994 (verify); not `conduit.criticalGraetz`, which is the confined conduit's; the channel does not widen down the flow |
| stressed zones: the 64 tracked cells with the smallest margins, grouped by compass flank (or under the summit within 24 blocks), the 3 highest shown | `Forecast.zones` (S8 step 7) | presentation, limit (cost) | the design's "three closest"; 24 blocks is the distance at which a dike's arrival counts as the main vent |
| forecast for the inspect line kept until mode, supply, holds, a sprint, conduits, dikes or bodies change, or the window passes | `Plumbing.forecast` (S8 step 7) | numerical | event-driven: no forecast per sample |
| style mass rates when no intensity is given (kg/s): Hawaiian 1e3–1e6, Strombolian 1e2–1e5, Vulcanian 1e5–1e7, Plinian 1e6–1e9, Pelean 4–40 m³/s and lava dome 0.5–6 m³/s at 2600 kg/m³, Surtseyan 1e4–1e6 (products P15a: about 1e5 at Surtsey, Thorarinsson 1967 **verify**; an estimate, flag; owner accepted 2026-12-17); the solver aims at the range around its geometric middle (no score inside it) | `StyleSolver.observedMassRateKgPerS` (S8 step 7) | observed ranges | Houghton & Gonnermann 2008, Mastin et al. 2009, Morrissey & Mastin 2000, Carey & Sigurdsson 1989, Sparks et al. 1998, Sherrod et al. 2008; verify each row |
| a guided Hawaiian's fountain height (m): 3–580; outside it the solver takes no point as Hawaiian. A guided Plinian's column has to keep a buoyant part (an umbrella). Both bound the search; the classifier's margin still ranks inside them | `StyleSolver.HAWAIIAN_FOUNTAIN_M`, `StyleSolver.traitMargin` (products, step solver-water) | observed range | Flynn 1992 (3–5 m fissure fountain on Kilauea's east rift) to Richter et al. 1970 (1,900 ft at Kilauea Iki 1959); Mauna Ulu reached 540 m (Swanson et al. 1979). Flag: higher fountains elsewhere (Izu-Oshima 1986, about 1.6 km) not read |
| stress layer: overlay ramp 0 to 1 of strength | `InspectLayer` (S8 step 7) | presentation | failure at 1 |
| ground layer: bar and overlay on the log of the uplift's size, 1 cm to 10 m | `InspectLayer` (products P20f) | presentation | colour ramps only; 10 m is a block at the default scale |
| fissure segments: an odd number over the dike's surface stretch, each about one heat cell long | `Plumbing.fissure` (S8 step 8) | numerical | one heat cell is the resolution of the wall heat; odd, so the middle of the elliptical opening is one segment |
| segment widths from the elliptical opening of a pressurised crack, w_max = the dike's opening or 4/π its mean thickness | `Plumbing.fissure` (S8 step 8) | physical law | Sneddon 1946, Pollard 1987; the stress field's own opening along strike is not used (flagged) |
| a fissure vent a user or guided mode opens: the same segments over the vent record's length, centred on it; w_max where the segments carry the conductance of the pipe the solver or the user gave, π r⁴ / 8 = Σ l w³ (η / η_i) / 12, with each segment's magma cooled as the flow it opens for cools it at the conduit's age (8 passes; so a new fissure is sized as hot as its magma came; the user's pipe, opened for no known flow, as hot as it came) | `Plumbing.fissure(…, Line, …)`, `ConduitState.size` (products P10; fissure-cooling) | closure | the radius the style solver searches over is that pipe; it solves the slots of the vent's line scaled to it (`Plumbing.shapeOf`), as hot as the magma came, so the two agree for a new fissure. Before the contact time (row below) the hot sizing froze a 600 m guided Hawaiian fissure within two minutes, because the solver's radius sat on the steady freezing speed |
| a fissure vent one block long is a crater | `Plumbing.Line.of` (products P10) | numerical | as the hosts draw it (`FabricVolcano.columns`) |
| one width per segment, taken at its top, where its magma has cooled most | `ConduitState.flow` (S8 step 8) | closure | the top closes first (Bruce & Huppert 1989); the width does not vary with depth |
| the integrator's pipe has the conductance of the segments, π r⁴ / 8 = Σ l w³ (η/η_i) / 12 | `ConduitState.fitRadius` (S8 step 8) | closure | only the radius is the pipe's: since P10 (owner decision 2 of 2026-12-16) the conduit solves each segment as a slot (rows below), so speeds are the slots' |
| a fissure's conduit: each segment a slot of its own width and length, friction (3 η / a² + f ρ / 4a) on the half width a, under the common chamber pressure; each slot's rise speed, gas loss, fragmentation and jet its own | `Conduit.slots`, `Conduit.Shape` (products P10) | published law | Wilson & Head 1981 eqs. 3, 11–14 (A = 24 for a fissure, K on the half width; read in full). The friction factor is the pipe's `conduit.friction` |
| a fissure's output: rates summed over the slots; jet and column speeds the root mean square over what each slot jets (their mean kinetic energy); sizes geometric means, shares means, each over the mass it describes; the driving pressure the mean over the volume drained | `Conduit.merge` (products P10) | closure | one output for the integrator, the classifier and the column; each slot's jet speed and share of what is thrown are kept (`VentOutput.slotJetSpeedMPerS`, `slotThrownShare`) |
| a fissure stays open while its widest slot does: its rise speed against the Graetz criterion on that slot's half width | `Conduit.merge`, `ConduitInput.freezingSpeedMPerS` (products P10) | closure | W&H eqs. 21–24 take the same form for a pipe's radius and a fissure's half width; the narrower segments freeze by their own wall balance (`ConduitState.flow`) |
| a slot's fountain cloud is the whole fissure's at the slot's own rate per metre; groundwater split between the slots by what each erupts; standing water runs in over a slot's rim 2 (l + w); a slot's gas slugs are `conduit.slugLength` half widths long | `Conduit.slots`, `Conduit.through` (products P10) | closure, flag | the cloud and the water are the fissure's, not a slot's; slug flow in a slot is not in our sources |
| slot Nusselt numbers 7.54 (developed), 1.233 and 1.849 Gz^(1/3) (local and mean, developing) | `ConduitState.flow` (S8 step 8) | published law | Shah & London 1978; verify the coefficients |
| superheat along a segment falls as e^(−NTU); viscosity at the log-mean superheat with the crystals of that temperature; 4 passes of the flow split | `ConduitState.flow` (S8 step 8) | closure, numerical | heat-exchanger form; Wylie et al. 1999 for the viscosity feedback; the pass count is flagged |
| a segment's magma cools over the time it has met the walls, τ = min(L / u, the conduit's age): NTU = Nu k τ / (ρ c w²), Gz = (2w)² / (κ τ), Shah & London's slot Nusselt numbers on that τ. The age is every flow and rest since the conduit opened, on the flow clock its transit is on (`ConduitState.heldS`); it only grows. The walls' history (row below) is on the conduction clock and is not the age | `ConduitState.split` (products, fissure-cooling) | closure | a new fissure fills with magma as hot as it came; the steady heat-exchanger form needs a transit's time. Taylor-West & Llewellin 2025 (JFM, open, read): a hot start relaxes to the localised steady state over about 2 h²/κ, days for Hawaiian fissures. Flags: Lévêque's entry-length Nusselt number used on a time of contact; the magma that sat in the slot through a rest is counted as in contact with the walls |
| a conduit, pipe or fissure, freezes shut on the Graetz number of the time of contact, a² / (κ min(L / u, age)) < `conduit.criticalGraetz`: no rise speed stops a conduit younger than a² / (κ Gz_c) (a pipe's radius, a fissure's widest slot's half width), the steady freezing speed after that | `ConduitInput.freezingSpeedMPerS(age)`, `MagmaFeed.ageS`, `MagmaSystem.advance`, `ConduitState.balance` (products, fissure-cooling; pipes in step pipe-end) | closure | the same contact time as the row above, for W&H 1981's criterion; the pipe's wall balance takes it too. The style solver, `Decline`, guided sizing and `Forecast` take the speed of the age the conduit has when the eruption ends (`Decline.followed` for a running one). `CoarseSprint`'s end takes it too, for a new conduit (`Decline.Follow`); `ManualHold` reports when a natural conduit of its age would freeze (`freezesInS`) (step pipe-end-2). Flag (owner decision 13 of 2026-12-19): a pipe that repeats behind a plug keeps the steady speed (`ConduitState.ageS`), planned and run, because its first eruption would trickle on its recharge until its magma has cooled (19 h for `GuidedModeTest`'s Vulcanian) and the plug would not be met again in the interval it was sized for. Flag: the sprint's eruption takes no time, so no recharge comes in while it declines |
| a guided fissure that starts below the steady freezing speed has no decline to its freezing end before its slots' magma has cooled: its feed holds the volume asked, the rate times the time, over the fall to where the slots stop draining, C = Q T / (P − P_drain). The flow then falls about e-fold over the time asked; the slots freeze after a² / (κ Gz_c), which the start reports when it is longer | `Plumbing.applyGuided`, `Decline.drainEndPa`, `ConduitInput.freezingAgeS` (products P10, step mauna-ulu) | closure | the steady decline's end does not exist for such a start (it gave a capacity of 1e-6 m³/Pa, an eruption over in a minute), and the fall to the drain's end never ends in finite time (Q goes linearly to 0), so `Decline`'s time integral cannot size it. Flag: the volume rule is a choice, not a source. Since step pipe-end the free surface ends a young fissure's decline, so this applies only where the fissure is already older than a² / (κ Gz_c) when the eruption asked for ends |
| a conduit's walls take Duhamel's superposition of their history: hot for the present flow (`ConduitState.hotS`), back at the rock's temperature while they rest (`restS`), hot before that for the earlier flow (`earlierHotS`), all on the conduction clock; loss f(t) − f(t + rest) + f(t + rest + earlier). A flow that stops is lumped with the earlier span into one that keeps their total time and their time-weighted mean age | `ConduitState.wallLossWPerM2`, `planeWallLossWPerM2`, `heated`, `rested` (products P10, fissure focus) | closure | Carslaw & Jaeger 1959 half-space and cylinder fluxes, superposed (linear conduction). The surface back at the rock's temperature through a rest is a bound: the plug or the frozen magma in the conduit cools more slowly. A long repose leaves a fresh wall; no rest leaves the flux where it was. The lumping keeps the long-time memory, not each eruption's own |
| a quiet fissure freezes on half the width of its widest segment | `ConduitState.freezeS` (S8 step 8) | closure | the same (a²/κ)(1 + L/cΔT) estimate as the pipe, with the slot's half-width |
| a dead flank vent retires when no reservoir's middle is within its breadth, at least 500 m | `WorldVolcano.reservoirUnder` (S8 step 8) | limit | the derived genesis test (7.2), unchanged; the 500 m floor is flagged |
| inspect: look reach 100 blocks (`Inspector.REACH`), fluids included; probe at most 4096 blocks; update every `inspect.updateTicks` | `Inspector` (S7) | presentation | what a player can point at; replaces the S2 values (64 blocks, a session dropped after 4 silent updates: sessions now live from `on` to quit) |
| pins: 8 a player, sampled every 20 ticks, rings of 120 samples, 16 of them on the wire | `Inspector`, `Pin` (S7) | presentation | two minutes of trend at one sample a second; small enough to send every update |
| overlay: 33 × 33 blocks, every 2nd update, the cell's temperature (not interpolated) | `Inspector.cells` (S7) | presentation / cost | the design's square; the cell value costs half the interpolated one |
| bar and marker scales: 0–1200 °C, water table 0–64 m, lava 0–8 m, gas and magma as fractions | `InspectLayer.fraction` (S7) | presentation | colour ramps only; no physics reads them |
| controls: 10 a second a player | `Inspector.control` (S7) | abuse limit | the design's rate; a key held down cannot flood the world lock |
| feed: view distance + 64 blocks; states every 10 ticks, subsurface streams every 20, features every 40; a viewer unreported for 100 ticks is not planned for | `VisualFeed` (S7) | presentation / cost | the design's range; the periods spread the planning over ticks (each player has its own phase) |
| feed: at most 512 messages waiting a player (the least urgent dropped and planned again on its next change), 256 effects a tick, 2048 lava cells a vent | `Viewer`, `VisualFeed` (S7) | memory bound | bounds what a slow or absent client can pile up; 2048 cells are 18 kB, two ticks of the default budget |
| feed: credit of `visual.bytesPerTick` a tick, at most one part (32 KiB) of burst | `Viewer.drain` (S7) | rate limit | the average is the setting; the first piece of a message always goes, so nothing waits forever |
| subsurface messages built once per 20 ticks for every player together | `VisualFeed.queueBuilt` (S7) | cost | data shown to many players is at most one period old; planning for 100 players fell from 3.2 to 0.4 ms a tick |
| wire quantisation: temperature 24 steps per doubling of 1 + T, ppm 12 per doubling, flux 25 per decade from 1e-8, silica 35–80 wt%, fractions ×255 | `VisualProtocol` (S7) | resolution | a few % per step, enough for colours and HUD lines; the INSPECT message carries floats |
| parts of 32 KiB, a message at most 4 MiB, 64 open streams, 10 s idle | `Chunker`, `Reassembler` (S7) | protocol bounds | the design's values |
| `MAX_POCKETS` 256 lava pockets kept, the largest first | `CaveObserver` (S2) | performance | candidates for Gaia only |
| `geo.reservoirDepth` 10 m | shallow state | resolution | sub-cell near-surface layer (hephaestus) |
| 37 °C, saturation 0.6 and 0.5, 80–160 °C | feature names | naming / mineral stability | hot-spring definition (above body temperature); a geyser needs liquid; cinnabar deposition range (hephaestus) |
| aureole 300 °C | baking | mineral reaction onset | hornfels-facies onset; one grade only because the block palette has one |
| 60 °C plants, 300 °C wood, 120 °C entities, 50 °C spawn, 70 °C + dose cooking | effects | biological / gameplay | protein denaturation and wood ignition; gameplay values where no single physical limit exists |
| SO2 5 / 100 ppm, H2S 100 / 500 ppm, CO2 40 000 ppm | `GasHazard` | health limits | NIOSH irritation and IDLH values *(verify)*; nausea at the first, damage at the second |
| felt amplitude `10^M (100 m/r)^1.5` | tremor effect | presentation | hephaestus heuristic; affects shaking only |
| 1 K allocation, 0.05 K sleep, 1 mm head, 1 ppm gas | activity | numerical tolerances | decide what is stored and stepped, not what happens |
| heat: free a section under 0.25 K (`RELAXED_K`) whose neighbours are under 1 K (`ALLOCATE_K`) | heat activity (S1) | numerical tolerance | a quarter of the allocation limit, so a freed section is not allocated straight back; what it held is booked (`relaxedJ`) |
| heat: step length = 16 × 0.05 K ÷ fastest cell change, within stability 0.4 (`RATE_STEPS`, `RATE_K`, `STABILITY`) | heat rate classes (S1) | numerical | the "0.05 K sleep" tolerance as an accuracy rule: no cell changes by more than 0.8 K in one step; power-of-two classes 2^-20 to 2^40 s |
| heat: face exchange never past half way to equal temperatures | pairwise faces (S1) | numerical | bounds the exchange over a long span between sections of different rates; energy is moved, never made |
| heat: `maxLagS` 600 s of physical time before owed work is caught up or skipped | heat stepping (S1) | performance | with the 8-step rule: under it stepping is exact and cheap enough. Field of `HeatField`, not yet a setting |
| heat: region kept in memory while a section steps at least once a day (`KEEP_AWAKE_S`) | heat persistence (S1) | performance | decides only what is evicted after a save |
| view: ground within 0.5 K of its background is published as "not warmed" (`VIEW_K`) | `FieldView` (S1) | numerical | keeps the lock-free map to the warm places only |
| standard air 15 °C where no biome was seen; lapse 6.5 K/km; biome temperature t → (t − 0.15) × 22 °C | `SurfaceModel`, `HostWorld.celsius` (S1) | chosen mapping | ISA sea-level values; the linear map puts the vanilla snow line (0.15) at 0 °C and desert (2.0) near 41 °C. Gameplay temperatures have no unit; this is the one place they get one |
| surface model: 4-block column cells, nearest observation within 8 cells, else the region mean, else the datum | `SurfaceModel` (S1) | resolution / closure | an estimate only until the column is observed; corrected with the energy booked |
| a cell is void if more than half its blocks are; else the commonest rock | heat materials (S1) | majority rule | the same rule as `m ≥ 0.5` |
| service: 25 % of the world's slice on top of it, at least 0.1 ms per tick | `WorldRuntime.serve` (S1) | performance | bulk reads are world access, outside the engines' slice; becomes a share of the `caves` reader in S2 |
| `RockTable` rows of ROCK, DENSE_ROCK, SAND; all SiO2 and H2O columns | materials (S1) | chosen | the hephaestus table has no generic crust; neighbours' values |
| `MAX_CHANGE_PER_SUBSTEP` 0.01 | `MagmaSystem` | numerical | existing |
| `MAX_FLOW_FALL_PER_SUBSTEP` 0.1, `CROSSING_MARGIN` 1e-6; a sub-step is cut where the line the flow is taken on reaches an end (the free surface's freezing flux while it is uncrusted, the freezing flux of the crust of its age while it crusts, found by `CRUST_BISECTIONS` 60 bisections over the sub-step or `CRUST_SEARCH_RELAXATIONS` 50 relaxation times where nothing else bounds it, the freezing speed as proportional to the flow, the age a² / (κ Gz_c)), or would carry the pressure past P₀ (half way then) | `MagmaSystem.untilEnd` (products step pipe-end; the crust in pipe-end-2) | numerical | the flow drops by two orders where the magma stops fragmenting, and the line on the branch above carried a 120 s step far down the coherent trickle below: the end then moved with the step size (12 h case: 43,041 s at 30 s ticks, 43,140 s at 120 s) |
| the vent's free surface starts to crust when ρ Q ΔH < A q₀ and freezes over when ρ Q ΔH < A q(t): A the conduit's opening open to the air (π r², a fissure's Σ l w over the slots with no lava standing over them), q = ε σ (T_s⁴ − T_a⁴) + h (T_s − T_a) (ε 0.95, h 50 W/m²/K, `LavaConfig`'s), T_s the magma's temperature for the uncrusted surface (q₀) and, for a crust t old, Hon et al. 1994's crust line T_s = ln(t / 145.79 h) / −0.01644 °C, no hotter than the magma, no colder than the air; ΔH = c (T − T_solidus) + L (1 − crystals) on the melt degassed at the vent | `VentSurface`, `MagmaSystem.advance`, `MagmaSystem.crustAgeS`, `Decline.end` (products step pipe-end; the crust in pipe-end-2, owner decision 12) | physical criterion, closures | the crust's onset as `LavaField` grows a crust; then the crust's loss falls as it ages, from the uncrusted surface's to a crusted one's (Flynn 1992 measured 3–8 kW/m² over a crusted lake, between the two). The line is a pahoehoe lobe's crust as Harris & Rowland 2001 and Harris et al. 1998 (fig. 6, to 50 h) give it; Hon et al. 1994 itself is not open (REQUESTS.md, verify). Flags: a lobe's crust, not a lake's (Flynn's lake crusts under 30 min old were 80–350 °C, cooler than the line); the hot cracks are not counted; the line past its data (about 50 h) is extrapolated to the air's temperature; a flow back above A q₀ carries the crust off; a new eruption starts only at a flow that keeps the surface uncrusted; a lake fed with no net throughput (exchange flow) is not modelled; lava standing over the vent and a surface under water are not counted (no end from the surface there); the area is the conduit's, not a crater's. Harris et al. 1999 not read (REQUESTS.md) |
| a crust can freeze the vent over from `LINE_FROM_S` 1 s on, the youngest age Harris & Rowland 2001 quote Hon's line at (800 °C); for magma cooler than that, once the line is `SKIN_K` 1 K below the magma's temperature | `VentSurface.skinAgeS` (products step pipe-end-2) | chosen (1 s), numerical (1 K) | the line has no data younger than that, and below a few ms it is above the magma's temperature, so a crust that young loses what the open surface loses. Counted from its onset, a flow that steps down at a tick (the wall balance narrows the conduit between steps, about 1 % a minute for `GuidedFissureTest`'s fissure) ended the eruption within a millisecond of the crust's start, at 60 s ticks but not at 30 s |
| a running conduit the recharge holds up before an end, while it is younger than a² / (κ Gz_c), is held there until it has cooled and then freezes on the steady speed (the steady decline ends before then) | `Decline.cut` via `Decline.followed` (`Forecast`) (products step pipe-end-2) | closure | what the integrator does: the age-limited freezing speed is 0 until then. Since the crust lets a waning flow run under it, a dike fed by the source's supply (`ForecastTest`) is held about 20 days at its supply under a crust, then freezes |
| `SLOPE_STEP` 0.001 of the driving pressure, towards the balance | `MagmaSystem.slope` | numerical | the drain's local slope for the relaxation; the chord Q / p overshot steep onsets (magma-step, 2026-12-17) |
| cell shift `s`, smooth basalt as gabbro (S4: blackstone is `SCORIA`) | expression | display | block resolution, like `scale.lavaDisplayThickness` |
| write shares LAVA 40.625 %, MAGMA 15.625 %, FEATURE 12.5 %, ALTER 12.5 %, DEPOSIT 12.5 %, MOVE 6.25 % of `world.blockWrites` (800) | `BlockWriter` (S4; DEPOSIT products G4; MOVE products P20c) | performance | what is seen first gets most; a share nobody asks for goes to the others. DEPOSIT's eighth came half from LAVA, half from MAGMA (D11), and MOVE's sixteenth the same way; estimates to tune against the tick guard |
| conduit columns of sheets are radial: kept upright | `BlockExpression.sheetAxis` (products G1) | closure | a conduit's joints face its walls all round; one block axis cannot show that |
| exit temperature = the magma's | `Conduit` (products G1) | closure | the conduit is lumped; cooling by gas expansion is not modelled (P1 may need it) |
| `Metals.BASALT` F 0.02 wt% | `Magma.Metals` (products G2) | default, **verify** | inside the 100–300 ppm of MORB (Saal et al. 2002); nodes `source.fluorine`, `magma.fluorine` set it per site |
| `F_FLUID_PARTITION` 0.3, `CL_FLUID_PARTITION` 10 | `Magma` (products G2) | uncertain coefficients, **verify** | inside 0.1–1 for F (Webster 1990; Carroll & Webster 1994) and 5–100 for Cl (Webster 1992; Shinohara 1989); to check against Aiuppa et al. 2009 |
| Cl and F partition between gas and melt only; crystal fraction by volume taken as by mass | `Magma.exsolvedHalogens` (products G2) | closure | both are incompatible; crystals are about a tenth denser than the melt |
| F perfectly incompatible (D = 0) in mantle melting | `MantleMelting` (products G2) | closure | as Cl; real D for F is small but not zero |
| F stays in the pool at cumulate | `PlumbingWorld.cumulate` (products G2) | closure | as Cl: crystals take neither |
| pumice glass 2350 kg/m³; pumice bed 700 kg/m³, so porosity ≈ 0.70 | `RockTable` (products G3) | material, **verify** | rhyolitic glass; the bed is the middle of the 400–1000 kg/m³ of pumice fall beds (`block-palette.md`) |
| a juvenile lapillus is `PUMICE` below water's density (1000 kg/m³), else `SCORIA` | `Palette.lapilli` (products G3) | physical criterion | pumice floats, scoria sinks (USGS volcano glossary); colour is not told apart, so a floating basaltic clast is pumice (flag) |
| `RED_SCORIA` shares the `SCORIA` row | `RockTable` (products G3) | closure | oxidation changes the colour, not the clasts |
| a display's join grace 20 ticks | `Displays` (products G7) | presentation | a Fabric client says hello shortly after joining |
| view cone: 70° field of view on a 16:9 window (55° to the corners) | `Displays` (products G7) | presentation | vanilla's default field of view; the window shape is assumed |
| keyframe period grows with √(distance / near), at most 59 ticks | `Displays` (products G7) | presentation | keeps the chord error g·T²/8 at the angle it has at the near distance; 59 is the setting's upper bound |
| `products` engine share 1; its phases column 0.1, bombs 0.25, tephra 0.25, apply 0.4 | `ProductsEngine` (products G4) | performance | estimates (D11) to tune against the tick guard |
| `MAX_LAYERS` 8 per column; deeper layers merge by thickness | `DepositGround` (products G4) | storage | the mod draws the top of the stratigraphy; merging keeps the mass |
| `terrain` engine share 0.1; a generator height counted as 20 work units | `Terrain` (products G5) | performance | estimates to tune against the tick guard; a noise column takes tens of microseconds |
| terrain heights between surface-model cell centres are bilinear | `Terrain` (products G5) | closure | the surface model keeps one column per 4-block cell; an exact floor replaces it where read |
| D-infinity on a flat of the filled ground takes the D8 direction | `TerrainMath.dinf` (products G5) | closure | Tarboton (1997) resolves flats by Garbrecht & Martz (1997); D8 there steps towards the flat's nearest way out |
| water leaves the terrain model at the edge of the tiles held | `Terrain` (products G5) | boundary | tiles exist only where a user asked; upslope area outside them is not counted |
| `BUILT` takes the ROCK row (density, conduction, permeability, Hoek–Brown) | `RockTable` (products G6) | chosen | a placed block keeps no material; player blocks are mostly stone, brick and concrete. The 1 m apparent scale for building damage comes with D6 |
| `atmosphere.windSpeed` 20 m/s at the tropopause | `Atmosphere` (products G9) | estimate | an ordinary mid-latitude day; jet streams reach 50 m/s and more. Setting |
| wind falls linearly above the tropopause to calm at twice its height | `Atmosphere.windShape` (products G9) | closure, **verify** (the slope) | Carey & Sparks 1986 and Bonadonna & Phillips 2003 give the rise to the tropopause. The linear fall above it is confirmed as a form: Bonadonna et al. 2005 (read), Table 2 note, describe Bonadonna & Phillips's wind model WM2 as a linear rise to the tropopause and a linear decrease beyond. Its slope (calm at twice the height) is not given there; Bonadonna & Phillips 2003 and Carey & Sparks 1986 not read |
| wind × (1 + 0.25 rain level + 0.25 thunder) | `Atmosphere` (products G9) | estimate (D1) | gusts in convective storms run 1.3 to 1.5 times the mean wind; vanilla weather carries no wind |
| rain while vanilla rains = yearly precipitation / (18 000 / 114 000) × rain level | `Atmosphere` (products G9) | chosen mapping (D27) | the share is vanilla's mean rain and clear durations, so a year of game weather brings the biome's yearly rain (`water.rainMax` × downfall) |
| relative humidity = biome downfall, saturated at full rain, 0 above the tropopause | `Atmosphere` (products G9) | chosen mapping | vanilla's downfall is its humidity parameter; the stratosphere's few ppm of water are taken as dry |
| partial collapse: where the top-hat jet stalls dense, the jet is read with Gaussian profiles; the magma in the rings lighter than the air rises from the stall height with the air it mixed with, the rest collapses; no ring buoyant = total collapse | `Column.Run.margins` (products P1) | closure, **verify** | D3: onset at the top-hat limit (EGU2008-A-05573, read); far edge and share emerge. Rings mix magma and entrained air at constant enthalpy; mass flux given the velocity's Gaussian (density change across the jet left out); the core unmixed where the mean needs it. Checked against Neri et al. 2002, Neri et al. 2003 and Di Muro et al. 2004 (read), with the variable α_e: fountains collapse at 1 km (collapsing), 3 km (transitional) and 5 km (far side) as theirs; fully buoyant from 3.05 wt% (their D1 3.0); band about 0.85 wt% wide (theirs 0.5–1.5). Less above the fountain than theirs: none while collapsing (theirs 2–10 %), 14 % at the far side (theirs about 30 %). Carazzo et al. 2015 (intensity of collapse, its scaling) not read in full (flagged) |
| radial entrainment α_e = C/2 + (1 − 1/A) Ri + (R/2) d ln A/dz, Ri = g′R/W², g′ = g(ρa − ρ)/ρa; C 0.135; A of the dense jet 1.1 at the vent, cubic to 2.45 − 1.05 e^{−0.00465 z/D} at z/D = 10 | `Column.entrainment`, `ENTRAINMENT_C`, `JET_SHAPE_*` (products P1, re-fit d3-entrainment) | sourced | Kaminski, Tait & Carazzo 2005 (eq. 3.33); Carazzo, Kaminski & Tait 2008 JVGR eqs. 9, 12 and JGR eq. 13 (all read). Neutral jet 0.0675, Mount St Helens vent about 0.04. Collapse onset for Mount St Helens 1980 3.0e8 kg/s, in the field band 2.5–5e8 (α 0.1 gave 1.9e9); Neri et al. 2002's band now ends at 3.05 wt% (theirs 3.0; α 0.1: 2.3) |
| A = 1.42 wherever the column is lighter than the air | `Column.PLUME_SHAPE` (products P1) | closure, **chosen** | the pure plume's far-field A (Carazzo et al. 2008 JGR eq. 14, read). Eq. 14 is printed 1.42 − 4.42 e^{−0.2188 z/D} (both signs checked in the PDF's text): A 0.92 at z/D = 10, the near cubic from 1.33 dipping to about 0.83. That is a pure plume developing from its own source; the column's buoyant part grows out of a developed jet, so the near part is not used (chosen). JGR's forced-plume rule (eq. 17) is not used: Fischer's length needs a buoyant source. Pure plume in uniform air comes out at α 0.128 (0.12–0.16 measured); heights 0.8–1.05 of Mastin et al. 2009 |
| α_e never below 0 | `Column.entrainment` (products P1) | chosen, flagged | the law has no floor; lab range Ri ≥ −0.11 (Kaminski et al. 2005). It turns negative past Ri ≈ −0.75 at the vent, and the column has no detrainment. Makes Neri et al.'s A1 (Ri ≈ −1.3) collapse whole with no air mixed |
| Ri on the rise speed W: in a bent plume buoyancy works on the rise only | `Column.Run.derivs` (products P1) | closure | the papers' plumes are vertical in calm fluid; keeps the Ri term bounded where the wind bends the plume over. The cross wind keeps its β term |
| scalar over velocity width of the jet λ = 1.1 | `Column.JET_SCALAR_WIDTH` (products P1) | sourced | van Reeuwijk et al. 2016 (DNS, read): "for jets, we observe that λ ≈ 1.1"; plumes about 1 |
| clasts falling faster than the plume rises at H_b fall back around the vent (fountain); one correction step | `Column.compute` (products P1) | closure, estimate | Carey & Sparks 1986 support criterion; where below H_b a clast leaves, and how far out it lands, is not followed |
| the column's clast sizes are the conduit's log-normal cut at the jet's carried size | `Conduit.column`, `Column.Source.grainMaxM` (products P1) | closure | the jet's sieve at the vent; no sorting inside the jet |
| umbrella from 2 H_b − H_t to H_t; its share above the tropopause goes to the stratosphere | `Column.Result` (products P1) | estimate | the umbrella straddles H_b; Sparks 1986 gives H_b ≈ 0.7–0.75 H_t |
| umbrella λ 0.2 in R = (3λNq/2π)^{1/3} t^{2/3} | `column.umbrellaShape` (products P1) | coefficient, **verify** | Suzuki & Koyaguchi 2009; Costa et al. 2013 full text not read |
| β 0.5 cross-wind entrainment | `column.windEntrainment` (products P1) | calibration | Bursik 2001; 0.3 to 1 in the literature |
| c_p of water vapour 2000 J/kg/K | `Column.C_VAPOUR` (products P1) | estimate | steam tables give 2.0–2.3 kJ/kg/K over 400–1300 K |
| no phase change of water above the vent; no kinetic energy in the enthalpy | `Column` (products P1) | model limit | Woods 1993 moist plumes not modelled; kinetic energy is a few % of the enthalpy |
| a wet or non-fragmented column leaves at its sound speed √(n R T) | `Conduit.flow` (products P1) | closure | choked flow at the vent (Woods & Bower 1995); crater geometry not modelled |
| water-fragmented melt has the brittle ash median; the column median is the mass-weighted geometric mean | `Conduit.flow` (products P1) | closure | Wohletz 1983: thermal granulation makes fine ash |
| a jet buoyant at its stall, and the buoyant margins of a partial collapse, restart at √(g′ r) with r the jet's radius | `Column.Run` (products P1) | numerical | no source for the restart speed (flagged) |
| RK4 step the shorter of 0.5 r and 0.25 of the mass or rise-momentum change length, within 0.25–250 m; air tabulated every 250 m to 50 km; 12 bisections; cache buckets 1 %, 4096 results; sources under 1 g/s not solved | `Column` (products P1) | numerical | within 0.5 % of steps four times shorter (heights, collapse and fall shares); heights move by about a quarter of the bucket |
| a guided feed is sized again for the time left once its conduit's radius moved by 1 % since the last plan | `Plumbing.RADIUS_DRIFT` (products P1 review) | numerical | the flux goes about as r⁴: a plan is then about 4 % off; each plan starts from the radius of the moment |
| ash extinction efficiency Q_ext 2 (grains much larger than the wavelength) | `Column.EXTINCTION_EFFICIENCY` (products P1, mod display; also `AshAir.Q_EXT`) | physical relation, published | Lock 1995 J. Opt. Soc. Am. A 12 (read): about 2.0 for a large sphere, half deflected rays, half diffraction, oscillating about 2 with size. Gasteiger et al. 2011 ACP 11 (read): 2.48 for retrieved ash of r_eff 1.2 µm, near the first peak; the finest class here (φ 8, 4 µm) has x ≈ 23 |
| extinction per kg from the Sauter diameter of the column's log-normal sizes by mass, cut at the largest carried clast | `Column.Result.extinctionM2PerKg` (products P1, mod display) | physical relation | Hatch & Choate 1929 for the uncut case; assumes the median is by mass and the grains are spheres of the clast density |
| ash colour (0.42, 0.40, 0.38), steam white 0.92, ambient share 0.6 and direct sun 0.4 by the outward normal | `ColumnBlock`, `eruption_column.fsh` (products P1, mod display) | presentation | display only; no self-shadowing or multiple scattering |
| at most 8 columns drawn, the nearest; 24/48/96 ray steps (client setting); the Gaussian column reaches 2 top-hat radii | `ColumnRenderer`, `ColumnBlock` (products P1, mod display) | presentation | GPU cost bounds; past 2 radii the Gaussian is e^-8 of its centre |
| lightning charge from the ash under 2 mm the buoyant column carries (no ice, no water term) | `Lightning`, `Lightning.ASH_SIZE_M` (products P2) | closure | fracture and collision charging of ash (Cimarelli et al. 2022; Smith et al. 2021, both read). 2 mm is the ash class, not a fit; lapilli are left out. Ice charging is added separately (rows below) |
| ice flashes 1.18e-4 a minute per kg/s of ice crystals, no intercept | `Lightning.ICE_FLASHES_PER_MIN_PER_KG_S` (products P2) | closure | Deierling et al. 2008 (read): thunderstorm total flashes against their crystal-flux estimate, linear fit r 0.93, f = 1.18e-4 F_i − 14.8. The intercept is left out (the flux hypothesis has none; a thunderstorm threshold is not a plume's). A thunderstorm law applied to plumes |
| ice crystal flux = 0.01 of the water the buoyant column carries (magmatic gas and external water, all frozen) | `lightning.iceShare` (products P2) | estimate | Deierling's estimate is 1–2 orders below a model's updraft ice flux; the column's water is more than its crystal flux (graupel, vapour), so the 2-order end. No ambient moisture, no microphysics |
| ice charging only with the air at the column's top at or below −20 °C | `Lightning.ICE_TOP_K` (products P2) | closure | top of the charging zone at −15 to −30 °C (Deierling et al. 2008, read); substantial ice and more lightning below −20 °C at Eyjafjallajökull (Woodhouse & Behnke 2014, read) |
| steady flash rate F = F₀ (Ṁ_ash / 1e6 kg/s)^b, F₀ 119 a minute | `lightning.flashes` (products P2) | calibration | Augustine 28 Jan 2006: 108 near-vent and 300+ plume flashes (Thomas et al. 2010, read) for a 3-min explosion of about 1.4e6 kg/s (Mastin et al. 2009 inverted from the 10.5 km top; the paper gives no rate). Its tephra taken as all ash. An impulsive explosion: steady columns flash far less per kg (Eyjafjallajökull at most 67 an hour, Woodhouse & Behnke 2014, read), which the model cannot tell apart until P17 |
| exponent b 0.351 | `lightning.flashExponent` (products P2) | calibration | through Augustine and Hunga 15 Jan 2022: 2615 flashes a minute at 5e9 kg/s or more, magma and seawater (Van Eaton et al. 2023, read), the ice flashes of its column's water included. Checked: Redoubt's largest explosions (19 km asl) flash 200–900 a minute (Behnke et al. 2012, read: at least twice 100–150). Too flat below Augustine: Redoubt's small explosions made under 10 discharges in 10 min. Under 1 as the data say: large plumes make fewer, larger flashes (Behnke & Bruning 2014, Redoubt, read; Hargie et al. 2019, read). Extrapolated below 1.4e6 kg/s |
| ground strikes 3.3e-3 of the flashes | `lightning.ground` (products P2) | calibration | Kelud 2014: under 2 WWLLN strokes a minute once the rate held at about 1e8 kg/s (Hargie et al. 2019, read; WWLLN sees 10–30 % of weak strokes, two thirds of what it sees are to ground). Checks, not fitted: Augustine 1.2 strikes (BLM saw 1–2), Kelud's whole eruption about 270 against 491 strokes, Calbuco 2015 phase 1 about 64 against 93 (Van Eaton et al. 2016, read), Eyjafjallajökull 2010 against ATDnet's peak of 22 an hour (Woodhouse & Behnke 2014, read; rates from Gudmundsson et al. 2012, read), Redoubt 28 Mar 2009 4–36 strikes in 40 min against BLM's 12 (Behnke et al. 2012, read). Not one number in nature: about a third at Eyjafjallajökull (ATDnet against LMA) |
| rise time 87 s | `lightning.riseTime` (products P2) | estimate | geometric mean of the 25–300 s between onset and near-vent lightning at Augustine (Thomas et al. 2010, read) |
| charge life 228 s | `lightning.chargeLife` (products P2) | estimate | Augustine's plume lightning lasted 11.4 min after the explosion: taken as three e-folding times (Thomas et al. 2010, read). Redoubt's flashes peaked about 5 min after a 3-min explosion (Behnke & Bruning 2014, read) |
| vent discharges 7e-3 per kg of fragments | `lightning.ventSparks` (products P2) | calibration | up to 10⁴ a second at Augustine (Thomas et al. 2010, read), at the Mastin rate above. Smith et al. 2021 (read) tie them to impulsive jets over about 50 m/s; not modelled, so a steady jet sparks too |
| strikes and flashes spread over the plume's radius along the axis, or the umbrella's at and above its base, centred on the axis | `Lightning.fire` (products P2) | closure | the umbrella drifts with the wind and is not followed; 95 % of Kelud's strokes were within 50 km of the vent (Hargie et al. 2019, read) |
| at most 16 effects per kind and tick for the whole world, shared among the firing vents in turn; more are merged | `Lightning.MAX_EVENTS` (products P2) | presentation | events are merged, never dropped; a merged effect stands for its count; bounds the host's bolts per tick |
| a stopped vent is let go once it cannot make a whole event of any kind; what its stores still hold is owed at once and goes, with its fractions, to the world's carry | `Lightning.step` (products P2) | numerical | no cut: bounds the vents kept; nothing owed is dropped, vent discharges included |
| flash rate F = 1e6 kg/s reference | `Lightning.REFERENCE_ASH_KG_PER_S` (products P2) | unit | the rate `lightning.flashes` is given at; not a threshold |
| bomb flight: Eject!'s equations (sphere, quadratic drag, wind, air density by height), no Mach dependence, spin or lift; C_d the mean `clast.drag` (1, a face-on cube at low Mach in Eject!'s fig. 4A) | `Launcher.fly` (products P3) | shortcut | Mastin 2001 (read); Mach and shape tables are the event and display tiers' (P4, P5); Bertin 2017 not read |
| reduced drag C_d (r/r_d)² near the vent; r_d of a jet 5.8 × its diameter, of a burst the hemisphere holding the slug's gas at the air's pressure | `BombField.key` (products P3) | closure, **verify** | the form is Eject!'s eq. 9 (Mastin 2001, read), where r_d is the user's; B = 5.8 of a round jet's centreline decay (Pope 2000, not read) |
| gas-drag launch over the fragmentation depth (at least the vent's width), gas speed and pressure linear with height; drag by the dusty gas, ρ_g / n | `Launcher.gasDragLaunch`, `BombField.key` (products P3) | closure | Wilson 1972; the pseudo-gas of Wilson 1980 and Woods 1995 (not read); the lumped conduit has no profile |
| clasts the gas cannot lift out even at the vent: where magma stands at the opening (`Key.liquid`) they merge with it at once (need 0); else (a column's fall-back over a vent that only blasts or bursts, a steam blast's lithics) they pile hot and loose in the crater | `BombField.work` (products P3, step fall-back) | closure | owner decision 4 of 2026-12-19: Kilauea Iki, Mauna Ulu, Pu'u 'O'o (Marsh et al. 2024, Swanson et al. 1979, read). Flag: what piles in a debris-floored crater is not re-erupted |
| burst clots all leave at the burst speed | `BombField.key` (products P3) | shortcut | `Conduit`'s slug energy split; no size dependence |
| launch cone 30° half-angle, uniform in solid angle | `bombs.spreadAngle` (products P3) | estimate | no measured spread read in full |
| quadrature 6 sizes × 6 angle cells × 8 azimuth cells; cells spread bilinearly between their corners, at most 32 × 32 samples | `BombField` (products P3) | numerical | the plan's about 3000 trajectories was an estimate; 1008 here |
| a pattern is worked out again when a launch input moves by 2 % (log buckets), the air table or the vent changes | `BombField.BUCKET` (products P3) | performance | as the column's 1 % cache; the bucket values are what is flown |
| crust: the depth where the surface-loss solution of the glow (h = `clast.heatTransfer`) has lost 1 − erf(1) of the excess, 2√(κt) in the limit h → ∞; freezing through when it reaches the middle; κ the conduit's `conduit.thermalDiffusivity`; the crust's mean halfway between core and air | `BombField.crustM`, `freezeS` (products P3, P5 review) | closure | Carslaw & Jaeger 1959 §2.7, one model for crust and glow; the edge share erf(1) is the conduction limit's 2√(κt); 30 bisections (numerical); linear mean assumed |
| G∞ 10¹⁰ Pa; ductile below a Deborah number (η/G∞)(v/d) of 10⁻² | `BombField.G_INFINITY`, `DEBORAH` (products P3) | coefficient, **verify** | Dingwell & Webb 1989; Webb & Dingwell 1990 (full texts not reachable) |
| ductile clots coalesce into lava where they pile faster than d / (time left to freeze through); the pile-up rate at a column is that of the molten clots of all the vent's columns landing there | `BombField.Pile` (products P3, P10) | closure | Head & Wilson 1989 accumulation against cooling (not reachable); Wilson, Parfitt & Head 1995 (read) say hot clots landing near the vent coalesce into rootless flows, with no criterion of their own |
| the coalesced share goes to the lava when it is thrown, at the vent's (segments') columns, not at the ring it lands on and not a flight later; each launch piles up alone; threshold rates compared in the 2 % log bins of `BUCKET` | `BombField.step`, `Pile` (products P10) | shortcut, numerical | the near-vent ring is metres to a few hundred metres from the vent, and ramparts channel rootless lava back along the fissure (Wilson, Parfitt & Head 1995, fig. 3c); one LavaField source a column keeps the cost of a pass off the lava |
| the vent's opening is liquid where it throws a fountain, or effuses more than its open surface needs not to crust over (`VentSurface`, A q < ρ Q ΔH); a column is liquid there, or where lava of the vent's field stands molten under its crust | `BombField.keepsOpen`, `Pile.liquid`, `book` (products step fall-back) | closure | owner decision 4 of 2026-12-19. Flags: a Plinian vent with a jet counts as liquid; the pond columns are read when a pass books them, not when the clots land |
| hot molten clots landing in liquid merge with it whatever the pile-up; on the vent's own columns when thrown (threshold bin `Long.MIN_VALUE`), on a pond's when the pass books them, poured at that column | `BombField.Pile.bin`, `merge` (products step fall-back) | closure | owner decision 4: no pile of clots in liquid was ever seen (Kilauea Iki 1959, Mauna Ulu 1969, Pu'u 'O'o) |
| cooled clots in liquid float where the clast is lighter than the melt without its water (`Magma.anhydrousDensity`), else sink and merge after d² / 4κ of the cold clasts' mass-weighted mean size at the column | `BombField.sink`, `reheat` (products step fall-back) | closure | Marsh et al. 2024 (read): 0.4 min for 1 cm, 42 min for 10 cm, 69 h for 1 m at κ 1e-6, which d² / 4κ gives. Flags: floating clots are laid where they fell (no drift on the pond); the melt has no bubbles or crystals in its density; a sunk clot merges as the vent's magma after a reload |
| clots of a launch sinking at a column join the record of those sunk there before them where the two merge within 2 % of the new clots' reheating time, both at the later time, at their mean temperature and silica by mass; the due records merge earliest first while the bombs phase's budget lasts | `BombField.SUNK_JOIN`, `addSunk`, `reheat` (products, fix after step fall-back) | numerical tolerance, performance | bounds a column's sunk records to about 50 per launch over one reheating time; none merges before it is heated through, some up to 2 % of it later. Flag: the joined record merges as the newer clots' magma |
| a fountain's pond drains back once the vent no longer keeps its opening liquid, or was not stepped for two of its steps: each bombs phase all the melt over its columns goes back in; the crust left freezes there | `BombField.drainBack`, `LavaField.drain` (products step fall-back) | closure, numerical (two steps) | owner decision 4; Swanson et al. 1979: pools "drained back as the fountains stopped". Flags: the conduit takes all that reaches its opening (no limit by its own flow); the lava it takes back is not handed to the plumbing's magma, only taken off the field's erupted volume; a pond is not drained while the fountain only wanes |
| molten clots falling back into the liquid opening drain into the column: the share of each launch's molten landings on the vent's own columns, as worked out with the pile-up table; not poured into the field, but handed to the conduit as kg/s per column at the next step (a pipe's vent column, a fissure's slots each their own columns) | `BombField.step`, `Pile.openShare`, `Plumbing.environment` (products step drainback) | closure, flag | owner decision 5 of 2026-12-19; Wilson, Parfitt & Head 1995 count what lands on the hole as drainback (Kilauea 1974, Pu'u 'O'o; read). Flags: the opening is the vent's source columns (a pipe's one column, not its πr²); one step's lag; cooled clots sunk there merge with the pond, not the column; the rate is kept to three significant figures (numerical) |
| the drained lava mixes completely into the top of the column: f = drainback / new magma erupted dilutes the gas the mix holds by 1 + f, so it reaches the fragmentation porosity at a lower pressure; f and the flow are repeated to a fixed point (10⁻³, at most 12 passes) | `Conduit.through`, `Conduit.foam` (products step drainback) | published, flag | Greenland, Okamura & Stokes 1988 eqs. 8–9 (USGS PP 1463 ch. 5, read in full): gas volume V over V + 1 + f. Flags: complete mixing (their own assumption; their unmixed dense layer is not built); the drained lava holds no gas; the friction of the extra flux is left out; a mix that no longer fragments is their plug: no fountain, and the drained lava stays in the conduit |
| the jet of the mix: its gas n / (1 + f) drives it; the drained lava fell in at rest and shares the new magma's momentum, u_exit / (1 + f); all of it is thrown again with the fountain, as clots (none up the column); the pond's entrainment (WPH) then acts on the whole jet | `Conduit.through`, `VentOutput.recycledKgPerS` (products step drainback) | closure | momentum shared as WPH's eq. 7 shares it; the recycled mass is not erupted again in the books (`bombKgPerS` keeps the new magma) |
| red scoria where a deposit lands at 600 °C or more in air | `BombField.OXIDISE_C` (products P3) | estimate | high-temperature oxidation of Fe–Ti oxides; no source read |
| angle of repose 33° | `bombs.reposeAngle` (products P3) | coefficient, **verify** | cinder cones stand at 30–33° (Wood 1980, not read) |
| bomb deposit solid share 0.6 | `bombs.packing` (products P3) | estimate | random loose to close packing of spheres, 0.56–0.64 |
| a loose deposit rolls over at most 32 columns; unknown ground taken at the vent's level | `BombField.MAX_HOPS`, `put` (products P3) | performance, closure | bounds the work of one booking |
| obscuring depth Λ = (5/6) d ρ V / (M τ): F = −ln δ = 10 (a visible share δ of e⁻¹⁰) and G = 2 for a size spread of a factor 10 either way | `FountainShield.DEPTH` (products P10) | coefficient, flag | Wilson & Head 1981 eq. 64 (read); F and G are the authors' order-of-magnitude choices |
| W&H's thick/thin boundary Λ < D/10: not a switch here; the hot core shrinks smoothly with Λ (`coreShare`), and only the tests and checks use D/10 | `FountainShield` (products P10) | flag | Wilson & Head 1981 (read): the factor 10 is the authors' order-of-magnitude choice |
| the cloud: range D = u²/g of the jet's speed, flight τ = (2D/g)^½, volume D³ + (π/2) D² L for an active fissure length L | `FountainShield.obscuringDepthM` (products P10) | closure | W&H eqs. 65–67 for L = 0 and L ≫ D; the sum in between is ours (flag). Eq. 67 as printed has a factor 6.9 on its left; fig. 17b was drawn without it, so it is taken as a misprint |
| hot core: the cloud's envelope (radius D, height D/2) shrunk by Λ, by volume; the cloud uniform | `FountainShield.coreShare`, `Conduit.flow` (products P10) | closure, flag | W&H's own criterion is binary (thick where Λ < D/10); their deposit is thickest near the vent and at the range |
| a clot in the launcher cools for the share of its flight it sees the outside: the mean by time of e^{−F z / Λ} over its path, z its vertical depth under the envelope (F cancels: e^{−G π d² z / S³}); the path a drag-free parabola at its launch speed, flying across a fissure's strike; the share taken as time at the clot's own surface loss, all of it (the gas in the cloud as hot as its clots) | `BombField.work`, `FountainShield.exposedShare` (products P10; graded in step 5g-coalesce, before: no cooling where the least depth was at least Λ, else full) | closure, flag | Wilson & Head 1981 eqs. 59–60 (read): each layer hides the share q of what lies behind it. Drag lowers a real path, so it lies deeper; the vertical depth stands for the shortest way out |
| the launcher's shield is left out (Λ infinite) where even the deepest point, D/2 down, sees e^{−F D/2Λ} within one `bombs` input quantum (2 %) of 1 | `BombField.shieldDepthM` (step 5g-coalesce) | numerical | keeps a thin cloud's pattern from moving with the rate; not physics |
| Pele's hair and tears: the fluid share 1/(1 + b) of the fragments finer than 300 µm (and than the jet's carried size); the fluid fragments about `clast.fluidMedian` with the fragments' σφ | `Conduit.GLASS_MAX_M`, `Conduit.flow` (products P10) | fixed cut, closure | Duffield, Gibson & Heiken 1977 (read): hair 1–300 µm; no mass share in any source read. The fluid and brittle fragments are one log-normal elsewhere; the mixed median gave a solved Plinian 2–3 % glass. None is drawn from the fountain's clots in the air (Duffield: hair forms wherever fluid clots meet strong air currents) (flag) |
| hair where a ligament of the glass freezes before it breaks, tears where it breaks first: t_s < max(t_cap, t_vis), with d0 = σ / (ρa u²), γ = (u/d0) √(ρa/ρ), freezing at ((1 + γ t)³ − 1) / (3 Pe) = ln(θ0/θs) | `Filament.freezeOverBreak`, `Conduit.through` (products P10) | published, flag | Villermaux 2012 eqs. 1–21 (read). Order-one prefactors taken as 1; the paper's clinker case gives 0.32 and 3.3 where it says about 0.4 and 4. Flags: the clots' slip against the air is the whole jet speed (the jet's edge); the air at the vent is the coolant; solid at the glass transition (`Magma.glassTransitionC`). Every basalt makes hair; tears need a few tenths of a Pa s |
| surface tension of every melt 0.16 N/m | `Filament.SURFACE_TENSION_N_PER_M` (products P10) | published, flag | Jones, Reynolds & Boothroyd 2019 Table 1 best estimate for basalt (read; range 0.07–0.25, from hydrous melts). Walker & Mullins 1981 measured 0.35–0.37 N/m dry (not read). One value for every composition |
| magma–water work: magma and water mixed to equilibrium at the confining pressure, then the water expanded isentropically to the air's pressure (under standing water, for the jet's mixed share, to the water's pressure where it mixes: products P15a); the work −Δu of the water, the conversion over the magma's heat C_m (T_m − T_w) | `MagmaWater.mix` (products P14a) | published method, flag; constant pressure: owner: keep, verify (2026-12-17) | Wohletz 2002 (read) gives the method, Wohletz 1986 itself not read (**verify**). The owner keeps the constant-pressure mix; a constant-volume one needs IF97 region 3 or IAPWS-95 and comes later. Wohletz's eq. 6 uses constant-volume heat capacities and his 30 MPa barely changes the result: his mix may be at constant volume, which gives work even at the air's pressure (**verify**). Here the work grows with the confining pressure and is nil at the air's. Pure water peaks at R 0.27–0.43, wet sand near Rs 1–2, as Wohletz & Sheridan 1983 and Wohletz 2002 say. Below about 1 MPa the curve has a lower shoulder before its peak |
| the mix's pressure at most 16.53 MPa (`Iapws97.MAX_PRESSURE_PA`), the start of region 3; steam above 1073.15 K by region 2 extrapolated | `Iapws97`, `MagmaWater` (products P14a) | range limit, flag | regions 3 and 5 of IF97 are not implemented. 16.53 MPa is about 650 m of rock or 1.7 km of water |
| the mix leaves out the magma's own gas and, in the conduit, the wet ground's grains (`MagmaWater` can take them); the water is at the air's temperature over the vent; the magma's heat capacity is `clast.heatCapacity` | `Conduit.waterConditions` (products P14a) | flag | the ground's own temperature is not read here |
| confining pressure: standing water at the hydrostatic pressure over the vent, and the debris over the vent since maar-confinement; groundwater at the magma's own pressure (`ConduitPressure`), at its level what stands in the hole over it (`ConduitPressure.confinementPa`), at the mean depth of its inflow (the middle of the conduit where that is not known); the vent's where there is no profile; with both, the mean by mass | `Conduit.waterConditions`, `Aquifer.inflow` (products P14a; depth since hvorslev-pressure; the magma's pressure since drift-flux, owner decision 2026-12-17) | closure, flag | the depth to the metre (`Plumbing.wettedDepth`, numerical) |
| wet share: below the peak ratio R*, R/R* (the water meets W/R* of the magma at the optimum); past it, η(R)/η(R*); none where η(R*) is 0. Under standing water two such shares, one per expansion (to the air, and to the water where the jet mixes), weighed by the jet's unmixed and mixed shares; the mixed one scaled by its η(R*) over the air's (products P15a) | `Conduit.through` (products P14a) | closure, flag | the wet share is the share the water fragments. The work handed on is the wet magma's η(R*) C_m (T_m − T_w) |
| the water after its expansion goes up the column, its condensed share as liquid, the rest as steam at the expanded temperature; the wet fragments at the equilibrium temperature; one column temperature by heat capacities (clasts `clast.heatCapacity`, gas `Column.C_VAPOUR`) | `Conduit.through`, `VentOutput.columnSteamKgPerS` (products P14a) | closure, flag | the column takes its liquid at the air's temperature and boils it again where the source is hot enough (`Column`) |
| water over a submerged rim: critical flow over a broad-crested weir, Q = ρ (2/3)^{3/2} √g b h^{3/2}, b the rim, h the depth | `Conduit.weirKgPerS` (products P14a) | published law, flag | USBR Water Measurement Manual 2001 eq. 2-38 (read, after Bos 1989); Henderson 1966 **verify**. The theoretical discharge: C_d, C_v, the approach velocity and the rim's shape left out |
| magma–water conditions to the kelvin and 1 % of pressure; peaks cached on them (emptied at 4096); peak found by an 81-point log scan of R from 1e-3 to 100, golden section between its neighbours, and the ratio where the water just boils dry; the peaks of the pressures 3 quanta either side of one asked for are solved ahead on a thread of their own, at most 64 waiting | `MagmaWater.Conditions.quantised`, `MagmaWater.peak`, `MagmaWater.AHEAD` (products P14a, step tick-overruns) | numerical; performance | the quantised conditions are what is solved, so a peak never depends on what was solved before, nor on which thread solved it |
| single-blast scaled crater radius r̄(d̄): r̄max − (r̄max − r̄0)(d̄/d̄opt − 1)² up to d̄opt, then r̄max / √(1 + ((d̄ − d̄opt) r̄max / b)²); d̄opt 3.85e-3, r̄max 7.51e-3, r̄0 2.38e-3 m J^-1/3, b 1.72e-5 m² J^-2/3 | `ExplosionCrater.scaledRadius` (products P14b) | published fit, flag | Sonder et al. 2015's fit as Sonder et al. 2022 print it (eq. 11, read; Sonder 2015 **verify**). The PDF text lost the parabola's sign; put back so that r̄(0) = r̄0. A lab fit (chemical charges in aggregate, metre craters) applied at volcanic scale; its largest crater 0.015 E^(1/3) across agrees with Goto et al. 2001's 0.014 (quoted by Valentine et al. 2017, read) |
| contained past d̄ = 8e-3 m J^-1/3: no crater, no ejecta, breccia from the crater's floor down to the explosion (`Groundwater.breccia`) | `ExplosionCrater.CONTAINED`, `Plumbing.fire` (products P14b) | published limit | Graettinger et al. 2014 (read) |
| a contained explosion's breccia has the conduit's radius, not the crater's | `Plumbing.fire` (products P14b) | flag | as a closing conduit writes its pipe (`Plumbing.breccia`). A diatreme is wider than its feeder; how wide its breccia grows with each blast is in Valentine & White 2012 (**verify**) |
| depth scaled from the crater's floor (the nearest surface); an explosion above the floor is at the floor | `ExplosionCrater.blast` (products P14b) | published | Sonder et al. 2022 (read) |
| the crater a cone: radius r̄(d̄) E^(1/3), depth that of the explosion or R tan 35° (`Groundwater.CRATER_WALL_RAD`), whichever is less, under the original ground | `ExplosionCrater.blast` (products P14b) | closure, flag | the angle of repose of the steam-blast craters (P5) |
| many blasts widen a crater toward r∞ = r1 / (1 − e^(−1/n0)) ≈ 1.49 r1, n0 = 0.9, r1 the blast's single-blast radius at its scaled depth: one blast takes the radius r to r1 + e^(−1/n0) r (one step of eq. 12, so one blast on fresh ground is r1); the room between the cones is dug and thrown | `ExplosionCrater.blast`, `Geothermal.crater` (products P14b; owner decision 2026-12-17) | published fit | Sonder et al. 2022 eqs. 12, 13, 24 and 25 (read); n0 from Sonder et al. 2015 (**verify**). Blasts at one depth under the original ground stop widening once the floor reaches them (d̄ = 0, r∞ = 1.49 r̄0), as Sonder 2022 read Goto et al. 2001 |
| a crater wider than a blast's r∞ is left as it is | `ExplosionCrater.blast` (products P14b) | flag | eq. 12 would shrink it; its r∞ is the balance of ejection against fallback and wall collapse, and infill is not modelled by it |
| a band's explosions in one step: worked one by one until one leaves the crater as it was, at most 34 (`ExplosionCrater.SETTLED`, where e^(−n/n0) < 2^-53); the rest are the same explosion again; what they widened is dug and thrown once; at most 256 (`Plumbing.MAX_EVENTS`) told | `Plumbing.fire` (products P14b) | numerical | past 34 blasts at fixed r∞ the crater moves less than a double holds. Where the floor still deepens with the radius the cut is not exact (flag). The event queue keeps no more of a swarm than 256 |
| one explosion's energy: the work of the magma in one conduit diameter, ρ π r² 2r times the wet magma's work per kg η(R*) C_m (T_m − T_w) | `ExplosionCrater.eventEnergyJ` (products P14b) | closure, flag | the papers read give no size. Checks (`ExplosionCraterTest`): a 1 m conduit gives about 4e9 J, inside 1e9–1e12 J (Valentine et al. 2014, cited by Graettinger & Valentine 2017, read); a 10 m one about 4e12 J, inside Graettinger & Valentine 2017's own ring beds, 5.96e11–3.06e13 J (Table 5; owner decision 2026-12-17) |
| the wet work owed by depth band, one block row each: the standing water's share (by its inflow over the rim against the aquifer's) to the row at the vent, the aquifer's to the rows by each ground sample's part of the inflow at the magma's pressure (`Aquifer.weight`), or to the depth of the inflow where that is not known | `Plumbing.phreatomagmatic`, `Plumbing.groundBands` (products P14b) | closure, flag | a band fires each time it owes one explosion's energy; the band owing most first, ties by `StateHash`. One block row a band is numerical: the rows the crater and breccia are written in. Explosions at any depth where water meets the magma: Valentine et al. 2017 (read); Valentine & White 2012 **verify** |
| groundwater inflow by the aquifer's head against the conduit's: F/L · Σ K (P_w − P_m) dz / g over the samples where P_w > P_m, F = 2πL / asinh(L/2r), L their summed length; none where the magma's pressure is higher, the water pushed out left out | `Aquifer.inflow` (products P14, hvorslev-pressure; owner decision 2026-12-17) | published law, flag | Hvorslev 1951's shape factor with the conduit's head in place of an open hole's. Flags: one cylinder's shape factor over samples that need not be next to each other; outflow left out. Lorenz 2003 (read) and Valentine et al. 2017 (read) for water reaching the magma where it can flow in; Lorenz 1986 **verify** |
| the magma's pressure down the conduit: over the fragmentation level linear from the vent's to the fragmentation pressure (the mixture's weight, (1 − φf) ρ g); under it dP/dz = (1 − α) ρ g + f, α the gas's share by drift flux, at most φf, f the coherent flow's driving pressure over its length; a conduit that does not flow holds a bubble-free static column on its feed | `ConduitPressure` (products P14, hvorslev-pressure; drift flux since drift-flux) | closure, flag | built from `Conduit`'s lumped balance, which weighs the coherent magma with these bubbles since 5g-tail: hung from the vent, the profile reaches the feed's pressure at the base to within the two integrations' steps. The flowing column's pressure over the fragmentation level ignores the gas's acceleration and a choked vent's overpressure |
| the magma's level from the head balance: a flowing conduit's column reaches the vent (the lumped balance); a conduit that does not flow stands (P_feed − P_vent) / ρ g high on its feed. Over the level the conduit is open at the vent's pressure (the gas's): water there flows in as into an open hole and meets the magma at its level, none held on the way; the inflow's depth and the rows its work is owed to follow it | `ConduitPressure.levelM`, `ConduitPressure.meetsAtM`, `Aquifer.inflow`, `Plumbing.groundBands` (products maar-level; owner decision 2026-12-19) | closure, flag | the head balance as Lorenz 2003 and White & Ross 2011 (read) picture the feeder dyke's top meeting groundwater; Lorenz 1986 and Valentine & White 2012 **verify**. Flags: with no table known at the vent (tests that give the inflow alone) the conduit over the level is open at the vent's pressure; a held body (manual hold, `pressure`) keeps its column at the vent. Since maar-confinement the column's top carries what stands in the hole (next row) |
| what stands in the conduit over the magma's level: water from the ground up to the table at the vent, ρw g (z − t); where the vent's explosions dug a crater, debris from the ground at the vent down to the deepest of them, (1 − n) ρs g a metre over the table, (1 − n) ρs g + n ρw g under it. The level is where the feed's head takes that load; water that meets the magma there mixes at the vent's pressure plus all of it; the water in the hole and in the fill's pores is at the table's head, so the ground gives none over the level; standing water over the vent mixes under the debris over the vent too | `ConduitHole`, `ConduitPressure.standing`, `ConduitPressure.confinementPa`, `Conduit.waterConditions`, `Plumbing.hole` (products maar-confinement; owner decision 2026-12-19) | closure, flag | Valentine et al. 2017 (read): the fill is an aquifer kept saturated by the ground around it, and what jets carry falls back into it. Flags: the total weight confines (no strength of the fill, no wall friction, no arching); the debris is taken as `DEBRIS` since maar-fill (`ExplosionCrater.FILL`, `RockTable`: 2000 kg/m³ dry, porosity 0.25, 10^-5 m/s), whatever stands over the crater's floor; its top is the ground at the vent's column, its bottom the crater's depth or the deepest explosion; the hole's water stands at the table and is not drawn down by what the magma takes; a flowing conduit's own balance does not carry the debris over its vent (only the mix does). Valentine & White 2012 and Lorenz 1986 **verify** |
| wet-fill: a conduit whose column stands with its top under the water's top in its hole, while flow runs through the hole (it erupts or is held open), lets through W / R* of magma: W the ground's inflow over the level into the hole drawn to the vent's pressure, R* the peak ratio at the level's confinement; all of it broken up and carried up the column. The hole at rest takes no water and nothing flows | `Conduit.wetFill`, `ConduitPressure.drawn`, `ConduitHole.drawn`, `Plumbing.hole` (products wet-fill; owner decision 2026-12-20) | closure, flag | Valentine et al. 2017 (read): intrusions into the wet fill explode there; a higher flux overwhelms the water. Flags: the flow's own head over the static level left out; the hole drawn for the inflow and full for the confinement (the rising mix is not weighed); the standing water over the vent does not take part; a fissure's slot takes W by its share of the strike; the drain's pressure scale (`drivingPressurePa`) is what the feed lacks to lift the level to the water's top |
| wet-fill, the pressure hold: of the two pressures that carry a flux, the one of the state the conduit is in (since maar-fill): a conduit flowing to the vent keeps flowing there, a column standing or broken up under the water takes the lower; the other only where its own cannot carry the flux. The state is the one the hold's last solve chose; before the first, the conduit's last output's (`VentOutput.wetFill`). Of the wet states, the shallowest level in the wet-fill state whose water carries the flux (a level so shallow that the column flows to the vent is not one), by a scan of 64 levels graded as (k/64)² from the water's top to the base, then 60 bisections | `ManualHold.step`, `ManualHold.reachesVent`, `ManualHold.SCAN_LEVELS` (products wet-fill, maar-fill) | closure, flag | owner decision (5f item 2): the hold keeps the state, not a preference. The scan's grading is numerical |
| maar-fill, the crater's fill: what a blast throws lands as loose `DEBRIS` within the crater's radius, as `TUFF` outside it; the hole's fill is taken as `DEBRIS` | `ExplosionCrater.FILL`, `BombField.Vent.fillRadiusM`, `Plumbing.hole` (products maar-fill; owner decision 5f item 2) | closure, flag | Valentine et al. 2017 (read): the diatreme fill is unconsolidated and an aquifer; White & Ross 2011 (read): mostly cool and unwelded. Flags: lithification after the eruption is not modelled; the ring is still written as `TUFF`; a column is inside by its distance from the vent at the crater's radius at the old ground |
| maar-fill, the floor's sinking: each explosion that is not contained empties its single-blast crater's room (cone of r̄(d̄) E^(1/3), depth d or the walls' repose) from under the top of the fill, d its depth under that top; the floor sinks by that room over a cone of the crater's radius, worked explosion by explosion, at most 34 a band and step, never deeper than the explosion or the walls' repose from the rim; the room is dug and thrown out at the fill's dry bulk density; none while the vent's crater is being dug | `ExplosionCrater.emptiedM3`, `Plumbing.subside`, `CraterListener.subsided`, `WorldRuntime.craterSank` (products maar-fill; owner decision 5f item 2) | closure, flag | White & Ross 2011 (read): excavation at depth undermines what lies higher; the crater deepens or fills by what is ejected for good against what falls back. Sonder et al. 2022 (read): a blast's ejecta come from its crater. Flags: the single-blast crater taken for the room a blast empties under a fill; what the explosions empty while the crater is dug is not kept; the thrown clasts land at the bombs' packing, not at the fill's bulk; the gas drags them over their depth under the floor |
| wet-fill, the ground's samples: one a block row up to 64 rows; past that the k-th of 64 ends at (k/64)² of the rows, at least a row each; each the mean conductivity of its rows, at most 4 read | `Groundwater.conduitAquifer`, `Groundwater.CONDUIT_ROWS_READ` (products wet-fill) | numerical | 64 equal samples of a 5 km conduit read the rock at the middle of the first 78 m and missed a 50 m aquifer |
| the coherent magma's gas share by drift flux, α = jg / (C0 j + V): the gas all the water exsolved at P (the Darcy loss of `Conduit` left out: that gas is the gas moving through the melt); C0 = C∞ − (C∞ − 1) √(ρg/ρ), C∞ 2 (pipe) or 1.5 (slot) laminar, 1.2 or 1.35 turbulent, mixed by the laminar share of the wall friction; slugs V = Fr √(g D Δρ/ρ), Fr = 0.34 / (1 + (31.08/Nf)^1.45)^0.71; bubbles V = (1 − α)² Δρ g d² / 18η; the coalesced share 1 / (1 + η/ηc) | `ConduitPressure.voidFraction`, `Conduit.gas`, `Conduit.slugFroude` (products drift-flux; owner decision 2026-12-17) | published laws, flag | Ishii 1977 eqs. 63, 67, 68, 74, 78, 81 (read, after Zuber & Findlay 1965); Viana et al. 2003's correlation at large Eo as Abubakar & Matar 2021 eq. 3.1 print it (read). Flags: the mixing of the laminar and turbulent C∞; the slug's D a slot's width; Eo taken large (magma's σ under 0.4 N/m, conduits over 0.2 m); bubbles in the Stokes regime of one diameter (`conduit.bubbleDiameter`); the coalesced share is `Conduit`'s slug closure; the melt's viscosity the feed's; one gas share for the whole section (no slug and liquid-slug cells) |
| the coherent part integrated in 64 midpoint steps graded toward the vent, the k-th ending at (k/64)² of its length; the gas share by Newton's steps kept in a bisection's bracket, to 1e-13 of the section, at most 60 (40 bisection steps before 5g-tail); the ground under a conduit in samples of one block row, at most 64 (`Groundwater.CONDUIT_SAMPLES`), graded longer with depth past that (since wet-fill, row "wet-fill, the ground's samples") | `ConduitPressure.STEPS`, `ConduitPressure.VOID_STEPS`, `ConduitPressure.VOID_TOLERANCE`, `Groundwater.conduitAquifer` (products P14, hvorslev-pressure) | numerical | |
| the conduit's balance weighs the coherent magma with its bubbles: the rise speed is the largest root of B + W(u) − F(u) L_c = 0, W(u) = ∫ α ρ g dz of the drift-flux profile hung from the coherent magma's top at that speed; B the drive with the coherent magma bubble-free; F the wall friction. Below the pressure that holds a bubble-free column to the vent (B ≤ 0) the gassy branch flows on to where it ends; past that nothing flows | `Conduit.riseSpeed` (products 5g-tail; owner decision of 5f item 1) | closure, flag | flags: the largest root (a feed that waned to below P₀ keeps the branch it was on; one that rises from rest past the branch's end takes it at once, no hysteresis); R taken concave in u (the secant from above stops where R turns to rise); the drift-flux profile's flags (row "the coherent magma's gas share by drift flux"). Check: the guided Hawaiian of 2 h shows its fountain to the end, 7230 s, and nothing flows after (15.4 h of ooze before); the branch ends 18 kPa under P₀, the column then 0.7 m under the vent |
| the bubbles' weight integrated in pressure, dz = dP / ((1 − α) ρ g + f), 16 midpoint steps even in ln P from the coherent magma's top to the water's saturation pressure (none below), cut at the conduit's base; the rise speed's root to 1e-8 of the speed or of the wall friction, at most 60 profiles | `ConduitPressure.WEIGHT_STEPS`, `ConduitPressure.bubbleWeightPa`, `Conduit.RISE_TOLERANCE`, `Conduit.RISE_PASSES` (products 5g-tail) | numerical | 16 steps against 32 move the guided Hawaiian's branch end by 0.3 % (18.35 to 18.40 kPa under P₀). About 3.5 profiles a root |
| 5g-strombolian, the slugs' share: the coalesced gas outruns the magma as slugs, the share u_s / (u_s + u) of it, u_s the slug's rise speed Fr √(g D) (row "the coherent magma's gas share by drift flux"), u the coherent magma's speed; that share of every parcel's exsolved gas leaves as slugs and bursts at the vent, the magma keeps the rest, which sets its fragmentation and drives its jet; a bursting slug throws `conduit.slugEjectaRatio` kg of magma per kg of its gas, taken from what rises; all that rises erupts | `Conduit.through` (products 5g-strombolian; owner decision 5f item 3) | closure, flag | the slug speed is Viana et al. 2003's (Abubakar & Matar 2021, read); Wilson & Head 1981 (read): steady fountains need rise speeds over about 0.5–1 m/s, Strombolian activity below, by coalescence. Flags: the share at the coherent column's speed (as the Darcy loss), not the jet's; taken from all the gas exsolved on the way up; no sinking back of degassed magma (before this step the separated share of the magma sank back with its gas gone and the rest kept all of its gas) |
| 5g-strombolian, the burst's work: a slug's gas expands isothermally from ambient + ρ g L_slug to the air's pressure and gives the clots and itself ∫(p − p₀) dV = R T [ln(p/p₀) − 1 + p₀/p] a kilogram, shared with the ejecta by mass | `Conduit.burstWork`, `Conduit.through` (products 5g-strombolian) | physics, flag | a closed volume's available work: p₀ ΔV goes into pushing the air aside (before this step the clots got all of R T ln(p/p₀), a flowing gas's work, and left at 136 m/s in the Cerro Negro case). Vergniolle et al. 2004 (read): Strombolian gas velocities under 100 m/s (Chouet et al. 1974, McGetchin et al. 1974, Blackburn et al. 1976), 30–60 m/s at Shishaldin, burst overpressures 0.08–0.15 MPa there and about 0.1 MPa at Stromboli. Flags: isothermal; the slug's pressure the magma's head over its length; the clots leave at the mixture's speed |
| the inflow and its depth handed to the surroundings are those at the conduit's pressure at the start of the step (one drain solve); each conduit solve works out its own; the rows the step's work is owed to use the pressure at the end of the step | `Plumbing.environment`, `Plumbing.groundBands` (products P14, hvorslev-pressure) | flag | the sub-steps of one step each had their own pressure. A sprint's vent has no pressure yet: its surroundings carry the open hole's inflow, and its solves their own |
| a fissure takes its groundwater at its widest slot's pressure profile, for all its slots, into Hvorslev's cylinder of the fissure's equivalent pipe radius; the inflow is then split between the slots by what each erupts | `Conduit.slots` (products P14, hvorslev-pressure) | **chosen**, flag | no slot's own profile or shape factor: Hvorslev 1951's factors are for holes, not slots, and none for a slot was read. Narrow slots have more friction and their own fragmentation depth, so water that would enter or be held out at the ends is decided by the middle slot. Left to the owner |
| the crater's ejecta: driven by the water's equilibrium pressure and temperature with the magma (`MagmaWater`, the conduit's mean), by the shock tube; land as tuff | `BombField.blast`, `WorldRuntime.phreatomagmaticCrater` (products P14b) | flag | the band's own pressure is not used. The steam-blast digger takes ejecta that fell back into the old crater for its floor (flag) |
| the expansion is isentropic (the steam leaves the fragments), not pseudo-isothermal (the steam kept at the fragments' temperature) | `MagmaWater.mix` (products P14a) | **chosen**, flag | Wohletz 2002 (read) names both bounds; the isentropic one gives the lesser work. Which Wohletz 1986 plots stays **verify** |
| the crater's ejecta are `TUFF`, whatever the magma | `WorldRuntime.phreatomagmaticCrater` (products P14b) | **chosen**, flag | the beds of maar rims, tuff rings and tuff cones are tuff and lapilli tuff (Wohletz & Sheridan 1983, read). The country rock in the ejecta is not told apart |
| a crater sits under the vent: the explosion site never moves sideways, the diatreme floor does not subside, aged eruptions make no maar | `ExplosionCrater`, `Plumbing.fire` (products P14b) | flag, not built | lateral shifts and subsidence are in Valentine & White 2012 and Valentine et al. 2017 (read); Valentine & White 2012 **verify**. Valentine et al. 2014 and Sonder et al. 2015 also **verify** |
| under standing water the steam of the magma–water mix expands, where the jet mixes with the water, only to the water's pressure at the mean height of that mixing, min(d, h_m) / 2 over the vent; where it goes up unmixed, to the air at the surface; the two weighed by the jet's mixed share d / h_m | `Conduit.through`, `Conduit.waterConditions` (products P15a) | closure, flag; kept with the constant-pressure mix (owner, 2026-12-17) | Head & Wilson 2003 (read): the mixed jet's steam condenses as it mixes, evenly over h_m. The plan had the vent's own pressure; the standing water mixes at that pressure, so it would do no work at any depth, and a Surtseyan vent would have none (owner decision). Groundwater mixed deeper still works, less with depth. On dry land nothing changes |
| the share the water fragments, where its steam expands short of the air, scaled by its peak work over that of the same water let out at the air | `Conduit.Wet` (products P15a) | closure, flag | replaces `e^(−h/conduit.waterSuppressionDepth)`: the share falls as the work does. Unscaled, any trace of work fragmented as much as the air's (the share is normalised by its own peak) |
| no work from water let out at or above 16.53 MPa (`Iapws97.MAX_PRESSURE_PA`, the start of region 3; about 1.7 km of water); a pressure at that cap stays there when quantised again | `MagmaWater.mix` (products P15a) | range limit, flag | Head & Wilson 2003 section 3 (read): bulk steam explosivity needs a large expansion and is limited to depths well above the critical pressure of seawater, about 3 km. Kokelaar 1986, whom they cite, **verify** |
| the submerged jet mixes with the water over h_m = 6 W, W the vent's width (a pipe's diameter, a slot's width) | `SubmarineJet.MIXING_WIDTHS` (products P15a) | published, flag | Head & Wilson 2003 section 2.5 (read), after Prandtl 1949 (not read): a jet in a fluid of similar density, carried over to volcanic jets |
| the mixed jet is 5/2 W wide; density by their eq. 17, generalised to liquid water already in the jet (mass and volume balance); speed by momentum, u = u_v (0.4 ρ_m / ρ)^(1/2); temperature by enthalpy (eq. 20) with IF97 for the water; rise h_f = u² / 2g | `SubmarineJet.mix` (products P15a) | published, flag | Head & Wilson 2003 (read); their Table 5(a) and 5(b) reproduced within their rounding (`SubmarineJetTest`). Their T_e at 50 m in (a), 5 °C, is not what their eq. 20 gives (about 3 °C). The jet's density at the vent from the conduit's: steam an ideal gas, CO2 riding along without volume (flag) |
| water shallower than h_m: only the share d / h_m of the jet mixes; the rest keeps its gas, heat and speed and goes up | `SubmarineJet.mixedShare` (products P15a) | closure, flag; owner accepted (2026-12-17) | Head & Wilson treat only a fully mixed jet |
| the mixed share's CO2, SO2, H2S, HCl and HF dissolve, its steam condenses: they go into the water, not the air (`VentOutput.dissolvedKgPerS`), each species in the share the column's gas carries | `Conduit.submerge` (products P15a) | flag | Head & Wilson 2003 dissolve the CO2 only; the sulfur gases and halogens are more soluble still. The mixed share that passes the surface keeps nothing of it either |
| what of the mixed jet rises past the water's surface goes on into the air from there at √(u² − 2 g d), as liquid water at the mixed temperature; the column starts at the surface, its speed the passing shares' root mean square by mass, its temperature theirs by heat capacity | `Conduit.submerge`, `Plumbing.air` (products P15a) | closure, flag | the cock's-tail jets (Thorarinsson 1967 and Kokelaar 1983, **verify**) |
| what does not pass is the submarine fountain: it falls back, booked with the density currents (`pdcKgPerS`); their run-out about twice its rise | `Conduit.submerge`, `VentOutput.submarineRunoutM`, `SubmarineJet.RUNOUT_HEIGHTS` (products P15a) | published, flag; owner accepted (2026-12-17) | Head & Wilson 2003: "about twice". P15b lays it on the floor within that run-out instead |
| the submarine fountain's solids are laid on the floor around the vent out to its run-out, thinning linearly to the edge (a cone), through the ledger; not run as density currents | `BombField.SeaPass`, `VentOutput.currentSolidsKgPerS` (products P15b) | flag | Head & Wilson 2003 (read): cones with rims within a few metres of the vent and an apron out to the run-out; no profile given |
| the fountain's bed is hyaloclastite where the water fragmented at least half of it (`LavaRheology.rock`), else scoria; its share is the wet share of what left the vent for the column | `BombField.bookSea` (products P15b) | flag | the 0.5 is `LavaRheology.rock`'s own |
| under standing water the floor's fountain and bursts throw nothing into the air: their clots are laid within the vent's radius, at the magma's temperature, as scoria | `BombField.step` (products P15b) | flag | Head & Wilson 2003: most clasts fall within a few metres of the vent; the clots are not carried through the jet's mixing (P15a mixes the column only) |
| the column's fall-back leaves from the water's surface at the speed it passes it; its clasts crossed the water for (u − u_s)/g times the column's mixed share | `BombField.step`, `Key.soakS` (products P15b) | flag | uniform deceleration by g as in h_f = u²/2g (Head & Wilson 2003); their 2u/g is a whole fountain's passage (3–10 s) |
| a clast that crossed the water has a chilled skin 2√(κ t_w); it adds to the flight's crust as a diffusion length | `BombField.coreShare` (products P15b) | flag | Head & Wilson 2003: skins about 3 mm in 3–10 s; cm clasts lose most heat, metre clasts keep a hot core |
| a submerged vent's fall is wet: never oxidised red; its share of the column's wet magma lands as tuff | `BombField.deposit(Vent, Pass, …)` (products P15b) | flag | as P14 lands steam-blast ejecta; the fall is the column's coarsest, the water's fragments taken as sized as the rest |
| clasts landing in water land under where they fell in | `BombField.landY` (products P15b) | flag | terminal speeds in water 0.1–3 m/s (Head & Wilson 2003), far below the flight's |
| the weir's head is the water's surface over the spill level of the vent's depression (G5); a depression whose spill level stands at or above its water is a closed lake, whose water reaches the vent over its own edge (the depth over it) | `Plumbing.rimHeadM`, `VentEnvironment.weirHeadM` (products P15b) | flag | the confining pressure stays the depth over the vent |
| a closed lake's water is its blocks as the world reads hold them; the water the vent draws is owed against them, a block per block's mass, from the column standing highest (ties by `StateHash`); owed water past what the lake holds is dropped; not saved (under a block) | `Plumbing.takeLake` (products P15b) | flag | no dice |
| water joined to the vent's over more than 4096 columns is the sea, not a lake | `Plumbing.LAKE_COLUMNS` (products P15b) | performance bound, flag | a lake that large is not drawn down within an eruption at these rates |
| a clast in water floats while (1 − φ) ρ_r + φ (1 − ξ) ρ_l < ρ_l (eq. 15); a class that does not at its initial gas saturation ξ_i is left to its source and settles | `Floatation.floats`, `Rafts.offer` (products P15c) | published | Fauria et al. 2017 (read in full) |
| a cold clast keeps gas in 0.665 of its pores, the middle of the 54–79 % measured | `Floatation.COLD_GAS_SATURATION` (products P15c) | measured range, flag; owner accepted (2026-12-17) | Fauria et al. 2017, Table 1 and section 4.2 |
| a hot clast keeps the cold share times T_water / T_clast (kelvin): gas contraction | `Floatation.initialSaturation` (products P15c) | published, flag | Fauria et al. 2017 eq. 13; they measured 0.32 of the cold share at 500 °C where the rule gives 0.37. Tephra lands cold; density currents, bombs and the submarine fountain at their temperatures |
| a clast floats for τ = L² / (D θ²), θ = 1 − ξ_i its water saturation once filled, D = 1.9e-9 m²/s, if it floats at ξ_i at all (eq. 15); a 1 cm clast floats about 1–95 days for θ 80–8 %, 5.4 days cold (θ 0.335) | `Floatation.floatSeconds` (products P15c; eq. 6 since step fauria-float) | published, flag; owner decision (2026-12-17): eq. 6 | Fauria et al. 2017 eq. 6 with no prefactor, as their Fig. 6 draws it (L = V^(1/3)); 8 of the 9 rows of their Table 2 lie in its band for θ 8–80 %, SM_F09 (195.5 days) above it. Their eq. 14 model (ten terms, D_eff = D (1 − ξ_i)²) gave about 1/200 of that and missed Table 2. Eq. 6 has no porosity: a clast that floats at all floats as long as another of its size and ξ_i (their Fig. 7's porosity effect is not kept, flag). Cold pumice of Table 2's porosity floats 5.4 days/cm², inside the measured 2.3–166 but under their median (about 20 days for 1 cm³): Table 1's cold θ (0.21–0.46) is wetter than the θ that Table 2 implies (about 0.06–0.5, median 0.16) |
| a class's sizes spread evenly in φ over its bin: none sinks before half its middle's time, all by twice | `Floatation.sunkShare` (products P15c) | closure, flag | follows from t ∝ L² |
| water's density 1000 kg/m³ for floating; glass of unknown density 2400 kg/m³; the glass of density currents, bombs and the fountain is the dry melt of their silica | `Floatation.WATER_DENSITY`, `.GLASS_DENSITY`, `Pdc.bookCell`, `BombField.raft` (products P15c) | flag | sea water is about 1025. Fauria et al. use 1.0 and 2.4 g/cm³. Bombs, currents and the fountain take `clast.density` (1500 by default): they never float at the defaults |
| a raft drifts with 0.02 of the wind 10 m over the water; the world's water does not flow (vanilla seas and rivers are source blocks) | `Rafts.WIND_SHARE` (products P15c) | estimate, **verify**; owner accepted (2026-12-17) | Bryan et al. 2004 (not read; REQUESTS.md). Checks: wind and waves added about 0.12 m/s to the current under trade winds (Bryan et al. 2012, read): 0.02 of 6 m/s; rafts drift 0.02–0.28 m/s (Jutzeler et al. 2014, read). Typhon's own wind profile is nearly calm 10 m over the datum (G9) |
| water for a raft: the world reads where they hold the column, else the surface model's observation, else the terrain's height below sea level; a parcel drifting onto a column with no water strands there as dry `PUMICE` | `Rafts.World.water` (products P15c) | closure | no loaded chunk needed; the terrain interpolates heights between its cells' centres, so the shore lies within a cell of the generator's |
| sunk and stranded raft clasts book as `PUMICE` at the tephra's packing 0.6, under the parcel or on the shore; water temperature the air's, 0–100 °C | `Rafts.book` (products P15c) | flag | as `AshDeposits.PACKING`; the water's temperature as the density currents take it |
| parcels whose squares touch or overlap merge by mass, of any vent or volcano, never of two scales; the merged parcel has one age, one last step time and one clast (mass-weighted) and the heavier one's vent name. Past 16 384 parcels in a world a new one that touches none merges into the nearest of its scale and a warning is logged | `Rafts.touching`, `Rafts.MAX_PARCELS` (products step rafts; replaces the cell rule and the 256 and 1024 bounds of P15c and step fauria-float) | physical rule; the count bound is a memory bound, flag | rafts coalesce where they touch; the wind spreads them only by its changes over distance (no eddies). The bound is a last resort: about a kilobyte a parcel in memory |
| the raft display works within a budget: half of it for the parcels within 128 blocks of a player, nearest cells first, the rest for a round over every parcel; at least 1/32 of the tick's slice | `RaftDisplay.NEAR_SHARE`, `NEAR_BLOCKS`, `WorldRuntime.RAFT_DISPLAY_FLOOR` (products step rafts) | performance, presentation | before, the display walked every parcel each tick |
| the rafts take a fifth of what the fall and the air leave of the tephra phase | `ProductsEngine.RAFTS_SHARE` (products P15c) | performance | estimate to tune against the tick guard |
| a raft is 0.5 m thick: its square's area is the bulk volume afloat (packing 0.6) over it; its top at the water's surface. Parcels whose squares touch merge | `Rafts.THICKNESS_M` (products P15d; in `Rafts` since step rafts) | published, flag | Jutzeler et al. 2014 (Methods, read): the thick part of the Havre raft averaged 50 cm three weeks on, its edge 10–20 cm, at least 50–70 cm a day after. One thickness for every raft: no spreading is simulated |
| standable tops: the 3 × 3 blocks around a player's feet whose middle a raft covers, while the feet are at its top or up to 8 blocks over it; an invisible shulker with no AI in each, the block just under the water's top | `RaftDisplay.TOP_REACH_BLOCKS`, `RaftDisplay.tops` (products P15d) | presentation; owner confirmed (2026-12-17): Fabric saves the shulkers on an autosave and discards them on load, which is fine | a falling player covers at most about 4 blocks a tick, and a top stands a tick after the report. A raft under a block across holds no top |
| discoloured water over a vent whose submarine fountain falls back: particles every 5 ticks, out to the fountain's run-out, only within a player's view | `DiscolouredWater` (products P15d) | presentation | Jutzeler et al. 2014: discoloured water (ash) beside the Havre raft for about three weeks. Display only; the colour is a choice |
| a Surtseyan eruption is named where the wet magma the jet carries through standing water into the air is at least half the erupted mass | `EruptionClassifier.style` (products P15a) | naming; owner accepted (2026-12-17) | as the cause is named phreatomagmatic at half the mass |
| the submerged jet's mixed temperature: where even the boiling point at the water's pressure leaves heat over, the mix stays there and not all its steam condenses; steam past 16.53 MPa is taken at that pressure | `SubmarineJet.temperature` (products P15a) | flag | Head & Wilson 2003 (read) never find the first case. Region 3 is not built; steam's enthalpy at magmatic temperature changes little with pressure |
| the size a source hands its floating clasts to the rafts at: tephra by its φ classes; a density current's lapilli at their class's median, else 2 mm; a bomb pass's at its pattern's median; the submarine fountain's at the vent's grain median by mass | `Pdc.lapilliM`, `BombField.raft` (products P15c) | flag | the sizes the sources already carry; time afloat goes as L² |
| not built in P15: Havre-style rafts from deep vents (hot pumice sinks by gas contraction alone), raft spreading by eddies, ash from raft abrasion, drift on flowing water (the hosts report none), tsunamis | `Rafts`, `Floatation` (products P15) | flag, not built | Havre 2012 rafted from about 900 m (Jutzeler et al. 2014, read); Whitham & Sparks 1986 **verify**. Tsunamis are D28 |
| a fountain's jet goes through the lava standing over its vent: it takes pond lava in at its edge and shares its momentum with it (eqs. 2–9, wall friction left out, fragmentation below the pond) | `FountainPond.speedMPerS`, `Conduit.through` (products P10) | published | Wilson, Parfitt & Head 1995 (read in full). Their iteration's fixed point solved as a quadratic; Tables 2 and 3 within about 1 %. Their worked case's middle step (73.6 m/s) does not follow their eq. 5 (56.6 m/s) |
| the mix rises from the fragmentation level to the vent by Wilson & Head's energy equation with wall friction, f = A/Re + K, K 0.01 (A 64 pipe, 24 fissure; Re on the gas's viscosity); the flow's width is the one its mass flux needs at each level; the pressure over it lithostatic, as in their main-phase solutions; all the gas exsolved at the vent counts from the fragmentation level | `FragmentedRise.ventSpeedMPerS`, `Conduit.through` (products step jet-speed) | published, flag | Wilson & Head 1981 eqs. 1, 3, 4, 6, 8 (read in full). Flags: the walls are the jet's own, whatever they are made of (the lumped conduit has no profile); the conduit's fragmentation depth (under the foam's weight) is not the one this rise uses; their gas exsolves on the way up, ours is all out at once: with their lithostatic pressure the fountain is within about a quarter of WPH Table 3 at 100 kg s⁻¹ m⁻¹ (112 m against 130 at 0.3 wt%), 23 % higher at 10³ (270 against 220) and 29 % higher at 10⁴ (469 against 364) |
| the jet's rise integrated in 64 steps even in ln P (`STEPS`), each step's wall friction taken at its end by Newton's method: at most 30 iterations (`NEWTON_STEPS`), done at a relative change of 1e-10 (`NEWTON_TOLERANCE`), the derivative by a relative step of 1e-6 (`DERIVATIVE_STEP`), no iteration below half the energy before it (`NEWTON_FLOOR`) | `FragmentedRise.ventSpeedMPerS` (products step jet-speed, review-fixes) | numerical | chosen; `FragmentedRiseTest` checks the fountains against WPH Table 3 at these settings |
| entrainment constant α 0.08 | `FountainPond.ENTRAINMENT` (products P10) | published, flag | WPH's "conservative" choice, "somewhat less than 0.1" (Morton, Taylor & Turner 1956 as cited) |
| pond lava 1000 kg/m³ in WPH's tables only; a conduit's pond is the lava field's own density (next rows) | `FountainPond.POND_DENSITY_KG_PER_M3` (products P10, P16d) | published, flag | WPH, after Heslop et al. 1989 (Kīlauea 1974 rootless flow; not read). `FountainPondTest` checks their Tables 2 and 3 with it |
| lava standing h deep over a vent loads its exit: the conduit flows against ambient + ρ g h, so its driving pressure falls by ρ g h (a fragmented jet's by more: its fragmentation level stands nearer the vent); the chamber does not feel it; one load for both the conduit and the jet through the pond (the jet's no-pond speed from its speed at the pond's base by WPH eq. 5) | `Conduit.through`, `VentEnvironment.pondLoadPa`, `FountainPond.surfaceSpeedMPerS` (products P16d) | published, flag | Huppert et al. 1982 sec. 5d (read in full): Q = K (h_f − h), growth stopped at hydrostatic balance, h_f 130 m at 2500 kg/m³ (`PlumbingDomeLoadTest`). Flags: the pile stands on the vent, not on the crust over the chamber; only the molten lava over the vent counts (frozen dome rock is ground) |
| the standing lava's density: the field's 2600 kg/m³ less its vesicles; a fissure's the mean over its slots' columns by depth, one for all its slots; to 10 kg/m³; where unknown (no lava field) the magma's own, as Huppert et al. eq. 5.7 | `LavaField.standingDensityKgPerM3`, `Plumbing.pondDensity` (products P16d) | flag | vesicles are carried only (P16b): they change the column's weight but not the field's flow. The 10 kg/m³ keeps a slowly changing pond from making new surroundings every step |
| the pond lava the jet takes in is not moved: it falls back on the pond it came from | `Conduit.through`, `VentOutput.pondKgPerS` (products P10) | flag | WPH treat it only through momentum; their slower fountain lands nearer the vent |
| the pond a vent meets: the lava over a pipe's vent column; for a fissure each slot the mean over its own columns as `ConduitState.sources` samples them; to the centimetre | `Plumbing.environment`, `Plumbing.pond`, `ConduitState.perSegment` (products P10) | numerical, flag | the centimetre keeps a slowly changing pond from making new surroundings every step (the styles are checked again on new surroundings). `StyleSolver.Holds.covers` does not compare the pond. The coarse sprint has no lava field: no pond |
| the glass goes up in the column's buoyant share, the fall-back takes none, at most the ash's solids | `Conduit.column` (products P10) | closure | the fall-back is the coarsest of the column |
| in a tephra sum the glass lies evenly by mass in the bins whose centre is finer than 300 µm (all bins where those hold less), goes into the aggregates with the share of each bin they took, and settles as the ash grain of its bin | `Tephra.glassPerKg` (products P10) | closure, flag | filament drag not modelled; the bin at 250 µm spans 177–354 µm |
| glass that lands on a roof is booked on the floor under it at once; a collapsing roof's load brings none down again | `AshDeposits.roof` (products P10) | flag | the ledger keeps no roof glass apart |
| the cloud's clot size: in the launcher the mass median of the sizes the fountain throws, in the conduit's estimate the larger of the median and the carried size; its rate: the jet's fall-back alone (the fines it carries go up the column) | `BombField.shieldDepthM`, `Conduit.flow` (products P10) | closure | W&H's mean size d; their size spread is in G. A pattern is worked again when Λ moves by 2 %; Λ ≥ D/2 hides no path and is keyed as none |
| a fissure's fountain: each segment's curtain (radiant and vanilla displays) rises to its own slot's fountain, u²/2g; the launcher throws one pattern at the slots' mixed jet speed, laid at each segment's columns by its own slot's share of what is thrown (one share a segment for the jet, the fall-back and the bursts); the mod's particles rise to the mixed height | `WorldRuntime.RadiantWorld.curtains`, `FountainDisplay` (products P10), `BombField.step`, `VisualFeed.curtain` | closure, flag | a pattern a segment would multiply the bombs budget by the number of segments (up to about 50); in the observed cases the slots of an elliptical opening differ by about a tenth in jet speed (`FissureSlotTest`). The wire's curtain segment has no height of its own |
| a curtain radiates as an opaque thin box per segment: as thick as its slot, its inner ends closed by the next segment; stacked pieces about as tall as the segment is long (at least a block), one shielding ray each | `RadianceSources` (products P10d) | closure, numerical | as the pipe's cylinder of the conduit's radius: the spread of the clots around the slot is not modelled. Far off, the mean around it is a cylinder's of the same area (test, 3 %) |
| a curtain's faces: the exact polygon view factor within 3 sides of a piece, the far form beyond | `RadiantField.Tracer.curtain`, `Radiance.polygon` (products P10d) | numerical | the far form is about 3.5 % high at the seam for a square piece (test) |
| a fountain drawn for players without the mod: at least 1 block thick; at most `display.fountainPieces` (16) displays, neighbouring segments merged | `FountainDisplay` (products P10d) | presentation | a 1 m slot at 5 m a block would be a fifth of a block |
| naming estimate: a clot of the shell lands hot where it has not frozen through, d > 4√(κ t), every clot flying t = 2u/g | `Conduit.flow` (products P10) | shortcut, flag | the conduction limit of the launcher's crust; its surface loss h left out. Names and forecasts only: the launcher lands each clot |
| a fissure's trajectories all start from the top of the conduit's vent and land on the ground measured from there, for every segment | `BombField.key`, `groundOf` (products P3, still in P10) | shortcut, flag | segments on a slope launch from other heights; not followed |
| display time: a display tick stands for min(`scale.time`, 0.05 s / 0.1) of flight; flights of 5–30 s show in 0.5–3 s | `display.bombTimeScale`, `BombFlight.secondsPerTick` (products P4) | presentation | decision D4 (about 1–3 s); the physics stays on the world clock |
| at most 3 drawn bombs per vent and tick; past it every launch and size is thinned alike, so the drawn ones are a fair sample by number | `display.bombsPerTick`, `BombField.show` (products P4) | presentation | the plan's "a few"; nothing physical |
| drawn bombs take their angle, azimuth and fissure column from the R3 low-discrepancy sequence; the size class from what each owes | `BombField.draw` (products P4) | numerical | Roberts 2018 (the R_d sequence); deterministic and even, no dice |
| glow while the surface is over the Draper point, 525 °C; surface of a semi-infinite solid with surface loss h = `clast.heatTransfer` | `BombFlight.coolingSeconds`, `DRAPER_C` (products P4) | coefficient, closure | Draper 1847; Carslaw & Jaeger 1959 §2.7; the clast's curvature is left out (valid while √(κt) ≪ d) |
| a drawn bomb is sent no farther than its size spans one pixel of a 1080-line screen at 70° vertical view | `BombDisplay.PIXEL_RAD` (products P4) | presentation | the common screen and vanilla's default field of view |
| drawn one block per metre of clast (players' scale); a toggle draws world scale | `display.bombTrueSize` (products P4) | presentation | community-frameworks owner decision of 2026-12-11 |
| the deposit block where a drawn bomb lands waits until it is seen landing; the booking does not | `display.bombLandingWait`, `DepositLedger.hold` (products P4) | presentation | D4: the landing block written when the displayed bomb lands |
| the mod flies a launch over flat ground at the landing height, through an air table at 250 m levels up past the apex | `BombsState.Launch.ground`, `BombDisplay.levels` (products P4) | shortcut | the server's terrain is not sent; the path is the same until it comes down |
| hit areas: a player's block 1 m², a player at real body size; off, both at the world's scale | `bombs.apparentHitArea`, `BombImpact.roofAreaM2`, `playerAreaM2` (products P5) | presentation | decision D6 |
| a standing adult: shoulders 0.45 m, chest 0.25 m, stature 1.75 m; hits n (A_top + A_side tan θ) for n clasts per m² of ground (the flux through the side is n tan θ) | `BombImpact.BODY_TOP_M2`, `BODY_SIDE_M2` (products P5) | estimate | typical anthropometry, no source read |
| roof fragility lognormal in impact energy; a band taken as ±1σ, a single value with the sheet band's spread ln(2.5)/2 | `BombImpact.Cladding`, `breakShare` (products P5) | closure | the curve form of Williams et al. 2019 (read); spread of single values an estimate |
| glass 8–20 J | `Cladding.GLASS` (products P5) | coefficient, **verify** | research note (Spence 2007); no full text read |
| clay tile 73 J (penetration usually exceeded above it) | `Cladding.TILE` (products P5) | coefficient | Williams et al. 2019 (read) |
| metal sheet 400–1000 J | `Cladding.SHEET` (products P5) | coefficient | Blong 1981, Pomonis et al. 1999, Jenkins et al. 2014, as cited in Fitzgerald et al. 2018 (read); primaries not read |
| timber boards 1.2 kJ | `Cladding.TIMBER` (products P5) | coefficient | Yamada et al. 2018, as cited in Williams et al. 2019 (read); primary not read |
| other cladding (masonry) 2 kJ | `Cladding.MASONRY` (products P5) | coefficient | "most cladding fails above 2 kJ" (Blong 1981 and others, as cited in Williams et al. 2019, read) |
| reinforced concrete 4–12 kJ | `Cladding.CONCRETE` (products P5) | coefficient | Jenkins & Spence 2009, Jenkins et al. 2014, as cited in Williams et al. 2019 (read) |
| block id to cladding by name (glass, terracotta and tiles, metals, wood and cloth, concrete, the rest masonry) | `BombImpact.cladding` (products P5) | shortcut | a block stands for a roof clad with its material |
| deposit on a roof raises the break energy 3× at 5 cm, linearly | `BombImpact.cushion` (products P5) | calibration | 3× at 5 cm (NHRP report 4629, read); at 10 cm tiles and slabs held 5.8× and 4.4× (Williams et al. 2019, read); linear form assumed |
| flaming ignition at 1200 °C for 2.4 mm, 650 °C from 19.1 mm, log-linear between; none below 2.4 mm | `BombImpact.ignitionC` (products P5) | coefficient, extrapolated | Hadden et al. 2011 (read): steel spheres on cellulose powder; bombs larger than any tested |
| one heart (2 health points) per 20 J of impact energy | `BombImpact.HEART_J` (products P5) | calibration | 20 J penetrates soft tissue, 156 J surely breaks a large bone (Sperazza 1976, as cited in Pudlak et al. 2018, read); game health has no physical scale |
| a player hit by a clast hot enough to light cellulose burns as long as vanilla fire sets, 8 s | `TyphonBombHits`, `FabricBombHits` (products P5) | presentation | vanilla's own fire time |
| sheltered: a solid block over the head; creative players and spectators are not aimed at; roofs under natural cover are hit only while they are the column's highest solid block | `BombTargets`, hosts (products P5) | closure | the roof over a player takes the hits; penetration into the room is not modelled |
| the event tier may take a quarter of the bombs phase first; at least one target a step | `BombField.HIT_SHARE` (products P5) | performance | like the phase shares of D11 |
| a launch's plan, pile-up table and passes share what is left of the bombs phase, an equal part to each that has work; the passes go first and the plan last | `BombField.planAndBook` (products P10, tickguard-fissure, fissure-booking) | performance | before, the plan took all while a fissure's inputs moved, and its tables and passes never ran; the plan's least piece is a whole flight (about 0.3 ms on a fissure), more than its part, so going first it took the others' parts |
| a pass books each target column once: the pattern summed over the vent's sources by column, with the mass-weighted mean temperature of the cold clasts and of the welded clots landing there | `BombField.Pile`, `book` (products P10, fissure-booking) | closure | the clasts of one pass land on the column together; laid at each of a fissure's 61 columns in turn, a pass booked 61 overlapping entries a column and never finished |
| a pass is booked by the newest pattern that has its pile-up table, which can be a few quanta (`BUCKET`) older than the newest pattern | `BombField.book` (products P10, tickguard-fissure) | closure | a fissure's table (61 columns) takes longer to work out than its inputs take to move a quantum |
| steam blast: the cone π R² d / 3 of rock at the lithic density leaves with all its mass and lands at a bomb deposit's bulk density (it bulks up by 1 / packing) | `BombField.blast` (products P5) | closure | mass conserved; the cap's rock taken as solid as its clasts |
| lithic clast density 2500 kg/m³ | `BombField.LITHIC_DENSITY` (products P5) | estimate | altered lava and breccia; no source read |
| steam ideal and dry, γ 1.33; saturated at the focus pressure; the water over the focus stands to the ground | `BombField.STEAM_GAMMA`, `WorldRuntime.hydrothermalExplosion` (products P5) | closure | a flashing two-phase mixture expands less hard; a deeper water table lowers the hydrostatic part |
| blast launch: the ideal shock tube's gas speed, uniform over the crater's depth; clasts dragged up from rest | `Launcher.shockTubeSpeed`, `BombField.blast` (products P5) | closure | the shock-tube equation (Anderson, textbook); Woods 1995 and Alatorre-Ibargüengoitia et al. 2011 use the same frame (not read) |
| blast sizes: the clast settings' log-normal about `clast.bombSize`; reduced drag within the crater radius | `BombField.blast` (products P5) | estimate | no measured size distribution of hydrothermal ejecta read |
| tephra released evenly by height from the umbrella's base to the column's top, centred where the bent plume reaches H_b, as wide as the umbrella (a disc of radius R: variance R²/4 per axis), R no more than the upwind reach | `Tephra.step` (products P6) | closure | the column carries all its ash to H_b (clasts it cannot carry fall back, P1); Tephra2's beta profile and fitted diffusion times stand in for what is solved here. The plume's own sedimentation below H_b is not followed |
| spreading σ² = σ₀² + (4/5) C t^{5/2} per axis, C 0.04, for every class; no linear-diffusion law, no fall-time threshold | `TephraFall.spreading` (products P6) | coefficient, **verify** (C) | Bonadonna et al. 2005 (read) eq. 8 writes 1.6 C t^{5/2} into exp(−r²/2σ²); Tephra2's code (read) puts it into exp(−r²/S), so (4/5) C per axis, Fick-consistent (2Kt for the linear law); the code's convention is the one the fits used. C 0.04 is Suzuki 1983's (not read). The fitted K of 1–10 m²/s (Kaharoa, Ruapehu, Table 1) means short falls spread little beyond the source, so the linear law and its threshold ("not well defined based on theory") are not needed; the source width is the umbrella's, not Tephra2's t₀ |
| settling: the slowest of Stokes, Kunii–Levenspiel intermediate and Newton (C_d 3.1/…); they meet at Re 5.76 (Stokes) and 541, no threshold set | `TephraFall.settlingMPerS` (products P6) | closure | Bonadonna et al. 1998 eqs. 1–3 (read). Their regime bounds Re 0.4 and 500 would make the velocity jump 2.4-fold at 0.4; Tephra2's code (read) switches at 6 and 500. Newton from about 1 mm at sea level, 3–10 mm at 40 km, as their Fig. 2 (test). Spheres, no shape factor (Ganser 1993, Bagheri & Bonadonna 2016 not read) |
| clast density: pumice (1 − porosity) ρ_melt at φ ≤ −1, ρ_melt at φ ≥ 7, linear in φ between | `TephraFall.densities` (products P6) | closure, **verify** | Bonadonna et al. 2005 (read, Table 1 note): between centimetric pumice and lithics after Bonadonna & Phillips 2003 (not read); the φ thresholds are Tephra2's code's; porosity is the conduit's fragmentation porosity |
| 15 one-φ bins −6 to +8, one aggregate class; sizes outside go into the end bins | `TephraFall` (products P6) | numerical | the research's 15 bins; mass kept |
| sizes: the conduit's single log-normal, cut at the jet's sieve, its finest share the column lifts; σφ 2 | `TephraFall.sizes` (products P6) | shortcut | checked against Costa, Pioli & Bonadonna 2016 (accepted manuscript read; tables missing): σφ 2 sits in their coarse sorting σ₁ 1.4–4.4 φ and is their eq. 8 at H 19 km; Bonadonna et al. 2005 used σφ 2.5 and Mdφ −0.8 to 4 (brittle ash here: 0.5 mm / (1 + 20 n), φ 1 to 2). Their second (fine) population is not built: their eqs. 8–12 take the column height, an outcome of the same release, the sign of b_p in eq. 12 is ambiguous in that copy (**verify**), and they tie the fine population to separate processes (co-PDC elutriation, comminution, water, lithics), which are to emerge, not be preset |
| aggregation: each bin takes the share min(1, C_f) of its mass, C_f the aggregation coefficient by size and the aggregates' liquid water (Appendix G, averaged over the bin in φ, linear between its columns); a release's water wets a share F of its ash to the critical liquid, or, with more, all of it, the aggregates holding it all up to the slurry limit | `TephraFall.aggregate`, `aggregatedShare` (products P6) | closure | Van Eaton et al. 2015 eq. 1 (read) with Van Eaton et al. 2012's coefficients (thesis ch. 4 and Appendix G, read; the journal copy is closed). F is the mass balance of the water, not a fit. Redoubt 2009 (Suppl. Table 3): at 17.5 wt% the < 250 µm ash is 93 % taken (theirs 92.5 % with their 4.14 % read as of the total mass; "> 95 %" in the text), the whole release 61 % (theirs 56 %); the 0.25–0.5 mm row 44 % against 20 % (test). Wet only, as Costa et al. 2010 (read): no dry electrostatic clusters, no ice-only growth (a monolayer, Van Eaton et al. 2012). Complete within the release (Costa's 12–20 s at 0.1 kg/m³; no liquid-window crossing time) |
| critical liquid 15 wt% of the wet aggregate; slurry limit 25 wt% | `TephraFall.CRITICAL_LIQUID`, `SLURRY_LIQUID` (products P6) | **chosen** in a sourced band | Van Eaton et al. 2012 (read): most ash converts above 10–15 wt% (the top taken), slurry above 20–25 wt% (the coefficients end there); Schumacher & Schmincke 1995 (as cited) 14–15 wt%; Redoubt's aggregates 17–29 wt% (Van Eaton et al. 2015). wt% is water over the wet mass: the thesis's "average wt.% water in the system" (Fig. 4.10), and Van Eaton et al. 2015 Suppl. Table 4 (read) counts its 16.5 + 3 wt% of water as a share of the whole erupted mix; per dry ash 15 wt% is 0.176 kg/kg |
| aggregates 0.5 mm; dry density 0.83 + 0.02 x g/cm³ (x in wt%), wet ρ_dry / (1 − x) in the air; clast volume per kg of ash from the dry one | `TephraFall.AGGREGATE_DIAMETER_M`, `aggregateDryDensity`, `aggregateDensity` (products P6) | fit, closure | diameter: Redoubt's mass median of whole aggregates, 0.52 mm (Van Eaton et al. 2015 Suppl. Tables 2–3, read); one class as in Costa et al. 2010's simplified model. Density: Van Eaton et al. 2012 Fig. 4.14 linear fit (r² 0.39) with the pores' water (Costa et al. 2010 eq. 29): 1330 kg/m³ at 15 wt%, 1770 at 25 wt%; Redoubt's frozen aggregates 1600 (Suppl. Table 4). The aggregate's size does not grow with water (lab sizes are mm–cm, Fig. 4.10, no coefficients given) |
| the plume's liquid spare water: magmatic water and external water of the buoyant column plus the entrained air's vapour at the vent's humidity, less saturation over liquid water (Bolton 1980), at H_b or, where H_b is colder, at the air's −20 °C isotherm; the plume's mass there at the air's density, its temperature the air's | `Tephra.condensateKgPerS`, `wetLevelM`, `WET_GROWTH_K` (products P6) | closure; **chosen** (a step at −20 °C) | water condensing colder than −20 °C is ice and is not counted: liquid is sparse there and growth dry (Van Eaton et al. 2015, Discussion, read); ice alone holds a monolayer, and water sprayed at −20 °C made flaky aggregates with no size selection (Van Eaton et al. 2012, Hail-1, Mix-1, read). Redoubt's grew wet in the warm updraft, then froze (Van Eaton et al. 2015). The plume below H_b is lighter and warmer than the air: an upper bound. No ramp through the mixed phase is sourced |
| soluble fluoride on ash up to 1e-5 kg per m² of geometric surface, from the plume's HF, shared by surface area | `Tephra.FLUORIDE_KG_PER_M2` (products P6) | estimate | Hekla-type leachates of 1000–2000 mg/kg on about 1 m²/g (Óskarsson 1980, not read); plume residence not used (D29 lists it). Taken per step from that step's ash; the adsorbed F leaves the plume's HF, so the lofted HF is less by it |
| the column's gas is water only; the vent's other species go up the buoyant column in the water's share | `VentOutput.buoyantGasShare` (products P6) | closure | the conduit solves only water (`Conduit`); CO2, sulfur and halogens ride along |
| tephra is the ash's solids: ash less the gas the column carried up with it, which leaves as gas | `VentOutput.ashSolidsKgPerS` (products P6) | conservation | the conduit's rates are magma with its free gas |
| a phase closes at a 10 % change of the column's top, a new air table, or 600 s | `Tephra.HEIGHT_CHANGE`, `PHASE_S` (products P6) | numerical | the plan's flagged choice |
| domain ±50 km around the vent; what falls outside is booked as lofted | `Tephra.DOMAIN_M` (products P6) | performance / memory | the plan's estimate. A Plinian run in 20 m/s wind loses about half its mass past it (fine ash) |
| the domain reaches at most 80 tiles (5120 blocks) each way: 50 km at 10 m a block, less at finer scales | `Tephra.MAX_REACH_TILES` (products P6) | storage bound | tiles are fixed in blocks; without it a raster's tiles grow as 1/scale². At 1 m a block the domain is about 5 km and the rest is lofted |
| a tile or cell that would get less than 1e-9 of a puff's mass gets none (booked as lofted) | `Tephra.MIN_UNIT_SHARE` (products P6) | storage bound | no tile is made for a far tail; a puff loses a few parts in a million at most |
| tails past 6σ fold into the last tile or cell | `AshRaster.REACH_SIGMAS` (products P6) | numerical | 1e-9 of the mass; nothing leaves the raster |
| a Gaussian as wide as a 64-block tile or wider is integrated per tile, a narrower one per 16-block cell | `AshRaster.gaussian` (products P6) | numerical | the plan's adaptive 160/640 m raster; a Gaussian's gradient goes as 1/σ |
| a class lands at once, at the middle of its window (the phase shifted by its mass-weighted fall time); landed in order of landing time, held back while an open or unsummed phase could land earlier | `Tephra` (products P6) | shortcut / determinism | the airborne concentration uses the whole window: a landed layer stays readable in the air until its window ends |
| at most 2 closed phases wait per vent and 4 airborne layers per vent and class, due ones included; more merge (mass-weighted) | `Tephra.MAX_WAITING`, `MAX_PENDING` (products P6) | storage bound | merging under a backlog depends on the workers' speed and on landing (the disk, the budget); a run that keeps up merges only as the phases close |
| deposit on land against standing water by the surface model's last observation of the cell's centre | `Tephra.land` (products P6) | closure | the raster keeps both; P7 settles what fell in water |
| `ash.ground` stored in 2048-block regions (32 × 32 tiles), only used channels written | `AshGround.SHIFT` (products P6) | storage | chosen so a Plinian run saves tens of regions, not hundreds; not tuned |
| fallen tephra packed at 0.6 of its clasts' volume, so a deposit is (clast volume) / 0.6 thick | `AshDeposits.PACKING` (products P7) | estimate | random close packing of rough grains; with 2400 kg/m³ ash it gives about 1440 kg/m³, Osman et al. 2023 Table 1 measured 1443 for dry ash (read) |
| lapilli lighter than water are pumice blocks, heavier ones scoria; the φ −1 bin is half lapilli | `AshDeposits.put`, `Tephra.lapilliShare` (products P7) | classification | 2 mm splits ash from lapilli; a bin that straddles it is shared evenly. No lithic gravel: the size model has no lithic share |
| loose tephra stands at its angle of repose over each of the eight neighbours, 35° dry; the rest moves down the steepest descent, at most 32 hops | `AshDeposits.loose`, `REPOSE_*`, `MAX_HOPS` (products P7) | physical criterion, numerical cap | Osman et al. 2023 (read): about 35° dry; 42/43/48° wet ash/scoria/pumice are kept for roofs. What is left after 32 hops stays where it is |
| a column is booked once the deposit regions within 73 columns (its hops, the shed reach and their hops) at its floor and 73 blocks below are in memory; a neighbour whose region is not is unknown ground | `AshDeposits.REACH`, `near`, `heightM`; `BombField.heightM` (products P7) | performance (never block the server) | the regions are read off the world's thread; only a hop down a cliff of more than one region height meets one not asked for |
| a roof keeps the share of Osman et al. 2023 Table 4 for its pitch (coarse, ash, thin wet ash under 0.2 m), blended by the deposit's wet share; stairs are 45°, other blocks flat | `AshDeposits.staysOnRoof`, `THIN_WET_ASH_M` (products P7) | published coefficients; pitch a closure | Table 4 read. A block roof has no measured pitch: stairs stand for a pitched roof |
| what a roof sheds lands on the nearest column without a roof within 8 blocks; with none it stays on the roof | `AshDeposits.SHED_REACH` (products P7) | geometric closure | the eaves are not modelled |
| a roof collapses when its load reaches its class mean: glass and masonry 2 kPa, tile, sheet and timber 3 kPa, concrete 4.5 kPa | `AshDeposits.collapsePa` (products P7) | published means, mapping chosen | Spence et al. 2005 Table 5 (read). The lognormal spread (CoV 20 %) is not drawn: no dice; every roof of a class fails at the same load |
| rain fills the pores of tephra on a roof up to saturation and never drains | `AshDeposits.rain` (products P7) | upper bound | Macedonio & Costa 2012 (read): saturation is the upper limit; drainage and evaporation are not modelled |
| crops are lost where the deposit passes 0.1 m | `AshDeposits.CROP_LOSS_M` (products P7) | estimate | read from the fragility figures of Craig et al. 2021 (Volcanica); the paper gives curves, not one value |
| `scale.ashDisplayThickness` 0.1 m shown as the first block of a column | `DepositLedger.book` (products P7, D5) | presentation, setting | a few centimetres of ash are visible in the world; the true thickness is kept in the ledger |
| the tephra phase gives half its budget to the fall and half to the booking into chunks | `ProductsEngine.TEPHRA_FALL_SHARE` (products P7) | performance | estimate to tune against the tick guard |
| a chunk that closes while it is booked keeps its job until it opens; at world close the rest goes back to the raster spread over the chunk | `AshDeposits.close` (products P7) | storage | where in the chunk is lost, the mass is not |
| a coarse eruption's product split is the mean of 4 outputs at the midpoints of its decline; duration from the harmonic mean rate | `CoarseSprint.SPLIT_SAMPLES` (products P8) | numerical | estimate; more samples cost sprint time |
| a conduit solve counted as 40 work units where a sprint bisects an eruption's end pressure over its steps | `CoarseSprint.CONDUIT_SOLVE_UNITS` (products P15 fix round) | performance | estimate; a wet solve took 20-40 µs |
| one air (wind, temperature) for a whole coarse sprint, taken at its first eruption | `CoarseSprint.ventAir` (products P8) | closure | no wind climatology |
| an aged eruption's launch sizes come from its opening output; its umbrella radius at half its duration | `AgedProducts.of` (products P8) | closure | estimate |
| lava shield radius: the largest of the cooling-limited length, 0.715 (g Q³/3ν)^(1/8) t^(1/2) and half a block; profile the constant-flux similarity shape ψ(r/R) | `Edifice.HUPPERT_FLUX`, `Edifice.profile`, `Edifice.FluxShape` (products P8) | published | Huppert 1982 J. Fluid Mech. 121 (read): eq. 3.6 for the front (silicone oil gave 0.69), eq. 2.25 with α = 1 for the shape, solved by RK4 from the front's first term (eq. 2.27). The shape's volume gives 0.7150 back. Fed at the vent, it thickens there as (−ln z)^(1/4) |
| one shield per volcano at a time: clots that coalesce join its queued shield, or wait for it; the next aged eruption waits for it too | `Edifice.ready`, `Edifice.step` (products P8) | storage bound | a shield keeps no per-chunk array: its shares are worked out again when the mass is laid |
| a shield is summed at 4 × 4 points per cell and is uniform over a chunk when booked | `Edifice.SUB` (products P8) | numerical | the raster's finest cell is a chunk |
| aged lava is booked as dense rock (no vesicles) at air temperature, as are aged bombs and ash | `AshDeposits.lava`, `BombField.aged` (products P8) | closure | old deposits are cold; vesicularity not modelled |
| aged bombs roll at most 1024 hops; aged welded spatter is laid loose and slumps | `BombField.AGED_MAX_HOPS` (products P8) | numerical cap, closure | a hot pile has had time to slump; 32 hops left pillars at the vent. A hop is charged one budget unit (flag: the tick guard measured about 6 µs a hop with its booking; a time budget reads the clock itself); an aged roll that runs out of budget goes on next step, and every deposit waits for its region to be read |
| aged clots that coalesce join the eruption's lava shield | `BombField.takeCoalesced`, `Edifice` (products P8) | closure | estimate |
| a bomb launch with no pattern key flies with the heaviest launch that has one; none, the clasts lie at the vent | `BombField.aged` (products P8) | closure | estimate |
| a bomb pass rest under 1e-9 of its mass is booked as deposited | `BombField.ROUNDING` (products P8) | numerical | ends endless passes on rounding rests |
| the edifice gets a quarter of the apply phase | `ProductsEngine.EDIFICE_SHARE` (products P8) | performance | estimate to tune against the tick guard |
| what the products phases leave of the engine's slice goes back to the column, bombs and tephra phases in turn | `ProductsEngine.step`, `Phase.more` | performance | the shares stay as D11 set them; only unused time moves |
| a bomb plan reads a column's ground once and keeps it while it is worked | `BombField.Plan.ground` | closure | a plan is worked over many ticks; its flights see one ground |
| a pattern's arrays grow in pages of 4096 entries; its entry index is 64 hash maps | `BombField.PAGE_SHIFT`, `BombField.Index.SHARDS` | performance | no copy of the whole when a pattern grows |
| a bomb pass cut by a save gives its unbooked rest back to its launch's waiting mass; after the reopen it lands by the whole pattern again | `BombField.toJson` (products, step bugs) | flag | the mass is kept; only where the rest of one pass lands moves. Saving every pass's columns would write patterns of thousands of entries into world.json |
| a deposit region's snapshot for a save is taken a column at a time, one budget unit a column | `DepositGround.snapshotInPieces` | performance | the engines do not step during a save |
| a withdrawal where no groundwater patch is claimed waits for the step to claim it | `Groundwater.withdrawKg`, `takeOwed` | performance | the water is taken a few ticks later; lost if the world closes first (flag) |
| extinction efficiency of ash grains 2 (the column's Q_ext), σ = 3 Q C / (2 ρ d) per class | `AshAir.Q_EXT`, `AshAir.extinctionPerM` (products P9) | published | Lock 1995 (read) for Q; σ is Gasteiger et al. 2011 eq. 11 for spheres (read). Their Munich ash (r_eff 1.19 µm, 2600 kg/m³) gives η = M/σ = 2.06 g/m² here, inside their 0.87–2.32 (median 1.45, with their q_ext 2.48 and ξ³ 0.87). Grains are spheres; non-spherical ash would hide somewhat more per kg |
| visibility: the 5 % optical range, ln 20 / σ | `AshAir.MOR_LN` (products P9) | published | WMO-No. 8 (2018) vol. I eq. 9.6 (read) |
| PM10: the part of a one-φ class finer than 10 µm aerodynamic, d_ae = d √(ρ/1000) (Stokes drag, spheres), the class spread evenly in φ; aggregates none | `AshAir.pm10Share` (products P9) | definition, closure | aerodynamic diameter as Vincent 2006 J. Environ. Monit. 8 defines it (read); about φ 7.3 for 2500 kg/m³ glass. A sharp cut: no sampler curve |
| inhalable share 0.5 (1 + e^(−0.06 d_ae)), d_ae in µm, up to 100 µm, none beyond; averaged over a class at 16 points in φ | `AshAir.inhalableShare`, `INHALABLE_*` (products P9) | published, **verify** | EN 481 / ISO 7708 convention (standards not read; `REQUESTS.md`); the 100 µm bound read in HSE MDHS 14/4 and Bartley 1998. Only the inhalable ash loads a dust mask |
| ash-fog levels end the fog at 128, 48, 16 and 6 blocks; a chunk takes the shortest end no shorter than its visibility | `AshAir.FOG_END_BLOCKS` (products P9) | presentation | four biomes per biome (D5 asks 3–4); the fog never hides more than the ash |
| ash-fog biome colours: fog #8c8a85; ash grey blended into grass and foliage 0.25/0.45/0.65/0.8, into the sky 0.35/0.6/0.8/0.95; falling-ash particle chance 0.01/0.03/0.08/0.2 | `AshFogData` (products P9, Fabric datagen) | presentation | estimates of what reads well |
| ash in the air is sampled at a chunk's centre; cells below the chunk's lowest surface keep their biome | `AshAir.sample`, `FabricAshFog.painted`, `AshFogBiomes.painted` (products P9) | presentation | aloft concentration not built (P6) |
| the lowest surface of a chunk is sampled every 5 blocks (16 columns); biome cells wholly more than 4 blocks below it keep their biome | `FabricAshFog.painted`, `AshFogBiomes.painted` (products P9) | presentation | a biome cell is 4 blocks; the band keeps the fog at the surface where the ground dips between samples |
| the air is watched up to 32 chunks around each player; a round's chunks are found as the round goes, each look charged | `AshAir.MAX_RADIUS_CHUNKS` (products P9) | performance | vanilla's largest view distance |
| a player's painter looks at most 256 chunks a tick, in sweeps that start again only when the player moves chunk or the published ash changed; what left the view is forgotten every 20 ticks | `BiomePaint.LOOKS_PER_TICK`, `FORGET_TICKS` (products P9) | performance | a 32-chunk view is swept in 17 ticks; a chunk vanilla sends again is forgotten at once (both hosts) |
| sampling the air takes a fifth of what the fall leaves of the tephra phase | `ProductsEngine.AIR_SHARE` (products P9) | performance | estimate to tune against the tick guard |
| gas concentrations are published again only when they move by 2 % or 0.1 ppm | `GasField.PPM_STEP`, `PPM_FLOOR` (products P9) | performance | below what filter wear and hazard levels tell apart |
| irritation: running mean of inhaled PM10 over a day above 45 µg/m³ | `Breathing.WHO_PM10_24H`, `AVERAGING_S` (products P9, D30) | published (value), closure (shape) | WHO 2021 AQG 3.3.2 (read; set on mortality, used as the owner chose); an exponential mean stands for the 24-hour mean |
| irritation also when the running mean of inhaled PM10 over an hour is above 100 µg/m³ | `Breathing.MASKS_PM10_1H`, `HOUR_S` (products P9, D30) | published (value), chosen (use) | Horwell & Baxter 2006 Bull. Volcanol. 69 Table 5 (read): Montserrat's 1-hour PM10 alert levels after Searl et al. 2002, under 50 low, 51–100 raised, 101–300 very high ("masks should be worn"), over 300 alert. Taking "very high" as the onset of irritation is our choice; the levels rest on the UK 24-hour standard and a silica limit, and the authors say no ash-specific limits can be set yet. Measured: Mt Spurr 1992, Anchorage, hourly peak 3000 µg/m³, 24-hour mean 565 |
| respirator protection factors: dust mask 10 (particles), gas mask 50 (particles and filtered gas); CO2 not filtered | `Breathing.Respirator` (products P9) | published | 29 CFR 1910.134 Table 1 (read) |
| a dust mask is used up after holding 200 mg at 95 % | `Breathing.DUST_MASK_CAPACITY_KG`, `DUST_MASK_EFFICIENCY` (products P9) | published, closure | 42 CFR 84.174 loading test and N95 class (read); the test load stands for a mask's life |
| gas cartridge life: EN 14387 class 1 at 1000 ppm, SO2 20 min (type E), H2S 40 min (type B); HCl and HF as SO2; worn at 30 L/min | `Breathing.FILTER_TEST_PPM`, `SO2_BREAKTHROUGH_S`, `H2S_BREAKTHROUGH_S`, `ACID_BREAKTHROUGH_S`, `BREATHING_M3_PER_S` (products P9) | published, **verify** (HCl, HF flagged) | read from manufacturer guides (CleanAIR NA-075, Avon); EN 14387 itself not read (`REQUESTS.md`) |
| durability shown: 200 points for a dust mask, 1000 for a gas mask | `Breathing.DUST_MASK_DAMAGE`, `GAS_MASK_DAMAGE` (products P9) | presentation | display resolution of the wear kept in the item's data |
| emissivity 0.95 for lava crust and melt alike | `LavaConfig.emissivity`, `Radiance` (products P29) | published (crust), closure (melt) | Keszthelyi 1994, Harris & Rowland 2001 (read). Flynn 1992 uses 0.995 (near-IR reflectance of cooled glass, read): about 5 % more flux. The 0.6–0.75 molten values are 7.5–12 µm band values only; no broadband melt value found |
| a patch is near within 3 patch sides of the receiver; beyond it the far form A cos θ_s cos θ_r / (π d²) | `Radiance.NEAR_SIDES`, `farField` (products P29) | estimate | our algebra from Howell B-12: at 2.5 sides the far form is 5.1 % above B-12 for one patch, at 3 sides 3.5 % |
| Wayne τ: 1 under 10 m, the 1 km value beyond 1 km; S_mm from the Magnus formula 6.112 exp(17.62 t / (243.12 + t)) hPa × 0.750062 | `Radiance.transmissivity`, `saturationVapourMmHg` (products P29) | published (τ), **verify** (Magnus) | HSE RR1196 eqs. 104–106 and Johnson 1992 (read); Magnus is not in our sources (WMO-No. 8 has an open copy to cite) |
| air temperature clamped to 253–313 K for τ | `Radiance.transmissivity` (products P29) | chosen | Wayne's fit range (Johnson 1992; HSE gives 253–303 K for eq. 106) |
| Wayne τ used for sources under about 1200 K | `Radiance.transmissivity` (products P29) | upper bound, **verify** | Wayne assumes a source near 1500 K and says τ changes little within a few hundred K of it (HSE RR1196 p. 54). Crusts of 500–850 K emit mostly at 3–8 µm, in the H2O and CO2 bands |
| a hot deposit's surface: the half-space radiating boundary k (T₀ − T_s) / √(π κ t) while √(π κ t) < slabM; after that the lower of it and the ledger's slab temperature | `Radiance.depositSurfaceK` (products P29) | chosen | Turcotte & Schubert 2002 half-space. Both are upper bounds of the surface; the ledger's value alone would make it jump up by about 400 K at the switch |
| k = κ ρc, with κ the ledger's one ground diffusivity and ρc the deposit kind's | `Radiance.depositSurfaceK`, `DepositLedger.volumetricHeat` (products P29) | flag | the ledger keeps a single diffusivity; the two parts come from different materials |
| a still pond's crust runs hotter than Flynn's lake at 20 min: 7.1 kW/m² (330 °C) against 3.0–6.3 kW/m² (220–275 °C) | `LavaField` crust, read by `Radiance.lavaSurfaceK` (products P29) | known gap | Flynn 1992 (read). Within the range at 30 min (5.4 kW/m²). Not tuned |
| q_floor 0.16 kW/m² net exitance: a surface under it is left out of the source set, a hot deposit column leaves the ledger's hot list, and the reach stops when the power left could give no more | `Radiance.Q_FLOOR`, `RadianceSources`, `DepositLedger` hot columns, `RadiantField` reach (products P29) | chosen | a tenth of the no-harm level 1.6 kW/m² (LaChance et al. 2009, p. 7, read); a planar receiver gets at most the largest exitance it sees, so what is left out costs at most this |
| the hot list's expiries in buckets of 1 s of the clock; the bombs' booking reads a column's height once per booking call, in tiles of 16 × 16, at most 4096 tiles kept | `DepositLedger.HOT_BUCKET_S`, `BombField.height`, `HEIGHT_TILES` (products P10, step booking) | performance | not physics: every expiry is kept exact and checked against the clock, and a column's height is read again after the field books on it. The bucket span only sets how many entries a prune looks at; a region read in during a call is seen from the next call on |
| only the tops of lava columns radiate; the side of a flow front is no source | `RadianceSources` (products P29) | flag | low beside a standing front |
| lava cells radiate as crust only (no hot-crack fraction) | `RadianceSources` (products P29) | flag | `LavaField` holds no crack fraction; the hot part is under 12 % of the power on lakes and lobes (Flynn 1992, read) |
| a sleeping lava cell is read as of its last turn, never cooled by the read | `LavaField.readMolten` (products P29) | flag | its crust is then at most 10 % thinner than now (`REST_SHARE`): the surface reads a little hot. Cooling it would change the simulation |
| a lava top lies at the top face of the cell's highest shown block | `LavaField.readMolten`, `RadianceSources` (products P29) | flag | the geometry is the blocks'; lava drawn thicker than it is radiates from its drawn top |
| a pipe's fountain (a fissure's is curtains since P10d, rows above) is an upright opaque cylinder of the conduit's radius, cut into segments one block high by the vent's scale (the last one partial), each in the far form with projected area 2 r Δh sin θ; the top segment's open end a disc of radius r, seen from above as a square of the same area; inside the radius and the segment's height, every face gets E | `RadianceSources`, `RadiantField.Tracer.segment` (products P29) | chosen / **verify** (radius, opacity) | a clot column is wider than its conduit; its optical thickness is not in our sources. An estimate with no known sign of its error; near it (d < 2 r) B-32 would be exact |
| a hot column's ρc is that of the kind booked last on it | `DepositLedger` hot columns (products P29) | flag | the warm top may hold more than one kind; only the surface solve uses it |
| positions in blocks become metres by the source's scale; a ray across two scale domains uses the source's | `RadiantField.Tracer` (products P29) | chosen | the receiver has no scale of its own |
| reach distances: horizontal, to the box of a node's elements, times the least metres per block of any source | `RadianceSources.boxDistance`, `RadiantField.Tracer` (products P29) | closure | never longer than the real distance, so the far-field bound P_rest / (π r²) with cos = 1 and τ = 1 holds |
| shielding: one ray per top within 3 patch sides, one per patch beyond (from its power-weighted centre, raised to its highest top), one per fountain segment; all or nothing | `RadiantField.Tracer` (products P29) | chosen | a partly hidden patch is either all seen or all hidden |
| opaque: every kind but AIR in a copied section, VEGETATION included | `RadiantField.Tracer.opaque` (products P29) | chosen | both hosts put planks, logs, wool and doors into VEGETATION, so it must shield; leaves and grass then shield fully, where a canopy would in part |
| where no section copy is held, the terrain snapshot's height; where that does not hold the column, open | `RadiantField.Tracer.opaque` (products P29) | upper bound, flag | `WorldReads` may only be read on the world's thread; the terrain takes its heights from the cached floors |
| a ray starts 0.001 block above the top it leaves | `RadiantField.RAY_LIFT` (products P29) | numerical | out of the lava block itself |
| skin flux = the larger of the length of Σ q ŝ and the hottest of six axis faces, never more than the largest E in view; Σ q ŝ as the differences of opposite faces | `RadiantField.Tracer` (products P29) | chosen | a receiver model for an entity; exact for each source in the far form |
| sections wanted around a receiver: its chunk ± 1, its section ± 1 | `RadiantField.SECTION_REACH` (products P29) | chosen | the copied volume does not grow with the source power |
| at most 4096 section copies (16 MB), least recently wanted evicted; new ones asked for only while held and asked stay under it | `RadiantSections.CAP` (products P29) | chosen / performance | bounds the memory whatever the number of receivers |
| the core's own block writes do not drop a section copy | `RadiantSections` (products P29) | flag | only changes by others reach `blockChanged`; a copy near new lava shows the blocks as they were read |
| a receiver batch runs in worker tasks of at most 2^17 ray steps | `RadiantField.TASK_RAY_STEPS` (products P29) | performance | the shared pool has one thread on a 4-core host; other snapshot jobs interleave |
| a source pass at most once per 20 ticks | `RadiantField.PASS_TICKS` (products P29) | performance | one real second, the hosts' look interval |
| thermal dose V = Σ q_skin^(4/3) Δt (TDU), counted only while q_skin > 1.6 kW/m² | `RadiantHarm.expose`, `NO_HARM_KW` (products P29) | published | LaChance et al. 2009 eq. 5.1 and p. 7 (read) |
| the exposure ends at the first look at or under 1.6 kW/m²: the dose goes back to 0, the harm done stays | `RadiantHarm.expose` (products P29) | chosen | no skin-cooling model; skin keeps burning above 44 °C after the heat stops (HSE offshore report, not modelled) |
| one flux sample stands for the whole step between two looks | `RadiantHarm.expose` (products P29) | flag | the hosts look once a real second, 72 s of clock at the default `scale.time` |
| the dose step is capped at the clock of 20 ticks; a new dose's first look adds nothing | `RadiantHarm.LOOK_TICKS` (products P29) | chosen | an entity back after an absence gets no dose for the time it was away |
| clothing: q_skin = q Σ share / AF, AF = 1.82 + 0.875 t (t in mm) | `RadiantHarm.attenuation`, `transmitted` (products P29) | published | Raj 2007 eq. 2, civilian clothes 0.29–1.35 mm (read) |
| each worn piece (any item in the slot) counts as clothing 1.35 mm thick (AF 3.0) over 0.1 head, 0.4 chest, 0.35 legs, 0.15 feet | `RadiantHarm.ARMOUR_MM`, `HEAD_SHARE` … `FEET_SHARE` (products P29) | chosen | no source maps Minecraft armour; 1.35 mm is the thickest clothing Raj tested |
| Fire Resistance, fire-immune mobs, creative and spectating players take no radiant harm; vanilla Fire Protection still cuts the damage | hosts, damage type `typhon:radiant_heat` tagged `is_fire` and `bypasses_armor` (products P29) | chosen, flag | vanilla's meaning of fire |
| mobs take the human values | `RadiantHarm` (products P29) | chosen | no animal data (Cardoso 2025: "a paucity of data") |
| burn stages at 105 / 290 / 1000 TDU: first degree a cue only, second weakness, third weakness and slowness, while exposed | `RadiantHarm.FIRST_DEGREE` … `THIRD_DEGREE`, hosts (products P29) | published (doses), chosen (mapping) | LaChance 2009 Table 5-3, infrared means from HSE CRR 129/1997 (read) |
| damage: maxHealth · Δh, h = min(1, P / 0.5), P = Φ(−14.9 + 2.56 ln V − 5): full health is gone at 2380 TDU, half at about 1830 | `RadiantHarm.harm`, `FULL_HARM_P` (products P29) | published (probit), chosen (mapping) | Eisenberg et al. 1975 eq. 6-12 (read in the original); chosen over Tsao & Perry 1979 (50 % at 1050 TDU) because HSE's values lie between the two, closer to Eisenberg (LaChance 2009) |
| the cue (a hiss) at q_skin ≥ 2.5 kW/m², in the look that first sees it, before that look's dose | `RadiantHarm.CUE_KW` (products P29) | published (level), presentation | NFPA 502 tenability via NAP 14562 ch. 3 (pages read) |
| at the default time scale the cue does not lead the harm: any counted flux reaches first degree within one look of 72 s | `RadiantHarm` (products P29) | flag | 1.6^(4/3) × 72 s = 135 TDU > 105; the cue comes one real second before the first dose, not earlier in clock time |
| NFPA 502's time to burn t = 4 q^(−1.36) min read as first degree; the dose model must not be slower over 2.5–100 kW/m² | `RadiantHarmTest` only (products P29) | chosen (reading), test check | NAP 14562 ch. 3 (±25 %); against second degree the dose model is slower (46 s against 36.5 s at 4 kW/m²) |
| a look with no answer from the field yet adds no step; on Folia looks of different regions can fall into different answer batches | hosts, `RadiantField.flux` (products P29) | flag | a skipped look only lowers the dose |
| wood ignites by radiation with a flame present from 13.4 kW/m², without one from 25.4 kW/m² | `RadiantIgnition.WOOD_PILOTED_KW`, `WOOD_SPONTANEOUS_KW` (products P29) | published | Eisenberg et al. 1975 eqs. D-21, D-22, the averages of Lawson & Simms 1952 (read in the original, PDF p. 250) |
| wood: every burnable block that is not a fine fuel; wool, hay and carpets have no data and count as wood | `RadiantIgnition`, hosts (products P29) | chosen | no critical flux for wool, cloth or paper at ordinary fluxes in our sources |
| piloted time t = 130 ρ^0.73 / (q − 11.0)^1.82 s | `RadiantIgnition.ignitionS` (products P29) | published | Babrauskas 2001 (read), Cone Calorimeter fit over 2.5–4200 s, RMS error 64 %; too short below about 15 kW/m². 41 min at 13.4, 222 s at 20 |
| ρ = 500 kg/m³ for every wood | `RadiantIgnition.WOOD_DENSITY` (products P29) | chosen | the fit covers 170–850 kg/m³ |
| spontaneous time = piloted time × (2.86 − 0.0172 q) | `RadiantIgnition.spontaneousFactor` (products P29) | published | Babrauskas 2001 (read), Shields' data up to 70 kW/m²; 134 s at 30 kW/m² |
| the spontaneous factor is held at its 70 kW/m² value (1.656) above 70 | `RadiantIgnition.spontaneousFactor` (products P29) | chosen | Babrauskas: "should not be extrapolated to greatly higher fluxes" |
| Eisenberg's own time laws (D-24, D-25) are not used | `RadiantIgnition` (products P29) | **verify** | exponents unreadable in the OCR and an order of magnitude off Babrauskas; check against the PDF, page 250 |
| fine fuels (leaves, grass, needles, flowers; `#typhon:fine_fuel`) never ignite by radiation alone | `RadiantIgnition.lights` (products P29) | published | Finney et al. 2015 (read): fine particles do not ignite from radiation alone up to about 80 kW/m² |
| fine fuel with a flame present from 20 kW/m² | `RadiantIgnition.FINE_PILOTED_KW` (products P29) | **verify** | the lowest flux McAllister et al. 2012 tested (read); no lower limit is given |
| fine fuel time: 1/t = a (q − q0), t(50 kW/m²) = 0.3199 MC + 10.81 s | `RadiantIgnition.ignitionS` (products P29) | published | McAllister et al. 2012 (read), Fig. 9b (lodgepole pine) and Fig. 4a (1/t linear in q over 20–50 kW/m²) |
| q0 = 0 for fine fuel | `RadiantIgnition.FINE_Q0_KW` (products P29) | chosen, **verify** | the intercept is only in Fig. 4a, not in the text; with 0 the times are too short at low flux (107 s at 20 kW/m²) |
| moisture of live fine fuel 100 % | `RadiantIgnition.FINE_MOISTURE_PCT` (products P29) | chosen | McAllister's live needles lie under 140 % (Fig. 9); live fuels can pass 250 % (their text) |
| progress Σ Δt / t_ig(q) while q is at or over the critical flux, back to 0 under it; at 1 posted and started again | `RadiantIgnition.advance`, `Book.pass` (products P29) | chosen | no source for a varying flux |
| one flux sample stands for the clock between two ignition passes; the first pass and the one after a pass with nothing that could light step nothing | `RadiantIgnition.Book` (products P29) | flag | a pass every real second at the most, 72 s of clock at the default `scale.time` |
| ignition progress kept in memory only | `RadiantIgnition.Book` (products P29) | flag | a restart loses minutes of heating |
| the event queue holds 256; a block that does not fit stays at progress 1 and is posted next pass | `RadiantIgnition.QUEUE_CAP` (products P29) | chosen | the host drains it under `world.blockWrites` a tick |
| a flame (fire, soul fire, lit campfire) counts as present within one block of the air at the burning face | `RadiantIgnition.lights`, hosts (products P29) | chosen | Lawson & Simms' pilot was half an inch from the surface (Eisenberg 1975, p. 248); held lava is not a flame |
| candidate boxes: each patch whose largest E is at least 13.4 kW/m², grown by √(P / (π 13.4 kW/m²)) of that patch alone | `RadiantField.candidateBoxes` (products P29) | flag | a point outside every patch's own reach can still get 13.4 kW/m² from several patches together; such blocks are missed |
| the air for an ignition pass is sampled once per candidate box, at its middle | `RadiantField` (products P29) | chosen | only τ uses it, and the paths are a few blocks |
| a block face is a receiver at the face's centre, 0.001 block out in front of it; a block takes the flux of its hottest open face | `RadiantField.Tracer.face`, `Compute` (products P29) | chosen | one progress per mode per block, as designed |
| blocks of kind BUILT and OTHER that do not burn are posted too and turned down by the host | `RadiantField` (products P29) | flag | core does not know which blocks burn; bounded by the queue and the drain cap |
| fire spread on: Paper `fire_spread_radius_around_player` ≠ 0 (the radius around players is not checked); Fabric `ServerLevel.canSpreadFireAround` | hosts (products P29) | flag | 26.x has no boolean fire-tick rule |
| sections the radiant store asks for are served to every engine's `sectionObserved` | `RadiantSections`, `WorldService` (products P29) | flag | in `RadiantToggleTest` (bare rock, a fed flow) the lava, ledger and blocks stay identical with the switches on; not shown in general |
| candidate sections: each box's in rings of sections around its middle, inside the world's height, boxes in patch order; at most `RadiantSections.CAP` wanted for candidates, the rest not scanned that pass | `RadiantField.Scan` (products P29, R5) | chosen / performance, flag | bounds the scan's setup and the store's wanted set; the far part of a very large box (a Plinian jet's) is missed |
| a vent whose column is not open (lava stands on it) has its floor at the vent's own Y; a vent added on such a column gets the asked Y | `WorldVolcano.ventFloor`, so every reader of it (radiant fountain, visual feed, conduit open and style plans, Fabric quake and teleport); `vent add` in `TyphonCommands` (products P29, R5) | flag | the column has no cached floor; the vent's foot may lie a little under the lava top |
| every vent with `fountainHeightM` > 0 is a fountain, a Plinian jet included (v²/2g of the jet) | `WorldRuntime.RadiantWorld.vents`, `RadianceSources` (products P29, R5) | flag, upper bound | a gas-thrust region is no opaque clot curtain at the exit temperature |
| a batch's world-thread part runs as a world job: 1 work unit a receiver out of reach, 4 one in reach | `RadiantField.Prepare` (products P29, R5) | performance | done at once it took 3.7 ms of one tick with 961 receivers |
| source copy at full resolution, far cells not coarsened to the patch level | `RadiantField` source copy (products P29, R5) | measured | `TickGuardTest` "lava with radiant heat": 0.34 µs an element on average, a pass within 25 ticks; the design coarsens only past a few seconds a pass |
| a worker task is capped by ray steps only | `RadiantField.TASK_RAY_STEPS` (products P29, R5) | flag | beside a large flow the reach and near view factors make a task up to 32 ms (measured), more than its rays |
| dense layer on cells of 4 × 4 blocks (40 m at 10 m a block) | `DenseLayer.BLOCKS_PER_CELL` (products P11a) | numerical | the plan's grid; Capra et al. 2011 (via Ogburn & Calder 2017, read) find 30 m or finer DEMs enough, 10 m preferred |
| Courant number 0.25 on \|u\| + √(g h cos α); a step no longer than 0.25 √(Δx / g) | `DenseLayer.CFL`, `solve` (products P11a) | numerical | 1/4 keeps the unsplit 2D Rusanov step positive; the cap only bounds a still, filling source |
| a cell thinner than 1 mm is dry and at rest | `DenseLayer.MIN_FLOWING_M` (products P11a) | numerical | velocity of a vanishing layer is undefined |
| at the edge of a phase's square a layer moving outward leaves, booked as left; one at rest or moving inward meets a wall (the pressure only) | `DenseLayer.solve`, `DiluteLayer.face` (products P11a; the surge in P12a) | boundary | the square is sized by the forecast's reach (`Pdc.reachBlocks`); what leaves is not followed |
| a cell is inundated (area, runout, arrival, peaks) where the flow was at least 10 cm thick | `DenseLayer.INUNDATED_M` (products P11a) | published practice | Charbonnier & Gertisser 2009 (via Ogburn & Calder 2017, read): drops the thin fringe, less than 5 % of the volume |
| retarding stress T = T₀ + ζ ρ u², T₀ 5 kPa, ζ 0.01 | `DenseLayer.RETARDING_STRESS_PA` (the default of the setting `pdc.retardingStress`, 2–54 kPa), `VELOCITY_COEFF` (products P11a; ζ from 0 to 0.01 in P12a; T₀ a setting since the T₀ step of P12) | calibration, **verify** (T₀: Kelfoun et al. 2009 and Kelfoun 2011 not read) | the form is Kelfoun 2017 eq. 4 (read), ζ its a1. T₀ 5 kPa with a1 0 is Kelfoun et al. 2009's Tungurahua fit, as Kelfoun et al. 2017 (read) cite it; not from volume (Ogburn & Calder 2017, read). The setting's range is the published values for PDCs: 2.0 kPa (VolcFlow best fit, SHV 8 January 2010) to 53.8 kPa (deposit-derived, SHV 30 March 1997), Ogburn & Calder 2017 Table 4; Kelfoun et al. 2017 Table 1 fit 5 November 2010 with 2.5 kPa. ζ 0.01: Charbonnier & Gertisser 2012 and Charbonnier et al. 2013 for Merapi 2006 and 2010, and the 26 October 2010 set with T₀ 5 kPa that the surge's constants come from (Kelfoun et al. 2017, Table 1). Only T₀ / ρ acts: the setting is the fitted T₀, taken at the phase's own density (row below). The default stays 5 kPa after that change (owner decision of 2026-12-16) |
| the fitted T₀ is for a flow of 1600 kg/m³: the solver takes T₀ × ρd / 1600, so a flow of any clast density rests at T₀ / (1600 g sin α) | `DenseLayer.FITTED_DENSITY`, `retardingStress`, `Pdc.compute` (products P12, Kelfoun re-fit) | published, flag | Kelfoun et al. 2017 (read, 5.1): ρd 1600 is the measured deposit density, only T₀ / ρd acts, and a density twice the real one gives a T₀ twice the real one. Ogburn & Calder 2017 (read) do not print the other fits' densities, so 1600 is taken for all (flag). ρd itself stays half the clast density, one density for all sizes. Test: Merapi 5 November, about 90 cm on 10° (0.894 m against 0.917 m for 1200 and 250 kg/m³) |
| between two cells at rest no mass moves, only their mean pressure acts | `DenseLayer.solve` (products P11a) | numerical | the Rusanov diffusion would let a deposit creep |
| bulk density of the dense current: half the clast density, the gas's mass left out | `DenseCurrent.SOLIDS_FRACTION` (products P11a; moved from `DenseLayer` in P11c; source in P12a) | closure | Doyle et al. 2010 (read) take the same solids fraction φb 0.5 for the basal flow, from field estimates (Sparks 1976; Druitt 1998, not read) |
| surge constants: drag a2 0.05, entrainment a3 7e-4 kg s² m⁻⁵, mixture density ρm 3 kg/m³ (Kelfoun's settling drag Cd 32 is no longer the solver's since the surge-loft step) | `DiluteLayer.SURGE_DRAG`, `ENTRAINMENT`, `MIXTURE_DENSITY`, `Params.MERAPI_26_OCTOBER`; `SETTLING_DRAG` kept only for `settlingSpeed` (Kelfoun eq. 14, the reference cases) (products P12a; surge loft) | calibration, **verify** | one fitted set: Kelfoun et al. 2017 (read), Merapi 26 October 2010, by trial and error with T₀ 5 kPa, a1 0.01, dp 0.25 mm, Cd 32, ρa 1, ρg 0.64. The 5 November set (a2 0.3, a3 6.6e-4, Cd 25, ρm 8, T₀ 2.5 kPa) is the other; the paper knows no physical cause for the difference. a2, a3 and ρm were fitted together with Cd 32, which the solver now replaces by terminal velocities (flag). Since the Kelfoun re-fit: a3 holds as a mass flux; ρm and a2 partly count twice the air the surge now takes in (flag); only dp / Cd acts in eq. 14 (Kelfoun 2017 Table 1), so 0.25 mm with Cd 32 is 7.8 µm at Cd 1. Kept as the 26 October values, marked verify (owner decision of 2026-12-16): a refit with the air taken in needs the Merapi elevation model and deposit maps |
| φm = a3 \|u\|³ with no threshold speed; the dense layer loses φm / ρd of thickness at its speed, the surge gains φm / ρm of thickness | `DiluteLayer.entrainmentFlux`, `exchange` (products P12a) | closure | Kelfoun 2017 eqs. 10–13 (read), after wind-blown sand; the threshold is taken 0 there for simplicity |
| φs = Σ (ρs − ρg) (m_k / m_clasts) w_k over the size classes, w_k each class's terminal velocity; settling lowers ρs, not hs; the settled mass joins the dense layer with the surge's momentum and is traced there | `DiluteLayer.exchange`, `toDense`, `settlingFlux` (products P12a; by class since the surge-loft step) | closure | Kelfoun 2017 eqs. 14–20 (read), Doyle et al. 2010 (read). Integrated exactly over a step (numerical), so ρs never falls below ρg. Worked out after the step's risen mixture joins and before its air comes in (surge-loft step; before, the air swelled the surge first and slowed the settling) |
| each class's settling speed is its terminal velocity at the cell's gas: the slowest of Stokes (ρp − ρg) g d² / (18 μ), the intermediate law d (4 g² (ρp − ρg)² / (225 μ ρg))^⅓ and Newton √(4 (ρp − ρg) g d / (3 Cd ρg)), Cd the clasts' `clast.drag`; μ and ρg air's at the cell's temperature | `DiluteLayer.terminalSpeed`, `gasViscosity` (products P12, surge loft) | published | Newton's form is Doyle et al. 2010 eq. 1 (read; Cd 1 after Woods & Bursik 1991, ρg under the root); they use it alone, a high-Reynolds speed that is 40 times Stokes's for 30 µm ash. The intermediate law is Bonadonna et al. 1998 eq. 3 (read), as `TephraFall`. Each overestimates outside its regime, so the slowest holds. Kelfoun's eq. 14 (Cd 32, ρs under the root) gave 0.25 mm 0.35 m/s, against about 2 m/s now |
| at lift-off only the classes finer than 90 µm rise with the cloud; the coarser ones fall out into the dense layer of that cell, booked as settled from the surge | `DiluteLayer.LOFT_CUT_M`, `fallOut`, `DenseLayer.solve` (products P12, surge loft) | **chosen**, flag | Engwell & Eychenne 2016 (read): co-PDC deposits have medians of 3.5–6 φ (90–16 µm), coarser grains are not preferentially lofted. Neri et al. 2003 (read): 30 % of 32 µm, 3–5 % of 95 µm, none at 190 µm and above in the phoenix column. The field's cut, not a rise speed solved here. Kept (owner decision of 2026-12-16): to revisit with a rising-cloud speed criterion. Without it a partial Plinian collapse lofts 96 %, with it 10.8 % (its share below 90 µm); published 5–40 %, Campanian 55–65 % |
| the dense layer carries the size classes as tracers, moved with its flux; its source at the ring has the phase's shares; what settles adds its classes; what rises (φm) takes the classes in the proportions the cell holds | `DiluteLayer.dk`, `addDense`, `exchange`, `DenseLayer.solve` (products P12, surge loft) | closure | without it the dense layer, formed mostly from coarse sediment, would send back fines it does not hold |
| no fixed split of a column collapse between the dense layer and the surge: it enters the surge, and the dense layer forms from it by each class's settling | `Pdc.surge`, `DenseLayer.solve` (products P12b; confirmed in the surge-loft step) | closure | Neri et al. 2002 (read): the fountain is well mixed; the 500 µm grains gather in a basal layer about 15 m thick inside the current. Their 70–80 wt% is the current's share against convection, not a dense/dilute split. Doyle et al. 2010 (read): the dense layer forms by sedimentation |
| lift-off where ρs ≤ ρa, or where a cell holds no clasts: the cell's surge leaves the system, booked as lofted with its time | `DiluteLayer.lifts`, `DenseLayer.solve` (products P12a; the clast-free cell since the surge-loft step) | closure, flag | Kelfoun 2017 and Kelfoun et al. 2017 (read), as Doyle et al. 2010 (read). A cell of gas alone (the collapse's gas and the air it took in, at or above the air's temperature) is no current; its density stays above the air's only by the scheme's separate diffusion of thickness and mass, or by carried liquid water (flag). Without the rule such cells lingered until the solver's time limit |
| air taken in at the surge's top at E \|v\| (m³ per m² and second), E = 0.21 Ri0^−1.1, Ri0 = g′ hs cos α / v², g′ = g (ρs − ρa) / ρa; only where the surge moves, is at least 1 mm thick and denser than the air; the air comes in at rest | `DiluteLayer.AIR_ENTRAINMENT`, `AIR_ENTRAINMENT_POWER`, `airEntrainment`, `richardson`, `exchange` (products P12, surge entrainment) | published, flag | Dellino et al. 2019 eq. 11 (read): fitted on large-scale experiments at ambient temperature, currents a few metres thick, up to 11.9 m/s, 1.5–12.8 kg/m³. Applied to hot surges tens to hundreds of metres thick. Taken at the step's start state (explicit). Andrews 2014 not read (`REQUESTS.md`) |
| Ri0 held within 0.25–5.95, and E at most 0.67, so E within 0.030–0.67 | `DiluteLayer.RI_MIN`, `RI_MAX`, `AIR_ENTRAINMENT_MAX` (products P12, surge entrainment; the cap since the surge-loft step) | flag | the range the law was verified over (Dellino et al. 2019, read), and the largest E measured (0.01–0.67). The fit gives 0.96 at Ri0 0.25, above every station; a thin, fast surge (just risen from the dense layer, or near the ring) sits there |
| one temperature for clasts, carried gas and air in a cell: its heat Σ m c T over its heat capacity; heat moves with the mass; clasts settle and loft at the cell's temperature | `DiluteLayer.q`, `temperatureK`, `exchange` (products P12, surge entrainment) | closure, flag | thermal equilibrium, as Dellino et al. 2021 eq. 11 (read). Clasts at the phase's specific heat, entrained air 1005 J/kg/K (`Column.C_AIR`), the source's carried mass by its air, vapour and liquid share (`Pdc.carriedHeat`; the liquid counted as liquid, not boiled) |
| the gas follows its temperature at the air's pressure: on mixing, each part's gas volume scales with the mixture's temperature over its own (ideal gas of air's molar mass); the volume risen from the dense layer (φm / ρm, its gas massless) at the dense layer's temperature | `DiluteLayer.exchange` (products P12, surge entrainment) | closure, flag | the air the clasts heat swells the surge (the lift-off mechanism of Bursik & Woods 1996, not read). Kelfoun's ρm 3 kg/m³ gives the risen mixture a volume of gas with no mass |
| surge on the dense layer's cells, in the same time loop; Courant number 0.25 on the faster of \|u\| + √(g h cos α) and \|v\| + √(g′ hs cos α), g′ = g (ρs − ρa) / ρs; a surge thinner than 1 mm has no velocity; surge peaks and arrival where it is at least 10 cm thick | `DenseLayer.solve`, `DiluteLayer` (products P12a) | numerical | the layers trade mass in every cell at every step; the dense layer's thresholds reused |
| surge drag integrated implicitly: p ← p / (1 + Δt a2 \|p\| / (ρs hs²)) | `DiluteLayer.drag` (products P12a) | numerical | never reverses the motion |
| the clasts' size classes: finer than 90 µm, 90 µm to 2 mm, coarser than 2 mm, each with its share of the column's log-normal sizes and the median diameter of its part; where no sizes are given, one class of 0.25 mm. One clast density for all classes | `Pdc.sizeClasses`, `Pdc.grains`, `DiluteLayer.Grains`, `FITTED_DIAMETER_M` (products P12a; classes since the surge-loft step) | flag | three classes: the cut that decides lofting and the 2 mm lapilli edge the deposits already use. 0.25 mm is Kelfoun et al. 2017's field value. Doyle et al. 2010 (read) take the density falling with size (2400 to 800 kg/m³); not done |
| a phase with no surge source given (the pure solver's tests since P12b): ICAO standard air over each cell's ground, the gas as air at the current's temperature and the standard pressure at the ring's centre, particles of the clast density | `DenseLayer.Input` short constructor, `standardSurge`, `DiluteLayer.gasDensity` (products P12a) | flag | the world's phases take their own air since P12b; Kelfoun et al. 2017 take ρg 0.64 for gas at 150 °C, cooler than the particles; ρg = ρa adds 40 % to the surge's area there |
| the collapsing core at the stall: the magma and air not in the buoyant margins, mixed at constant enthalpy as the margins are; its density, temperature and solids' share. A total collapse: the whole jet at the end of the integration step it stalls in | `Column.Run.margins`, `integrate`; `Column.Result.collapseDensity`, `collapseTemperatureK`, `collapseSolidsShare` (products P12b) | closure | the column's own Gaussian profiles (D3); the step's end, not the interpolated stall, for a total collapse (numerical). Neri A1 (1.8 wt%): 9.7 kg/m³, 1114 K; C1 (2.8 wt%, partial): 4.3 kg/m³, 1091 K (`ColumnTest`) |
| a column's collapse enters the surge, as the collapsing core's mixture, on the dense layer's ring at √(2 g H_collapse) outward; the dense layer forms from it by sedimentation | `Pdc.perKg`, `Pdc.surge`, `DenseLayer.solve` (products P12b) | flag | Doyle et al. 2010 (read): a collapsing column makes a dilute current first. The entry speed is the fall from the stall, as P11's; the fountain's landing is not modelled |
| the dome-collapse shortcut enters the dense layer at rest; a column collapse with no core solved (no column, or a total collapse that never stalled) enters the dense layer at √(2 g H) of the dense part's mass-weighted fall height | `Pdc.Input.denseFallM`, `Pdc.compute` (products P12b) | flag | Kelfoun et al. 2017 (read) start Merapi's dome collapse in the dense layer at rest; the fallback keeps P11's entry |
| the surge's carried mass: the core's magmatic vapour, entrained air and liquid water travel in the surge's mass and never settle; they leave by lift-off or the edge, or are still aloft at the end. The phases' books are of solids and leave them out; the liquid water is not boiled | `DiluteLayer.g`, `DenseLayer.Books.carried*`, `Pdc.takeUp` (products P12b) | flag | Kelfoun 2017's ρs hs is the mixture's mass; settling takes only clasts (φs stops at ρg). Boiling the liquid on hot ground is not modelled |
| ρg over a cell: air at the surge's temperature there and the air's pressure, ρa Ta / T; the surge enters at the collapse's temperature (the core's at the stall) | `DiluteLayer.Input.gasDensity`, `Pdc.surge` (products P12b; per cell since the surge-entrainment step) | flag | thermal equilibrium of the mixture, as Doyle et al. 2010 (850 K, 0.61 kg/m³); Kelfoun et al. 2017 fitted 0.64 at 150 °C. Magmatic steam would make it lighter |
| ρa over a cell: the air over the vent at the cell's height; below the vent the lowest layer's lapse rate goes on down, hydrostatic | `Pdc.snapshot`, `Column.Air.extended` (products P12b) | flag | the world's air is tabulated only above a vent; one column of air over the whole square |
| the phase's air: the one its last step's column was solved under; where no column was solved (an aged eruption, the dome shortcut alone), the world's air over the vent, kept while nothing in it changed | `Pdc.Input.air`, `Pdc.World.air`, `WorldRuntime` (products P12b) | performance, flag | a new table cost 1.5 ms of one tick in the tick guard; a phase's air may be up to `Tephra.PHASE_S` old |
| a wet cell's height is the larger of its floor and the world's sea level, for both layers; the dense layer still stops at a wet cell | `Pdc.snapshot`, `Pdc.World.seaLevelY` (products P12b) | flag | the surface model holds no water level; a lake above sea level keeps its floor as the surface |
| the part of a deposit that settled from the surge (traced through the dense layer) is `ASH` by silica, on land and under water; the rest is booked by P11's kinds. Its heat is booked as the dense deposit's | `Pdc.bookCell` (products P12b) | flag | the plan's rule: the surge carries the fine part. In a column collapse nearly all of the deposit is traced, so its lapilli are booked as ash |
| what the surge lofted (solids) is handed to the tephra as a co-PDC plume: one closed phase per flow under the vent's own co-PDC key, so the vent's column phase stays open and the two never merge. `Pdc.loftedKg` = `Tephra.coPdcKg` | `Pdc.takeUp`, `Tephra.lofted`, `Tephra.VentKey.coPdc` (products P12b; handed on in P12c) | flag | the plan's rule. Without a linked tephra (tests) it is only booked as lofted |
| the co-PDC plume is a `Column` from a lazy source over the cells that lofted: each part at its mean rate over the span it lofted in, its speed the lofted volume's flux over their area, so its radius is about √(area / π) | `Pdc.coPlume` (products P12c) | flag | the lofted volume is the surge's thickness over the cell when it lifted (ρs ≤ ρa). Woods & Wohletz 1991 and Bursik & Woods 1996 (not read) are the co-ignimbrite models; neither is used |
| the span a flow lofted in: from the start of the first solver step that lofted to the end of the last; the plume's umbrella is as old as half of it | `DenseLayer.Lofting`, `Tephra.lofted` (products P12c) | flag | as an aged eruption's umbrella (P8) |
| the plume's place: the lofted clasts' mass-weighted centre; its footprint the cells that lofted anything | `DenseLayer.Lofting`, `Pdc.coPlume` (products P12c) | flag | one plume per flow, not one per cell |
| what the surge carried, split as the collapsing core holds it: the magma's volatiles in the source's ratio to the clasts (the vent's liquid water stays liquid), the rest entrained air; the air the surge took in on the way is traced apart and added to the air. The air enters the plume's source as air (`Column.Source.airKgPerS`), counted as entrained air from there | `Pdc.perKg` (`W_SURGE_AIR`, `W_SURGE_LIQUID`), `DiluteLayer.a`, `DenseLayer.Lofting.airKg`, `Column.Run` (products P12c; the surge's own air since the surge-entrainment step) | closure | the column's own mixture (D3) |
| the surge's liquid water enters the plume as the column's external water, boiled there with the plume's heat | `Pdc.coPlume`, `Column.Run` (products P12c) | flag | it was carried unboiled in the surge (P12b) |
| the plume rises through the vent's air, its base taken at the vent's height | `Pdc.coPlume`, `Pdc.Snapshot.air` (products P12c) | flag | the world's air is tabulated over the vent only; the lofting cells are mostly below it |
| the plume's temperature is that of what lofted (its heat over its heat capacity, summed over the cells); its clasts one size, the share-weighted diameter of the lofting classes (σφ 0), of the clast density with no pores; no Pele's hair, no fluoride taken | `Pdc.coPlume`, `DenseLayer.Lofting.temperatureK`, `Tephra.lofted` (products P12c; the lofted temperature since the surge-entrainment step) | flag | the plume takes only the classes finer than the loft cut (surge-loft step); one size for them. The collapse's magmatic gas stays where P11 put it (in the surface field); none goes up with the plume for the fluoride |
| a flow whose plume cannot be solved (a source under `Column.MIN_SOURCE_KG_PER_S`) has its lofted clasts released at the ground over its footprint | `Tephra.lofted` (products P12c) | numerical | keeps the books; a trace |
| steam per kg of clasts entering water: v_e c (T − T_w) / (c_w (100 °C − T_w) + L), v_e 0.114 | `Littoral.STEAM_EFFICIENCY`, `steamPerKg` (products P12d) | calibration | Dufek et al. 2007 eq. 6 (read): one fit to Medicine Lake pumice (550 kg/m³, 5–15 mm, 100–700 °C); 4.44e-5 g/J measured against about 3.9e-4 g/J if all heat boiled water. The clasts' heat capacity is the phase's constant one, not their eq. 3 (Stebbins et al. 1984) |
| only clasts with pores make steam: the share of a phase's mass from outputs with porosity above 0; dense clasts make none | `Pdc.perKg` (`W_VESICULAR`), `Pdc.shore` (products P12d) | flag | Dufek et al. 2007 (read): glass beads sank at once and made almost no net steam, as what they boiled condensed in the colder water above. Not none in nature, and none of it is weighed by porosity |
| the water's temperature: the air's over the vent, held between 0 and 100 °C; it boils at 100 °C whatever the pressure | `Pdc.snapshot`, `Littoral.BOILING_C` (products P12d) | flag | the world holds no water temperature |
| the clasts' heat above the water that does not boil it stays in the water, counted only | `Pdc.waterHeatJ` (products P12d) | flag | the sea holds no heat in the model; P11 booked none under water |
| the steam rate per area at a water cell: the steam per kg times the dense mass that entered it over a solver step, per area and second; the part that settled from the surge at the surge's temperature | `DenseLayer.solve`, `DenseLayer.Steam` (products P12d) | flag | Dufek et al. 2007 (read): the steam is governed by the rate clasts reach the water. The time a clast floats (3.6 s per gram, their Fig. 5; their eq. 20) is not used, so the rate does not depend on clast size; theirs falls with d³ and needs clasts under about 1–5 mm for a blast (owner question in `docs/v1/products.md`, P12) |
| critical steam rate R = ρg a [(γ − 1)/(2γ) + (γ + 1)/(2γ) P*]^½ (P* − 1), P* = (ρ_bulk g H + P_atm) / P_atm, a = (γ R T / X)^½ (X + (1 − X) ρg / ρp), X = (1 + αp ρp / ((1 − αp) ρg))⁻¹ | `Littoral.criticalRate` (products P12d) | physical relation, one closure | Dufek et al. 2007 eqs. 23–27 (read). Eq. 27 as printed has no ρg (units of a speed); it is put back from eqs. 21–22. The extracted eq. 25 is garbled; γ R T is read (the isothermal form would be a / √γ). The gas is air at the flow's temperature and the air's pressure over the cell; αp the dense layer's 0.5 (`DenseCurrent.SOLIDS_FRACTION`) |
| γ 1.4 in the blast criterion | `Littoral.GAMMA` (products P12d) | **chosen** | dry air's; the paper gives no value. Steam's 1.33 would lower the critical rate by 1.5–2.5 %: √γ in a takes 2.5 %, the bracket gives some back as P* grows (2.5 % near P* 1, 2 % at P* 2.2, 1.65 % at 50 m of 1200 kg/m³, P* 6.8; toward 1.5 % for P* ≫ 1) |
| the flow's thickness H for P*: the thickest dense layer on a land cell beside the water cell; a step counts only where that is at least 10 cm | `DenseLayer.solve` (products P12d) | flag | the dense layer stops at a water cell (P11), so the layer running in stands for the flow over the water; 10 cm is `INUNDATED_M`, the scheme's fringe left out |
| one littoral blast per phase and cluster of side-by-side water cells past the critical rate, raised when the cluster's first cell (earliest, then lowest index) is booked, at its arrival; its steam the cells' peaks summed | `Pdc.blasts`, `Pdc.book` (products P12d) | flag | the plan's rule. The arrival can come before the crossing within a flow; the summed peaks are an upper bound |
| no tephra layer lands at or after the start of a density-current phase still open, unsolved or not released | `Tephra.upstream`, `Pdc.loftGate` (products P12c) | numerical | a plume starts at or after its phase's start, so the raster is the same whatever the workers' speed. Landing waits up to a phase (`Tephra.PHASE_S`) and its solve while a collapse goes on |
| test reference: the co-PDC plume's H_b within a factor of 2 of H = 8.2 Q^{1/4} (Q the plume's heat flux above the air, W) | `PdcCoPlumeTest` (products P12c) | reference, **verify** | Wilson et al. 1978 (not read; in `REQUESTS.md`). Their H is the column's top; H_b is about 0.7 of it |
| the surge's shear velocity u*: the one whose log law (Dellino et al. 2021 eq. 3, as printed) has the mean \|v\| over 0..hs; the same u* sets the Rouse number Pn = w_t / (κ u*) | `Impact.shearSpeed`, `Impact.Surge` (products P13a; from the log law's mean since the surge-entrainment step) | derived, flag | one u* for both, so the log law is not rescaled. The solver's v is mass-weighted (ρs hs v = ∫ ρ U dy), not a plain mean. The model's drag a2 read as a wall stress (√a2 \|v\|, the P13a choice) is about five times larger. Pompeii: Pn 3.0 against the 2.5 Dellino et al. 2021 take at the onset of sedimentation |
| the profile's C0 is set so that the mean of ρmix over 0..hs is ρs, but at most 0.7; where the cap holds the profile carries less than the solver's mean | `Impact.LAMINA_CONCENTRATION`, `Impact.Surge.heldDensity` (products P13a; capped since the surge-entrainment step) | published, flag | 0.7 is the basal lamina's concentration at y0 in Dellino et al. 2021 (read). A surge too slow to hold its load up (Pn above about 2.5) is settling it; the dose's mean concentration (`PdcHarm`) still takes the solver's ρs |
| ground roughness ks 0.1 m; reference height y0 1 cm (the basal lamina), the profile held at its y0 values below it; the Rouse profile's H is hs | `Impact.ROUGHNESS_M`, `Impact.LAMINA_M` (products P13a) | **chosen** | ks is Pompeii's measured value (Dellino et al. 2021); one roughness for every ground. Dellino et al. do not print the lamina's thickness. With ks 0.1 m the log law is positive above 3.3 mm |
| w_t of the profile is the suspension's clast-mass-weighted terminal velocity at the surge's pressure peak, its diameter the clast-mass-weighted one there | `DenseLayer.Result.surgeSettlingMPerS`, `surgeDiameterM`, `Pdc.current` (products P13a; the suspension's since the surge-loft step) | flag | one settling speed for the whole profile, not Dellino's local ρmix; the classes settle apart in the solver |
| each layer's state is taken at the solver step of its pressure peak: the surge's ρs, \|v\|, hs and vector together; the dense layer's u, h and vector together; ρd the phase's bulk density | `DenseLayer.Result` (`surgePeak*`, `peakThicknessM`), `Pdc.current` (products P13a) | flag | the separate peaks of ρs and hs (P12a) do not belong to one moment; the peak of ½ ρ v² is the moment of the largest load in the depth average |
| a cell's passage ends at the last solver step the surge was at least 10 cm thick; for the dense layer, the last step it was at least 10 cm thick and moving (its arrival where it came to rest at once); on a water cell, the last step any of it entered | `DenseLayer.Result.passageEndS`, `surgePassageEndS` (products P13a) | definition, flag | 10 cm is `INUNDATED_M`. A dense layer at rest is a deposit, not a current: counting it would end every deposit's passage when the solver stops |
| passages are published to `FieldView` as cells are booked, only where a layer was at least 10 cm deep; a later passage replaces an earlier at a cell, and none is cleared | `Pdc.publish`, `FieldView.passage` (products P13a) | flag | fringe cells are booked at the solver's end with no state. A weak later flow hides a stronger earlier one; its effects were taken when it was booked (P13b) |
| test references: Kaliadem 5 November 2010 (ρs 5, hs 100 m, \|v\| 20 m/s for the 1 kPa depth average; Cd 25) printed against 15 kPa; Pompeii (dp 0.40 mm, ρp 2200, Cd 1.73, mean C 0.001, H = 0.23 m / 0.001, \|v\| 30 m/s) under 1 kPa over the lowest 10 m | `ImpactTest` (products P13a) | reference, **verify** | Kelfoun et al. 2017 and Dellino et al. 2021 (read); 15 kPa is Jenkins et al. 2013 (not read). Since the surge-entrainment step: Kaliadem 3.5 kPa at the ground, 3.7 kPa over 0–2 m, peak 6.6 kPa at 0.1 m (P13a: 22 Pa); Pompeii 268 Pa over 0–10 m (passes; 116–500 Pa at 20–40 m/s; P13a: 2.7 kPa) |
| the surge's temperature published for a cell is the one at its pressure peak (the step its vector, ρs and hs are taken); its sediment is booked, chars and makes steam at the mass-weighted temperature of the clasts that settled in that cell (the source's where none did) | `DenseLayer.Result.surgePeakC`, `surgeDepositC`, `Pdc.current`, `Pdc.bookCell`, `Littoral.Shore.tracedSteamPerKg` (products P12, surge entrainment) | flag | the heat dose takes one temperature for the whole passage (P13c). Sediment carried on by the dense layer keeps the temperature of the cell it is booked in, not of where it settled |
| a trunk snaps at its foot when M = d Cd ∫ Pdyn y dy over the height the current covers passes π d³ σ / 32; a layer thinner than the tree loads only its lower part | `TreeFall.falls`, `TreeFall.momentNm` (products P13b) | derived, chosen | beam statics on a round section. For a uniform load over the whole tree this is Guinn et al. 2022 eq. 6 (read), after Clarke & Voight 2000 (not read; in `REQUESTS.md`). Groups of trees fall more easily (Clarke & Voight, as Guinn cite them): not modelled |
| Cd 1.1 of a trunk; σ 63.8 MPa for every species | `TreeFall.DRAG`, `TreeFall.STRENGTH_PA` (products P13b) | published, flag | Guinn et al. 2022: Cd after Clarke & Voight 2000; σ of young Douglas fir and western hemlock (Langum et al. 2009, cited). One wood for all the game's species |
| real tree size: height by species (oak 25, spruce 35, birch 20, jungle 40, acacia 10, dark oak 25, mangrove 10, cherry 10, pale oak 25 m; 20 m for any other wood); DBH (cm) = 0.97 H (m)^1.4 | `TreeFall.HEIGHTS_M`, `TreeFall.DEFAULT_HEIGHT_M`, `TreeFall.diameterM` (products P13b) | **chosen**, flag | the heights are typical heights of the genera, not yet from a source. The allometry is Guinn et al. 2022 Fig. 7 (995 Washington trees); its axes are read as height against DBH (the other way gives 100 m trees). P_crit then grows as H^0.8: 6.8 kPa (acacia) to 20.5 kPa (jungle) |
| `effects.treeSize` apparent: trunk blocks × 1 m, width blocks × 1 m; world: × the world's metres per block | `TreeFall.size` (products P13b) | setting (D8) | the plan's "world (blocks × 10 m)" is the default scale; the world's own scale is taken. P_crit depends on d / H only, so the two modes snap at the same pressure |
| the dense layer and the surge pass at different times; the layer with the larger moment fells the tree and gives its side | `TreeFall.fall` (products P13b) | flag | the two loads are not added |
| a felled trunk lies along the axis nearer the flow vector (x on a diagonal), on its downstream side, from its own columns, each log on the ground of its column (searched 2 blocks up to 6 down); it stops at something solid; a log over a deeper drop is lost; branches break up and are not kept; leaves go | `VolcanoMetamorphism.fellTree` (Paper), `FabricWorld.fell` (Fabric), `TreeFall.direction` (products P13b) | chosen, flag | whole-tree work like `killTree`, at most 256 blocks of tree and a 64-block trunk. Only upright logs no player placed are measured |
| a passage hotter than 60 °C (`EffectRules.PLANT_C`) kills the trees it does not fell (`KILL_TREE`); at 300 °C (`EffectRules.WOOD_C`) they burn (`BURN_TREE`); the hottest layer that came counts, exposure time does not | `TreeFall.heat`, `Pdc.bookCell` (products P13b) | flag | Guinn et al. 2022's scorched zone. A felled trunk lying on the ground is not killed or burnt as a tree (the hosts skip lying logs) |
| a log or plank block buried by a deposit at or above 300 °C chars through (`CHAR`, to `CHARRED_WOOD`): the blocks the booking raised on land; nothing chars under water | `TreeFall.CHARRING_C`, `Pdc.bookCell` (products P13b) | published, **verify** | about 300 °C, where wood's cell walls homogenise (Wibowo et al. 2018 citing Scott 2000, read). Scott & Glasspool 2005 (the curve) is not open (`REQUESTS.md`). The deposit's temperature is the phase's, as the ledger books it. Under water: quenched (flag) |
| the passages' alterations wait in `Pdc`'s own queue and go to the writer's `ALTER` class within its allowance; the queue is not saved | `Pdc.alter` (products P13b) | performance, flag | two ops per booked column (TOPPLE and the heat's) plus CHAR per buried block: a large flow queues a few hundred thousand. The booking never waits for them, so the ledger is the same with or without them |
| a typical window breaks at 2.50 kPa: the median on the straight line through 1.84 kPa (0.029) and 3.04 kPa (0.885); no dice | `Glass.BREAK_PA` (products P13c) | published, flag | Spence et al. 2007 Table 1 (read), from Spence et al. 2004a (not read; in `REQUESTS.md`). Every window is a typical one; small (c 9e-5) and large (3e-5) windows are not told apart |
| heat lowers the breaking pressure by ΔP = c T², c 4e-5 Pa/°C², T the breaking layer's temperature | `Glass.breakPa` (products P13c) | published, **owner question** | Spence et al. 2007 eq. 2 (read). As printed (Pa) the shift is 14 Pa at 600 °C; in kPa it would be 14 kPa. Kept as printed. Purser 2005 (not found) is in `REQUESTS.md` |
| missiles in the flow break no window | `Pdc.wreck` (products P13c) | flag | Spence et al. 2007 eqs. 3–6 give missile energies, but the failure shares are the authors' judgement |
| an old wooden door breaks at 3.5 kPa, a terracotta tile in-fill panel 5.5 kPa, tuff masonry 10–13 kPa, volcanic masonry 20–26 kPa (600 mm walls) | `Walls.breakPa` (products P13, walls) | published | Spence et al. 2005 NHESS 5:1003 Table 7 (read), after Spence et al. 2004b (not read; `REQUESTS.md`). Typical resistances, not curves: the curves (their Figs. 4, 5) are printed as figures only |
| a range of Table 7 is taken at its middle (tuff 11.5 kPa, volcanic 23 kPa); no dice | `Walls.RANGE_POINT` (products P13, walls) | chosen, flag | as the window's median |
| block to class: glass and panes; wooden doors (not iron, not copper); terracotta and its coloured and glazed kinds as in-fill panels; tuff, polished, chiseled tuff and tuff bricks as tuff masonry; basalt, polished and smooth basalt as volcanic masonry. Full blocks only | `Walls.kind` (products P13, walls) | mapping chosen, owner confirmed (2026-12-17) | a block stands for one panel of Table 7 whatever its length (their walls are 600 mm) |
| every other block a player placed stands (stone, brick, wood, concrete, slabs, stairs, walls); roofs have no class against a flow's pressure | `Walls.kind`, `Pdc.wreck` (products P13, walls) | **verify**; that bricks, blackstone and concrete stand is owner confirmed (2026-12-17) | Table 7's reinforced-concrete rows (4.5–14 kPa) are whole buildings, not blocks; neither Spence et al. 2005 nor 2007 gives roofs against PDC pressure. Spence et al. 2004b and Zuccaro et al. 2008 (`REQUESTS.md`) |
| heat does not weaken doors and walls | `Walls.breakPa` (products P13, walls) | flag | no temperature term for them in either paper; only glass (eq. 2 of Spence et al. 2007) |
| what a door shows: its two broad sides, by its facing and whether it is open, at the host's last report of the column; a masonry block every side, also inside a thick wall | `Walls.doorFaces`, `TyphonPlacedBlocks.glass`, `FabricPlacedBlocks.glass` (products P13, walls) | chosen, flag | a door opened or shut with no mark changing keeps the faces it had; an inner masonry block breaks with the face |
| a broken masonry block joins its column's deposit whole as DEBRIS at 2500 kg/m³ (`BombField.LITHIC_DENSITY`) with the current's silica; a wooden door joins nothing | `Walls.share`, `Walls.density`, `Pdc.bookWrecks` (products P13, walls) | chosen, flag | rubble takes the deposit's palette; the deposit has no wood |
| glass, doors and masonry break on the face that looks into a layer's flow (the side of the axis nearer the flow vector, as a felled tree's), under the layer's mean load over the face; the face's height counted over the floor of the column in front at booking, a block 1 m with `bombs.apparentHitArea` on, the world's block length off | `Pdc.breaks` (products P13c) | chosen, flag | the dense layer and the surge are judged apart; either breaks it. A face buried in front (floor at or above it) takes nothing |
| what glass shows: a glass block every side; a pane along one axis its two broad sides; a pane alone or at a corner every side; faces as at the host's last report of the column | `Windows.paneFaces`, `TyphonPlacedBlocks.glass`, `FabricPlacedBlocks.glass` (products P13c) | chosen, flag | a column is told again when a mark in it changes, and its neighbours on the next tick, once the game has updated the panes' shapes (on Folia by the region that owns each); a pane whose neighbour changes with no mark changing is not |
| a wrecked block's glass joins its column's deposit as DEBRIS (Source PDC), its solid volume (block 1, pane 2/16 of a block, at the world's block length) at 2500 kg/m³ and 72 wt% SiO2, on the column's floor now, at the phase's temperature | `Pdc.bookWrecks`, `Glass` (products P13c) | chosen, flag | shards are not packed; the glass of a wall lies on its column's floor (the wall's top), not at its foot. WRECK refused by the host books nothing; WRECK applied by a host that then left the block (not placed) books glass all the same, as COLLAPSE does. Not saved |
| heat dose D = Σ Δt / t_fatal, t_fatal = 1e8 T^−3.11 min; death share D − 0.5 between 0.5 and 1.5 (0 below, 1 above) as the share of full health, no rolls | `PdcHarm.heatDose`, `PdcHarm.ramp` (products P13c) | published, flag | Spence et al. 2007 eqs. 8–11 (read), after Purser 2005. Fitted to indoor air up to about 350 °C (their Fig. 5): hotter is extrapolated. No clothing term |
| ash dose A = Σ C Δt / (0.001 × 120 s), C the surge's volume concentration as its mean over its thickness; the same ramp; heat and ash combine as 1 − (1 − P_heat)(1 − P_ash) | `PdcHarm.ashDose`, `PdcHarm.meanConcentration`, `PdcHarm.harm` (products P13c) | **verify**, chosen | "a couple of minutes" in fine ash at about 0.001 (Dellino et al. 2021 citing Baxter et al. 2017, not open; `REQUESTS.md`). Dellino's 0.001 is the profile integrated over the flow's height (their Results), so the dose takes the mean, not the Rouse profile at the breathing height, which near the ground is many times it (flag: no breathing-height reference is known). Concentration and time trade one for one; the ramp is the heat's |
| a respirator divides the ash breathed by its particle factor (dust mask 10, gas mask 50) | `PdcHarm.expose` (products P13c) | flag | the factors are P9's, rated on fine dust, not on hot ash |
| the body is in a layer while it passes (arrival to end) and reaches the feet; the hotter layer's temperature; ash (the surge's mean) where the surge reaches 0.9 of the body's height; in the dense layer the ash is its bulk (ρd / ρp) | `PdcHarm.expose` (products P13c) | chosen | buried: vanilla suffocation follows once the deposit's blocks are written |
| push: Δv = min(F/m Δt, U at the body's middle), F = mean load over the body × Cd 1.2 × 0.7 m², m 70 kg; the larger layer's, along its vector; added as blocks a tick at the world's block length and clock (`scale.time`; the drawing's slowing is not applied, as for the doses) | `PdcHarm.dragN`, `PdcHarm.blocksPerTick` (products P13c) | chosen, flag | a standing adult; the same body for every mob |
| a closed room: single-zone mixing toward the outside at 4 air changes an hour, × 5 in the first 120 s after the arrival; starts at 20 °C; followed until within 1 °C of 20 °C and under 1e-7 of ash; no push inside; no refuge in the dense layer | `PdcHarm.mix`, `PdcHarm.expose` (products P13c) | published, flag | Spence et al. 2007 sect. 4.2 (their range 4–10). A 3-minute 300 °C passage gives 0.58 of a lethal dose inside against 1.52 outside (their Table 4: about 0.95, with a ramp down as long as the pulse). 20 °C is chosen: the outside air is not read on the entity's thread |
| enclosure: a flood fill of the air from the eyes through what has no collision (and open doors, trapdoors, gates), closed if it reaches neither the sky over a column's highest blocking block nor an unloaded chunk or another region within 512 blocks | `TyphonEffects.enclosed`, `FabricEffects.enclosed` (products P13c) | chosen, flag | a larger room counts as open. Glass and closed doors close it; a broken window opens it |
| a surge's ash near the ground: while it passes, the Rouse profile's particle concentration at 1.62 m; after it, the profile settles unchanged at w_t, C(y, t) = C(y + w_t t), clear once its top has fallen past 1.62 m; added to the tephra's air at a chunk's centre with the extinction of grains much larger than light, PM10 only under 10 µm aerodynamic, the inhalable share at that diameter | `PdcAir`, `AshAir.sample` (products P13d) | chosen, flag | one particle size (the suspension's mean diameter and terminal velocity at the surge's peak, since the surge-loft step) settling in still air without turbulence: real ash is polydisperse and its finest part stays longer. 1.62 m: vanilla's standing eye height at 1 m a block (D6). At ρs 5, |v| 20 m/s, hs 100 m, dp 0.1 mm the fog is level 4 (4 cm) and clears about 12 min after the end |
| a puff (block display, light grey concrete powder, natural light) per 2 × 2 cells of a surge (8 blocks wide), as high as hs, from the cell's arrival to the end of its passage; at most `display.pdcPuffs` (128) at once, later ones not drawn while full | `PdcDisplay` (products P13d) | presentation, flag | puffs stand still: the front is drawn by the cells arriving |
| smoke over a cell while its dense layer moves, within a player's view distance, each cell at most once a 20-tick round | `PdcDisplay.smoke` (products P13d) | presentation | as the other effects near players |
| a passage is drawn at start + k (t − start), k the world's seconds per tick over `BombFlight.secondsPerTick` at `display.pdcTimeScale` (0: k = 1), taken when the cell is booked | `PdcDisplay.slowdown` (products P13d) | presentation (D4) | only the drawing; deposits, alterations and harm stay on the world clock. A change of the setting applies to cells booked after it |
| a mod client gets the cells being passed within its view plus 64 blocks, nearest first, at most 1024 (26 B each), every 10 ticks when they changed | `VisualFeed.pdc`, `VisualProtocol.MAX_PDC_CELLS` (products P13d) | presentation | within `visual.bytesPerTick` like the states |
| the dense layer loads a body uniformly with ½ ρd u² from the ground to h; its ash is its bulk ρd, the gas between the clasts not counted | `Impact.dense` (products P13a) | chosen, flag | a depth-averaged layer has no profile to read; at ρd hundreds of kg/m³ the gas is a fraction of a per cent of the bulk |
| a profile's loads are integrated in u = ln(y / (H − y)) over 40 units, 64 panels of 8-point Gauss–Legendre, kept as tables per profile | `Impact.Surge` (`PANELS`, `U_SPAN`) (products P13a) | numerical | the substitution resolves both ends of the Rouse profile; the means match a separate quadrature to 1e-6 (`ImpactTest`) |
| a PDC dose step is the world's clock between two looks, capped at the clock of 20 ticks; a new dose's first look adds nothing | `PdcHarm.LOOK_TICKS`, `PdcHarm.expose` (products P13c) | chosen | as `RadiantHarm.LOOK_TICKS`: an entity back after an absence gets no dose for the time it was away |
| PDC harm is dealt as radiant heat's damage type, or as `in_wall` where the ash dose took more than the heat | `TyphonEffects`, `FabricEffects` (products P13c) | presentation | the death message names the main cause; the harm is the same |
| a collapse enters on the ring of the vent cell's neighbours (radius one cell), outward at √(2 g H_collapse) | `DenseLayer.ringRadiusM`, `entrySpeed` (products P11a) | flag | the fountain's landing radius is not modelled |
| the deposit has the current's thickness and temperature where it rests; no cooling or settling in motion | `DenseLayer.solve` (products P11a) | closure | VolcFlow-style depth averaging has no deposition (Ogburn & Calder 2017) |
| the drop H of a flow's H/L is from the ground at the ring's centre to the farthest inundated cell | `DenseLayer.Event` (products P11a) | definition | ΔH is the fall height the flow traversed (Ogburn & Calder 2017); a column's collapse height is not added |
| a vent's collapse solids gather in release phases that close on the tephra's rules (rate or collapse height moves by `Tephra.HEIGHT_CHANGE`, or after `Tephra.PHASE_S`; past `Tephra.MAX_WAITING` waiting phases merge) | `Pdc.add`, `Pdc.step` (products P11b) | numerical | the tephra's flags (P6) reused; a continuous collapse is a train of flows, each over the deposits of the one before |
| the column part of `pdcKgPerS` loses its gas share (1 − `exitGasFraction`); the dome-collapse shortcut is taken as solids, falling from the vent (height 0) | `Pdc.step` (products P11b) | closure | the gas stays in the surface field; the shortcut stays until P17's dome stability replaces it (products P16e) |
| a phase's square reaches L = (H_collapse + H_vent) / (0.5 × 0.11 V^−0.14), V in km³, between 16 and 512 blocks from the vent | `Pdc.reachBlocks`, `MOBILITY_MARGIN`, `MIN_REACH_BLOCKS`, `MAX_REACH_BLOCKS`; the regression in `DenseCurrent.heightOverLength` (products P11b) | flag | ΔH/L of the FlowDat regression (Ogburn & Calder 2017, eq. 2, read) is a mean with no printed prediction band, so the square is twice the mean runout; H_vent, the vent's height above the datum, is the most the ground can drop before the sea; 512 blocks (8 terrain tiles) bounds work and memory |
| the solver follows a phase's flow at most 3600 s after its source stops; what still moves then is booked as unsettled, not deposited | `Pdc.MAX_FLOW_S` (products P11b) | flag | a work bound; the books name it |
| a cell's ground is the mean of its 16 block columns, plus the deposit the ledger owes there and has not written; a cell is water where more than half its columns are wet | `Pdc.snapshot` (products P11b) | numerical | the terrain model lags the ledger's unwritten blocks |
| a closed phase does not wait for the terrain model: heights are its tiles where it holds them, else what `Terrain.surfaceY` works out from the observed surface (no generator heights); the snapshot waits only for surface-model regions still on disk | `Pdc.snapshot`, `Pdc.World.onDisk` (products P11b) | flag | the plan's wait for `Terrain.settled()` never ended in the tick guard: a terrain round over the hundred tiles of a reach did not finish in 6000 ticks, and no flow was solved. Only heights are read |
| a dense-current deposit welds into `TUFF` above 675 °C; else lapilli (`PUMICE` lighter than water, else `SCORIA`) and `ASH` by the share of the conduit's log-normal sizes coarser than 2 mm (all lapilli where no sizes are known) | `Pdc.WELDING_C`, `Pdc.lapilliShare` (products P11b) | threshold, **verify** | the middle of the 600–750 °C the plan takes from Quane & Russell 2005 (not read); welding also needs load and time, and the current keeps its vent temperature (no air taken in) |
| under standing water nothing welds; the deposit's heat goes to steam and the water, not the rock (P12d) | `Pdc.bookCell` (products P11b; heat in P12d) | flag | quenching; the steam and the water's share are P12d's rows above |
| a deposit's sensible heat above the air, m c (T − T_air), goes into the top rock cell of its column as it is booked; the ledger's slab keeps its own surface estimate for radiance, so the two cool apart | `Pdc.bookCell` → `HeatField.addSurfaceHeat` (products P11b) | closure | the first caller of `addSurfaceHeat`; fumaroles over a hot wet deposit can emerge in `Geothermal` |
| each block column of a cell takes the cell's thickness, booked at the cell's arrival on the world clock (at once where late), and only once no open or unsolved phase could book earlier | `Pdc.book` (products P11b) | numerical | the ledger gets the same layers in the same order whatever the workers' speed |
| the record of an eruption keeps the solids of its collapse (the column part without its gas share, the dome part whole), as it keeps the ash's | `ConduitState.record`, `CoarseSprint.record`, `VentOutput.pdcSolidsKgPerS` (products P11c) | closure | the gas stays in the air, as for live collapses (P11b) |
| an aged eruption's collapse is weighed by one output: of the opening and the decline's samples, the one that collapsed most (live: the step that collapsed most) | `CoarseSprint.record`, `ConduitState.recCollapse` (products P11c) | flag | its height, temperature and sizes stand for the whole eruption, as the opening's do for its bombs |
| an aged collapse runs at its mean rate over the eruption's duration up to now, as phases of `Tephra.PHASE_S`, one at a time: the next closes once the last is taken up and its cells before the next's start are booked | `Pdc.aged`, `Pdc.step` (products P11c) | numerical | each flow sees the deposits of the one before; the result does not depend on the workers' speed |
| the forecast's density-current reach: the energy line from the column's collapse height (0 for the dome shortcut), ΔH/L = 0.11 V^−0.14 for V the bulk volume of one release phase (`Tephra.PHASE_S` of the collapse solids) | `Forecast.pdcReach`, `DenseCurrent.reachM` (products P11c) | flag, **verify** | the FlowDat regression of block-and-ash flows (Ogburn & Calder 2017, eq. 2, read); flows from a collapsing column may be more mobile (Hayashi & Self 1992, not read); one phase is the flow the products solve |
| the ground under the energy line falls away as a plane at the vent's steepest descent (over `Forecast.SLOPE_BLOCKS`), no lower than the datum | `DenseCurrent.reachM`, `Forecast.pdcReach` (products P11c) | flag | the slope at the vent, extrapolated; a cone flattens, so the reach on a steep cone is long |
| the reach's range: the column solved again at the source scaled by the volume factor, the collapse scaled with it and its share held; a low end of 0 where the lighter source no longer collapses | `Forecast.pdcReach` (products P11c) | flag | as the column's range |
| an erupting vent's reach is that of the output on the way down whose collapse runs farthest | `Forecast.erupting` (products P11c) | choice | the hazard the forecast gives |
| the mobility regression ΔH/L = 0.11 V^−0.14 is evaluated at no less than 1e-3 m³ | `DenseCurrent.MIN_VOLUME_M3` (products P11c) | numerical | a floor against a vanishing flow, whose ΔH/L would grow without bound; a flow this small is far outside the regression's data |
| `WALL_PROBE` 4 blocks; cavity extent looked at up to 8 blocks each way | thin-wall check (S4) | performance | bounds the walk per dug block; a thicker septum is not checked |
| hot rock (peak ≥ 300 °C) at half its tensile strength | thin-wall check (S4) | chosen | strength falls with temperature; one step because the field keeps one grade |
| rank jitter 0.05 | which blocks of a cell are drawn (S4) | presentation | large enough to break ties of the interpolation, too small to reorder a real gradient |
| breach credit at most 64 blocks | `Breach` (S4) | numerical | flow a tick's writes could not use is not saved up for a burst |
| lava asks up to 4 columns ahead of an unread neighbour | `LavaField.advance` (S4) | numerical | covers the tick between asking for a column and its read |
| tree of at most 256 blocks | Fabric `FabricWorld.alter` (S4) | performance | a forest is not one tree |
| contact rock is deepslate | `AlterationTable` (S4) | display | an alteration carries no composition |
| breach blocks packed with 12 bits of y (−2048 … 2047) | `CavityFlow.pack` (S4) | representation | one long per block; covers every vanilla world height |
| `FIXED_SURFACE` water ≥ 2 blocks never evaporates | effects | world protection | removing a sea block by block is not evaporation at this scale |
| dike breadth = min(source breadth, depth of its base) | `Plumbing.nucleate` (S3) | geometric closure | the breadth of a blade is not solved for; a dike is not broader than it can grow tall |
| a sill opens at the tip or at a crust layer top, whichever has the greater overpressure over strength | `Plumbing.settle` (S3) | closure | the overpressure profile of a static column has its maximum at a density step; only layer tops are tried |
| `MIN_HEAD_M` 200 m, conduit cross-section of one head length of the fissure | `DikeMechanics`, `Plumbing.arrive` (S3) | closure (hephaestus) | the stretch of a fissure that stays open is not solved for |
| `MAIN_VENT_BLOCKS` 24 | a dike arriving this near the main vent uses it (S3) | presentation | below this a new vent would overlap the crater |
| `USER_CONDUIT_RADIUS_M` 10 m | a conduit opened by hand (S3) | chosen | the user gives no radius; the style solver replaces it |
| turbulent friction 0.03 | dike flow (S3) | constant for a law | Lister & Kerr use the Blasius form |
| sheet heat delivery: first at 600 s, then each time its age has grown by 1.26 | `Sheet` (S3) | numerical | the half-space solution integrated exactly between deliveries; the schedule only sets how often cells are touched |
| lock-up hysteresis 0.05 | `MagmaCells` (S3) | numerical | a cell at the lock-up fraction would otherwise join and leave its body every step |
| reservoir bubble 1 mm, wall viscosity 1e19 Pa·s at 700 °C (E_a 3e5 J/mol), crystal density contrast | reservoir kinetics (S3) | chosen | order of magnitude; nothing in the world constrains them |
| sprint: 50 steps per repose, at most 1e7 s per step, throttled above 60 s of heat lag | `Plumbing` (S3) | numerical / performance | resolution of a source cycle against the cost of a history |
| `plumbing.maxMoltenDikes` 8 | dikes (S3) | performance | when hit, the coldest waiting dike becomes cells; hits are counted |
| Mogi reach 4 source depths, at most 48 cells of 16 blocks | `Deformation` (S3) | performance | beyond it the uplift is under 2 % of the peak |
| `SiteSurvey` ranges: SiO2 48–60 wt%, H2O 0.3–3 wt%, supply 0.01–0.3 m³/s | site boundary conditions (S3) | chosen | basalt to andesite at arc and hotspot rates; a hash of seed and column, no generator |
| hot spring ≥ 37 °C, geyser saturation ≥ 0.6, cinnabar 80–160 °C at saturation ≥ 0.5 | `Geothermal.classify` (S5) | naming thresholds | from the text of 2.9; body temperature, a mostly liquid pore space, the cinnabar window of epithermal deposits |
| a cell is watched from 5 K above its air and looked at again after 1 K (`ACTIVE_K`, `QUANTUM_K`) | `Geothermal` (S5) | numerical | the activity test of 2.9 and its quantum |
| every feature looked at again after 4096 s; steam averaged over 4096 s, sampled at least every 512 s | `REVIEW_S`, `STEAM_AVERAGE_S`, `SAMPLE_S` (S5) | numerical | about an hour, the boiling cadence of the groundwater |
| one puff per 1 kg of steam (`PUFF_KG`) | fumarole effects (S5) | presentation | a visible jet without a particle storm |
| two spike segments (`SPIKE_SEGMENTS`) | sulfur crust (S5) | vanilla | the game's own spike length; it does not grow a standing spike |
| features near a player within 64 blocks (`VIEW_BLOCKS`) puff and alter their ground | `Geothermal.viewers` (S5) | performance / presentation | what no player is near is not drawn; the fields go on |
| a pool's blocks read back 100 steps after writing; a refused feature retries after 100 steps; a player gets a cue at most every 40 steps | `CHECK_STEPS`, `RETRY_STEPS`, `CUE_STEPS` (S5) | numerical | lets the host's writes land before they are checked |
| a spring carries off at most 0.2 of the heat its top cell holds above the air per look | `DISCHARGE_SHARE` (S5) | numerical | keeps an explicit step stable. Taken wherever water seeps out of a warm column, whatever the column is named (a name that took the heat would undo itself) |
| at most 4096 effects queued, 4 sulfur blocks per pass, 8 columns per sweep step | `Geothermal` (S5) | performance | spreads work over ticks; dropped effects are counted |
| sulfur crust log10 K −4, porosity 0.30 | `RockTable` (S5) | uncertain coefficient | a friable crust of crystals; tighter numbers sealed pools |
| plants: 60 °C; wood: 300 °C; burns: above 120 °C, 2 fire ticks per K, at most 100; spawns: above 50 °C; cooking: above 70 °C | `EffectRules` (S5) | gameplay thresholds | 60 and 300 °C as in 2.10; the rest from the legacy plugin's feel |
| ground effects reach 3 blocks above and 1 below the surface; gas 8 above | `EffectRules.onGround`, `inGas` (S5) | closure | the surface layer the fields stand for |
| a quake shakes from a felt amplitude of 10, by its log10, at most 3 | `EffectRules.shake` (S5) | presentation | small events are not felt in game |
| `effects.copperDose` 3.6e5 ppm·s, `effects.cookDose` 3000 K·s | settings (S5) | gameplay values | as 2.10 |
| `effects.warmRock` 60 °C, `effects.magmaCueRange` 12 blocks | settings (S5) | presentation | as section 5 |
| entities within 32 blocks of a player, once a second | `TyphonEffects`, `FabricEffects` (S5) | performance | effects where nobody is do not matter |
| typical durations: Hawaiian 2 d, Strombolian 1 d, Vulcanian 1 h, Plinian 12 h, Pelean 30 d, lava dome 1 y, Surtseyan 30 d (products P15a) | `StyleSolver.typicalDurationS` (S6) | chosen from the literature | the geometric middle of the ranges in the owner decision; sources in the code. Surtseyan: Surtsey's explosive phase ran about five months (Thorarinsson 1967, **verify**); weeks to months, flag |
| Vulcanian and Plinian have no steady state; they repeat, Vulcanian every 10 h, Plinian every 10 × its duration | `StyleSolver.transientStyle`, `repeatIntervalS` (S6) | classification / closure | Vulcanian explosions are plug failures (Morrissey & Mastin 2000), every 3–30 h at Soufrière Hills 1997 (Druitt et al. 2002); for Plinian phases no series exists, the factor 10 is a flagged closure |
| a repeating guided conduit's plug breaks at the solved start pressure | `ConduitState.guidedPlugPa` (S6) | closure | the plug strength is not modelled; the start pressure is the one the style needs |
| a full deep source takes no supply while its dikes are held (mode or hold) | `Plumbing.sourceBlocked` (S6) | physical criterion | supply is driven by the pressure below; at the rupture limit with the roof sealed the back-pressure stops it. Replaces S3's unbounded build-up under a hold |
| decline integral: 128 midpoint samples even in ln(P − P₀), P₀ = −(ρ_crust − ρ) g L where no magma rises | `Decline` (S6; products step pipe-end) | numerical | near P₀ the coherent flow is linear in P − P₀, so the integrand is even there, where a waning conduit spends most of its time; the step where the magma starts to fragment is taken to within a sample. Before: samples in √(P − P_end), whose first sample took the whole fall to the drain's end |
| a guided eruption's time counts while the steady vent shows the style asked for (owner decision 11: a Hawaiian's is its fountain's); `Decline` finds the pressure below which it no longer does by a bisection over its samples, then `STYLE_BISECTIONS` 24 of the pressure; the capacity or recharge is sized for the time down to there, and the decline runs on below it by physics. Indefinite and repeating eruptions are sized by their whole decline | `Decline.styleEndPa`, `Decline.styleDurationS`, `Plumbing.applyGuided`, `Plumbing.extend`, `Plumbing.followRadius` (products step fountain-duration) | owner decision; numerical (24 bisections) | the owner's decision. Flag: the style is taken to hold above its end and not below, as a waning feed shows it; a style that comes back lower down is not counted. Flag: the conduit's age for the freezing speed is still the one when the time asked is up, not when the decline below it ends |
| a guided start on a solved feed searches overpressures up to 300 MPa | `Plumbing.startGuided` (S6) | chosen bound | as `requestStyle`; a reservoir uses its own rupture limit |
| a solved style stays valid while the aquifer inflow stays in the range its configuration keeps the style over; the range is searched on ln(inflow + peak-explosivity inflow) in steps doubling from the column's 1 % bucket, bisected to it, and open upwards once the water is past twice the optimum ratio (`Conduit.optimalWaterRatio`, computed, products P14a) and below 1 % of the mass rate; points between those checked are taken to keep the style; standing water and air are compared exactly; where the groundwater meets the magma is not compared | `StyleSolver.holds`, `Plumbing.resolved` | numerical (the column's own resolution) | the inflow drifts every step as the conduit draws the aquifer down, so an exact comparison dropped every re-solve. A style change narrower than the step between two checked points is not seen (flag). Water depth and air change in steps, not by a drift (flag: give them a range too if they ever drift) |
| classifier thresholds, `Unrest` alert ratios | naming | existing | observe-only |
| fresh tephra over a life form's ground kills it at 0.10 m (cryptogams), 0.30 m (herbs, shrubs), 0.70 m (trees), true thickness summed over bookings | `SuccessionConstants.BURIAL_KILL_M`, `DepositLedger` (products P25a) | sourced | Grishin et al. 1996, Table 7 and conclusions (read): the lower end of the band where the form is lost; shrubs take the herbs' value |
| lava, debris avalanches and any deposit resting hotter than `EffectRules.PLANT_C` (60 °C) kill every life form | `DepositLedger` (products P25a) | closure | roots do not live above the plant limit the effects already use |
| burial over survivors adds up for as long as they live, across eruptions too | `DepositGround.Column` (products P25a) | flag | no source gives how plants recover from a burial they survive |
| heat limits 54, 43, 52, 52 °C (cryptogams, herbs, shrubs, trees), read at the warm base of the top deposit's slab | `SuccessionConstants.HEAT_LIMIT_C`, `Succession.cooledAtS` (products P25b) | sourced, approximation | Smathers & Mueller-Dombois 1974 (read in part): field surface maxima with the sun's heat in them, which the slab has none of (flag); shrubs and trees take the woody plants' value |
| seed rain near survivors: herbs ×(1 + 18.4 m / d), capped at 81.8 / 4.24; shrubs and trees an exponential with the same peak, 0.5 m and 65 m; cryptogams none | `SuccessionConstants.HERB_TAIL_M`, `NEAR_OVER_FAR`, `SHRUB_REACH_M`, `TREE_REACH_M`, `Succession.nearness` (products P25b) | sourced fit (herbs), chosen (shrubs, trees) | Fuller & del Moral 2003, Table 3 (read): every bin within 5 %. Shrubs spread only vegetatively, under 1 m in 18 years; tree seed dispersal 22–194 m (Walker & del Moral 2003 ch. 5), 65 m their geometric mean (flag) |
| τ_L 25, 50, 100, 300 years; cover shape exponent 2; Q10 2 per 10 K over a 15 °C reference season; downfall reference 0.8 and floor 0.05, squared for vascular plants | `SuccessionConstants.TAU_YEARS`, `SHAPE`, `Q10`, `REFERENCE_SEASON_C`, `REFERENCE_DOWNFALL`, `DOWNFALL_FLOOR` (products P25b) | calibration | fitted to the anchors in del Moral & Grishin 1999 (read): Sakurajima herbs at 47 years and forest at 475, Kamchatka at least 4× slower, Ksudach a lichen desert at 87 years, Mount St. Helens dry lava still moss at 2000. No source gives a rate law; Aplet & Vitousek 1994 would (requested) |
| substrate time factors for vascular plants: lava 1, coarse tephra 1, fine ash and density-current deposits 2, debris 2, old ground of a disturbance-only entry 4; cryptogams 1 on all; one lava class for a'a and pāhoehoe | `Succession.Substrate` (products P25b) | calibration, flag | del Moral & Grishin 1999: coarse tephra is inhospitable, fine ash fast, lava slow; lava texture is not recorded (owner decision P25.5, pending review) |
| amelioration lag 3 years for vascular plants, none for cryptogams | `SuccessionConstants.LAG_YEARS` (products P25b) | sourced range, chosen value | del Moral & Wood 1993 (read): no seedlings for 2–7 years; 3 is the Pumice Plain's. Algae were on Kilauea Iki in the first year |
| trees need a growing-season mean of 6.4 °C and a season of at least 94 days with daily means of at least 0.9 °C | `SuccessionConstants.TREELINE_C`, `TREE_SEASON_DAYS`, `SEASON_DAY_C` (products P25b) | sourced | Körner 2012 (read). Körner & Paulsen 2004 and Paulsen & Körner 2014 not read (requested) |
| the growing season from a sinusoidal year of half-range 15 K around `HostWorld.celsius(biome)` taken as the annual mean, at the block's real elevation with 6.5 K/km | `SuccessionConstants.YEAR_HALF_RANGE_K`, `Succession.season` (products P25b) | chosen | owner decision P25.1 (pending review); continental climates range 20–40 K over a year. Taiga gets an 11.2 °C season, grove none |
| tree-line ecotone ±0.7 K, a uniform `StateHash` band | `SuccessionConstants.TREELINE_BAND_K` (products P25b) | sourced SD, chosen shape | the SD of Körner 2012's 6.4 ± 0.7 °C |
| herbs and shrubs need a season of 45 days | `SuccessionConstants.LOW_SEASON_DAYS` (products P25b) | chosen | Körner 2012 gives 45 days for herbs to complete a seasonal life cycle; shrubs take the same value (flag) |
| `speed.succession` 10, world scope | `Settings.SPEED_SUCCESSION` (products P25b) | calibration | D38; owner decision P25.2 (pending review) |
| succession engine share 0.05 of the world slice; loaded chunks queued again every 1200 steps; distance margin at most 24 blocks; chamfer distance (within 8 %) | `SuccessionWorld.SHARE`, `SWEEP_STEPS`, `MAX_MARGIN` (products P25c) | performance | cover moves over years, so a minute between sweeps is never seen |
| ground the ledger never touched counts as standing vegetation, water and bare rock included | `SuccessionWorld` distance grid (products P25c) | flag | the ledger knows only the ground it booked |
| microsite numbers from one fixed seed | `SuccessionWorld.SEED` (products P25c) | flag | the host gives the core no world seed |
| shrubs: a tree feature with a trunk of at most 1 block or a bush block the biome scatters (Fabric); a biome-to-tree-type and bush mapping (Paper); a host that grows nothing still books the stage | `FabricPlants`, `TyphonPlants` (products P25d) | presentation, flag | the biome's own vegetation, not a scan for surviving logs (owner decision P25.6, pending review) |
| `punishing.bombs.playerOdds` 0.1, volcano scope, 0 to 3; 0 while `punishing.enabled` is off | `Settings.PUNISHING_BOMBS_PLAYER_ODDS`, `Vent.odds` (products P27a, P27b) | gameplay, not physics | owner rule of 2026-12-11: a slight lean, at most 1.1× the natural hits on a player in the open. The PDC and collapse odds (P17c, P23) are to take the same default |
| bomb tilt: a player in the open owes λ·(1 + k)/E[w], every other target λ/E[w], E[w] = 1 + k·P_S per launch and size, P_S capped at 1 | `BombField.tilt`, `BombField.owe` (products P27b) | gameplay, not physics | the exact rate form of p·w/E[w] in the event tier, which draws no single bombs; deposits never change; k = 0 bit-identical |
| eligible: survival or adventure, not flying or gliding, alive, past the respawn grace | `TyphonBombHits.able`, `FabricBombHits.eligible` (products P27a) | gameplay | spares players who cannot dodge or have just died (no spawn-kill loop) |
| `punishing.targets.respawnGraceSeconds` 60, real seconds on the wall clock, 0 to 600 | `Settings.PUNISHING_RESPAWN_GRACE` (products P27a) | gameplay, not physics | punishing-hazards.md; real seconds because the grace is for the player, not the volcano |
| rock picks: bombs (scoria, red scoria) below 57 wt% SiO2 nether quartz ore 1e-4; from 70 wt% amethyst 0.10, nether quartz ore 0.09, quartz block 0.01; none between | `RockPicks.BOMB_*` (products P27c) | gameplay, not physics | the v0 shares of `VolcanoComposition.getBombRock` (removed in 5045c48f), its silicate level × 100 as wt%; netherrack dropped (P27 owner decision 5, pending review); `reward.rockPicks`, off by default |
| rock picks: lava rock crying obsidian 0.10 of obsidian; quartz block 0.01 in dacite, andesite or rhyolite from 65 wt%, 0.02 from 69 wt%; amethyst 0.05 from 77 wt% | `RockPicks.LAVA_*` (products P27c) | gameplay, not physics | the v0 shares of `getExtrusiveRock`, rounded where v0 ramped them; basaltic lava and the floor block a flow turns to lava rock are never picked |
| the picks read back as themselves, with the row of the rock they stand in (amethyst, quartz and nether quartz ore: rhyolite; crying obsidian: obsidian) | `RockTable`, `Palette` (products P27c) | flag | a pick is a reward block, not rock of its own; one hash stream per block, `RockPicks.SEED` (the host gives the core no world seed) |
| geodes: written once the shell's deepest block has cooled below 60 °C; the millions of years real geodes take to fill are skipped | `Geodes.FILL_C` (products P27d) | sourced bound; the skipped fill time is gameplay | Arduin-Rode et al. 2025, Table 2: fill at 15–60 °C from meteoric groundwater, 90–65 Ma celadonite in ~135 Ma basalt; `reward.geodes`, off by default |
| geodes: only in basalt to andesite (under 63 wt% SiO2), in a flow at least `reward.geodeMinFlowM` thick (5 m) | `Geodes.lavaFroze` (products P27d) | sourced position, gameplay minimum | Arduin-Rode et al. 2025: hosts are basalt and basaltic andesite; mineralised levels 5–9 m thick in the upper part of flows up to 60 m |
| geode centre in the upper half of the flow's blocks, a block of rock over the shell; a flow needs 2r + 3 blocks | `Geodes.lavaFroze` (products P27d) | presentation | the plan's upper third cannot hold a 1-block shell with its cover in a 5-block flow; Arduin-Rode give "upper levels" only |
| geode sites 1e-3 per m² of a qualifying flow, one `StateHash` number per column | `Geodes.PER_M2`, `Geodes.SEED` (products P27d) | gameplay, presentation | Arduin-Rode report strong lateral variation and no density |
| geode shells of radius 1 or 2 blocks: hollow, amethyst lining, calcite rim, in the host rock; 0.083 of the lining budding amethyst | `Geodes.Shell`, `Geodes.BUDDING_SHARE` (products P27d) | presentation | owner decision 6 of P27 (pending review); the budding share is the vanilla amethyst geode's; smooth basalt left out (it reads back as basalt, the host rock is the outer layer) |
| geode cooling: a slab whose base passes no heat, top at the air, the series solution read at the shell's deepest block | `Geodes.coolingS` (products P27d) | derived, verify | our separation-of-variables solution of the conduction equation the ledger uses (Turcotte and Schubert 2002, ch. 4); to check against Carslaw and Jaeger 1959, §3.3. The base as warm as the flow is the ledger's own flag; an 8 m basalt flow cools at its base in about a year |
| calcite and budding amethyst take the crust's rock row | `RockTable` (products P27d) | flag | both read back as ROCK before they had kinds, so the fields see what they saw before |
| choice tilt: exact rejection over the candidates physics yields at one re-test, w = 1 + k·T, T = 1 where an eligible player stands within the candidate's reach | `reward.Tilt.pick` (products P27e) | gameplay, not physics | the same rule as the bomb tilt (P27b); with k = 0, one candidate, or all or none leaning, the natural draw by the caller's weights |
| choice tilt gives up after 64 tries and takes the natural draw | `Tilt.MAX_TRIES` (products P27e) | flag | each try keeps a draw with chance ≥ 1/(1 + k); at k ≤ 3 the fall-back is under 1e-8 |
| T reads the player's eligibility only, not `sheltered` | `BombTargets.eligibleWithin` (products P27e) | flag | a roof stops a bomb, not a flow or an avalanche |
| dome plug friction μ₀ 0.5, rate dependence c −1.71e-4, u_ref 6.667e-6 m/s | `DomePlug.STATIC_FRICTION`, `RATE_DEPENDENCE`, `REFERENCE_SPEED_M_PER_S` (products P17a) | sourced baseline | Iverson 2008 (USGS PP 1750 ch. 21, read) Table 4 and his D = −2 baseline of figs. 13–14, which matches the Mount St Helens drumbeats; one vent's values for all |
| the conduit's compliance α₂ = 1/G, a cylindrical hole in plane strain | `DomePlug.form` (products P17a) | physical relation | the plan's 1e-9 /Pa replaced: Iverson gives ≤ 1e-9 for fractured rock; 1/G of the setting is 1e-10 at 10 GPa |
| a plug forms where the vent's unfragmented melt, degassed to its residual water, holds crystals of at least `Magma.MAX_PACKING` 0.6; crystals the larger of the phenocrysts and the equilibrium 1 − melt fraction | `DomePlug.jams`, `degassedCrystals` (products P17a) | physical criterion, equilibrium flag | Voight et al. 1999 (read): degassing and microlites, not cooling, make the plug; equilibrium is the slow-ascent limit. 0.6 is near Costa's φ* 0.592 |
| the plug's base at the depth of the rock's weight at the pressure where equilibrium degassing reaches the jam; λ = (ρ_c/ρ_r − 1)/μ₀ from the static balance there | `DomePlug.form` (products P17a) | flag | Iverson: the conduit's magma is near the rock's pressure. Gives about 60–160 m for 0.5–2 wt % dacite at 870 °C; Voight 1999 about 400 m, Iverson about 500 m |
| the magma under the plug holds the free gas the flow kept to the vent, as steam at the base's pressure | `DomePlug.form` (products P17a) | flag, upper bound | part of that gas is still dissolved at the base |
| all the flow that reaches the plug solidifies onto it (B = Q); its top leaves at the vent into the lava field, so its in-conduit mass changes by ρB − ρ_r A u | `Plumbing.plug`, `DomePlug` (products P17a) | flag | the plan had E = 0 until P17c, which would put the dome's weight on the plug twice: the lava field holds it as the pile over the vent |
| a drumbeat's moment G A_margin s over the rigid plug's whole margin | `DomePlug.lastMomentNm` (products P17a) | upper bound | the definition of the moment; Iverson's baseline gives Mw 2.8, the record Md ≤ 2 |
| at most 8 drumbeats told per conduit and step, every slip booked | `Plumbing.DRUMBEATS_TOLD_PER_STEP` (products P17a) | presentation | owner question P17.6 (pending review) |
| slip steps t₀/200, 60 bisections, limit cycle when two cycles agree to 1e-6 or after 32, batches change m and V by at most 1e-3, steady slide within 1e-4 over a t₀ | `DomePlug` (products P17a) | numerical | the baseline's period, slip and drop within a part in a thousand; batched cycles within 1e-4 of stepped ones over 1000 cycles |
| a plug fails where the pressure under it reaches σ_t + ρ_r g h before its static limit; σ_t is the rock mass's tensile strength of the kind its magma sets as | `DomePlug.failureLimitPa`, `Plumbing.plug` (products P17b) | physical criterion, flag | Voight et al. 1999 (read): the 3–8 MPa threshold near the 4 MPa of intact andesite. The rock mass's 0.62 MPa (andesite) is used, cold; a hot plug's strength is not known |
| a plug that forms over its failure limit fails at once, at the pressure it formed at | `DomePlug.stickUntilSlip` (products P17b) | follows from the static limit at formation (P17a) | at Soufrière Hills inputs that is ρ_c g h, about 7 MPa for a 270 m plug |
| the failure unloads every level of the column under it by the same Δp = p_fail | `Vulcanian.of` (products P17b) | flag | a quasi-static unload of a stiff column; the decompression wave's own decay is not modelled |
| magma of porosity φ breaks up under Δp ≥ σ_m/φ, σ_m 0.995 MPa | `Vulcanian.FRAGMENTATION_STRENGTH_PA` (products P17b) | sourced fit | Spieler et al. 2004 (read) eq. 4 and Table 2, 32 rock samples, ± about 0.25 MPa by porosity choice; fitted at 850 °C and 1–100 GPa/s decompression |
| the column's porosity from the gas the flow kept, ideal and isothermal, the dissolved water not let out | `Vulcanian.of` (products P17b) | flag | Diller et al. 2006 (read) Model B: the explosions broke up > 20 % porous magma under the plug |
| the plug's vesicles hold gas at the pressure under it | `Vulcanian.of` (products P17b) | flag | connected to the magma's |
| launch: a shock tube driven by the dusty gas of all that is thrown out (gas constant n R, heat-capacity ratio from the gas and the clasts); blocks dragged from rest over the plug's height | `Vulcanian.of`, `Launcher.shockTubeSpeed`, `Launcher.gasDragLaunch` (products P17b) | flag | Woods 1995's pseudo-gas; the solids keep pace with the gas. 79–180 m/s at 7–27 MPa, Voight's 180 m/s ballistics bound 27 MPa |
| an explosion lasts its mass over the choked flux of the dusty gas, P_b e^(−1/2)/√(n_mix R T) over the conduit's area | `Vulcanian.of` (products P17b) | flag | the γ → 1 limit of choked flow; one rate, no decay. Gives about 1e8 kg/s for 10–20 s, above the 1e5–1e7 of the observed means over minutes |
| an explosion's energy Δp A h plus the gas's isothermal expansion to the air | `Vulcanian.of` (products P17b) | upper bound | for the crater (`ExplosionCrater.blast` at the plug's base) |
| an explosion longer than a step is put in that step | `Plumbing.explode` (products P17b) | flag | explosions last seconds; steps are a tick's `scale.time` |
| the flow refills what an explosion threw out before anything reaches the vent or a plug forms again | `ConduitState.refillKg`, `Plumbing.plug` (products P17b) | physical balance | Voight et al. 1999: each 11.5 h cycle at 5–8 m³/s brought up the conduit's top few hundred metres. Gives 10–16 h at 8–5 m³/s with Soufrière Hills inputs |
| a dome's collapse: Voight & Elsworth's sector block on a planar basal plane, F_s = [Σ c A + Σ (W cos α − δ W sin α − P) tan φ] / [W (sin α + δ cos α) + (F₁ + F₂) sin(ξ/2)], F_s ≤ 1 fails | `DomeCollapse.plane` (products P17c) | sourced form | Voight & Elsworth 2000 (read); their (4π F*_m/ξ) sin(ξ/2) is the same for W, A, P taken over the whole ring |
| the normal force under each column is not let below 0 | `DomeCollapse.plane` (products P17c) | flag | the paper's sum lets the gas lift part of the base off and count it as negative friction |
| sector angle ξ 90°, 8 bisectors, planes 6–84° by 2° | `DomeCollapse.SECTOR_RAD`, `SECTORS`, `ALPHA_*` (products P17c) | flag (ξ), numerical (the rest) | the paper gives no ξ. Their dome (b 200 m, a 15 m) gives F_s 1.18 unpressurised (theirs about 1.47), 1.09 at 5 MPa, 0.99 at 10 MPa on a plane at 36° |
| hot core c 0.5 MPa, φ 25°; carapace (the lava field's crust) c 0, φ 60° | `DomeCollapse.CORE_*`, `CARAPACE_*` (products P17c) | sourced assumption, flag | Voight & Elsworth's own values; hot dome lava's strength was not measured. The rock table's Hoek–Brown cohesion of intact-rock kinds is several MPa and would hold any dome |
| the gas: the pressure under the plug (0 without one) in a hemispherical cavity of the conduit's radius, diffusing into a shell out to the pile's equivalent hemisphere radius, p = 0 there | `CarapaceGas` (products P17c) | flag | Voight & Elsworth's cavity of 5–12 MPa, from vent-opening ballistics. Exact shell solution (images early, Fourier late); near the cavity and early it is their (a/r) erfc |
| κ = k E/μ with k 0.1 mD and E 10 GPa, μ the conduit's gas viscosity | `DomeCollapse.DOME_PERMEABILITY_M2`, `DOME_MODULUS_PA` (products P17c) | sourced, flag | Voight & Elsworth's numbers; gives about 3e3 m²/day at 3e-5 Pa s, inside their 1e2–1e4. Not `conduit.permeability`, which is the rising foam's |
| a gas history of at most 16 pressure changes, changes under 1 % (or 1 kPa) joined to the last, the two oldest merged into the later | `CarapaceGas.MAX_STEPS`, `STEP_SHARE` (products P17c) | numerical | the merged step diffuses a little less than it did |
| shaking: the plug's largest slip acceleration, as 1/r from the plug's margin to the block's centre, only in the step of the slip | `DomeCollapse.delta`, `DomePlug.lastPeakAccelMPerS2` (products P17c) | flag | geometric spreading of body waves; no attenuation law read. Iverson's baseline drumbeats peak at 1.8e-3 m/s², about 2e-4 g at the margin: they do not bring a dome down. Other quakes do not shake the dome yet |
| a dome is lava standing a block or more over a vent whose last exit was unfragmented and at least `VISCOUS_MAGMA_PA_S`, or over a plug | `DomeCollapse.step` (products P17c) | the classifier's dome rule | basalt ponds are not looked at |
| looked at again where the height at the vent or the gas at a third and two thirds of the way through moved by 1 % (10 kPa at least), or the plug slipped | `DomeCollapse.WAKE_SHARE`, `WAKE_MIN_PA` (products P17c) | numerical | after a collapse it is looked at again |
| the snapshot: at most 65 × 65 columns over the pile, widened while lava a block thick stands at its edge, to 512 blocks | `DomeCollapse.GRID`, `MAX_REACH_BLOCKS` (products P17c) | numerical | |
| of each column of a failing block, the part within the crust is talus, the rest the hot core | `DomeCollapse.Sweep.removeRow` (products P17c) | design choice, flag | the plan's "hot threshold" is the lava field's crust: frozen rock is ground, not taken |
| talus: the dome's own kind, a wedge at 35° over the sector's arc beyond the toe, linear to 0 at its foot, the removed volume booked (no bulking), at the carapace's mean temperature (half the solidus plus the air) | `DomeCollapse.Sweep.talus` (products P17c) | flag | the angle is `AshDeposits.REPOSE_DRY_DEG` (Osman et al. 2023, for tephra) |
| the hot core enters the dense layer at the toe with what is left of its fall to the toe after the plane's friction, H (1 − tan φ/tan α), over the time it slides down the plane | `DomeCollapse.Sweep.book`, `Pdc.collapse` (products P17c) | flag | a Coulomb block on the plane; no sizes known, all lapilli |
| a sweep's state is not saved | `DomeCollapse` (products P17c) | flag | a dome is looked at again after a load |
| the air blast: Kingery & Bulmash's hemispherical TNT surface burst in Swisdak 1994's simplified fits, sea level, no altitude correction | `BlastWave` (products P17d) | sourced, flag (sea level) | Swisdak 1994 (read); his Table 3 to 1 %. Sachs scaling for altitude **verify** |
| W = E / 4.184 MJ/kg TNT, the whole energy released at once at the vent | `BlastWave.tntKg` (products P17d) | flag | a volcanic blast releases its gas over the explosion's duration and is no point charge |
| fits not extrapolated: no blast past Z 198.5; past Z 40 the reflection is Glasstone's weak-shock law 2p (7P₀ + 4p)/(7P₀ + p) and the front runs at 340.3 m/s; no impulse past Z 158.7; inside Z 0.2 the values at 0.2 | `BlastWave` (products P17d) | sourced, flag (inside 0.2) | Glasstone & Dolan 1977 eq. 3.56.2 (read) meets the fit within 0.5 % at Z 40 |
| wind and dynamic pressure behind the front: Rankine–Hugoniot for air, γ 1.4 | `BlastWave.windMPerS`, `dynamicPa` (products P17d) | sourced | Glasstone & Dolan 1977 § 3.55, Table 3.07 to 1 % |
| a Vulcanian's air blast: its gas expanding adiabatically from the pressure under the plug to the air with the dusty gas's heat-capacity ratio; the plug's lift not in it | `Vulcanian.blastJ` (products P17d) | flag | between the steam's own adiabatic work and the isothermal bound; 1.4e12 J at the Soufrière Hills test plug |
| a buried blast's share in the air: 1 % e^(−(d̄ − 4e-3)/6.47e-4), at most 1, none from the contained limit 8e-3 | `BlastWave.airShare` (products P17d) | sourced fit, flag past 5e-3 | Sonder et al. 2022 (read): about 1 % at 4e-3, 5.5–7.5 % at 2.75e-3 (6.9 % here); their data reach 5e-3 |
| one air blast per band of a vent's phreatomagmatic explosions and step | `Plumbing.fire` (products P17d) | flag | the band's other explosions of the step are the same blast again |
| harm by the effective overpressure p + q (a body broadside in the open), lethality 40 / 62 / 92 psi read on straight lines; eardrum and lung damage not harm | `BlastHarm.direct` (products P17d) | sourced, flag (lines, long pulses) | Glasstone & Dolan 1977 § 12.32, Table 12.38 (read); their criteria are for pulses of 0.1 s or more, so short blasts are taken as harmful as long ones |
| the push: the wind's drag, Cd A/m × the incident impulse × q/p, at most the peak wind; the PDC body (Cd 1.2, 0.7 m², 70 kg) | `BlastHarm.pushMPerS` (products P17d) | flag | Glasstone § 12.41–12.44: drag by the blast wind; the wind's pulse is taken with the overpressure's shape |
| thrown against something hard: Table 12.49 total-body impact, 21 / 54 / 138 ft/s on straight lines, at the push's speed, where a full block stands one step along the push beside the body | `BlastHarm.impact`, hosts' `blocked` (products P17d) | sourced, flag (one step) | Glasstone & Dolan 1977 (read) |
| a face toward the burst (along the larger horizontal step) takes the reflected overpressure, any other shown face the side-on, against `Walls.breakPa` at 20 °C | `BlastHarm.breaks`, `Blasts.column` (products P17d) | flag | Glasstone Table 5.145: panels not facing need twice the side-on; oblique incidence is taken as head on |
| what a blast breaks is not booked into the deposits; effects at once, the arrival time kept for sound; no terrain shadow | `Blasts` (products P17d) | flag | |
| at most 64 blasts kept for the hosts; bodies within 32 blocks of a player | `Blasts.MAX_TOLD`, hosts' `REACH` (products P17d) | numerical, flag | as the density currents' look |
| a conduit's wall collapses where the magma's pressure is under P_collapse: Kirsch's stresses at the wall (σθ = 3σH − σh − P, σr = P, σz = σv + 2ν(σH − σh)) on the Mogi–Coulomb envelope, effective stresses | `WallStability.collapsePa` (products P17e) | sourced form, **verify** | Aravena et al. 2018 Table S7 (read, with the paper), after Al-Ajmi & Zimmerman 2006 (not read). The table heads it "P ≥ P_collapse"; it is the least pressure that holds the wall. Case 3's root has 12(G² − b′AG), not the printed + b′AG: solving the criterion gives −, and the test checks all three cases on the envelope |
| instability index max(P_collapse − P) over 256 even depths of the conduit | `WallStability.index`, `SAMPLES` (products P17e) | sourced form; numerical (the depths) | their eq. 1 |
| critical radius by doubling the radius at most 10 times, then bisecting to 1 %, the feed's overpressure held | `WallStability.criticalRadiusM`, `WIDEN_STEPS`, `RADIUS_TOLERANCE` (products P17e) | numerical | they fit a second-order curve through their runs; a search that stops at a change of flow regime can return kilometres |
| the wall check is not wired into the run | (products P17e) | flag | Typhon's fragmented column is not choked and weighs (1 − φf) ρ g, so the index rises with the radius, the opposite of theirs; see products P17e |
| lahar stress: O'Brien et al. 1993 eq. 9, Manning n 0.05, K 24, η = 0.000602 poise e^(22.5 C_v), τ_y = 1.75 dyn/cm² e^(17.475 C_v) | `LaharLayer.Rheology.DEFAULT` (products P26a) | sourced form; constants flag, **verify** | Shrestha et al. 2011 (read), La Conchita; the library is O'Brien & Julien 1988 (not read) |
| lahar bed erosion: 1e-6 m of bed a second per Pa of bed shear over 1 Pa; the bed's pores dry | `LaharLayer.Erosion.DEFAULT` (products P26a) | flag | owner decision 8; Iverson et al. 2011 requested |
| packing 0.6: deposits written at it, the fullest a flow carries, infiltration only above it | `LaharLayer.PACKING` (products P26a) | flag | random loose packing |
| flow classes by C_v: streamflow below 0.2, hyperconcentrated below 0.5, debris flow above; named after the run only | `LaharLayer.FlowClass` (products P26a) | **verify** | Pierson & Costa 1987 (not read) |
| a face is a wall for a cell whose surface lies below the other's ground; the upper cell spills with its own velocity | `LaharLayer.Faces` (products P26a) | numerical | DenseLayer's ground-slope source kept cells beside cliffs flowing |
| a closed lahar is at rest when its depths change nowhere faster than 1e-6 m/s over two steps | `LaharLayer.SETTLED_M_PER_S` (products P26a) | numerical | mud swapping in a dip narrower than a cell |
| a closed lahar that keeps more than half of what its friction took over a gravity wave's crossing time is set at rest | `LaharLayer.PUMPED_SHARE` (products P26a) | numerical, flag | a pool circulation the first-order scheme drives beside walls |
| LAHARZ test band: B within a factor of 4 of 200 V^(2/3) | `LaharLayerTest` (products P26a) | flag, **verify** | Schilling 1998 (read); the scatter of Iverson et al. 1998 is not read; runs give 0.32–0.58 |
| Rudd Creek test ground: a 15 % canyon 600 m long onto a 6 % fan | `LaharLayerTest` (products P26a) | flag | stand-in for O'Brien et al. 1993's fan |
| thunderstorm rain 16 mm/h at downfall 1 (`water.stormRain`), once the rain is full; every vanilla thunderstorm taken as that storm; plain rain keeps the yearly mean | `Atmosphere.rainPerDownfall` (products P26b) | flag, setting | Collins & Dunne 2019 (read), Table I: 2-year 1-hour storm at Mount St. Helens |
| fresh fine ash takes in 3.5 mm/h, rising to 17 mm/h as 1 − e^(−t/6.2 yr); only ASH seals | `SurfaceInfiltration` (products P26b) | flag: form chosen, points measured | Collins & Dunne 2019 (read): 2–5, 4–7, 9–25 mm/h in 1980, 1981, 2000 |
| recharge capped by the surface capacity, read when a cell's recharge is worked out, not as the surface ages | `Groundwater.recharge` (products P26b) | flag | |
| a square remembers fine tephra at least 10 cm thick on land | `Lahars.MIN_BED_M` (products P26b) | work bound, flag | Thouret et al. 2007 (read): no lahars from tephra under 10 cm at Ruiz |
| a remembered square is forgotten three recovery times (about 19 years) after its last fine tephra; the squares are not saved | `Lahars.FORGET_S`, `Lahars.tiles` (products P26b) | work bound, flag | |
| a rain spell closes after 1 h; spells that wait merge into one continuous spell | `Lahars.SPELL_S` (products P26b) | flag | the storm is a 1-hour intensity |
| a solve covers its squares with 128 blocks around them, at most 256 cells a side; follows the flow 1 h after the rain; one solve at a time per world | `Lahars.MARGIN_BLOCKS`, `MAX_CELLS`, `MAX_FLOW_S` (products P26b) | work bound, flag | |
| rain uniform over a square but for the downfall; the flow loses water only where the ground has capacity left over the rain, also after the rain; ground of unknown capacity takes all its rain and none of the run-on | `Lahars` snapshot (products P26b) | flag | |
| lahar deposit: the square's fine bed share as ash, the rest DEBRIS, at the bed's mean silica and the air's temperature; erosion split over a cell's columns by their loose bed | `Lahars.bookCell` (products P26b) | flag | |
| a water cell at sea level is the sea | `Lahars.sea` (products P26b) | flag | |
| a moving dense current melts 1.0 kg m⁻² s⁻¹ (1 mm/s of water) of the snow and ice under it, as far as its heat above 0 °C goes; read as water | `DenseLayer.CONTACT_MELT_KG_PER_M2S` (products P26c) | flag | Thouret et al. 2007 (read): 0.5–1.6 mm/s at Ruiz, 0.3–0.9 mm/s in the lab analogue |
| only the dense layer melts; the surge rises at the phase's temperature, so the cooling of what rises is counted twice | `DenseLayer` (products P26c) | flag | the surges covered at least 17 km² of the Ruiz cap |
| snow and ice to melt from the air's temperature over the cell; latent heat 3.34e5 J/kg, ice 2100 J/kg/K | `Pdc.meltJPerKg` (products P26c) | standard values | |
| a column counts at most 8 frozen blocks from its floor down; SNOW at 550 kg/m³, ICE at 917 | `Pdc.MAX_FROZEN_BLOCKS`, `FIRN_DENSITY`, `ICE_DENSITY` (products P26c) | work bound, flag | owner decision 11; Ruiz firn 560 kg/m³ (Thouret et al. 2007) |
| melted blocks: the melt over the column's mean block, rounded to the nearest; none where the ledger has deposits on the column | `Pdc.melted` (products P26c) | flag | |
| Ruiz test band: meltwater within a factor of 3 below 22–43e6 m³ | `PdcMeltTest` (products P26c) | flag | runs give 8.5e6 m³ over 20 min, 1.2e7 over 90 |
| a melt is solved over one square of 256 cells around its water's centre; meltwater outside it is lost | `Lahars.meltSquare` (products P26c) | work bound, flag | |
| a column counts at most 1024 snow and ice blocks from its floor down; the counts are not saved | `Glacier.MAX_BLOCKS` (products P26d) | work bound, flag | 1 km at 1 m a block |
| a subglacial vault's footprint is π H², H the ice over the vent when it first erupts there | `Plumbing.subglacial` (products P26d) | flag, **verify** | Gudmundsson et al. 2004 (not read) |
| the vault's water stands over the vent as a half sphere of its volume: its head is (3V / 2π)^{1/3} | `Plumbing.vaultHeadM` (products P26d) | flag, **verify** | |
| the vault's water counts to two significant figures as surroundings | `Plumbing.quantised` (products P26d) | numerical | |
| heat to the vault ṁ C_m (T_m − T_e); a dry vault's T_e is the mix of most work at the overburden with water at 0 °C | `Plumbing.subglacial`, `contactK` (products P26d) | flag | Gjálp 1996: 50–60 % (Gudmundsson et al. 2004, abstract only); runs give 98 % |
| steam that left the column takes its enthalpy over water at 0 °C, saturated at the air's pressure; by the vault's share of the inflow | `Plumbing.steamJPerKg` (products P26d) | flag | |
| ice melts at the air's temperature, at most 0 °C | `Glacier.iceC` (products P26d) | flag | temperate glaciers are at 0 °C |
| the cauldron sinks by the melted volume as ice, from the top, vent column first then ring by ring; no ice flow into the void; owed ice with no ice over the footprint counts as melted beyond it | `Plumbing.sinkCauldron` (products P26d) | flag | |
| at most 1024 blocks sunk and 4096 columns looked at per step | `Plumbing.MAX_SINKS`, `MAX_LOOKS` (products P26d) | performance, flag | |
| the conduit's length runs to the top of the ice, which counts as rock; the products are laid as on any vent, so the melt's heat is also in them | `Plumbing.underIce` (products P26d) | flag | |
| the channel's friction F₁ 530 kg m^-8/3 (Manning 0.1), creep closure K₀ 5e-24 Pa⁻³ s⁻¹, Glen's n 3 | `Jokulhlaup.F1`, `K0`, `GLEN_N` (products P26e) | flag | Ng & Björnsson 2003 (read): their Grímsvötn fit |
| a flood starts only when the seal floats (N = 0); no leak below flotation | `Jokulhlaup.Lake.step` (products P26e) | owner decision 5 of P26 | Björnsson 2010 (read); Grímsvötn's start at N ≈ 6 bar (Fowler 1999, not read) is left out |
| the channel starts at the lake's inflow, at least 1e-3 m³/s | `Jokulhlaup.MIN_Q` (products P26e) | numerical, flag | Ng & Björnsson take the inflow |
| the channel does not close above flotation (N < 0 counts as 0) | `Jokulhlaup.Channel.dq` (products P26e) | flag | the creep law fails for N < 0 (Ng & Björnsson) |
| Ψ is (Φ_seal − Φ_margin) over the way's length, down the priority-flood's way from the seal to the first bed with no snow or ice | `Jokulhlaup.basin` (products P26e) | flag | Ng & Björnsson average Ψ over the seal's ice and the bed's drop to the snout |
| the lake's hypsometry is that of the closed low of Shreve's head, cell by cell | `Jokulhlaup.Cells` (products P26e) | flag | not a power-law fit |
| a lake's grid is 128 cells of 4 blocks around the vent, each read at its middle column; a cell not read yet is a way out at the lowest bed known; the shape is read again every hour while it holds water and does not flood | `Jokulhlaups.GRID`, `GEOMETRY_S`, `basin` (products P26e) | work bound, flag | 512 blocks |
| a lake held by bare ground at its seal runs over at once above its spill level | `Jokulhlaups.step` (products P26e) | flag | |
| the flood is handed to the lahars at the margin in pieces of 60 s, every hour of flood and at its end, each a lahar of its own; the lakes and vaults followed are not saved | `Jokulhlaups.CHUNK_S`, `hand` (products P26e) | numerical, flag | |
| ponded water stays as lakes per 4-block cell and stands at the start of the next flow over it; between flows it goes into the ground at the cells' mean capacity; nothing evaporates; not saved, not written as blocks yet | `Lakes`, `Lahars.snapshot` (products P26e) | flag | owner decision 6 of P26: blocks in P26f |
| the ground follows the erosion within a solve: a cell is lowered by the bed taken up | `LaharLayer.solve` (products P26e) | physics | replaces P26a's flag |
| a lahar's passage over a cell: from its arrival to the last time it was 10 cm thick, at its peak thickness throughout; the push uses the velocity and C_v at its peak dynamic pressure | `FieldView.Mudflow`, `Lahars.pass` (products P26f) | flag | |
| the flow pushes a body by ½ ρ_m u² Cd A on its part under the mud; Cd 1.2, A 0.7 m², 70 kg as `PdcHarm`; no buoyancy, no grip of the feet; at most the flow's speed a look | `LaharHarm` (products P26f) | flag | |
| a slab or stair floor keeps out 0.3 m of flow | `LaharHarm.RAISED_FLOOR_M` (products P26f) | sourced value; the slab as that floor is a game choice | Rabaul code, Blong 2000, as Spence et al. 2005 (read) quote it |
| under the mud over 0.9 of its height a body holds its breath 15 s, then loses a tenth of its full health a second | `LaharHarm.BREATH_S`, `DROWN_SHARE_PER_S` (products P26f) | flag: vanilla's air and drowning | |
| a lahar is drawn as one mud block display per 4-block cell, as high as its peak thickness, at least a pixel; at most `display.laharCells` at once; sent to players with the mod too | `LaharDisplay` (products P26f) | presentation, setting | |
| at most 256 products events wait for a host; older ones go | `WorldRuntime.MAX_PRODUCT_EVENTS` (products P26f) | work bound | |
| Hoek–Brown disturbance D = 0 for natural flanks | `RockTable.FLANK_DISTURBANCE` (products P22a) | choice, flag | Hoek et al. 2002 table 1: 0 for undisturbed rock, 0.7–1 for blasted and unloaded pit slopes. Broken flank ground takes the failed cells' residual strength instead (Reid et al. 2010). Owner question 7 of P22, pending review |
| flank strength: Hoek et al. 2002's equivalent c', φ' over σ'3 from 0 to σ'3max = 0.72 σ'cm (σ'cm / γH)^−0.91, H the edifice's relief, not each trial mass's | `RockTable.hoekBrownSlope`, `slopeStrength` (products P22a, P22b) | published fit; H a shortcut, flag | eq. 19 is their fit to Bishop circular slope analyses (read). Fresh basalt over 1 km gives about 49° and 9 MPa, against Reid et al. 2001's 40° and 500 kPa for fresh edifice rock. Not the stress test's cohesion with μ 0.6 (owner question 1 of P22, pending review) |
| flank ground with no Hoek–Brown row (loose kinds) and voids: c = 0, tan φ = `stress.residualFriction` | `FlankInputs` (products P22b, P22c) | closure, flag | the setting's 0.5 is 26.6°, just under Reid et al. 2010's 27–29° |
| alteration a: c × (1 − 0.4 a), tan φ × (1 − 0.366 a), unit weight × (1 − 0.125 a), a line between Reid et al. 2001's fresh (40°, 500 kPa, 24 kN/m³) and highly altered (28°, 300 kPa, 21 kN/m³) classes, as shares of the Hoek–Brown fresh value | `FlankInputs.ALTERED_TAN_SHARE`, `ALTERED_COHESION_SHARE`, `ALTERED_WEIGHT_SHARE` (products P22c) | interpolation, flag | their lightly altered class (35°, 400 kPa) is the line's middle within 0.6°; Reid et al. 2010: alteration takes 30–65 % off the frictional strength. Disagrees with `Seismicity.weakness` (c and T to zero, the S8 row above), left unchanged: owner question 2 of P22, pending review |
| a flank level whose band holds a failed stress cell: c = 0, tan φ at most `stress.residualFriction` | `FlankInputs` (products P22c) | published range, setting | Reid et al. 2010 (read): 35° with cohesion to 27–29° without, after large shear strain |
| a molten share m of a flank level takes that share of c and tan φ | `FlankInputs` (products P22c) | closure, flag | a melt holds no shear stress; partly molten rock's strength not read |
| trial masses of at least 200 active columns; columns twice as wide each level, masses 200 to 800 of a level's columns; the largest the footprint's area | `FlankSearch.MIN_COLUMNS`, `LEVEL_SPAN` (products P22b) | published accuracy, flag | Scoops3D sec. 5.3.4: F within 1 %, volume within 2 %. Cohesionless ground has no critical depth, so the smallest mass is set by the method, not by physics |
| the flank grid: the footprint plus 10 columns, at most 128 a side; the footprint from 16 rays, a ray ending where the ground rises by a tenth of its drop or at 2048 blocks, its base where 90 % of the drop is done | `FlankSnapshot.BUFFER`, `MAX_CELLS`, `RAYS`, `RISE_SHARE`, `MAX_REACH_BLOCKS` (products P22b) | work bound, choice, flag | the buffer is Scoops3D's margin around the area searched; it covers the toe the 90 % base misses (47 blocks for a toe at 52) |
| the lattice: coarse spacing 8 × the finest, halved until a side has 8 nodes; refinement stops when no column drops by more than 0.01 %, or at the finest spacing of 4 columns; radius step one column; nodes up to 2 × the level's largest mass radius above the ground | `FlankSearch.COARSE`, `MIN_COARSE_NODES`, `FOS_TOL`, `FINEST`, `RADIUS_STEP`, `HEIGHT_FACTOR` (products P22b) | numerical, cost bounds, flag | Scoops3D's multres, fostol and sparse start (sec. 3.2.2, 5.3.5, 5.3.6). On the dry cones a finest spacing of 2 moved F by under 0.6 % at about 4 × the cost; 3 radii of height by under 0.4 % |
| up to 10 separate masses of one sphere solved, largest first; a mass touching the grid's edge or ground of unknown height is dropped | `FlankSearch.MAX_MASSES` (products P22b) | published | Scoops3D sec. 3.2.1 |
| Bishop's iteration: tolerance 1e-4 on F, 10 iterations to a solution that does not converge monotonically, 25 to any; a base with m_α ≤ 0 or no convergence gives F 111 (not converged); F clipped at 100 | `Bishop3D.TOLERANCE`, `NON_MONOTONIC_ITERATIONS`, `MAX_ITERATIONS`, `TrialSurface.NOT_CONVERGED`, `F_MAX` (products P22a) | published defaults, flag | Scoops3D sec. 2.3.2 and 2.5 |
| a column with two corners inside the sphere on a diagonal is left out | `Bishop3D` (products P22a) | shortcut, flag | Scoops3D does not say what it does; rare on smooth ground |
| one unit weight per column, the top level's rock; no split at the water table | `FlankColumns`, `FlankInputs` (products P22a, P22c) | shortcut, flag | Scoops3D splits partly saturated and saturated weights |
| slip surfaces are spheres only; groups of 4 or more failed cells seed a node through Kåsa's least-squares sphere | `FlankSearch`, `FlankInputs.SEED_CELLS` (products P22c) | method limit, flag | Bishop needs a rotation axis; tabular and translational slides are out of scope |
| a flank column's profile: down to 2 × the edifice's relief, at most 32 levels, each at least a block; rock, alteration and magma read at a level's middle, damage over its band | `FlankInputs.PROFILE_RELIEFS`, `MAX_LEVELS` (products P22c) | cost bound, flag | below the profile the deepest level holds |
| a piezometric surface on wider columns is the mean of the covered columns that have one, where at least half do | `FlankColumns.coarsen` (products P22b) | flag | |
| a marked flank column counts as changed if its strength or weight changed at all, or its ground, water table or extra pore head moved by a block | `FlankSnapshot`, `FlankStability` (products P22c) | quantum | the block, as the deformation writer's |
| thermal pressurisation: grain compressibility β_s 1.6e-11 /Pa, grain expansion λ_s = λ_n 2.4e-5 /K; β_n = (β_d − β_s)/n − β_s, not below 0 | `ThermalPressure.GRAIN_COMPRESSIBILITY`, `GRAIN_EXPANSION` (products P22d) | chosen from a published range, flag | Rice 2006 sec. A1 (read): between mica and granite, three times granite's linear expansion; β_n from Rice's eq. A2 |
| excess pore pressure capped at the rock's vertical stress less the hydrostatic pressure (one density, the cell's), and kept above minus the hydrostatic pressure | `ThermalPressure` (products P22d) | published criterion, flag | Reid 2004: hydrofracture is very likely above the lithostatic stress |
| a Δp change under 0.1 bar is not told and runs no pass | `ThermalPressure.FLOOR_PA` (products P22d) | published | King, Stein & Lin 1994, as the stress test's floor |
| the pressure solve: tolerance 1e-10, at most 2000 iterations | `ThermalPressure.Solver` (products P22d) | numerical | |
| above 16.53 MPa and 623.15 K, where IF97's region 3 starts, water's properties are region 1's at 623.15 K | `ThermalPressure`, `Iapws97` (products P22d) | shortcut, flag | they do not jump there |
| the pressure field: cells a heat section high over the stress field's 512-block patch, no flow through the patch's sides and bottom, not saved (a restart drains it) | `ThermalPressure` (products P22d) | numerical, flag | |
| quake loading k_eq = 0.5 PGA/g not built | `Bishop3D` takes k_eq; nothing sets it (products P22e) | open | needs a ground-motion model and Hynes-Griffin & Franklin 1984 (GL-84-13, in the paper requests). Owner question 4 of P22, pending review |
| a volcano tells one `FlankFailure` when its critical F falls below 1, and another only after F has come back to 1; only the global critical surface fails | `FlankStability` (products P22e) | rule, flag | P23 taking the mass off is what raises F again |
| the `flank` inspect layer's bar and ramp are 1/F | `Inspector` (products P22e) | presentation | failing ground brightest |

## 3. Grids, stepping, budgets, threading

**Storage.** `Long2ObjectOpenHashMap<HeatSection>` keyed by `Keys.section`, a one-entry last-section
cache and six cached neighbour references per section (fixed up on allocate/free).

```java
final class HeatSection {
    final long key; final ScaleDomain domain;   // by domain id (1.2)
    float[] h;            // J/m³ per cell
    byte[]  mat;          // BlockKind ordinal; the generic crust (void above SurfaceModel.topY) until a bulk read verified it
    float[] peakC;        // null until something exceeded the aureole grade
    MagmaCells magma;     // null unless a cell holds intruded or melted material (S3)
    double lastStepS; byte rate; int heapSlot; boolean materialVerified;
}
```

At s = 2 a plain section is 256 cells, about 1.3 kB; with magma about 4 kB. A mature volcano
(1 km³ body, aureole, hydrothermal plume) is a few thousand sections: 5–15 MB. A section exists only
where a cell departs from the background by more than 1 K, holds magma or is touched by a source;
a boundary cell exceeding the tolerance allocates the neighbour, a fully relaxed section without
magma is freed. Water, gas, shallow and feature state use 2D patches of 64 × 64 column cells in
`Long2ObjectOpenHashMap<…Patch>`, allocated near active volcanoes only.

**The simulation does not need loaded chunks.** A section allocated under unloaded blocks uses the
generic crust material below `SurfaceModel.topY` and void above, and is flagged unverified; when it
is loaded it is queued for the observer, and the served read fills the real materials (blocks win;
the enthalpy correction of 1.2 applies). Nothing reads 4096 blocks in the chunk-load path: a player
flying over a mature volcano only sets flags, and the observer works them off inside its budget,
nearest viewer first. Only expression, observation and effects need loaded sections.

**Stepping.** Every engine keeps a binary heap of sections or patches by due time (the house
pattern of `LavaField`'s sleep heap). A section's own step is
`Δt = 0.25 × min(d²/κ_eff, d/|u|, boiling resupply time, 16 × the time for its fastest cell to change by 0.05 K)`
rounded down to a power-of-two multiple of the engine's base step (its rate class). A tick pops
what is due until the `StepBudget` is spent; what is left stays due (lag is reported; lag beyond
`maxLagS` is given up and counted in `EngineStats.skippedS`, never silently). Faces between two
sections are exchanged pairwise by the slower side when it steps, over its span, with the energy
moved applied to both cells at once: exactly conservative, and stable because a section's class
honours the limits of all its faces. Sections touched by a source or an intrusion are woken.

**Lazy catch-up.** A section that owes more than 8 of its own steps (its region had been dropped
from memory, or lag) and holds no magma and no source is caught up in closed form: its anomaly
against the background decays as `θ ← θ exp(−κ_eff π² Δt (1/Lx² + 1/Ly² + 1/Lz²))` over the
anomaly's extent, then it steps normally (flagged approximation, tested against stepped decay).
Sections with magma are never dropped from memory (`RegionLayer.keep`) and always step.

**Budgets.** One time budget per world and tick (`budget.tickMillis`) split by engine shares with
roll-over; one block budget per world and tick (`world.blockWrites`) in `BlockWriter`:

```java
public final class BlockWriter {
    public static final int LAVA = 0, MAGMA = 1, FEATURE = 2, ALTER = 3;          // classes
    public int allowance(int cls);                 // blocks this class may still queue this tick
    public void place(int cls, int x, int y, int z, BlockKind kind, byte mode);
    public void alter(int cls, int x, int y, int z, Alteration op);
    public void flush(int chunkX, int chunkZ, HostWorld world);   // called by WorldService.serve: one place() and one alter() per chunk
    public long written();
}
```

There is no parking. Every writer already knows what it has drawn (`shown` bits for magma, the
feature stage for features, the baked bit for alterations, the lava field's own sync state), so a
write for a section that is not open is simply not made; the cell is counted in
`EngineStats.cellsAwaitingLoad` and is queued again by the ordinary desired-against-shown
comparison when the section is observed. Nothing unbounded is held for unloaded chunks and nothing
goes stale. Each class has a guaranteed share of `world.blockWrites` — LAVA 40.625 %, MAGMA 15.625 %,
FEATURE 12.5 %, ALTER 12.5 %, DEPOSIT 12.5 %, MOVE 6.25 % (flagged, performance; DEPOSIT and MOVE added by the products stage) — and what a class leaves unused goes to the
others in class order, so a large eruption cannot starve chamber expression or features, and lava
gets everything when it is alone. `LavaField.sync` is rerouted through it (its own 500-block cap is
deleted), so there is one world-wide budget. Engines ask `allowance` before building writes. Per-tick work that is not heap-driven is limited to
plumbing ODEs (a few objects per volcano), dike tips, write draining and inspect sampling. Target
(reported by a benchmark, not asserted): 50 volcanoes ≤ 2 ms/tick, ≤ 64 MB of fields.

**Threading.** One writer per `WorldRuntime`, as now: every use of the simulation state is inside
`synchronized(runtime)` on Paper, and Fabric runs on the server thread. Three rules make this work
on Folia as well and keep the lock away from hot listeners:

1. *Simulation never touches the world.* `tick` runs on whatever thread the host uses (Folia: the
   global tick thread, which owns no chunk). Reads, writes, alterations and observations are queued
   per chunk and performed by `serve(chunkX, chunkZ)` on a thread that owns the chunk (1.1). On
   Paper and Fabric the same queue is drained in the same tick by `serveAll`.
2. *Listeners never take the lock.* Fluid flow, block form, ignite, bucket, creature spawn, item
   and entity scans ask `FieldView` (1.3): immutable snapshots swapped once per tick. Spawn and flow
   events are far too frequent to queue behind a heat step. Block changes are noted in the
   foundation's lock-free change queue, which the next tick drains.
3. *Viewers are snapshots.* `Host.viewers` returns positions, look targets and held tools captured
   on the players' own threads (Folia: `EntityScheduler`), so inspect and the feed need no entity
   access.

Engines start no threads, with the one exception of the ageing job on a private copy (2.6). Hook,
not enabled: heat section steps read neighbours' previous values and write their own section only,
so a due batch is structured as compute-then-commit and can be fanned out later. S1 builds
`WorldService` and `FieldView` (with the heat part) because they shape `Engine`, `HeatSource` and
`WorldRuntime.tick`; S4 completes them for writes and `holds`.

## 4. Engine coupling

```
Site ─ supply ─▶ MeltSource ─ rupture ─▶ Dike ─┬─ volume, composition, enthalpy ─▶ MagmaCells (cells of HeatField)
                                               ├─ stalls ─▶ Sill ─▶ MagmaCells
                                               ├─ reaches a reservoir ─▶ connection (MagmaTransfer)
                                               └─ reaches the surface ─▶ ConduitState / FlankBreakout
HeatField ◀─▶ MagmaCells     conduction melts walls (assimilation) or freezes margins (mush, pluton);
                             wall temperature feeds back into dike freezing
MagmaCells ─▶ ReservoirFinder ─▶ Reservoir (pressure, volatiles) ─▶ rupture ─▶ Dike
Reservoir | MeltSource | GuidedFeed = MagmaFeed ─▶ MagmaSystem.step ─▶ Conduit.solve ─▶ VentOutput
VentOutput ─▶ EruptionDriver.feed ─▶ lava (LavaField.source), bombs, ash, flows (host engines, later stages)
           ─▶ GasField.injectSurface (species)        ─▶ HeatField (conduit wall loss, HeatSource)
LavaWorld (HeatSource: the lava's ground loss, in joules) ─▶ HeatField top cells ─▶ boiling of shallow groundwater
LavaField.steam over a FIXED_SURFACE column ─▶ steam effect only;  elsewhere ─▶ Groundwater.withdrawKg
Groundwater ─▶ HeatField (Darcy advection, Nusselt, boiling resupply) ─▶ steam ─▶ Groundwater.withdrawKg
Groundwater ─▶ VentEnvironment.aquifer (samples) ─▶ Conduit: inflow at the magma's own pressure ─▶ wet branch
Reservoir roof, stalled dikes ─▶ GasField.injectSubsurface ─▶ scrubbing (sulfurKgPerM2, acidDose) ─▶ surface layer
HeatField + Groundwater + GasField ─▶ Shallow ─▶ Geothermal features, EffectRules, Inspector
MagmaCells + peakC ─▶ BlockExpression ─▶ BlockWriter ─▶ HostWorld.place / alter
blocks (reconcile, blockChanged) ─▶ MagmaCells (removed volume and enthalpy), Breach
Plumbing + Reservoir + ConduitState ─▶ Seismicity, Deformation ─▶ Unrest, SeismicEvent ─▶ tremor effect, alert
```

How the lumped model is replaced is the table of 2.7. In manual mode the same chain starts at
the held reservoir or deep source (`ManualHold` on the conduit, since 2026-12-11; before, a
`ManualFeed`); everything to the right of `MagmaFeed` is identical. On Paper
the manual vent engines (bombs, ash, flows, caldera, styles) are still triggered by the manual
commands as today; the difference is that their conduit now exists in core and feeds heat, gas and
groundwater. On Fabric, core `vents[]` and `ManualFeed` give lava-only manual eruptions; products
whose engines exist only on Paper are reported as "not simulated on this host" until their stage.

Host API additions (Paper `BukkitWorld`, Fabric `FabricWorld`, `TestWorld`, `TerrainWorld`):

```java
// HostWorld
/** Kinds of the 4096 blocks of a loaded section, index Keys.local; false and untouched if it is not loaded. Loads nothing. */
boolean readSection(int sx, int sy, int sz, byte[] kinds);
/** Biome climate of a column: out[0] temperature in °C at the datum, out[1] downfall 0..1. False if unknown. */
boolean climate(int x, int z, float[] out);
/** Applies alterations (AlterationTable rules through the host's block ids; tree operations are the host's). */
void alter(int n, int[] xs, int[] ys, int[] zs, byte[] ops);
default int aquiferLevel(int x, int y, int z) { return UNKNOWN; }       // generator aquifer, optional
default void setBiome(int x, int y, int z, String biomeId) {}           // optional, only with world.biomeChanges
/** Whether expression may replace this block: natural ground, ore included. */
boolean convertible(int x, int y, int z);
// Host
Collection<Viewer> viewers(HostWorld world);        // snapshots: uuid, position, look target, held tool, mod version or 0
void send(Viewer viewer, byte[] message);           // typhon:visual; only for viewers with a mod version
void effect(HostWorld world, WorldEffect effect);   // vanilla rendering: particles, sounds, shake
void show(Viewer viewer, InspectView view);         // action bar, boss bar, marker particles
```

## 5. Block expression and reconcile (`express`)

The simulation is authoritative; blocks are its expression, written late and only where loaded.

**Desired state per cell** (2^s × 2^s blocks per layer), from `MagmaCells` and the heat field:

| Cell state | Blocks |
|---|---|
| `m > 0`, X < `plumbing.lockUp` | `round(m × blocksPerCell)` blocks of `LAVA` (source, held) |
| `m > 0`, lock-up ≤ X, T ≥ solidus | the same count of `MOLTEN_CRUST` (`magma_block`, mush) |
| `m > 0`, T < solidus | the same count of `PhaseModel.plutonic(silica)`: `GABBRO` (< 52 wt%), `DIORITE` (< 63), `GRANITE` |
| rock with `peakC` ≥ 300 °C | `Alteration.BAKE` once (baked bit); `Alteration.CONTACT` on rock blocks adjacent to a shown lava or magma block |
| thin sheet (dike, sill) or conduit crossing the cell, real thickness ≥ `scale.sheetDisplayThickness` | every block the sheet plane (or the conduit axis, out to its radius) crosses, one block thick: `LAVA` while molten and flowing, `MAGMA_BLOCK` when locked up or plugging, plutonic rock when frozen. A continuous wall or pipe, not one block per cell. Thinner sheets are not drawn. The true volume stays in the sheet |

Which blocks of a cell are filled: the cell's blocks are ranked by the magma fraction interpolated
bilinearly from the neighbouring cells to each block centre (ties by local index), so bodies are
smooth and the count stays volume-true; sheets rank along their plane. Only natural ground is
replaced (`MODE_CONVERT`, `HostWorld.convertible`): air, fluids, block entities, protected blocks
and player builds are left alone, and such a block is simply not `shown`. Natural ore is ground
like the rock around it and melts with it; it is not booked or returned later. Air is filled only by
`Breach`.

Display blocks of a thin sheet stand for more volume than the sheet has there. Removing one debits
the sheet by one block's real volume, clamped to what the sheet holds; a sheet that reaches zero is
dropped and its remaining display blocks turn to plutonic rock. A bucket therefore never takes more
magma than exists.

Vanilla side effects of the blocks, accepted and stated: `magma_block` damages entities standing on
it and makes a downward bubble column under water (so a flooded cave over a mushy margin pulls
swimmers down); lava sources emit light, and a large body is on the order of 2e5 lava blocks per
km³, so its first expression costs lighting updates. Those are paid inside the write budget, mostly
in enclosed rock where light does not propagate; `ExpressionBenchmark` and a Fabric game test
report the cost per 1000 lava blocks, and the MAGMA share is the knob if it is too high.

**Approach cues (owner, 2026-12-10).** A player mining towards a body must be able to tell before
breaking into lava. The warning is a ladder of cues, each driven by the heat field or the magma
fraction, from the outside in:

| Quantity at the block | Cue | Step |
|---|---|---|
| rock or cave air ≥ `effects.warmRock` (60 °C) | sparse heat-shimmer particles on exposed rock faces, low ambient rumble | S5 |
| ≥ 100 °C | water touching the rock boils away with steam (the kept evaporation effect); exposed hot faces hiss | S5 |
| `peakC` ≥ 300 °C | `Alteration.BAKE` (above) | S4 |
| wall rock above its solidus, `m` rising from 0 | `MOLTEN_CRUST` speckle whose density is `m` (rule below) | S4 |
| `m` high and X < lock-up | `LAVA` | S4 |

- The speckle is the mush rule of the table above applied to a wall cell that is melting: the
  count of magma blocks is `round(m × blocksPerCell)`, so it grows as the cell melts. Within the
  ranking, ties and near-ties are broken by a per-block coordinate hash, so a melting wall shows
  scattered magma blocks that close up into a shell, not a slab that appears along a cell edge.
- The conductive aureole is thin at world scale (tens of metres in a simulated century: one or two
  blocks vertically, a few horizontally), wider where groundwater carries the heat. So S5 also
  gives a ranged cue that does not depend on the aureole's width: a viewer within
  `effects.magmaCueRange` (12 blocks) of a shown lava or magma block of a body, through rock, hears
  the rumble and sees dust fall from the ceiling, stronger when nearer. The distance comes from
  `FieldView`; no block is changed.
- 60 °C, 12 blocks and the particle rates are presentation constants: list them in 2.12.
- Vanilla gives one more cue for free: a solid block with lava above it drips lava particles.

**Change-driven.** A cell is queued when its class or count changes (X crossing lock-up, T crossing
the solidus, `m` crossing a block's worth, `peakC` crossing the grade). The queue goes to
`BlockWriter` (priority `MAGMA`, nearest viewer first). The `shown` mask of the cell (one bit per
block, plus the cell's shown kind) records what was actually written; it is set when the write was
flushed to an `open()` block.

**Suppression of vanilla lava.** `express.holds(x, y, z)` = the block is shown as `LAVA`: one hash
probe and a bit test. `FieldView.holds` (1.3) is the published union of it with `lava.holds` and
`geo.holds`, one bitset per section; both hosts' hooks ask only that, without the world lock:

- Paper `TyphonWorlds`: `BlockFromToEvent` (no flow from or into a held block), `BlockFormEvent`
  (no cobblestone/stone/obsidian from held lava), `PlayerBucketFillEvent` (see below),
  `BlockIgniteEvent`/`BlockBurnEvent` with cause `LAVA` from a held block (no fire spread from
  chamber lava through cave air).
- Fabric: `FlowingFluidMixin`, `LavaFluidMixin` (random-tick fire), `LiquidBlockMixin` (reactions)
  ask `TyphonMod.holds`, which becomes `runtime.view().holds`.

**Player interaction and reconcile (blocks win against `shown`).** While loaded through
`blockChanged`; after a load through the observer's served read (`Engine.sectionObserved`), not in
the chunk-load path. `RegionLayer.reconcile` of `magma.cells` itself reads no blocks: it marks the
section as awaiting observation, and the section stays closed for expression until that read came:

| Found | Result |
|---|---|
| a shown lava or magma block is gone (mined, bucketed, replaced) | its share `1/blocksPerCell` of `m` and the matching enthalpy leave the cell; the bit is cleared. Bucketing held magma gives the player a lava bucket and really drains and cools the body (allowed; `lava.allowPickUp` governs only surface lava) |
| a shown plutonic or baked block was changed | the bit is cleared; the block is the player's |
| water now touches a shown lava block | the water block is consumed as steam: `ρ_w V_block (c_w ΔT + L_v)` leaves the cell, a steam effect plays; no obsidian forms (suppressed) |
| a shown lava block of a pressurised body has an air neighbour | `Breach` |
| blocks equal `shown` but the desired state moved on while unloaded | ordinary catch-up: the cell is queued |

Sections of a region read from disk are closed for expression until `LayerStore.verify` passed.

**Breach.** Where a shown `LAVA` block of a reservoir, sill or dike has an air neighbour and the
magma pressure there (`lithostatic + overpressure − ρ_m g Δz`) exceeds the cavity pressure
(atmospheric), magma extrudes: connected air is filled from the lowest block upward at
`Q = C ΔP` through a one-block slot (`C = w³ l / (12 η L)` with block dimensions), bounded by the
write budget; the volume is withdrawn from the feeding body; filled blocks become magma cells
(held, cooled, tracked like the rest). A viscous or locked body barely moves; a hot basaltic one
floods a tunnel. In cave-rich rock this means that every cave touching a pressurised body fills,
continuously while the pressure lasts: that is what magma does to voids, the volume is conserved
(it leaves the body, which depressurises), and the rate is bounded by the slot law and the write
share. Caves inside the footprint of a body that formed during ageing are filled the same way as it
is first expressed. If the cavity reaches open sky the breach is handed to plumbing as a
`FlankBreakout` and the lava field takes over. This is what a player digging into a chamber or
an active conduit causes, and it is the kept "lava seeping into caves during eruption" effect, now
where a conduit, dike or chamber really meets a cave. It needs a shown block, so it happens in
loaded sections and is caught up when a section is observed after loading. `effects.breach` (WORLD toggle, default on) lets a server
forbid the block writes; the pressure physics is not affected.

**Thin-wall failure (owner, 2026-12-10).** A tunnel does not have to touch the body. Rock left
between a cavity and a pressurised body is a plate loaded by the overpressure, and it breaks when
the plate stress exceeds the rock's tensile strength:

- `σ = 0.75 ΔP (a / t)²` (clamped circular plate), with `ΔP` = magma pressure at the wall minus the
  cavity pressure, `a` = half the cavity's width facing the body, `t` = the rock thickness between
  them, both in metres through `GeoScale`. Failure when `σ` exceeds `RockTable.tensileStrengthPa` of the septum's rock (per kind, not a setting; hot
  rock above `peakC` 300 °C counts at half strength, flagged in 2.12).
- On failure the septum blocks along the shortest line are removed and the ordinary `Breach` runs
  through the opening. So a tunnel dug close to a highly pressurised chamber bursts by itself, and
  the same tunnel beside a slack or mushy body holds.
- If the flooded cavity reaches open sky, the existing `FlankBreakout` makes it a vent: whether it
  erupts, and for how long, is decided by the pressure left after the head `ρ_m g Δz` to that exit.
  A shaft from the surface down to a chamber is therefore a possible eruption path.
- No periodic scan. The check runs on events only: a block turning to air in a section whose cell
  flag `nearBody` is set (a section with a drawn lava or magma block, or one of its six
  neighbours; the walk itself goes `WALL_PROBE` = 4 blocks; maintained when expression writes).
  A cell's expression changing next to known air is not a trigger as built (S4): a body growing
  into a cave breaches the ordinary way.
  The probe is a bounded walk of bit tests on `FieldView.holds` and `HostWorld.open`; mining
  elsewhere costs one flag lookup.
- Tests: a septum of given thickness holds below and fails above the analytic pressure; no check
  runs outside flagged cells (counter); a shaft to the sky over a pressurised body ends as a
  `FlankBreakout`, over a slack body it only fills to the level the pressure supports.

## 6. Persistence

Region layers (all version 1; payload per section or patch present; vertically sparse by key).
2D layers use the region key with `ry = 0` and act only when the reconciled section's column
matches (rule stated in each layer's javadoc).

| Layer id | Step | Content | `keep()` | Reconcile (blocks win) |
|---|---|---|---|---|
| `heat.cells` | S1 | per section: domain id, lastStepS, rate, flags; `mat` bytes; `h` as raw f32 (bit-exact, so conservation holds across a save); `peakC` u8 log scale where present | regions with a due section inside the lag window | none in the load path: the section is flagged unverified and queued for the observer, which re-derives `mat` |
| `field.surface` | S1 | per patch: `SurfaceModel` top y (i16) and observed bit per column cell | no | none (observations overwrite) |
| `water.columns` | S2 | per patch: head f32, flags, observed aquifer level, shallowC, steam flux, budget counters | no | fixed-head flags re-derived from `WorldReads` when loaded |
| `gas.surface` | S2 | per patch: 3 species u16 log scale, `sulfurKgPerM2` f32, `acidDose` f32, vegetation dose | no | none |
| `magma.cells` | S3 (+`shown` used from S4) | per section with magma: `m` u8, `sheetM` u8, silica u8 (40 + 0.15625 b wt%), h2o/co2/s u16 (wt% × 1e3), bodyId u16, flags (plutonic, baked, pooled, conduit), shown kind + shown bits | always (the simulation needs magma while chunks are unloaded) | section 5, through the observer |
| `geo.features` | S5 | per patch: feature kind, stage, anchor x/y/z, stored water and sulfur mass, the original blocks of the pit for restoration | no | a feature whose anchor block is gone is retired |

Regions are read lazily, when a due step, a query near a loaded section or a volcano's index needs
them; nothing is read wholesale at world open (unlike `lava.cells`). Each volcano's file lists the
region keys with live magma or due heat sections so the heaps can be rebuilt on open without
listing directories. Each engine tracks its dirty regions in a `LongOpenHashSet` and marks them in
`beforeSave` (no scan). `WorldRuntime.save()` calls every engine's `beforeSave` before
`store.save()`. Ownership: **the step that creates a layer wires it completely** — registration,
`save`, `close`, `delete`, `sectionObserved`/unload and its round-trip test — so S1 to S3 each end
with their state surviving a restart; S4 adds only what expression needs. Conservation tests
compare the float fields against budget counters kept in double, to a relative 1e-5 (float
rounding; the counters themselves close to 1e-9). `delete(volcano)` freezes the volcano's magma to
rock (it stays in the world), drops its plumbing objects and clears the owner of its domains; the
sections keep their domain and relax (1.2).

`world.json` format 4 (strict keys; S1 wrote 2, S2 added `lavaPockets` and `gasBudgets` and wrote 3,
S8 added `craters` and wrote 4): `clockS` is owned and always written by `WorldRuntime`; adds
`domains[]` (1.2) and `lavaPockets` (at most 256 Gaia candidates `x, y, z, blocks` from
`CaveObserver`). `craters[]` holds the hydrothermal-explosion craters still being written
(`Geothermal.cratersToJson`): focus column, radius, depth, cursor, the open columns as
index runs, and the column written part way.

`volcano.json` format 2 (strict keys): adds

```
mode        "manual" | "dynamics"
vents[]     { name, x, y, z, shape: "crater"|"fissure", angle, length, origin: "main"|"user"|"flank" }
plumbing    { site { supply Magma, stressAzimuth }, source { overpressurePa } | null,
              dikes[] { id, state, arrest, path[], breadthM, openingM, volumeM3, enthalpyJ, ageS, magma, stalledS },
              sills[] { id, x, y, z, radiusM, thicknessM, volumeM3, enthalpyJ, ageS, magma },
              conduits[] { vent, feed, lengthM, radiusM, quietS },
              reservoirLinks[] { id },                                           // reservoirs are in world.json: see below
              crust[] { depthM, densityKgPerM3 }, gasBudget { … }, magmaBudget { … }, deformation { upliftM },
              age { targetS, doneS } | null, aged { eruptions[] { atS, volumeM3, style } },
              regions[] }                                                        // region keys with live state
magma       { config (the remaining fields), state (driver bookkeeping: erupting, eruptionElapsedS, owed/seen counters) }
```

Reservoirs are world-level, so `world.json` holds `reservoirs[] { id, overpressurePa,
gas { h2o, co2, so2, h2s }, pool { enthalpyJ, volumeM3, silica, h2o, co2, s } | null }`: the pool
state is authoritative for pooled cells and must be stored; the geometry is rebuilt from cells.

Reconcile on open: reservoirs are re-labelled from `magma.cells` (pooled flags restore pool
membership); a stored reservoir id with no cells is dropped; a dike or sill whose volume is zero is
dropped. No migrations: files of format 1
are set aside as `.unreadable`, as the store already does.

## 7. Commands

### 7.1 Core model (`command`)

```java
public final class Node {
    public final String name;  public final String help;  public final Permission permission;
    public final List<Arg<?>> args;  public final List<Node> children;  public final Executor run;  // null: group only
    public interface Executor { Reply run(Sender sender, Args args) throws CommandException; }
}
public record Permission(String node, Default grant /*OPERATOR or EVERYONE*/) {}
public abstract class Arg<T> {                       // word, text(greedy), number(min,max,unit), integer, toggle, choice(supplier),
    public final String name; public final boolean optional;   // volcano, vent, world, key (Setting or ConfigNode), position, duration
    public abstract T parse(Sender sender, String token) throws CommandException;
    public abstract List<String> suggest(Sender sender, String prefix);
}
public interface Sender {
    String name();  boolean has(Permission p);
    UUID player();  String world();  double x(); double y(); double z();  float yaw();   // player() null for console and web
    int[] lookTarget(int reach);                      // block the player looks at, or null
}
public record Reply(List<Line> lines, JsonObject data, boolean ok) {}   // lines for chat, data for web and tests
public final class CommandTree {
    public List<Node> roots();                        // typhon, volcano (alias vol)
    public Reply dispatch(Sender sender, String root, String[] tokens);
    public List<String> complete(Sender sender, String root, String[] tokens);
    public JsonObject schema();                       // the whole tree: names, args, permissions, help
}
public final class TyphonCommands { public static CommandTree build(Host host); }   // the one definition
```

Position rule: a command that acts "at your position" takes an optional trailing
`at <x> <y> <z> [world]` (`Arg.position`). A player may leave it out; console and web must give it,
and the error says so. No command needs a player to exist, so the whole tree is usable from the
console and from the web API. Every group node run without arguments prints the usage of its
children that the sender may use, and `/typhon help [path…]` prints the same for any path.

Executors call `WorldRuntime`/`WorldVolcano`/`Plumbing` directly, plus a small `HostActions`
interface for what only a host can do (teleport a player, give the inspect tool, legacy Paper-only
engines: bombs, flows, caldera, landslide, builder, succession, web tokens, map re-render). A verb
whose `HostActions` method a host does not implement replies "not simulated on this host" and is
left out of completion.

Permissions: one node per command path, `typhon.<path joined by dots>` with `<volcano>`/`<vent>`
arguments left out (examples in the tree). A parent node grants its children; `typhon.*` grants
all. Default grant is OPERATOR except `typhon.list`, `typhon.near`, `typhon.volcano.info`
(EVERYONE). The old mixed names (`volcano.create`, `typhon.volcano.<cmd>`, `typhon.vent.<cmd>`) are
gone.

Adapters (thin; no command logic):

- **Paper**: `PaperCommands` registers the generated Brigadier tree through
  `LifecycleEvents.COMMANDS` (`io.papermc.paper.command.brigadier.Commands`); `commands:` leaves
  `plugin.yml`, whose `permissions:` section is generated from the tree by a Gradle task and
  checked by a test. `PaperSender` wraps `CommandSourceStack`. Open: if lifecycle registration does
  not work for this plugin type, a `BasicCommand` walker over `CommandTree.dispatch/complete` is
  the fallback; nothing else changes.
- **Fabric**: `FabricCommands` builds the same Brigadier tree in `CommandRegistrationCallback`
  (adds `/volcano` and `/vol`, which Fabric did not have). OPERATOR maps to
  `Commands.LEVEL_GAMEMASTERS`, EVERYONE to level 0.
- **Web** (Paper Javalin, `/v1`; replaced 2026-12-11 by the `remote` module, see `docs/v1/web-scaffold.md`): `GET /v1/commands` returns `CommandTree.schema()`;
  `POST /v1/commands/run {root, args[]}` dispatches with a `WebSender` and returns `Reply.data` and
  lines. A token carries a permission set (default `typhon.*`; configurable per token in the web
  config). The typed routes stay as thin wrappers over the same executors:
  `GET /volcanoes`, `POST /volcanoes {name, mode, world, x, y, z}` (create; the web had none),
  `GET /volcanoes/{v}`, `GET|PATCH /volcanoes/{v}/config`,
  `GET /volcanoes/{v}/vents[/{vent}]`, `POST /volcanoes/{v}/start|stop` (optional `vent`),
  `POST /volcanoes/{v}/mode`, `GET /volcanoes/{v}/plumbing`, `GET /inspect?world&x&y&z`,
  `GET|PATCH /settings/{global|world/{w}|volcano/{v}}`, `GET /debug/engines`. Removed: the
  per-vent `metrics`, `status`, `builder` and `record` routes. Their data moves into the vent
  object of `GET /volcanoes/{v}/vents/{vent}`, and `VolcanoCrossSection.tsx`, `VentDetail.tsx` and
  `VolcanoDetail.tsx` are changed to read it there:

  | Old metrics field | New field of the vent object |
  |---|---|
  | `summitY`, `baseY`, `lowestCoreY`, `averageVentHeight` | `geometry.summitY`, `.baseY`, `.lowestCoreY`, `.averageVentHeight` |
  | `craterRadius`, `calderaRadius`, `isCaldera` | `geometry.craterRadius`, `.calderaRadius`, `.caldera` |
  | `isFlowingLava`, `currentFlowLength`, `longestFlowLength` | `lava.flowing`, `lava.currentFlowLength`, `lava.longestFlowLength` |
  | `silicateLevel` (fraction) | `magma.silicaWt` (wt%; the colour functions take wt%) |
  | `bombMaxDistance` | `bombs.maxDistance` (Paper only; absent elsewhere) |
  | `seaLevel` | `datumY` (the world's `scale.datumY`) |
  | `statusScaleFactor` | removed; the UI shows `alert` and the `unrest` numbers |
  | `style`, `name` | unchanged; adds `classifiedStyle` |

  The bundled web UI is updated in the same commit; the remote UI at
  typhon-ui.alex4386.me must be deployed together with the release.

### 7.2 The command tree

`<v>` is a volcano name, `<vent>` a vent name (the first vent is `main`); `[x]` optional; `a|b` a
choice; `[at …]` is the position rule of 7.1. `/vol` is an alias of `/volcano`. Permission nodes
are in the right column; a line without one uses its parent's.

```
/typhon                                            version, help for what the sender may use         typhon
/typhon help [path…]                               usage of any command path
/typhon create <name> [manual|dynamics] [at …]     volcano with a site and a main vent               typhon.create
/typhon list [world]                               volcanoes: mode, alert, erupting, distance         typhon.list
/typhon near [at …]                                volcanoes and vents affecting the position, hazards there   typhon.near
/typhon inspect [on|off]                           toggle inspect mode (gives the tool)               typhon.inspect
/typhon inspect layer <overview|heat|water|gas|lava|magma>
/typhon inspect depth <blocks|off>                 probe that far below the block you look at
/typhon inspect pin [label] [at …]                 pin the block you look at, or a position (at most 8)
/typhon inspect unpin <n|all>
/typhon inspect pins                               table of pinned points, current values
/typhon inspect watch [seconds]                    trend of the pins over the window (default 60)
/typhon settings global [key] [value|inherit]      list / show / set                                  typhon.settings
/typhon settings world [world] [key] [value|inherit]
/typhon settings volcano <v> [key] [value|inherit]
/typhon gaia                                       status: enabled worlds, quotas                     typhon.gaia
/typhon gaia enable|disable <world>                                                                   typhon.gaia.worlds
/typhon gaia spawn [here|<world>] [at …]           here: a site at the position; else survey and pick   typhon.gaia.spawn
/typhon gaia candidates [world]                    lava pockets seen, with scores
/typhon gaia spacing [blocks]                      get/set the minimum distance between sites (was bubble)
/typhon sprint <years> [world]                     sprint every dynamics volcano of a world              typhon.sprint
/typhon recover [on|off]                           recovery tool (was successor)                      typhon.recover
/typhon web [list|revoke <id|all>]                 one-time web link; list/revoke (was token)         typhon.web
/typhon debug engines [reset]                      per-engine tick cost, active/sleeping cells, lag, writes   typhon.debug
/typhon debug budget <heat|water|gas|magma> [v]    energy / water / gas / magma budgets and imbalance
/typhon debug section <heat|water|gas|magma> <x1> <z1> <x2> <z2> [world] [file]   cross-section along a line → file
/typhon debug dump <v> [file]                      full plumbing state as JSON → file
/typhon debug cell [x y z [world]]                 raw cell values (default: the block you look at)
/typhon debug map <v>                              re-render the web map of a volcano (was bluemap_rerender)

/volcano                                           same as /typhon list                               typhon.list
/volcano <v>                                       info: mode, paused, alert, style, vents, reservoirs, record, aged eruptions   typhon.volcano.info
/volcano <v> help                                  what can be done with this volcano
/volcano <v> start [vent] [manual|reservoir]       open a conduit at the vent (2.8)                   typhon.volcano.start
/volcano <v> stop [vent]                           close it                                           typhon.volcano.stop
/volcano <v> pause | resume                        halt / continue this volcano's physics             typhon.volcano.pause
/volcano <v> mode [manual|dynamics]                                                                   typhon.volcano.mode
/volcano <v> set [key] [value|inherit]             volcano settings and volcano nodes (shows inherited / overridden)   typhon.volcano.set
/volcano <v> vent                                  list vents                                         typhon.volcano.vent
/volcano <v> vent add <name> [crater|fissure] [angle|auto] [at …]                                     typhon.volcano.vent.add
/volcano <v> vent <vent>                           info: alert, forced and classified style, lava and dome statistics, summit with direction and distance from you
/volcano <v> vent <vent> help
/volcano <v> vent <vent> set [key] [value|inherit] vent nodes                                         typhon.volcano.vent.set
/volcano <v> vent <vent> style <style> [apply]        solve the conditions for a style on the real reservoir   typhon.volcano.vent.style
/volcano <v> vent <vent> main                      make it the main vent (was switch)                 typhon.volcano.vent.main
/volcano <v> vent <vent> goto [summit] [player]    teleport yourself or a player                      typhon.volcano.goto
/volcano <v> vent <vent> cool                      freeze this vent's lava (was quickcool)            typhon.volcano.cool
/volcano <v> campaign start [vent] <goal> [phases]   a goal and a plan of eruptions (replaced vent build, products G10)   typhon.volcano.campaign
/volcano <v> vent <vent> remove                                                                       typhon.volcano.vent.remove
/volcano <v> vent <vent> erupt dome <start|stop|explode>          manual products (Paper engines)     typhon.volcano.vent.erupt
/volcano <v> vent <vent> erupt flow [count] [full] [at …]         pyroclastic flow (was pyroclast)
/volcano <v> vent <vent> erupt collapse <start [radius] [depth]|status|cancel>   caldera (was caldera)
/volcano <v> vent <vent> erupt slide <start [angle|auto]|status|cancel>          landslide / lateral blast
/volcano <v> vent <vent> erupt quake [magnitude]                  tremor effect
/volcano <v> plumbing                              summary: supply, repose estimate, source, reservoirs, dikes, conduits, unrest   typhon.volcano.plumbing
/volcano <v> plumbing chamber [id]                 pressure, volume, depth, SiO2, T, crystals, H2O/CO2/S, gas fraction
/volcano <v> plumbing dikes                        id, tip depth, opening, speed, state, arrest cause, cap hits
/volcano <v> plumbing conduit                      per vent: feed, length, radius, openness, ascent speed, groundwater inflow
/volcano <v> plumbing gas                          species budget and surface flux
/volcano <v> plumbing unrest                       quakes/day, tremor, uplift, gas flux, alert
/volcano <v> sprint <years> [through]|status|cancel   fast-forward the slow system; stops at the first eruption unless "through"   typhon.volcano.sprint
/volcano <v> plumbing freeze                       turn all magma of this volcano to rock             typhon.volcano.plumbing.freeze
/volcano <v> hold [dikes|conduit <vent>|pressure <reservoir> <MPa>|state <reservoir>|clear]   impose a constraint (see the owner decisions)   typhon.volcano.hold
/volcano <v> intrude dike [volumeM3]               one dike pulse from the source or shallowest reservoir   typhon.volcano.intrude
/volcano <v> intrude sill <depthM> [volumeM3]      one sill at that depth
/volcano <v> recover [here [at …]]                 recovery status / run it once at the position (was succession trigger)   typhon.volcano.recover
/volcano <v> goto [summit] [player]                teleport to the main vent or the summit            typhon.volcano.goto
/volcano <v> cool                                  freeze all lava of the volcano                     typhon.volcano.cool
/volcano <v> rename <name>                                                                            typhon.volcano.rename
/volcano <v> delete                                                                                   typhon.volcano.delete
```

Notes on what changed in behaviour, so nothing is lost silently:

- **Manual products are per vent**, as they were (`vent <vent> erupt …`); the volcano level has no
  `erupt`. `erupt flow` starts at the given position; for a player the default is their own
  position, as today, and for console and web it is the vent's summit.
- **Collapse and slide keep their life cycle**: `start`, `status` (the old progress display) and
  `cancel` (was `clear`/`reset`). The landslide direction is the vent node `slide.angle`
  (`set slide.angle <degrees|auto>`, was `setAngle`); the old `config` step runs as part of
  `start`. `auto` is the azimuth of the steepest descending flank around the vent, read from the
  terrain: the legacy `Math.random()` direction is gone. `erupt collapse` has no `oceanY` argument
  (the water level is read from the world).
- **Dome statistics** (the old `lavadome` with no argument) and the **summit** (position, direction
  and distance from the sender, the old `summit`) are part of `vent <vent>`. `summit reset` is
  removed: the summit is read from the cached terrain, which block changes invalidate.
- **Teleporting another player** is kept (`goto … [player]`).
- **Recovery has one switch**: the node `recovery.enabled` (volcano node, vent override). The
  command only reports and triggers; `/typhon recover` only toggles the tool.
- **A volcano at your feet without a name** (the old `/typhon create` with no arguments) is
  `/typhon gaia spawn here`.
- **Listing per world** (the old `gaia worlds <w> volcano`) is `/typhon list [world]`. The two
  permissions `typhon.gaia.worlds.enable` and `.disable` are one node, `typhon.gaia.worlds`.
- **Manual status** is gone (2.8 says what replaces it). **Per-volcano and per-vent `help`** are
  kept as `help` nodes generated from the tree.
- **Genesis is derived, not set** (owner, 2026-12-10). The legacy `genesis` flag (monogenetic or
  polygenetic: may this vent erupt again) is a readout computed from the plumbing, shown in
  `/volcano <v> vent <vent>` and in the web API with its reason. A vent is *polygenetic* while a
  reservoir is connected under it (its conduit can reopen by plug failure, and new dikes take the
  pre-heated path); it is *monogenetic* when it was fed by a dike straight from the source with no
  reservoir on the way, so that once the dike freezes the next pulse breaks out elsewhere. The
  value can change over a volcano's life as a reservoir forms or dies. No command sets it.
- **Names that stay**: besides `/typhon`, `/volcano`, `/vol`, `create`, `start` and `stop`, the
  words `list`, `near`, `settings`, `gaia`, `web`, `debug`, `set`, `rename`, `delete`, `help` and
  the node groups `bombs.*`, `explosion.*`, `vent.*` are kept on purpose: they were reviewed and
  are already the plain word for what they do. Everything else is renamed (tables in 7.3).

Example output:

```
> /typhon create Etna dynamics
Created volcano "Etna" (dynamics) at 120, 71, -340.
Site: supply 0.05 m3/s of basalt (50.0 wt% SiO2, 1200 C, 1.0 wt% H2O, 0.2 wt% CO2, 0.12 wt% S) at pace x1000; melt source 5000 m below the datum.
The source sends a pulse of about 0.1 km3 every 66 simulated years (about 8 h of uptime at this pace).
No reservoir yet. Use "/volcano Etna plumbing age <years>" to simulate its history, or wait.

> /volcano Etna mode
Etna is in dynamics mode: physics decides eruptions. "/volcano Etna mode manual" hands control to you.

> /volcano Etna plumbing
Etna - dynamics, alert MINOR_ACTIVITY, not erupting
Supply    0.048 m3/s delivered (site 0.050 m3/s, pace x1000); source at 21.4 / 30.0 MPa, repose 66 y
Reservoir #1  1.9 km deep, 0.82 km3, 12.6 / 30.0 MPa, 54.1 wt% SiO2, 1068 C, 31 % crystals, gas 2.1 vol%
Reservoir #2  3.6 km deep, 0.11 km3, 4.0 / 30.0 MPa, 50.3 wt% SiO2, 1150 C, 12 % crystals
Dikes     3 molten (1 propagating, tip 1.2 km deep, 0.4 m/s), 17 frozen
Conduit   none open
Unrest    14 quakes/day, uplift 3.1 cm, gas 41 kg/s (CO2 33, SO2 2, H2S 6)

> /volcano Etna plumbing dikes
#21 PROPAGATING   tip 1210 m deep, opening 0.9 m, 0.41 m/s, from reservoir #2
#20 STALLED_MOLTEN tip 2480 m deep, opening 1.4 m, arrest NEUTRAL, freezes in 3.2 y
#19 FEEDING_SILL  sill 2470 m deep, radius 610 m, 0.9 m thick

> /volcano Etna start
Etna is in dynamics mode, so "start" opens a conduit on the reservoir under vent "main" by hand.
Opened: reservoir #1 at 12.6 MPa. Physics decides how it erupts and when it ends; "/volcano Etna stop" plugs it.

> /volcano Etna set plumbing.lockUp
plumbing.lockUp = 0.5 (inherited from global "config")
> /volcano Etna set plumbing.supply 0.5
plumbing.supply = 0.5 m3/s (set on volcano "Etna"; global "config" has 0.05)

> /typhon debug engines
engine    last ms  avg ms  active  sleeping  lag s  written  awaiting load
plumbing    0.021   0.018       6         0      0        0       0
heat        0.412   0.230    1843     30112      0        0       0
water       0.090   0.071     512      7680      0        0       0
gas         0.055   0.049     256         0      0        0       0
geo         0.012   0.010      37         0      0       14       0
express     0.140   0.066     120         0      0      212    1904
lava        0.000   0.000       0         0      0        0       0

> /typhon debug section heat 100 -340 400 -340
Wrote 3 420 cells to typhon/dumps/section-heat-1733812345.tsv (columns: distanceM, y, elevationM, temperatureC, peakC, melt, magma, saturation)

> /typhon inspect on
Inspect mode on. Look at a block; right-click to change the layer, left-click to pin, sneak + scroll to probe deeper.
```

### 7.3 Config nodes

`ConfigNode(key, type, min, max, unit, description, scope VOLCANO|VENT, choices)`; the registry
`ConfigNodes` uses the key grammar of settings (dots). Settings and nodes share one key space
under `set`, so a group prefix (the text before the first dot) belongs to exactly one kind, and
registration fails on a clash (test):

- settings: `scale`, `speed`, `world`, `budget`, `heat`, `water`, `gas`, `geo`, `plumbing`, `rock`,
  `conduit`, `clast`, `unrest`, `effects`, `express`, `gaia`, `inspect`, `visual`;
- volcano nodes: `source` (the magma the site supplies), `lava.acceptPoured`, `lava.allowPickUp`,
  `recovery`;
- vent nodes: `magma` (the magma of this vent's manual feed), `eruption`, `lava.supply`, `bombs`,
  `explosion`, `vent`, `slide`, and `recovery` as an override.

`set` lists its keys grouped by prefix with the kind beside each group. A node may be set to
`inherit`: a vent's `magma.*` then follows the volcano's `source.*`, and `recovery.*` on a vent
follows the volcano. `/volcano <v> set` lists settings of volcano
scope (through `Resolved.describe()`, so inherited and overridden values are shown) and volcano
nodes; `/volcano <v> vent <vent> set` lists vent nodes. The web `GET|PATCH config` returns both with
`{key, type, value, min, max, unit, description, choices, source, inherited, pinned}`; the UI
groups by the text before the first dot. One behaviour per node on every path (command and web):
`eruption.style` always applies its preset; `vent.shape` never changes the angle;
`vent.fissure.angle` accepts a number or `auto` (the sender's yaw; refused from the web).

| Old | New | Kind |
|---|---|---|
| `erupt:style` | `eruption.style` | vent node (manual mode) |
| `erupt:autoconfig confirm` (command only) | removed (`eruption.style` always applies its preset) | |
| `lavaflow:supply` | `lava.supply` (m³/s; 0 = the style's rate) | vent node |
| `lavaflow:silicateLevel` (fraction, per vent) | `magma.silica` (wt%) | vent node: composition stays per vent |
| `lavaflow:gasContent` (0..1, per vent) | `magma.water` (wt% H2O) | vent node. The old value was a dimensionless knob with no defined relation to a water content, so no conversion exists or is offered; the documentation gives typical values (basalt 0.5–1, andesite 2–4, rhyolite 4–6 wt%) |
| `magma:supplySilicaWt`, `magma:supplyTemperatureC`, `magma:supplyWaterWt` | `source.silica`, `source.temperature`, `source.water`; new `source.co2`, `source.sulfur` | volcano nodes (the site's supply). The vent nodes `magma.silica`, `magma.temperature`, `magma.water`, `magma.co2`, `magma.sulfur` inherit them |
| `magma:supplyRateM3PerS` | `plumbing.supply` | setting |
| `autostart:enable` | `/volcano <v> mode` | |
| `magma:chamberVolumeM3`, `chamberDepthM`, `hostTemperatureC`, `coolingTimeS`, `crystalSettlingTimeS`, `degassingTimeS`, `wallStrengthPa`, `wallStrengthVariation`, `conduitRadiusM`, `liquidusBasaltC`, `liquidusRhyoliteC`, `liquidusWaterDepressionCPerWt`, `crystallisationIntervalC` | removed (emergent, or `PhaseModel`) | |
| `magma:roofStrengthPa`, `shearModulusPa`, `poissonRatio`, `crustDensityKgPerM3` | removed (products P21: the ring the cascade breaks and its friction decide), `rock.shearModulus`, `rock.poissonRatio`; crust density from blocks | settings |
| `magma:compressibilityPerPa`, `crystalSilicaDeficitWt` | `plumbing.meltCompressibility`, `plumbing.crystalSilicaDeficit` | settings |
| `magma:frictionFactor`, `fragmentationPorosity`, `permeabilityM2`, `gasViscosityPaS`, `bubbleDiameterM`, `coalescenceViscosityPaS`, `slugLengthRadii`, `slugEjectaMassRatio`, `thermalDiffusivityM2PerS`, `criticalGraetz`, `brittleStressPa`, `domeViscosityPaS`, `collapseRichardson` | `conduit.friction`, `conduit.fragmentationPorosity`, `conduit.permeability`, `conduit.gasViscosity`, `conduit.bubbleDiameter`, `conduit.coalescenceViscosity`, `conduit.slugLength`, `conduit.slugEjectaRatio`, `conduit.thermalDiffusivity`, `conduit.criticalGraetz`, `conduit.brittleStress`, `conduit.domeViscosity`, `conduit.collapseRichardson` (`fountainOpacityRateKgPerS` became `conduit.fountainOpacityRate`, deleted by products P10) | settings |
| `magma:ashMedianM`, `fluidClastMedianM`, `clastSigmaPhi`, `bombSizeM`, `pdcFinesSizeM`, `clastDensityKgPerM3`, `clastDragCoefficient`, `clastHeatCapacityJPerKgK`, `clastHeatTransferWPerM2K` | `clast.ashMedian`, `clast.fluidMedian`, `clast.sigmaPhi`, `clast.bombSize`, `clast.pdcFinesSize`, `clast.density`, `clast.drag`, `clast.heatCapacity`, `clast.heatTransfer` | settings |
| `magma:atmosphericPressurePa`, `airDensityKgPerM3`, `waterDensityKgPerM3` | removed (standard atmosphere from elevation; constants) | |
| `magma:waterAccessCoefficient`, `optimalWaterRatio` | removed: the water over the rim is a weir's critical flow, the optimum ratio is computed (products P14a) | |
| `magma:waterSuppressionDepthM` | removed: the water's steam expands to the vent's pressure and the submerged jet decides what reaches the air (products P15a) | |
| `magma:backgroundQuakesPerDay` | removed (S8: quakes are failures of the rock; the background is the volcano's one-year mean) | |
| `magma:seismicEfficiency` | `unrest.seismicEfficiency` | settings |
| `lavaflow:usePouredLava`, `lavaflow:allowPickUp` | `lava.acceptPoured`, `lava.allowPickUp` | volcano nodes |
| `bombs:explosionPower:min|max`, `bombs:radius:min|max`, `bombs:delay`, `bombs:baseY` (value or `reset`) | `bombs.power.min|max`, `bombs.radius.min|max`, `bombs.interval`, `bombs.baseY` (a y or `auto`, the old `reset`) | vent nodes (Paper); legacy ranges and timer, flagged in 2.12 |
| landslide `setAngle`, `config` (commands) | `slide.angle` (degrees or `auto`) | vent node (Paper) |
| `explosion:bombs:min|max`, `explosion:scheduler:size`, `explosion:scheduler:damagingSize` | `bombs.count.min|max`, `explosion.size`, `explosion.damageSize` | vent nodes (Paper) |
| `vent:craterRadius`, `vent:type`, `vent:fissureLength`, `vent:fissureAngle` | `vent.radius`, `vent.shape`, `vent.fissure.length`, `vent.fissure.angle` | vent nodes |
| `succession:enable` (per vent), `succession [enable|disable]` (per volcano), `succession:probability`, `succession:treeProbability` | `recovery.enabled` (the only switch; volcano node with vent override); the two probabilities stay as `recovery.soilChance`, `recovery.treeChance` until the succession stage (flagged legacy rolls) | volcano nodes with vent override (Paper) |
| `ash:fullPyroclasticFlowProbability` | removed (column collapse comes from `Conduit`); `erupt flow … full` remains for manual use | |
| `geoThermal.doEvaporation`, `doFireTicks`, `deterMobSpawn` (JSON only) | `effects.evaporation`, `effects.burn`, `effects.spawnSuppression` | settings |
| `scale.*`, `speed.*`, `world.biomeChanges` | unchanged | settings |

Command renames:

| Old | New |
|---|---|
| `/typhon create <name> [style]` | `/typhon create <name> [manual|dynamics] [at …]` (style: `vent <vent> set eruption.style`) |
| `/typhon create` (no name: Gaia volcano at your position) | `/typhon gaia spawn here` |
| `/typhon successor` | `/typhon recover` |
| `/typhon constructions`, `/typhon debug test`, `/typhon list` (dead) | removed; `/typhon list` now works |
| `/typhon debug bluemap_rerender` | `/typhon debug map` |
| `/typhon gaia worlds <w> …`, `bubble`, `enable-world`, `disable-world` | `/typhon gaia`, `gaia spacing`, `gaia enable|disable <w>`, `gaia spawn`, `gaia candidates` (`balance` removed; `gaia worlds <w> volcano` is `/typhon list <w>`; permissions `typhon.gaia.worlds.enable|disable` become `typhon.gaia.worlds`) |
| `/vol <v> mainvent …`, `/vol <v> subvent <vent> …` | `/vol <v> vent <vent> …` (main vent is named `main`) |
| `/vol <v> create <crater|fissure|flank|autovent> <name>` | `/vol <v> vent add <name> [crater|fissure] [angle|auto] [at …]`; flank vents are made by dikes |
| `mainvent start` / `stop` (Paper), `/typhon start|stop <v>` (Fabric) | `/vol <v> start [vent] [manual|reservoir]` / `stop [vent]` |
| `autostart [enable|disable]` | `mode [manual|dynamics]`; the dump is `plumbing`; the `enabled` flag is `pause` / `resume` |
| `mainvent config <node> [value]` | `set` / `vent <vent> set` |
| `mainvent status [STATUS]` | removed (alert is derived; `vent <vent>` shows it; a restless volcano is made with `intrude`, 2.8) |
| `mainvent style [value]` | `vent <vent> set eruption.style` / `vent.shape` |
| `mainvent info`, `status`, `record`, `summit` | `/vol <v>`, `/vol <v> vent <vent>` (summit position, direction and distance are in the vent info; `summit reset` removed) |
| `mainvent help`, `/vol <v> help` | `/vol <v> vent <vent> help`, `/vol <v> help` (generated) |
| `heat` | `/typhon inspect` |
| `magmachamber`, `dike` (dead) | `plumbing …`, `intrude dike|sill` |
| `quickcool` (per vent) | `vent <vent> cool`; `/vol <v> cool` for all vents |
| `teleport [player]` | `goto [summit] [player]`, per volcano and per vent |
| `succession [enable|disable|trigger]` | `set recovery.enabled`, `recover here` |
| `lavadome` (no argument: statistics) | part of `vent <vent>` |
| `lavadome <…>`, `pyroclast`, `caldera [r] [d] [oceanY]`/`start`/`clear`, `landslide start|setAngle|config|clear`, `tremor` | `vent <vent> erupt dome <…>`, `erupt flow`, `erupt collapse <start|status|cancel>`, `erupt slide <start|status|cancel>` + `slide.angle`, `erupt quake` |
| `switch` | `vent <vent> main` |
| `builder` | `campaign start [vent] height:<y> [phases]` (products G10) |
| `genesis` | derived readout in `vent <vent>` (see the notes of 7.2) |
| `updaterate`, `shutdown`, `reload`, `save`, `debug`, `reset`, `near` (per volcano) | removed (`/typhon near` remains; saving follows the world save) |
| `/typhon status <v>`, `/typhon delete <v>` (Fabric) | `/volcano <v>`, `/volcano <v> delete` |

## 8. Inspect tool (`inspect`)

Core computes everything; hosts only show it.

```java
public enum InspectLayer { OVERVIEW, HEAT, WATER, GAS, LAVA, MAGMA }
public final class InspectSample {                   // mutable, reused; filled by Fields.sample + plumbing
    public int x, y, z; public BlockKind kind;
    public double temperatureC, peakC, climateC;
    public double co2Ppm, so2Ppm, h2sPpm;
    public double tableDepthM, saturation, steamFluxKgPerM2S;
    public double lavaThicknessM, lavaTemperatureC, lavaCrustM;
    public double magmaFraction, crystalFraction, silicaWt;
    public long volcanoUid; public String volcano;  public int reservoirId;
    public double chamberOverpressurePa, chamberFailurePa;  public FeatureKind feature;
}
public final class InspectSession {                  // one per player uuid; dropped on quit
    public boolean on; public InspectLayer layer; public boolean overlay; public int probeDepth;   // blocks below the target
    public final Pin[] pins = new Pin[8];            // position, label, ring buffer of 120 samples of the layer's value
}
public record InspectView(String actionBar, String barTitle, float barFraction, int barColour,
                          int[] markers /*x,y,z,colour …*/, List<String> panel) {}
public final class Inspector {
    public InspectSession session(UUID player);      public void quit(UUID player);
    public void toggle(UUID player, boolean on);     public void layer(UUID player, InspectLayer l);  public void cycle(UUID player, int step);
    public int pin(UUID player, int x, int y, int z, String label);   public void unpin(UUID player, int n);
    public InspectSample sample(int x, int y, int z);                 // also the web /inspect route and debug cell
    public void tick(long tick);                     // every inspect.updateTicks: look targets → views → Host.show / INSPECT packets
}
```

Every `inspect.updateTicks` (default 5) the inspector takes each inspecting viewer's look target
(ray of 100 blocks, fluids included, captured by the host in the `Viewer` snapshot), moves the
sample point down by the session's probe depth (so a chamber, a water table or a dike under one's
feet can be read live without digging or pinning; the action bar then starts with `-40 m`), samples
it, samples
pins every 20 ticks into their ring buffers, and builds the view. Layers and what they show:

| Layer | Action bar (vanilla) | Boss bar |
|---|---|---|
| OVERVIEW | `Etna | 312 C | table 14 m | SO2 3 ppm` | chamber pressure `12.6 / 30.0 MPa`, fraction P/P_fail, colour by alert |
| HEAT | `Heat 312 C (peak 640 C, background 21 C) | steam 0.8 g/s/m2` | temperature on a 0..1200 C scale |
| WATER | `Water table 14 m below | saturation 0.35 | boiling at 104 C here` | saturation |
| GAS | `CO2 5200 ppm | SO2 3 ppm | H2S 12 ppm | sulfur 4.1 kg/m2` | worst species against its damage limit |
| LAVA | `Lava 3.2 m thick, 1080 C, crust 0.4 m` | lava temperature |
| MAGMA | `Magma 54.1 wt% SiO2, 1068 C, 31 % crystals (lava) | reservoir #1` | crystal fraction against lock-up |

**Paper (vanilla clients)** — `TyphonToolEvents` rewritten: sessions keyed by UUID and removed on
quit; the tool is a recovery-compass-style item tagged in its `PersistentDataContainer`
(`typhon:tool = inspect`), not recognised by material. While holding it: right click = next layer,
sneak + right click = previous layer, left click = pin or unpin the looked-at block, scrolling the
hotbar while sneaking = probe depth up or down by one cell height (`PlayerItemHeldEvent` cancelled).
A left click with the tool never breaks the block: `PlayerInteractEvent` (left click block),
`BlockDamageEvent` and, for creative mode, `BlockBreakEvent` are cancelled while the tool is held;
on Fabric `AttackBlockCallback` returns `FAIL`. Without the tool the
commands do the same. Output: action bar (the layer's line), boss bar (title + fraction, one bar
per player, removed when inspect is off), dust particles outlining the target block and each pin
(colour from the layer's value), only sent to that player. `inspect pins` prints the comparison
table, `inspect watch` the change per minute of each pin. The recovery (succession) tool uses the
same tagged-item mechanism.

**Fabric** — the same core session. Mod clients (Hello received) get `INSPECT` packets and draw a
HUD panel with every layer's lines at once and the pins as rows with sparklines; scroll while
holding the tool and a keybind send `INSPECT_CONTROL`. Overlay: `INSPECT_CELLS` carries a 33 × 33
slice of the active layer around the target (quantised u8), drawn as translucent quads on the
blocks' top faces when `overlay` is on. It is included only if it is cheap to draw with the
existing client code; otherwise the packet and a no-op `ClientOverlayHook` are the hook and the
renderer comes with the rendering stage. Vanilla clients on a Fabric server get the action bar,
boss bar and particles through the same `InspectView`.

## 9. Protocol v2 (`visual`)

As built in S7: the byte layout is in the javadoc of `VisualProtocol`, which is the reference; the
differences from the table below are listed under "S7 as built".

As built later (block palette, step 14): the protocol is now `VERSION = 3`. It added `PALETTE(13)`,
the `palette.cells` entries of one section for clients with the mod. Its wire format is in
`VisualProtocol` and in `docs/v1/block-palette.md` ("Sending"). The rest of this section still
describes v2.

Channel `typhon:visual`, `VERSION = 2`, big-endian, `u8 type` + body. `HELLO(1)` is unchanged
(fixed across versions); `STATE(2)` keeps its body but its lava cells are now chosen per viewer.
`VisualMessage` permits the records below. Decoders validate every count against the remaining
bytes before allocating.

| Type | Direction | Body |
|---|---|---|
| `PART(3)` | both | `u32 stream, u16 index, u16 count, bytes`. Any encoded message over 32 KiB is split by `Chunker`; `Reassembler` caps a stream at 4 MiB and 64 open streams and drops a stream idle for 10 s. Replaces the refusal of states over 1 MiB. |
| `INSPECT(4)` | S→C | layer, target `i32 x,y,z`, `u8 kind`, `f32[]` values by fixed slot id (the `InspectSample` fields), volcano name, reservoir id, pins[] (pos, label, last value, 16 history samples) |
| `INSPECT_CONTROL(5)` | C→S | `u8 op` (ON, OFF, LAYER_NEXT, LAYER_PREV, LAYER_SET, PIN, UNPIN, CLEAR, OVERLAY_ON, OVERLAY_OFF, SUBSCRIBE, DEPTH), `i32 arg`; validated against the player's permission `typhon.inspect` and rate-limited (10 per second) |
| `PLUMBING(6)` | S→C | volcano uid, mode, supply rate, reservoirs[] (id, bbox, centroid, volume, P, P_fail, T, SiO2, crystals, gas fraction), dikes[] (id, state, polyline as i16 deltas, opening, breadth), sills[] (centre, radius, thickness), conduits[] (vent, length, radius, openness) |
| `MAGMA_CELLS(7)` | S→C | section key, shift, per cell `u8 m`, `u8 crystals`, `u8 silica`; only sections within range, sent when their version changed |
| `HEAT_SLICE(8)` | S→C | section key, shift, per cell `u8` log temperature and `u2` state (rock, mush, melt, void); sent when changed by more than one quantum |
| `GAS(9)` | S→C | patch key, sub-rectangle, per column cell 3 × `u8` log ppm + `u8` steam flux |
| `FEATURES(10)` | S→C | features within range: kind, stage, anchor |
| `EFFECTS(11)` | S→C | `WorldEffect`s (fumarole, steam, tremor) with position and intensity, for clients that render them themselves |
| `INSPECT_CELLS(12)` | S→C | origin, y, layer, 33 × 33 `u8` |

`VisualFeed.tick` plans per viewer: `Viewer(uuid, world, x, y, z, viewBlocks, modVersion,
subscriptions, lastSentVersion per key)`. Only volcanoes, sections and patches within the viewer's
view distance + 64 blocks; nearest first; content version per key so unchanged data is not resent;
at most `visual.bytesPerTick` per viewer per tick; a new Hello resets the versions (stateless
resync). `PLUMBING` and `MAGMA_CELLS` have no vanilla fallback and no consumer in this stage beyond
the inspect HUD's reservoir line: they are the hook for the later cross-section screens, encoded
and tested now so that the protocol version does not change again. Subsurface streams (`PLUMBING`, `MAGMA_CELLS`, `HEAT_SLICE`, `GAS`) are sent only to
viewers who subscribed (inspect on, or a later screen), so ordinary mod players pay nothing for
them. Snapshot building moves from the hosts (`FabricVolcano.snapshot`, Paper
`TyphonVisualChannel`) into core.

Selection: a player whose client sent Hello gets data packets and no fallback particles for what
the packets cover; everyone else gets the vanilla fallbacks (`Host.effect`, `Host.show`, real
blocks). The decision is per player and per effect kind (`Viewer.modVersion ≥` the version that
introduced the message).

## 10. Deletions

Core:

- `Clock.seconds(layer, ticks, speed)`; `LavaWorld`'s ownership of the clock (`started` gating).
- `MagmaSystemConfig`: `chamberVolumeM3`, `chamberDepthM`, `supplyRateM3PerS`, `wallStrengthPa`,
  `wallStrengthVariation`, `hostTemperatureC`, `coolingTimeS`, `crystalSettlingTimeS`,
  `degassingTimeS`, `conduitRadiusM`, the liquidus fields, `crystallisationIntervalC`,
  `atmosphericPressurePa`, `airDensityKgPerM3`, `waterDensityKgPerM3`, `forMagma`'s radius
  interpolation, `liquidusC`, `equilibriumCrystals`; the class itself after S6 (its remaining
  fields are settings).
- `MagmaSystem`: the `RandomGenerator`, `drawWallStrength`, `evolve`, `reachesSummit`, the pressure
  clamp; `EruptionDriver.opensOnFlank`, `reset(new Random())`, `tunables()` (S6).
- `LavaRheology.liquidusC/solidusC` bodies (delegate to `PhaseModel`); `LavaConfig.ambientC`.
- `VisualProtocol.MAX_BYTES` refusal path.
- `LavaField`'s own 500-block cap (`maxBlocksPerStep`), replaced by the LAVA share of `BlockWriter`.

Paper (`server-bukkit`):

- `volcano/VolcanoGeoThermal.java` (all of it; the lava-bucket pour handler moves to
  `TyphonWorlds`), `VolcanoVent.getHeatValue`, `VolcanoManager.getHeatValue`,
  `VolcanoVentStatus.getScaleFactor/getThermalScaleFactor` as effect gates (the status enum stays
  as the display of the core alert), the `geoThermal` JSON key in `Volcano`.
- `volcano/utils/VolcanoConstruction*.java` (7 files), `TyphonPlugin.constructionStatuses`,
  `VolcanoLogClass.CONSTRUCTION/GEOTHERMAL`.
- `VolcanoTremor`'s dead scheduled task, `explosionTremor`, `shouldIDoIt`, the status power table.
- `VolcanoAutoStart`: `canDoFlankEruption`, `seedFromVent`, `tunables` nodes, driver stepping (it
  becomes `VentBridge`, applying core `Tick` and `PlumbingEvent`s to the vent engines).
- `TyphonGaia`: random magma, `overpressurePa = wallStrengthPa`, its command handler.
- `TyphonCommand`, `TyphonCommandAction`, `TyphonDebugCommand`, `volcano/commands/*` (5 files),
  `VolcanoVentConfigNodeManager`, the `commands:` section of `plugin.yml`.
- `VolcanoMetamorphism.metamorphoseBlock/evaporateBlock` tables (moved to core `AlterationTable`;
  the tree and plant routines stay), `VolcanoSuccession.returnToNormalBiome` (empty stub),
  `VolcanoGeoThermal.createTuffRing` (dead code: it has no caller, so no behaviour is lost),
  `doSOxDamage`.
- `TyphonToolEvents`'s `Map<Player, Boolean>` and material-only tool test.
- Web: `VentConfigController`'s node manager path, per-vent `metrics/status/builder/record` routes,
  `statusScaleFactor` JSON field.

Fabric: `TyphonCommand` (replaced by `FabricCommands`), `FabricVolcano.step/stepLava/snapshot`
(core), the unconditional broadcast of every volcano to every mod player.

Docs: `.github/docs/volcano/geothermal.md` rewritten; every page naming old commands or nodes
updated (list in S6).

## 11. Tests and benchmarks

Core JUnit; benchmarks use `BenchmarkReport`, print numbers and never assert timings.

| Area | Tests |
|---|---|
| Phase, saturation | enthalpy ↔ temperature round trip and monotonicity; liquidus depression; IAPWS boiling points against table values; `plutonic()` limits |
| Heat (S1) | 1-D conduction against the erf solution on anisotropic cells; energy conserved (relative 1e-5 on the float field against double budget counters) across multi-rate faces, the datum, a domain seam and a save and reload; allocation halo and freeing; closed-form catch-up within tolerance of stepped decay; `speed.heatConduction` scales the result as time does for a pure conduction case; the joules a lava column loses to the ground equal what the heat field gains, and no column is read during a heat step; hot bottom boundary inside a source footprint and background outside; a wrongly assumed surface is corrected with the energy booked; step-size independence (1-tick vs 100-tick calls); layer round trip, another version set aside; runs with every section unloaded |
| Runtime, threads (S1, completed in S4) | a `TestWorld` that refuses every access outside `serve` of the owning chunk (the Folia contract): engines step, reads are requested and served, nothing touches the world from `tick`; `FieldView` equals `Fields` one tick later and is readable without the lock from another thread; world slices of `budget.tickMillis` sum to the total; a chunk load performs no bulk read |
| Water, steam, gas (S2) | a bucket of water and a 3-block puddle are not fixed heads, a lake is; a fully flooded cave gives a one-sided constraint; a steam column crossing sections of different rate classes conserves energy; each `speed.*` multiplier changes the time to a steady state and not the state; steady head between two fixed heads (analytic parabola); mound relaxation; budget imbalance at rounding level; input priority (surface > aquifer > recharge); sleep and wake; cave observer finds a flooded cave and a lava pocket; boiling latent-heat balance; heat pipe moves energy upward; no boiling above the critical point; gas mass budget closes; CO2 pools in a bowl; scrubbing yields sulfur mass; `speed.hydrothermal` and `speed.gasDiffusion` scaling; minimal inspect line equals `Fields` |
| Plumbing (S3) | dike arrests by toughness, by neutral buoyancy at the stone/deepslate step, by freezing; parameter sweep of crust densities and magma water (report + assert that all three outcomes occur in the sweep); a warmer path travels further; a dike from a body denser than its walls leaves sideways and a lateral dike erupts down-slope; sill volume law, rim freezing and laccolith thickening; a thin sheet keeps its own temperature, freezes after `t_s` and hands exactly its volume and enthalpy to the cells; repeated sills at high supply build a reservoir, at low supply only a pluton (both directions); the same run at `speed.plumbing` 1 and 1000 gives the same body at 1/1000 of the time (within tolerance) and the same eruption volume; pooled reservoir: cost per step independent of cell count, energy exchanged through pool faces conserved, un-pooling restores per-cell state; hysteresis prevents relabel thrash at a mushy margin; two volcanoes' bodies merge into one reservoir; dike cap hit keeps the overpressure; simulated incubation time within a factor of 3 of the closed form; assimilation raises silica, lowers T, conserves energy and SiO2/H2O/CO2/S mass to 1e-6; cooling: crystals rise, the reservoir leaves the list, cells end plutonic by silica; merge and split labelling; connection relaxation exact at any step; a dynamics eruption starts only through a surface-reaching dike and off-summit arrival raises `FlankBreakout`; groundwater inflow makes the classifier say PHREATOMAGMATIC; manual feed delivers the configured flux for effusive and explosive styles, is booked as `manualIn`, never ends by itself and feeds heat and gas; `start … reservoir` erupts and ends by physics; a pressurised body ruptures in manual mode too (no longer: S6 holds the dikes in manual mode; the manual-start tests of 2026-12-11 replace the manual-feed ones); mode switch keeps state and the stated conduit rules; ageing with hydrothermal held steady equals stepping the same time with hydrothermal off; an ageing job survives a save and reopen; aged eruptions are recorded and write no block; a site in a world with no lava level; volcano.json format 2 round trip; no `Random` in new packages (grep test) |
| Expression (S4) | lava inside, magma-block margin, pluton after cooling, baked aureole; block count equals volume; `holds` true exactly for shown lava; write budget shared and respected, with every class getting its share during a large eruption; nothing is held for unloaded sections and they catch up when observed; a conduit and a 1 m dike are drawn as continuous blocks; ore melts like the rock around it; removing display blocks never debits more than the sheet holds; reconcile: mined lava lowers `m` and `h`, changed pluton is released, water contact is consumed; breach fills a cavity and withdraws volume, a locked body does not flow; unverified sections stay closed |
| Geothermal (S5) | each feature appears from fields only and retires; determinism (same inputs → same features); sulfur blocks equal deposited mass at the display thickness; features do not align to the cell grid on sloping ground; pool support blocks give the vanilla states (game test); `EffectRules` and `GasHazard` limits; sea water is never removed; `AlterationTable` covers the legacy table including stone and copper |
| Commands (S6) | unique paths and permissions; every node has help; dispatch and completion goldens; chat reply and web `Reply.data` come from one executor; generated `plugin.yml` permissions equal the tree; `docs` command table generated from the tree and compared (like `SettingsDocTest`); old names are not accepted; every command runs from a console sender when given `at …`; settings and nodes never share a prefix |
| Inspect, protocol (S7) | session lifecycle, pins and ring buffers; probe depth; sample equals `Fields`; v2 round trip of every message; `PART` reassembly of a 3 MiB state; hostile lengths and stream floods; feed range filter, versioning and byte budget; fallback selection by `modVersion` |
| Hosts | Fabric game tests: chamber lava does not flow or ignite; digging into a pressurised body breaches; magma survives save and reload; potent-sulfur pool, periodic and continuous geyser states; `/volcano` tree registered; inspect packet reaches a mod client. Paper: existing tests keep passing; a MockBukkit-free unit test of `PaperSender`/`AlterationTable` id lookup |

Benchmarks: `HeatFieldBenchmark` (ns/cell, section steps per ms, quiet and plume-active, 10k
sections), `GroundwaterBenchmark` (100k columns), `GasFieldBenchmark`, `PlumbingBenchmark`
(labelling of 50k cells, 32 dikes, 50 volcanoes; time to first reservoir and ageing cost for the
defaults), `ExpressionBenchmark` (blocks per ms, `readSection` cost, `holds` ns),
`GeothermalBenchmark`, `FieldsBenchmark` (ns per query), `CommandBenchmark` (dispatch and
completion), `InspectBenchmark`, `VisualFeedBenchmark` (100 viewers), `SubsurfaceWorldBenchmark`
(50 volcanoes for one simulated hour: ms/tick p50 and p99, MB).

## 12. Implementation steps

Seven steps, in this order. A large step is delivered in **parts**, each its own commit (or
commits) with the full build green (`./gradlew build`, including the Fabric game tests) before it;
a part never leaves the tree in a state the next part must repair. A step appends an "as built"
note to this document where it had to differ.

Debugging is available from the first step, because the inspect tool and the command system come
late: S1 gives `Diagnostics` (cell values and engine statistics) through each host's existing debug
command, S2 adds a minimal live inspect line (action bar) for heat, water and gas, and S7 completes
the tool. Greps in acceptance criteria run over tracked files (`git grep`), so stray copies under
untracked folders such as `.claude/worktrees/` do not count.

The three questions that shape S1's interfaces are decided above: the threading model (1.1, 3),
the heat bottom boundary (2.2) and the energy booking between lava and the heat field (2.2).

### S1 — subsurface grid and heat field

Scope: `engine` (`Engine`, `EngineStats`, `EngineSet`, `StepBudget`, `WorldService` for reads and
observations, `Diagnostics` with a hook in each host's existing debug command; `BlockWriter` is S4),
`FieldView` with its ground-temperature part, `Domains` and `SurfaceModel` (`field.surface`), the
fast `readSection` paths on both hosts, the world slice of `budget.tickMillis`, the setting
`speed.plumbing` with the conduction accessor, the
runtime clock, `field` (`ScaleDomain`, `CellGrid`, `RockTable`, `PhaseModel`, `WaterSaturation`,
`CylinderConduction`, `Fields` with the heat part), `heat` (conduction, Robin top, background,
bottom boundary, `LavaWorld` as a `HeatSource` with the closed Robin face under lava, `HeatSource`/`HeatSink`, rate classes, due heap, pairwise faces, lazy catch-up,
speed multiplier), `HeatLayer` (`heat.cells`), `HostWorld.readSection` and `climate` on all five
implementations, the read-only `BlockKind` additions (`DENSE_ROCK, SEDIMENT, SOIL, SAND, GRAVEL,
CLAY, ICE, SNOW`) with both hosts' mappings and exhaustive `ground()` switches.

Files: new `core/src/main/java/.../core/{engine,field,heat}/*`; changed
`world/WorldRuntime.java` (clock, `engines`, `heat`, `fields`, tick, blockChanged, sectionLoaded,
save), `lava/LavaWorld.java` (reads the runtime clock; `ambientC` → climate),
`store/WorldFile.java` (format 2, `clockS` always), `settings/Settings.java` + `Clock.java`,
`platform/{HostWorld,BlockKind}.java`; hosts `server-bukkit/.../TyphonHost.java` (`BukkitWorld`),
`fabric/.../FabricWorld.java`; tests `core/src/test/.../testing/{TestWorld,TerrainWorld}.java`,
new `field/*Test`, `heat/*Test`, `heat/HeatFieldBenchmark`; `.github/docs/settings.md`.

Acceptance: the S1 and runtime tests of section 11 pass, including the Folia-contract test world;
`heat.cells` and `field.surface` survive a save and reopen (S1 wires its own layers);
`Diagnostics.cell` and `.engines` print in game on both hosts; `HeatFieldBenchmark` writes its
report, including `readSection` cost per section; a world with
no volcano allocates no heat section and the heat engine costs nothing per tick; an in-memory
world (`store == null`) works; `WorldRuntimeTest`/`LavaStoreTest` pass with the promoted clock;
both hosts build and their existing tests pass.

#### S1 as built

Where the code differs from the text above, and why. Later steps build on what is here.

- **Enthalpy is stored above the background.** `HeatSection.h` is the cell's volumetric enthalpy
  minus that of its background temperature, and conduction acts on θ = T − T_bg. Reason: with the
  absolute value a cell at its background holds ~1e9 J/m³ in a float, the geotherm is not exactly
  steady, a changed surface estimate would need a re-base of every cell, and "at background" could
  not be tested as `h == 0`. As built the geotherm is exact, an untouched section is exactly zero,
  and re-shaping a section changes `bg[]` only. The phase model is still exact: temperature is
  `PhaseModel.temperatureC(H(T_bg) + h)`, with a linear fast path below the solidus. Consequence
  for S2 and S3: energy in the books is "above background"; a magma cell's `h` is large and its
  temperature goes through the same inverse.
- **Float rounding is booked, not assumed small.** `HeatBudget.roundedJ` counts what every write of a
  float cell lost or gained. `expectedJ()` therefore closes against `energyJ()` to double precision
  (tests: 1e-9 of the gross flows); the rounding itself stays under 1e-5 of the flows in transient
  cases and reached 3e-5 in a section driven at a steady state for 50 000 steps (a change far below
  a cell's ulp does not register, always in one direction). The acceptance figure "1e-5" is met by
  the books, and by the rounding except in that case.
- **`ScaleDomain` is a class with an id**, kept in `Domains` (`world.json` `domains[]`: id, owner
  uid, the four scale values, shift, `sections` reference count). A domain is dropped when it has no
  owner and no section. `conductionSpeed()` follows the volcano's settings layer, the world's once
  the volcano is gone. Where no volcano is, sections take a world-level ownerless domain made from
  the world's own scale on first use; where that scale cannot be resolved, heat is rejected and
  booked (`rejectedJ`).
- **`world.json` format 2** also holds `heatBudget` (the counters above, and `storedJ`: what the
  field held at the save), so conservation can be checked across restarts and while regions of the
  field are on disk only: `HeatField.energyJ()` is what is in memory plus what was evicted or not yet read. The clock runs in every world but is written only while the world has a
  volcano or a field domain: a world Typhon does nothing in still gets no folder.
- **`PhaseModel.PlutonicRock`** (GABBRO, DIORITE, GRANITE, each with its volcanic `BlockKind`) stands
  in for the plutonic block kinds, which are write kinds and come with expression in S4.
- **`SurfaceModel`** stores per 4-block column cell the observed top (through one representative
  column, `(x & 3) == 2 && (z & 3) == 2`) and a wet bit, and per chunk the climate in °C and the
  downfall. It is fed by every open column `WorldReads` stores, and by `WorldService` surface
  requests. An unobserved column is estimated (table 2.12).
- **`HeatSource` has `covers(x, z)` / `coversAny()`**: how the heat field learns that lava lies on a
  column and closes its Robin face there. `LavaWorld` books the loss to the ground per lava cell
  (`owe`) and hands it over in `deliver`; a frozen column's sensible heat above the rock cell's
  temperature is handed over once. `lava.heat == null` (a `LavaWorld` outside a runtime) books nothing.
- **`LavaConfig.ambientC` is gone**; `LavaWorld.ambientC(x, z)` asks the runtime (`airC`: climate
  minus the lapse over the observed ground), 25 °C standalone.
- **Catch-up**: a section is caught up in closed form only when it is more than `maxLagS` *and* more
  than 8 of its own steps behind, and only if nothing fed it since its last step; a fed section that
  far behind skips the time, counted in `EngineStats.skippedS`. Sections of a region on disk are
  queued at open and read over the first steps inside the budget (and on demand by `section()`).
- **A section that remembers a peak is never freed**; once relaxed its remaining energy is booked
  (`relaxedJ`) and zeroed, so its later steps conduct nothing. Known limit: it still takes an empty
  step at its stability interval and keeps its region in memory.
- **The bottom boundary** acts at `bottomY` = the world's `minY` (none in a world without a vertical
  range); the observed lava level is not used, because a world without natural lava has none and
  surface lava near the first vent can be taken for it (seen in the Fabric game test world). It is
  only evaluated in sections that exist, and a section over a footprint is stepped even while it
  holds nothing. Until S3 supplies `HeatField.Bottom`, the bottom is at its background everywhere.
  Since S8 the field also makes those sections exist over every footprint (see the S8 note,
  "Footprint sections"); a section the base heats counts as fed, so it is never relaxed away.
- **`Fields.temperatureC`** interpolates θ bilinearly between cell centres within a layer;
  `HeatField.temperatureC` is the raw cell. `FieldView.groundC` is NaN where the ground is not
  warmed (table 2.12).
- **Threading**: `WorldRuntime.tick(ticks, sliceNanos)` is simulation only; `serve(chunkX, chunkZ)`
  is the only world access of the engines and is called per owned chunk (Folia: one
  `RegionScheduler` task per `service.pendingChunks`), `serveAll()` on hosts with one world thread.
  A read that finds its chunk unloaded waits for `chunkLoaded`, which only sets a flag.
- **`HeatField.halo`** (default true) is a test switch: false makes the field a closed box of the
  sections it has, for the analytic tests. Never set in a world.
- **Not re-booked**: a change of `rock.crustSilica` at run time changes the solidus of cells without
  touching their stored enthalpy; below the solidus that changes nothing.
- **Benchmark** (`build/reports/benchmarks/heat-field.txt`, OpenJ9 27, one thread): 16 ns per cell
  step in 4096-cell sections, 47 to 65 ns in 256-cell (vanilla) sections where the faces between
  sections dominate; 60 to 80 section steps per ms; a tick with no section 50 ns; `sectionObserved`
  12 µs (vanilla). `readSection` on the real hosts is logged by the Fabric game test: about 100 µs
  per non-empty section on Fabric (4096 `getBlockState` calls), so the service reads a handful of
  sections per tick inside its 0.5 ms; a palette-wise read is the obvious next step if S2's cave
  reader needs more.

### S2 — groundwater, hydrothermal transport, gas field

Scope: `water` (`Groundwater`, `WaterPatch`, `WaterLayer` `water.columns`, `WaterBudget`,
`Shallow`, `CaveObserver` with the `aquiferY` and `lavaPocketY` `WorldReads` channels and the
`lavaPockets` list in `world.json`), permeability from `RockTable`, hydrothermal advection,
Nusselt convection, boiling and the steam heat pipe inside `HeatField`, `gas` (`GasField`,
`GasPatch`, `GasLayer` `gas.surface`, `GasSpecies`, `GasBudget`, subsurface path with scrubbing,
surface layer with dense-gas drift, `ppm`), `GasHazard` limits, the water and gas parts of
`Fields` and `FieldView`, persistence wiring of `water.columns` and `gas.surface`, a minimal
`Inspector` (one session per player, layers HEAT, WATER and GAS, action-bar line through
`Host.show` (as built: through `Inspector.Display`, see below), toggled from the hosts' existing debug command; S7 replaces the toggle and adds the
rest), optional `HostWorld.aquiferLevel` (default only; Fabric generator query only if cheap).

Files: new `core/.../{water,gas}/*`; changed `heat/HeatField.java`, `field/Fields.java`,
`world/WorldRuntime.java`, `world/WorldReads.java` (only if a channel helper is needed),
`store/WorldFile.java`, `settings/Settings.java`; tests and `GroundwaterBenchmark`,
`GasFieldBenchmark`; `.github/docs/settings.md`.

Acceptance: the S2 tests pass; a hot source placed through `HeatSource` under a water table
produces steam flux at the surface within simulated days while pure conduction alone does not
(test); water and gas budgets close; no water block is written by anything; benchmarks report.

#### S2 as built

Where the code differs from the text above, and why. Later steps build on what is here.

- **The groundwater solver is explicit, not red-black Gauss–Seidel.** Each step computes every face
  flux from the heads at the start of the step and then applies them (`Groundwater.flux`), at half
  the stability limit. Reason: the flux form conserves water to rounding with no residual, which
  two Gauss–Seidel sweeps do not, and a first sequential pairwise version gave an effective
  transmissivity about 7 % off the analytic parabola between two fixed heads; the explicit form is
  within 0.01 m of it. The `AQUIFER_FLOOR` projection is applied after each step and its water
  booked. A late patch advances at most 4 base steps per look (2.12); a quiet one doubles its step.
- **Patches** are 256 × 256-block region columns with `(256 >> shift)²` cells. A patch exists where
  the heat field has a section (`HeatField.onSection`), where water was withdrawn or a query made a
  claim; elsewhere `headM` answers from the initial estimate without storing anything. Heads are
  doubles (a float head loses millimetres at y 300). A cell whose floor was never observed is
  `ASSUMED` and held at its estimate; an edge without a neighbouring patch sees the far-field head
  (2.12). Flags that depend on observations (water bodies, aquifers, kinds) are derived again when
  a patch is marked stale, at the next engine step, inside the budget.
- **Water bodies** are tested on `SurfaceModel` cells (4 blocks) with a bounded flood fill up to
  `water.minBodyCells`; the level is the observed floor plus the standing depth. `CaveObserver`
  asks for the surface of every chunk it reads again, so a lake found later reaches the patch.
- **Transmissivity** is a closed form: the surface kind's K down to `water.weatheredDepth`, generic
  crust with the depth curve below; no `pow` in the step. The heat lattice's material column is
  *not* used for it (the design said it would be where a section exists): a patch cell spans many
  sections and reading them per step was the largest cost in the first benchmark. Known limit: a
  buried impermeable or very permeable body does not change the lateral flow. The hydrothermal
  pass does use the lattice materials, cell by cell.
- **`speed.hydrothermal`** scales K, the vapour mobility and the recharge (otherwise a sped-up
  aquifer drains against unscaled rain), and the convective part of the Nusselt conductance; the
  Rayleigh number uses unscaled properties. Section 2.4 is corrected.
- **Boiling is a pulse per look.** The steam pass runs at the patch's look (about an hour, 2.12),
  so `Shallow.steamFlux` is the flux of the last pass and can read 0 between pulses.
  `HeatBudget.steamJ` and `WaterBudget` hold the totals. S5 features must average over time or read
  the budget, not sample the flux once.
- **Shallow temperature** includes the latent heat of the steam that leaves through the surface and
  is capped at the boiling point there; the balance of 2.3 counted condensed steam only.
- **Scrub length** is the saturated path minus the boiling height: a column boiling to the table
  scrubs nothing, which is what lets SO2 through a dried-out vent.
- **Gas transit is stepped by the gas engine**, not inside the steam pass: it reads the water
  engine's steam flux, `scrubLengthM` and `pathConductivity` for the column. Reason: the engines
  keep separate budgets and clocks, and gas without steam needs the pass anyway. The cadence and
  the tail rule are in 2.12. Masses are doubles; sulfur and acid dose are floats per m².
- **Gas layer**: one clock for the whole layer, in-place pairwise face exchange inside the box that
  holds gas (the box grows by one cell per step where gas reaches its edge). Known limits: the
  sequential order biases the effective diffusivity by a few per cent; the layer does not cross
  between patches of different cell size (the face is closed). A freed patch books what it held as
  ventilated. Gas with no volcano (`uid 0`) has its own budget.
- **`GasHazard`** returns a level (`NONE`, `NAUSEA`, `DAMAGE`) from ppm; `FieldView.gasLevel` holds
  it per column for other threads (`setGasLevel` is the writer). No effect is applied yet (S5).
- **`water.scanSectionsPerTick` limits every bulk read** of the tick in `WorldService.newTick`, not
  only the cave walk. Heat's own requests and changed sections have priority 1 and are served
  first, so the walk cannot starve them. Review fix of S7: a chunk whose reading began in a tick
  is read to the end in that tick (Paper snapshots the whole chunk for a read), past the limit.
- **`world.json` format 3**: `lavaPockets` (x, y, z, blocks; at most 256), `gasBudgets` (per uid),
  and `heatBudget.steamJ`. `water.columns` holds head, flags, aquifer level and the budget per
  patch; `gas.surface` holds layer, transit, sulfur and acid sections, each only when not empty.
- **Inspector display is a sink** (`Inspector.display(Display)`), not `Host.show`: the Fabric mod
  has no `Host` object and Paper must send from the player's own scheduler. Each host sets the sink
  and reports looks with `Inspector.look(uuid, layer, hasTarget, x, y, z)`. The toggle is
  `/typhon debug inspect [heat|water|gas|off]` on both hosts.
- **`HostWorld.aquiferLevel`** has the default only (`UNKNOWN`); no host answers it. A generator query on Fabric was not tried.
- **Benchmarks** (`build/reports/benchmarks/groundwater.txt`, `gas-field.txt`, OpenJ9 27, one
  thread): groundwater 31 to 43 ns per column step, 100 000 quiet columns 116 ns per tick; the
  hydrothermal pass 41 to 50 ns per cell with every column hot; gas layer 76 to 110 ns per cell
  step; a world with no gas 48 ns per tick.

### S3 — magma plumbing, replacing the lumped model, control modes

Three parts, each green and committed on its own:

- **S3a, behaviour-preserving refactor.** `PhaseModel` adopted by `LavaRheology` and the conduit
  (tests re-baselined), `Magma` with CO2 and sulfur, `VentOutput` species, `MagmaFeed` with
  `ManualFeed`, `MagmaSystem` as the per-conduit integrator, `EruptionDriver` stepped by the
  `plumbing` engine, `ControlMode`, `VolcanoRecord` format 2. After S3a every volcano runs on
  `ManualFeed` (and a `MeltSource`-fed conduit standing in for the old chamber in dynamics mode);
  manual eruptions behave as before. The `MagmaSystemConfig` fields that the table of 2.7 removes
  go here, and `.github/docs/volcano/config_nodes.md` loses their rows in the same commit, so the
  reflected node list, the web UI (which lists whatever is reflected) and the docs stay true
  between S3 and S6.
- **S3b, formation.** `Site`, `MeltSource`, `Sheet`, `Dike`, `Sill`, `DikeMechanics`, `MagmaCells` +
  `MagmaLayer`, `ReservoirFinder`, `Reservoir` with `Pool`, `MagmaTransfer`, `ConduitState`, heat
  and gas coupling, `speed.plumbing` on the plumbing side, `start`/`stop`/`pause` semantics of 2.8,
  `intrude`, `plumbing freeze`.
- **S3c, history and unrest.** `AgeJob` (private copy, worker thread, persistence), `SiteSurvey`
  and Gaia, `Deformation`, `Seismicity`, `PlumbingEvent` handling on both hosts.

Scope: `plumbing` (everything of 2.6–2.8: `Site`, `MeltSource`, `DikeMechanics`, `Dike`, `Sill`,
`MagmaCells` + `MagmaLayer` `magma.cells`, `ReservoirFinder`, `Reservoir`, `MagmaTransfer`,
`ConduitState`, `MagmaFeed`, `ManualFeed`, `Deformation`, `Seismicity`, `PlumbingEvent`,
`ControlMode`, `SiteSurvey`, ageing), `CrustColumn`; `Magma` with CO2 and sulfur; `VentOutput`
species; `VentEnvironment.aquiferInflowKgPerS`; `Conduit.solve(ConduitInput …)`; `MagmaSystem` as
the per-conduit integrator; `PhaseModel` adopted by `LavaRheology` and the conduit (tests
re-baselined); `EruptionDriver` stepped by the `plumbing` engine, persistence of the trimmed
`magma` section; `VolcanoRecord` format 2 (`mode`, `vents[]`, `plumbing`); `WorldVolcano.plumbing`;
heat coupling (`HeatSource` for conduits, `intrude`, wall flux); gas coupling (outgassing, vent
species). Hosts: mechanical edits only — Paper `VolcanoAutoStart` reads `Plumbing.lastTick()` and
events instead of stepping the driver, flank vents come from `FlankBreakout`, `TyphonGaia` creates
a site and ages it; Fabric `FabricVolcano` likewise. The remaining `MagmaSystemConfig` doubles stay
reflected under their old node names until S6 (S3a keeps the docs page in step, above).

Files: new `core/.../plumbing/*`, `field/CrustColumn.java`; changed `physics/*` (all),
`driver/EruptionDriver.java`, `lava/LavaRheology.java`, `store/VolcanoRecord.java`,
`world/{WorldVolcano,WorldRuntime}.java`, `settings/Settings.java`; hosts
`server-bukkit/.../volcano/vent/VolcanoAutoStart.java`, `TyphonGaia.java`,
`volcano/lavaflow/VolcanoLavaFlow.java` (Magma constructor), `fabric/.../FabricVolcano.java`,
`TyphonMod.java`; tests `physics/MagmaSystemTest`, `driver/EruptionDriverTest`,
`world/WorldRuntimeTest`, `store/WorldFilesTest`, `lava/LavaFieldTest` re-baselined, new
`plumbing/*Test`, `PlumbingBenchmark`; `.github/docs/settings.md`.

Acceptance: the S3 tests pass, in particular formation in both directions, conservation, the
neutral-buoyancy sweep and "no `Random`"; a fresh dynamics volcano has no reservoir and no
eruption until a dike has built one or reached the surface; manual `start`/`stop` and style still
work on Paper as before (existing manual tests and a new parity test, already at the end of S3a);
the benchmark prints time to first reservoir, the silica drift over `gaia.siteAge`, the
time-scale separation ratio at the default `speed.plumbing`, the cost of one large sill pulse and
the ageing cost for the defaults, and `gaia.siteAge` and `speed.plumbing` are confirmed or changed
with a note.

**S3 as built** (one commit; what differs from the text above and from 2.6–2.8, and why):

- **Magma is cells of the heat field.** `MagmaCells` is a sidecar of the heat sections (magma
  fraction, composition, flags, body label); the enthalpy is the heat field's own, by the volcanic
  `BlockKind` law of the magma's silica. There is no second energy store and no `HeatSource` for
  intrusions: `MagmaCells.intrude` gives the cell the magma's law first and then adds the magma's
  enthalpy over the rock's it replaces, so a cell that is all magma is at the magma's temperature.
- **Frozen magma is rock.** A cell below its magma's solidus is emptied (`frozen` in the budget is a
  real sink, not a note) and its rock melts again like any rock (`assimilated`). The first version
  kept frozen magma as magma: repeated dikes along one plane then filled its cells for good and
  later dikes had nowhere to go (most of the supply was booked as `breached`). The budget identity
  is `supplied + manualIn + heldIn + assimilated = held + erupted + breached + removed + heldOut + frozen`.
- **Sheets.** Dikes and sills own their enthalpy until they are handed to the cells. Their heat goes
  to the cells they cross on a geometric schedule of their age, and only into cells colder than the
  sheet, each by how much colder it is (a uniform share heated the hot cells next to the source
  above the magma's own temperature). A conduit's wall loss is bounded the same way.
- **Dike tip closure (2.6 corrected).** The doc's closure dropped the feed's overpressure with the
  dike's height over its breadth; with it no dike got further than one breadth from the source in
  cold crust. As built: a dike that is open to the body it left feels that body's overpressure plus
  the buoyancy of its whole column (Lister & Kerr 1991), grows by what the body can give, and waits
  (attached, cooling) when the body has nothing; only a dike whose body is gone rises on its own
  head with a closing tail (Weertman 1971). The flow is driven by the tip overpressure over the open
  length. A blade is taken no broader than it can grow tall (the depth of its base): a closure.
- **Sills open where the overpressure exceeds the rock's strength by most**: at the tip in rock the
  magma is buoyant in all the way, at a density step the dike rose past (the level of neutral
  buoyancy) otherwise. The doc opened them at the tip, where the overpressure of a dike that
  overshot the step is nearly zero, so no sill ever opened at one.
- **The dike cap** (`plumbing.maxMoltenDikes`) hands the coldest waiting dike to the cells instead of
  holding the pressure in: held in, the source's overpressure grew without bound (GPa).
- **Reservoirs** are a flood-fill relabel only when membership changed, refreshed once per heat
  step; the pool's composition is authoritative for its pooled cells; pressure by bisection with the
  exsolved gas. A body drawn below what its cells hold passes that deficit to its heir on a relabel.
- **Holds** (owner decision): `holdDikes`, `holdConduit`, `holdPressure`, `holdState`, saved with the
  object they constrain, booked as `heldIn`/`heldOut`. `holdState` puts every cell of the body back
  at the held temperature each refresh; the heat is the hold's and is not booked.
- **Sprint replaces `AgeJob`** (owner decision): in place, on the server thread, inside the
  plumbing's budget; the pace is a power of two aiming at 1/50 of the source's repose per step (at
  most 1e7 s), halved while the heat field lags more than 60 s; silent (no gas, no quakes, no
  blocks), eruptions recorded as `agedEruptions`. No private copy, no worker thread.
- **Hosts.** `EruptionDriver` is the conduit constants and the owed-block accounting only; hosts
  read `Plumbing.poll(vent)` and `drainEvents`. A created volcano is `MANUAL`; Gaia sets `DYNAMICS`,
  takes the site's magma and supply from `SiteSurvey` (a hash of the world's seed and the column, no
  generator) and sprints `gaia.siteAge`. Paper's legacy style presets (`erupt:autoconfig`) and the
  random flank vent of `openFissure` are deleted (review fix of S7). `Seismicity` is not a class: quakes are
  `PlumbingEvent.Quake` from the dike tips (`unrest.hypocentresPerKm`).
- **`scale.underground` 40 m/block, `speed.plumbing` 1** (owner decisions): tests written for the old
  defaults pin the old values; the lava persistence test's tolerance is relative now (the lava's
  melt curve is `PhaseModel`'s).

Measured (`PlumbingBenchmark`, one volcano, a 1e9 m³ source under a density step, 3 m³/s): first
reservoir after 1.8 y of volcano time; a sprint lives about 1e6 s per world second there and costs
4.6 ms per tick (2.7 s of wall time per volcano year), so `gaia.siteAge` = 10 000 y is hours for
that volcano and minutes for a default one (1e10 m³ source at 0.05 m³/s: the pace cap of 1e7 s per
step applies, about 3e4 steps); silica of the most evolved body 61 wt% from a 50 wt% supply within
4 y (assimilated crust, not fractionation); one sill pulse of 1e9 m³ cost one 74 ms tick before S8.
Since S8 the crust that pulse breaks is a cascade of about a million stress cells, so the benchmark
ticks it within `budget.tickMillis`, as a server does. A filling
source alone costs under 1 µs per tick; the volume books close to 2e-8 of the supply.
`gaia.siteAge` and `speed.plumbing` are kept as decided.

Known limits: the breadth of a dike and the radius of a sill are closures, not solved; one crust
column (the site's) stands for the whole domain; `StyleSolver` without an intensity returns the configuration deepest
inside a style, which for Hawaiian is a flood (1e10 kg/s): callers should pass an intensity; with a
strong supply and buoyant crust the conduit stays open and eruptions follow each other without a
chamber, which is what the physics says but makes for a busy volcano; sprint cost goes with the
number of source cycles, not with the years.

### S4 — block expression, both hosts

Two parts:

- **S4a, one writer.** `BlockWriter` with class shares and no parking, `WorldService` completed for
  writes and alterations, `LavaField.sync` rerouted and lava stepping moved into the `lava` engine,
  `FieldView.holds`, both hosts' fluid hooks on `FieldView`. This is the Folia-sensitive part: it
  includes the two-region lava front test of 1.1 and records which lava arrangement was kept.
- **S4b, expression.** `express`, reconcile through the observer, `Breach`, `AlterationTable`, the
  writable kinds, the game tests.

Scope: `engine/BlockWriter` (shared budget, parking, `LavaField.sync` rerouted, lava-field
stepping moved into the `lava` engine of `WorldRuntime.tick`), writable `BlockKind` additions
(`GABBRO, DIORITE, GRANITE`, read-only `ORE`) on both hosts, `express` (`BlockExpression`, `shown`
mask, change queue, `holds`, reconcile, `blockChanged`, water contact, `Breach`),
`AlterationTable` + `Alteration` + `HostWorld.alter` on both hosts (`BAKE`, `CONTACT`),
`FieldView.holds`, the `shown` part of `magma.cells` (earlier layers were wired by their own
steps), delete and re-scale through `Domains`, viewer positions set on the runtime by the host
(`WorldRuntime.viewers`, snapshots only, for write priority). Paper: `TyphonWorlds` suppression hooks on `FieldView.holds`, fire
events, bucket rule; `VolcanoLavaFlow` no longer steps fields or calls metamorphism itself.
Fabric: mixins on `FieldView.holds`, `FabricWorld.alter`, game tests.

Files: new `core/.../express/*`, `engine/BlockWriter.java`; changed `lava/{LavaField,LavaWorld}.java`,
`plumbing/{MagmaCells,MagmaLayer}.java`, `platform/{HostWorld,Host,BlockKind}.java`,
`world/WorldRuntime.java`; `server-bukkit/.../{TyphonWorlds,TyphonHost}.java`,
`volcano/lavaflow/VolcanoLavaFlow.java`, `volcano/intrusions/VolcanoMetamorphism.java` (table
moves out); `fabric/.../{TyphonMod,FabricWorld,FabricVolcano}.java`, `mixin/*`,
`fabric/src/gametest/.../TyphonGameTest.java`; tests and `ExpressionBenchmark`.

Acceptance: the S4 tests pass; Fabric game tests: chamber lava neither flows nor ignites, a dug
breach extrudes, magma survives save and reload and an unloaded region catches up on load; total
blocks written per tick never exceed `world.blockWrites` and each class gets its share (test with
lava and magma writing at once); no listener takes the world lock (test: every hook reads
`FieldView`); the lighting cost per 1000 lava blocks is reported.

**S4 as built** (what differs from the text above and from sections 1.1, 3 and 5, and why):

- **The lava arrangement kept: the engine.** The fields are stepped by the `lava` engine inside
  `WorldRuntime.tick`, after `plumbing` and before `heat`, and touch no world there
  (`LavaField.advance`; `LavaField.step(HostWorld, s)` remains for a `LavaWorld` used on its own
  and throws inside a runtime). A column that is not cached reads as a wall and is asked for
  (`WorldReads.defer`), and is read when its chunk is next served; to pay for that tick of latency a
  cell that meets an unread neighbour asks for `clamp(ceil(elapsed / dt), 1, 4)` columns beyond it.
  `LavaRegionsTest` runs the same flow down a slope across chunk borders on a host with one world
  thread and on one where every read and write is made by the task of its chunk (any other access
  fails the test): after 900 ticks both fronts are at the same block, with the same 5078 cells, and
  were so at every look. The fallback (`EngineSet.stepOnly("lava")` under the region's thread) was
  not needed and is not wired.
- **Parking is kept for lava, as the field's own sync state.** A lava cell whose column is closed
  (not loaded, protected, not read yet) waits in the field's `parked` lists as before S4; that is
  "the lava field's own sync state" of section 3, not a queue of the writer. `BlockWriter` itself
  holds only the blocks of chunks that are flushed in the same tick (`serve`) and tells each class
  what became of them (`Receipt`: written, or refused because the block was not open or not what
  the mode asks for). A refused molten lava cell is drawn again; refused *rock* of a lava cell is
  lost on a region host (its chunk unloaded between the tick and its task), which is counted
  (`LavaWorld.refusedRock`) and not repaired. Limits of a region host, stated: the staggered
  terrain refresh runs only in `serveAll`, and stored lava is adopted chunk by chunk as chunks
  load (`LavaWorld.adopt(world, cx, cz)`, named by `WorldRuntime.pendingChunks`).
- **Shares.** An allowance is the budget less what is queued and less what each other class is
  expected to take of its own share, which is what it asked for in the last tick (queued plus
  `unmet`). So a class has its share from the tick after it starts asking, and one that asks for
  nothing leaves it. Alterations take beyond their share only what nobody asked for (they ran first
  in the tick and took the magma's spare otherwise). One exception to the budget, kept from the
  field: a lava column taller than the whole budget is written in one tick, since no tick would
  ever have room for it.
- **No `MAGMA_BLOCK` kind.** `MOLTEN_CRUST` already is `magma_block` on both hosts (the lava
  field's crust); mush and plugged sheets are written as that kind. A second kind for one block
  could not be read back apart.
- **Gabbro is `smooth_basalt`, not blackstone.** `SCORIA` is blackstone on both hosts and a block
  reads back as one kind. Granite is the block of `RHYOLITE` already and reads back as that.
  `ORE` is a read-only kind (ores, ancient debris, raw-metal blocks) with the generic crust's row.
- **Frozen magma is written once and let go.** S3 empties a cell that freezes; it now notes the
  fraction in `pluton[cell]`. Expression turns the cell's drawn blocks to `PhaseModel.plutonic`
  rock (and draws the count for magma that froze before it was ever seen), then clears the bits and
  the note: the rock is the world's, a player changing it releases nothing and costs nothing.
  A cell whose fraction falls (an eruption or a breach drew the body down at its roof) turns its
  worst-ranked blocks to the same rock; a roof that collapses into the void is not modelled.
- **What is saved.** `magma.cells` is layer version 2: per cell `pluton`, and per section the masks
  `shown`, `mush` (those of `shown` that are magma blocks), `sheet` and `sheetMush` (display blocks
  of dikes, sills, conduits and cavity flows); the flags `BAKE_DUE` and `BAKED` join the cell
  flags, so a magma section also exists where rock only baked. Floats stay floats (S3). No
  migration: older files are set aside. `MagmaCells` now reads its regions after the domains
  (`load()`), which the S3 constructor did before them (a world with stored magma lost it at
  reopen; found by the first test that reopens one). `volcano.json` is format 3 (`flows`).
- **Rank.** Bilinear interpolation of the fraction (of `pluton` for frozen cells) between cell
  centres at the block, plus 0.05 × a hash of the block's coordinates, so near-ties speckle.
  Blocks are added or taken only when a cell's count changes: a body does not shimmer.
- **Sections, not cells, are queued,** and only observed ones are compared. A section with
  something to draw asks for a bulk read (priority over the cave walk) and is closed again when it
  unloads. Reads are bounded by `water.scanSectionsPerTick` (4 per tick): that, not the write
  budget, limits how fast a large body first appears; raise it for worlds with big bodies.
  `nearBody` is a flag of the section (and its six neighbours), not of the cell; the neighbours are
  read once, so that a cave beside a body is known.
- **Breach lava is a `CavityFlow`,** a sheet with its own enthalpy and block list, not magma
  cells: one block of lava in a cell of air and rock would average to a cold cell and freeze in
  the tick it arrived. It cools by the sheet law and is handed to the cells when frozen. Filling is
  lowest block first from one frontier per feeding body, at the slot law with the aperture of one
  block's height, with at most 64 blocks of unspent credit. A block is filled only in an observed
  section and only if it still is air when written (`MODE_FILL`). The sky is `y` above
  `SurfaceModel.topY` of an observed column; an unobserved column is never sky.
- **Thin walls.** As specified, on a block reported as changed to air in a `nearBody` section; the
  walk goes at most `WALL_PROBE` = 4 blocks in the six axis directions to a drawn lava block,
  through natural ground only. `a` is half the smaller extent of the cavity across the direction
  (air run, at most 8 blocks each way), `t` the septum. The strength is
  `RockTable.tensileStrengthPa` of the first septum block, not a setting `rock.tensileStrength`:
  the table has it per rock and one number for all rock would contradict it. The second trigger
  of the text (a cell's expression changing beside known air) is not implemented: a body that
  grows towards a cave reaches it and breaches the ordinary way.
- **Alterations carry no composition:** `CONTACT` makes stone deepslate (the contact rock a
  vanilla crust has) where the text says "rock of the intruding composition". Trees and plants are
  the hosts' routines (`AlterationTable.plants`: killed by `BAKE`, removed by `CONTACT`); the Paper
  `VolcanoMetamorphism.metamorphoseBlock` now asks the same table. Baking is per cell, once
  (`BAKED`), for the cells of a heat section whose peak passed 300 °C.
- **Viewers** are set on the runtime by the host every 16 ticks (`WorldRuntime.viewers`), not
  asked through `Host`; the queue of sections is sorted by distance to the nearest one every 16
  steps.
- **Hosts.** Both ask `FieldView.holds` (published, lock-free; a block is held from the tick its
  write is queued). Paper: flow, form, ignite/burn from held lava, bucket (held magma may be
  bucketed and is debited through the reported change; a flow's lava by `allowPickUp` of the
  nearest vent); the rock palette and vent bookkeeping of lava writes go through a router by
  nearest vent; `VolcanoLavaFlow` sets no source while its vent's chunk is not loaded. Fabric:
  the three mixins plus `LavaFluid.randomTick` (fire). Bucket changes are reported as block changes.
- **Found by the game tests on a real level, and fixed.** (1) `CavityFlow.pack` kept 22 bits of x
  and z, so a breach more than two million blocks from the origin filled nothing; it now keeps 26
  bits of each and y in the top 12 bits, signed, so that the frontier's order is lowest block
  first below zero too. The limit is flagged: a breach is not followed above y 2047 or below
  −2048 (a taller world needs a second long). (2) Lava taken up from the store when its chunk is
  served is held from that call (`FieldView.publishHeld`), not from the next tick's publish:
  vanilla would have moved it in between. (3) With time for one section per tick, expression
  kept working on the first unfinished section of its queue; an unfinished section now goes to
  the back. (4) S2: the seating of a changed specific yield took the difference of two floats in
  float, so the groundwater budget was off by a rounding of the cell's mass; it is taken in double.
- **Measured** (`ExpressionBenchmark`, test world, one thread): expression about 900 blocks/ms,
  flush and receipts about 350 blocks/ms, `FieldView.holds` 10 ns, a block change away from magma
  8 ns, an idle step 4 µs. The Fabric game test logs the cost of 1000 lava blocks on a real level.

### S5 — geothermal features and effects

Scope: `geo` (`Geothermal`, `Feature`, `FeatureKind`, `FeatureLayer` `geo.features`,
`EffectRules`, `WorldEffect`, `geo.holds`), writable `SULFUR, POTENT_SULFUR, SULFUR_SPIKE,
CINNABAR` kinds on both hosts (spike placement with tip state; potent sulfur placed plain, state
left to vanilla), pools and their restoration, optional `HostWorld.setBiome`, the remaining
`Alteration` ops (`SCORCH, KILL_PLANT, KILL_TREE, BURN_TREE, MELT_SNOW, EVAPORATE, OXIDIZE`),
`Host.effect`. Paper: new `TyphonEffects` listener set (snow form on the new state, bucket
refusal, spawn, item cooking scan, gas hazard, entity burn, copper), `VolcanoSuccession` gates on
`EffectRules.plantsTolerate`, `VolcanoTremor` driven by `SeismicEvent`, the lava-bucket pour
handler moved to `TyphonWorlds`; deletion of `VolcanoGeoThermal`, `getHeatValue`, the scale-factor
gates, `VolcanoConstruction*`, the `geoThermal` JSON key and the dead tremor task. Fabric: the
same effects through events and mixins where core drives them (snow, bucket, spawn, cooking, gas,
burn, alterations, effects rendering); game tests for the vanilla sulfur states.

Files: new `core/.../geo/*`; changed `express/{AlterationTable,Alteration}.java`,
`platform/{HostWorld,Host,BlockKind}.java`, `world/WorldRuntime.java`; Paper: new
`TyphonEffects.java`, changed `volcano/{Volcano,VolcanoManager}.java`,
`volcano/vent/{VolcanoVent,VolcanoVentStatus,VolcanoTremor}.java`,
`volcano/succession/VolcanoSuccession.java`, `volcano/intrusions/VolcanoMetamorphism.java`,
`volcano/commands/VolcanoCommand.java` (only the deletion of the `heat` action; S6 deletes the file, so nothing is built on it), `TyphonWorlds.java`,
`TyphonPlugin.java`, `volcano/log/VolcanoLogClass.java`; deleted `volcano/VolcanoGeoThermal.java`,
`volcano/utils/VolcanoConstruction*.java`; Fabric: new `FabricEffects.java`, mixins, game tests;
docs `.github/docs/volcano/geothermal.md`, `CHANGELOG.md`.

Acceptance: the S5 tests pass; `git grep` finds no `getHeatValue`, `VolcanoGeoThermal` or
`VolcanoConstruction` in tracked sources; the game test settles whether sulfur spikes grow by
themselves and the note is appended to 2.9; the time to the first sulfur block of the reference
scenario is reported; every row of table 2.10 has a test or game test naming
its driver; a volcano with a hot shallow body and a water table grows a fumarole field, sulfur and
a pool without any roll (scenario test with fixed inputs gives identical features twice).

#### S5 as built

Where the build differs from the text above, or settles what it left open.

- **Vanilla states.** See the note under 2.9. Feature blocks are written in class FEATURE with
  `HostWorld.MODE_UPDATE`: neighbours are told and the block's own shape is updated (Fabric
  `Block.updateFromNeighbourShapes`, Paper `TyphonHost.settlePotentSulfur`). Spikes stand on
  sulfur, tip up, two segments; the game shapes them (frustum under tip).
- **Pits are not restored.** `geo.features` keeps no original blocks of a pit. A retired pool
  drains, its magma block or lava turns to rock, and the pit stays. Sulfur and cinnabar stay.
- **Sulfur crust is porous.** `RockTable` row of SULFUR and POTENT_SULFUR: log10 K −4 (K in m/s), porosity
  0.30 (a friable crust). With the first numbers (−6, 0.10) a pool's bed sealed it and the pool
  never drained.
- **Pools and minerals.** The crust skips pool anchors and cinnabar rims, and a column whose
  surface is already SULFUR, POTENT_SULFUR or CINNABAR is marked refused, not written over.
  Cinnabar skips crusted rim columns.
- **Evaporation sweep.** A pool that had stopped sweeping starts again once it has boiled off a
  block of water (`evapKg`); a sweep that found no water clears the accumulator. Counters
  `poolBoiledKg` and `poolLostKg` (water a player took) close the pool's water budget.
- **Counters.** `sulfurBlocks`, `spikeBlocks`, `potentBlocks`, `waterBlocks`, `cinnabarBlocks`,
  `alterations`, `effectsDropped`, `evaluations` in `stats()`. Retired beds and rims are counted,
  not read back.
- **Effects are host code over `FieldView`.** Paper `TyphonEffects`, Fabric `FabricEffects` with
  the mixins `BiomeMixin` (snow, ice), `BucketItemMixin`, `SolidBucketItemMixin` (powder snow),
  `NaturalSpawnerMixin`. Once a second each host looks at the entities within 32 blocks of a
  player. Spawn suppression covers natural spawns only. A dropped item's cook dose is kept on the
  entity (Paper: data container; Fabric: a weak map, lost on restart).
- **Biomes.** Fabric changes the 4 × 4 × 4 cell in its section and resends the chunk's biomes
  once per tick (`ChunkMap.resendBiomesForChunks`).
- **Tremor.** Paper only: `VolcanoTremor.quake(SeismicEvent)` from `PlumbingEvent.Quake`, felt
  amplitude by `GeoScale` distance, shake by `EffectRules.shake`, a deterministic alternating
  nudge. On Folia the nudge runs from a global task. Fabric has no tremor yet.
- **Reference scenario** (`GeoRig`): a slope of scoria across the datum, a band of tight rock, a
  lake at its foot (y 58), four steady intrusions of 300 MW, two tonnes of SO2 a day under each
  cell along the body, sulfur shown at 0.1 mm. Two runs give the same features.
- **Measured** (`GeothermalBenchmark`, test world, one thread): the first sulfur block stands
  after 3 days of the world's clock at 0.1 mm. At the default 0.02 m a block stands for 200
  times the sulfur (4.1 t on a 10 m block), so about 600 days, some 200 hours of play at the
  default time scale. A world without warm ground costs 70 ns a tick, `classify` 4 ns a cell,
  the engine on the grown scenario (4 patches) about 44 µs a tick.
- **Left for later.** `FeatureLayer` reconcile reads blocks on load; the per-feature check
  (`CHECK_STEPS`) would be enough. The forty-day scenario has no periodic geyser (its cells either
  boil at depth or are fed); `classify` covers the kind and the game test the vanilla state.

### S6 — command system, config nodes, docs

Three parts:

- **S6a, the tree.** `command` core model, `TyphonCommands` with every executor of 7.2,
  `HostActions`, Paper and Fabric adapters, generated `plugin.yml` permissions, deletion of the old
  command classes; nodes are still served through a thin bridge to the reflected fields.
- **S6b, keys.** `ConfigNode`/`ConfigNodes`, conversion of the remaining `MagmaSystemConfig` fields
  into settings, removal of the reflection nodes, the class and `VolcanoVentConfigNodeManager`,
  the prefix-ownership test.
- **S6c, web and docs.** Web routes on the executors including `POST /volcanoes`, the bundled UI on
  the new keys and the vent-object fields of 7.1, all documentation pages, `CHANGELOG.md` with both
  rename tables and the behaviour notes of 7.2.

Scope: `command` (model, `TyphonCommands`, `ConfigNode`/`ConfigNodes`, `HostActions`), every
executor of 7.2 including mode, settings, plumbing dumps, `debug engines/budget/section/dump/cell`,
conversion of the remaining `MagmaSystemConfig` fields into registered settings (7.3) and removal
of the reflection nodes and the class, Paper `PaperCommands`/`PaperSender` and generated
`plugin.yml` permissions, Fabric `FabricCommands`, web routes on the same executors with
`WebSender`, the bundled web UI on the new keys and routes, deletion of the old command classes
and `VolcanoVentConfigNodeManager`, documentation.

Files: new `core/.../command/*`; changed `settings/Settings.java`, `physics/*`,
`driver/EruptionDriver.java`; Paper: new `command/{PaperCommands,PaperSender,PaperActions}.java`,
changed `TyphonPlugin.java`, `plugin.yml`, `build.gradle.kts`, `web/server/**`,
`server-bukkit/web/src/**`; deleted `TyphonCommand.java`, `TyphonCommandAction.java`,
`TyphonDebugCommand.java`, `volcano/commands/*`, `volcano/vent/VolcanoVentConfigNodeManager.java`,
the command part of `TyphonGaia.java`; Fabric: new `FabricCommands.java`, `FabricActions.java`,
deleted `TyphonCommand.java`; docs: new `.github/docs/commands.md` (generated table, checked by a
test), rewritten `.github/docs/volcano/{config_nodes,vents,eruption,lava,caldera,builder,
lateral_blast,status,succession}.md`, `tips/*.md`, `gaia.md`, `settings.md`, `experience/*`,
`ai/*.md`, `MODRINTH.md`, `DOCS.md`, and `CHANGELOG.md` with both rename tables of 7.3.

Acceptance: the S6 tests pass; both hosts expose exactly the tree of 7.2 (Fabric game test walks
the dispatcher; Paper test walks the generated tree); no old command or node name is accepted or
mentioned outside the rename tables (`git grep` test over tracked docs and sources); web `POST /v1/commands/run`
and chat give the same `Reply.data`; the web UI builds.

#### S6 as built

Delivered as one commit, not S6a/b/c.

- **Command model** (`core/.../command`): `Node`, `Arg`, `Args`, `Cursor`, `Permission`, `Sender`,
  `Reply`, `CommandException`, `CommandTree` (dispatch, completion, usage, help, schema),
  `TyphonCommands` (every executor), `HostActions` (one `act(Verb, …)` for the host's engines plus
  life-cycle hooks), `CommandHost`, `Setter` (settings and nodes for chat and web), `Reports`
  (the info, plumbing and debug texts and data), `ConfigNode`/`ConfigNodes`, `PermissionsYaml`
  (the generated `plugin.yml` section) and `CommandsDoc` (the generated table of
  `.github/docs/commands.md`).
- **Hosts**: both register the tree with Brigadier: one literal per word, a word argument per path
  parameter, and one greedy `args` argument that the core parses. Paper uses
  `LifecycleEvents.COMMANDS` (no fallback was needed). `/vol` is registered as a second copy of
  the `/volcano` tree, not a redirect, so that `/vol` alone runs.
- **Modes**: `ControlMode.GUIDED`. In `guided` and `manual` no dike nucleates (`dikesHeld()`), a dike
  that was already rising stalls under the surface instead of opening a conduit, and a breach to
  the sky opens none. A guided start is `Plumbing.startGuided`; durations and `extend` work as the
  owner decision says, through `Decline` (2.12) and `GuidedFeed`, a solved elastic feed whose
  eruption is booked as `heldIn`. On a reservoir the start sets its pressure once to the solution
  (booked as held) and adds a held recharge (`Reservoir.heldSupplyM3PerS`). Duration targets are
  listed with the holds and cleared by `hold clear`.
- **Keys**: `MagmaSystemConfig` is gone. Its coefficients are the settings `conduit.*`, `clast.*`,
  `unrest.seismicEfficiency` (`unrest.backgroundQuakes` was deleted in S8); the plumbing copies them into
  `ConduitConfig` (a plain snapshot for the solver's inner loop) at every step. The atmosphere and
  water densities are constants. `volcano.json` is format 4 (`vent.name`, `nodes`; the driver's
  `magma` section holds only its books).
- **Nodes**: the core keeps `source.*` (as the site's supply) and the vent nodes `magma.*`,
  `lava.supply`, `eruption.style`, `eruption.keepStyle` (in `volcano.json`). The Paper plugin keeps
  `bombs.*`, `explosion.*`, `vent.*`, `slide.angle`, `recovery.*`, `lava.acceptPoured`,
  `lava.allowPickUp` in its engines; the Fabric mod has none of them and does not list them.
- **Vents** are the core's: `WorldVolcano.vents()`, `addVent`, `removeVent`, `makeMain`. Paper's
  bridge names a flank vent's engines after the core's `flank-N`.
- **Web**: `ApiController` builds command lines and runs them with a `WebSender` on the main thread;
  vent objects get the Paper engines' numbers (bombs, ejecta, builder, record, crater and caldera)
  added. A configured token may carry `permissions`. The bundled UI reads the new objects through
  one adapter (`transport/wire.ts`).

Deviations, with reasons:

- **Inspect commands**: only `inspect [on|off]` and `inspect layer <heat|water|gas>` exist; `depth`,
  `pin`, `unpin`, `pins`, `watch` and the other layers come with the S7 inspect tool, which owns the
  sessions they act on.
- **`/typhon debug cell`** takes `[at …]` like every other positioned command, not bare coordinates.
- **The `start` grammar** merges 7.2 and the owner decision: `start [vent]
  [manual|reservoir|<style>] [kg/s] [for <duration>|indefinite]`. A style is refused outside guided
  mode (`vent <vent> style` is the way there). `stop` without a vent plugs every conduit.
- **Guided duration** is the time until the conduit physics ends the eruption; when the style
  changes on the way down (the tail of a declining eruption), that tail counts.
- **Back-pressure** (2.12): S3 let a held source grow without bound; with three modes a guided site
  would have done so for its whole life.
- **A user-intruded dike** never opens a conduit (its feed has nothing behind it), so `intrude`
  makes no eruption in any mode; the reply says what was placed.
- **Fabric** runs `goto`, `cool` and `inspect`; the other host verbs, Gaia but `candidates`, and the
  Paper-only nodes are not shown there. Lava on Fabric comes out of every erupting vent (`FabricVolcano`), spread along a fissure.
- **Paper's manual eruptions** now go through the core (`ManualFeed` then, `ManualHold` since 2026-12-11): the bridge follows any
  erupting conduit in any mode and renders it; the legacy `erupt dome start` still starts the dome
  engine by hand, as the decision on legacy engines allows until the products stage.
- **Docs**: `docs/ai` notes were not rewritten; they are history.

Measured (`CommandBenchmark`): building the tree 0.14 ms, a dispatch 0.2 ms, a completion 25 µs,
the schema 0.7 ms, a guided start 25 ms (one style solve and the decline sizing), an `extend` 0.6 ms.

### S7 — inspect tool and protocol v2

Scope: `inspect` completed from the S2 minimum (tool, sessions, pins, probe depth, all layers, boss bar, markers, views), `Fields.sample` completed, `Host.viewers` with look
targets and mod version, `Host.show`; protocol v2 (`PART`, `INSPECT`, `INSPECT_CONTROL`,
`PLUMBING`, `MAGMA_CELLS`, `HEAT_SLICE`, `GAS`, `FEATURES`, `EFFECTS`, `INSPECT_CELLS`),
`Chunker`/`Reassembler`, `VisualFeed` with per-viewer range, versions, budget and subscriptions,
snapshot building moved into core, fallback selection. Paper: `TyphonToolEvents` rewritten
(tagged tool, UUID sessions, click/scroll, action bar, boss bar, particles), `TyphonVisualChannel`
on `VisualFeed`. Fabric: server feed, client decoder for v2, HUD panel, control packets, overlay
if cheap (else the hook), vanilla-client fallback. The web `GET /v1/inspect` route.

Files: new `core/.../inspect/*`, `visual/{VisualFeed,Viewer,Chunker,Reassembler}.java` and the
message records; changed `visual/{VisualProtocol,VisualMessage}.java`, `platform/Host.java`,
`world/WorldRuntime.java`, `command/TyphonCommands.java` (inspect executors bound);
`server-bukkit/.../{TyphonToolEvents,TyphonVisualChannel,TyphonHost}.java`, `web/server/**`;
`fabric/src/main/.../{TyphonMod,VisualPayload}.java`, `fabric/src/client/.../client/*` (HUD,
overlay hook, keybinds), game tests; docs `.github/docs/inspect.md`, `docs/v1/protocol.md` (or the
protocol section of this file marked as built), `CHANGELOG.md`.

Acceptance: the S7 tests pass; on Paper a vanilla player with inspect on sees the action bar and
boss bar change within `inspect.updateTicks` of looking elsewhere, can switch layers by click and
scroll and pin two points (manual check noted in the commit, plus unit tests of the session and
view); on Fabric a mod client receives `INSPECT` and a vanilla client the fallback (game test); a
3 MiB state arrives through `PART`; a player far from every volcano receives no subsurface bytes
(feed test); `VisualFeedBenchmark` and `InspectBenchmark` report.

#### S7 as built

Delivered as one commit.

- **Inspect** (`core/.../inspect`): `InspectLayer` (six layers, each with one primary value, its
  overlay byte and its colour fraction), `InspectSample` (a `FieldSample` plus the volcano, its
  reservoir, the chamber's pressure and limit, lock-up and alert; 30 fixed slots for the wire),
  `Pin` (a ring of 120 samples of every layer, not only the shown one), `InspectSession`,
  `InspectView` and `Inspector` (sessions, toggle, layer, cycle, depth, overlay, pins, controls,
  sample, the update, the views, the lines, `pins` and `watch`).
- **`Fields.sample` completed**: lava (thickest field of the column), magma fraction, crystals,
  silica, body id and flags, the feature of the column, and the deformation vector of the column.
- **Feed** (`core/.../visual`): `Viewer`, `VisualFeed`, `Chunker`, `Reassembler` and the ten new
  message records; `VisualProtocol` is version 2. The volcano state is built in core
  (`VisualFeed.state`) from the conduits, with the lava cells nearest each player; the Paper plugin
  adds its engines' bombs, ash, flows, crater and status through `VisualFeed.Extras`.
- **Commands**: `inspect [on|off]`, `layer`, `depth`, `overlay`, `pin`, `unpin`, `pins`, `watch` are
  core executors on the player's session; the host verb `INSPECT` only gives the tool.
  `/typhon debug cell` (and so `GET /v1/inspect`) returns every slot and every layer's line.
- **Paper**: `TyphonInspect` (per-player task on the player's scheduler: snapshot, drain, action
  bar, boss bar, dust to that player only, world change), `TyphonToolEvents` (the tagged tool, its
  clicks and the sneak-scroll), `TyphonVisualChannel` (hello, controls, extras; its broadcast task is gone).
- **Fabric**: `FabricInspect` (the same on the server thread, the tool as a recovery compass with
  custom data, `ItemEvents.USE`, `BlockEvents.USE_ITEM_ON`, `AttackBlockCallback`,
  `PlayerBlockBreakEvents`), `FabricVolcano.snapshot` deleted; client: `InspectHud` (panel,
  sparklines, five keys), `ClientOverlayHook`, the v2 decoder through a `Reassembler`, and the
  subsurface streams kept by key.

Deviations, with reasons:

- **No `Host.viewers`, `Host.send`, `Host.show`.** As in S2 the Fabric mod has no `Host`. The host
  writes each player's `Viewer` snapshot (`at`, `look`, `mod`, `VisualFeed.seen`) from the player's
  thread and drains it with a `VisualFeed.Out` (send, show, hide) on the same thread; the feed and
  the inspector only read the snapshot under the world lock. This is section 3's "viewers are
  snapshots" with the call direction reversed, which is what Folia needs: nothing in the core reaches a player.
- **Only players with the mod or inspect on are reported.** A vanilla player who does not inspect
  costs nothing; the position list for block expression and effects (`WorldRuntime.viewers`) is unchanged.
- **Sneak-scroll is handled by the server for every client** (Paper `PlayerItemHeldEvent`, Fabric
  by watching the selected slot), not by the mod; the mod's keys send `INSPECT_CONTROL`. One block
  per notch: cells are one block high, so "one cell height" is one block. The keys are unbound by
  default to avoid clashing with other mods.
- **Overlay**: the server sends `INSPECT_CELLS`; the client keeps the last square in
  `ClientOverlayHook.Keep` and draws nothing. The existing client code draws particles only, so
  translucent quads are not cheap here; the renderer comes with the rendering stage.
- **Fallback selection** is a table (`VisualFeed.Fallback`): the inspect view is covered from
  version 2; the geothermal effects are covered by no version yet, because the mod does not draw
  `EFFECTS`, so every player keeps the vanilla particles. `vanillaOnly` on Paper stays the switch
  point for the stand-in entities.
- **`agree`** speaks version 2 only: a version-1 client is answered with nothing (no backward
  compatibility), where the old rule spoke the lower version.
- **`GAS`** carries the patch's cell shift and four arrays for the rectangle of the patch's layer that
  may hold gas, sampled at the ground at each cell's centre; `HEAT_SLICE` states come from the
  cell's material (void for air and water) and the magma cells (melt where `MOLTEN`, else mush).
- **A server takes no `PART` from a client.** Clients send only `HELLO` and `INSPECT_CONTROL`, both small.
- **The forecast line in the magma layer** and the `stress` layer came with S8 step 7 (protocol
  `VERSION = 4`; see `docs/ai/s8-design.md`).
- **The design's "the action bar starts with -40 m"**: the depth printed is the real one, the
  difference of the two blocks' elevations, so 58 blocks at 40 m a block underground print as about 2300 m.

Measured (`InspectBenchmark`, `VisualFeedBenchmark`, OpenJ9 27, 16 threads): one sample 1.6 µs; one
view 13.5 µs; one `INSPECT` message 2.4 µs; an update with pins 7–12 µs a player; an overlay square
0.6 ms (heat) and 0.2 ms (magma); feed planning for 100 players with the mod, half of them
inspecting, 0.4 ms a tick on average (9 ms in the first tick, when everything is new); one volcano
state 1.3 µs without lava; one plumbing message 7 µs.

The game tests share one persisted world: a test that fails half-way leaves its volcano, and in the
next run the leftover perturbed the heat-and-gas and the breach tests once (both passed again on a
fresh world and on three reruns). The inspect game test now deletes its volcano in `finally`.

Not checked by hand: no Paper server or Fabric client was run. The Paper side is compiled and its
tests pass; the Fabric game test drives two mock players through the commands and the server's
feed, but no client decoded a packet on screen.

## 13. Risks

- **Pace.** `speed.plumbing` = 1000 is a proposal for the owner. It rests on a separation of time
  scales between the slow system and fast events; S3 reports the ratio. If the owner prefers
  speed 1, dynamics volcanoes are in practice ageing products and the documentation must say so.
- **Formation time and ageing cost** are hand estimates until S3 measures them. Ageing holds the
  hydrothermal system steady and runs on a private copy off the tick thread; if 10 kyr is still too
  slow, the answer is a coarser ageing step for heat (already allowed by the stability limit) — not
  a shortcut model.
- **Aged eruptions build no edifice.** A Gaia volcano aged 10 kyr may have erupted many times with
  nothing to show at the surface but its record. Building terrain from that record belongs to the
  products stage; the owner may want it sooner.
- **Folia.** The request-and-serve model adds one tick between a wish and a read or write in other
  regions. Lava fronts are the sensitive case and have a stated fallback (1.1).
- **Pooled reservoirs** trade internal zoning for cost; **thin sheets** trade a resolved thermal
  profile for an analytic one. Both are tested against closed forms, not against each other.
- **Sub-cell bodies.** A 40 m cell cannot resolve metre-scale sills; incubation by cell averaging
  is biased. S3 reports the bias; the cell shift can be lowered per volcano at a memory cost.
- **Neutral buoyancy in a vanilla crust** depends on two `RockTable` densities. If the sweep shows
  that dikes either all erupt or all freeze, the table values are revisited before any rule is
  added.
- **Per-section geometry ownership** is approximate where volcanoes with different pins overlap.
- **Mix-to-mean convection** is gated by a Rayleigh number of order-of-magnitude accuracy.
- **Unknown surface.** Until a column is observed its top is an estimate; a correction moves energy
  into a budget entry rather than hiding it, and a dike waits for the column before breaking out.
- **Vanilla side effects** of real magma and lava blocks (damage, bubble columns, light) are accepted.
- **Blast radius of S3 and S6**: the `Magma` record, the trimmed config and strict JSON turn
  existing dev worlds' volcano files into `.unreadable` (allowed), and many tests are re-baselined.
- **Paper Brigadier registration** and **Fabric generator aquifer query** are open items with
  stated fallbacks.
- **Listener cost** is two array reads on `FieldView`; the snapshot is at most one tick old, so a
  block held since this tick can flow for one tick before the hook sees it (the lava field's own
  sync repairs it, as today for late hooks).
- **Breach** can be used to farm lava; it is bounded by the body's volume and pressure and by the
  write budget, and can be switched off per world.
- **Literature coefficients** marked *(verify)* and hephaestus citations that its own
  `references.md` marks unverified carry that caveat into user docs until checked.
- **Remote web UI** must be deployed with the release that contains S6.

## 14. Review notes

A completeness review of the first draft was checked point by point against the code, hephaestus
and hand calculations. Nearly all of it was right and is worked into the sections above. This
section records what was verified, where the review was wrong or was answered differently from its
suggestion, and what the owner still has to decide.

Verified as stated by the review:

- Pace: `V_s β_s ΔP_c` = 1e10 × 3.5e-10 × 3e7 ≈ 1.05e8 m³; at 0.05 m³/s that is 2.1e9 s = 66.5 y;
  at `scale.time` 3.6 s/tick (`Settings.SCALE_TIME`) and 20 ticks/s that is 335 days of uptime.
- Sill size: a 1e8 m³ pulse at a constant 5 MPa gives R ≈ 3.1 km and w0 ≈ 4.9 m.
- hephaestus `MaterialTable` has `SEDIMENT` (2400 / 2.5 / 900 / −6 / 0.15) and its own `OBSIDIAN`
  row (2400 / 1.3 / 840 / −10 / 0.01); the first draft was wrong on both and `RockTable` now uses them.
- Folia: `BukkitWorld.chunkOpen` requires `Bukkit.isOwnedByCurrentRegion`, `VolcanoLavaFlow` steps
  lava on the vent's region thread, and `TyphonWorlds.tick` is a global task. The first draft's
  single `tick` + `flush` could not work there.
- `BukkitWorld.kind` is a `getBlockAt` per block; `LayerStore.sectionLoaded` reconciles
  synchronously in the load path; `LavaField` already removes a half-space ground flux from its lava
  and `LavaWorld.rockTemperatureC` can read a column.
- Legacy command behaviour: `/typhon create` without a name spawns a Gaia volcano at the player,
  `lavadome` without an argument prints statistics, `summit` prints navigation, `teleport` takes a
  player, `landslide … auto` used `Math.random()`, `bombs:baseY` accepts `reset`.
- 2.11 lacked about 40 settings that 7.3 created.

Where the review was wrong, or only partly right:

- *"The legacy tuff ring is deleted with no replacement."* `VolcanoGeoThermal.createTuffRing` has no
  caller anywhere in the tracked sources: it is dead code and no behaviour is lost. A tuff ring from
  phreatomagmatic ejecta belongs to the products stage.
- *"Mix-to-mean is flagged in risks only."* The Rayleigh gate was already in 2.12. The mixing itself
  now has its own row, and the mechanism changed (pool).
- *"Reservoir connections exist only within one volcano."* Partly: a dike could already merge into
  any molten cell, because the test is on cells; but reservoirs were listed per volcano. They are
  now world-level.
- *"`plumbing.sourceVolume` is a timer in disguise."* Not accepted as a defect. It is a compressible
  storage whose rupture is decided by pressure; with a different supply or strength the repose
  changes, which a timer's would not. It stays, flagged as the most influential unobservable, with
  the implied repose printed.
- *"`speed.gasDiffusion` should also scale entrainment."* Answered differently: the multiplier now
  applies only to gas moving through the ground, which is what the setting is described as; the
  surface layer is unscaled, so steady concentrations do not depend on it.
- *"Drop parking for MAGMA."* Went further: nothing is parked for any class.
- *"Split S3, S4 and S6 into more steps."* The seven-step split is kept as instructed; those steps
  are delivered in parts with a green build each (section 12).
- *"Names kept despite 'no old names kept'."* Kept on purpose after review; 7.2 lists them.

Suggestions taken in a different form:

- Pace: instead of leaving the choice open, the document proposes `speed.plumbing` with a default
  and marks it for confirmation.
- Sheets: instead of only stating the averaging bias, thin sheets carry their own thermal state.
- Reservoir cost: a pool with face accumulators instead of per-cell mixing.
- Manual mode: no physics is suppressed in either mode; `start`/`stop` have one meaning;
  `pause`/`resume` are the explicit halt.

For the owner to decide:

1. The default of `speed.plumbing` (proposed 1000; 1 means dynamics volcanoes are effectively
   static between ageing and the first eruption a player sees).
2. Whether eruptions during ageing should build an edifice now or stay a record until the products
   stage.
3. Settled 2026-12-11: a manual start no longer creates magma. It holds the body under the vent
   and refills it from below by what erupts ("Manual start" at the top).
4. Settled 2026-12-11: natural ore melts with its rock; there is no `express.replaceOres`.
5. Settled: in `guided` and `manual` no body sends a dike by itself (S6, "Three control modes"),
   and a body a manual eruption holds sends none in any mode.
