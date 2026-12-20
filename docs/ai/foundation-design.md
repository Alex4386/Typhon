> This note may be out of date. The source comes first: read the code before acting on anything here.

# Typhon v1 — foundation stage design

Status: implemented; Steps A (settings and scales), B (platform API and persistence), C (lava) and D (hosts) are done. Where Step C had to differ from this text, the text was changed and the reason is in "Step C as built" at the end of section 5; for Step D see "Step D as built" (section 7.3). Branch `v1`. This document is the contract for the four
implementation steps at the end (A to D). Where it says "decision", the choice is made; where it
says "open", the implementing step must verify and may adjust, saying so in its commit.

Scope: settings and scales, a cubic-chunk-ready platform API, one persistence format for both hosts,
the lava fixes, and performance. Out of scope (extension points only): magma chamber formation, the
heat field, groundwater, geothermal, the command revamp, the inspect tool, ash/bombs, rendering.

Rules that apply everywhere:

- No backward compatibility. No loader, migration, alias or tolerated-missing-key for an old save
  file, config key or command name. A file of an unknown format version is not read: it is moved
  aside (`<name>.unreadable`) and logged.
- Physics in SI. Blocks appear only at the boundary, through `GeoScale` and the live time scale.
- Speed over memory: packed `long` keys in fastutil primitive maps, no boxing on a tick path.
- No vertical constants: never -64, 320, 63 or -54 in code. Read the world, observe the lava level.

---

## 1. What exists today (and what is wrong with it)

| Area | Today | Problem |
|---|---|---|
| Scale | `core.physics.VolcanoScale(metresPerBlock, secondsPerTick, cubicMetresPerBlock)`, derived per volcano as 4000 m over the build height, stored per volcano (plugin `autostart.json` `scale`, Fabric `volcanoes.json`) | One isotropic length, copied at creation, no layering, depends on build height (a 4064-block world would get 1 m/block) |
| Platform | `HostWorld`: `minY/maxY`, `surfaceY(x,z)`, `open(x,z)`, bulk `columns(...)` | Per-column load checks, sky assumed above, no sea level, no save location |
| Lava | `core.lava.LavaField`: per vent, 4 neighbours, every live cell updated every internal step (budget 20000), `ConcurrentHashMap<Long,Cell>` / `HashMap<Long,…>`, frozen volume shown by error diffusion (`carryM`), terrain re-read every 256 steps | Diamonds on flat ground; a large field eats the budget and lags; boxing; a thin flow can still place a block; changed terrain is seen late |
| Persistence | Plugin: `plugins/Typhon/Volcanoes/<name>/{core,autostart,mainVent}.json`, `vents/*.json`, `lava/<vent>.bin` every 60 s. Fabric: `<world>/typhon/volcanoes.json` with the lava field as Base64 | Two formats; whole field rewritten each time; up to 60 s lost on a crash; not tied to the world save; a world cannot move between hosts |

---

## 2. Settings and scales (`core.settings`)

### 2.1 Types

```java
/** One tunable. Registered once; engines of later stages register their own. */
public final class Setting {
    public enum Type { NUMBER, INTEGER, TOGGLE }        // a toggle is 0 or 1; INTEGER is a block Y
    public enum Apply { LIVE, PINNED }                  // PINNED: fixed per volcano when it is created
    public enum Scope { GLOBAL, WORLD, VOLCANO }        // the lowest layer that may override it
    public final String key;                            // "scale.horizontal"
    public final Type type; public final Apply apply; public final Scope scope;
    public final double min, max;                       // valid range of an explicit value
    public final String unit, description;
    /** The built-in default: a number, or derived from the world (may be unresolvable). */
    public final Derivation builtIn;
    public final boolean derived; public final String defaultText;   // "10", "auto: the world's sea level"
    public interface Derivation { double value(WorldProfile world, SettingsLayer at); } // NaN = cannot be derived
    public static Setting number(...); public static Setting derived(...); public static Setting toggle(...);
    public String check(double value);                  // why an explicit value is refused, or null
}

public final class Settings {                           // the registry
    public static Setting register(Setting s);          // throws on a duplicate key
    public static Setting speed(String name, double builtIn, String description);  // registers speed.<name>
    public static Setting byKey(String key);            // null if unknown
    public static List<Setting> all();                  // registration order
    public static final double INHERIT = -1;            // "follow the parent", at every layer
    // built-ins: see the table in 2.4
}

/** One layer: only the values overridden here. Resolution walks to the parent on every call. */
public final class SettingsLayer {
    public enum Level { BUILT_IN, GLOBAL, WORLD, VOLCANO }
    public SettingsLayer(Level level, String name, SettingsLayer parent, WorldProfile world);
    public double get(Setting s);                       // effective value; throws UnresolvedSettingException
    public double getOrNaN(Setting s);                  // the same, NaN instead of throwing
    public Resolved resolve(Setting s);                 // value + where it comes from; never throws (value NaN = unresolved)
    public SetResult set(Setting s, double value);      // INHERIT clears the override
    public Map<String, Double> overrides();             // what to persist: nothing else is written
    public void load(Map<String, Double> overrides);    // unknown keys are an error, not ignored
    public void pinAll();                               // volcano creation: pins every volcano-pinned setting, or throws Unresolved and pins nothing
    public void pin(Setting s, double value);           // volcano layer only, PINNED settings
    public Map<String, Double> pins(); public void loadPins(Map<String, Double> pins);
    public WorldProfile profile(); public void profile(WorldProfile world);  // nearest layer that has one; replaced when the lava level is observed
    public void detach(); public void rename(String name);  // a deleted or renamed volcano
    public void onChange(Consumer<Setting> listener);   // fires when a value this layer follows was written here or above
}

/** @param source the layer the value comes from; pinned = held by the volcano; inherited = source is not the layer asked;
 *  parentValue = what the parent says now */
public record Resolved(Setting setting, double value, SettingsLayer.Level source, String sourceName,
                       boolean pinned, boolean inherited, double parentValue) {
    public boolean unresolved();                        // value is NaN: an admin has to set it
    public String describe();                           // the one-line form hosts print
}
public record SetResult(boolean applied, List<String> warnings) {}
```

Storage inside a layer is a `double[]` indexed by registration ordinal (`NaN` = not set), so a
`get` is a short loop up at most four layers, without allocation. Engines read through `get` at the
start of each step, never caching across steps: that is what makes `-1` live.

Notes from Step A (implemented):
- `BUILT_IN` is not a layer object. A global layer has no parent; when no layer overrides, the
  setting's `Derivation` is evaluated with the profile of the layer asked and that layer itself, so a
  derived default sees overrides of its inputs (`scale.underground` reads `scale.meltSourceDepth`
  and `scale.datumY` where the question is asked).
- `Resolved` carries `inherited` as a component (a record cannot know which layer was asked), and
  `resolve` never throws: listings must be able to show "needs an explicit value".
- A pin does not remember the layer its value came from at creation. `pins()` persists values only
  and the origin has no use after creation; a pinned value reports the volcano as its source,
  `pinned = true`, and the parent's current value.
- On a volcano, a volcano-pinned setting exists only as a pin, never as an override: `set` replaces
  the pin (the re-scale), `load` refuses such a key in `settings`, `loadPins` reads `pins`.
- `scale.meltSourceDepth` is `PINNED` with scope `WORLD`: it is not copied into the volcano (its
  effect is pinned through `scale.underground`), but changing it warns like any pinned setting.
- The "N existing volcanoes keep their value" warning counts only volcanoes that follow the layer
  being changed: a world that overrides the setting shields its volcanoes from a global change.
- `-1` is "follow the parent" for every setting, so `scale.datumY = -1` cannot be set explicitly.
  Documented as a limit rather than giving one setting a different sentinel.
- `Type.INTEGER` was added for `scale.datumY`.

### 2.2 Layering rules

- Chain: built-in defaults (code) → global (host config) → world → volcano.
- `-1` (`Settings.INHERIT`) at any layer removes the override; the value then follows the parent
  **live**. Nothing is copied when a world or volcano is created, with one exception (pins, below).
- Only overridden values are persisted (`overrides()`); a layer without overrides writes `{}`.
- Every query (`resolve`) reports the value, the layer it comes from, and whether it is pinned.
  Hosts print this as e.g. `scale.time = 3.6 s/tick (inherited from global)` or
  `speed.hydrothermal = 2 (set on this volcano; world says 1)`.
- A setting is refused below its `Scope` (`world.biomeChanges` cannot be set on a volcano).
- `LIVE` settings (time scale, lava display thickness, every speed multiplier, toggles) take effect
  on the next step of every volcano that inherits them.
- `PINNED` settings (lengths, datum, volume) define the geometry a volcano's stored state is in.
  When a volcano is created, the effective value of every pinned setting is written into the
  volcano as a **pin**. A pin is not an override: `resolve` reports `pinned = true` and the
  parent's current value. This is the single place a value is copied, and it is what "apply to new
  volcanoes only" means.
  - Setting a pinned setting on the global or world layer while volcanoes exist below it: applied,
    and `SetResult.warnings` says "N existing volcanoes keep their value (list); new volcanoes use
    the new one".
  - Setting a pinned setting on a volcano itself is an explicit re-scale: allowed, the host freezes
    that volcano's lava first (`LavaField.freezeAll`), warning included. `-1` on a volcano re-pins it
    to the parent's current value, with the same freeze.

### 2.3 `GeoScale` and the world profile

```java
/** What a world is, as far as scales need it. Any field may be unknown. */
public record WorldProfile(int minY, int maxY, int seaLevelY, int lavaLevelY) {
    public static final int UNKNOWN = Integer.MIN_VALUE;
    public static final WorldProfile NONE;              // nothing known: what the global layer sees
    public boolean verticallyBounded();                 // minY and maxY known
    public boolean lavaLevelObserved(); public WorldProfile withLavaLevel(int y);
}

/** The pinned geometry of one volcano. Immutable; replaces VolcanoScale. */
public record GeoScale(double horizontalMetresPerBlock, double undergroundMetresPerBlock,
                       int datumY, double volumeScale) {
    public static GeoScale resolve(SettingsLayer volcano);   // from pins; UnresolvedSettingException
    public double metresPerBlock();                     // surface length: horizontal, and vertical at and above the datum
    public double cubicMetresPerBlock();                // metresPerBlock³ × volumeScale
    public double columnAreaM2();                       // erupted m³ per metre of lava in a column
    public double elevationM(double y);                 // (y − datum)·surface above, ·underground below
    public double yAtElevation(double metres);
    public double depthM(int surfaceY, int y);          // real depth of y under a surface at surfaceY
    public double metresToBlocks(double m); public double blocksToMetres(double b);
    public double cubicMetresToBlocks(double m3); public double blocksToCubicMetres(double b);
}
```

Time is not part of `GeoScale`: it is `LIVE`. `core.settings.Clock.seconds(SettingsLayer, long ticks)`
= `ticks × get(SCALE_TIME)`; engines take elapsed seconds. `Clock.seconds(layer, ticks, speed)`
multiplies a `speed.*` setting on top. `columnAreaM2` is `metresPerBlock² × volumeScale`, so that
one block of lava height in a column is one block of volume.

Decision — where each length applies. Surface engines (lava now; ash, flows, bombs later) use the
horizontal length in every direction, also on the sea floor, so a flow sees the slopes the blocks
show. The underground length is used only by subsurface engines (next stage) for depth below the
datum: chamber depth, the heat field's vertical spacing, the aquifer. This stage only resolves,
pins, persists and reports it.

Decision — the underground default is derived, not constant:
`undergroundMetresPerBlock = scale.meltSourceDepth / (datumY − lavaLevelY)`. Vanilla overworld:
5000 m / (63 − (−54)) ≈ 42.7 m/block, so the lava aquifer is about 5 km down and the world is not
volcanic everywhere. At the surface 10 m/block it would be 1.2 km down.

Observing the lava level (`core.world.LavaLevelObserver`): in loaded sections around a position,
for up to 4096 columns scan `[minY, seaLevel − 8)` for the highest `LAVA` block with a block that is
not lava above it; the level is the mode of those Ys if at least 8 columns, and a third of those
that found lava, agree. The result is
stored in the world file and reused. (Step B: columns are sampled every 4 blocks, so 4096 columns
cover 256×256 blocks; lava whose top is hidden in an unloaded section is not counted; a world
without a bottom is searched 4096 blocks below sea level, in loaded sections only.) The work is
bounded (review round): one look reads at most 2¹⁹ blocks whatever the world's depth, the columns
are visited in an order that covers the whole area from the first hundred on, and it ends as soon
as one level has 64 votes and two thirds of all. Lava within 8 blocks of sea level is not the
bottom lava and is not looked at (the Nether's ocean lies one block under its sea level), and
scattered springs do not make a level. A place where loaded chunks showed no level is remembered by
the runtime until the world is opened again, so a world without bottom lava costs one look per
place and not one per volcano. It is observed when the world store is opened (around spawn,
if loaded) and again when a volcano is created (around the vent) until one succeeds. Fallbacks, in
order: the stored observation; `minY` (reported as "lava level not observed, using the world
bottom"). The derivation has bounds: fewer than 8 blocks (`Settings.MIN_UNDERGROUND_BLOCKS`)
between the datum and the lava level or bottom derive nothing (superflat, the End), and neither does
a result outside the setting's own range; the exception's message says which. So the Nether gets
5000 / 32 ≈ 156 m/block for every volcano (its ocean is never "observed"), and the End and a
superflat world need an explicit `scale.underground`. `pinAll` range-checks every value it pins and
pins nothing otherwise, and a pin may be −1 (a datum at Y −1): what is pinned can always be read back.
A world that is not vertically bounded and has no observation cannot derive the value:
`get` and `pinAll` throw `UnresolvedSettingException("scale.underground needs an explicit value in
world \"<name>\"")` and no volcano is created until an admin sets it. (An observation alone is
enough: an unbounded world with an observed lava level and a sea level derives the value.) The same holds for `scale.datumY` where
the host reports no sea level.

### 2.4 Defaults (published in `.github/docs/settings.md`; `SettingsDocTest` keeps that table and the registry in step)

| Key | Default | Unit | Applies | Scope | Why |
|---|---|---|---|---|---|
| `scale.horizontal` | 10 | m/block | pinned | volcano | A 150-block cone is a 1.5 km stratovolcano; flows of a few km fit in loaded chunks. Not tied to build height any more |
| `scale.datumY` | auto: the world's sea level | Y | pinned | volcano | Where the vertical scale changes. Explicit value needed where the host reports no sea level |
| `scale.meltSourceDepth` | 5000 | m | pinned (through `scale.underground`) | world | Real depth from the datum to the observed lava level. Shallow crustal reservoirs lie at 2 to 10 km; 5 km matches `MagmaSystemConfig.chamberDepthM` |
| `scale.underground` | auto: `meltSourceDepth / (datumY − lavaLevelY)` (vanilla ≈ 42.7) | m/block | pinned | volcano | See 2.3. Explicit value needed in worlds without a finite vertical range |
| `scale.lavaDisplayThickness` | 2.5 | m shown as one block | live | volcano | Real basalt flows are 1 to 5 m thick; at 10 m/block they would never show. See 5.3 |
| `scale.time` | 3.6 | s/tick | live | volcano | One Minecraft day is one real day (72× real time); 0.05 is real time. Unchanged from today |
| `scale.volume` | 1 | × (real m³ per block-space m³) | pinned | volcano | Physical. Above 1 makes the same eruption a smaller edifice |
| `speed.heatConduction` | 1 | × | live | volcano | Physical. Consumed by the heat field (next stage) |
| `speed.hydrothermal` | 1 | × | live | volcano | Physical. Next stage |
| `speed.gasDiffusion` | 1 | × | live | volcano | Physical. Next stage |
| `speed.succession` | 10 | × | live | world | Forest on new lava takes 100 to 300 years; with the 72× clock that is 1.5 to 4 years of uptime. ×10 brings it to a few months (D38). World scope since P25: the plants belong to the world's deposit ledger, not to a volcano. Not observable as wrong, so not kept physical |
| `speed.weathering` | 1000 | × | live | volcano | Soil on basalt takes 10³ to 10⁴ years; ×1000 gives days to weeks of uptime |
| `world.biomeChanges` | 0 (off) | toggle | live | world | Biome edits are not undone by anything; opt in per world |

The speed multipliers multiply on top of `scale.time`. This stage registers and exposes the five
above. Succession (P25) reads `speed.succession` on both hosts; the legacy Paper engine is gone.

---

## 3. Platform API (`core.platform`, `core.world`)

### 3.1 Coordinate keys (`core.platform.Keys`)

No 64-bit layout holds two 26-bit horizontals (the world border) and a generous Y, so there is no
single-long block key. Addressing is two-level:

| Key | Layout | Range |
|---|---|---|
| `Keys.column(x, z)` | x:32, z:32 | every `int` |
| `Keys.section(sx, sy, sz)` (16³ blocks) | sx:22, sy:20, sz:22, signed | ±33.5 M blocks horizontally, ±8.3 M blocks of Y |
| `Keys.region(rx, ry, rz)` (256³ blocks, 16 sections a side) | same layout on `section >> 4` | — |
| local index in a section | `(y&15)<<8 \| (z&15)<<4 \| (x&15)` | 12 bits |

`Keys` has the pack/unpack statics and `sectionOf(x, y, z)`, `regionOf(...)`, `regionOfSection(key)`
and `sectionInRegion(key)` (0..4095, for per-region section bit sets). `BlockPos` stays a
record for API edges; it is never a map key. Maps are `Long2ObjectOpenHashMap` and relatives.

fastutil and Gson in core: `compileOnly` (plus `testImplementation`) of `it.unimi.dsi:fastutil:8.5.18`
and `com.google.code.gson:gson:2.14.0`. Both servers ship both unrelocated (Paper exposes them
through paper-api, Minecraft bundles them), so neither the shaded plugin jar nor the Fabric
jar-in-jar carries a copy. Confirmed in Step B: paper-api 26.3 and Minecraft 26.3 both resolve exactly
fastutil 8.5.18 and Gson 2.14.0.

### 3.2 `HostWorld`

```java
public interface HostWorld {
    int UNKNOWN = Integer.MIN_VALUE;

    /** Vertical range [minY, maxY), or UNKNOWN for a side that has no limit. */
    int minY(); int maxY();
    /** Sea level, or UNKNOWN. */
    int seaLevel();
    /** Folder beside this dimension's chunk storage; the store lives in its "typhon" child. */
    Path saveDirectory();

    BlockKind kind(int x, int y, int z);                 // only in loaded sections
    /** Whether the 16³ section is loaded and this thread may touch it. Loads nothing. */
    boolean loaded(int sectionX, int sectionY, int sectionZ);
    /** loaded, and no protection forbids changing this block. */
    boolean open(int x, int y, int z);

    /**
     * Bulk surface probe. For column i, search for the floor (highest block lava cannot push aside)
     * at or below hintY[i] + reach, down to hintY[i] − reach. hintY UNKNOWN = from the top the host knows.
     * state[i]: OPEN (floorY, water valid, nothing solid between the floor and what the host knows above),
     * CLOSED (not loaded or protected), UNKNOWN (loaded part searched, no floor found, or the sections
     * above are not loaded so what is over the floor cannot be told).
     */
    void probe(int n, int[] xs, int[] zs, int[] hintY, int reach, int[] floorY, int[] water, byte[] state);

    /** Places n blocks. mode PLACE sets the block; CONVERT turns natural ground into the kind, where the host allows it. */
    void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes);
}
```

- Removed: `surfaceY(x,z)`, `open(x,z)`, `columns(...)`, `waterDepth(BlockPos)`, single-block `place`.
- `CONVERT` exists because deposit by real volume turns the surface block into lava rock (5.3):
  the host refuses block entities, unbreakable blocks and anything protected, silently.
- "Unknown" is a first-class answer: an engine treats `UNKNOWN` and `CLOSED` as a wall and asks
  again later. Nothing may conclude "sky" from an unloaded section.
- Today's hosts answer `probe` from the heightmap of a loaded chunk; the hint and reach make the
  same call usable for cubic hosts and, later, for lava in caves.
- `Host` loses `dataDirectory()` and gains `Path globalSettingsFile()`.

Notes from Step B (implemented):
- The answers are `byte` constants on `HostWorld`: `STATE_OPEN`, `STATE_CLOSED`, `STATE_UNKNOWN`,
  `MODE_PLACE`, `MODE_CONVERT`. `hintY` may be null (every hint unknown).
- Until C and D the new methods are defaults over the column API: `probe` calls `columns` (hint and
  reach ignored; a column whose floor is below `minY` is `UNKNOWN`), `loaded` checks the vertical
  range and `open(x, z)`, `place` with `CONVERT` leaves air, fluids, vegetation and `OTHER` alone,
  `seaLevel()` is `UNKNOWN` and `saveDirectory()` is null. Hosts are untouched.
- `Host.dataDirectory` / `globalSettingsFile` are left to Step D, with the hosts.

### 3.3 World-read caches (`core.world.WorldReads`)

One per world, shared by every engine. Tiles of 16×16 columns in a
`Long2ObjectOpenHashMap<Tile>` keyed by `Keys.column(cx, cz)`; a tile holds primitive arrays of 256:
`floorY`, `water`, `state`, `surfaceKind`, and `valid` bits. Named extra channels (`float[256]`)
are registered by later engines (`aquiferLevel` is the first expected one).

```java
public final class WorldReads {
    public WorldReads(HostWorld world);                 // (world, reach): how far around a hint a probe searches
    public int floorY(int x, int z, int hintY);         // HostWorld.UNKNOWN if not OPEN; a miss asks the host at once
    public int water(int x, int z);
    public byte state(int x, int z);
    public BlockKind surfaceKind(int x, int z);         // kind of the floor block, null if not OPEN
    public boolean cached(int x, int z);
    public void request(int x, int z, int hintY);       // batched: resolved by flush()
    public void flush();                                // one HostWorld.probe for everything requested
    public void update(int x, int z, int floorY, int water, BlockKind surfaceKind);  // what the core wrote itself
    // invalidation, called by the host
    public void blockChanged(int x, int y, int z);      // clears the column if y >= floorY − 1, or if it has no known floor
    public void invalidate(int x, int z);
    public void chunkLoaded(int cx, int cz); public void chunkUnloaded(int cx, int cz);
    public void sectionLoaded(int sx, int sy, int sz); public void sectionUnloaded(int sx, int sy, int sz);  // cubic hosts
    public void step(long step);                        // the stamp tiles get from now on (host ticks)
    public int refresh(long olderThanStep, int maxTiles);  // safety net, see below
    public void listen(Listener l);                     // columnInvalidated(x, z), tileInvalidated(cx, cz)
    public Channel channel(String name);                // extension point: float per column, NaN = not set
    public long hits, misses, probes, tilesRefreshed, columnsChanged;  // counters for tests and benchmarks
}
```

Notes from Step B (implemented):
- A column caches one surface, the one the last probe found. An engine that wants another level
  (a cave under the cached floor) calls `invalidate` and asks again with its hint.
- Closed and unknown answers are cached like open ones; `chunkLoaded` drops the tile so they are
  asked again.
- `Listener` is how the lava field of Step C wakes cells (5.4): it is told about every dropped
  column or tile, and about every column a `refresh` found changed. `update` tells nobody.
- `refresh` (review round, replaces `expire`): tiles are kept in the order of their last refresh; a
  call re-probes at most `maxTiles` of those older than the given step, each with one bulk probe
  asked with the hints its columns were first asked with, and compares. A column that reads the same
  costs nothing more; a changed one is stored and reported, so only lava beside a real change wakes.
  A tile whose chunk the calling thread may not touch (Folia) keeps its turn. `LavaWorld` drives it
  from the field steps, by host ticks: `terrainRefreshTicks` (200; 0 on Fabric), at most
  `max(2, tiles / period + 1)` tiles per tick, so the work is spread over the period and does not
  grow with the number of fields.
- A cubic host reports sections: `sectionLoaded` drops only the columns cached as closed or unknown
  and those whose floor is in the section or just under it; `sectionUnloaded` those whose floor or
  the block on it was in it.
- A channel value is dropped with its column. A later engine whose value depends on blocks far
  below the floor (the aquifer) must invalidate on its own terms as well.
- Measured (`WorldReadsBenchmark`, test world): a hit costs about 5 ns, against 1.5 to 3 µs for a
  column read from the host.

Host contract for invalidation: Fabric hooks `LevelChunk.setBlockState` (exact). Paper has no single
block-change event: it listens to the block events listed in 7.1, reports every block the plugin's
own engines set (`TyphonBlocks.setBlockType`, the block queue and the few direct writes call
`TyphonWorlds.changed`; the API fires no event for them), and leaves what neither sees (`/fill`,
`/setblock`, other plugins) to the staggered `refresh` above. Writes made through
`HostWorld.place` by the core update the cache directly.

### 3.4 Persistence (`core.store`)

Layout, identical on both hosts, beside the dimension's `region` folder:

```
<dimension folder>/typhon/
  world.json                                  format, region shift, world setting overrides, observed lava level, clock
  volcanoes/<name>/volcano.json               one volcano (below)
  volcanoes/<name>/paper/…                    plugin-only state of engines not in core yet; Fabric never touches it
  regions/<layer>/r.<rx>.<ry>.<rz>.bin        one file per layer and 256³ region
```

`volcano.json` (Gson, strict: unknown or missing keys fail the load of that volcano):
`format`, `uid` (random 64-bit, what region data refers to, so a rename touches no region),
`name`, `vent {x,y,z}`, `enabled`, `settings` (overrides), `pins`, `magma {config, supply, state}`,
`lava[] {field id, origin, clock, totals, sources}`, `engines {}` (extension point: one object per
future engine, keyed by its id).

Region file: `"TYRG"`, `u16 container version (1)`, `utf layer id`, `u16 layer version`,
`i32 rx, ry, rz`, `u8 region shift`, `i64 save sequence`, `i32 raw length`, `i32 CRC32`, then the
deflated payload. The payload is the layer's business.

```java
public interface RegionLayer<R> {                       // implemented by engines; heat and chamber reuse it
    String id(); int version();
    R empty(long regionKey);
    void write(R region, DataOutput out) throws IOException;
    R read(long regionKey, DataInput in) throws IOException;
    boolean isEmpty(R region);                          // an empty region's file is deleted
    default void beforeSave(R region) {}                // prune before isEmpty and write (cold ground, 5.3)
    /** Called once per section of a region read from disk, while that section is loaded. True if it dropped anything. */
    boolean reconcile(R region, long sectionKey, HostWorld world);
}

public final class WorldStore implements AutoCloseable {
    public static WorldStore open(Path typhonDirectory, StoreIo io) throws IOException;
    public <R> LayerStore<R> layer(RegionLayer<R> layer);
    public WorldFile world();                           // world.json, with its own dirty flag
    public VolcanoFiles volcanoes();                    // names, read, write, delete, rename, hostDirectory
    public SaveReport save();                           // the save hook: writes every dirty file
    public void sectionLoaded(long sectionKey, HostWorld world);  // reconciles regions that are in memory
    public void unloadIdle(long idleNanos);
    public void close();                                // save; does not wait for the writer (StoreIo.close at server stop does)
}

public final class LayerStore<R> {
    public R region(long regionKey);                    // loads from disk on first use; never null
    public R ifLoaded(long regionKey);
    public void markDirty(long regionKey);
    public boolean verified(long sectionKey);           // false until reconcile ran for it
    public boolean verify(long sectionKey, HostWorld world);  // reconciles now if the section is loaded
    public void unloadIdle(long idleNanos);             // clean regions nobody touched
}
```

Notes from Step B (implemented):
- Reconcile has two triggers, because a region is read lazily, usually long after the host loaded
  the chunks around it. `WorldStore.sectionLoaded` reconciles regions that are in memory when the
  host loads a section; `LayerStore.verify` is what an engine calls when it meets an unverified
  section: it reconciles on the spot if `HostWorld.loaded` says the section is there. Both take the
  `HostWorld`, which `open` does not have. A section is reconciled once per time its region is read.
- `reconcile` returns whether it dropped anything, so a region that matched the world is not
  rewritten by the next save.
- `beforeSave` was added so that a layer can prune before the store asks `isEmpty`.
- `StoreIo.write` takes a `Content` that is evaluated on the writer thread: the world thread only
  serialises the payload; deflate, CRC and the file are the writer's. A read waits for queued
  writes first, so a region dropped from memory right after a save is read back complete.
- Prefetch (2026-12-12): `LayerStore.request` reads and inflates a region file on the writer,
  after what is queued for it, and `takeRead` hands the read ones of an engine's load queue to the
  engine within the budget. The parse into the layer's objects stays on the world thread. A region
  asked for while its read is under way waits for that read only.
- Since 2026-12-13 a layer lists its folder once (on the writer, after what is queued), and a region
  without a file is made empty without asking the disk. A layer may parse a region in pieces
  (`RegionLayer.readInPieces`, the heat layer does), which `takeRead` drives within the budget.
- A failed write is logged and counted in the next `SaveReport.failures`, and it is retried: the
  writer tells the layer (a callback per write), the region is dirty again at the next save, and a
  region whose file is still queued is not dropped from memory by `unloadIdle`. A region that could
  not be serialised stays dirty. The same holds for `volcano.json` (`VolcanoFiles.takeFailed`) and
  `world.json`. The old file stays meanwhile, which is what the atomic rename is for.
- Reads do not wait for the writer (review round): `StoreIo` keeps the paths with an operation
  queued, and `read`/`list`/`exists`/`setAside` wait only when their own path, a folder above it or
  something inside it is among them, and then only for the operations queued on those paths (the
  last one each, as the writer keeps order), not for the whole queue. A region load in the tick
  path during a save costs no drain.
- Since 2026-12-13 a read of a file whose write or deletion is still queued does not wait at all.
  It is answered from the queue (`StoreIo.ahead`), so a `Content` may be built twice and must give
  the same bytes each time. Only a folder's move or deletion that bears on the path is waited for.
  `LayerStore` keeps the regions it queued (`inFlight`) and reads those back without the disk.
- `world.json`: `format`, `regionShift`, `saveSequence`, `settings`, `lavaLevelY` (null until
  observed), `clockS`. It is written only when something else was, or when one of its values
  changed: a world Typhon does nothing in gets no folder. The lava clock runs only from the world's
  first lava field on (or where lava data is on disk), so ticking a dimension without volcanoes
  changes nothing and writes nothing.
- `VolcanoRecord` (`core.store`) is the strict envelope of `volcano.json`; `uid` is written as 16
  hex digits. `magma`, `lava` and `engines` are kept as JSON trees: their codecs belong to the
  classes they serialise (`EruptionDriver` has private state, the lava field is rewritten in C) and
  are written with the same strict helpers (`core.store.Json`) in Steps C and D. The runtime object
  of section 4 wraps this record.
- `VolcanoFiles.write` queues the record; the file is written by the next `save()` from the record
  as it is then. `checkName` refuses names that are not folder names on every operating system.
  Names differing only in case collide on Windows and macOS; the per-server uniqueness check of
  Step D must compare case-insensitively.
- A file that cannot be read is moved to `<name>.unreadable` (replacing an older one) and the
  region, volcano or world file starts empty.
- Measured (`RegionStoreBenchmark`, 100k cells in 12 regions, 1.2 MB raw): the world thread pays
  about 6 ms to serialise everything, 1 ms when one cell changed, 1 µs when nothing did.

- Dirty tracking: a `LongOpenHashSet` of region keys per layer; `save()` writes only those, then
  `world.json` (carrying the save sequence) last. Unchanged regions are never rewritten.
- Atomic writes (`StoreIo`): serialise on the world thread into a byte array; deflate, write
  `<file>.tmp`, `force`, then `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)` on one writer thread, in
  order. Where the file system refuses an atomic move, fall back to a plain replace and log once.
  `StoreIo.inline()` does all of it on the caller, for tests.
- Vertically sparse: a region object exists only where a layer has data; a layer may be sparser
  inside (the heat field will keep a 16³ array per touched section).
- Save hook contract for hosts: call `WorldRuntime.saveInPieces()` on the world's thread whenever
  the host saves that world, and `close()` when the world unloads or the server stops. Fabric uses
  `save()` (all at once) for a save that flushes. `close()` only
  queues the last writes; the server's stop closes the shared `StoreIo`, which waits for them. No
  timer. Paper:
  `WorldSaveEvent`, `WorldUnloadEvent`, `onDisable`. Fabric: `ServerLifecycleEvents.BEFORE_SAVE`,
  `ServerLevelEvents.UNLOAD`, `SERVER_STOPPING`.
- Reconciliation: data read from disk is unverified. An engine must treat an unverified section as
  closed. When the host reports a section loaded, the store calls `reconcile` for each layer with
  data there; the layer compares with the blocks and drops what does not match. The block world
  always wins; nothing is written to "repair" the world. Dropped volume is reported in stats.
  This also covers Paper's incremental chunk saving and a crash between two saves.

---

## 4. Shared runtime (`core.world.WorldRuntime`)

So that the two hosts do not each wire the same objects:

```java
public final class WorldRuntime implements AutoCloseable {
    public static WorldRuntime open(HostWorld world, String name, SettingsLayer global, StoreIo io) throws IOException;
    public final SettingsLayer settings;                // the world layer
    public final WorldReads reads; public final WorldStore store; public final LavaWorld lava;
    public WorldProfile profile();
    public WorldVolcano create(String name, int x, int y, int z);   // pins the geometry; may throw Unresolved
    public Collection<WorldVolcano> volcanoes(); public WorldVolcano volcano(String name);
    public void delete(WorldVolcano volcano); public void rename(WorldVolcano volcano, String name);
    public void tick(long ticks);                                   // world clock, lava level observer, reads flush
    public void blockChanged(int x, int y, int z); public void chunkLoaded(int cx, int cz); public void chunkUnloaded(int cx, int cz);
    public SaveReport save();
}
```

`VolcanoRecord` (Step B) is `volcano.json` as data. `WorldVolcano` is that record at work in a
runtime: its `SettingsLayer` under the world's, its `GeoScale`, its `EruptionDriver`, its
`LavaField`s by id (`lava(id)`, `lava(id, config, x, z)`, `dropLava`, `removeLava`), `set(setting,
value)` (which applies the re-scale rule of 2.2: fields are frozen first) and the hosts' own JSON
sections (`engine(id)`). Threading: a `WorldRuntime` is used from one thread at
a time. Folia hosts guard each runtime with one lock (7.1).

### 4.1 Jobs (`core.job`)

Added 2026-12-12. Work too large for one tick is a job. The package depends on nothing else of
Typhon, so it could be lifted into another project as it is.

- `ResumableJob<T>`: `step(StepBudget)` goes on from its own cursor and says whether it is done;
  `result()` gives the `T`. It also has a priority, a `Place` (a world's chunk column, or global),
  `ready()` (false while it waits for another thread) and `cancel()`.
- Composition: `map` and `then` chain jobs into one. `Jobs.offThread` runs a pure computation on
  an executor. `SnapshotJob.of` is snapshot (owning thread) -> compute (worker) -> apply (owning
  thread). `IoJob.of` runs file work on the `StoreIo` writer (`StoreIo.executor()`).
- `JobScheduler`: priorities first, then places and jobs take turns. Each job is stepped at most
  once per run, with what is left of the budget. `run(budget)` is for a host with one thread;
  `dispatch(Dispatcher, nanosPerTick)` sends each place to its owner (Folia regions). It keeps the
  cost of each kind of job; `/typhon debug engines` shows them.
- `JobHandle<T>`: poll, cancel, and continuations, which run on the thread that owns the place.
- `StepBudget` lives here. `StepBudget.ofUnits(n)` is a budget of work units with no clock, for
  tests that must run the same everywhere.
- A timed `StepBudget` looks at the clock after the first unit of work, then less often while the
  units are cheap (up to every 64 units) and more often while they are dear. A step that does a few
  large units still stops in time.

Who runs which scheduler:

- Each `WorldRuntime` has `jobs`, run at the end of its tick with what the engines and inspect
  left of its slice. Its jobs touch only the runtime (for example `debug section` and `debug dump`).
  The guided start of a command is one too: it is planned under the runtime's lock, solved on
  `WorkerPool.shared()`, and applied on the owning thread. If the reservoir changed meanwhile it
  is planned again (at most three times). The sender is told when it starts.
- Paper has `TyphonWork.QUEUE`, and Fabric has `FabricWork.QUEUE`. They run after the worlds'
  tick with what is left of `budget.tickMillis`. Their jobs write host blocks (v0 block queue,
  caldera rings, palette conversion) or search (Gaia sites).
- Remote calls queue on their own scheduler, pumped on the simulation thread within 2 ms a tick.

A save of a running world is a job too (`WorldRuntime.saveInPieces`, priority HIGH):

- The engines and the lava mark what they save (`Engine.beforeSave(StepBudget)`), then each
  volcano's file is queued, then the store snapshots its dirty regions a few at a time.
- The engines do not step while it runs, so the snapshot is of one moment. The clock goes on, and
  the engines catch up afterwards.
- Encoding (region payloads, `volcano.json`) happens on the `StoreIo` writer.
- `save()` and `close()` take the same job all at once.

The engines' own resumable passes are not jobs yet. They keep their cursors inside the engines.
A few of them implement `ResumableJob` already and are stepped by their engine: a sheet's heat
delivery (`CoolPass`), its hand-over (`HandOver`) and a freeze's cooling of the cells
(`PlumbingWorld.FreezeSweep`).
The look for the lava level (`LavaLevelObserver.Scan`) is a `ResumableJob`, but the runtime
steps it itself: in `serveAll` with what the serve left, or on Folia in the serve of the region
that owns the place (`WorldRuntime.stepLavaLevel`).

---

## 5. Lava (`core.lava`)

### 5.1 Structure

- `LavaWorld` (one per world, owned by `WorldRuntime`): the column table
  `Long2ObjectOpenHashMap<Cell>` (the live cell of a column, or the newest frozen cell still to be
  written), the ground table, the world's physical clock, and the fields. It answers
  `holds(x, y, z)` with one lookup for every field of the world (today each vent is asked), and
  "is this column taken" without iterating fields.
- `LavaField` (one per vent): sources, totals, stats, and its cells. Constructed by
  `LavaWorld.field(volcanoUid, id, config, geoScale, volcanoSettings, originX, originZ)` (the runtime
  volcano object is Step D's; until then the caller passes what it would hold). Keeps `source`, `add`,
  `endSupply`, `freezeAll`, `stats`, `visual`, `steam`, `thicknessM`, `crustM`.
  `step(HostWorld, double seconds)` replaces `step(world, ticks, others)`. `save`/`load` streams and
  `carriedM` are gone; `save()`/`restore(JsonObject)` carry the field scalars for `volcano.json`.
- The world's clock is advanced by the host: `LavaWorld.advance(world, seconds)` once per tick with the
  world layer's `scale.time`; it also adopts stored cells whose sections have loaded. Fields must be
  registered before the first `advance`/`step`: a stored cell without a field is dropped as an orphan,
  at the first look, loaded or not. Adoption is driven by the host (`WorldRuntime.chunkLoaded` /
  `sectionLoaded` → `LavaWorld.columnLoaded`); in between a call costs nothing, with a full look
  once in 200 calls in case a load was missed. A restored field's sources are ended by the core
  (`WorldVolcano`): no host knows them, the host sets what erupts now.
  A host calls `LavaWorld.beforeSave()` before `WorldStore.save()`.
- A column still holds the lava of one field at a time.

### 5.2 Eight directions

Neighbours are stored in opposite pairs (E,W, S,N, SE,NW, SW,NE), so the opposite of `k` is `k ^ 1`.
For neighbour `k` with centre distance `L_k` (Δx, or √2·Δx on a diagonal):

- driving stress `ρ g h Δz / L_k`, compared with the yield strength as today, so the stop
  condition uses the real slope in every direction;
- flux per unit width `q_k` as today with `L_k`; thickness moved in an internal step
  `q_k · w_k · dt / Δx²` with effective widths **`w = 2/3·Δx` (cardinal) and `w = √2/6·Δx`
  (diagonal)**. These are the weights of the isotropic nine-point Laplacian (conductance 4 : 1,
  `w_c + √2·w_d = Δx`, so the continuum limit is unchanged and the leading error has no preferred
  direction). An unweighted eight-neighbour rule would spread about 1.7 times too fast and square;
- cap per neighbour `relaxation · Δz · c_k`, `c = 2/3` and `1/6`;
- no corner cutting: a diagonal move is refused when both columns it would pass between are walls
  for the source (closed, unknown, or their ground at or above the source's surface).

Test: on a plane a single source makes a field whose extent along the axes and along the diagonals
agree within 10 % (today the ratio is about 0.7).

### 5.3 Display thickness and deposit by real volume

Display (molten). With `D = scale.lavaDisplayThickness` (read live) and `B = metresPerBlock`:
shown thickness `d(h) = max(h, min(h·B/D, B))`, in metres of block space: thin lava is exaggerated
by `B/D` until it shows as one full block (at `h = D`), stays one block until the real thickness
passes a block, then is true to scale. (Corrected in Step C: the first draft's
`min(h·B/D, max(h, B))` shows lava thinner than it is when blocks are smaller than `D`.) Blocks shown: 0 below `displayThresholdBlocks` of a block,
else `max(1, round(d / B))`. Decision: not a plain linear ×(B/D), because a 50 m dome would stand
20 blocks tall molten and shrink to 5 on freezing. `VentVisual.LavaCell.thickness` carries `d / B`.

Deposit (frozen). Each column has a ground entry in `LavaWorld`:

```
Ground { int topY; float residualM; float frozenC; float slabM; double frozenAtS; float heatedS; float silica; }
```

When a cell with thickness `h` freezes on a floor at `topY` with residual `r`:
`total = r + h`, `n = floor(total / B)`, `r' = total − n·B`.

- `n = 0`: the displayed lava blocks are removed (air, or water under water) and the floor block
  itself is converted to the lava rock (`CONVERT`). No height is gained.
- `n ≥ 1`: blocks `topY+1 … topY+n` become rock, anything displayed above is removed, `topY += n`.
- The residual stays with the column, in metres, and the flow goes on running over the real ground
  `topY·B + residual`. Ten flows of 2 m raise a 10 m block column by exactly two blocks.
- Volume is exact: `solidified = placed blocks·B·area + Σ residual·area`. The error-diffusion carry
  is deleted; `Stats` gains `residualM3` and `droppedM3`.
- The floor is converted only once: a cell that froze on ground that already carries a residual
  does not write the floor again (front toes freeze on the same column many times).
- The entry is written when the frozen cell's blocks are written, not when it freezes: until then
  the frozen cell itself is in the column table and answers for the column.
- A ground entry whose column no longer has its floor at `topY`, or whose block there is no longer
  solid ground with nothing solid on it, is dropped (reconcile, and again when lava next reads the
  column). "Solid ground", not "a lava rock": a host may place lava rock from its own palette, which
  reads back as `ROCK`.
- Two volcanoes with different pinned lengths meeting on one column each read the residual with
  their own block size; the column stays consistent in metres.

Warm rock. `frozenC`, `slabM` and `frozenAtS` (on `LavaWorld`'s clock, advanced with the world's
`scale.time`) give the rock's temperature in closed form,
`T(t) = ambient + (frozenC − ambient)·erf(slabM / (2·√(κ·(t − frozenAtS))))`, so cooling rock costs
nothing per tick. New lava arriving on warm rock conducts into ground at `T`. The `age`/`frozenAt`
bookkeeping is kept beside it as `heatedS` (how long lava had been heating the ground when it froze;
the ground forgets it in the time it took): the half-space flux `k ΔT / √(π κ t)` is singular at
`t = 0`, and a flow front advances by thin toes that freeze and are overrun within seconds. Without
the memory every toe meets "fresh" ground, freezes at once, and the flow builds a rampart round its
vent instead of advancing (measured in Step C: 15 m instead of 190 m for 0.3 m³/s on the test slope). An entry is deleted only when it is cold (`T − ambient <
LavaConfig.coldRockK`, default 5 K) **and** `residualM == 0`; this is checked when a region is
saved. `LavaWorld.rockTemperatureC(x, z)` is the extension point for the heat field, geothermal and
succession.

### 5.4 Active cells

Today every live cell is updated in every internal step. A cell can only start moving again when it
receives lava, a neighbour's surface drops, or the terrain beside it changes. So:

- `active`: array list of cells that moved lava, were fed, or were woken, swept every internal step
  under `maxCellUpdatesPerStep` exactly as today (cursor, debt, lag).
- `sleeping`: cells that moved nothing in their last update and were not fed. They sit in a binary
  heap by the internal step their next turn is due (review round; before: 16 buckets, one per step,
  which made a still field cost N/16 updates per internal step for ever). A turn cools the cell over
  the time since its last one (sub-stepped so the crust grows by at most a tenth of itself per
  sub-step, a long sub-step with the mean of the loss at its start and end) and tests it for
  freezing; the next turn is due when its crust, its melt or its margin over the solidus would have
  changed by a tenth at the rates of that cooling, between 16 and 16384 steps on. A crust grows as
  √t, so the turns grow apart: a 100k-cell lake costs 23k updates per tick fresh, 3.7k after 100
  ticks and 1.5k after 300 (`LavaTickBenchmark`), independent of how many internal steps a tick
  holds. A sleeping cell's state is therefore up to a tenth stale: the single-cell readers
  (`thicknessM`, `crustM`, `temperatureC`) cool it to now first, and the time it has not been cooled
  over is saved with it (`lava.cells` version 2).
- Time the budget could not pay for is owed up to `LavaConfig.maxLagS` (600 s); beyond that it is
  given up (`Stats.skippedSeconds`) and the field runs in slow motion. Erupted volume is never given up.
- Wake (move to `active`): `receive`, a neighbour moving lava out or being removed,
  `WorldReads` invalidating a neighbouring column, `freezeAll`, a changed display thickness.
- Cost is proportional to the moving part of the field (front and channels), not to its area.
  `Stats` gains `activeCells` and `sleepingCells`. A test compares a field stepped this way with one
  whose cells never sleep: same footprint, volume and freeze time within tolerance.

### 5.5 Persistence layers

- `lava.cells` (volatile): per region, a table of `(volcano uid, field id)` and the cells that
  refer to it: local x, z (8 bits each), `base`, `water`, `shown`, `rock`, flags (crust shown, vent,
  stacked on an unwritten frozen cell), `veneer`, `h`, `t`, `crust`, `silica`, `age`, the ground's
  temperature and slab (doubles), the time a sleeping cell has not been cooled over, and for a
  frozen cell what it leaves as ground and its freeze
  sequence. Frozen cells waiting to be written keep their order; the world's sequence starts above
  that of every stored cell, so what freezes after a restart sorts after them. There is no "sleeping" flag: loaded
  cells start awake and go back to sleep in one update. Region = that of `(x, base, z)`. All cell
  regions are read when the world's lava opens (lava in flight is little, and has to be found without
  knowing where it is); a region with cells in memory is never unloaded (`RegionLayer.keep`).
- `lava.ground` (changes only on freezing): per region, the `Ground` entries, 42 bytes a column
  (version 2: with the block length of the field that left the residual, since the layer is shared
  by every field of the world; a field of another scale reads the residual as that share of a block.
  Version 3: with `baseY`, where the listed lava rock starts, for the column axis).
  Loaded on demand when lava comes near, unloaded when idle and clean.
  The products stage replaced it with `deposit.ground`, the one deposit ledger of every product
  (`deposit/DepositLedger`; see `docs/v1/products.md`, G4).
- Field scalars (clock, debt, totals, sources) are in `volcano.json`.
- Reconcile, per loaded section: a live or waiting cell is kept only if its floor is still the
  floor at `base` and the blocks it shows are still `LAVA` / `MOLTEN_CRUST` there; otherwise it is
  dropped and its volume counted in `droppedM3`. Cells of a volcano that no longer exists are dropped.

### 5.6 Step C as built

What differs from the text above as first written, and why (the text above is already corrected):

- Display function, `heatedS`, convert-once, ground written with the block, "solid ground" check,
  cell payload and entry size: see 5.1, 5.3 and 5.5.
- `Stats` also has `waitingCells` (frozen columns still to be written; a thin flow has no waiting
  blocks, only a floor to convert), besides `residualM3`, `droppedM3`, `activeCells`, `sleepingCells`.
- Turns of sleeping cells count against `maxCellUpdatesPerStep` like any other update.
- `LavaWorld.terrainRefreshTicks` drives `WorldReads.refresh` by host ticks (0 = never: for a host
  that reports every block change). `LavaConfig.terrainRefreshSteps` and the shared sweep counter are gone.
- Writing (`sync`): the queue is not looked at beyond the block budget, the budget is checked before
  the host is asked, and a cell whose column is closed is parked with its chunk (later cells of its
  column behind it) until `LavaWorld.columnLoaded` or, every 64 steps, a retry. Lava on the top
  block of the world asks about its floor, not the block above the world.
- The probe hint is only passed where the world has no top; with a known top the whole column is read.
- Store additions needed by the layers: `RegionLayer.keep`, `LayerStore.inMemory` (a world without a
  store, as the hosts run between C and D), `LayerStore.stored`, `StoreIo.list`.
- `EruptionDriver` has a strict JSON codec (`save`/`load`) for `volcano.json`'s magma section.
- Hosts between C and D: one in-memory `LavaWorld`, `WorldReads` and world `SettingsLayer` per world
  (`TyphonMod.Dimension`, plugin `TyphonLava`), a volcano settings layer pinned at creation, lava
  frozen on shutdown because it is not saved. The plugin's `scale:*` nodes are replaced now by one
  node per volcano-scoped setting under its registry key (they could not outlive `VolcanoScale`);
  Fabric's `/typhon timescale` sets `scale.time` on the volcano until the settings command of Step D.
  `autostart.json` and `volcanoes.json` carry `uid`, `settings` and `pins` instead of the scale.
- Measured (`LavaTickBenchmark`, one host tick of 3.6 s = 7 internal steps, budgets off): about
  0.6 to 0.9 µs per cell update; a 100 000-cell lake at rest costs 16 ms a tick against 380 ms with
  sleeping off; a 100 000-cell sheet that all moves is about 1 s a tick, which is what
  `maxCellUpdatesPerStep` is for. The per-update cost is the next thing to work on.
- In a runtime the sweep also stops where the engine's `StepBudget` ends (2026-12-12), and the
  fields share the budget from a start that turns each tick. Time not stepped is owed as above.

---

## 6. What is deleted

Core
- `VolcanoScale` (whole class, incl. `forWorld`, `DEFAULT_REAL_HEIGHT_SPAN_M`), replaced by `GeoScale` + `scale.time`.
- `LavaField.save/load`, `SAVE_VERSION` and its version-1 reader, `carryM`/`carriedM`, the `terrain`
  and `wanted` maps, `ConcurrentHashMap` use, the `others` parameter of `step`.
- `HostWorld.surfaceY`, `open(x,z)`, `columns`, `waterDepth`, single `place`; `Host.dataDirectory`.

Plugin (`server-bukkit`)
- `plugins/Typhon/Volcanoes/` as a location; `TyphonPlugin.volcanoDir` and its directory scan.
- `VolcanoLavaFlow.saveField/loadField/fieldFile`, `FIELD_SAVE_SECONDS`, the `lava/<vent>.bin` format.
- `autostart.json` (`VolcanoDataLoader.autoStartFilename` and accessors): scale, magma config and
  state move to `volcano.json`. `VolcanoAutoStart.importConfig/exportConfig`, its "old files load
  too" tolerance, and `initialize()`'s seeding "for a save file from before the magma system".
- Config nodes `scale:metresPerBlock`, `scale:secondsPerTick`, `scale:cubicMetresPerBlock`.
- `TyphonPlugin.loadConfig` writing missing `worldGuard.enable` / `coreProtect.enable` back into
  an old `config.yml` (the bundled file gets the `coreProtect` section instead).
- Volcano-level `start`/`stop` commands marked deprecated (`VolcanoCommandAction.START/STOP`,
  `Volcano.start()/stop()`), and `VolcanoComposition`'s `@Deprecated` "legacy" block.
- Missing-key tolerance for files the plugin still owns under `paper/`: the `getOrDefault` /
  `containsKey` fallbacks in `VolcanoLavaFlowSettings`, `Volcano.importConfig`,
  `VolcanoVentEjectaTimeData` ("backward-compatible" metadata) and the other importers (53 call
  sites; Step D greps and makes the keys required).
- One `BlockFromTo`/`BlockForm`/`PlayerBucketFill` listener per vent, replaced by one per server.

Fabric
- `FabricVolcano.Saved`, `SaveFile`, `save`, `load`, `encodeLava`, `decodeLava`, `setSecondsPerTick`;
  `TyphonMod.saveFile`, the `volcanoes.broken.json` path; `/typhon timescale`.

Docs: CHANGELOG lines promising that old save files load; `lava/<vent>.bin` and
`volcanoes.json` in `lava.md`; the `scale:*` rows in `config_nodes.md` and `gaia.md`.

---

## 7. Host adapters

### 7.1 Paper

- `TyphonHost.BukkitWorld` implements the new `HostWorld`: `seaLevel`, `saveDirectory` (the folder
  holding the dimension's `region` directory; open: verify the layout of Paper 26.3 for nether and
  end), `loaded` (chunk loaded, Y in range, owned by this thread on Folia), `open` (plus WorldGuard
  at that block, no longer only at the surface), `probe` from `HeightMap.OCEAN_FLOOR`, `place` with
  modes (`CONVERT` skips tile entities, bedrock-like blocks and protected blocks).
- New `TyphonWorlds`: `World` → `WorldRuntime`. Opens on enable for loaded worlds and on
  `WorldLoadEvent`; `WorldSaveEvent` → `save()`; `WorldUnloadEvent` and `onDisable` → `close()`.
  On Folia one lock per runtime around steps, saves and event queries.
- One listener feeding `WorldReads.blockChanged`: block place, break, burn, fade, form, spread,
  grow, from-to, explode (block and entity lists), piston extend/retract, entity change block,
  leaves decay, structure grow; chunk load/unload → `chunkLoaded/Unloaded` and `store.sectionLoaded`.
- Volcanoes load from each world's `typhon/volcanoes/`; `Volcano.basePath` becomes
  `…/volcanoes/<name>/paper`. Names stay unique per server: a second volcano of a name already
  loaded is not loaded and is logged; its files are left alone. Gaia creates through
  `WorldRuntime.create`.
- `VolcanoAutoStart`: scale from the volcano's `GeoScale` and live `scale.time`; magma config and
  state read from and written to the `VolcanoRecord`.
- `VolcanoLavaFlow`: field from `LavaWorld.field(…, vent name)`; no file code; a re-scale goes
  through the settings rule in 2.2; lava protection events ask `LavaWorld.holds` once.
- Settings surface (minimal): config nodes generated from the registry for the volcano layer
  (`<key>` shows value and source, accepts a number or `-1`); `/typhon settings [global|world <name>] [key] [value]`;
  global overrides persist in `config.yml` under `settings:`. Warnings from `SetResult` are shown.
  The web API serves the same nodes.

### 7.2 Fabric

- `FabricWorld` implements the new `HostWorld` (`saveDirectory` from the dimension's storage folder).
- Mixin on `LevelChunk.setBlockState` → `WorldRuntime.blockChanged`; `ServerChunkEvents` →
  `chunkLoaded/Unloaded`.
- `TyphonMod`: `ServerLevelEvents.LOAD/UNLOAD` open and close a runtime per level;
  `BEFORE_SAVE` saves them; volcanoes come from the runtimes. `holdsLava` is one
  `LavaWorld.holds` call. Global overrides in `config/typhon-server.json` (7.3).
- `FabricVolcano` becomes a thin view of `VolcanoRecord`. Commands: `/typhon settings
  (global|world|volcano <name>) [key] [value]` replaces `timescale`.

### 7.3 Step D as built

Where the hosts differ from 7.1 and 7.2, and why:

- **`WorldVolcano`, not `VolcanoRecord`, is what a runtime hands out** (section 4). The record is
  plain data read by the store; settings layer, scale, driver and fields need the runtime. `open`
  takes the world's name (it names the world layer in "inherited from ..." answers). A world whose
  host has no save folder (`saveDirectory() == null`) gets a runtime without a store: nothing is kept.
- **Unreadable files are set aside, never dropped or half read**: `world.json` with an unknown
  setting, a `volcano.json` whose inner sections do not parse (`VolcanoFiles.setAside`), the global
  settings file (`GlobalSettingsFile`, new in `core.store`, used by the Fabric host).
- **Fabric global overrides are in `config/typhon-server.json`**, not `config/typhon.json`: that name
  is the client's config file, and in single-player both live in one folder.
- **Fabric events**: `ServerLevelEvents.LOAD/UNLOAD` (the name in Fabric API for 26.3). The mixin does
  not report the core's own writes: `WorldReads` is told by the core itself when it places a block.
  Lava is not frozen when the server stops; it is saved.
- **Paper save folder**: `dimensions/<namespace>/<path>` of the world's key under `World.getWorldPath()`
  (or that path itself where it already ends so). That is where Minecraft 26.3 keeps every dimension,
  the overworld included (`DimensionType.getStorageFolder`, checked in the 26.3 jar; the Fabric mod
  calls it), and it does not depend on what is on disk: the earlier rule looked for a `region` folder
  and moved a fresh world's data after its first save. What `getWorldPath()` answers on a live Paper
  26.3 server could not be checked from the build; `TyphonHostSaveDirectoryTest` pins the rule,
  including that a fresh world and the same world after its first save get the same folder. `probe` walks down from `HeightMap.WORLD_SURFACE` with `HostWorld.ground` instead of
  using `OCEAN_FLOOR`, so that both hosts and the core agree on what a floor is (leaves, logs).
- **Plugin state**: what only the plugin knows stays in `volcanoes/<name>/paper/` in its old file
  layout, read strictly (a missing key fails the load). The plugin's autostart bookkeeping
  (`seeded`, `activeVent`, `driving`, the held-back bomb counts) is the `autoStart` object of
  `paper/core.json`; `autostart:enable` is `enabled` of `volcano.json`, which the Fabric mod reads as
  running or paused. `VolcanoAutoStart.importConfig/exportConfig` therefore still exist, for that
  object only. The `paper/` files go through the world's `StoreIo` like the core's (temporary file,
  forced, atomic rename, on the writer thread), only those that changed, and only on the world save
  (`Volcano.write` from `TyphonWorlds.saveVolcanoes`) and at `create`/explicit save; `trySave` no
  longer writes anything. Folding this state into `volcano.json`'s `engines` object is left for the
  stages that move those engines into the core.
- **Locking on Paper**: every use of a runtime is `synchronized (runtime)`; where a vent's lava
  monitor is also held, that one is taken first. On Folia stored cells are stepped by the region
  thread of their vent, as before. Block changes do not wait for that lock on Folia: they are put in
  a per-world queue that the next tick or field step applies first (`TyphonWorlds.applyChanges`), so
  a region firing block events is not held up by another region's lava step. Still one lock: the
  fields of a world do not step in parallel, and `holds` (the fluid-event guard) takes it. Sharding
  the lava per region is not done.
- **Settings surface**: `/typhon settings [global | world <world> | volcano <volcano>] [key] [value]`
  on Paper (the volcano form was added for symmetry with Fabric; the config nodes do the same).
  The web API serves the nodes with `source`, `inherited`, `pinned`, `unit` and `description`, but
  does not return the warnings of a set.
- **Cross-host limits**: the Fabric mod steps the magma system and the field `main` of a volcano. A
  volcano made on Paper keeps its sub-vent fields in the store untouched under Fabric; they are not
  stepped there.
- **Plugin test of the cross-host guarantee** (section 8): not possible as a unit test, because
  Bukkit's `Material` cannot initialise without a server's registries. The guarantee is tested in
  core (`WorldRuntimeTest`: written by one runtime, read by the next, which is all either host
  does) and in the Fabric game test (saved, closed, reopened through core).

---

## 8. Tests

Core unit tests
- Settings: live inheritance through three layers; `-1` clears; only overrides persisted; `resolve`
  reports the source; scope refusal; pin at creation, parent change does not move a pinned volcano
  and warns with the count; unknown key in a file fails; derived underground scale for vanilla
  numbers, for an unobserved lava level, and unresolved for an unbounded world.
- `GeoScale`: elevation and depth across the datum, round trips, volume scale.
- Keys: round trip at ±30 M horizontally and ±4 M of Y, negative coordinates, no collisions between neighbours.
- `WorldReads`: one bulk probe per flush; invalidation by block change at, above and far below the
  floor; chunk unload; `UNKNOWN` propagates.
- Store: write, reopen, equal; only dirty regions are rewritten (file times/sequence); an empty
  region deletes its file; a truncated or wrong-CRC file is set aside; a `.tmp` left by a crash is
  ignored; unknown version is not read; reconcile is called once per section and only when loaded.
- Lava: every existing `LavaFieldTest` case carried over to the new API, plus round spreading
  (5.2), no corner cutting, display function `d(h)`, a thin flow converts the surface block and
  gains no height, repeated thin flows gain exactly `Σh / B` blocks, volume identity with residuals,
  warm rock slows the next flow's basal cooling and is pruned only when cold with no residual,
  sleeping against never-sleeping reference, a saved field resumes through the store, reconcile drops
  cells whose blocks were removed and keeps the rest, two fields in one `LavaWorld` never share a column.

How the core tests run (2026-12-17):

- `:core:test` runs the ordinary tests in parallel forks, half the cores (Gradle spreads them by
  class). A slow class is split into several classes that share a rig or helper, so that no one
  class holds up the run.
- `:core:longTest` runs the tests tagged `long`, in parallel forks, after `:core:test`. A test
  that takes a minute or more gets `@Tag("long")` (on the method; on the class where every case shares
  one long run), so `:core:test` stays short. On 16 cores, 2026-12-17: `:core:test` 8.5 min
  (40.5 min before), `:core:longTest` 32 min.
- `:core:timing` runs the tests tagged `benchmark` or `timing`, one fork, after the other two.
  These measure wall-clock time, so they must not share the machine with the parallel forks.
  A test that asserts a wall-clock limit gets `@Tag("timing")`; a benchmark gets `@Tag("benchmark")`.
- `check` and `build` run all three.
- A test JVM's heap scales with the machine's memory: half of it shared by the forks, 512 MB
  to 4 GB each (`testHeap` in the root `build.gradle.kts`). Where half the memory cannot give
  every fork 512 MB, fewer forks run.

Benchmarks (`@Tag("benchmark")`, run with `:core:timing`, a few seconds each (`LavaTickBenchmark`: about half a minute), print a table and write
`core/build/reports/benchmarks/<name>.txt`; they assert only sanity, never timings):
`LavaTickBenchmark` (sheet on a plane, channel on a slope, ponded lake; 1k/10k/100k cells: ms per
host tick, cell updates per tick, active against total), `MagmaSystemBenchmark` (driver step),
`WorldReadsBenchmark` (hit and miss cost), `RegionStoreBenchmark` (serialise, write, read 100k cells).

Tick guard (`TickGuardTest`, `@Tag("timing")`, 2026-12-13): realistic scenarios with the real 2 ms budget. They are
the default site, an eruption with lava, an exact sprint, a coarse sprint, a forecast, a pre-aged
Gaia volcano, and a save during a sprint followed by a reload. Every engine step, serve, tick, save
and command is timed.

- A call may run over its ceiling by 2 ms, the size of the largest piece of work between two looks
  at the budget. Steps during a garbage collection are not judged.
- Once in 1000 calls of a kind may run further, up to 6 ms over: the OS preempts the thread now and
  then. A watcher thread records the stack of every overrun.
- Known stalls are held to their own ceiling so that they do not grow: opening a world (lava
  and settings read on the calling thread, about 85 ms), the first ticks after an open (regions
  read and parsed on the world's thread), and closing a world (the rest of its save at once).
- The worst calls per scenario go to `core/build/reports/benchmarks/TickGuard.txt`.

Hosts: Fabric game tests — create, erupt, save, close and reopen the store through core, find the
volcano and its lava; break a held lava block, reload, the cell is gone; settings command shows
source. Plugin: existing unit tests adapted; a store round trip written by the plugin's code path
and read by core alone (the cross-host guarantee).

---

## 9. Work split

Every step ends with the full build green and its own commits.

**STEP A — settings and scales (core only, additive).**
`core.settings`: `Setting`, `Settings` (registry and built-ins), `SettingsLayer`, `Resolved`,
`SetResult`, `UnresolvedSettingException`, `WorldProfile`, `GeoScale`, `Clock`. Tests of section 8.
Publishes the defaults table as `.github/docs/settings.md`, linked from `DOCS.md`.
`VolcanoScale` and the hosts are not touched yet.

**STEP B — platform API and persistence (core, hosts compile unchanged).**
`core.platform.Keys`; new `HostWorld` methods added as defaults over the old ones (old ones stay
until C/D); `core.world.WorldReads`, `LavaLevelObserver`; `core.store` (`WorldStore`, `LayerStore`,
`RegionLayer`, `StoreIo`, `WorldFile`, `VolcanoFiles`, `VolcanoRecord` JSON); fastutil and Gson as
`compileOnly` in core. Tests and the two store/read benchmarks.

**STEP C — lava (core; mechanical host edits only).**
`LavaWorld`, rewritten `LavaField` (8 directions, display function, deposit by real volume, ground
and warm rock, active/sleeping cells, primitive maps), the two lava region layers and reconcile,
`EruptionDriver` on `GeoScale` and seconds, `VolcanoScale` and the old lava stream format deleted,
`HostWorld.columns` removed. Hosts are edited only as far as needed to compile and run on an
in-memory `LavaWorld`; their old lava files are deleted with the format. Between C and D the hosts
do not persist lava (not a release state; the game test's saved-lava assertion returns in D).
Lava and magma benchmarks.

**STEP D — hosts.**
`WorldRuntime`; Paper and Fabric as in section 7; world-save sync; settings surface; everything in
section 6 that is still there; remaining old `HostWorld` methods removed; game tests; docs
(`lava.md`, `config_nodes.md`, `gaia.md`, `installation.md` for the new save location, `settings.md`)
and `CHANGELOG.md`.

Extension points left for the next stage: `Settings.register`, `RegionLayer` (heat, chamber,
groundwater), `WorldReads.channel`, `GeoScale.depthM` / `undergroundMetresPerBlock`,
`LavaWorld.rockTemperatureC`, `volcano.json` `engines {}`, `BlockKind`.
