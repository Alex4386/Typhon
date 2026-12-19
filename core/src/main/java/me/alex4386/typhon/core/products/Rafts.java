package me.alex4386.typhon.core.products;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Floatation;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Pumice rafts of a world (products plan P15c): clasts that land in water and float, drifting until their trapped gas has
 * diffused out and they sink, or until they drift ashore ({@link Floatation}, Fauria et al. 2017).
 *
 * <ul>
 * <li>Sources hand their clasts here first ({@link #offer}): tephra landing in water (cold), density currents entering water
 * and bombs landing in it (at their temperature), the submarine fountain's clasts (at the mixed jet's). What floats at its
 * initial gas saturation (eq. 15) becomes a parcel; the rest is the source's to book on the floor, as before.</li>
 * <li>A parcel: its position, its mass per size class (one φ wide, 1 m to 4 µm), its clasts' porosity, glass density and
 * silica, each class's initial gas saturation, and its time afloat.</li>
 * <li>Sinking: each class sinks over its size bin as its gas diffuses out (eq. 6: a 1 cm clast in days to months); what
 * sinks is booked as {@code PUMICE} on the floor under the parcel, under water.</li>
 * <li>Drift: {@link #WIND_SHARE} of the wind 10 m over the water. The world's water does not flow: vanilla seas and rivers
 * are source blocks. It is walked a block at a time within the step's budget; what is left is walked in the next steps.</li>
 * <li>Shore: water is where the world reads hold water, else where an observation saw it, else where the terrain lies below
 * sea level ({@link World#water}). A parcel that drifts onto a column with no water strands there: what is left of it is
 * booked as {@code PUMICE} on that column, dry. No loaded chunk is needed.</li>
 * <li>Coalescing: parcels whose squares touch or overlap merge by mass, as real rafts coalesce, whatever vent or
 * volcano they came from; only parcels of one scale merge (a block is another length at another). A parcel's square is its
 * bulk volume afloat over {@link #THICKNESS_M}. Nothing else bounds the count: the world's water area does. The wind moves
 * all parcels under it alike, so only its changes over distance spread them; no eddies are simulated.</li>
 * <li>Memory: past {@link #MAX_PARCELS} parcels a new one that touches none merges into the nearest of its scale, and a
 * warning is logged. A last resort that a world should never reach.</li>
 * </ul>
 *
 * <p>Books (kg): floated = afloat + sunk + stranded.
 *
 * <p>Used on the world's thread only.
 */
public final class Rafts {
    /** What the rafts read of the world. */
    public interface World {
        double clockS();

        /** Whether water stands on a column: the world reads where they hold it, else what was observed, else the terrain below sea level. */
        boolean water(int x, int z);

        /** The floor of a column a deposit books on: the world reads' where they hold it, else the terrain's (G5). */
        int floorY(int x, int z);

        /** The water's temperature at a column (°C). */
        double waterC(int x, int z);

        /** The wind 10 m over the water at a column (m/s) into {@code out}: towards +x, towards +z. */
        void wind(int x, int z, double[] out);

        /** Logs a warning for the server's operator. */
        default void warn(String message) {
            System.getLogger("Typhon").log(System.Logger.Level.WARNING, message);
        }
    }

    /**
     * Share of the wind 10 m over the water a raft drifts with: an estimate, flagged <b>verify</b> (Bryan et al. 2004 give the
     * method of the Tonga raft's trajectories, not read). Checks: the wind and waves added about 0.12 m/s to a 0.11 m/s current
     * under the trade winds (Bryan et al. 2012, read); rafts drift at 0.02–0.28 m/s (Jutzeler et al. 2014, read).
     */
    public static final double WIND_SHARE = 0.02;
    /**
     * Thickness of a raft (m): its square's area is the bulk volume afloat over it, and parcels whose squares touch merge.
     * Jutzeler et al. 2014 (Methods, read): the thickest part of the Havre raft averaged 50 cm three weeks on, its edge
     * 10–20 cm, and at least 50–70 cm a day after the eruption. Flag: one thickness for every raft, as no spreading is
     * simulated.
     */
    public static final double THICKNESS_M = 0.5;
    /**
     * Most parcels a world keeps (a memory bound, flag): about a kilobyte each in memory and a few hundred bytes in the save.
     * Parcels that touch merge, so the water's area bounds the count; this is a last resort that logs a warning when reached.
     */
    public static final int MAX_PARCELS = 16_384;
    /** Side of the index's cells (blocks): a parcel whose half side is at most this is filed by its middle's cell, a wider one apart. */
    public static final int GRID = 16;
    /** Index entries looked at per work unit: a look is a few tens of ns, a unit about a microsecond. */
    public static final int LOOKS_PER_UNIT = 16;
    /** φ of the coarsest class (1 m) and the number of classes, one φ wide, to φ 8 (4 µm). */
    public static final int PHI_MIN = -10, CLASSES = 19;
    /** Share of a deposit's volume the clasts fill: the tephra's ({@link AshDeposits#PACKING}). */
    static final double PACKING = AshDeposits.PACKING;

    /** The class of a clast diameter (m). */
    public static int classOf(double diameterM) {
        double phi = -Math.log(Math.max(diameterM, 1e-9) * 1e3) / Math.log(2);
        return (int) Math.clamp(Math.round(phi) - PHI_MIN, 0, CLASSES - 1);
    }

    /** A class's middle diameter (m). */
    public static double diameterM(int cls) {
        return 1e-3 * Math.pow(2, -(PHI_MIN + cls));
    }

    /** One drifting parcel. */
    public static final class Parcel {
        public final long uid;
        public final String vent;
        /** Position (block coordinates), metres per block, time afloat and when it was last stepped (s). */
        double x, z, metresPerBlock, ageS, lastS;
        /** Drift still to be walked (blocks): what a step's budget did not reach. */
        double driftX, driftZ;
        /** Its clasts' porosity, glass density (kg/m³) and silica (wt%). */
        double porosity, glassDensity, silica;
        /** Per class: mass afloat, the mass its sinking is reckoned from, initial gas saturation; the middle size's time afloat (derived). */
        final double[] kg = new double[CLASSES], fromKg = new double[CLASSES], xi = new double[CLASSES], floatS = new double[CLASSES];
        /** Half its square's side (blocks), from {@link #resize}. */
        double half;
        /** Where it is filed: its index in the list, its cell of the index (or {@link #WIDE}, {@link #NOWHERE}). */
        int index = -1;
        long bucket = NOWHERE;
        boolean alive;
        /** The save whose copy still lacks it ({@link #beginSave}); 0: none. */
        long unsaved;

        Parcel(long uid, String vent) {
            this.uid = uid;
            this.vent = vent;
        }

        public double x() {
            return x;
        }

        public double z() {
            return z;
        }

        public double ageS() {
            return ageS;
        }

        public double porosity() {
            return porosity;
        }

        public double kg(int cls) {
            return kg[cls];
        }

        /** Half its square's side (blocks). */
        public double half() {
            return half;
        }

        public double totalKg() {
            double s = 0;
            for (double k : kg) s += k;
            return s;
        }

        /** The clasts' density (kg/m³), dry. */
        double clastDensity() {
            return (1 - porosity) * glassDensity;
        }

        /** Sets {@link #half} from the bulk volume afloat over {@link #THICKNESS_M}, at its scale. */
        void resize() {
            double volume = totalKg() / (clastDensity() * PACKING);
            half = Math.sqrt(Math.max(0, volume) / THICKNESS_M) / metresPerBlock / 2;
        }

        void refloat(int cls) {
            floatS[cls] = Floatation.floatSeconds(diameterM(cls), porosity, glassDensity, xi[cls], Floatation.WATER_DENSITY);
        }

        /** Sets each class's reckoning so that what is afloat stays afloat at the present age and float times. */
        void rebase() {
            for (int c = 0; c < CLASSES; c++) {
                if (!(kg[c] > 0)) {
                    kg[c] = fromKg[c] = xi[c] = floatS[c] = 0;
                    continue;
                }
                refloat(c);
                double left = 1 - Floatation.sunkShare(ageS, floatS[c]);
                fromKg[c] = left > 0 ? kg[c] / left : kg[c];
            }
        }
    }

    /** A parcel's {@link Parcel#bucket}: filed apart as wider than the index's cells; not filed. */
    static final long WIDE = Long.MIN_VALUE, NOWHERE = Long.MAX_VALUE;

    private final DepositLedger ledger;
    private final World world;
    private final List<Parcel> parcels = new ArrayList<>();
    /** The index: parcels by their middle's {@link #GRID} cell, and the wider ones apart. */
    private final Long2ObjectOpenHashMap<ArrayList<Parcel>> grid = new Long2ObjectOpenHashMap<>();
    private final ArrayList<Parcel> wide = new ArrayList<>();
    /** Cell lists emptied, kept to be used again. */
    private final ArrayList<ArrayList<Parcel>> spare = new ArrayList<>();
    private int cursor;
    private final double[] wind = new double[2];
    /** Told of each parcel that goes (sunk, stranded, merged into another, cleared by a load); null: no one. */
    private Consumer<Parcel> gone;
    private boolean warned;
    /** Index entries looked at since the last step's or offer's count ({@link #touching}, {@link #nearestAlike}). */
    private long looked;
    /** The save under way: its number, the parcels as they were when it began, how far it got, what it wrote; null when none. */
    private long saveNumber;
    private ArrayList<Parcel> saving;
    private int savingAt;
    private JsonArray saved;
    /** Work units of writing one parcel's tree: a few tens of elements, a few microseconds. */
    static final int SAVE_UNITS = 4;

    /** Books since this was made (kg): handed to rafts, sunk to the floor, stranded ashore. */
    public double floatedKg, sunkKg, strandedKg;
    /** Merges of touching parcels, and of new parcels past {@link #MAX_PARCELS}, since this was made. */
    public long merged, capped;

    public Rafts(DepositLedger ledger, World world) {
        this.ledger = ledger;
        this.world = world;
    }

    /** Sets who is told of each parcel that goes (the display). */
    public void onGone(Consumer<Parcel> gone) {
        this.gone = gone;
    }

    // ---- what the sources hand over ----

    /** Whether a clast of these densities floats once in water at {@code clastC} over the water at a column (eq. 13 and 15). */
    public boolean floats(int x, int z, double clastDensity, double glassDensity, double clastC) {
        double glass = glassDensity > 0 ? glassDensity : Floatation.GLASS_DENSITY;
        double porosity = Floatation.porosity(clastDensity, glass);
        return Floatation.floats(porosity, glass, Floatation.initialSaturation(clastC, world.waterC(x, z)), Floatation.WATER_DENSITY);
    }

    /**
     * Clasts that entered the water at a column: taken as a parcel where they float (eq. 15 at their initial gas saturation,
     * eq. 13 for hot clasts), else left to the source. A parcel they touch takes them in.
     *
     * @param x,z where they entered (block coordinates)
     * @param diameterM their size (the class's middle)
     * @param clastDensity their bulk density (kg/m³), dry
     * @param glassDensity their glass's (kg/m³); 0 or NaN where not known ({@link Floatation#GLASS_DENSITY})
     * @param clastC their temperature as they enter the water; NaN or at most the water's: cold
     * @param budget charged with the index work of finding the parcel they join, and of the parcels that then merge
     * @return the kg taken: all or nothing
     */
    public double offer(long uid, String vent, double x, double z, double diameterM, double kg, double clastDensity, double glassDensity, double clastC,
                        double silica, double metresPerBlock, StepBudget budget) {
        if (!(kg > 0) || !(metresPerBlock > 0)) return 0;
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        double glass = glassDensity > 0 ? glassDensity : Floatation.GLASS_DENSITY;
        double porosity = Floatation.porosity(clastDensity, glass);
        double xi = Floatation.initialSaturation(clastC, world.waterC(bx, bz));
        if (!Floatation.floats(porosity, glass, xi, Floatation.WATER_DENSITY)) return 0;
        Parcel p = new Parcel(uid, vent);
        p.x = x;
        p.z = z;
        p.metresPerBlock = metresPerBlock;
        p.lastS = world.clockS();
        p.porosity = porosity;
        p.glassDensity = glass;
        p.silica = silica;
        int c = classOf(diameterM);
        p.kg[c] = kg;
        p.xi[c] = xi;
        p.rebase();
        p.resize();
        floatedKg += kg;
        looked = 0;
        place(p);
        budget.work(1 + units(looked));
        looked = 0;
        return kg;
    }

    /** As {@link #offer(long, String, double, double, double, double, double, double, double, double, double, StepBudget)}, its work not charged. */
    public double offer(long uid, String vent, double x, double z, double diameterM, double kg, double clastDensity, double glassDensity, double clastC,
                        double silica, double metresPerBlock) {
        return offer(uid, vent, x, z, diameterM, kg, clastDensity, glassDensity, clastC, silica, metresPerBlock, StepBudget.unlimited());
    }

    /** Puts a new parcel in: into the nearest parcel it touches, else its own, else (past {@link #MAX_PARCELS}) into the nearest of its scale. */
    private void place(Parcel p) {
        Parcel there = touching(p);
        if (there != null) {
            merge(there, p);
            merged++;
            settle(there);
            return;
        }
        if (parcels.size() >= MAX_PARCELS) {
            Parcel near = nearestAlike(p);
            if (near != null) {
                if (!warned) {
                    warned = true;
                    world.warn("Typhon: this world holds " + parcels.size() + " pumice raft parcels, the most it keeps in memory; new ones now merge"
                            + " into the nearest raft even where they do not touch it. Merging, never dropping: the pumice is all kept.");
                }
                merge(near, p);
                capped++;
                settle(near);
                return;
            }
        }
        add(p);
    }

    /** The nearest parcel of {@code p}'s scale, not {@code p}, by a walk over every parcel: only past {@link #MAX_PARCELS}. */
    private Parcel nearestAlike(Parcel p) {
        Parcel best = null;
        double bestD = Double.POSITIVE_INFINITY;
        for (int i = 0; i < parcels.size(); i++) {
            Parcel q = parcels.get(i);
            looked++;
            if (q == p || q.metresPerBlock != p.metresPerBlock) continue;
            double d = (q.x - p.x) * (q.x - p.x) + (q.z - p.z) * (q.z - p.z);
            if (d < bestD) {
                bestD = d;
                best = q;
            }
        }
        return best;
    }

    /**
     * Merges {@code b} into {@code a} by mass afloat: position, porosity, glass density, silica and time afloat by the
     * parcels' masses, each class's gas saturation by the class's (flag: one age and one clast for the merged parcel).
     * {@code a} keeps its vent's name; {@code b}, where it was filed, goes.
     *
     * <p>When it was last stepped goes by mass too, so neither parcel's time still to be stepped is lost: the mass-weighted age
     * at any later time is the parcels' own, and under one wind the merged parcel drifts to where their centre of mass would.
     */
    private void merge(Parcel a, Parcel b) {
        keep(a);
        keep(b);
        if (b.alive) drop(b);
        mix(a, b);
        a.resize();
        if (a.alive) file(a);
    }

    /** The mass-weighted mix of {@link #merge}, on the parcels alone. */
    static void mix(Parcel a, Parcel b) {
        double ma = a.totalKg(), mb = b.totalKg(), m = ma + mb;
        if (!(mb > 0)) return;
        double fa = m > 0 ? ma / m : 0, fb = 1 - fa;
        a.x = fa * a.x + fb * b.x;
        a.z = fa * a.z + fb * b.z;
        a.porosity = fa * a.porosity + fb * b.porosity;
        a.glassDensity = fa * a.glassDensity + fb * b.glassDensity;
        a.silica = fa * a.silica + fb * b.silica;
        a.ageS = fa * a.ageS + fb * b.ageS;
        a.lastS = Math.min(Math.max(a.lastS, b.lastS), fa * a.lastS + fb * b.lastS);
        a.metresPerBlock = fa * a.metresPerBlock + fb * b.metresPerBlock;
        a.driftX = fa * a.driftX + fb * b.driftX;
        a.driftZ = fa * a.driftZ + fb * b.driftZ;
        for (int c = 0; c < CLASSES; c++) {
            double k = a.kg[c] + b.kg[c];
            if (!(k > 0)) continue;
            a.xi[c] = (a.kg[c] * a.xi[c] + b.kg[c] * b.xi[c]) / k;
            a.kg[c] = k;
        }
        a.rebase();
    }

    /**
     * A parcel grew or moved: while it touches another, the lighter merges into the heavier (ties: into {@code p}). Returns
     * the parcel that is left.
     */
    private Parcel settle(Parcel p) {
        Parcel q;
        while ((q = touching(p)) != null) {
            merged++;
            if (q.totalKg() > p.totalKg()) {
                merge(q, p);
                p = q;
            } else merge(p, q);
        }
        return p;
    }

    // ---- the index ----

    private static long cellKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xffffffffL);
    }

    private static int cellOf(double v) {
        return Math.floorDiv((int) Math.floor(v), GRID);
    }

    /** Whether two parcels' squares touch or overlap, of one scale (a block is another length at another). */
    private static boolean touch(Parcel p, Parcel q) {
        if (q == p || q.metresPerBlock != p.metresPerBlock) return false;
        double reach = p.half + q.half;
        return reach > 0 && Math.abs(q.x - p.x) <= reach && Math.abs(q.z - p.z) <= reach;
    }

    /** The parcel nearest to {@code p} whose square touches its own, or null. */
    private Parcel touching(Parcel p) {
        Parcel best = null;
        double bestD = Double.POSITIVE_INFINITY;
        for (int i = 0; i < wide.size(); i++) {
            Parcel q = wide.get(i);
            looked++;
            if (!touch(p, q)) continue;
            double d = (q.x - p.x) * (q.x - p.x) + (q.z - p.z) * (q.z - p.z);
            if (d < bestD) {
                bestD = d;
                best = q;
            }
        }
        // a filed parcel's half is at most GRID: its middle lies within p's half and GRID of p's middle
        double reach = p.half + GRID;
        int x0 = cellOf(p.x - reach), x1 = cellOf(p.x + reach), z0 = cellOf(p.z - reach), z1 = cellOf(p.z + reach);
        long cells = (long) (x1 - x0 + 1) * (z1 - z0 + 1);
        if (cells > parcels.size()) {
            for (int i = 0; i < parcels.size(); i++) {
                Parcel q = parcels.get(i);
                looked++;
                if (q.bucket == WIDE || !touch(p, q)) continue;
                double d = (q.x - p.x) * (q.x - p.x) + (q.z - p.z) * (q.z - p.z);
                if (d < bestD) {
                    bestD = d;
                    best = q;
                }
            }
            return best;
        }
        for (int cx = x0; cx <= x1; cx++)
            for (int cz = z0; cz <= z1; cz++) {
                looked++;
                ArrayList<Parcel> in = grid.get(cellKey(cx, cz));
                if (in == null) continue;
                for (int i = 0; i < in.size(); i++) {
                    Parcel q = in.get(i);
                    looked++;
                    if (!touch(p, q)) continue;
                    double d = (q.x - p.x) * (q.x - p.x) + (q.z - p.z) * (q.z - p.z);
                    if (d < bestD) {
                        bestD = d;
                        best = q;
                    }
                }
            }
        return best;
    }

    /** Files a parcel in the index where its middle and size put it, moving it if it was filed elsewhere. */
    private void file(Parcel p) {
        long key = p.half > GRID ? WIDE : cellKey(cellOf(p.x), cellOf(p.z));
        if (key == p.bucket) return;
        unfile(p);
        p.bucket = key;
        if (key == WIDE) {
            wide.add(p);
            return;
        }
        ArrayList<Parcel> in = grid.get(key);
        if (in == null) {
            in = spare.isEmpty() ? new ArrayList<>(4) : spare.remove(spare.size() - 1);
            grid.put(key, in);
        }
        in.add(p);
    }

    private void unfile(Parcel p) {
        if (p.bucket == WIDE) wide.remove(p);
        else if (p.bucket != NOWHERE) {
            ArrayList<Parcel> in = grid.get(p.bucket);
            if (in != null) {
                in.remove(p);
                if (in.isEmpty()) {
                    grid.remove(p.bucket);
                    spare.add(in);
                }
            }
        }
        p.bucket = NOWHERE;
    }

    private void add(Parcel p) {
        p.alive = true;
        p.index = parcels.size();
        parcels.add(p);
        file(p);
    }

    /**
     * Takes a parcel out: the last parcel takes its place in the list. One the step's cursor has passed, moved in front of it,
     * waits for the next round; its time is not lost, as each step reckons from when the parcel was last stepped.
     */
    private void drop(Parcel p) {
        if (!p.alive) return;
        p.alive = false;
        unfile(p);
        int i = p.index, last = parcels.size() - 1;
        Parcel moved = parcels.remove(last);
        if (i != last) {
            parcels.set(i, moved);
            moved.index = i;
        }
        p.index = -1;
        if (gone != null) gone.accept(p);
    }

    // ---- the step ----

    /** Steps the parcels, from where the last step stopped, within the budget. */
    public void step(double clockS, StepBudget budget) {
        int n = parcels.size();
        for (int i = 0; i < n && !budget.spent() && !parcels.isEmpty(); i++) {
            if (cursor >= parcels.size()) cursor = 0;
            Parcel p = parcels.get(cursor);
            looked = 0;
            step(p, clockS, budget);
            budget.work(units(looked));
            // gone: the last parcel took its place at the cursor
            if (p.alive) cursor = p.index + 1;
        }
    }

    /** One parcel up to {@code clockS}: it sinks at its column, then drifts; it may strand, be used up, or merge. */
    private void step(Parcel p, double clockS, StepBudget budget) {
        double dt = clockS - p.lastS;
        budget.work(1);
        keep(p);
        if (!(dt >= 0) || dt == 0 && p.driftX == 0 && p.driftZ == 0) return; // a walk left over goes on at once
        int x = (int) Math.floor(p.x), z = (int) Math.floor(p.z);
        if (!world.water(x, z)) {
            if (strand(p, x, z, clockS)) drop(p);
            return;
        }
        int floor = world.floorY(x, z);
        if (floor == HostWorld.UNKNOWN || !ledger.ready(x, floor, z)) return; // its region is being read: it waits
        p.ageS += dt;
        p.lastS = clockS;
        double sunk = 0;
        for (int c = 0; c < CLASSES; c++) {
            if (!(p.kg[c] > 0)) continue;
            double left = p.fromKg[c] * (1 - Floatation.sunkShare(p.ageS, p.floatS[c]));
            if (left < p.kg[c]) {
                sunk += p.kg[c] - left;
                p.kg[c] = left;
            }
            budget.work(1);
        }
        if (sunk > 0) {
            book(p, x, z, floor, sunk, true, clockS);
            sunkKg += sunk;
        }
        if (!(p.totalKg() > 0)) {
            drop(p);
            return;
        }
        if (sunk > 0) p.resize();
        if (drift(p, dt, clockS, budget)) {
            drop(p);
            return;
        }
        file(p);
        settle(p);
    }

    /**
     * Drifts a parcel over {@code dt} with the wind's share, a block at a time; onto a column with no water, it strands (true).
     * It walks at least a block, then stops when the budget is spent and keeps the rest of the walk for the next steps.
     */
    private boolean drift(Parcel p, double dt, double clockS, StepBudget budget) {
        int x = (int) Math.floor(p.x), z = (int) Math.floor(p.z);
        world.wind(x, z, wind);
        double dx = p.driftX + WIND_SHARE * wind[0] * dt / p.metresPerBlock, dz = p.driftZ + WIND_SHARE * wind[1] * dt / p.metresPerBlock;
        p.driftX = p.driftZ = 0;
        double length = Math.hypot(dx, dz);
        if (!(length > 0)) return false;
        int steps = (int) Math.ceil(length);
        double x0 = p.x, z0 = p.z;
        int cx = x, cz = z;
        for (int i = 1; i <= steps; i++) {
            if (i > 1 && budget.spent()) {
                double left = (double) (steps - i + 1) / steps;
                p.driftX = dx * left;
                p.driftZ = dz * left;
                break;
            }
            double nx = x0 + dx * i / steps, nz = z0 + dz * i / steps;
            int bx = (int) Math.floor(nx), bz = (int) Math.floor(nz);
            budget.work(1);
            if ((bx != cx || bz != cz) && !world.water(bx, bz)) {
                if (strand(p, bx, bz, clockS)) return true;
                // its region is being read: it waits at the last water, and tries again next step
                break;
            }
            cx = bx;
            cz = bz;
            p.x = nx;
            p.z = nz;
        }
        return false;
    }

    /** What is left of a parcel goes ashore at a column, dry; false while its region is being read. */
    private boolean strand(Parcel p, int x, int z, double clockS) {
        int floor = world.floorY(x, z);
        if (floor == HostWorld.UNKNOWN || !ledger.ready(x, floor, z)) return false;
        double kg = p.totalKg();
        book(p, x, z, floor, kg, false, clockS);
        strandedKg += kg;
        java.util.Arrays.fill(p.kg, 0);
        return true;
    }

    /** Books {@code kg} of a parcel's clasts as pumice on a column's floor. */
    private void book(Parcel p, int x, int z, int floor, double kg, boolean belowWater, double clockS) {
        double a = p.metresPerBlock * p.metresPerBlock;
        double th = kg / (p.clastDensity() * PACKING) / a;
        ledger.book(x, z, floor, th, p.metresPerBlock, BlockKind.PUMICE, DepositGround.Source.TEPHRA, p.silica, world.waterC(x, z), clockS,
                belowWater);
    }

    // ---- what is read ----

    /** The parcels afloat. Their order changes as parcels go (the last takes the place of one that goes). */
    public List<Parcel> parcels() {
        return java.util.Collections.unmodifiableList(parcels);
    }

    /** Work units for {@code looks} index entries looked at. */
    public static int units(long looks) {
        return (int) Math.min(Integer.MAX_VALUE, (looks + LOOKS_PER_UNIT - 1) / LOOKS_PER_UNIT);
    }

    /** The rings of index cells out from a point that hold every filed parcel whose square comes within {@code reach} of it. */
    public static int rings(double reach) {
        return (int) Math.ceil((reach + GRID) / GRID);
    }

    /**
     * The parcels whose squares come within {@code reach} blocks of (x, z), into {@code out} (cleared first): the wide ones,
     * then the rest ring by ring of the index's cells out from (x, z), so nearly nearest first.
     *
     * @return the index entries looked at: the work done ({@link #units})
     */
    public long near(double x, double z, double reach, List<Parcel> out) {
        out.clear();
        long looks = 0;
        for (int r = 0, rings = rings(reach); r <= rings; r++) looks += collect(x, z, r, reach, out);
        return looks;
    }

    /**
     * The parcels filed in the index's cells {@code r} cells out from (x, z), the square ring of them, whose squares come within
     * {@code reach} blocks of it, into {@code out} (cleared first); ring 0 also gives the wide ones within reach.
     *
     * @return the index entries looked at: the work done ({@link #units})
     */
    public long ring(double x, double z, int r, double reach, List<Parcel> out) {
        out.clear();
        return collect(x, z, r, reach, out);
    }

    /** {@link #ring} without clearing {@code out}. */
    private long collect(double x, double z, int r, double reach, List<Parcel> out) {
        long looks = 0;
        if (r == 0)
            for (int i = 0; i < wide.size(); i++) {
                Parcel q = wide.get(i);
                looks++;
                if (Math.abs(q.x - x) <= reach + q.half && Math.abs(q.z - z) <= reach + q.half) out.add(q);
            }
        int cx = cellOf(x), cz = cellOf(z);
        for (int dx = -r; dx <= r; dx++) {
            // the ring's edge: all of its first and last column, the two ends of the others
            int step = dx == -r || dx == r ? 1 : Math.max(1, 2 * r);
            for (int dz = -r; dz <= r; dz += step) {
                looks++;
                ArrayList<Parcel> in = grid.get(cellKey(cx + dx, cz + dz));
                if (in == null) continue;
                for (int i = 0; i < in.size(); i++) {
                    Parcel q = in.get(i);
                    looks++;
                    if (Math.abs(q.x - x) <= reach + q.half && Math.abs(q.z - z) <= reach + q.half) out.add(q);
                }
            }
        }
        return looks;
    }

    /** Mass afloat (kg). */
    public double afloatKg() {
        double s = 0;
        for (Parcel p : parcels) s += p.totalKg();
        return s;
    }

    public int size() {
        return parcels.size();
    }

    // ---- saved with the world ----

    /**
     * The parcels as saved in {@code world.json}, all at once: for the tests only. It walks every parcel in one call, so the
     * world's save takes them in pieces instead ({@link #beginSave}, {@link #saveSome}).
     */
    JsonArray toJson() {
        JsonArray array = new JsonArray();
        for (Parcel p : parcels) array.add(json(p));
        return array;
    }

    /**
     * Begins a save's copy of the parcels as they are now, written in pieces by {@link #saveSome}. A parcel that would
     * change or go before its piece (a step, a merge) is written first, so the copy is the parcels at this moment, however
     * many ticks it takes. A save begun before is dropped.
     */
    public void beginSave() {
        saveNumber++;
        saving = new ArrayList<>(parcels);
        for (int i = 0; i < saving.size(); i++) saving.get(i).unsaved = saveNumber;
        savingAt = 0;
        saved = new JsonArray(saving.size());
    }

    /** Writes the save's parcels within the budget: the whole copy once it is written, else null ({@link #beginSave} first). */
    public JsonArray saveSome(StepBudget budget) {
        if (saving == null) throw new IllegalStateException("no save under way");
        while (savingAt < saving.size()) {
            if (budget.spent()) return null;
            Parcel p = saving.get(savingAt++);
            if (keep(p)) budget.work(SAVE_UNITS);
            else budget.work(1);
        }
        JsonArray out = saved;
        saving = null;
        saved = null;
        return out;
    }

    /** Writes a parcel into the save under way where that still lacks it: before it changes. True if it was written now. */
    private boolean keep(Parcel p) {
        if (saving == null || p.unsaved != saveNumber) return false;
        p.unsaved = 0;
        saved.add(json(p));
        looked += (long) SAVE_UNITS * LOOKS_PER_UNIT;
        return true;
    }

    private static JsonObject json(Parcel p) {
        JsonObject o = new JsonObject();
        o.addProperty("uid", Long.toHexString(p.uid)); // a random 64-bit long: a JSON number loses its low bits
        o.addProperty("vent", p.vent);
        o.addProperty("x", p.x);
        o.addProperty("z", p.z);
        o.addProperty("metresPerBlock", p.metresPerBlock);
        o.addProperty("ageS", p.ageS);
        o.addProperty("lastS", p.lastS);
        o.addProperty("driftX", p.driftX);
        o.addProperty("driftZ", p.driftZ);
        o.addProperty("porosity", p.porosity);
        o.addProperty("glassDensity", p.glassDensity);
        o.addProperty("silica", p.silica);
        JsonArray classes = new JsonArray();
        for (int c = 0; c < CLASSES; c++) {
            if (!(p.kg[c] > 0)) continue;
            JsonArray row = new JsonArray();
            row.add(c);
            row.add(p.kg[c]);
            row.add(p.fromKg[c]);
            row.add(p.xi[c]);
            classes.add(row);
        }
        o.add("classes", classes);
        return o;
    }

    /** Takes back the parcels a save wrote ({@link #saveSome}); what is afloat starts the books. */
    public void load(JsonArray array) throws IOException {
        saving = null;
        saved = null;
        while (!parcels.isEmpty()) drop(parcels.get(parcels.size() - 1));
        cursor = 0;
        floatedKg = sunkKg = strandedKg = 0;
        for (JsonElement e : array) {
            if (!e.isJsonObject()) throw new IOException("a raft is not an object");
            JsonObject o = e.getAsJsonObject();
            Json.keys(o, "raft", "uid", "vent", "x", "z", "metresPerBlock", "ageS", "lastS", "driftX", "driftZ", "porosity", "glassDensity", "silica", "classes");
            long uid;
            try {
                uid = Long.parseUnsignedLong(Json.string(o, "uid"), 16);
            } catch (NumberFormatException bad) {
                throw new IOException("a raft of no volcano");
            }
            Parcel p = new Parcel(uid, Json.string(o, "vent"));
            p.x = Json.number(o, "x");
            p.z = Json.number(o, "z");
            p.metresPerBlock = Json.number(o, "metresPerBlock");
            p.ageS = Json.number(o, "ageS");
            p.lastS = Json.number(o, "lastS");
            p.driftX = Json.number(o, "driftX");
            p.driftZ = Json.number(o, "driftZ");
            p.porosity = Json.number(o, "porosity");
            p.glassDensity = Json.number(o, "glassDensity");
            p.silica = Json.number(o, "silica");
            if (!(p.metresPerBlock > 0) || !(p.porosity > 0 && p.porosity < 1) || !(p.glassDensity > 0))
                throw new IOException("a raft's scale or clasts are out of range");
            for (JsonElement r : Json.array(o, "classes")) {
                if (!r.isJsonArray() || r.getAsJsonArray().size() != 4) throw new IOException("a raft's class is not four numbers");
                JsonArray row = r.getAsJsonArray();
                int c = row.get(0).getAsInt();
                if (c < 0 || c >= CLASSES) throw new IOException("a raft's class is out of range");
                p.kg[c] = row.get(1).getAsDouble();
                p.fromKg[c] = row.get(2).getAsDouble();
                p.xi[c] = row.get(3).getAsDouble();
                if (!(p.kg[c] > 0) || !(p.fromKg[c] >= p.kg[c]) || !(p.xi[c] > 0 && p.xi[c] <= 1)) throw new IOException("a raft's class is out of range");
                p.refloat(c);
            }
            p.resize();
            add(p);
            floatedKg += p.totalKg();
        }
    }
}
