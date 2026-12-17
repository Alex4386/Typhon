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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
 * <li>Bounds: parcels of one vent in one {@link #CELL} × {@link #CELL} cell merge by mass; past {@link #MAX_PARCELS} parcels
 * of one vent, a new one merges into the nearest of them; past {@link #MAX_WORLD_PARCELS} in the world, into its vent's
 * nearest. A vent with none yet makes room: the vent with the most parcels merges its two nearest. Only where every vent
 * holds one parcel does a new one merge into another vent's nearest, of its volcano and scale first, never of another
 * scale. Merging, never dropping. Rafts live for months, so the bounds are what holds the
 * store, the save and the display's work per tick.</li>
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
    }

    /**
     * Share of the wind 10 m over the water a raft drifts with: an estimate, flagged <b>verify</b> (Bryan et al. 2004 give the
     * method of the Tonga raft's trajectories, not read). Checks: the wind and waves added about 0.12 m/s to a 0.11 m/s current
     * under the trade winds (Bryan et al. 2012, read); rafts drift at 0.02–0.28 m/s (Jutzeler et al. 2014, read).
     */
    public static final double WIND_SHARE = 0.02;
    /** Side of the cell in which parcels of one vent merge (blocks): the density currents' cell (flag). */
    public static final int CELL = 4;
    /** Most parcels a vent keeps before a new one merges into its nearest (a storage bound, flag). */
    public static final int MAX_PARCELS = 256;
    /**
     * Most parcels a world keeps (a storage bound, flag): the parcels of vents gone or long quiet still float for months, and
     * the display walks every parcel each tick.
     */
    public static final int MAX_WORLD_PARCELS = 1024;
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
        CellKey cell;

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

        public double totalKg() {
            double s = 0;
            for (double k : kg) s += k;
            return s;
        }

        /** The clasts' density (kg/m³), dry. */
        double clastDensity() {
            return (1 - porosity) * glassDensity;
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

    record CellKey(long uid, String vent, int cx, int cz) {}

    private final DepositLedger ledger;
    private final World world;
    private final List<Parcel> parcels = new ArrayList<>();
    private final Map<CellKey, Parcel> byCell = new HashMap<>();
    private final Map<String, List<Parcel>> perVent = new HashMap<>();
    private int cursor;
    private final double[] wind = new double[2];

    /** Books since this was made (kg): handed to rafts, sunk to the floor, stranded ashore. */
    public double floatedKg, sunkKg, strandedKg;
    /** Merges by cell and by the bound, since this was made. */
    public long merged, capped;

    public Rafts(DepositLedger ledger, World world) {
        this.ledger = ledger;
        this.world = world;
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
     * eq. 13 for hot clasts), else left to the source.
     *
     * @param x,z where they entered (block coordinates)
     * @param diameterM their size (the class's middle)
     * @param clastDensity their bulk density (kg/m³), dry
     * @param glassDensity their glass's (kg/m³); 0 or NaN where not known ({@link Floatation#GLASS_DENSITY})
     * @param clastC their temperature as they enter the water; NaN or at most the water's: cold
     * @return the kg taken: all or nothing
     */
    public double offer(long uid, String vent, double x, double z, double diameterM, double kg, double clastDensity, double glassDensity, double clastC,
                        double silica, double metresPerBlock) {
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
        floatedKg += kg;
        place(p);
        return kg;
    }

    /** Puts a new parcel in: into the parcel of its vent in its cell, else its own, else (past the bounds) as the class comment says. */
    private void place(Parcel p) {
        CellKey key = cellOf(p);
        Parcel there = byCell.get(key);
        if (there != null) {
            absorb(there, p);
            merged++;
            return;
        }
        List<Parcel> ofVent = perVent.get(ventKey(p));
        int n = ofVent == null ? 0 : ofVent.size();
        if (n >= MAX_PARCELS || n > 0 && parcels.size() >= MAX_WORLD_PARCELS) {
            absorb(nearest(p, ofVent), p);
            capped++;
            return;
        }
        if (parcels.size() >= MAX_WORLD_PARCELS && !makeRoom()) {
            Parcel near = nearestAlike(p);
            if (near != null) {
                absorb(near, p);
                capped++;
                return;
            }
        }
        parcels.add(p);
        perVent.computeIfAbsent(ventKey(p), k -> new ArrayList<>()).add(p);
        key(p);
    }

    /**
     * The world is full and a vent with no parcel yet brings one: the vent with the most parcels merges its two nearest, so the
     * new one keeps its own place, volcano and scale. False where every vent holds one parcel.
     */
    private boolean makeRoom() {
        List<Parcel> most = null;
        for (List<Parcel> ofVent : perVent.values()) if (most == null || ofVent.size() > most.size()) most = ofVent;
        if (most == null || most.size() < 2) return false;
        Parcel a = null, b = null;
        double bestD = Double.POSITIVE_INFINITY;
        for (int i = 0; i < most.size(); i++) {
            Parcel p = most.get(i);
            for (int j = i + 1; j < most.size(); j++) {
                Parcel q = most.get(j);
                double d = (q.x - p.x) * (q.x - p.x) + (q.z - p.z) * (q.z - p.z);
                if (d < bestD) {
                    bestD = d;
                    a = p;
                    b = q;
                }
            }
        }
        int i = parcels.indexOf(b);
        remove(i);
        if (i < cursor) cursor--;
        absorb(a, b);
        capped++;
        return true;
    }

    /**
     * Where every vent holds one parcel and the world is full (more vents afloat than the bound): the nearest parcel of the same
     * volcano and scale, else of the same scale (flag: only there do two volcanoes' pumice merge). Null where none has its scale.
     */
    private Parcel nearestAlike(Parcel p) {
        Parcel best = null, bestOfVolcano = null;
        double bestD = Double.POSITIVE_INFINITY, bestOfVolcanoD = Double.POSITIVE_INFINITY;
        for (Parcel q : parcels) {
            if (q.metresPerBlock != p.metresPerBlock) continue;
            double d = (q.x - p.x) * (q.x - p.x) + (q.z - p.z) * (q.z - p.z);
            if (d < bestD) {
                bestD = d;
                best = q;
            }
            if (q.uid == p.uid && d < bestOfVolcanoD) {
                bestOfVolcanoD = d;
                bestOfVolcano = q;
            }
        }
        return bestOfVolcano != null ? bestOfVolcano : best;
    }

    private static String ventKey(Parcel p) {
        return p.uid + "/" + p.vent;
    }

    private static CellKey cellOf(Parcel p) {
        return new CellKey(p.uid, p.vent, Math.floorDiv((int) Math.floor(p.x), CELL), Math.floorDiv((int) Math.floor(p.z), CELL));
    }

    /** Files a parcel under its cell, unless another of its vent is there already (it is merged when it moves). */
    private void key(Parcel p) {
        CellKey key = cellOf(p);
        p.cell = key;
        byCell.putIfAbsent(key, p);
    }

    private void unkey(Parcel p) {
        if (p.cell != null && byCell.get(p.cell) == p) byCell.remove(p.cell);
        p.cell = null;
    }

    /** Merges {@code b} into {@code a}, and files {@code a} under the cell it moved to (no further merge there). */
    private void absorb(Parcel a, Parcel b) {
        unkey(a);
        merge(a, b);
        key(a);
    }

    /** The parcel of {@code among} nearest to {@code p}; ties to the earliest. */
    private static Parcel nearest(Parcel p, List<Parcel> among) {
        Parcel best = null;
        double bestD = Double.POSITIVE_INFINITY;
        for (Parcel q : among) {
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
     *
     * <p>When it was last stepped goes by mass too, so neither parcel's time still to be stepped is lost: the mass-weighted age
     * at any later time is the parcels' own, and under one wind the merged parcel drifts to where their centre of mass would.
     */
    static void merge(Parcel a, Parcel b) {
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

    // ---- the step ----

    /** Steps the parcels, from where the last step stopped, within the budget. */
    public void step(double clockS, StepBudget budget) {
        int n = parcels.size();
        for (int i = 0; i < n && !budget.spent() && !parcels.isEmpty(); i++) {
            if (cursor >= parcels.size()) cursor = 0;
            Parcel p = parcels.get(cursor);
            int outcome = step(p, clockS, budget);
            if (outcome == GONE) remove(cursor);
            else cursor++;
        }
    }

    private static final int KEPT = 0, GONE = 1;

    /** One parcel up to {@code clockS}: it sinks at its column, then drifts; it may strand or be used up. */
    private int step(Parcel p, double clockS, StepBudget budget) {
        double dt = clockS - p.lastS;
        budget.work(1);
        if (!(dt >= 0) || dt == 0 && p.driftX == 0 && p.driftZ == 0) return KEPT; // a walk left over goes on at once
        int x = (int) Math.floor(p.x), z = (int) Math.floor(p.z);
        if (!world.water(x, z)) return strand(p, x, z, clockS) ? GONE : KEPT;
        int floor = world.floorY(x, z);
        if (floor == HostWorld.UNKNOWN || !ledger.ready(x, floor, z)) return KEPT; // its region is being read: it waits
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
        if (!(p.totalKg() > 0)) return GONE;
        return drift(p, dt, clockS, budget);
    }

    /**
     * Drifts a parcel over {@code dt} with the wind's share, a block at a time; onto a column with no water, it strands. It walks
     * at least a block, then stops when the budget is spent and keeps the rest of the walk for the next steps.
     */
    private int drift(Parcel p, double dt, double clockS, StepBudget budget) {
        int x = (int) Math.floor(p.x), z = (int) Math.floor(p.z);
        world.wind(x, z, wind);
        double dx = p.driftX + WIND_SHARE * wind[0] * dt / p.metresPerBlock, dz = p.driftZ + WIND_SHARE * wind[1] * dt / p.metresPerBlock;
        p.driftX = p.driftZ = 0;
        double length = Math.hypot(dx, dz);
        if (!(length > 0)) return KEPT;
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
                if (strand(p, bx, bz, clockS)) {
                    unkey(p);
                    return GONE;
                }
                // its region is being read: it waits at the last water, and tries again next step
                break;
            }
            cx = bx;
            cz = bz;
            p.x = nx;
            p.z = nz;
        }
        return rekey(p) ? GONE : KEPT;
    }

    /** A parcel moved: filed under its new cell, or merged into the parcel of its vent that is there (true: it is gone). */
    private boolean rekey(Parcel p) {
        CellKey key = cellOf(p);
        if (key.equals(p.cell)) return false;
        unkey(p);
        Parcel there = byCell.get(key);
        if (there != null && there != p) {
            absorb(there, p);
            merged++;
            return true;
        }
        key(p);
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

    private void remove(int i) {
        Parcel p = parcels.remove(i);
        unkey(p);
        String vent = ventKey(p);
        List<Parcel> ofVent = perVent.get(vent);
        if (ofVent != null) {
            ofVent.remove(p);
            if (ofVent.isEmpty()) perVent.remove(vent);
        }
    }

    // ---- what is read ----

    /** The parcels afloat, in their order. */
    public List<Parcel> parcels() {
        return java.util.Collections.unmodifiableList(parcels);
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

    /** The parcels as saved in {@code world.json}. */
    public JsonArray toJson() {
        JsonArray array = new JsonArray();
        for (Parcel p : parcels) {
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
            array.add(o);
        }
        return array;
    }

    /** Takes back the parcels {@link #toJson} wrote; what is afloat starts the books. */
    public void load(JsonArray array) throws IOException {
        parcels.clear();
        byCell.clear();
        perVent.clear();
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
            parcels.add(p);
            perVent.computeIfAbsent(ventKey(p), k -> new ArrayList<>()).add(p);
            key(p);
            floatedKg += p.totalKg();
        }
    }
}
