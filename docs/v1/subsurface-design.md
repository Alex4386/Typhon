# Typhon v1 — subsurface stage design

Status: design, not yet implemented. Branch `v1`. This document is the contract for the seven
implementation steps in section 12 (S1 to S7). It builds on `docs/v1/foundation-design.md`
(settings layering, `GeoScale`, `Keys`, `HostWorld`, `WorldReads`, `WorldStore`/`RegionLayer`,
`LavaWorld`, `WorldRuntime`) and duplicates none of it. Where it says "decision", the choice is
made; where it says "open", the implementing step must verify and may adjust, saying so in its
commit and in an "as built" note appended to the section.

Scope: heat field, groundwater, steam, gas, magma plumbing with chamber formation, block
expression, geothermal features and effects, the command system, the inspect tool, protocol v2.
Out of scope (hooks only): ash/bomb/pyroclastic-flow rebuild, vegetation succession redesign, mod
rendering of lava and plumes, in-mod cross-section screens, resource pack work.

Rules that apply everywhere (in addition to the foundation rules):

- Physics in SI. Blocks appear only at the boundary through `GeoScale`. No world height, sea level
  or lava level constant in code. Surface height may be unknown; load checks are per 16³ section.
- Behaviour is emergent: simulate, then classify. No switch, timer or random roll decides whether
  something starts or stops. `java.util.Random`/`RandomGenerator` do not appear in the new core
  packages (a test greps for it). Every remaining threshold is in the table of section 2.12 with a
  reason.
- One physical clock (`WorldRuntime.clockS`). `speed.*` multipliers scale transport coefficients,
  never elapsed time.
- The simulation is authoritative and never depends on chunks being loaded. Block writes are
  rate-limited, go only to loaded, open sections, and catch up on load.
- Speed over memory: packed keys, fastutil primitive maps, active lists and due heaps, no boxing
  and no full scans on a tick path. Every engine reports its cost and has a benchmark.
- No backward compatibility: file formats and command/config names change without loaders or aliases.

## 0. Decisions between the three proposals

| Question | Decision | Why |
|---|---|---|
| Whose geometry does a world field use? | Per section: the `ScaleDomain` (pinned `GeoScale` + cell shift) of the volcano that first claimed the section. | Keeps the foundation decision that geometry is pinned per volcano; a world-scope scale would reverse it. Faces use each side's own half-length, so exchange across a domain seam is well defined and conservative. |
| Cell shape | `2^s × 1 × 2^s` blocks, `s = clamp(round(log2(underground / horizontal)), 0, 4)`; vanilla defaults give s = 2 (40 × 42.7 × 40 m below the datum). | Near-isotropic cells underground, 16× fewer cells than per-block, full vertical block resolution. |
| What is a chamber? | Not an object. One sparse enthalpy + composition field; a reservoir is a connected set of cells whose crystal fraction is below lock-up, found by labelling. | Wall melting, assimilation, mush, plutons and incubation all follow from conservation; nothing is placed and heat is never counted twice. |
| Stepping | Per-section power-of-two rate classes in a due heap; a face between two sections is exchanged pairwise by the slower side over its span. | Event-driven cost (the conduction limit is ~1e8 s); pairwise exchange is exactly conservative without a flux register. |
| Reconcile of magma blocks | Blocks win against what was *written* (`shown` mask); the difference between `shown` and the current desired state is ordinary catch-up. | Matches `RegionLayer.reconcile` (blocks win, nothing written to repair) and makes digging or bucketing really remove magma; unloaded regions still catch up. |
| Blocks per cell | Count-true: `round(m × blocksPerCell)` blocks, filled in the order of the interpolated magma fraction. | Volume-true (reconcile can book one block's share) and still smooth. |
| Metamorphism table | Core `AlterationTable` of namespaced block-id rules, applied by `HostWorld.alter`; tree routines stay in hosts. | One table for both hosts without inflating `BlockKind` to ~40 values. |
| Slow chamber formation | Supply is a boundary condition (`plumbing.supply`); a site can be aged by running the same engines ahead (`plumbing age`, `gaia.siteAge`). No supply-speed multiplier. | A multiplier on supply alone would change the incubation ratio silently; ageing is plain simulation. |
| Lock-up | Crystal fraction 0.5 (setting `magma.lockUp`); `Magma.MAX_PACKING` 0.6 stays the Einstein–Roscoe parameter of the viscosity law. | One flagged rheological threshold; the viscosity divergence is a different quantity. |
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
    (open: S5 confirms the exact count unit in a game test).
  - `SulfurSpikeBlock` is a `SpeleothemBlock` with `MAX_GROWING_LENGTH = 2`; tag
    `sulfur_spike_replaceable_blocks` and worldgen feature `rooted_sulfur_spring` exist; biome
    `sulfur_caves` exists.
  - Consequence: Typhon never sets the potent-sulfur state. It writes the supporting blocks
    (water sources above, magma block or a held lava source below) and vanilla does the rest.
- Not verified: literature coefficients marked *(verify)*. They must be checked against the paper
  by the step that implements them before user docs cite them as sourced.

## 1. Package and type layout

All new code is in `core` (`me.alex4386.typhon.core`), host-free as before.

```
engine     Engine, EngineStats, EngineSet, StepBudget, BlockWriter
field      CellGrid, ScaleDomain, RockTable, PhaseModel, WaterSaturation, CylinderConduction,
           CrustColumn, Fields (read facade), FieldSample
heat       HeatField, HeatSection, HeatLayer, HeatSource, HeatSink
water      Groundwater, WaterPatch, WaterLayer, CaveObserver, WaterBudget, Shallow
gas        GasField, GasPatch, GasLayer, GasSpecies, GasBudget, GasHazard
plumbing   PlumbingWorld, Plumbing, Site, MeltSource, Dike, Sill, Reservoir, ReservoirFinder,
           ConduitState, MagmaCells, MagmaLayer, DikeMechanics, MagmaTransfer, MagmaFeed,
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
    /** Resumable: returns when the work due at {@code clockS} is done or the budget is spent. */
    void step(double clockS, StepBudget budget);
    void blockChanged(int x, int y, int z);         // only called for sections the engine claimed
    void sectionLoaded(long sectionKey);            // catch-up; reconcile has run already
    void sectionUnloaded(long sectionKey);
    void beforeSave();                              // mark dirty regions, quantise, prune
    EngineStats stats();
}
public record EngineStats(long lastNanos, long avgNanos /*EMA*/, int activeCells, int sleepingCells,
                          double lagS, double skippedS, long blocksWritten, long blocksParked) {}
public final class StepBudget {                     // System.nanoTime sampled every 64 work units
    public boolean spent(); public long remainingNanos(); public void work(int units);
}
public final class EngineSet {                      // fixed order, nanoTime around each step
    public void add(Engine e, double share);        // share of budget.tickMillis; unused share rolls on
    public void step(double clockS, long budgetNanos);
    public List<Engine> engines();
}
```

`WorldRuntime` gains (all public final): `double clockS()`, `EngineSet engines`, `BlockWriter writes`,
`HeatField heat`, `Groundwater water`, `GasField gas`, `PlumbingWorld plumbing`,
`BlockExpression express`, `Geothermal geo`, `Fields fields`, `Inspector inspect`, `VisualFeed feed`.

```java
public void tick(long ticks) {                      // the only per-tick entry point of a host
    clockS += Clock.seconds(settings, ticks);       // always runs; LavaWorld reads it, no longer owns it
    reads.step(++tickCount);
    engines.step(clockS, budgetNanos);              // order below
    writes.flush(world);                            // one HostWorld.place for everything written this tick
    inspect.tick(tickCount); feed.tick(tickCount);
}
public boolean holds(int x, int y, int z) {         // the one predicate hosts' fluid hooks ask
    return lava.holds(x, y, z) || express.holds(x, y, z) || geo.holds(x, y, z);
}
```

Engine order (one tick): `caves` (observer) → `plumbing` (sources, dikes, sills, reservoirs,
conduits, then per-volcano `EruptionDriver`) → `lava` → `heat` → `water` → `gas` → `geo` → `express`.
`blockChanged(x,y,z)` goes to `reads` and then to each engine that has claimed the block's section
(one hash probe each). Budgets: `budget.tickMillis` (GLOBAL, default 2 ms for all subsurface engines
of a world) and `world.blockWrites` (WORLD, default 800 blocks/tick shared by every writer).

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
across the datum and across two domains are defined. A section is claimed by the nearest site at
allocation; the owner uid is stored in the section header and never changes. A re-scale of the
owner (`WorldVolcano.set` of a pinned scale) freezes its magma to rock at the current temperature
and drops its heat sections (the same rule as lava: geometry changed, state is not reprojected).
Flagged approximation: where volcanoes with different pins overlap, the other volcano's sources are
converted through the owner's scale.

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
    public long volcanoAt(int x, int z);              // uid of the domain owner, or 0
    public void sample(int x, int y, int z, FieldSample out);  // everything at once, for inspect
}
```

Other signatures are given with their models in section 2.

## 2. Models

Symbols: ρ density (kg/m³), c specific heat (J/kg/K), k conductivity (W/m/K), κ = k/(ρc), L latent
heat, K hydraulic conductivity (m/s), g = 9.81 m/s².

### 2.1 Materials and phase model (`field`)

`RockTable` — static arrays indexed by `BlockKind` ordinal; values from the hephaestus
`MaterialTable`:

| Kind | ρ | k | c | log10 K | porosity | SiO2 wt% | tensile MPa |
|---|---|---|---|---|---|---|---|
| BASALT | 2600 | 1.7 | 840 | −5 | 0.10 | 50 | 15 |
| ANDESITE | 2600 | 2.0 | 840 | −7 | 0.08 | 58 | 15 |
| RHYOLITE, OBSIDIAN | 2450 | 2.5 | 850 | −8 | 0.05 | 72 | 15 |
| GRANITE | 2650 | 3.0 | 790 | −10 | 0.01 | 72 | 15 |
| DIORITE | 2800 | 2.5 | 820 | −10 | 0.01 | 58 | 15 |
| GABBRO | 3000 | 2.2 | 840 | −10 | 0.01 | 50 | 15 |
| ROCK (stone family, the generic crust) | 2650 | 2.5 | 800 | −8 | 0.03 | 66 | 15 |
| DENSE_ROCK (deepslate family) | 2850 | 2.5 | 800 | −10 | 0.01 | 58 | 15 |
| SEDIMENT (sandstone, tuff, terracotta) | 2300 | 2.0 | 900 | −6.5 | 0.20 | 66 | 5 |
| SCORIA | 1500 | 0.5 | 900 | −3 | 0.50 | 50 | 1 |
| ASH | 1000 | 0.3 | 900 | −4 | 0.55 | 60 | 0.5 |
| GRAVEL | 2000 | 1.5 | 900 | −3.5 | 0.30 | 66 | 0 |
| SAND | 1800 | 1.2 | 900 | −4 | 0.35 | 80 | 0 |
| SOIL | 1500 | 0.8 | 1200 | −5 | 0.45 | 66 | 0 |
| CLAY | 1800 | 1.2 | 1100 | −9 | 0.40 | 60 | 0 |
| SULFUR, POTENT_SULFUR, SULFUR_SPIKE | 2000 | 0.27 | 710 | −8 | 0.10 | — | 1 |
| CINNABAR | 2700 | 2.0 | 800 | −8 | 0.03 | — | 10 |
| MAGMA_BLOCK, LAVA, MOLTEN_CRUST | from the magma cell | | | no water | 0 | | |
| AIR, WATER, VEGETATION, OTHER, ICE, SNOW | void: k 0, K 0, porosity 0 (insulate, carry no groundwater) | | | | | | |

Rows for DIORITE, ROCK, DENSE_ROCK, SEDIMENT, SAND and CINNABAR are not in hephaestus and are
chosen here from its neighbours (flagged). The stone/deepslate density step (2650 → 2850) is what
gives a level of neutral buoyancy in a vanilla crust; S3 has a parameter-sweep test on it (section
11). Deeper than `water.weatheredDepth` (default 50 m, flagged) hydraulic K follows
`log10 k[m²] = −14 − 3.2 log10(z_km)` (Manning & Ingebritsen 1999, *(verify)*), capped by the
table value.

`BlockKind` after this stage — writable: `AIR, WATER, LAVA, MOLTEN_CRUST, BASALT, ANDESITE, RHYOLITE,
SCORIA, ASH, OBSIDIAN, MAGMA_BLOCK, GABBRO, DIORITE, GRANITE, SULFUR, POTENT_SULFUR, SULFUR_SPIKE,
CINNABAR`; read-only: `ROCK, DENSE_ROCK, SEDIMENT, SOIL, SAND, GRAVEL, CLAY, ICE, SNOW, VEGETATION,
OTHER`. Both `ground()` switches (`HostWorld.ground`, `LavaWorld.ground`) become exhaustive with no
`default`, and a core test asserts every kind is classified. Host palette (flagged choice, one table
line per host): `GABBRO → minecraft:blackstone` (does not generate in the overworld, so it reads
back unambiguously), `DIORITE → diorite`, `GRANITE → granite`, `MAGMA_BLOCK → magma_block`.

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

State per cell: volumetric enthalpy `h` (float, J/m³), host material (`byte`, `BlockKind` ordinal of
the majority of the cell's blocks), `peakC` (float; highest temperature reached). Temperature is
derived: `T = PhaseModel.temperatureC(h, …)` with the cell's composition (rock silica from
`RockTable`, or the magma cell's bulk values).

```
∂h/∂t = ∇·(k_eff ∇T) − ρ_w c_w u·∇T + q_src − q_boil + q_condense
k_eff  = speed.heatConduction × harmonic(k_i, k_j) × (1 + (Nu − 1) × speed.hydrothermal)
ρc     = ρ c_rock + porosity × sat × (1 − steam) × ρ_w c_w
```

- Conduction: explicit, flux form over the six faces with the conductance of 1.2. Stability
  `Δt ≤ 0.4 / (2 κ_eff (2/dx² + 1/dy²))`, about 1e8 s at vanilla scale and speed 1; it only binds
  when the speed knob or the Nusselt factor is large, and then sets the section's rate class.
- Background: `T_bg(x,y,z) = T_surface(x,z) + heat.geothermalGradient × depthM`, default 30 K/km
  (hephaestus). `T_surface` = `HostWorld.climate` temperature of the column minus 6.5 K/km above the
  datum. Unallocated cells read as background and cost no memory. `LavaConfig.ambientC` (25 °C
  constant) is replaced by `T_surface` for new lava ground entries.
- Top boundary: Robin, 20 W/m²/K to air, 500 W/m²/K under standing water (hephaestus values).
  Where `LavaWorld` holds the column the top face is Dirichlet at `LavaWorld.rockTemperatureC(x,z)`,
  read lazily when the section steps (this is the surface-lava source).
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
  conduit; dike sheet `ρ (c ΔT + L) w A` per crossed cell (both from S3); `addSurfaceHeat(x, z, J)`
  for ash, bombs and flows later. Magma is not a source: magma cells are cells of the same field.
- Advection, Nusselt, boiling and steam are added by S2 (section 2.4).

`HeatField` API: `temperatureC`, `peakC`, `addJ`, `addSource(HeatSource)`, `removeSource`,
`claim(sectionKey, ScaleDomain)`, `section(key)`, `profile(x, z, yFrom, yTo, double[] out)`,
`sectionsActive()`, `stats()`.

### 2.3 Groundwater (`water`)

One head per column cell (the 2^s × 2^s footprint), Dupuit unconfined:

```
S_y ∂h/∂t = ∇·(T ∇h) + R − Q_boil − Q_spring − Q_conduit
T_face    = harmonic(K_a, K_b) × mean saturated thickness,   K × speed.hydrothermal
S_y       = porosity of the near-surface material (RockTable), 0.1 where unknown
```

Inputs in priority order (decision 6):

1. Surface water: `reads.water(x,z) > 0` → fixed head at the water surface (`FIXED_SURFACE`).
2. Vanilla aquifers: `CaveObserver` (below) found a water surface inside a flooded cave under the
   column → fixed head at that level (`FIXED_AQUIFER`), cached in the `WorldReads` channel
   `aquiferY` and persisted in the layer so it survives unload. Fabric may answer the optional
   `HostWorld.aquiferLevel(x, y, z)` from the generator (default `UNKNOWN`; open: only if cheap).
3. Otherwise: initial head `datum + f (surface − datum) − water.initialDepth` with the topography
   factor `f` of Haitjema & Mitchell-Bruker 2005 (hephaestus `waterTableTopographyFactor`), then
   relaxed under recharge `R = precipitation × infiltration`, `infiltration = min(1, K_top / rate)`.
   `precipitation` = `HostWorld.climate` downfall (0..1) × `water.rainMax` (default 2 m/yr, flagged
   mapping).

Permeability comes from the heat lattice's material column where a section is allocated, else from
`reads.surfaceKind` down to `water.weatheredDepth` and the generic crust below. Bottom-of-world lava
is world-gen decoration: `LAVA` at or below the observed lava level is treated as impermeable crust
unless the column belongs to a `MeltSource`.

Solver: red-black Gauss–Seidel on the implicit equation with frozen transmissivity, 2 sweeps per
patch step, on active patches only; patch step interval from `S_y dx² / (4 T)` in the same due
heap/rate-class scheme as heat. A patch whose largest |Δh| is below 1 mm sleeps with geometric
back-off and wakes on a boundary change, boiling, a conduit or a new observation. Columns never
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
    public double conduitInflowKgPerS(int x, int z, double topM, double bottomM, double radiusM); // Hvorslev, 2.6
    public WaterBudget budget(long patchKey);
}
```

`CaveObserver` (engine `caves`): budgeted bulk reads (`water.scanSectionsPerTick`, default 4) of
loaded sections near sites, active patches and heat sections, using
`HostWorld.readSection(sx, sy, sz, byte[] kinds4096)`. One read serves three consumers: the heat
section's material bytes, flooded-cave water surfaces (WATER with AIR above, below the surface
floor), and lava pockets above the world lava level (LAVA with AIR above and `y > lavaLevelY`),
recorded as Gaia candidates.

`Shallow` — per column cell, the sub-cell near-surface state that features and effects read
(hephaestus resolves the top metres with thin levels; a 10–40 m cell cannot):

```
shallowC   steady balance at the shallow depth R = geo.reservoirDepth (10 m):
           k (T_cell − T_s)/(d/2) + L_v × steamCondensed = h_top (T_s − T_surface)
sat        liquid saturation w = clamp(0.5 + (R − d_table)/(2R), 0, 1)     (hephaestus)
steamFlux  kg/m²/s leaving the ground (2.4)
```

### 2.4 Hydrothermal advection, boiling and steam (in `heat`, S2)

- Lateral advection: Darcy flow per face from groundwater heads, `q = −K ∇h` (K × speed.hydrothermal),
  upwind `ρ_w c_w q A (T_j − T_i)`, only below both water tables and outside melt; clamped to 0.2 of
  the smaller cell's heat capacity per step (hephaestus). The net converging volume of a column is
  routed up or down its saturated segment so converging flow rises.
- Convection: porous Rayleigh number over the contiguous saturated permeable span of a column,
  `Ra = ρ_w c_w α K ΔT H / λ` (α = 7e-4 1/K), `Nu = clamp(Ra / 40, 1, 200)` (Lapwood criterion
  4π² ≈ 40; cap 200 flagged) applied to the vertical conductance of those cells.
- Boiling: a saturated cell with `T > T_bp = WaterSaturation.boilingPointC(p_atm(elevation of the table) + ρ_w g d)`
  makes steam `m = min(pore water, Darcy resupply ρ_w K A Δt, (h − h(T_bp)) V / L_v)`, `L_v = 2.26e6 J/kg`.
  No boiling at or above the critical point (373.946 °C, 22.064 MPa), in cells with melt, or above
  the table.
- Steam heat pipe: within the same step the steam rises through the column and condenses in the
  first cell below its boiling point, releasing `L_v` there; what reaches the top leaves as
  `steamFlux`. The rate is capped by the vapour mobility
  `ṁ ≤ k_perm ρ_s (ρ_w − ρ_s) g / μ_s × A × speed.hydrothermal`. This, not conduction, is what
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
D     = gas.eddyDiffusivity (5 m²/s, flagged) × speed.gasDiffusion
u_d   = −sqrt(g' H) × slope_hat × min(1, |slope| / 0.05) × speed.gasDiffusion,   g' = g (ρ_mix − ρ_air)/ρ_air
w_e   = gas.entrainment (0.01 m/s, flagged; later from weather)
```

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
only) and `ConduitState`, the derived `Reservoir[]`, the `ControlMode`. The magma itself lives in
`MagmaCells` of heat sections: per cell `m` (volume fraction of intruded or melted material, 0..1),
bulk `silica`, `h2o`, `co2`, `s` (wt%), `bodyId` (short), `shown` mask (S4). Its enthalpy is the
heat field's `h`: one field, one temperature.

```java
public final class Plumbing {                        // one per WorldVolcano; stepped by PlumbingWorld
    public ControlMode mode();          public void mode(ControlMode m);
    public Site site();                 public MeltSource source();          // null: no supply here
    public List<Dike> dikes();          public List<Sill> sills();
    public List<Reservoir> reservoirs();public List<ConduitState> conduits();
    public double supplyRateM3PerS();   // measured: volume delivered by dikes, running mean
    public EruptionDriver.Tick lastTick();
    public void intrude(Intrusion kind /*DIKE, SILL*/, double volumeM3, double depthM);   // by hand, both modes
    public AgeJob age(double years);    // 2.6 "Ageing"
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
`MeltSource` sits at the observed lava level (`WorldProfile.lavaLevelY`, elevation
−`scale.meltSourceDepth`):

```
dP/dt = (Q_supply − Q_dikes) / (V_s β_s),   V_s = plumbing.sourceVolume (1e10 m³, unobservable, flagged)
β_s   = 1e-10 /Pa (melt) + 3/(4 μ) (cavity, McTigue 1987),  μ = rock.shearModulus
```

`Q_supply = plumbing.supply` (m³/s) is a boundary condition of the site, like the composition; 0
means no source. A dike nucleates when `P_over ≥ 2 × tensile(rock at the source top)` (hoop stress,
Tait et al. 1989), so supply arrives as discrete, physics-timed pulses. The supply rate shown in
dumps is the measured mean of the delivered volume. The Gaussian wall-strength roll is deleted.

**Dike** (parametric sheet; hephaestus `DikePropagation` port in `DikeMechanics`): path polyline in
metres, tip, breadth `b`, opening `w`, volume, `Magma`, state
`{PROPAGATING, STALLED_MOLTEN, FEEDING_SILL, FROZEN, ERUPTING}`, arrest cause, `stalledS`.

```
drive      ∫ (1 − ρ_m(P)/ρ_rock) dP along the path, 8-point Gauss–Legendre;
           ρ_rock from a CrustColumn built from block kinds (persisted per site as a layered profile,
           so ascent under unloaded chunks works); ρ_m with closed-system exsolution of H2O, CO2, S
opening    w = (1 − ν) P_mean b / μ                                   (Pollard 1987)
speed      min(laminar (πw/4)² G / (12 η), turbulent Blasius)         (Lister & Kerr 1991)
TOUGHNESS  K_I = ΔP sqrt(π b / 2) < K_c = plumbing.fractureToughness (10 MPa·m^0.5)
NEUTRAL    tip buoyancy drive ≤ 0 (level of neutral buoyancy)
FROZE      speed < H / t_s,  t_s = (w/2)² / (4 κ λ²),  λ from exp(−λ²)/(λ(1 + erf λ)) = L√π/(c (T_m − T_wall))
           (Turcotte & Schubert 4.18);  T_wall = mean of 8 HeatField samples along the path
```

Because the wall temperature is read from the heat field, earlier intrusions pre-heat the path and
later dikes travel further. The tip advances in distance sub-steps of at most one cell (a tip
crosses a block in seconds on the default clock), bounded by `speed × Δt`. Each crossed cell gets
the sheet's volume share, composition and enthalpy through `MagmaCells.intrude`.

Path: vertical, tilted down the gradient of surface load (`ρ g h_surface` from `WorldReads` floors,
smoothed over a length equal to the tip depth) with `plumbing.loadDeflection` = 3 over a depth scale
of 1500 m (hephaestus values; parametrised, flagged). The hephaestus Ornstein–Uhlenbeck noise is
removed. Strike is radial to an existing reservoir or edifice, else `plumbing.stressAzimuth`
(derived default: hash of the site uid; PINNED; a stand-in for the regional stress the game does
not model, flagged). Starting breadth: the source's equivalent diameter for a `MeltSource`, the
reservoir's width for a reservoir (at least one cell). `plumbing.maxMoltenDikes` (default 8) is a
performance budget; an existing molten dike always takes new excess first.

Outcomes (all decided by the above):

1. The tip enters a cell whose crystal fraction is below lock-up → the dike merges; its volume and
   enthalpy recharge that reservoir. While molten the dike is a connection (below).
2. Stalled molten with magma pressure above `σ_v + tensile` → becomes a `Sill`.
3. Stalled otherwise → `STALLED_MOLTEN` for `t_s`, retried with new excess each step; then `FROZEN`:
   the object is dropped, its cells keep `m` and cool to a plutonic sheet.
4. The tip reaches the surface → a `ConduitState` opens there. Inside the main vent's crater it
   feeds that vent; elsewhere core raises `PlumbingEvent.FlankBreakout` and adds a vent record
   (`EruptionDriver.opensOnFlank`, `MagmaSystem.reachesSummit` and Paper's `canDoFlankEruption` are
   deleted). The tip reaching an air cavity underground hands over to `Breach` (section 5).

**Sill** (penny crack at the arrest level): grows while `K_I = 2 ΔP sqrt(R/π) ≥ K_c`;
`V = 8 (1 − ν) ΔP R³ / (3 μ)`, `w0 = 4 (1 − ν) ΔP R / (π μ)` (standard LEFM; Menand 2011 for the
criteria, *(verify)*). Each growth increment is deposited into the cells of the disc.

**Deposition and incubation.** `MagmaCells.intrude(cell, volumeM3, Magma)`: `x = V/V_cell`,
`m += x (1 − m)`, composition and volatiles mix by mass, `h = h (1 − x) + h_magma x`; the displaced
rock volume is booked to `Deformation` (uplift readout; the column is not moved — flagged). A cell
that is full passes the excess to the cell above. A thin sill inside a 40 m cell freezes by cell
averaging; repeated intrusion raises the mean enthalpy until the cell stays above its solidus. That
is thermal incubation (Annen et al. 2006) with no rule of its own. Flagged bias: a smeared thin
sill cools slower than a real one near its contacts and faster than the stack interior; S3 reports
the simulated incubation time beside the closed form
`t_inc = π k² (T_sol − T_0)² / (4 q² κ)`, `q = ρ v (c ΔT + L)/2`.

**Wall and roof melting, assimilation, crystallisation.** A rock cell heated above its own solidus
(`RockTable` silica through `PhaseModel`) gains `m` by its melt fraction; the latent heat is already
in `h`; its silica and water mix into the bulk, moving the body towards silica and costing heat
(energy-constrained assimilation falls out of conservation). Where loss wins, `T` falls and `X`
rises; below the solidus the cell's magma part is plutonic rock and the body has shrunk.

**Reservoir** (derived): connected component (6 neighbours) of cells with `m ≥ 0.5` and
`X < magma.lockUp`. `ReservoirFinder` labels incrementally: cells crossing the threshold are queued,
a bounded union-find pass runs per plumbing step, with a rebuild of a component when a cell leaves
it. A stable id follows the component with the largest overlap. Several reservoirs coexist, merge
when they touch and split when a neck freezes. Per reservoir and plumbing step:

```
convection     if Ra = g α ΔT L³ / (κ ν) > 1e3 (onset of convection in an enclosed fluid body): member cells
               are mixed to the mass/enthalpy mean; otherwise cells keep their own values
wall flux      F = 0.1 ρ c (g α κ² / ν)^(1/3) ΔT^(4/3)   (Huppert & Sparks 1988, (verify)); F A Δt moves from
               the pool to each boundary cell, capped so the boundary cell does not pass the pool temperature
settling       crystals leave to floor cells at v = Δρ g d² / (18 η) × (1 − X)^4.65, d = magma.crystalSize (2 mm);
               they carry crystalSilicaDeficitWt (6 wt% below the melt): the melt gains silica and volatiles,
               the floor becomes cumulate mush and then gabbro
pressure       dP/dt = (Q_in − Q_out + dV_phase/dt + dV_gas/dt) / (V β),  β = 1e-10 + 3/(4 μ) + φ_gas / P
volatiles      dissolved H2O ≤ 0.411 sqrt(P_MPa) wt% (Wilson & Head 1981); CO2 ≤ 5e-4 P_MPa wt% (Dixon 1997, (verify));
               S_melt = S_tot / (1 + x_gas (D − 1)), D from 30 (mafic) to 300 (silicic), log-interpolated
               (Wallace & Edmonds 2011, (verify), flagged); exsolved gas by ideal gas per species
outgassing     exsolved gas leaves through the roof with e-folding time 2R / v_Stokes(bubble) into
               GasField.injectSubsurface at the roof cells; through an open conduit in proportion to its openness
wall creep     τ_r = η_wall(T_shell) / ΔP, η = 1e19 Pa·s at 700 °C, E_a = 3e5 J/mol (Jellinek & DePaolo 2003, (verify));
               the share τ_c/(τ_c + τ_r) of an excess is absorbed as inelastic growth (booked as uplift)
rupture        P_over ≥ 2 × tensile(roof) → a dike nucleates at the highest member cell
roof collapse  P_over ≤ −rock.roofStrength → PlumbingEvent.RoofCollapse(volume = withdrawn volume) (caldera hook)
death          when no cell is below lock-up the reservoir leaves the list; its cells cool as mush, then plutonic rock
```

**Connections.** A molten dike joining source and reservoir, or two reservoirs, moves magma by the
hephaestus `MagmaTransfer` exact pairwise relaxation with slot conductance `C = w³ l / (12 η L)`:
`moved = |ΔP₀| (1 − exp(−C (1/S_f + 1/S_t) Δt)) / (1/S_f + 1/S_t)`, `S = V β`; stable at any step.
It freezes on stall after `(a²/κ)(1 + L/(c ΔT))`.

**Conduit.** `ConduitState(feedId, ventX, ventY, ventZ, lengthM, radiusM, quietS)`. The radius starts
from the dike opening and follows the wall heat balance (Bruce & Huppert 1989):
`dr/dt = (q_adv − q_cond) / (ρ (L + c ΔT))`, replacing the 2..25 m interpolation by composition.
Openness `1 − sqrt(quiet/freeze)`, `freeze = (r²/κ)(1 + L/(c ΔT))`; reopening needs plug failure
`2 C δ / r` (hephaestus). Groundwater enters between the water table and the fragmentation depth as
a well screen (Hvorslev 1951): `Q = ρ_w F K L/2`, `F = 2π L / ln(L/r + sqrt(1 + (L/r)²))`, K ×
`speed.hydrothermal`.

**Unrest** (per volcano, from real sources, deterministic accumulators): quakes = dike tip advance
(`unrest.hypocentresPerKm` 25, each a `SeismicEvent(x, y, z, magnitude)` with moment `μ w ΔA`) + the
Voight (1988) term `background / (1 − P/P_fail)` per reservoir; uplift = Mogi per reservoir
(`dV = V β_c ΔP` + inelastic growth) + `DikeDislocation` per molten dike + intrusion volume (readout
only, never written to blocks); tremor = `seismicEfficiency × drain × drivingPressure`; gas flux
from `GasBudget`. Felt amplitude at a player `10^M (100 m / r)^1.5` (hephaestus presentation
heuristic, flagged).

**Ageing.** `Plumbing.age(years)` runs plumbing and the heat sections of that volcano's domain ahead
by the given physical time under the tick budget (a resumable job; faces to other domains are held
at their current values; groundwater of the domain is relaxed to steady state afterwards). It is
the same code as normal stepping and catch-up, produces no blocks until it ends, and does not move
`clockS`: it computes the site's history before the player met it. Hand estimate (not simulated):
at the default 0.05 m³/s a pulse of ~1e8 m³ leaves the source every ~66 years, so a reservoir needs
thousands of years; `gaia.siteAge` therefore defaults to 10 000 years (boundary condition, flagged;
open: S3 prints time-to-first-reservoir and the ageing cost for the defaults and may change it).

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
`ManualFeed`. `MagmaSystem` shrinks to the per-conduit integrator:
`Step step(double dtS, MagmaFeed feed, VentEnvironment env)`. It keeps the adaptive sub-stepping
(`MAX_CHANGE_PER_SUBSTEP`, numerical), the exact relaxation of the driving pressure, the classifier
and the Voight term. What changes:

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
below the freezing speed), now on the real length and radius. `EruptionDriver.feed`, `Placed` and
`EruptionClassifier` are unchanged. Driver stepping moves from the hosts into the `plumbing`
engine; hosts read `Plumbing.lastTick()` (`EruptionDriver.Tick`) and `PlumbingEvent`s.

### 2.8 Control modes

`ControlMode { MANUAL, DYNAMICS }` in `VolcanoRecord` (format 2); `enabled` stays a pause of the
volcano's physics. Both modes feed the same engines.

- **DYNAMICS**: the site supplies; nucleation, vents, start, style and end are outcomes.
  `start`/`stop` resume and pause the site's supply and plumbing (they do not force an eruption).
- **MANUAL**: the site supply is not applied and nothing nucleates by itself. `start [vent]` opens a
  `ConduitState` at that vent fed by a `ManualFeed`: the user's magma (`magma.*` nodes), an
  overpressure solved by bisection so that `Conduit.solve` delivers `lava.supply` (0 = the style's
  typical rate) and unlimited capacity. `stop` closes it. The style is forced by the user
  (`eruption.style`), exactly as today; on Paper the existing vent engines keep doing what the
  manual commands make them do, and core additionally gets the conduit's heat, gas and groundwater
  inflow, so a manual volcano grows an aureole and fumaroles too. `intrude` places a dike or sill
  pulse by hand through the same `MagmaCells.intrude` path (available in both modes). Existing
  intrusions and reservoirs keep cooling under physics.
- Switching mode never resets field state.

Gaia: `SiteSurvey` scores candidate columns from `CaveObserver` records (already-loaded data only):
an elevated lava-filled cave above the candidate raises the score, as does distance from other
sites; the best candidate in the searched area wins, ties by coordinate order. Gaia creates a
volcano in dynamics mode with a site (supply and composition) and ages it by `gaia.siteAge`; it
sets no overpressure. Which area Gaia searches and which supply and composition a site gets are
world generation (seeded from the world and the site coordinates), not physics: flagged as boundary
conditions.

### 2.9 Geothermal features (`geo`)

Evaluated for active column cells only (steam flux > 0, `shallowC` more than 5 K above climate, gas
above 1 ppm, or spring discharge), when a shallow value changes by a quantum. One feature per cell.
`boil_s = T_sat(p_atm(elevation))`; `boil_r = T_sat` at the pressure at depth `R` below the table.
Placement inside the cell is deterministic: springs, pools and geysers at the block column with the
lowest floor, fumaroles at the column with the highest-K surface kind; ties by coordinate order.
There are no rolls, count caps or spacing rules: a feature takes heat (advective discharge) and
water (`Q_spring`, boil-off) out of its own cell, which is what spaces features.

| Kind | Condition (fields only) | Expression |
|---|---|---|
| WARM_GROUND | `shallowC` > 0 °C and above climate | snow and ice melt, no snow forms (effects) |
| FUMAROLE | steam flux > what the soil condenses, `k (boil_s − T_surface)/R / L_v`; table below the floor | `WorldEffect.FUMAROLE(intensity = flux)`: particles and sound, no blocks |
| SULFUR_DEPOSIT | column `sulfurKgPerM2 × area ≥` one block's sulfur mass (`ρ_S × blockVolume`) | one `SULFUR` block per block's worth of mass (the mass is debited); `SULFUR_SPIKE` on sulfur once its neighbours are sulfur (vanilla then grows it to its own limit of 2) |
| HOT_SPRING | head ≥ ground (spring discharge > 0), 37 °C ≤ `shallowC` < `boil_s` | pit 1 to 4 deep (depth = head excess in blocks, at most vanilla's 4), water sources; the floor becomes `POTENT_SULFUR` once the column has scrubbed sulfur (vanilla: bubbling pool with nausea) |
| GEYSER (periodic) | `boil_s ≤ shallowC ≤ boil_r`, saturation ≥ 0.6, resupply < boil-off | pool as above + `MAGMA_BLOCK` under the potent sulfur |
| GEYSER (continuous) | `shallowC > boil_r`, Darcy resupply ≥ boil-off | pool + a held `LAVA` source under the potent sulfur |
| CINNABAR | 80–160 °C, saturation ≥ 0.5, a spring or geyser in the cell or a neighbour, scrubbed sulfur present | `CINNABAR` converts pool-rim rock |
| biome | `world.biomeChanges` on and a POTENT_SULFUR feature exists | `HostWorld.setBiome(x, y, z, SULFUR_CAVES)` (optional host method) |
| retire | the condition is false and the stored water or mass has drained | pool water removed, the hidden magma/lava block becomes rock; sulfur and cinnabar stay |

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
| Rock metamorphism | `peakC` ≥ 300 °C baked (dirt family → coarse dirt → stone, sand → sandstone, red sand → red sandstone, clay → terracotta, gravel/cobblestone/infested → stone); lava or magma contact: stone → rock of the intruding composition | `AlterationTable` (the legacy `VolcanoMetamorphism.metamorphoseBlock` table with its unreachable stone and copper branches made reachable); applied once per block (baked bit) |
| Copper oxidation | one stage per `acidDose` threshold | waxed copper skipped; the host scans the cell on crossing |
| Gas hazard | `GasHazard.effect(so2, h2s, co2)` → nausea, poison level, damage per second | the host applies potion effects and damage; poison-immune mobs take the damage directly (legacy rule) |
| Entity burning | ground > 120 °C or in a fumarole jet | fire ticks proportional to the excess (the legacy formula grew with distance) |
| Dropped food cooking | item entity position, dose `∫(T − 70 °C) dt` ≥ cook dose | the host scans item entities in active cells only |
| Mob spawn suppression | spawn block > 50 °C or gas at nausea level | |
| Lava seeping into caves | `Breach` (section 5) | replaces the random seep and the cone formula |
| Tremor | `SeismicEvent`s, felt amplitude by distance | every event is shown; no status roll |
| Succession gating | `EffectRules.plantsTolerate(soilC, so2ppm)` | replaces every `getHeatValue`/`scaleFactor` test in `VolcanoSuccession`; nothing else there changes |

### 2.11 Settings added

All are registered in a class loaded together with `Settings`, and listed in
`.github/docs/settings.md` (`SettingsDocTest`).

| Key | Default | Scope / apply | Meaning |
|---|---|---|---|
| `budget.tickMillis` | 2 | GLOBAL, LIVE | wall time per tick for the subsurface engines of one world |
| `world.blockWrites` | 800 | WORLD, LIVE | blocks written per tick by all engines |
| `heat.geothermalGradient` | 30 K/km | WORLD, LIVE | background geotherm |
| `water.initialDepth` | 20 m | WORLD, LIVE | initial table depth under high ground |
| `water.rainMax` | 2 m/yr | WORLD, LIVE | precipitation at biome downfall 1 |
| `water.weatheredDepth` | 50 m | WORLD, LIVE | depth to which the surface kind sets permeability |
| `water.scanSectionsPerTick` | 4 | WORLD, LIVE | cave observer budget |
| `gas.layerHeight`, `gas.eddyDiffusivity`, `gas.entrainment`, `gas.scrubLength` | 10 m, 5 m²/s, 0.01 m/s, 100 m | WORLD, LIVE | surface gas layer and scrubbing |
| `geo.reservoirDepth` | 10 m | WORLD, LIVE | shallow depth that features read |
| `plumbing.supply` | 0.05 m³/s | VOLCANO, LIVE | deep supply of the site (0 = none) |
| `plumbing.sourceVolume` | 1e10 m³ | VOLCANO, LIVE | elastic volume of the deep source |
| `plumbing.fractureToughness` | 1e7 Pa·m^0.5 | VOLCANO, LIVE | K_c |
| `plumbing.loadDeflection` | 3 | VOLCANO, LIVE | dike tilt per unit load slope |
| `plumbing.stressAzimuth` | auto: from the site uid | VOLCANO, PINNED | regional stress direction |
| `plumbing.maxMoltenDikes` | 8 | VOLCANO, LIVE | performance budget |
| `magma.lockUp` | 0.5 | VOLCANO, LIVE | crystal fraction where a mush stops flowing |
| `magma.crystalSize` | 0.002 m | VOLCANO, LIVE | settling |
| `rock.shearModulus`, `rock.poissonRatio`, `rock.roofStrength` | 3e9 Pa, 0.25, 2e7 Pa | VOLCANO, LIVE | elastic crust (tensile strength comes from `RockTable`) |
| `gaia.siteAge` | 10000 yr | WORLD, LIVE | history simulated for a Gaia site |
| `effects.evaporation`, `effects.burn`, `effects.gasDamage`, `effects.spawnSuppression`, `effects.breach` | on | WORLD toggles | server-admin switches for what touches players' worlds; they gate the host effect, never the physics |
| `inspect.updateTicks` | 5 | GLOBAL, LIVE | inspect refresh |
| `visual.bytesPerTick` | 4096 | GLOBAL, LIVE | per-viewer protocol budget |

Existing `speed.heatConduction`, `speed.hydrothermal`, `speed.gasDiffusion` are used as in 2.2–2.5.
`Clock.seconds(layer, ticks, speed)` is deleted.

### 2.12 Remaining thresholds and chosen constants

Everything not derived. Material properties and published law coefficients are not listed.

| Value | Where | Kind | Reason it remains |
|---|---|---|---|
| crystal fraction 0.5 (`magma.lockUp`) | reservoir membership, lava vs magma block | rheological | Marsh 1981: a crystal mush stops behaving as a liquid near 50–60 %; a sharp limit stands in for a steep viscosity rise. Setting. |
| `m ≥ 0.5` | a cell counts as magma for reservoirs | numerical | majority rule of a mixed cell |
| Ra > 1e3 for mixing | reservoir convection | physical criterion | onset of convection in an enclosed body; order of magnitude only |
| Nu cap 200, Ra_c 40 | hydrothermal convection | 40 is the Lapwood value; 200 bounds the explicit step | the cap is numerical |
| 2 × tensile strength | dike nucleation | physical criterion | hoop stress at a pressurised cavity (Tait et al. 1989) |
| `plumbing.sourceVolume` 1e10 m³ | melt source | unobservable | sets the pulse size; nothing in a Minecraft world constrains it |
| `plumbing.loadDeflection` 3, 1500 m | dike path | parametrised | hephaestus values; a full stress solution is out of scope |
| `plumbing.stressAzimuth` from a hash | dike strike on flat ground | boundary condition | regional tectonics is not modelled; fixed per site, not drawn per event |
| `plumbing.maxMoltenDikes` 8 | plumbing | performance | not physics; reported when hit |
| Gaia site choice, supply, composition, `gaia.siteAge` | Gaia | boundary conditions | world generation |
| sulfur partition D 30–300 | volatiles | uncertain coefficient | literature range, *(verify)* |
| SO2 share `(T − 100)/300` | gas speciation | empirical | hephaestus fit; a gas equilibrium model is out of scope |
| `gas.scrubLength` 100 m | scrubbing | uncertain coefficient | concept from Symonds et al. 2001, value chosen |
| `gas.layerHeight` 10 m, `eddyDiffusivity` 5 m²/s, `entrainment` 0.01 m/s, slope 0.05 | gas field | closure of a 2D layer model | no weather or wind model yet |
| `geo.reservoirDepth` 10 m | shallow state | resolution | sub-cell near-surface layer (hephaestus) |
| 37 °C, saturation 0.6 and 0.5, 80–160 °C | feature names | naming / mineral stability | hot-spring definition (above body temperature); a geyser needs liquid; cinnabar deposition range (hephaestus) |
| aureole 300 °C | baking | mineral reaction onset | hornfels-facies onset; one grade only because the block palette has one |
| 60 °C plants, 300 °C wood, 120 °C entities, 50 °C spawn, 70 °C + dose cooking | effects | biological / gameplay | protein denaturation and wood ignition; gameplay values where no single physical limit exists |
| SO2 5 / 100 ppm, H2S 100 / 500 ppm, CO2 40 000 ppm | `GasHazard` | health limits | NIOSH irritation and IDLH values *(verify)*; nausea at the first, damage at the second |
| felt amplitude `10^M (100 m/r)^1.5` | tremor effect | presentation | hephaestus heuristic; affects shaking only |
| 1 K allocation, 0.05 K sleep, 1 mm head, 1 ppm gas | activity | numerical tolerances | decide what is stored and stepped, not what happens |
| `MAX_CHANGE_PER_SUBSTEP` 0.01 | `MagmaSystem` | numerical | existing |
| cell shift `s`, dike display floor (one block), blackstone as gabbro | expression | display | block resolution, like `scale.lavaDisplayThickness` |
| `FIXED_SURFACE` water ≥ 2 blocks never evaporates | effects | world protection | removing a sea block by block is not evaporation at this scale |
| classifier thresholds, `Unrest` alert ratios | naming | existing | observe-only |

## 3. Grids, stepping, budgets, threading

**Storage.** `Long2ObjectOpenHashMap<HeatSection>` keyed by `Keys.section`, a one-entry last-section
cache and six cached neighbour references per section (fixed up on allocate/free).

```java
final class HeatSection {
    final long key; final ScaleDomain domain;
    float[] h;            // J/m³ per cell
    byte[]  mat;          // BlockKind ordinal; the generic crust until a bulk read verified it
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
generic crust material and is flagged unverified; the first `readSection` after a load fills the
real materials (blocks win). Only expression, observation and effects need loaded sections.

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
    public static final int LAVA = 0, MAGMA = 1, FEATURE = 2, ALTER = 3;          // priority classes
    public void place(int priority, int x, int y, int z, BlockKind kind, byte mode);
    public void alter(int priority, int x, int y, int z, Alteration op);
    public void flush(HostWorld world);            // one place() and one alter() call per tick; nearest viewer first within a class
    public void sectionLoaded(long sectionKey);    // releases what was parked for it
    public long written(); public long parked();
}
```

Writes to sections that are not `open()` are parked per section in primitive buckets at no per-tick
cost. `LavaField.sync` is rerouted through it at the highest priority (its own 500-block cap becomes
its share), so there is one world-wide budget. Per-tick work that is not heap-driven is limited to
plumbing ODEs (a few objects per volcano), dike tips, write draining and inspect sampling. Target
(reported by a benchmark, not asserted): 50 volcanoes ≤ 2 ms/tick, ≤ 64 MB of fields.

**Threading.** One writer per `WorldRuntime`, as now: Paper wraps every use in
`synchronized(runtime)`, Fabric runs on the server thread. No engine starts threads. Listener-side
reads (`holds`, `Fields`) take the same lock on Paper; open: S4 measures `BlockFromTo` contention
and, if it shows, publishes `holds` as an immutable per-section bitset snapshot. Hook, not enabled:
heat section steps read neighbours' previous values and write their own section only, so a due
batch is structured as compute-then-commit and can be fanned out later; `HostWorld` and
`WorldReads` stay on the world thread.

## 4. Engine coupling

```
Site ─ supply ─▶ MeltSource ─ rupture ─▶ Dike ─┬─ volume, composition, enthalpy ─▶ MagmaCells (cells of HeatField)
                                               ├─ stalls ─▶ Sill ─▶ MagmaCells
                                               ├─ reaches a reservoir ─▶ connection (MagmaTransfer)
                                               └─ reaches the surface ─▶ ConduitState / FlankBreakout
HeatField ◀─▶ MagmaCells     conduction melts walls (assimilation) or freezes margins (mush, pluton);
                             wall temperature feeds back into dike freezing
MagmaCells ─▶ ReservoirFinder ─▶ Reservoir (pressure, volatiles) ─▶ rupture ─▶ Dike
Reservoir | MeltSource | ManualFeed = MagmaFeed ─▶ MagmaSystem.step ─▶ Conduit.solve ─▶ VentOutput
VentOutput ─▶ EruptionDriver.feed ─▶ lava (LavaField.source), bombs, ash, flows (host engines, later stages)
           ─▶ GasField.injectSurface (species)        ─▶ HeatField (conduit wall loss, HeatSource)
LavaWorld.rockTemperatureC ─▶ HeatField top boundary
Groundwater ─▶ HeatField (Darcy advection, Nusselt, boiling resupply) ─▶ steam ─▶ Groundwater.withdrawKg
Groundwater ─▶ ConduitState (Hvorslev inflow) ─▶ VentEnvironment.aquiferInflowKgPerS ─▶ Conduit wet branch
Reservoir roof, stalled dikes ─▶ GasField.injectSubsurface ─▶ scrubbing (sulfurKgPerM2, acidDose) ─▶ surface layer
HeatField + Groundwater + GasField ─▶ Shallow ─▶ Geothermal features, EffectRules, Inspector
MagmaCells + peakC ─▶ BlockExpression ─▶ BlockWriter ─▶ HostWorld.place / alter
blocks (reconcile, blockChanged) ─▶ MagmaCells (removed volume and enthalpy), Breach
Plumbing + Reservoir + ConduitState ─▶ Seismicity, Deformation ─▶ Unrest, SeismicEvent ─▶ tremor effect, alert
```

How the lumped model is replaced is the table of 2.7. In manual mode the same chain starts at
`ManualFeed` instead of a reservoir; everything to the right of `MagmaFeed` is identical. On Paper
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
// Host
Collection<Viewer> viewers(HostWorld world);        // players: uuid, position, look target, mod version or 0
void send(Viewer viewer, byte[] message);           // typhon:visual; only for viewers with a mod version
void effect(HostWorld world, WorldEffect effect);   // vanilla rendering: particles, sounds, shake
void show(Viewer viewer, InspectView view);         // action bar, boss bar, marker particles
```

## 5. Block expression and reconcile (`express`)

The simulation is authoritative; blocks are its expression, written late and only where loaded.

**Desired state per cell** (2^s × 2^s blocks per layer), from `MagmaCells` and the heat field:

| Cell state | Blocks |
|---|---|
| `m > 0`, X < `magma.lockUp` | `round(m × blocksPerCell)` blocks of `LAVA` (source, held) |
| `m > 0`, lock-up ≤ X, T ≥ solidus | the same count of `MAGMA_BLOCK` (mush) |
| `m > 0`, T < solidus | the same count of `PhaseModel.plutonic(silica)`: `GABBRO` (< 52 wt%), `DIORITE` (< 63), `GRANITE` |
| rock with `peakC` ≥ 300 °C | `Alteration.BAKE` once (baked bit); `Alteration.CONTACT` on rock blocks adjacent to a shown lava or magma block |
| dike or sill cell on the sheet's path, molten | at least one block along the sheet plane (display floor, flagged); the true volume stays in `m` |

Which blocks of a cell are filled: the cell's blocks are ranked by the magma fraction interpolated
bilinearly from the neighbouring cells to each block centre (ties by local index), so bodies are
smooth and the count stays volume-true; sheets rank along their plane. Only natural ground is
replaced (`MODE_CONVERT`): air, fluids, block entities, protected blocks and player builds are
left alone, and such a block is simply not `shown`. Air is filled only by `Breach`.

**Change-driven.** A cell is queued when its class or count changes (X crossing lock-up, T crossing
the solidus, `m` crossing a block's worth, `peakC` crossing the grade). The queue goes to
`BlockWriter` (priority `MAGMA`, nearest viewer first). The `shown` mask of the cell (one bit per
block, plus the cell's shown kind) records what was actually written; it is set when the write was
flushed to an `open()` block.

**Suppression of vanilla lava.** `express.holds(x, y, z)` = the block is shown as `LAVA`: one hash
probe and a bit test. `WorldRuntime.holds` ORs it with `lava.holds` and `geo.holds`; both hosts'
hooks ask only that:

- Paper `TyphonWorlds`: `BlockFromToEvent` (no flow from or into a held block), `BlockFormEvent`
  (no cobblestone/stone/obsidian from held lava), `PlayerBucketFillEvent` (see below),
  `BlockIgniteEvent`/`BlockBurnEvent` with cause `LAVA` from a held block (no fire spread from
  chamber lava through cave air).
- Fabric: `FlowingFluidMixin`, `LavaFluidMixin` (random-tick fire), `LiquidBlockMixin` (reactions)
  ask `TyphonMod.holds`, which becomes `runtime.holds`.

**Player interaction and reconcile (blocks win against `shown`).** While loaded through
`blockChanged`, on load through `RegionLayer.reconcile` of `magma.cells` (one `readSection`):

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
floods a tunnel. If the cavity reaches open sky the breach is handed to plumbing as a
`FlankBreakout` and the lava field takes over. This is what a player digging into a chamber
causes, and it is the kept "lava seeping into caves during eruption" effect, now where a conduit,
dike or chamber really meets a cave. `effects.breach` (WORLD toggle, default on) lets a server
forbid the block writes; the pressure physics is not affected.

## 6. Persistence

Region layers (all version 1; payload per section or patch present; vertically sparse by key).
2D layers use the region key with `ry = 0` and act only when the reconciled section's column
matches (rule stated in each layer's javadoc).

| Layer id | Step | Content | `keep()` | Reconcile (blocks win) |
|---|---|---|---|---|
| `heat.cells` | S1 | per section: owner uid, shift, lastStepS, rate, flags; `mat` bytes; temperature quantised to u16 (0.05 K, −200..3076 °C) converted to/from enthalpy; `peakC` u8 log scale where present | regions with a due section inside the lag window | `mat` re-derived from blocks; state itself is not block-derived |
| `water.columns` | S2 | per patch: head f32, flags, observed aquifer level, shallowC, steam flux, budget counters | no | fixed-head flags re-derived from `WorldReads` when loaded |
| `gas.surface` | S2 | per patch: 3 species u16 log scale, `sulfurKgPerM2` f32, `acidDose` f32, vegetation dose | no | none |
| `magma.cells` | S3 (+`shown` used from S4) | per section with magma: `m` u8, silica u8 (40 + 0.15625 b wt%), h2o/co2/s u16 (wt% × 1e3), bodyId u16, flags (plutonic, baked), shown kind + shown bits | always (the simulation needs magma while chunks are unloaded) | section 5 |
| `geo.features` | S5 | per patch: feature kind, stage, anchor x/y/z, stored water and sulfur mass, the original blocks of the pit for restoration | no | a feature whose anchor block is gone is retired |

Regions are read lazily, when a due step, a query near a loaded section or a volcano's index needs
them; nothing is read wholesale at world open (unlike `lava.cells`). Each volcano's file lists the
region keys with live magma or due heat sections so the heaps can be rebuilt on open without
listing directories. Each engine tracks its dirty regions in a `LongOpenHashSet` and marks them in
`beforeSave` (no scan). `WorldRuntime.save()` calls every engine's `beforeSave` before
`store.save()`. `delete(volcano)` freezes the volcano's magma cells to rock (they stay in the
world), drops its plumbing objects and releases its domain's heat sections to the world layer.

`world.json` format 2 (strict keys): `clockS` is owned and always written by `WorldRuntime`; adds
`lavaPockets` (at most 256 Gaia candidates `x, y, z, blocks` from `CaveObserver`).

`volcano.json` format 2 (strict keys): adds

```
mode        "manual" | "dynamics"
vents[]     { name, x, y, z, shape: "crater"|"fissure", angle, length, origin: "main"|"user"|"flank" }
plumbing    { site { supply Magma, stressAzimuth }, source { overpressurePa } | null,
              dikes[] { id, state, arrest, path[], breadthM, openingM, volumeM3, magma, stalledS },
              sills[] { id, x, y, z, radiusM, volumeM3 },
              conduits[] { vent, feed, lengthM, radiusM, quietS },
              reservoirs[] { id, overpressurePa, gas { h2o, co2, so2, h2s } },   // geometry is rebuilt from cells
              crust[] { depthM, densityKgPerM3 }, gasBudget { … }, deformation { upliftM },
              regions[] }                                                        // region keys with live state
magma       { config (the remaining fields), state (driver bookkeeping: erupting, eruptionElapsedS, owed/seen counters) }
```

Reconcile on open: reservoirs are re-labelled from `magma.cells`; a stored reservoir id with no
cells is dropped; a dike or sill whose cells are gone is dropped. No migrations: files of format 1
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
- **Web** (Paper Javalin, `/v1`): `GET /v1/commands` returns `CommandTree.schema()`;
  `POST /v1/commands/run {root, args[]}` dispatches with a `WebSender` and returns `Reply.data` and
  lines. A token carries a permission set (default `typhon.*`; configurable per token in the web
  config). The typed routes stay as thin wrappers over the same executors:
  `GET /volcanoes`, `GET /volcanoes/{v}`, `GET|PATCH /volcanoes/{v}/config`,
  `GET /volcanoes/{v}/vents[/{vent}]`, `POST /volcanoes/{v}/start|stop` (optional `vent`),
  `POST /volcanoes/{v}/mode`, `GET /volcanoes/{v}/plumbing`, `GET /inspect?world&x&y&z`,
  `GET|PATCH /settings/{global|world/{w}|volcano/{v}}`, `GET /debug/engines`. Removed: the
  per-vent `metrics`, `status`, `builder` and `record` routes (their data is in `GET /volcanoes/{v}`
  and the vent object). The bundled web UI is updated in the same commit; the remote UI at
  typhon-ui.alex4386.me must be deployed together with the release.

### 7.2 The command tree

`<v>` is a volcano name, `<vent>` a vent name; `[x]` optional; `a|b` a choice. `/vol` is an alias of
`/volcano`. Permission nodes are in the right column.

```
/typhon                                            version, help for what the sender may use         typhon
/typhon create <name> [manual|dynamics]            volcano with a site and a main vent at your position   typhon.create
/typhon list [world]                               volcanoes: mode, alert, erupting, distance         typhon.list
/typhon near                                       volcanoes and vents affecting your position, hazards here   typhon.near
/typhon inspect [on|off]                           toggle inspect mode (gives the tool)               typhon.inspect
/typhon inspect layer <overview|heat|water|gas|lava|magma>
/typhon inspect pin [label]                        pin the block you look at (at most 8)
/typhon inspect unpin <n|all>
/typhon inspect pins                               table of pinned points, current values
/typhon inspect watch [seconds]                    trend of the pins over the window (default 60)
/typhon settings global [key] [value|inherit]      list / show / set                                  typhon.settings
/typhon settings world [world] [key] [value|inherit]
/typhon settings volcano <v> [key] [value|inherit]
/typhon gaia                                       status: enabled worlds, quotas                     typhon.gaia
/typhon gaia enable|disable <world>                                                                   typhon.gaia.worlds
/typhon gaia spawn [world]                         survey loaded candidates and create a site now     typhon.gaia.spawn
/typhon gaia candidates [world]                    lava pockets seen, with scores                     typhon.gaia
/typhon gaia spacing [blocks]                      get/set the minimum distance between sites (was bubble)   typhon.gaia
/typhon recover [on|off]                           succession tool (was successor)                    typhon.recover
/typhon web [token [duration]]                     dashboard link / temporary token                   typhon.web
/typhon debug engines [reset]                      per-engine tick cost, active/sleeping cells, lag, writes   typhon.debug
/typhon debug budget <heat|water|gas> [v]          energy / water / gas budgets and imbalance
/typhon debug section <heat|water|gas|magma> <x1> <z1> <x2> <z2> [file]   cross-section along a line → file
/typhon debug dump <v> [file]                      full plumbing state as JSON → file
/typhon debug cell [x y z]                         raw cell values (default: the block you look at)
/typhon debug map <v>                              re-render the web map of a volcano (was bluemap_rerender)

/volcano                                           same as /typhon list                               typhon.list
/volcano <v>                                       info: mode, alert, style, vents, reservoirs, record   typhon.volcano.info
/volcano <v> start [vent]                          dynamics: run supply and physics; manual: erupt the vent   typhon.volcano.start
/volcano <v> stop [vent]                           dynamics: pause; manual: end the eruption          typhon.volcano.stop
/volcano <v> mode [manual|dynamics]                                                                   typhon.volcano.mode
/volcano <v> set [key] [value|inherit]             config nodes and volcano settings (shows inherited / overridden)   typhon.volcano.set
/volcano <v> vent                                  list vents                                         typhon.volcano.vent
/volcano <v> vent add <name> [crater|fissure] [angle|auto]     at your position                       typhon.volcano.vent.add
/volcano <v> vent <vent>                           info
/volcano <v> vent <vent> set [key] [value]         vent-scoped config nodes                           typhon.volcano.vent.set
/volcano <v> vent <vent> main                      make it the main vent (was switch)                 typhon.volcano.vent.main
/volcano <v> vent <vent> goto                                                                         typhon.volcano.goto
/volcano <v> vent <vent> remove                                                                       typhon.volcano.vent.remove
/volcano <v> plumbing                              summary: supply rate, source, reservoirs, dikes, conduits, unrest   typhon.volcano.plumbing
/volcano <v> plumbing chamber [id]                 pressure, volume, depth, SiO2, T, crystals, H2O/CO2/S, gas fraction
/volcano <v> plumbing dikes                        id, tip depth, opening, speed, state, arrest cause
/volcano <v> plumbing conduit                      per vent: length, radius, openness, ascent speed, groundwater inflow
/volcano <v> plumbing gas                          species budget and surface flux
/volcano <v> plumbing unrest                       quakes/day, tremor, uplift, gas flux, alert
/volcano <v> plumbing age <years>                  simulate the site's history ahead (job; reports progress)   typhon.volcano.plumbing.age
/volcano <v> intrude dike [volumeM3]               one dike pulse from the source or shallowest reservoir   typhon.volcano.intrude
/volcano <v> intrude sill <depthM> [volumeM3]      one sill at that depth
/volcano <v> erupt dome <start|stop|explode>       manual products (Paper engines)                    typhon.volcano.erupt
/volcano <v> erupt flow [count] [full]             pyroclastic flow (was pyroclast)
/volcano <v> erupt collapse [radius] [depth]       caldera (was caldera; no oceanY argument)
/volcano <v> erupt slide [angle|auto]              landslide / lateral blast
/volcano <v> erupt quake [magnitude]               tremor effect
/volcano <v> build [off|height <y>]                builder (was builder y_threshold)                  typhon.volcano.build
/volcano <v> recover [on|off|here]                 succession (was succession / trigger)              typhon.volcano.recover
/volcano <v> goto [summit]                         teleport to the main vent or the summit            typhon.volcano.goto
/volcano <v> cool                                  freeze all lava (was quickcool)                    typhon.volcano.cool
/volcano <v> rename <name>                                                                            typhon.volcano.rename
/volcano <v> delete                                                                                   typhon.volcano.delete
```

Example output:

```
> /typhon create Etna dynamics
Created volcano "Etna" (dynamics) at 120, 71, -340.
Site: supply 0.05 m3/s of basalt (50.0 wt% SiO2, 1200 C, 1.0 wt% H2O, 0.2 wt% CO2, 0.12 wt% S); melt source 5000 m below the datum.
No reservoir yet. Use "/volcano Etna plumbing age <years>" to simulate its history, or wait.

> /volcano Etna mode
Etna is in dynamics mode: physics decides eruptions. "/volcano Etna mode manual" hands control to you.

> /volcano Etna plumbing
Etna - dynamics, alert MINOR_ACTIVITY, not erupting
Supply    0.048 m3/s delivered (site 0.050 m3/s); source at 21.4 / 30.0 MPa
Reservoir #1  1.9 km deep, 0.82 km3, 12.6 / 30.0 MPa, 54.1 wt% SiO2, 1068 C, 31 % crystals, gas 2.1 vol%
Reservoir #2  3.6 km deep, 0.11 km3, 4.0 / 30.0 MPa, 50.3 wt% SiO2, 1150 C, 12 % crystals
Dikes     3 molten (1 propagating, tip 1.2 km deep, 0.4 m/s), 17 frozen
Conduit   none open
Unrest    14 quakes/day, uplift 3.1 cm, gas 41 kg/s (CO2 33, SO2 2, H2S 6)

> /volcano Etna plumbing dikes
#21 PROPAGATING   tip 1210 m deep, opening 0.9 m, 0.41 m/s, from reservoir #2
#20 STALLED_MOLTEN tip 2480 m deep, opening 1.4 m, arrest NEUTRAL, freezes in 3.2 y
#19 FEEDING_SILL  sill 2470 m deep, radius 610 m, 0.9 m thick

> /volcano Etna set magma.lockUp
magma.lockUp = 0.5 (inherited from global "config")
> /volcano Etna set plumbing.supply 0.5
plumbing.supply = 0.5 m3/s (set on volcano "Etna"; global "config" has 0.05)

> /typhon debug engines
engine    last ms  avg ms  active  sleeping  lag s  written  parked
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
Inspect mode on. Look at a block; right-click to change the layer, left-click to pin.
```

### 7.3 Config nodes

`ConfigNode(key, type, min, max, unit, description, scope VOLCANO|VENT, choices)`; the registry
`ConfigNodes` uses the key grammar of settings (dots). `/volcano <v> set` lists settings of volcano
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
| `lavaflow:silicateLevel` (fraction) | `magma.silica` (wt%) | volcano node |
| `lavaflow:gasContent` (0..1) | `magma.water` (wt%) | volcano node |
| `magma:supplySilicaWt`, `magma:supplyTemperatureC`, `magma:supplyWaterWt` | `magma.silica`, `magma.temperature`, `magma.water`; new `magma.co2`, `magma.sulfur` | volcano nodes (the site's supply and the manual feed share them) |
| `magma:supplyRateM3PerS` | `plumbing.supply` | setting |
| `autostart:enable` | `/volcano <v> mode` | |
| `magma:chamberVolumeM3`, `chamberDepthM`, `hostTemperatureC`, `coolingTimeS`, `crystalSettlingTimeS`, `degassingTimeS`, `wallStrengthPa`, `wallStrengthVariation`, `conduitRadiusM`, `liquidusBasaltC`, `liquidusRhyoliteC`, `liquidusWaterDepressionCPerWt`, `crystallisationIntervalC` | removed (emergent, or `PhaseModel`) | |
| `magma:roofStrengthPa`, `shearModulusPa`, `poissonRatio`, `crustDensityKgPerM3` | `rock.roofStrength`, `rock.shearModulus`, `rock.poissonRatio`; crust density from blocks | settings |
| `magma:compressibilityPerPa`, `crystalSilicaDeficitWt` | `magma.compressibility`, `magma.crystalSilicaDeficit` | settings |
| `magma:frictionFactor`, `fragmentationPorosity`, `permeabilityM2`, `gasViscosityPaS`, `bubbleDiameterM`, `coalescenceViscosityPaS`, `slugLengthRadii`, `slugEjectaMassRatio`, `thermalDiffusivityM2PerS`, `criticalGraetz`, `brittleStressPa`, `domeViscosityPaS`, `collapseRichardson`, `fountainOpacityRateKgPerS` | `conduit.friction`, `conduit.fragmentationPorosity`, `conduit.permeability`, `conduit.gasViscosity`, `conduit.bubbleDiameter`, `conduit.coalescenceViscosity`, `conduit.slugLength`, `conduit.slugEjectaRatio`, `conduit.thermalDiffusivity`, `conduit.criticalGraetz`, `conduit.brittleStress`, `conduit.domeViscosity`, `conduit.collapseRichardson`, `conduit.fountainOpacityRate` | settings |
| `magma:ashMedianM`, `fluidClastMedianM`, `clastSigmaPhi`, `bombSizeM`, `pdcFinesSizeM`, `clastDensityKgPerM3`, `clastDragCoefficient`, `clastHeatCapacityJPerKgK`, `clastHeatTransferWPerM2K` | `clast.ashMedian`, `clast.fluidMedian`, `clast.sigmaPhi`, `clast.bombSize`, `clast.pdcFinesSize`, `clast.density`, `clast.drag`, `clast.heatCapacity`, `clast.heatTransfer` | settings |
| `magma:atmosphericPressurePa`, `airDensityKgPerM3`, `waterDensityKgPerM3` | removed (standard atmosphere from elevation; constants) | |
| `magma:waterAccessCoefficient`, `optimalWaterRatio`, `waterSuppressionDepthM` | `conduit.waterAccess`, `conduit.optimalWaterRatio`, `conduit.waterSuppressionDepth` | settings |
| `magma:backgroundQuakesPerDay`, `seismicEfficiency` | `unrest.backgroundQuakes`, `unrest.seismicEfficiency` | settings |
| `lavaflow:usePouredLava`, `lavaflow:allowPickUp` | `lava.acceptPoured`, `lava.allowPickUp` | volcano nodes |
| `bombs:explosionPower:min|max`, `bombs:radius:min|max`, `bombs:delay`, `bombs:baseY` | `bombs.power.min|max`, `bombs.radius.min|max`, `bombs.interval`, `bombs.baseY` | vent nodes (Paper) |
| `explosion:bombs:min|max`, `explosion:scheduler:size`, `explosion:scheduler:damagingSize` | `bombs.count.min|max`, `explosion.size`, `explosion.damageSize` | vent nodes (Paper) |
| `vent:craterRadius`, `vent:type`, `vent:fissureLength`, `vent:fissureAngle` | `vent.radius`, `vent.shape`, `vent.fissure.length`, `vent.fissure.angle` | vent nodes |
| `succession:enable`, `succession:probability`, `succession:treeProbability` | `recovery.enabled`; the two probabilities stay as `recovery.soilChance`, `recovery.treeChance` until the succession stage (flagged legacy rolls) | volcano nodes (Paper) |
| `ash:fullPyroclasticFlowProbability` | removed (column collapse comes from `Conduit`); `erupt flow … full` remains for manual use | |
| `geoThermal.doEvaporation`, `doFireTicks`, `deterMobSpawn` (JSON only) | `effects.evaporation`, `effects.burn`, `effects.spawnSuppression` | settings |
| `scale.*`, `speed.*`, `world.biomeChanges` | unchanged | settings |

Command renames:

| Old | New |
|---|---|
| `/typhon create [name] [style]` | `/typhon create <name> [manual|dynamics]` (style: `vent <vent> set eruption.style`) |
| `/typhon successor` | `/typhon recover` |
| `/typhon constructions`, `/typhon debug test`, `/typhon list` (dead) | removed; `/typhon list` now works |
| `/typhon debug bluemap_rerender` | `/typhon debug map` |
| `/typhon gaia worlds <w> …`, `bubble`, `enable-world`, `disable-world` | `/typhon gaia`, `gaia spacing`, `gaia enable|disable <w>`, `gaia spawn`, `gaia candidates` (`balance` removed) |
| `/vol <v> mainvent …`, `/vol <v> subvent <vent> …` | `/vol <v> vent <vent> …` (main vent is named `main`) |
| `/vol <v> create <crater|fissure|flank|autovent> <name>` | `/vol <v> vent add <name> [crater|fissure]`; flank vents are made by dikes |
| `mainvent start` / `stop` (Paper), `/typhon start|stop <v>` (Fabric) | `/vol <v> start [vent]` / `stop [vent]` |
| `autostart [enable|disable]` | `mode [manual|dynamics]`; the dump is `plumbing` |
| `mainvent config <node> [value]` | `set` / `vent <vent> set` |
| `mainvent status [STATUS]` | removed (alert is derived; `vent <vent>` shows it) |
| `mainvent style [value]` | `vent <vent> set eruption.style` / `vent.shape` |
| `mainvent info`, `status`, `record`, `summit` | `/vol <v>`, `/vol <v> vent <vent>` |
| `heat` | `/typhon inspect` |
| `magmachamber`, `dike` (dead) | `plumbing …`, `intrude dike|sill` |
| `quickcool` | `cool` |
| `teleport` | `goto` |
| `succession [enable|disable|trigger]` | `recover [on|off|here]` |
| `lavadome`, `pyroclast`, `caldera`, `landslide`, `tremor` | `erupt dome`, `erupt flow`, `erupt collapse`, `erupt slide`, `erupt quake` |
| `switch` | `vent <vent> main` |
| `builder` | `build` |
| `genesis`, `updaterate`, `shutdown`, `reload`, `save`, `debug`, `reset`, `near` (per volcano) | removed (`/typhon near` remains; saving follows the world save) |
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
    public boolean on; public InspectLayer layer; public boolean overlay;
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
(ray of 100 blocks, fluids included, done by the host as part of `Viewer`), samples it, samples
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
hotbar while sneaking = change layer (`PlayerItemHeldEvent` cancelled). Without the tool the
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

Channel `typhon:visual`, `VERSION = 2`, big-endian, `u8 type` + body. `HELLO(1)` is unchanged
(fixed across versions); `STATE(2)` keeps its body but its lava cells are now chosen per viewer.
`VisualMessage` permits the records below. Decoders validate every count against the remaining
bytes before allocating.

| Type | Direction | Body |
|---|---|---|
| `PART(3)` | both | `u32 stream, u16 index, u16 count, bytes`. Any encoded message over 32 KiB is split by `Chunker`; `Reassembler` caps a stream at 4 MiB and 64 open streams and drops a stream idle for 10 s. Replaces the refusal of states over 1 MiB. |
| `INSPECT(4)` | S→C | layer, target `i32 x,y,z`, `u8 kind`, `f32[]` values by fixed slot id (the `InspectSample` fields), volcano name, reservoir id, pins[] (pos, label, last value, 16 history samples) |
| `INSPECT_CONTROL(5)` | C→S | `u8 op` (ON, OFF, LAYER_NEXT, LAYER_PREV, LAYER_SET, PIN, UNPIN, CLEAR, OVERLAY_ON, OVERLAY_OFF, SUBSCRIBE), `i32 arg`; validated against the player's permission `typhon.inspect` and rate-limited (10 per second) |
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
resync). Subsurface streams (`PLUMBING`, `MAGMA_CELLS`, `HEAT_SLICE`, `GAS`) are sent only to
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
  `VolcanoGeoThermal.createTuffRing`, `doSOxDamage`.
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
| Heat (S1) | 1-D conduction against the erf solution on anisotropic cells; energy conserved to 1e-6 across multi-rate faces, the datum and a domain seam; allocation halo and freeing; closed-form catch-up within tolerance of stepped decay; `speed.heatConduction` scales the result as time does for a pure conduction case; lava rock temperature warms the ground below; step-size independence (1-tick vs 100-tick calls); layer round trip, another version set aside; runs with every section unloaded |
| Water, steam, gas (S2) | steady head between two fixed heads (analytic parabola); mound relaxation; budget imbalance at rounding level; input priority (surface > aquifer > recharge); sleep and wake; cave observer finds a flooded cave and a lava pocket; boiling latent-heat balance; heat pipe moves energy upward; no boiling above the critical point; gas mass budget closes; CO2 pools in a bowl; scrubbing yields sulfur mass; `speed.hydrothermal` and `speed.gasDiffusion` scaling |
| Plumbing (S3) | dike arrests by toughness, by neutral buoyancy at the stone/deepslate step, by freezing; parameter sweep of crust densities and magma water (report + assert that all three outcomes occur in the sweep); a warmer path travels further; sill volume law; repeated sills at high supply build a reservoir, at low supply only a pluton (both directions); simulated incubation time within a factor of 3 of the closed form; assimilation raises silica, lowers T, conserves energy and SiO2/H2O/CO2/S mass to 1e-6; cooling: crystals rise, the reservoir leaves the list, cells end plutonic by silica; merge and split labelling; connection relaxation exact at any step; a dynamics eruption starts only through a surface-reaching dike and off-summit arrival raises `FlankBreakout`; groundwater inflow makes the classifier say PHREATOMAGMATIC; manual feed delivers the configured supply and feeds heat and gas; mode switch keeps state; ageing equals stepping the same time; volcano.json format 2 round trip; no `Random` in new packages (grep test) |
| Expression (S4) | lava inside, magma-block margin, pluton after cooling, baked aureole; block count equals volume; `holds` true exactly for shown lava; write budget shared and respected; parked writes released on load; unloaded catch-up; reconcile: mined lava lowers `m` and `h`, changed pluton is released, water contact is consumed; breach fills a cavity and withdraws volume, a locked body does not flow; unverified sections stay closed |
| Geothermal (S5) | each feature appears from fields only and retires; determinism (same inputs → same features); sulfur blocks equal deposited mass; pool support blocks give the vanilla states (game test); `EffectRules` and `GasHazard` limits; sea water is never removed; `AlterationTable` covers the legacy table including stone and copper |
| Commands (S6) | unique paths and permissions; every node has help; dispatch and completion goldens; chat reply and web `Reply.data` come from one executor; generated `plugin.yml` permissions equal the tree; `docs` command table generated from the tree and compared (like `SettingsDocTest`); old names are not accepted |
| Inspect, protocol (S7) | session lifecycle, pins and ring buffers; sample equals `Fields`; v2 round trip of every message; `PART` reassembly of a 3 MiB state; hostile lengths and stream floods; feed range filter, versioning and byte budget; fallback selection by `modVersion` |
| Hosts | Fabric game tests: chamber lava does not flow or ignite; digging into a pressurised body breaches; magma survives save and reload; potent-sulfur pool, periodic and continuous geyser states; `/volcano` tree registered; inspect packet reaches a mod client. Paper: existing tests keep passing; a MockBukkit-free unit test of `PaperSender`/`AlterationTable` id lookup |

Benchmarks: `HeatFieldBenchmark` (ns/cell, section steps per ms, quiet and plume-active, 10k
sections), `GroundwaterBenchmark` (100k columns), `GasFieldBenchmark`, `PlumbingBenchmark`
(labelling of 50k cells, 32 dikes, 50 volcanoes; time to first reservoir and ageing cost for the
defaults), `ExpressionBenchmark` (blocks per ms, `readSection` cost, `holds` ns),
`GeothermalBenchmark`, `FieldsBenchmark` (ns per query), `CommandBenchmark` (dispatch and
completion), `InspectBenchmark`, `VisualFeedBenchmark` (100 viewers), `SubsurfaceWorldBenchmark`
(50 volcanoes for one simulated hour: ms/tick p50 and p99, MB).

## 12. Implementation steps

Each step ends with the full build green
(`./gradlew build`, including the Fabric game tests) and one or more conventional commits. A step
appends an "as built" note to this document where it had to differ.

### S1 — subsurface grid and heat field

Scope: `engine` (`Engine`, `EngineStats`, `EngineSet`, `StepBudget`; `BlockWriter` is S4), the
runtime clock, `field` (`ScaleDomain`, `CellGrid`, `RockTable`, `PhaseModel`, `WaterSaturation`,
`CylinderConduction`, `Fields` with the heat part), `heat` (conduction, Robin top, background,
lava top boundary, `HeatSource`/`HeatSink`, rate classes, due heap, pairwise faces, lazy catch-up,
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

Acceptance: the S1 tests of section 11 pass; `HeatFieldBenchmark` writes its report; a world with
no volcano allocates no heat section and the heat engine costs nothing per tick; an in-memory
world (`store == null`) works; `WorldRuntimeTest`/`LavaStoreTest` pass with the promoted clock;
both hosts build and their existing tests pass.

### S2 — groundwater, hydrothermal transport, gas field

Scope: `water` (`Groundwater`, `WaterPatch`, `WaterLayer` `water.columns`, `WaterBudget`,
`Shallow`, `CaveObserver` with the `aquiferY` and `lavaPocketY` `WorldReads` channels and the
`lavaPockets` list in `world.json`), permeability from `RockTable`, hydrothermal advection,
Nusselt convection, boiling and the steam heat pipe inside `HeatField`, `gas` (`GasField`,
`GasPatch`, `GasLayer` `gas.surface`, `GasSpecies`, `GasBudget`, subsurface path with scrubbing,
surface layer with dense-gas drift, `ppm`), `GasHazard` limits, the water and gas parts of
`Fields`, optional `HostWorld.aquiferLevel` (default only; Fabric generator query only if cheap).

Files: new `core/.../{water,gas}/*`; changed `heat/HeatField.java`, `field/Fields.java`,
`world/WorldRuntime.java`, `world/WorldReads.java` (only if a channel helper is needed),
`store/WorldFile.java`, `settings/Settings.java`; tests and `GroundwaterBenchmark`,
`GasFieldBenchmark`; `.github/docs/settings.md`.

Acceptance: the S2 tests pass; a hot source placed through `HeatSource` under a water table
produces steam flux at the surface within simulated days while pure conduction alone does not
(test); water and gas budgets close; no water block is written by anything; benchmarks report.

### S3 — magma plumbing, replacing the lumped model, control modes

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
reflected under their old node names until S6.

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
work on Paper as before (existing manual tests and a new parity test); the benchmark prints time
to first reservoir and ageing cost for the defaults, and `gaia.siteAge` is confirmed or changed
with a note.

### S4 — block expression, both hosts

Scope: `engine/BlockWriter` (shared budget, parking, `LavaField.sync` rerouted, lava-field
stepping moved into the `lava` engine of `WorldRuntime.tick`), writable `BlockKind` additions
(`MAGMA_BLOCK, GABBRO, DIORITE, GRANITE`) on both hosts, `express` (`BlockExpression`, `shown`
mask, change queue, `holds`, reconcile, `blockChanged`, water contact, `Breach`),
`AlterationTable` + `Alteration` + `HostWorld.alter` on both hosts (`BAKE`, `CONTACT`),
`WorldRuntime.holds` and the complete persistence wiring of all engines in `WorldRuntime`
(`save`, `close`, `delete`, `sectionLoaded`, `chunkLoaded`, re-scale), `Host.viewers` (positions
only, for write priority). Paper: `TyphonWorlds` suppression hooks on `runtime.holds`, fire
events, bucket rule; `VolcanoLavaFlow` no longer steps fields or calls metamorphism itself.
Fabric: mixins on `runtime.holds`, `FabricWorld.alter`, game tests.

Files: new `core/.../express/*`, `engine/BlockWriter.java`; changed `lava/{LavaField,LavaWorld}.java`,
`plumbing/{MagmaCells,MagmaLayer}.java`, `platform/{HostWorld,Host,BlockKind}.java`,
`world/WorldRuntime.java`; `server-bukkit/.../{TyphonWorlds,TyphonHost}.java`,
`volcano/lavaflow/VolcanoLavaFlow.java`, `volcano/intrusions/VolcanoMetamorphism.java` (table
moves out); `fabric/.../{TyphonMod,FabricWorld,FabricVolcano}.java`, `mixin/*`,
`fabric/src/gametest/.../TyphonGameTest.java`; tests and `ExpressionBenchmark`.

Acceptance: the S4 tests pass; Fabric game tests: chamber lava neither flows nor ignites, a dug
breach extrudes, magma survives save and reload and an unloaded region catches up on load; total
blocks written per tick never exceed `world.blockWrites` (test with lava and magma writing at
once); lock contention of `holds` on Paper measured and noted.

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
`volcano/commands/VolcanoCommand.java` (the `heat` action removed), `TyphonWorlds.java`,
`TyphonPlugin.java`, `volcano/log/VolcanoLogClass.java`; deleted `volcano/VolcanoGeoThermal.java`,
`volcano/utils/VolcanoConstruction*.java`; Fabric: new `FabricEffects.java`, mixins, game tests;
docs `.github/docs/volcano/geothermal.md`, `CHANGELOG.md`.

Acceptance: the S5 tests pass; grep finds no `getHeatValue`, `VolcanoGeoThermal` or
`VolcanoConstruction` in the repository; every row of table 2.10 has a test or game test naming
its driver; a volcano with a hot shallow body and a water table grows a fumarole field, sulfur and
a pool without any roll (scenario test with fixed inputs gives identical features twice).

### S6 — command system, config nodes, docs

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
mentioned outside the rename tables (grep test over docs and sources); web `POST /v1/commands/run`
and chat give the same `Reply.data`; the web UI builds.

### S7 — inspect tool and protocol v2

Scope: `inspect` (sessions, pins, views), `Fields.sample` completed, `Host.viewers` with look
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

## 13. Risks

- **Formation time and ageing cost** are hand estimates until S3 measures them. If ageing 10 kyr is
  too slow under the budget, the answer is a coarser ageing step for heat (already allowed by the
  stability limit) — not a shortcut model.
- **Sub-cell bodies.** A 40 m cell cannot resolve metre-scale sills; incubation by cell averaging
  is biased. S3 reports the bias; the cell shift can be lowered per volcano at a memory cost.
- **Neutral buoyancy in a vanilla crust** depends on two `RockTable` densities. If the sweep shows
  that dikes either all erupt or all freeze, the table values are revisited before any rule is
  added.
- **Per-section geometry ownership** is approximate where volcanoes with different pins overlap.
- **Mix-to-mean convection** is gated by a Rayleigh number of order-of-magnitude accuracy.
- **Blast radius of S3 and S6**: the `Magma` record, the trimmed config and strict JSON turn
  existing dev worlds' volcano files into `.unreadable` (allowed), and many tests are re-baselined.
- **Paper Brigadier registration** and **Fabric generator aquifer query** are open items with
  stated fallbacks.
- **Lock contention** from frequent Paper listeners calling `holds` is to be measured in S4.
- **Breach** can be used to farm lava; it is bounded by the body's volume and pressure and by the
  write budget, and can be switched off per world.
- **Literature coefficients** marked *(verify)* and hephaestus citations that its own
  `references.md` marks unverified carry that caveat into user docs until checked.
- **Remote web UI** must be deployed with the release that contains S6.
