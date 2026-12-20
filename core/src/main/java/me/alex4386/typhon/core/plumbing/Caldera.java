package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.store.Json;
import me.alex4386.typhon.core.stress.Seismicity;
import me.alex4386.typhon.core.stress.StressCells;

import java.io.IOException;

/**
 * The ring fault over a reservoir, as the stress cascade broke it (products plan P21.1). Nothing here
 * decides where a ring is: the cells {@link Seismicity} failed in shear are read back, and the ring is
 * where they link the body to the ground.
 *
 * <p>A trace starts at the failed cells next to the body (the sphere the stress field has for it) and
 * follows failed shear cells that touch each other (26 neighbours) up to the cells right under the
 * ground. A cell is on a path only if its slip let the side toward the axis down ({@link Trace#innerDown}):
 * inflation breaks rock too, but lifts the inside. The ring's cells at the ground and next to the body are put into azimuth sectors around the
 * body's axis. A sector is linked when a path reaches the ground in it. All sectors linked is a closed
 * ring (a piston); some is an arc (a trapdoor hinged across the rest); none is no piston, and the
 * roof goes on stoping or sagging as before.
 *
 * <p>Per linked sector the ring keeps its outermost cell at the ground (radius, elevation) and its
 * outermost cell next to the body whose path reached the ground: where the ring leaves the body.
 *
 * <p>The ring is traced again only when the cascade broke rock in its reach, never on a timer. A trace
 * is resumable: it reads cells within a {@link StepBudget} and goes on in the next step.
 *
 * <p>Chosen, flagged in the thresholds table:
 * <ul>
 *   <li>the sector count: as many sectors as the ring's circumference at the ground holds cell
 *   diagonals, so a ring of cells that touch each other puts a cell in every sector;</li>
 *   <li>the reach: a cone of 45° from the body's centre (horizontal distance up to the body's radius
 *   plus the centre's depth). Outward reverse rings and the inward normal faults outside them dip
 *   steeper than that; failures that wander further (along a dike) are not the ring's.</li>
 * </ul>
 */
public final class Caldera {
    /** What the cascade made over the body. */
    public enum Shape {
        /** No failed path from the body to the ground: the roof stopes or sags. */
        NONE,
        /** Some sectors linked: a trapdoor hinged across the others. */
        ARC,
        /** Every sector linked: a closed ring around a piston. */
        RING
    }

    public final int reservoirId;
    /** Per sector, counter-clockwise from east seen from above. Empty where nothing linked. */
    boolean[] linked = new boolean[0];
    /** Per sector: the ring at the ground and where it leaves the body (m from the axis, elevation m). NaN where not linked. */
    double[] surfaceRadiusM = new double[0], surfaceM = new double[0], roofRadiusM = new double[0], roofM = new double[0];
    /** The cascade broke rock in the ring's reach since the last trace. Not saved: a trace under way is started again after a load. */
    boolean due;
    /** The trace under way, or null. */
    Trace trace;

    Caldera(int reservoirId) {
        this.reservoirId = reservoirId;
    }

    public int sectors() {
        return linked.length;
    }

    public int linkedSectors() {
        int n = 0;
        for (boolean b : linked) if (b) n++;
        return n;
    }

    public Shape shape() {
        int n = linkedSectors();
        return n == 0 ? Shape.NONE : n == linked.length ? Shape.RING : Shape.ARC;
    }

    /** Whether sector i is linked. */
    public boolean linked(int i) {
        return linked[i];
    }

    /** Mean over the linked sectors of the ring's radius at the ground (m); NaN where none linked. */
    public double surfaceRadiusM() {
        return mean(surfaceRadiusM);
    }

    /** Mean over the linked sectors of the radius where the ring leaves the body (m); NaN where none linked. */
    public double roofRadiusM() {
        return mean(roofRadiusM);
    }

    /** Mean elevation at which the ring leaves the body (m). */
    public double roofM() {
        return mean(roofM);
    }

    /** Mean elevation of the ring's cells at the ground (m). */
    public double surfaceM() {
        return mean(surfaceM);
    }

    /**
     * Mean dip of the ring from the horizontal (rad), from where it leaves the body to the ground: below
     * π/2 it dips outward (narrows upward), above it inward. NaN where none linked.
     */
    public double dipRad() {
        return Math.atan2(surfaceM() - roofM(), roofRadiusM() - surfaceRadiusM());
    }

    private double mean(double[] v) {
        double sum = 0;
        int n = 0;
        for (int i = 0; i < v.length; i++) {
            if (!linked[i]) continue;
            sum += v[i];
            n++;
        }
        return n == 0 ? Double.NaN : sum / n;
    }

    /** Takes a finished trace's ring. */
    void take(Trace t) {
        linked = t.linked;
        surfaceRadiusM = t.surfaceRadiusM;
        surfaceM = t.surfaceM;
        roofRadiusM = t.roofRadiusM;
        roofM = t.roofM;
    }

    /** Whether a failure at block x, z and an elevation is in the reach of a body: the ring is traced again. */
    static boolean inReach(double x, double z, double elevationM, double centreX, double centreZ, double centreM, double radiusM, double groundM,
                           double metresPerBlock) {
        double h = Math.hypot(x - centreX, z - centreZ) * metresPerBlock;
        return elevationM >= centreM - radiusM && h <= reachM(centreM, radiusM, groundM);
    }

    /** The trace's horizontal reach from the axis (m): the body's radius plus the depth of its centre. */
    static double reachM(double centreM, double radiusM, double groundM) {
        return radiusM + Math.max(0, groundM - centreM);
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("reservoir", reservoirId);
        JsonArray sectors = new JsonArray();
        for (int i = 0; i < linked.length; i++) {
            JsonArray s = new JsonArray();
            if (linked[i]) {
                s.add(surfaceRadiusM[i]);
                s.add(surfaceM[i]);
                s.add(roofRadiusM[i]);
                s.add(roofM[i]);
            }
            sectors.add(s);
        }
        o.add("sectors", sectors);
        return o;
    }

    static Caldera fromJson(JsonObject o) throws IOException {
        Json.keys(o, "caldera", "reservoir", "sectors");
        Caldera c = new Caldera(Json.int32(o, "reservoir"));
        JsonArray sectors = Json.array(o, "sectors");
        int n = sectors.size();
        c.linked = new boolean[n];
        c.surfaceRadiusM = nan(n);
        c.surfaceM = nan(n);
        c.roofRadiusM = nan(n);
        c.roofM = nan(n);
        for (int i = 0; i < n; i++) {
            JsonElement e = sectors.get(i);
            if (!e.isJsonArray()) throw new IOException("caldera: a sector is not a list");
            JsonArray s = e.getAsJsonArray();
            if (s.isEmpty()) continue;
            if (s.size() != 4) throw new IOException("caldera: a sector of " + s.size() + " numbers");
            double[] v = new double[4];
            for (int k = 0; k < 4; k++) {
                v[k] = s.get(k).getAsDouble();
                if (!Double.isFinite(v[k])) throw new IOException("caldera: a sector that is not a number");
            }
            c.linked[i] = true;
            c.surfaceRadiusM[i] = v[0];
            c.surfaceM[i] = v[1];
            c.roofRadiusM[i] = v[2];
            c.roofM[i] = v[3];
        }
        return c;
    }

    private static double[] nan(int n) {
        double[] v = new double[n];
        java.util.Arrays.fill(v, Double.NaN);
        return v;
    }

    /**
     * One trace of the ring over a body: the failed cells next to it, then each path of failed shear
     * cells from them, one at a time, in a fixed order. Runs within a budget and goes on where it stopped.
     */
    static final class Trace {
        private final StressCells cells;
        private final GeoScale scale;
        private final Seismicity.Surface surface;
        private final int size;
        private final double cx, cz, centreM, radiusM, mpb, dxM, reachM, diagM;
        private final double fallbackGroundM;

        // seed scan: the columns within the shell's reach, row by row
        private final int x0, x1, z0, z1;
        private int scanX, scanZ;
        private boolean scanned;
        private final IntArrayList seeds = new IntArrayList();
        private int nextSeed;

        // the path under way
        private final LongOpenHashSet visited = new LongOpenHashSet();
        private final IntArrayList queue = new IntArrayList();
        private int head;
        /** Cells of the path under way next to the body: azimuth, radius, elevation. */
        private final DoubleArrayList pathSeeds = new DoubleArrayList();
        /** Of the paths that reached the ground: their cells next to the body and at the ground (azimuth, radius, elevation). */
        private final DoubleArrayList roots = new DoubleArrayList(), tops = new DoubleArrayList();

        boolean[] linked;
        double[] surfaceRadiusM, surfaceM, roofRadiusM, roofM;
        boolean done;

        /**
         * @param x the body's centre (blocks), as the stress field has it
         * @param centreM its centre's elevation (m)
         * @param radiusM the radius of the sphere the stress field has for it
         * @param groundAtAxisM the ground over its centre (m)
         */
        Trace(StressCells cells, int cellShift, GeoScale scale, Seismicity.Surface surface, double x, double z, double centreM, double radiusM,
              double groundAtAxisM) {
            this.cells = cells;
            this.scale = scale;
            this.surface = surface;
            this.size = 1 << cellShift;
            this.cx = x;
            this.cz = z;
            this.centreM = centreM;
            this.radiusM = radiusM;
            this.mpb = scale.horizontalMetresPerBlock();
            this.dxM = size * mpb;
            this.fallbackGroundM = groundAtAxisM;
            this.reachM = reachM(centreM, radiusM, groundAtAxisM);
            // a cell next to the body: its centre within a cell's diagonal of the sphere
            double dy = scale.undergroundMetresPerBlock();
            this.diagM = Math.sqrt(2 * dxM * dxM + dy * dy);
            double r = (radiusM + diagM) / mpb;
            x0 = Math.floorDiv((int) Math.floor(x - r), size);
            x1 = Math.floorDiv((int) Math.floor(x + r), size);
            z0 = Math.floorDiv((int) Math.floor(z - r), size);
            z1 = Math.floorDiv((int) Math.floor(z + r), size);
            scanX = x0;
            scanZ = z0;
        }

        private double ground(int x, int z) {
            double g = surface.elevationM(x + size / 2, z + size / 2);
            return g == g ? g : fallbackGroundM;
        }

        /**
         * The cell's last failure was a slip that let the side toward the axis down, it is rock (not in
         * the body) and it is in the reach.
         */
        private boolean onPath(int x, int y, int z) {
            StressCells.Cell c = cells.get(x, y, z);
            if (c == null || c.damage == 0 || !(c.shearSlipM > 0)) return false;
            double e = (x + size / 2.0 - cx) * mpb, n = -(z + size / 2.0 - cz) * mpb, h = Math.hypot(e, n);
            double el = scale.elevationM(y + 0.5);
            return h <= reachM && Math.hypot(h, el - centreM) >= radiusM && innerDown(c, e, n);
        }

        /**
         * Whether a slip let the block toward the axis down relative to the one away from it. The hanging
         * wall (the side the plane's upward normal points to) moved up by sin(rake) sin(dip); it is the
         * outer block where the normal points away from the axis. So the inner block went down on a
         * reverse slip of an outward-dipping plane and on a normal slip of an inward-dipping one: the
         * two fault sets of a sinking piston (Roche, Druitt &amp; Merle 2000). A slip that lifted the
         * inside is inflation's, not a ring's.
         */
        static boolean innerDown(StressCells.Cell c, double e, double n) {
            double rake = c.rakeRad(), strike = c.strikeRad(), dip = c.dipRad();
            if (rake != rake) return false; // its last failure opened it
            // upward normal, east and north (as Seismicity's)
            double ne = -Math.sin(dip) * Math.sin(strike), nn = -Math.sin(dip) * Math.cos(strike);
            return Math.sin(rake) * (ne * e + nn * n) > 0;
        }

        /** Goes on with the trace; true once it is done. */
        boolean step(StepBudget budget) {
            if (done) return true;
            while (!scanned) {
                if (budget.spent()) return false;
                scanColumn(scanX * size, scanZ * size);
                budget.work(8);
                if (++scanX > x1) {
                    scanX = x0;
                    if (++scanZ > z1) scanned = true;
                }
            }
            while (true) {
                if (head < queue.size()) {
                    if (budget.spent()) return false;
                    int x = queue.getInt(head), y = queue.getInt(head + 1), z = queue.getInt(head + 2);
                    head += 3;
                    noteTop(x, y, z);
                    for (int dx = -size; dx <= size; dx += size)
                        for (int dy = -1; dy <= 1; dy++)
                            for (int dz = -size; dz <= size; dz += size) {
                                if (dx == 0 && dy == 0 && dz == 0) continue;
                                visit(x + dx, y + dy, z + dz, false);
                            }
                    budget.work(26);
                    continue;
                }
                // the path is done: what it reached the ground with is the ring's
                if (head > 0) endPath();
                if (nextSeed >= seeds.size()) break;
                int x = seeds.getInt(nextSeed), y = seeds.getInt(nextSeed + 1), z = seeds.getInt(nextSeed + 2);
                nextSeed += 3;
                visit(x, y, z, true);
            }
            finish();
            return done = true;
        }

        /** The cells of one column in the shell next to the body, above and below its centre. */
        private void scanColumn(int x, int z) {
            double e = (x + size / 2.0 - cx) * mpb, n = (z + size / 2.0 - cz) * mpb, h2 = e * e + n * n, outer = radiusM + diagM;
            if (h2 > outer * outer) return;
            double top = Math.sqrt(outer * outer - h2), inner = h2 < radiusM * radiusM ? Math.sqrt(radiusM * radiusM - h2) : 0;
            int yTop = (int) Math.floor(scale.yAtElevation(centreM + top)), yIn = (int) Math.floor(scale.yAtElevation(centreM + inner));
            int yBottom = (int) Math.floor(scale.yAtElevation(centreM - top)), yInLow = (int) Math.floor(scale.yAtElevation(centreM - inner));
            for (int y = yTop; y >= yIn; y--) seed(x, y, z);
            for (int y = Math.min(yInLow, yIn - 1); y >= yBottom; y--) seed(x, y, z);
        }

        private void seed(int x, int y, int z) {
            double e = (x + size / 2.0 - cx) * mpb, n = (z + size / 2.0 - cz) * mpb;
            double d = Math.hypot(Math.hypot(e, n), scale.elevationM(y + 0.5) - centreM);
            if (d > radiusM + diagM || !onPath(x, y, z)) return;
            seeds.add(x);
            seeds.add(y);
            seeds.add(z);
        }

        private void visit(int x, int y, int z, boolean seed) {
            long k = key(x, y, z);
            if (visited.contains(k) || !onPath(x, y, z)) return;
            visited.add(k);
            queue.add(x);
            queue.add(y);
            queue.add(z);
            double e = (x + size / 2.0 - cx) * mpb, n = (z + size / 2.0 - cz) * mpb, h = Math.hypot(e, n), el = scale.elevationM(y + 0.5);
            if (Math.hypot(h, el - centreM) <= radiusM + diagM) {
                pathSeeds.add(Math.atan2(n, e));
                pathSeeds.add(h);
                pathSeeds.add(el);
            }
        }

        /** Cells of the path under way right under the ground: azimuth, radius, elevation. */
        private final DoubleArrayList pathTops = new DoubleArrayList();

        private void noteTop(int x, int y, int z) {
            if (scale.elevationM(y + 1.5) < ground(x, z)) return;
            double e = (x + size / 2.0 - cx) * mpb, n = (z + size / 2.0 - cz) * mpb;
            pathTops.add(Math.atan2(n, e));
            pathTops.add(Math.hypot(e, n));
            pathTops.add(scale.elevationM(y + 0.5));
        }

        private void endPath() {
            if (!pathTops.isEmpty()) {
                roots.addAll(pathSeeds);
                tops.addAll(pathTops);
            }
            pathSeeds.clear();
            pathTops.clear();
            queue.clear();
            head = 0;
        }

        /** The sectors: as many as the ring's circumference at the ground holds cell diagonals. */
        private void finish() {
            double outer = 0;
            for (int i = 0; i < tops.size(); i += 3) outer = Math.max(outer, tops.getDouble(i + 1));
            int n = (int) Math.floor(2 * Math.PI * outer / (Math.sqrt(2) * dxM));
            if (n < 3) n = 0; // nothing a ring can be made of
            linked = new boolean[n];
            surfaceRadiusM = nan(n);
            surfaceM = nan(n);
            roofRadiusM = nan(n);
            roofM = nan(n);
            if (n == 0) return;
            for (int i = 0; i < tops.size(); i += 3) {
                int s = sector(tops.getDouble(i), n);
                double r = tops.getDouble(i + 1);
                if (!linked[s] || r > surfaceRadiusM[s]) {
                    surfaceRadiusM[s] = r;
                    surfaceM[s] = tops.getDouble(i + 2);
                }
                linked[s] = true;
            }
            for (int i = 0; i < roots.size(); i += 3) {
                int s = sector(roots.getDouble(i), n);
                double r = roots.getDouble(i + 1);
                if (!linked[s] || r <= roofRadiusM[s]) continue;
                roofRadiusM[s] = r;
                roofM[s] = roots.getDouble(i + 2);
            }
            // a linked sector with no root of its own (its path came in from a neighbour) leaves the body where its neighbours do
            for (int s = 0; s < n; s++) {
                if (!linked[s] || roofRadiusM[s] == roofRadiusM[s]) continue;
                for (int d = 1; d < n; d++) {
                    int a = Math.floorMod(s - d, n), b = Math.floorMod(s + d, n);
                    int from = roofRadiusM[a] == roofRadiusM[a] ? a : roofRadiusM[b] == roofRadiusM[b] ? b : -1;
                    if (from < 0) continue;
                    roofRadiusM[s] = roofRadiusM[from];
                    roofM[s] = roofM[from];
                    break;
                }
            }
        }

        private static int sector(double azimuthRad, int n) {
            double a = azimuthRad < 0 ? azimuthRad + 2 * Math.PI : azimuthRad;
            return Math.min(n - 1, (int) (a / (2 * Math.PI) * n));
        }

        private static long key(int x, int y, int z) {
            return ((long) x & 0x1FFFFF) << 42 | ((long) y & 0x1FFFFF) << 21 | (long) z & 0x1FFFFF;
        }
    }
}
