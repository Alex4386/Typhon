package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.RateStateFriction;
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
 * <p>Once a ring links, the block inside it is a piston (products plan P21.2; Segall &amp; Anderson
 * 2021): its weight, the body's pressure under it and rate-and-state friction on the ring move it
 * ({@link #advance}). Whether it drops in sudden events or sinks smoothly, or not at all, follows from
 * the friction and the body; nothing here chooses it.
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

    // ---- the piston (P21.2) ----

    /**
     * Slip rate at which the piston counts as slipping in an event (m/s): Segall &amp; Anderson (2021,
     * Materials and Methods) measure an event's duration as the time the slip rate is above 0.1 m/s.
     * A report threshold only: the equations do not read it.
     */
    static final double EVENT_MPS = 0.1;
    /**
     * Numerical scale of the slip rate near rest (m/s): the solver works in asinh(v / this), which is
     * ln(2v / this) for any slip rate that moves the block. Not physics: 1e-30 m/s is 3e-23 m a year.
     */
    private static final double V_SCALE = 1e-30;

    /** Drop of the block since its ring linked (m): the mean over the block for an arc. */
    double dropM;
    /** Slip rate of the block, down (m/s). */
    double vMPerS;
    /** ln of the friction state θ (θ in s); NaN until the piston started. */
    double psi = Double.NaN;
    /** The body's overpressure at the roof where the last advance left the piston (Pa); NaN before the first. */
    double lastPa = Double.NaN;
    /** Time the piston is behind the plumbing (s): what a spent budget left for the next step. */
    double owedS;
    /** Effective normal stress on the ring (Pa), averaged over its height: set when a trace finishes. */
    double sigmaPa = Double.NaN;
    /** An event under way: the drop at the end of the last one, the pressure it started at, its time above {@link #EVENT_MPS}. */
    boolean slipping;
    double markM, eventStartPa, eventS;
    /** The step the solver took last (s): where the next starts. Not saved. */
    private double dtNextS = Double.NaN;

    /** Drop of the block since its ring linked (m). */
    public double dropM() {
        return dropM;
    }

    /** Slip rate of the block (m/s, down). */
    public double slipRateMPerS() {
        return vMPerS;
    }

    /** Effective normal stress on the ring (Pa); NaN before a trace finished. */
    public double sigmaPa() {
        return sigmaPa;
    }

    /** The body could not give all the volume the block pressed into it: the drop and the pressure it left are taken back by that much. */
    void pressedShort(double dropM, double pressurePa) {
        this.dropM -= dropM;
        if (lastPa == lastPa) lastPa -= pressurePa;
    }

    /** Forgets the piston's motion: no ring holds it now. Its drop stays. */
    void stopPiston() {
        psi = lastPa = Double.NaN;
        vMPerS = owedS = 0;
        slipping = false;
        markM = dropM;
        dtNextS = Double.NaN;
    }

    /**
     * What the block over the body is and holds it, for one advance.
     *
     * @param radiusM  radius of the block (m): a vertical cylinder, as Segall &amp; Anderson's
     * @param heightM  its height, from where the ring leaves the body to the ground (m)
     * @param arcShare share of the ring that is linked: 1 for a closed ring, less for an arc, whose
     *                 hinge holds nothing (flagged)
     * @param capacityM3PerPa the body's β̄V: what it stores per Pa
     */
    record Block(double radiusM, double heightM, double arcShare, double crustDensityKgPerM3, double sigmaPa, double capacityM3PerPa,
                 RateStateFriction friction) {
        double areaM2() {
            return Math.PI * radiusM * radiusM;
        }

        boolean valid() {
            return radiusM > 0 && heightM > 0 && arcShare > 0 && crustDensityKgPerM3 > 0 && capacityM3PerPa > 0 && Double.isFinite(sigmaPa);
        }
    }

    /** One collapse event: the drop since the last one, the pressure it gave back, its time above {@link #EVENT_MPS}. */
    record Slip(double slipM, double pressurePa, double durationS) {}

    /**
     * Moves the block on over {@code spanS} of the body's time (Segall &amp; Anderson 2021, eqs. 1-4).
     * Per unit area of the ring:
     * <ul>
     *   <li>momentum: (R ρc / 2) dv/dt = −R p / (2L) − s τ, with p the body's overpressure at the roof
     *   (the block's weight is the lithostatic pressure under it) and s the linked share of the ring;</li>
     *   <li>pressure: the body drains as the plumbing drained it over the span (taken as linear from
     *   where the piston last left it to {@code endPa}), and each metre the block drops presses πR² of
     *   it into the body: + πR² u / (β̄V). That is eq. 2, with the conduit's own flow as its outflow;</li>
     *   <li>friction: {@link RateStateFriction}, aging law.</li>
     * </ul>
     * Backward Euler in (v, ψ) with Newton iterations; the step grows while the slip rate, the state
     * and the load change little, and is halved where they change more. Within the budget: what is
     * left is owed to the next call.
     *
     * <p>A piston that starts (its ring just linked) is at rest, and its ring has the state of a contact
     * as old as the span: the ring broke in it.
     *
     * @return the drop over this call (m)
     */
    double advance(double spanS, double endPa, Block k, StepBudget budget, java.util.function.Consumer<Slip> events) {
        if (!k.valid()) return 0;
        RateStateFriction fr = k.friction;
        double total = owedS + Math.max(0, spanS);
        if (!(total > 0)) return 0;
        if (lastPa != lastPa) lastPa = endPa;
        double pS = lastPa, dP = endPa - pS, u0 = dropM;
        double r = k.radiusM, mass = r * k.crustDensityKgPerM3 / 2, geo = r / (2 * k.heightM), share = k.arcShare;
        double kP = k.areaM2() / k.capacityM3PerPa, sigma = k.sigmaPa;
        if (psi != psi) {
            psi = Math.log(total);
            vMPerS = 0;
            markM = dropM;
        }
        // the load the steps resolve: a tenth of the direct effect's stress
        double loadStep = 0.1 * fr.a * Math.max(sigma, 1) * share;
        double t = 0, u = dropM, v = vMPerS, ps = psi;
        double dt = dtNextS == dtNextS ? Math.min(dtNextS, total) : total;
        while (t < total) {
            if (budget.spent()) break;
            dt = Math.min(dt, total - t);
            double tEnd = t + dt;
            double base = pS + dP * tEnd / total - kP * u0;
            // Newton in x = asinh(v / V_SCALE) and ψ
            double x = asinh(v / V_SCALE), y = ps;
            boolean ok = false;
            for (int it = 0; it < 80; it++) {
                double v1 = V_SCALE * Math.sinh(x), dvdx = V_SCALE * Math.cosh(x);
                double p = base + kP * (u + dt * v1);
                double tau = fr.tauPa(sigma, v1, y);
                double g1 = mass * (v1 - v) / dt + geo * p + share * tau;
                double g2 = (y - ps) / dt - Math.exp(-y) + Math.abs(v1) / fr.dcM;
                double j11 = (mass / dt + geo * kP * dt + share * fr.dTauDv(sigma, v1, y)) * dvdx;
                double j12 = share * fr.dTauDpsi(sigma, v1, y);
                double j21 = Math.signum(v1) / fr.dcM * dvdx;
                double j22 = 1 / dt + Math.exp(-y);
                double det = j11 * j22 - j12 * j21;
                if (!(det != 0) || !Double.isFinite(det)) break;
                double dx = Math.clamp((g1 * j22 - g2 * j12) / det, -4, 4), dy = Math.clamp((j11 * g2 - j21 * g1) / det, -4, 4);
                x -= dx;
                y -= dy;
                if (Math.abs(dx) < 1e-10 && Math.abs(dy) < 1e-10) {
                    ok = true;
                    break;
                }
            }
            budget.work(4);
            double v1 = V_SCALE * Math.sinh(x);
            boolean finite = Double.isFinite(x) && Double.isFinite(y);
            double dLnV = Math.abs(x - asinh(v / V_SCALE));
            // the state follows the slip rate within the step: its change is the slip rate's, which is bounded
            double dPsi = dt * Math.abs(v1) / fr.dcM > 5 ? 0 : Math.abs(y - ps);
            double dLoad = geo * Math.abs(kP * dt * v1 + dP * dt / total);
            if (!ok || !finite || dLnV > 0.25 || dPsi > 0.25 || dLoad > loadStep) {
                if (dt > 1e-6 || !ok || !finite) {
                    if (dt <= 1e-9) break; // cannot resolve it: left for the next call
                    dt *= 0.5;
                    continue;
                }
            }
            double uOld = u;
            u += dt * v1;
            v = v1;
            ps = y;
            t = tEnd;
            if (!slipping && v >= EVENT_MPS) {
                slipping = true;
                eventStartPa = pS + dP * (tEnd - dt) / total + kP * (uOld - u0);
                eventS = 0;
            }
            if (slipping) {
                if (v >= EVENT_MPS) {
                    eventS += dt;
                } else {
                    slipping = false;
                    events.accept(new Slip(u - markM, base + kP * u - eventStartPa, eventS));
                    markM = u;
                }
            }
            if (dLnV < 0.1 && dPsi < 0.1 && dLoad < 0.4 * loadStep) dt *= 2;
        }
        dtNextS = dt;
        dropM = u;
        vMPerS = v;
        psi = ps;
        lastPa = pS + dP * t / total + kP * (u - u0);
        owedS = total - t;
        return u - u0;
    }

    private static double asinh(double x) {
        double a = Math.abs(x);
        return Math.copySign(Math.log(a + Math.sqrt(a * a + 1)), x);
    }

    // ---- the floor (P21.3) ----

    /** Drop of the block booked into the ground's deformation so far (m): the floor follows {@link #dropM} by what is booked. */
    double bookedM;

    /**
     * Drop the block made outside events since the last event or the last call, once it is a whole
     * block or more (m), else 0: smooth sinking, which raises no {@link Slip}, counts by whole blocks
     * (owner question of P21.2, recommended answer). The next event's slip is measured from here.
     */
    double quietDrop(double blockM) {
        if (slipping || !(dropM - markM >= blockM)) return 0;
        double d = dropM - markM;
        markM = dropM;
        return d;
    }

    /** Drop booked into the ground's deformation (m). */
    public double bookedM() {
        return bookedM;
    }

    /**
     * Where the block's drop shows at the ground, for the ring as it is now: its outline round the
     * body's axis, and for an arc, the direction it tilts to. Null where nothing linked.
     *
     * @param axisX the body's axis (blocks)
     */
    Floor floor(double axisX, double axisZ, double metresPerBlock) {
        int n = linked.length;
        if (shape() == Shape.NONE || !(metresPerBlock > 0)) return null;
        double mean = surfaceRadiusM(), dx = 0, dz = 0;
        double[] radius = new double[n];
        for (int s = 0; s < n; s++) {
            radius[s] = linked[s] ? surfaceRadiusM[s] : mean;
            if (!linked[s]) continue;
            double az = (s + 0.5) / n * 2 * Math.PI;
            dx += Math.cos(az);
            dz += Math.sin(az);
        }
        double size = Math.hypot(dx, dz);
        boolean arc = shape() == Shape.ARC && size > 1e-9;
        return new Floor(axisX, axisZ, radius, arc ? dx / size : 0, arc ? dz / size : 0, mean, metresPerBlock);
    }

    /**
     * The block's drop at the ground, as a share of {@link #dropM} per column: 1 inside a closed ring
     * (a rigid piston), 0 outside it. For an arc (a trapdoor) the share falls linearly across the
     * block, from 2 at the arc's side to 0 at the hinge on the far side, 1 + s / R̄ with s the distance
     * toward the arc and R̄ the mean radius, so that its mean over the block is still 1 (flagged: the
     * hinge is a straight line at R̄ from the axis).
     *
     * <p>The outline is the ring at the ground, per sector, taken between sector centres by azimuth;
     * a sector that did not link has the mean radius. Azimuths as the trace's: from +x toward +z.
     *
     * @param dirX unit vector toward the arc, in blocks (x, z); 0, 0 for a closed ring
     */
    record Floor(double axisX, double axisZ, double[] radiusM, double dirX, double dirZ, double meanRadiusM, double metresPerBlock) {
        double maxRadiusM() {
            double m = 0;
            for (double r : radiusM) m = Math.max(m, r);
            return m;
        }

        double minRadiusM() {
            double m = Double.MAX_VALUE;
            for (double r : radiusM) m = Math.min(m, r);
            return m;
        }

        boolean valid() {
            return radiusM.length >= 3 && meanRadiusM > 0 && metresPerBlock > 0;
        }

        /** The outline's radius at an azimuth (m). */
        double radiusAt(double azimuthRad) {
            int n = radiusM.length;
            double a = azimuthRad < 0 ? azimuthRad + 2 * Math.PI : azimuthRad;
            double f = a / (2 * Math.PI) * n - 0.5;
            int i = (int) Math.floor(f);
            double t = f - i;
            return (1 - t) * radiusM[Math.floorMod(i, n)] + t * radiusM[Math.floorMod(i + 1, n)];
        }

        /** Whether a point in blocks (x, z) is inside the outline. */
        boolean inside(double x, double z) {
            double e = (x - axisX) * metresPerBlock, s = (z - axisZ) * metresPerBlock;
            return Math.hypot(e, s) < radiusAt(Math.atan2(s, e));
        }

        /** The share of the drop at a point in blocks (x, z). */
        double share(double x, double z) {
            double e = (x - axisX) * metresPerBlock, s = (z - axisZ) * metresPerBlock;
            if (!inside(x, z)) return 0;
            if (dirX == 0 && dirZ == 0) return 1;
            return Math.clamp(1 + (e * dirX + s * dirZ) / meanRadiusM, 0, 2);
        }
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
        o.addProperty("sigmaPa", sigmaPa == sigmaPa ? sigmaPa : -1);
        JsonObject piston = new JsonObject();
        piston.addProperty("dropM", dropM);
        piston.addProperty("vMPerS", vMPerS);
        piston.addProperty("started", psi == psi);
        piston.addProperty("psi", psi == psi ? psi : 0);
        piston.addProperty("lastPa", lastPa == lastPa ? lastPa : 0);
        piston.addProperty("owedS", owedS);
        piston.addProperty("slipping", slipping);
        piston.addProperty("markM", markM);
        piston.addProperty("eventStartPa", eventStartPa);
        piston.addProperty("eventS", eventS);
        piston.addProperty("bookedM", bookedM);
        o.add("piston", piston);
        return o;
    }

    static Caldera fromJson(JsonObject o) throws IOException {
        Json.keys(o, "caldera", "reservoir", "sectors", "sigmaPa", "piston");
        Caldera c = new Caldera(Json.int32(o, "reservoir"));
        double sigma = Json.number(o, "sigmaPa");
        c.sigmaPa = sigma < 0 ? Double.NaN : sigma;
        JsonObject piston = Json.object(o, "piston");
        Json.keys(piston, "caldera piston", "dropM", "vMPerS", "started", "psi", "lastPa", "owedS", "slipping", "markM", "eventStartPa", "eventS", "bookedM");
        c.dropM = Json.number(piston, "dropM");
        c.vMPerS = Json.number(piston, "vMPerS");
        boolean started = Json.bool(piston, "started");
        c.psi = started ? Json.number(piston, "psi") : Double.NaN;
        c.lastPa = started ? Json.number(piston, "lastPa") : Double.NaN;
        c.owedS = Json.number(piston, "owedS");
        c.slipping = Json.bool(piston, "slipping");
        c.markM = Json.number(piston, "markM");
        c.eventStartPa = Json.number(piston, "eventStartPa");
        c.eventS = Json.number(piston, "eventS");
        c.bookedM = Json.number(piston, "bookedM");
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
