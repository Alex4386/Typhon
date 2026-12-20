package me.alex4386.typhon.core.stress;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.ToDoubleFunction;

/**
 * Where the rock around one volcano breaks, and the quakes that is (design, "Fracture comes from
 * stress"). The stress is {@link StressField}'s sum of the volcano's bodies, plus what earlier
 * failures left in {@link StressCells}. Each cell of the heat grid that is looked at keeps its margin
 * to failure; nothing is looked at every step.
 *
 * <h2>When a cell is tested</h2>
 *
 * <ul>
 *   <li>A body appears, goes, or its geometry changes by a cell (a dike tip moved a cell): the cells
 *   around the change are walked. A cell not looked at before is tested; one that was has its
 *   margin lowered by a bound of the change there and is tested again only where that crosses it.</li>
 *   <li>A body's pressure or opening changes in place: the change is linear, so a cell can only be
 *   crossed once the summed change since it was tested exceeds its margin over its bound's shape. The
 *   cells wait in a heap by that level; only those it reaches are tested again.</li>
 *   <li>The pore pressure of a column changes (its water patch stepped), or the load on the ground
 *   (the surface moved): the cells of that column, or around that load, are charged.</li>
 * </ul>
 *
 * <p>Bounds: a tensor change whose largest eigenvalue is b changes each principal stress by at most b
 * (Weyl), so a Mohr–Coulomb margin by at most b (μ + √(1 + μ²)). The eigenvalue bound of each term
 * falls with distance: (a/r)³ ΔP for a reservoir, μ w min(1/d, A/d³) for a sheet, F/d² for a load,
 * each times a constant the tests check over the half-space ({@link #K_SPHERE}, {@link #K_SHEET},
 * {@link #K_LOAD}). A change is followed out to where its bound falls below 0.01 MPa, the static stress
 * change below which triggering is not seen (King, Stein &amp; Lin 1994; flagged). The heat grid has
 * no coarse levels: cells are sampled at a stride that doubles with distance, at most a quarter of
 * the distance that sets the bound, so the bound changes by less than a factor of two between samples.
 *
 * <h2>A failure is the quake</h2>
 *
 * <p>A shear failure drops the shear stress on its plane to the residual, Δτ = τ − μ_r σ_n'
 * ({@code stress.residualFriction}, flagged). Over a circular patch of the cell's half-size r the slip is
 * D = 16 Δτ r / (7 π μ) and the moment M0 = (16/7) Δτ r³ (Eshelby 1957; Kanamori &amp; Anderson 1975). An
 * opening failure drops the tension across its crack to zero: mean opening 8 (1 − ν) Δσ r / (3 π μ)
 * (Sneddon 1946), scalar moment of its tensor A D (λ I + 2μ n n) by Silver &amp; Jordan (1982). The stress
 * the cell sheds goes to the unbroken cells next to the broken patch along its plane (along strike and
 * dip, both ways), as in Olami, Feder &amp; Christensen (1992), but each takes the share the slipped patch
 * puts on it at its distance, Sneddon's penny-crack stress outside the crack (3.4 % at the next cell),
 * not an equal split of all of it: an equal split runs away wherever the stress exceeds the residual
 * friction, which a shallow crust does everywhere. The rest is carried off by the elastic medium and
 * not followed (flagged: full Coulomb transfer by Okada shear dislocations is exact and too slow). A
 * cell that failed has lost cohesion and tensile strength: it slips again on its plane by friction alone.
 *
 * <p>Intact rock that fails in shear has two conjugate planes at the same margin. No rule about the
 * sources picks one: the slip on each is shed to that plane's front cells as above, and the plane
 * whose shed leaves a front cell nearest to failure (lowest margin) slips, so the rupture runs on where
 * the rock next to it breaks first ({@code slipping}). Which planes link up into a ring fault and
 * reach the surface comes out of the cascade.
 *
 * <p>The first failure of intact rock also sheds its cohesion: Δτ = c + (μ − μ_r) σ_n'. The strengths are
 * the rock mass's, not a laboratory sample's ({@code RockTable}: Hoek–Brown from the intact strength and
 * GSI, c about 1.5–4 MPa for the hard rocks), so first ruptures drop the 1–10 MPa of Kanamori &amp;
 * Anderson (1975) a few km down.
 *
 * <h2>Loose ground slips and hot rock creeps without quakes</h2>
 *
 * <p>Earthquakes are a stick–slip instability, and only ground whose friction is velocity weakening
 * can be unstable. Unconsolidated sediment and gouge are velocity strengthening: their slip is stable,
 * no quake nucleates in them, and a rupture that runs into them meets a negative stress drop and stops
 * (Scholz 1998, box 2; Marone &amp; Scholz 1988; Marone 1998). So is rock hotter than the onset of
 * crystal plasticity of its most ductile mineral, about 300 °C with quartz and 450 °C without
 * (Scholz 1998, fig. 1; {@link CrustColumn#plasticOnsetCAt}, quartz read from the rock's silica), read
 * from the heat field ({@link Heat}). A cell past failure there gives up its stress down to its sliding
 * friction μ σ_n' (not the residual a quake overshoots to), an opening cell's tension to zero. It is no
 * rupture and nobody is told of it. The stress it is to give up is kept on the cell as pending
 * ({@link StressCells.Cell#pending}) and given up by the volcano's clock, the one its bodies grow by ({@link #relax}):
 *
 * <ul>
 *   <li>Loose ground ({@link CrustColumn#velocityStrengtheningAt}) slips on a plane, and the stress it
 *   relaxes is afterslip's: it goes on, all of it, to the cells next to it along its plane (along strike
 *   and dip, both ways), a quarter each, whether they broke before or not, as stable slip carries the
 *   load over the slipping patch to its edges (Marone 1998; Scholz 1998, p. 40). Only a way that reaches
 *   the air, the bottom of the world or magma gives its quarter to {@link #notPassed}. It follows the
 *   logarithmic course of afterslip, half the first year's in the first fortnight
 *   ({@link #afterslipShare}). The cells it reached are tested once the ruptures under way have run out.</li>
 *   <li>Rock past its plastic onset creeps and does not break: no damage is marked, and the stress it
 *   gives up relaxes in place over its Maxwell time at its temperature ({@link #maxwellS}, Jellinek &amp;
 *   DePaolo 2003). It is passed to no cell.</li>
 * </ul>
 *
 * <p>A cell of rock next to them still breaks and sheds as before. An update without the clock (the
 * quasi-static limit) gives all of it up at once.
 *
 * <p>Deterministic: the walks, the queue and the transfer have a fixed order; nothing is random. The
 * tests, the lap that brings the tracked cells' shapes to new geometry and the pore-pressure charge are
 * bounded by the engine's {@link StepBudget} and go on in the next step (so a slow server tests some
 * cells a step later than a fast one). The walks are bounded by it too: a walk is queued with the
 * geometry and strength it was asked for, goes on cube by cube in the order of the recursion it
 * stands for, and the walks finish in the order they were asked for. While a walk is left, the
 * cells are not tested and nothing is charged from the heap: they wait for the walks, so a cell is
 * never taken to be up to date while a walk that reaches it is still to come.
 */
public final class Seismicity {
    /** Bound constants of the terms, checked by the tests over the half-space (eigenvalue bound over the stated form). */
    static final double K_SPHERE = 4, K_SHEET = 2, K_LOAD = 1;
    /** Static stress change below which triggering is not seen (Pa): King, Stein &amp; Lin (1994), 0.1 bar. */
    static final double TRIGGER_FLOOR_PA = 1e4;

    // ---- bodies ----

    /** A body the stress comes from, with an id that stays the same while it lives. */
    public sealed interface Body permits Sphere, Sheet {
        long id();

        /** Its pressure (a sphere's overpressure, Pa) or opening (a sheet's, m): what changes in place. */
        double strength();
    }

    /** A reservoir: centre at block x, z and an elevation (m). */
    public record Sphere(long id, double x, double elevationM, double z, double radiusM, double overpressurePa) implements Body {
        @Override
        public double strength() {
            return overpressurePa;
        }
    }

    /** A rectangular sheet in Okada's frame, as {@link StressField#rectangle}. */
    public record Sheet(long id, double x, double z, double strikeRad, double dipRad, double l1, double l2, double w1, double w2,
                        double referenceM, double openingM) implements Body {
        /** A vertical dike centred on block (x, z) along its strike, from {@code bottomM} to {@code topM}. */
        public static Sheet dike(long id, double x, double z, double strikeRad, double lengthM, double bottomM, double topM, double openingM) {
            return new Sheet(id, x, z, strikeRad, Math.PI / 2, -lengthM / 2, lengthM / 2, 0, Math.max(0, topM - bottomM), bottomM, openingM);
        }

        /** A horizontal sill: the square of its area (as {@link StressField#sill}). */
        public static Sheet sill(long id, double x, double elevationM, double z, double radiusM, double thicknessM) {
            double side = radiusM * Math.sqrt(Math.PI);
            return new Sheet(id, x, z, 0, 0, -side / 2, side / 2, -side / 2, side / 2, elevationM, thicknessM);
        }

        @Override
        public double strength() {
            return openingM;
        }

        double area() {
            return (l2 - l1) * (w2 - w1);
        }
    }

    /**
     * One failure.
     *
     * @param x block of the cell's centre; {@code elevationM} of it
     * @param dropPa the stress it shed: Δτ for shear, the tension for an opening crack
     * @param slipM mean slip or opening over its patch
     * @param radiusM radius of the patch
     */
    public record Rupture(int x, int y, int z, double elevationM, Failure.Mode mode, double strikeRad, double dipRad, double rakeRad,
                          double dropPa, double slipM, double momentNm, double radiusM) {}

    /** Elevation of the ground at a block column (m); NaN where nobody knows. */
    @FunctionalInterface
    public interface Surface {
        double elevationM(int x, int z);
    }

    /**
     * How far acid turned the rock at a point to clay (0..1): altered ground is weak. The tensile
     * strength and the cohesion fall with the share of clay, which has none (the CLAY row; flag: clay's
     * own few kPa of cohesion are left out).
     */
    @FunctionalInterface
    public interface Heat {
        Heat NONE = (x, y, z) -> Double.NaN;

        /** Temperature of the cell holding block x, y, z (°C); NaN where nobody knows. */
        double temperatureC(int x, int y, int z);
    }

    @FunctionalInterface
    public interface Weakness {
        Weakness NONE = (x, z, elevationM) -> 0;

        double alteration(int x, int z, double elevationM);
    }

    // ---- state ----

    private static final class Tracked {
        final int x, y, z;
        /** Margin at the last test, less the charges since other than the linear ones (Pa). */
        double marginLeft = Double.NaN, pore, shape;
        /** The summed linear change when it was tested, and the one at which it may fail. */
        double base, level = Double.POSITIVE_INFINITY;
        /** A failed cell whose plane was in tension when last tested: an open crack (see {@link #test}). */
        boolean open;

        Tracked(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    /** A body as of the last walk: its geometry, and the strength every tracked cell was charged up to. */
    private static final class Snap {
        Body geometry;
        double strength;

        Snap(Body b) {
            geometry = b;
            strength = b.strength();
        }
    }

    public final StressField field;
    private final StressCells cells;
    private final CrustColumn crust;
    private final GeoScale scale;
    private final int size, bottomY, originX, originZ;
    private final double shearModulus, poisson, lambda, friction, residual, consumption, metresPerBlock, dxM;
    private final Surface surface;
    private Weakness weakness = Weakness.NONE;
    private Heat heat = Heat.NONE;
    /** SiO2 (wt%) of a kind for the world's settings: whether the rock carries quartz ({@link RockTable#plasticOnsetC}). */
    private ToDoubleFunction<BlockKind> silica = k -> RockTable.silicaWt(k, Settings.ROCK_CRUST_SILICA.builtIn.value(null, null),
            Settings.ROCK_DEEP_CRUST_SILICA.builtIn.value(null, null));
    /** The volcano's clock of the update under way (s); +∞ for an update without one, where slow deformation runs to its end. */
    private double clockS = Double.POSITIVE_INFINITY;

    /** The clock of the last update (s): +∞ for one without a clock. */
    public double clockS() {
        return clockS;
    }
    /** Cells with stress pending ({@link StressCells.Cell#relaxing}), by key, relaxed in turn while the budget lasts. */
    private final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet relaxing = new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();
    /** Cells afterslip loaded, by key, in the order it reached them: tested once the ruptures under way have run out. */
    private final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet afterslip = new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();
    /** Columns of cells (by their origin block) whose rock was weakened: their tracked cells are tested again. */
    private final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet weakened = new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();

    private final Long2ObjectOpenHashMap<Tracked> tracked = new Long2ObjectOpenHashMap<>();
    /** Tracked cells by the water patch (256 × 256 columns) they stand in. */
    private final Long2ObjectOpenHashMap<LongArrayList> byPatch = new Long2ObjectOpenHashMap<>();
    /** Keys that stand in a list of {@link #byPatch}: a key removed from {@link #tracked} leaves its entry until a pass meets it. */
    private final LongOpenHashSet listed = new LongOpenHashSet();
    private final LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
    private final LongOpenHashSet queued = new LongOpenHashSet();
    private final Long2ObjectOpenHashMap<Snap> snaps = new Long2ObjectOpenHashMap<>();
    private final ArrayList<Body> bodies = new ArrayList<>();
    /** Water patches whose pore pressure changed, in the order they stepped; the one being charged and how far. */
    private final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet poreDirty = new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();
    private long porePatch;
    private int poreAt = -1;
    private final ArrayList<double[]> loads = new ArrayList<>();
    /** The linear changes of the bodies' strengths summed since this was made (Pa of bound). */
    private double charged;
    /** Tracked cells by the summed linear change that can cross their margin: a min-heap, stale entries skipped. */
    private double[] heapLevel = new double[1024];
    private long[] heapKey = new long[1024];
    private int heapSize;
    private boolean shapesStale;
    /** The lap that brings every tracked cell's shape to the bodies: its keys and how far it got; another lap is due after it. */
    private long[] shapeKeys;
    private int shapeAt;
    private boolean shapeAgain;
    /** The budget of the update under way: walks count their samples on it. */
    private StepBudget budget = StepBudget.unlimited();

    private final StressField.Sample sample = new StressField.Sample();
    private final StressTensor scratch = new StressTensor(), effective = new StressTensor(), drop = new StressTensor();
    /** What a cell gives up of its pending stress in one relaxation ({@link #relax}). */
    private final StressTensor given = new StressTensor();
    /** The plane normal of the cell an afterslip relaxation passes its stress on along ({@link #relax}), reused. */
    private final double[] relaxNormal = new double[3];
    private final double[] values = new double[3], vectors = new double[9];

    /**
     * Cells tested, failures (the quakes), walks, and stable slips since this was made. A stable slip is a
     * failure of velocity-strengthening ground ({@link CrustColumn#velocityStrengtheningAt}), or rock past its
     * plastic onset ({@link CrustColumn#plasticOnsetCAt}) starting to creep: no quake.
     */
    public long tests, failures, walks, slips;
    /**
     * Stress a failure took off its cell and no tracked cell received (Pa, summed over failures): what the
     * elastic medium carries away beyond the neighbours, and what reached the air, the bottom of the
     * world or magma. The offsets of all cells sum to this.
     */
    public final StressTensor notPassed = new StressTensor();

    /**
     * @param grid the heat grid of the volcano's domain: its cells are the ones tested
     * @param crust the crust column; its tensile strength is the rock's
     * @param originX a block near the volcano: cells within ±2²¹ blocks of it can be tracked
     */
    public Seismicity(StressCells cells, CellGrid grid, CrustColumn crust, Surface surface, int bottomY, int originX, int originZ,
                      double shearModulusPa, double poisson, double friction, double residualFriction) {
        this.cells = cells;
        this.crust = crust;
        this.scale = grid.scale;
        this.size = 1 << grid.shift;
        this.bottomY = bottomY;
        this.originX = originX;
        this.originZ = originZ;
        this.surface = surface;
        this.shearModulus = shearModulusPa;
        this.poisson = poisson;
        this.lambda = 2 * shearModulusPa * poisson / (1 - 2 * poisson);
        this.friction = friction;
        this.residual = Math.min(friction, residualFriction);
        this.consumption = friction + Math.sqrt(1 + friction * friction);
        this.metresPerBlock = scale.horizontalMetresPerBlock();
        this.dxM = grid.dxM();
        this.field = new StressField(crust, shearModulusPa, poisson, metresPerBlock);
    }

    /**
     * The field's regional term, held by the ground at the friction its slips leave: the residual
     * friction, never more than the peak friction (as for a quake's stress drop).
     */
    public void regional(double azimuthRad, double differentialPa) {
        field.regional(azimuthRad, differentialPa, residual);
    }

    /** Where the alteration of the rock is read from. */
    public void weakness(Weakness weakness) {
        this.weakness = weakness;
    }

    /** Where the temperature of the rock is read from: rock hotter than its {@link CrustColumn#plasticOnsetCAt} creeps. */
    public void heat(Heat heat) {
        this.heat = heat;
    }

    /** Where the silica of a kind is read from (the world's {@code rock.crustSilica} and {@code rock.deepCrustSilica}). */
    public void silica(ToDoubleFunction<BlockKind> silicaWt) {
        this.silica = silicaWt;
    }

    /** Whether the rock of the cell whose origin block is x, y, z is past its plastic onset: it creeps. */
    private boolean hotAt(int x, int y, int z, double elevationM) {
        double t = heat.temperatureC(x, y, z);
        return t >= crust.plasticOnsetCAt(elevationM, silica);
    }

    /** The rock of the column holding block x, z was weakened (or healed): its tracked cells are tested again, within the budget. */
    public void weakened(int x, int z) {
        weakened.add(Keys.column(cellX(x), cellX(z)));
    }

    /** Share of the rock mass's strength left at a cell's middle: what acid did not turn to clay. */
    private double unaltered(double xc, double zc, double elevationM) {
        return 1 - Math.clamp(weakness.alteration((int) Math.floor(xc), (int) Math.floor(zc), elevationM), 0, 1);
    }

    /** Tensile strength of the unbroken rock mass at a cell's middle (Pa): the crust's, less what acid turned to clay. */
    private double tensilePa(double xc, double zc, double elevationM) {
        return crust.tensileStrengthPa(elevationM) * unaltered(xc, zc, elevationM);
    }

    /** Cohesion of the unbroken rock mass at a cell's middle (Pa), as {@link #tensilePa}. */
    private double cohesionPa(double xc, double zc, double elevationM) {
        return crust.cohesionPa(elevationM) * unaltered(xc, zc, elevationM);
    }

    /** Queues the tracked cells of the weakened columns for a test, while the budget lasts. */
    private void weak(StepBudget budget) {
        while (!weakened.isEmpty() && !budget.spent()) {
            long column = weakened.removeFirstLong();
            int x = Keys.columnX(column), z = Keys.columnZ(column);
            LongArrayList list = byPatch.get(patchOf(x, z));
            if (list == null) continue;
            for (int i = 0; i < list.size(); i++) {
                Tracked t = tracked.get(list.getLong(i));
                if (t != null && t.x == x && t.z == z) enqueue(list.getLong(i));
            }
            budget.work(1 + (list.size() >> 4));
        }
    }

    /** Cells whose margin is known. */
    public int trackedCells() {
        return tracked.size();
    }

    /** Cells waiting to be tested, those afterslip reached in the last step among them. */
    public int queuedCells() {
        return queue.size() + afterslip.size();
    }

    /** Cells with stress still to give up by afterslip or creep. */
    public int relaxingCells() {
        return relaxing.size();
    }

    /** The margin a tracked cell was left with (Pa), NaN where it is not tracked. For tests and inspection. */
    public double marginPa(int x, int y, int z) {
        Tracked t = tracked.get(key(cellX(x), y, cellX(z)));
        return t == null ? Double.NaN : marginNow(t);
    }

    /**
     * The state of the rock in one cell, as the inspect tool and the forecast show it.
     *
     * @param ratio load over strength, 1 at failure ({@link Failure#loadRatio}); a failed cell by friction
     *     alone on its plane, τ / (μ σ_n'), and 1 where its crack is open
     * @param strikeRad the plane it would break on, or the plane it broke on
     * @param damage how often it failed (0: intact)
     */
    public record Load(double ratio, Failure.Mode mode, double strikeRad, double dipRad, double shearSlipM, double openingM, int damage,
                       boolean open) {}

    /**
     * The load of the cell holding block x, y, z, from the stress as {@link #test} takes it (the bodies,
     * the load of the ground, the cell's offset, the pore pressure), computed now: nothing is tracked or
     * changed. Null in the air or in a body's magma.
     */
    public Load load(int x, int y, int z) {
        int cx = cellX(x), cz = cellX(z);
        double xc = cx + size / 2.0, zc = cz + size / 2.0, elevation = scale.elevationM(y + 0.5);
        if (inBody(xc * metresPerBlock, -zc * metresPerBlock, elevation) || elevation >= ground(xc, zc)) return null;
        StressField.Sample at = new StressField.Sample();
        field.at(xc, elevation, zc, at);
        StressTensor total = new StressTensor().set(at.stress);
        StressCells.Cell cell = cells.get(cx, y, cz);
        if (cell != null) {
            StressTensor offset = new StressTensor();
            cell.offset(offset);
            total.add(offset);
        }
        if (cell != null && cell.damage > 0) {
            StressTensor eff = new StressTensor().set(total).addIsotropic(at.porePa);
            double[] n = new double[3], t = new double[3];
            normal(cell.strikeRad(), cell.dipRad(), n);
            eff.traction(n, t);
            double sigma = t[0] * n[0] + t[1] * n[1] + t[2] * n[2];
            double se = t[0] - sigma * n[0], sn = t[1] - sigma * n[1], su = t[2] - sigma * n[2], tau = Math.sqrt(se * se + sn * sn + su * su);
            boolean open = sigma > 0;
            double ratio = open ? 1 : sigma < 0 ? tau / (friction * -sigma) : tau > 0 ? Double.POSITIVE_INFINITY : 0;
            return new Load(ratio, open ? Failure.Mode.TENSILE : Failure.Mode.SHEAR, cell.strikeRad(), cell.dipRad(), cell.shearSlipM, cell.openingM,
                    cell.damage, open);
        }
        double tensile = tensilePa(xc, zc, elevation), cohesion = cohesionPa(xc, zc, elevation);
        Failure.Result r = Failure.test(total, at.porePa, tensile, cohesion, friction, at.awayE, at.awayN);
        return new Load(Failure.loadRatio(total, at.porePa, tensile, cohesion, friction), r.mode(), r.strikeRad(), r.dipRad(), 0, 0, 0, false);
    }

    /**
     * The tracked cells with the smallest margins now, nearest first, at most {@code n}: their origin
     * blocks {x, y, z}. Ties by key, so the order is fixed.
     */
    public List<int[]> closest(int n) {
        List<int[]> out = new ArrayList<>();
        if (n <= 0) return out;
        // the n lowest margins, ties by key, kept in a heap of n with the worst of them on top: no sort of every tracked cell
        java.util.Comparator<Pick> order = (a, b) -> a.margin != b.margin ? Double.compare(a.margin, b.margin) : Long.compare(a.key, b.key);
        java.util.PriorityQueue<Pick> best = new java.util.PriorityQueue<>(n + 1, order.reversed());
        for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<Tracked> e : tracked.long2ObjectEntrySet()) {
            Tracked t = e.getValue();
            double margin = marginNow(t);
            if (margin != margin) continue;
            Pick p = new Pick(margin, e.getLongKey(), t);
            if (best.size() == n && order.compare(p, best.peek()) >= 0) continue;
            best.add(p);
            if (best.size() > n) best.poll();
        }
        ArrayList<Pick> picks = new ArrayList<>(best);
        picks.sort(order);
        for (Pick p : picks) out.add(new int[] {p.t.x, p.t.y, p.t.z});
        return out;
    }

    private record Pick(double margin, long key, Tracked t) {}

    /** The water patch of a column stepped: the pore pressure of its cells may have changed. */
    public void poreChanged(long patchKey) {
        if (byPatch.containsKey(patchKey)) poreDirty.add(patchKey);
    }

    /** The water patch key of a block column, as {@link #poreChanged} takes it. */
    public static long patchOf(int x, int z) {
        return Keys.region(x >> Keys.REGION_SHIFT, 0, z >> Keys.REGION_SHIFT);
    }

    /**
     * The ground of the 16-block load cell holding block column x, z is now at {@code surfaceM}: the
     * load on the half-space changed there (lava frozen on it, ground removed). The caller gives the
     * ground less what the deformation wrote there: a rise of the crust itself adds no load.
     */
    public void surfaceChanged(int x, int z, double surfaceM) {
        double change = field.surfaceCell(x, z, surfaceM);
        if (change == 0) return;
        int c = 1 << me.alex4386.typhon.core.plumbing.Deformation.CELL_SHIFT;
        loads.add(new double[] {Math.floorDiv(x, c) * c + c / 2.0, Math.floorDiv(z, c) * c + c / 2.0, change});
    }

    // ---- a dike's tip ----

    /**
     * The stress at block x, z and an elevation from everything but the body {@code withoutId}: what a
     * dike tip opens against. Ahead of a tip the dike's own term does not set the direction of σ3 (it
     * is the tip's singular field), so its path is taken from the field without it. What failures left
     * on the cells ({@link StressCells} offsets) is not in it: that is the cascade's local bookkeeping
     * (flagged, it does not conserve stress), and a failed cell acts on a dike through its plane.
     */
    public void stressWithout(long withoutId, double x, double elevationM, double z, StressField.Sample out) {
        int skip = -1;
        for (int i = 0; i < bodies.size(); i++) if (bodies.get(i).id() == withoutId) skip = i;
        field.at(x, elevationM, z, out, skip);
    }

    /** The failed cell holding block x, block y, z, or null. */
    public StressCells.Cell failedAt(int x, int y, int z) {
        StressCells.Cell c = cells.get(cellX(x), y, cellX(z));
        return c == null || c.damage == 0 ? null : c;
    }

    /**
     * A dike tip opened the intact cell holding block x, y, z in the plane it rose in: the rock failed in
     * tension there (its K_I reached K_c). The tension that drops is the rock's tensile strength, over a
     * patch of the cell's half-size: Sneddon's opening and Silver &amp; Jordan's moment, as an opening
     * failure of {@link #test}. The cell keeps the plane (so a later dike or fluid finds it); it gets no
     * offset, as the dike's own term carries the stress the crack moved while the dike lives.
     *
     * @return the failure, or null where the cell had failed already (an open crack opens without an event)
     */
    public Rupture opened(int x, int y, int z, double strikeRad, double dipRad) {
        int cx = cellX(x), cz = cellX(z);
        StressCells.Cell cell = cells.get(cx, y, cz);
        if (cell != null && cell.damage > 0) return null;
        double xc = cx + size / 2.0, zc = cz + size / 2.0, elevation = scale.elevationM(y + 0.5);
        double r = Math.min(dxM, scale.elevationM(y + 1) - scale.elevationM(y)) / 2, drop = tensilePa(xc, zc, elevation);
        double slip = 8 * (1 - poisson) * drop * r / (3 * Math.PI * shearModulus), l2 = lambda + 2 * shearModulus;
        double moment = Math.PI * r * r * slip * Math.sqrt((l2 * l2 + 2 * lambda * lambda) / 2);
        if (cell == null) cell = cells.make(cx, y, cz);
        cell.damage = 1;
        cell.plane(strikeRad, dipRad, Double.NaN);
        cell.openingM += (float) slip;
        cell.open = false; // the dike fills it: magma, then dike rock, not an open path
        cells.changed(cx, y, cz);
        failures++;
        return new Rupture((int) Math.floor(xc), y, (int) Math.floor(zc), elevation, Failure.Mode.TENSILE, strikeRad, dipRad, Double.NaN, drop, slip,
                moment, r);
    }

    // ---- the step ----

    /**
     * Brings the field to the bodies as they are now, charges and queues the cells the changes can
     * break, and tests queued cells while the budget lasts.
     *
     * <p>Without the volcano's clock: the bodies are taken to change slower than afterslip and creep, which
     * run to their end within the update (the quasi-static limit).
     *
     * @param now every body of the volcano, in a fixed order
     * @param out told of each failure, in the order they happen
     */
    public void update(List<? extends Body> now, StepBudget budget, Consumer<Rupture> out) {
        update(now, Double.POSITIVE_INFINITY, budget, out);
    }

    /**
     * As {@link #update(List, StepBudget, Consumer)}, at the volcano's clock {@code clockS} (s), the time its bodies grow by: stress
     * pending from afterslip and creep is given up as far as the clock has come ({@link #relax}).
     */
    public void update(List<? extends Body> now, double clockS, StepBudget budget, Consumer<Rupture> out) {
        this.clockS = clockS;
        this.budget = budget;
        sources(now);
        double linear = diff();
        for (double[] l : loads) walk(new LoadBound(l[0], l[1], l[2]));
        loads.clear();
        charged += linear;
        if (!walks(budget)) {
            // walks are left: the tests, the charges and the shapes wait for them (next step)
            this.budget = StepBudget.unlimited();
            return;
        }
        if (shapesStale) {
            shapesStale = false;
            if (shapeKeys == null) startShapes();
            else shapeAgain = true;
        }
        dueLinear();
        // the pore pressures queue what they can break, then the queue is tested; the rest goes on next step
        chargePore(budget);
        weak(budget);
        relaxing(budget);
        // the ruptures run out first; then the cells the afterslip reached are tested, and what they break or
        // slip runs out in turn, while the budget lasts
        while (!budget.spent()) {
            while (!queue.isEmpty() && !budget.spent()) {
                long k = queue.dequeueLong();
                queued.remove(k);
                test(Keys.sectionX(k) + originX, Keys.sectionY(k), Keys.sectionZ(k) + originZ, out);
                budget.work(32);
            }
            if (afterslip.isEmpty() || budget.spent()) break;
            while (!afterslip.isEmpty()) enqueue(afterslip.removeFirstLong());
        }
        // what is left of the budget brings the shapes to the new geometry: they set the levels of later charges only
        shapes(budget);
        this.budget = StepBudget.unlimited();
    }

    /**
     * Puts the bodies in the field without walking or testing anything: what a new instance needs
     * before the dikes ask it for a plane ({@link #stressWithout}). {@link #update} does it too.
     *
     * @param now every body of the volcano, in a fixed order
     */
    public void sources(List<? extends Body> now) {
        field.clearSources();
        bodies.clear();
        for (Body b : now) {
            bodies.add(b);
            if (b instanceof Sphere s) field.reservoir(s.x, s.elevationM, s.z, s.radiusM, s.overpressurePa);
            else if (b instanceof Sheet s) field.rectangle(s.x, s.z, s.strikeRad, s.dipRad, s.l1, s.l2, s.w1, s.w2, s.referenceM, s.openingM);
        }
    }

    /** Walks what changed in geometry; returns the summed linear change of the rest (Pa of bound). */
    private double diff() {
        double linear = 0, cell = Math.min(dxM, scale.undergroundMetresPerBlock());
        LongOpenHashSet seen = new LongOpenHashSet();
        for (Body b : bodies) {
            seen.add(b.id());
            Snap snap = snaps.get(b.id());
            if (snap == null) {
                snaps.put(b.id(), new Snap(b));
                walk(bound(b, Math.abs(b.strength())));
                shapesStale = true;
                continue;
            }
            Body old = snap.geometry;
            if (b instanceof Sphere s && old instanceof Sphere o) {
                double moved = Math.hypot(Math.hypot((s.x - o.x) * metresPerBlock, (s.z - o.z) * metresPerBlock), s.elevationM - o.elevationM);
                if (moved >= cell || Math.abs(s.radiusM - o.radiusM) >= cell) {
                    walk(bound(o, Math.abs(snap.strength)));
                    walk(bound(s, Math.abs(s.overpressurePa)));
                    snap.geometry = s;
                    snap.strength = s.overpressurePa;
                    shapesStale = true;
                }
            } else if (b instanceof Sheet s && old instanceof Sheet o) {
                if (strips(o, s, snap.strength, cell)) {
                    snap.geometry = s;
                    shapesStale = true;
                }
            } else {
                walk(bound(old, Math.abs(snap.strength)));
                walk(bound(b, Math.abs(b.strength())));
                snaps.put(b.id(), new Snap(b));
                shapesStale = true;
                continue;
            }
            Snap current = snaps.get(b.id());
            linear += linearScale(current.geometry) * Math.abs(b.strength() - current.strength);
            current.strength = b.strength();
        }
        if (snaps.size() > seen.size()) {
            long[] ids = snaps.keySet().toLongArray();
            java.util.Arrays.sort(ids);
            for (long id : ids) {
                if (seen.contains(id)) continue;
                Snap snap = snaps.remove(id);
                walk(bound(snap.geometry, Math.abs(snap.strength)));
                shapesStale = true;
            }
        }
        return linear;
    }

    /**
     * A sheet that moved in its own plane: the strips its edges swept, once an edge moved a cell. One
     * that turned or moved across its plane: all of it, before and after.
     *
     * @return whether the geometry was walked (the snapshot takes the new one)
     */
    private boolean strips(Sheet o, Sheet s, double walkedOpening, double cell) {
        double se = Math.cos(s.strikeRad), sn = -Math.sin(s.strikeRad), cd = Math.cos(s.dipRad), sd = Math.sin(s.dipRad);
        // the old reference point in the new frame: along strike, up dip, across
        double de = (o.x - s.x) * metresPerBlock, dn = -(o.z - s.z) * metresPerBlock, du = o.referenceM - s.referenceM;
        double along = de * se + dn * sn, y = -de * sn + dn * se;
        double updip = y * cd + du * sd, across = -y * sd + du * cd;
        boolean turned = Math.abs(o.strikeRad - s.strikeRad) > 1e-9 || Math.abs(o.dipRad - s.dipRad) > 1e-9;
        if (turned || Math.abs(across) >= cell) {
            walk(bound(o, Math.abs(walkedOpening)));
            walk(bound(s, Math.abs(s.openingM)));
            return true;
        }
        double ol1 = o.l1 + along, ol2 = o.l2 + along, ow1 = o.w1 + updip, ow2 = o.w2 + updip;
        double moved = Math.max(Math.max(Math.abs(ol1 - s.l1), Math.abs(ol2 - s.l2)), Math.max(Math.abs(ow1 - s.w1), Math.abs(ow2 - s.w2)));
        if (moved < cell) return false;
        double w = Math.max(Math.abs(walkedOpening), Math.abs(s.openingM));
        double lo = Math.min(ol1, s.l1), hi = Math.max(ol2, s.l2), bottom = Math.min(ow1, s.w1), top = Math.max(ow2, s.w2);
        if (ol1 != s.l1) strip(s, Math.min(ol1, s.l1), Math.max(ol1, s.l1), bottom, top, w);
        if (ol2 != s.l2) strip(s, Math.min(ol2, s.l2), Math.max(ol2, s.l2), bottom, top, w);
        if (ow1 != s.w1) strip(s, lo, hi, Math.min(ow1, s.w1), Math.max(ow1, s.w1), w);
        if (ow2 != s.w2) strip(s, lo, hi, Math.min(ow2, s.w2), Math.max(ow2, s.w2), w);
        return true;
    }

    private void strip(Sheet frame, double l1, double l2, double w1, double w2, double opening) {
        walk(new SheetBound(new Sheet(frame.id(), frame.x, frame.z, frame.strikeRad, frame.dipRad, l1, l2, w1, w2, frame.referenceM, opening),
                opening));
    }

    /** Pa of bound per unit of a body's strength, at the body itself: what {@link #shape} is relative to. */
    private double linearScale(Body b) {
        return b instanceof Sphere ? K_SPHERE : K_SHEET * shearModulus / halfCell();
    }

    private double halfCell() {
        return Math.min(dxM, scale.undergroundMetresPerBlock()) / 2;
    }

    private Bound bound(Body b, double strength) {
        return b instanceof Sphere s ? new SphereBound(s, strength) : new SheetBound((Sheet) b, strength);
    }

    /** The bound of a body's term at a point, as a share (≤ 1) of its value at the body: (a/r)³, or h min(1/d, A/d³). */
    private double shape(Body b, double e, double n, double elevationM) {
        if (b instanceof Sphere s) {
            double r = Math.hypot(Math.hypot(e - s.x * metresPerBlock, n + s.z * metresPerBlock), elevationM - s.elevationM);
            double q = s.radiusM / Math.max(r, s.radiusM);
            return q * q * q;
        }
        Sheet s = (Sheet) b;
        double h = halfCell(), d = Math.max(h, distance(s, e, n, elevationM));
        return h * Math.min(1 / d, s.area() / (d * d * d));
    }

    // ---- bounds and walks ----

    /** A change: its eigenvalue bound at a point, the distance that sets it, and how far it is followed. */
    private abstract class Bound {
        /** Distance that sets the bound (m): the stride is a quarter of it. */
        abstract double rho(double e, double n, double elevationM);

        abstract double at(double rho);

        abstract double reachM();

        /** Bounding box (e, n, elevation; m) of the source. */
        abstract double[] box();

        /** Smallest ρ the stride rule uses. */
        abstract double rhoFloor();

        /** Whether a cell centre lies inside the body (magma: not tested). */
        boolean inside(double e, double n, double elevationM) {
            return false;
        }
    }

    private final class SphereBound extends Bound {
        final Sphere s;
        final double pa;

        SphereBound(Sphere s, double pa) {
            this.s = s;
            this.pa = pa;
        }

        @Override
        double rho(double e, double n, double elevationM) {
            return Math.hypot(Math.hypot(e - s.x * metresPerBlock, n + s.z * metresPerBlock), elevationM - s.elevationM);
        }

        @Override
        double at(double rho) {
            double q = s.radiusM / Math.max(rho, s.radiusM);
            return K_SPHERE * pa * q * q * q;
        }

        @Override
        double reachM() {
            return s.radiusM * Math.max(1, Math.cbrt(K_SPHERE * pa / TRIGGER_FLOOR_PA));
        }

        @Override
        double[] box() {
            double e = s.x * metresPerBlock, n = -s.z * metresPerBlock;
            return new double[] {e, n, s.elevationM, e, n, s.elevationM};
        }

        @Override
        double rhoFloor() {
            return s.radiusM;
        }

        @Override
        boolean inside(double e, double n, double elevationM) {
            return rho(e, n, elevationM) < s.radiusM;
        }
    }

    private final class SheetBound extends Bound {
        final Sheet s;
        final double opening;

        SheetBound(Sheet s, double opening) {
            this.s = s;
            this.opening = opening;
        }

        @Override
        double rho(double e, double n, double elevationM) {
            return distance(s, e, n, elevationM);
        }

        @Override
        double at(double rho) {
            double d = Math.max(halfCell(), rho);
            return K_SHEET * shearModulus * opening * Math.min(1 / d, s.area() / (d * d * d));
        }

        @Override
        double reachM() {
            double k = K_SHEET * shearModulus * opening / TRIGGER_FLOOR_PA, a = s.area();
            // μ w / d beyond the floor while d < √A, μ w A / d³ beyond it
            return k < Math.sqrt(a) ? k : Math.cbrt(k * a);
        }

        @Override
        double[] box() {
            double[] b = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
            double se = Math.cos(s.strikeRad), sn = -Math.sin(s.strikeRad), cd = Math.cos(s.dipRad), sd = Math.sin(s.dipRad);
            for (double l : new double[] {s.l1, s.l2}) {
                for (double w : new double[] {s.w1, s.w2}) {
                    double e = s.x * metresPerBlock + l * se - w * cd * sn, n = -s.z * metresPerBlock + l * sn + w * cd * se, u = s.referenceM + w * sd;
                    b[0] = Math.min(b[0], e);
                    b[1] = Math.min(b[1], n);
                    b[2] = Math.min(b[2], u);
                    b[3] = Math.max(b[3], e);
                    b[4] = Math.max(b[4], n);
                    b[5] = Math.max(b[5], u);
                }
            }
            return b;
        }

        @Override
        double rhoFloor() {
            return halfCell();
        }
    }

    private final class LoadBound extends Bound {
        final double e, n, newtons;

        LoadBound(double x, double z, double newtons) {
            this.e = x * metresPerBlock;
            this.n = -z * metresPerBlock;
            this.newtons = Math.abs(newtons);
        }

        @Override
        double rho(double pe, double pn, double elevationM) {
            return Math.hypot(Math.hypot(pe - e, pn - n), Math.max(0, field.referenceSurfaceM() - elevationM));
        }

        @Override
        double at(double rho) {
            double d = Math.max(halfCell(), rho);
            return K_LOAD * newtons / (d * d);
        }

        @Override
        double reachM() {
            return Math.max(halfCell(), Math.sqrt(K_LOAD * newtons / TRIGGER_FLOOR_PA));
        }

        @Override
        double[] box() {
            double top = field.referenceSurfaceM();
            return new double[] {e, n, top, e, n, top};
        }

        @Override
        double rhoFloor() {
            return halfCell();
        }
    }

    /** Distance (m) from a point to a sheet. */
    private double distance(Sheet s, double e, double n, double elevationM) {
        double se = Math.cos(s.strikeRad), sn = -Math.sin(s.strikeRad), cd = Math.cos(s.dipRad), sd = Math.sin(s.dipRad);
        double de = e - s.x * metresPerBlock, dn = n + s.z * metresPerBlock, du = elevationM - s.referenceM;
        double x = de * se + dn * sn, y = -de * sn + dn * se;
        double eta = y * cd + du * sd, zeta = -y * sd + du * cd;
        double a = x - Math.max(s.l1, Math.min(s.l2, x)), b = eta - Math.max(s.w1, Math.min(s.w2, eta));
        return Math.sqrt(a * a + b * b + zeta * zeta);
    }

    /**
     * Visits the cells a change reaches, at a stride that doubles with distance: cubes of 2^k cells,
     * split while their nearest point is nearer than four strides; each kept cube is one sample, its
     * lowest corner cell, so that the walks of different changes meet on the same cells.
     */
    private void walk(Bound b) {
        double reach = b.reachM();
        if (!(reach > 0)) return;
        walks++;
        double[] box = b.box();
        double cellM = size * metresPerBlock;
        int i0 = (int) Math.floor((box[0] - reach) / cellM), i1 = (int) Math.floor((box[3] + reach) / cellM);
        // north is −z
        int k0 = (int) Math.floor((-box[4] - reach) / cellM), k1 = (int) Math.floor((-box[1] + reach) / cellM);
        int j0 = Math.max(bottomY, (int) Math.floor(scale.yAtElevation(box[2] - reach)));
        int j1 = (int) Math.floor(scale.yAtElevation(box[5] + reach));
        if (j1 < j0) return;
        int span = Math.max(Math.max(i1 - i0, k1 - k0), j1 - j0) + 1, s = Integer.highestOneBit(span);
        if (s < span) s <<= 1;
        Walk w = new Walk(b, reach);
        // the top cubes go on the stack last first, so that they come off in the order of the loops
        int ja = Math.floorDiv(j0, s) * s, ka = Math.floorDiv(k0, s) * s, ia = Math.floorDiv(i0, s) * s;
        int nj = (j1 - ja) / s, nk = (k1 - ka) / s, ni = (i1 - ia) / s;
        for (int j = ja + nj * s; j >= ja; j -= s)
            for (int k = ka + nk * s; k >= ka; k -= s)
                for (int i = ia + ni * s; i >= ia; i -= s) w.push(i, j, k, s);
        pending.addLast(w);
    }

    /** A walk asked for and not done: its change, and the cubes still to visit (i, j, k, size), the next on top. */
    private static final class Walk {
        final Bound b;
        final double reach;
        int[] stack = new int[64];
        int top;

        Walk(Bound b, double reach) {
            this.b = b;
            this.reach = reach;
        }

        void push(int i, int j, int k, int s) {
            if (top + 4 > stack.length) stack = java.util.Arrays.copyOf(stack, stack.length * 2);
            stack[top++] = i;
            stack[top++] = j;
            stack[top++] = k;
            stack[top++] = s;
        }
    }

    private final java.util.ArrayDeque<Walk> pending = new java.util.ArrayDeque<>();

    /** Walks left from earlier steps or this one. */
    public int pendingWalks() {
        return pending.size();
    }

    /**
     * Goes on with the walks while the budget lasts, cube by cube: a cube near enough to the change is
     * split in eight (pushed so that they come off in the recursion's order), else it is one sample.
     *
     * @return whether every walk is done
     */
    private boolean walks(StepBudget budget) {
        double cellM = size * metresPerBlock, unit = Math.min(dxM, scale.undergroundMetresPerBlock());
        while (!pending.isEmpty()) {
            if (budget.spent()) return false;
            Walk w = pending.peekFirst();
            if (w.top == 0) {
                pending.pollFirst();
                continue;
            }
            int s = w.stack[--w.top], k = w.stack[--w.top], j = w.stack[--w.top], i = w.stack[--w.top];
            budget.work(1);
            if (j + s <= bottomY) continue;
            Bound b = w.b;
            double e = (i + s / 2.0) * cellM, n = -(k + s / 2.0) * cellM, u = scale.elevationM(j + s / 2.0);
            double hx = s * cellM / 2, hy = (scale.elevationM(j + s) - scale.elevationM(j)) / 2;
            double near = Math.max(0, b.rho(e, n, u) - Math.sqrt(2 * hx * hx + hy * hy));
            if (near > w.reach) continue;
            double want = Math.max(1, Math.max(near, b.rhoFloor()) / (4 * unit));
            if (s == 1 || s <= want) {
                sample(b, i * size, j, k * size);
                continue;
            }
            int h = s >> 1;
            for (int dj = 1; dj >= 0; dj--)
                for (int dk = 1; dk >= 0; dk--)
                    for (int di = 1; di >= 0; di--) w.push(i + di * h, j + dj * h, k + dk * h, h);
        }
        return true;
    }

    private void sample(Bound b, int x, int y, int z) {
        if (y < bottomY) return;
        budget.work(1); // a walk stops where the budget does and goes on next step
        double xc = x + size / 2.0, zc = z + size / 2.0, elevation = scale.elevationM(y + 0.5);
        double e = xc * metresPerBlock, n = -zc * metresPerBlock;
        if (elevation >= ground(xc, zc) || inBody(e, n, elevation)) return;
        long k = key(x, y, z);
        Tracked t = tracked.get(k);
        if (t == null) {
            enqueue(k);
            return;
        }
        if (queued.contains(k)) return;
        t.marginLeft -= consumption * b.at(b.rho(e, n, elevation));
        if (marginNow(t) < -TRIGGER_FLOOR_PA) enqueue(k);
        else note(t);
    }

    private double ground(double xc, double zc) {
        double g = surface.elevationM((int) Math.floor(xc), (int) Math.floor(zc));
        return g == g ? g : field.referenceSurfaceM();
    }

    // ---- charging tracked cells ----

    /**
     * Starts a lap over the tracked cells that brings their shapes to the bodies as they are. The lap
     * goes in the map's own order, which the same history of the map always gives (no sort of every
     * tracked cell in one call); a lap done in full gives the same shapes in any order.
     */
    private void startShapes() {
        shapeKeys = tracked.keySet().toLongArray();
        shapeAt = 0;
    }

    /**
     * Goes on with the lap of shapes while the budget lasts. A cell the lap has not reached keeps the
     * shape it had (flagged: a body that grew may reach it a few steps late); a cell tracked after the
     * lap started took its shape from the bodies then.
     */
    private void shapes(StepBudget budget) {
        while (shapeKeys != null && !budget.spent()) {
            if (shapeAt == shapeKeys.length) {
                shapeKeys = null;
                if (shapeAgain) {
                    shapeAgain = false;
                    startShapes();
                }
                continue;
            }
            long k = shapeKeys[shapeAt++];
            Tracked t = tracked.get(k);
            budget.work(1 + bodies.size());
            // a queued cell is tested soon, and its margin may be unknown yet: the test notes it
            if (t == null || queued.contains(k) || t.marginLeft != t.marginLeft) continue;
            rebase(t);
            t.shape = shapeAt(t);
            note(t);
        }
    }

    /** Builds the heap again from the levels of the tracked cells: the stale entries go. */
    private void compact() {
        // the live entries (a tracked cell at the level it has now, once) stay, in place; then the heap is built bottom up. The
        // order the heap gives does not depend on how it was built: (level, key) orders every entry
        it.unimi.dsi.fastutil.longs.LongOpenHashSet kept = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        int n = 0;
        for (int i = 0; i < heapSize; i++) {
            long k = heapKey[i];
            Tracked t = tracked.get(k);
            if (t == null || t.level != heapLevel[i] || !kept.add(k)) continue;
            heapLevel[n] = heapLevel[i];
            heapKey[n++] = k;
        }
        heapSize = n;
        for (int i = n / 2 - 1; i >= 0; i--) {
            int j = i;
            while (true) {
                int l = 2 * j + 1, r = l + 1, m = j;
                if (l < heapSize && before(l, m)) m = l;
                if (r < heapSize && before(r, m)) m = r;
                if (m == j) break;
                swap(j, m);
                j = m;
            }
        }
    }

    private double shapeAt(Tracked t) {
        double xc = t.x + size / 2.0, zc = t.z + size / 2.0, e = xc * metresPerBlock, n = -zc * metresPerBlock, u = scale.elevationM(t.y + 0.5);
        double most = 0;
        for (Body b : bodies) most = Math.max(most, shape(b, e, n, u));
        return most;
    }

    /**
     * A tracked cell's margin now, less a bound of the linear change since it was tested: each body's
     * change times its shape there is at most the summed change times the largest shape.
     */
    private double marginNow(Tracked t) {
        return t.marginLeft - consumption * t.shape * (charged - t.base);
    }

    /** Folds the linear charge so far into a cell's margin. */
    private void rebase(Tracked t) {
        t.marginLeft = marginNow(t);
        t.base = charged;
    }

    /** Puts a tracked cell in the heap at the summed linear change that can make it fail. */
    private void note(Tracked t) {
        if (!(t.shape > 0) || t.open) {
            t.level = Double.POSITIVE_INFINITY;
            return;
        }
        t.level = t.base + Math.max(0, t.marginLeft + TRIGGER_FLOOR_PA) / (consumption * t.shape);
        if (!(t.level < Double.POSITIVE_INFINITY)) {
            // an unknown margin (NaN) never enters the heap: it would sit at its root and stop every level behind it
            t.level = Double.POSITIVE_INFINITY;
            return;
        }
        // the stale entries go once they are three in four: a rebuild of n entries after at least 3n pushes
        if (heapSize > 4 * tracked.size() + 1024) compact();
        push(t.level, key(t.x, t.y, t.z));
    }

    /** Queues the cells the summed linear change has reached. */
    private void dueLinear() {
        while (heapSize > 0 && heapLevel[0] <= charged) {
            double level = heapLevel[0];
            long k = heapKey[0];
            pop();
            Tracked t = tracked.get(k);
            if (t != null && t.level == level && !queued.contains(k)) {
                t.level = Double.POSITIVE_INFINITY;
                enqueue(k);
            }
        }
    }

    private boolean before(int i, int j) {
        return heapLevel[i] < heapLevel[j] || heapLevel[i] == heapLevel[j] && heapKey[i] < heapKey[j];
    }

    private void swap(int i, int j) {
        double l = heapLevel[i];
        heapLevel[i] = heapLevel[j];
        heapLevel[j] = l;
        long k = heapKey[i];
        heapKey[i] = heapKey[j];
        heapKey[j] = k;
    }

    private void push(double level, long k) {
        if (heapSize == heapLevel.length) {
            heapLevel = java.util.Arrays.copyOf(heapLevel, heapSize * 2);
            heapKey = java.util.Arrays.copyOf(heapKey, heapSize * 2);
        }
        int i = heapSize++;
        heapLevel[i] = level;
        heapKey[i] = k;
        while (i > 0 && before(i, (i - 1) / 2)) {
            swap(i, (i - 1) / 2);
            i = (i - 1) / 2;
        }
    }

    private void pop() {
        heapSize--;
        heapLevel[0] = heapLevel[heapSize];
        heapKey[0] = heapKey[heapSize];
        int i = 0;
        while (true) {
            int l = 2 * i + 1, r = l + 1, m = i;
            if (l < heapSize && before(l, m)) m = l;
            if (r < heapSize && before(r, m)) m = r;
            if (m == i) return;
            swap(i, m);
            i = m;
        }
    }

    /**
     * Charges the cells of the water patches that stepped with the change of their pore pressure, one
     * patch after the other in the order they stepped, while the budget lasts; the rest next step. A
     * patch that steps again while it waits is charged once, with the change up to then.
     */
    private void chargePore(StepBudget budget) {
        double factor = Math.max(1, friction);
        while (!budget.spent()) {
            if (poreAt < 0) {
                if (poreDirty.isEmpty()) return;
                porePatch = poreDirty.removeFirstLong();
                poreAt = 0;
            }
            LongArrayList list = byPatch.get(porePatch);
            if (list == null || poreAt >= list.size()) {
                poreAt = -1;
                continue;
            }
            long k = list.getLong(poreAt);
            Tracked t = tracked.get(k);
            budget.work(4);
            if (t == null) {
                // gone from the tracked cells: its entry goes (the last one takes its place)
                list.set(poreAt, list.getLong(list.size() - 1));
                list.removeLong(list.size() - 1);
                listed.remove(k);
                continue;
            }
            poreAt++;
            double p = field.porePa(t.x + size / 2.0, scale.elevationM(t.y + 0.5), t.z + size / 2.0);
            double change = Math.abs(p - t.pore);
            t.pore = p;
            if (change == 0 || queued.contains(k)) continue;
            t.marginLeft -= factor * change;
            if (marginNow(t) < -TRIGGER_FLOOR_PA) enqueue(k);
            else note(t);
        }
    }

    private void enqueue(long k) {
        if (queued.add(k)) queue.enqueue(k);
    }

    // ---- the test and the failure ----

    private long key(int x, int y, int z) {
        return Keys.section(x - originX, y, z - originZ);
    }

    private int cellX(int x) {
        return Math.floorDiv(x, size) * size;
    }

    private Tracked track(int x, int y, int z, long k) {
        Tracked t = tracked.get(k);
        if (t != null) return t;
        tracked.put(k, t = new Tracked(x, y, z));
        t.base = charged;
        if (listed.add(k)) {
            long patch = patchOf(x, z);
            LongArrayList list = byPatch.get(patch);
            if (list == null) byPatch.put(patch, list = new LongArrayList());
            list.add(k);
        }
        t.shape = shapeAt(t);
        return t;
    }

    /** Tests the cell whose origin block is x, y, z; breaks it if it fails, and queues its neighbours. */
    void test(int x, int y, int z, Consumer<Rupture> out) {
        tests++;
        long k = key(x, y, z);
        double xc = x + size / 2.0, zc = z + size / 2.0, elevation = scale.elevationM(y + 0.5);
        if (inBody(xc * metresPerBlock, -zc * metresPerBlock, elevation) || elevation >= ground(xc, zc)) {
            tracked.remove(k); // magma or air: nothing to break; looked at again when a walk finds it rock
            return;
        }
        Tracked t = track(x, y, z, k);
        t.shape = shapeAt(t); // the lap of shapes skips queued cells
        field.at(xc, elevation, zc, sample);
        StressCells.Cell cell = cells.get(x, y, z);
        if (cell != null) {
            cell.offset(scratch);
            sample.stress.add(scratch);
            // stress pending from before (a save, or another instance): it goes on relaxing
            if (cell.relaxing != StressCells.NONE) relaxing.add(k);
        }
        double pore = sample.porePa;
        t.pore = pore;
        effective.set(sample.stress).addIsotropic(pore);
        boolean broken = cell != null && cell.damage > 0;
        // loose ground (velocity strengthening) slips stably, as afterslip; rock past its plastic onset creeps in place.
        // Neither makes a quake or a rupture front
        boolean loose = crust.velocityStrengtheningAt(elevation), hot = !loose && hotAt(x, y, z, elevation), creeps = loose || hot;
        double[] n = new double[3];
        Failure.Mode mode;
        double margin, strike, dip;
        if (broken) {
            strike = cell.strikeRad();
            dip = cell.dipRad();
            normal(strike, dip, n);
            double[] tn = new double[3];
            effective.traction(n, tn);
            t.open = tn[0] * n[0] + tn[1] * n[1] + tn[2] * n[2] > 0;
            if (cell.open != t.open) {
                // a crack that opened or closed: the fluids see it (the groundwater projects it again)
                cell.open = t.open;
                cells.changed(x, y, z);
            }
            if (t.open) {
                // an open crack: no strength left across or along it; more load opens and slides it quasi-statically
                // (no new rupture, no seismic event). The pressure and opening changes of the bodies leave it alone;
                // a moved geometry, a load or the pore pressure test it again, and once it is closed it is a fault again
                t.marginLeft = 0;
                t.base = charged;
                note(t);
                return;
            }
            double[] m = brokenMargin(effective, n);
            margin = m[0];
            mode = m[1] > 0 ? Failure.Mode.TENSILE : Failure.Mode.SHEAR;
            if (mode == Failure.Mode.TENSILE) {
                for (int i = 0; i < 3; i++) n[i] = vectors[6 + i];
                double[] sd = Failure.strikeDip(n);
                strike = sd[0];
                dip = sd[1];
            }
        } else {
            Failure.Result result = Failure.test(sample.stress, pore, tensilePa(xc, zc, elevation), cohesionPa(xc, zc, elevation), friction,
                    sample.awayE, sample.awayN);
            // the conjugate is picked by the rupture front a slip sheds to; a creeping cell sheds nothing, so it slips on the first
            if (!creeps && result.mode() == Failure.Mode.SHEAR && result.fails()) result = slipping(x, y, z, xc, zc, elevation, result);
            margin = result.marginPa();
            mode = result.mode();
            strike = result.strikeRad();
            dip = result.dipRad();
            normal(strike, dip, n);
        }
        // a failed cell slips again once its load passes its friction by the least change that triggers (a stick-slip
        // floor: without it a plane held at its residual by a rising load fails on every change, however small). A creeping
        // cell keeps the same floor: the least change followed, so a rising load does not re-test it on every change
        if (!(margin < (broken ? -TRIGGER_FLOOR_PA : 0))) {
            // below its strength: nothing above it is left to relax
            if (margin >= 0 && cell != null && cell.relaxing != StressCells.NONE) {
                cell.settle();
                cells.stressed(x, y, z);
                relaxing.remove(k);
            }
            t.marginLeft = margin;
            t.base = charged;
            note(t);
            return;
        }
        double r = Math.min(dxM, scale.elevationM(y + 1) - scale.elevationM(y)) / 2;
        double stressDrop, slip, moment, rake;
        double[] t3 = new double[3];
        effective.traction(n, t3);
        double sigma = t3[0] * n[0] + t3[1] * n[1] + t3[2] * n[2];
        if (mode == Failure.Mode.SHEAR) {
            double[] along = new double[3];
            // a quake overshoots to the residual friction; stable sliding stays at the sliding friction itself
            stressDrop = shearDrop(effective, n, drop, along, creeps ? friction : residual);
            if (!(stressDrop > 0)) {
                t.marginLeft = 0;
                t.base = charged;
                note(t);
                return;
            }
            double se = along[0], sn = along[1], su = along[2];
            slip = 16 * stressDrop * r / (7 * Math.PI * shearModulus);
            moment = 16.0 / 7 * stressDrop * r * r * r;
            double ste = Math.cos(strike), stn = -Math.sin(strike);
            // up dip = n × strike
            double ue = -n[2] * stn, un = n[2] * ste, uu = n[0] * stn - n[1] * ste;
            rake = Math.atan2(se * ue + sn * un + su * uu, se * ste + sn * stn);
        } else {
            stressDrop = sigma;
            if (!(stressDrop > 0)) {
                t.marginLeft = 0;
                t.base = charged;
                note(t);
                return;
            }
            drop.ee = -stressDrop * n[0] * n[0];
            drop.nn = -stressDrop * n[1] * n[1];
            drop.uu = -stressDrop * n[2] * n[2];
            drop.en = -stressDrop * n[0] * n[1];
            drop.eu = -stressDrop * n[0] * n[2];
            drop.nu = -stressDrop * n[1] * n[2];
            slip = 8 * (1 - poisson) * stressDrop * r / (3 * Math.PI * shearModulus);
            double l2 = lambda + 2 * shearModulus;
            moment = Math.PI * r * r * slip * Math.sqrt((l2 * l2 + 2 * lambda * lambda) / 2);
            rake = Double.NaN;
        }
        if (cell == null) cell = cells.make(x, y, z);
        if (hot) {
            // creep: the rock does not break; the stress above its strength relaxes in place over its Maxwell time
            if (cell.relaxing != StressCells.CREEP) {
                slips++;
                if (cell.relaxing == StressCells.AFTERSLIP) cell.settle();
                cell.relaxing = StressCells.CREEP;
                cell.relaxedS = clockS;
            }
            effective.principal(values, vectors);
            cell.flowPa = (float) (values[2] - values[0]);
            pend(cell, x, y, z, k);
        } else {
            // a slip already under way is not a new one: only the load added since counts as slip; its plane stays
            boolean going = creeps && cell.relaxing == StressCells.AFTERSLIP;
            double added = going ? Math.max(0, 1 - norm(cell.pending) / Math.max(norm(drop), Double.MIN_NORMAL)) : 1;
            if (!going) {
                if (creeps) slips++;
                else failures++;
                cell.damage = Math.min(255, cell.damage + 1);
                cell.plane(strike, dip, rake);
                cell.open = mode == Failure.Mode.TENSILE;
            }
            if (mode == Failure.Mode.SHEAR) cell.shearSlipM += (float) (added * slip);
            else cell.openingM += (float) (added * slip);
            cells.changed(x, y, z);
            if (creeps) {
                // stable slip: no quake is told; the stress it relaxes goes on to the cells next to it as afterslip, over time
                if (!going) {
                    cell.settle();
                    cell.relaxing = StressCells.AFTERSLIP;
                    cell.startS = cell.relaxedS = clockS;
                }
                pend(cell, x, y, z, k);
            } else {
                // a quake takes the cell's stress down at once: what was pending from creep is gone with it
                if (cell.relaxing != StressCells.NONE) {
                    cell.settle();
                    relaxing.remove(k);
                }
                cell.addOffset(drop, 1);
                cells.stressed(x, y, z);
                shed(x, y, z, xc, zc, elevation, n, strike);
                out.accept(new Rupture((int) Math.floor(xc), y, (int) Math.floor(zc), elevation, mode, strike, dip, rake, stressDrop, slip, moment, r));
            }
        }
        // what is left on its own plane, by friction alone
        effective.add(drop);
        // the next change re-tests it if this is still below zero (another plane, say): one failure per test
        t.marginLeft = brokenMargin(effective, n)[0];
        t.base = charged;
        note(t);
    }

    /**
     * The first unbroken cell along a plane (normal {@code n}, {@code strike}) from the cell at x, y, z,
     * along strike and along dip both ways: their origin blocks into {@code found}, three a cell. Returns
     * how many there are (a way that reaches the air, the bottom of the world or magma has none).
     */
    private int fronts(int x, int y, int z, double xc, double zc, double elevation, double[] n, double strike, int[] found) {
        double ste = Math.cos(strike), stn = -Math.sin(strike);
        double de = n[2] * stn, dn = -n[2] * ste, du = -(n[0] * stn - n[1] * ste); // down dip = −(n × strike)
        double[][] dirs = {{ste, stn, 0}, {-ste, -stn, 0}, {de, dn, du}, {-de, -dn, -du}};
        int count = 0;
        for (double[] d : dirs) {
            double norm = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]);
            double a = d[0] / norm, b = d[1] / norm, c = d[2] / norm;
            int cx = x, cy = y, cz = z;
            double px = xc, pz = zc, pe = elevation;
            boolean hit = false;
            for (int step = 0; step < MAX_FRONT_STEPS; step++) {
                double hx = size * metresPerBlock / 2, hy = (scale.elevationM(cy + 1) - scale.elevationM(cy)) / 2, run = Double.MAX_VALUE;
                if (Math.abs(a) > 1e-9) run = Math.min(run, hx / Math.abs(a));
                if (Math.abs(b) > 1e-9) run = Math.min(run, hx / Math.abs(b));
                if (Math.abs(c) > 1e-9) run = Math.min(run, hy / Math.abs(c));
                run *= 1.000001;
                double bx = px + a * run / metresPerBlock, bz = pz - b * run / metresPerBlock, be = pe + c * run;
                int nx = cellX((int) Math.floor(bx)), nz = cellX((int) Math.floor(bz)), ny = (int) Math.floor(scale.yAtElevation(be));
                if (ny < bottomY) break;
                double ncx = nx + size / 2.0, ncz = nz + size / 2.0, nce = scale.elevationM(ny + 0.5);
                if (nce >= ground(ncx, ncz) || inBody(ncx * metresPerBlock, -ncz * metresPerBlock, nce)) break;
                StressCells.Cell c0 = cells.get(nx, ny, nz);
                if (c0 == null || c0.damage == 0) {
                    cx = nx;
                    cy = ny;
                    cz = nz;
                    hit = true;
                    break;
                }
                cx = nx;
                cy = ny;
                cz = nz;
                px = ncx;
                pz = ncz;
                pe = nce;
            }
            if (!hit) continue;
            found[3 * count] = cx;
            found[3 * count + 1] = cy;
            found[3 * count + 2] = cz;
            count++;
        }
        return count;
    }

    /**
     * Gives the stress a cell relaxed by stable slip ({@code drop}, negated: what the cell took off itself) to the cells next to it
     * along its plane, along strike and along dip both ways, a quarter each, broken or not. A way that
     * reaches the air, the bottom of the world or a body's magma gives its quarter to {@link #notPassed}.
     * The cells are tested once the ruptures under way have run out ({@link #afterslip}).
     */
    private void afterslip(int x, int y, int z, double xc, double zc, double elevation, double[] n, double strike, StressTensor drop) {
        double ste = Math.cos(strike), stn = -Math.sin(strike);
        double de = n[2] * stn, dn = -n[2] * ste, du = -(n[0] * stn - n[1] * ste); // down dip = −(n × strike)
        double kept = 0;
        for (int w = 0; w < 4; w++) {
            double sign = (w & 1) == 0 ? 1 : -1;
            double a = w < 2 ? ste : de, b = w < 2 ? stn : dn, c = w < 2 ? 0 : du;
            double norm = Math.sqrt(a * a + b * b + c * c);
            a *= sign / norm;
            b *= sign / norm;
            c *= sign / norm;
            double hx = size * metresPerBlock / 2, hy = (scale.elevationM(y + 1) - scale.elevationM(y)) / 2, run = Double.MAX_VALUE;
            if (Math.abs(a) > 1e-9) run = Math.min(run, hx / Math.abs(a));
            if (Math.abs(b) > 1e-9) run = Math.min(run, hx / Math.abs(b));
            if (Math.abs(c) > 1e-9) run = Math.min(run, hy / Math.abs(c));
            run *= 1.000001;
            double bx = xc + a * run / metresPerBlock, bz = zc - b * run / metresPerBlock, be = elevation + c * run;
            int nx = cellX((int) Math.floor(bx)), nz = cellX((int) Math.floor(bz)), ny = (int) Math.floor(scale.yAtElevation(be));
            double ncx = nx + size / 2.0, ncz = nz + size / 2.0, nce = scale.elevationM(ny + 0.5);
            if (ny < bottomY || nce >= ground(ncx, ncz) || inBody(ncx * metresPerBlock, -ncz * metresPerBlock, nce)
                    || nx == x && ny == y && nz == z) {
                kept += 0.25;
                continue;
            }
            cells.make(nx, ny, nz).addOffset(drop, -0.25);
            long k = key(nx, ny, nz);
            track(nx, ny, nz, k);
            afterslip.add(k);
        }
        notPassed.ee += drop.ee * kept;
        notPassed.nn += drop.nn * kept;
        notPassed.uu += drop.uu * kept;
        notPassed.en += drop.en * kept;
        notPassed.eu += drop.eu * kept;
        notPassed.nu += drop.nu * kept;
    }

    /**
     * The stress a cell has to give up now ({@link #drop}) becomes its pending stress, in place of what
     * was pending: the cell's stress as tested holds what was given up so far, so the new drop is what
     * is left of the old one and the new load. It is relaxed as far as the clock has come.
     */
    private void pend(StressCells.Cell cell, int x, int y, int z, long k) {
        cell.pending[0] = (float) drop.ee;
        cell.pending[1] = (float) drop.nn;
        cell.pending[2] = (float) drop.uu;
        cell.pending[3] = (float) drop.en;
        cell.pending[4] = (float) drop.eu;
        cell.pending[5] = (float) drop.nu;
        cells.stressed(x, y, z);
        if (relax(x, y, z, cell)) relaxing.remove(k);
        else relaxing.add(k);
    }

    /** Frobenius norm of a tensor stored as six components (ee, nn, uu, en, eu, nu). */
    private static double norm(float[] t) {
        double a = t[0], b = t[1], c = t[2];
        return Math.sqrt(a * a + b * b + c * c + 2 * ((double) t[3] * t[3] + (double) t[4] * t[4] + (double) t[5] * t[5]));
    }

    private static double norm(StressTensor t) {
        return Math.sqrt(t.ee * t.ee + t.nn * t.nn + t.uu * t.uu + 2 * (t.en * t.en + t.eu * t.eu + t.nu * t.nu));
    }

    /** Relaxes the cells with stress pending, each in turn, while the budget lasts; one lap at most. */
    private void relaxing(StepBudget budget) {
        for (int i = relaxing.size(); i > 0 && !relaxing.isEmpty() && !budget.spent(); i--) {
            long k = relaxing.removeFirstLong();
            int x = Keys.sectionX(k) + originX, y = Keys.sectionY(k), z = Keys.sectionZ(k) + originZ;
            StressCells.Cell c = cells.get(x, y, z);
            budget.work(8);
            if (c == null || relax(x, y, z, c)) continue;
            relaxing.add(k);
        }
    }

    /**
     * Gives up the part of a cell's pending stress that is due by the clock, and returns whether
     * nothing is left. Without a clock (+∞) all of it.
     *
     * <ul>
     *   <li>Afterslip of loose ground: the share given up by an age t since the slip follows the
     *   logarithmic course of afterslip, ln(1 + t/t_c) over its value at {@link #AFTERSLIP_S}
     *   ({@link #afterslipShare}). The cell gives it up and passes it on to its neighbours along its
     *   plane ({@link #afterslip}).</li>
     *   <li>Creep of hot rock: the pending stress decays over the Maxwell time of the rock at its
     *   temperature and flow stress ({@link #maxwellS}); what it gives up is dissipated in place, to
     *   {@link #notPassed}, and passed to nobody.</li>
     * </ul>
     */
    private boolean relax(int x, int y, int z, StressCells.Cell c) {
        if (c.relaxing == StressCells.NONE) return true;
        double now = clockS;
        if (now != now) return false; // the clock has not started
        double share;
        if (now == Double.POSITIVE_INFINITY) share = 1;
        else if (c.relaxing == StressCells.CREEP) {
            double dt = now - c.relaxedS;
            if (!(dt > 0)) return false;
            double tau = maxwellS(c.flowPa, heat.temperatureC(x, y, z), 2 * shearModulus * (1 + poisson));
            share = tau > 0 ? -Math.expm1(-dt / tau) : 0;
        } else {
            double before = afterslipShare(c.relaxedS - c.startS), after = afterslipShare(now - c.startS);
            share = before >= 1 ? 1 : Math.max(0, (after - before) / (1 - before));
        }
        c.relaxedS = now;
        if (share >= 1) share = 1;
        if (!(share > 0)) return false;
        given.ee = share * c.pending[0];
        given.nn = share * c.pending[1];
        given.uu = share * c.pending[2];
        given.en = share * c.pending[3];
        given.eu = share * c.pending[4];
        given.nu = share * c.pending[5];
        c.addOffset(given, 1);
        cells.stressed(x, y, z);
        if (c.relaxing == StressCells.CREEP) {
            notPassed.ee += given.ee;
            notPassed.nn += given.nn;
            notPassed.uu += given.uu;
            notPassed.en += given.en;
            notPassed.eu += given.eu;
            notPassed.nu += given.nu;
        } else {
            double strike = c.strikeRad(), dip = c.dipRad();
            normal(strike, dip, relaxNormal);
            afterslip(x, y, z, x + size / 2.0, z + size / 2.0, scale.elevationM(y + 0.5), relaxNormal, strike, given);
        }
        if (share >= 1) {
            c.settle();
            return true;
        }
        for (int i = 0; i < 6; i++) c.pending[i] *= (float) (1 - share);
        return false;
    }

    /** Half the first year's afterslip comes in the first fortnight (Marone 1998, fig. 13). */
    static final double FORTNIGHT_S = 14 * 86400.0;
    /**
     * Age at which a slip's afterslip is taken to be over (s): one year. Flagged: Marone (1998) shows the
     * first year's afterslip, and records whose afterslip goes on past it; the year is where the record
     * the time course is read from ends.
     */
    static final double AFTERSLIP_S = 365.25 * 86400;
    /**
     * Time constant t_c of the logarithmic course u ∝ ln(1 + t/t_c) (Marone et al. 1991, as Marone 1998,
     * fig. 16: u_p = α ln(βt/α + 1), t_c = α/β), set so that half the first year's afterslip comes in the
     * first fortnight: (1 + f/t_c)² = 1 + Y/t_c gives t_c = f²/(Y − 2f), about 0.58 days.
     */
    static final double AFTERSLIP_TC_S = FORTNIGHT_S * FORTNIGHT_S / (AFTERSLIP_S - 2 * FORTNIGHT_S);

    /** Share of a slip's afterslip done by the age {@code ageS} (s) since it began: 0 to 1. */
    static double afterslipShare(double ageS) {
        if (!(ageS > 0)) return 0;
        if (ageS >= AFTERSLIP_S) return 1;
        return Math.log1p(ageS / AFTERSLIP_TC_S) / Math.log1p(AFTERSLIP_S / AFTERSLIP_TC_S);
    }

    /**
     * Power-law creep of wet Westerly granite (0.1 wt% water), Hansen &amp; Carter 1983 as Jellinek &amp;
     * DePaolo (2003, eq. 19) use it for magma-chamber wall rock: dε/dt = A exp(−G/RT) σ^n, A in MPa^−n s^−1,
     * G the activation energy (J/mol). Measured at 546–740 °C.
     */
    static final double CREEP_A = 2e-4, CREEP_ACTIVATION = 141e3, CREEP_N = 1.9, GAS_CONSTANT = 8.314;

    /**
     * Maxwell time of hot rock (s), t = η/E (Jellinek &amp; DePaolo 2003, eq. 12), with the effective
     * viscosity of the power law at the rock's flow stress, η = σ/(3 dε/dt) ({@link #CREEP_A}). +∞ where
     * there is no stress or no temperature. Flagged: the granite law is used for every rock past its
     * onset, and below the 546 °C it was measured at; the flow stress is the differential stress the cell
     * had when it was last tested.
     */
    static double maxwellS(double flowPa, double temperatureC, double youngPa) {
        return creepViscosityPaS(flowPa, temperatureC) / youngPa;
    }

    /**
     * Effective viscosity (Pa s) of hot rock at the flow stress {@code flowPa} and the temperature
     * {@code temperatureC}: η = σ/(3 dε/dt) with the granite law ({@link #CREEP_A}; Jellinek &amp; DePaolo
     * 2003, p. 370). +∞ where there is no stress or no temperature.
     */
    public static double creepViscosityPaS(double flowPa, double temperatureC) {
        if (!(flowPa > 0) || temperatureC != temperatureC) return Double.POSITIVE_INFINITY;
        double rate = CREEP_A * Math.exp(-CREEP_ACTIVATION / (GAS_CONSTANT * (temperatureC + 273.15))) * Math.pow(flowPa / 1e6, CREEP_N);
        return flowPa / (3 * rate);
    }

    /** Most cells a shed load crosses to reach unbroken rock (a guard; reached, the share is lost like one shed into the air). */
    static final int MAX_FRONT_STEPS = 256;

    /**
     * Gives the stress a failed cell shed ({@link #drop}, negated) along its plane, along strike and
     * along dip both ways, to the first unbroken cell that way: the edge of the broken patch, where a
     * rupture front concentrates its load. Each gets the share the slipped patch puts on it at its
     * distance ({@link #transfer}). A cell that already failed takes none. A way that reaches the air,
     * the bottom of the world or a body's magma (which carries no shear) gives nothing.
     */
    private void shed(int x, int y, int z, double xc, double zc, double elevation, double[] n, double strike) {
        int[] found = new int[12];
        int count = fronts(x, y, z, xc, zc, elevation, n, strike, found);
        // each way gets what the slipped patch puts on that cell; two ways that end on the same cell give it both
        double r = Math.min(dxM, scale.elevationM(y + 1) - scale.elevationM(y)) / 2, given = 0;
        for (int i = 0; i < count; i++) {
            int nx = found[3 * i], ny = found[3 * i + 1], nz = found[3 * i + 2];
            double rho = Math.hypot(Math.hypot((nx + size / 2.0 - xc) * metresPerBlock, (nz + size / 2.0 - zc) * metresPerBlock),
                    scale.elevationM(ny + 0.5) - elevation);
            double share = transfer(r / Math.max(rho, 2 * r));
            given += share;
            StressCells.Cell c = cells.make(nx, ny, nz);
            c.addOffset(drop, -share);
            long k = key(nx, ny, nz);
            track(nx, ny, nz, k);
            enqueue(k);
        }
        double kept = 1 - given;
        notPassed.ee += drop.ee * kept;
        notPassed.nn += drop.nn * kept;
        notPassed.uu += drop.uu * kept;
        notPassed.en += drop.en * kept;
        notPassed.eu += drop.eu * kept;
        notPassed.nu += drop.nu * kept;
    }

    /**
     * Of a shear failure's two conjugate planes, the one that slips: Mohr–Coulomb gives both the same
     * margin, so the cascade decides. Each plane's slip sheds its drop to the cells at the front of the
     * broken patch along it ({@link #fronts}, {@link #transfer}), as {@link #shed} would. The plane that
     * slips is the one whose shed leaves a front cell with the lower margin: the rupture runs on where
     * the next cell fails first. Equal: the larger summed drop of the front cells' margins (the Coulomb
     * stress change the slip puts on them). Still equal, which takes a load mirror-symmetric about the
     * cell: the steeper plane, the one {@link Failure} gives first (flagged; the two outcomes are mirror
     * images). Each front cell sampled is a test's work on the budget.
     */
    private Failure.Result slipping(int x, int y, int z, double xc, double zc, double elevation, Failure.Result r) {
        Failure.Result other = r.conjugate();
        double[] a = frontMargin(x, y, z, xc, zc, elevation, r), b = frontMargin(x, y, z, xc, zc, elevation, other);
        if (a[0] != b[0]) return a[0] < b[0] ? r : other;
        if (a[1] != b[1]) return a[1] > b[1] ? r : other;
        return r;
    }

    private final StressField.Sample probe = new StressField.Sample();
    private final StressTensor probeDrop = new StressTensor(), probeStress = new StressTensor(), probeOffset = new StressTensor();
    private final double[] probeValues = new double[3], probeVectors = new double[9];

    /**
     * For a slip on the plane of {@code r}: [the least margin of the front cells after its shed, the
     * summed drop of their margins]. [+∞, −∞] where it cannot slip or sheds to no cell.
     */
    private double[] frontMargin(int x, int y, int z, double xc, double zc, double elevation, Failure.Result r) {
        double[] n = new double[3];
        normal(r.strikeRad(), r.dipRad(), n);
        if (!(shearDrop(effective, n, probeDrop, new double[3]) > 0)) return new double[] {Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY};
        int[] found = new int[12];
        int count = fronts(x, y, z, xc, zc, elevation, n, r.strikeRad(), found);
        double radius = Math.min(dxM, scale.elevationM(y + 1) - scale.elevationM(y)) / 2, least = Double.POSITIVE_INFINITY, fall = 0;
        if (count == 0) fall = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < count; i++) {
            int nx = found[3 * i], ny = found[3 * i + 1], nz = found[3 * i + 2];
            boolean seen = false;
            for (int j = 0; j < i; j++) seen |= found[3 * j] == nx && found[3 * j + 1] == ny && found[3 * j + 2] == nz;
            if (seen) continue;
            double ncx = nx + size / 2.0, ncz = nz + size / 2.0, nce = scale.elevationM(ny + 0.5);
            double rho = Math.hypot(Math.hypot((ncx - xc) * metresPerBlock, (ncz - zc) * metresPerBlock), nce - elevation);
            // two ways that end on the same cell give it both shares, as the shed does
            double share = 0;
            for (int j = i; j < count; j++)
                if (found[3 * j] == nx && found[3 * j + 1] == ny && found[3 * j + 2] == nz) share += transfer(radius / Math.max(rho, 2 * radius));
            field.at(ncx, nce, ncz, probe);
            probeStress.set(probe.stress);
            StressCells.Cell c = cells.get(nx, ny, nz);
            if (c != null) {
                c.offset(probeOffset);
                probeStress.add(probeOffset);
            }
            double tensile = tensilePa(ncx, ncz, nce), cohesion = cohesionPa(ncx, ncz, nce);
            double before = Failure.margin(probeStress, probe.porePa, tensile, cohesion, friction, probeValues, probeVectors);
            probeStress.ee -= share * probeDrop.ee;
            probeStress.nn -= share * probeDrop.nn;
            probeStress.uu -= share * probeDrop.uu;
            probeStress.en -= share * probeDrop.en;
            probeStress.eu -= share * probeDrop.eu;
            probeStress.nu -= share * probeDrop.nu;
            double after = Failure.margin(probeStress, probe.porePa, tensile, cohesion, friction, probeValues, probeVectors);
            least = Math.min(least, after);
            fall += before - after;
            budget.work(32);
        }
        return new double[] {least, fall};
    }

    /**
     * The shear stress a slip on the plane of normal {@code n} drops under {@code eff}, τ − μ_r σ_n'
     * (Pa, at most 0 where none), the tensor it takes off the cell into {@code drop}, and the unit
     * direction of the shear traction into {@code along}.
     */
    private double shearDrop(StressTensor eff, double[] n, StressTensor drop, double[] along) {
        return shearDrop(eff, n, drop, along, residual);
    }

    /** As {@link #shearDrop(StressTensor, double[], StressTensor, double[])}, down to the friction {@code mu}: τ − μ σ_n'. */
    private double shearDrop(StressTensor eff, double[] n, StressTensor drop, double[] along, double mu) {
        double[] t3 = new double[3];
        eff.traction(n, t3);
        double sigma = t3[0] * n[0] + t3[1] * n[1] + t3[2] * n[2];
        double se = t3[0] - sigma * n[0], sn = t3[1] - sigma * n[1], su = t3[2] - sigma * n[2], tau = Math.sqrt(se * se + sn * sn + su * su);
        double stressDrop = tau - mu * Math.max(0, -sigma);
        if (!(stressDrop > 0) || tau == 0) return 0;
        se /= tau;
        sn /= tau;
        su /= tau;
        along[0] = se;
        along[1] = sn;
        along[2] = su;
        drop.ee = -2 * stressDrop * n[0] * se;
        drop.nn = -2 * stressDrop * n[1] * sn;
        drop.uu = -2 * stressDrop * n[2] * su;
        drop.en = -stressDrop * (n[0] * sn + n[1] * se);
        drop.eu = -stressDrop * (n[0] * su + n[2] * se);
        drop.nu = -stressDrop * (n[1] * su + n[2] * sn);
        return stressDrop;
    }

    /**
     * Share of a patch's stress drop it puts on the plane outside it at distance ρ from its centre, for
     * q = r/ρ &lt; 1: (2/π)[q/√(1 − q²) − arcsin q], Sneddon's (1946) penny-shaped crack (exact for an
     * opening crack; for a shear crack the Poisson factor differs, of order one: flagged). 3.4 % at the
     * next cell (ρ = 2r).
     */
    static double transfer(double q) {
        return 2 / Math.PI * (q / Math.sqrt(1 - q * q) - Math.asin(q));
    }

    /** Whether a point (e, n in m; elevation) is in a body's magma: inside a reservoir, or in the cells a sheet passes through. */
    private boolean inBody(double e, double n, double elevationM) {
        double h = halfCell();
        for (Body b : bodies) {
            if (b instanceof Sphere s) {
                double r = Math.hypot(Math.hypot(e - s.x * metresPerBlock, n + s.z * metresPerBlock), elevationM - s.elevationM);
                if (r < s.radiusM) return true;
            } else if (distance((Sheet) b, e, n, elevationM) < h) {
                return true;
            }
        }
        return false;
    }

    /** Upward unit normal of a plane (east, north, up) from its strike and dip, as {@link Failure} gives them. */
    static void normal(double strikeRad, double dipRad, double[] n) {
        double se = Math.cos(strikeRad), sn = -Math.sin(strikeRad), s = Math.sin(dipRad);
        // the plane dips to the right of its strike: (sn, −se)
        n[0] = s * sn;
        n[1] = -s * se;
        n[2] = Math.cos(dipRad);
    }

    /**
     * Margin of a failed cell (Pa): friction alone on its plane, μ σ_n' − τ, or the tension across the
     * plane of σ_3 (no tensile strength left). [margin, 1 when the tension is the nearer, else 0].
     */
    private double[] brokenMargin(StressTensor eff, double[] n) {
        double[] t3 = new double[3];
        eff.traction(n, t3);
        double sigma = t3[0] * n[0] + t3[1] * n[1] + t3[2] * n[2];
        double se = t3[0] - sigma * n[0], sn = t3[1] - sigma * n[1], su = t3[2] - sigma * n[2];
        double shear = friction * -sigma - Math.sqrt(se * se + sn * sn + su * su);
        eff.principal(values, vectors);
        Failure.resolveTies(values, vectors, sample.awayE, sample.awayN);
        double tensile = -values[2];
        return tensile < shear ? new double[] {tensile, 1} : new double[] {shear, 0};
    }
}
