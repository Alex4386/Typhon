package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.lava.LavaRheology;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.plumbing.CarapaceGas;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.DomeListener;
import me.alex4386.typhon.core.plumbing.MagmaCells;
import me.alex4386.typhon.core.plumbing.PdcListener;
import me.alex4386.typhon.core.plumbing.PlumbingEvent;
import me.alex4386.typhon.core.products.pdc.Pdc;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.platform.Keys;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The collapse of lava domes (products plan P17c): Voight &amp; Elsworth's (2000) sector block over a pressurized conduit.
 *
 * <p>The dome is the lava standing over a vent in its {@link LavaField}. A block of it is a sector of angle ξ about the
 * vent's axis, cut off by a planar basal surface that rises at α into the dome from the sector's toe at the dome's
 * margin, and by the sector's two radial sides. Its factor of safety (their equation, every term summed over the sector):
 *
 * <pre>
 *   F_s = [Σ c A + Σ (W cos α − δ W sin α − P) tan φ] / [W (sin α + δ cos α) + (F₁ + F₂) sin(ξ/2)]
 * </pre>
 *
 * W the block's weight, A its basal area, P the gas's uplift on the base, F₁ and F₂ the gas's push on its two sides
 * (each side's resultant along the bisector is F sin(ξ/2); their (4π F*_m/ξ) sin(ξ/2) is this for a block whose W, A
 * and P are taken for the whole ring), δ the pseudo-static shaking in g. F_s ≤ 1 fails. The normal force under each
 * column is not let below 0 (flag: the paper's sum lets the gas lift a part of the base off and count it as negative
 * friction).
 *
 * <ul>
 * <li>Strength: Mohr–Coulomb, as Voight &amp; Elsworth take it: where the base runs through the carapace (the lava
 * field's crust), a fractured, frictional solid, c = 0, φ = 60°; through the hot core, c = 0.5 MPa, φ = 25°, their
 * assumption for hot dome lava with residual melt. Both flagged.</li>
 * <li>Gas: {@link CarapaceGas}, the pressure under the conduit's plug diffusing into a hemispherical shell from the
 * conduit's radius a to the dome's equivalent radius b (the hemisphere of the pile's volume), κ = k E/μ with their
 * 0.1 mD and 10 GPa and the conduit's gas viscosity (flag).</li>
 * <li>Shaking: the plug's slips (P17a) shake the dome with the plug's largest acceleration, spreading as 1/r from the
 * plug's margin to the block's centre (flag: geometric spreading of body waves, no attenuation law read), only in the
 * step of the slip (their inverted spikes, fig. 3).</li>
 * <li>Search: for each of {@link #SECTORS} bisectors, every plane from {@link #ALPHA_MIN_DEG} to {@link #ALPHA_MAX_DEG};
 * the sector and plane of the lowest F_s is the critical one.</li>
 * </ul>
 *
 * <p>Where that is ≤ 1, the block goes: its lava is taken off the field ({@link LavaField#remove}). The part of each
 * column within the crust is the cooled carapace: it piles up as talus of the dome's own rock at the sector's toe, a
 * wedge at the angle of repose (flag). The part below is the hot core: it runs as a dense density current from the toe
 * ({@link Pdc#collapse}), entering with what is left of its fall to the toe after the plane's friction, over the time it
 * slides. A {@link PlumbingEvent.DomeCollapse} is raised. The dome then weighs less on the plug, which lowers its static and
 * failure limits ({@code DomePlug.loadPa}): a large collapse can set off a Vulcanian explosion (P17b).
 *
 * <p>Cost: a dome is looked at again only when it was woken: its height at the vent moved, the gas in it moved, or the
 * plug slipped. Each look is a resumable job in the products' apply phase: a snapshot of at most
 * {@link #GRID}+1 squared columns, then about {@link #SECTORS} × 40 planes over it, then the removal over the block's
 * columns, each piece counted in the budget.
 *
 * <p>Used on the world's thread only. Not saved: a dome is looked at again after a load (flag).
 */
public final class DomeCollapse implements DomeListener {
    /** What the collapses read of the world. */
    public interface World {
        /** The lava field of a volcano's vent, or null. */
        LavaField field(long uid, String vent);

        /** The ground's floor block at a column (a deposit's {@code floorY}), or {@link HostWorld#UNKNOWN}. */
        int floorY(int x, int z);

        /** The world's clock (s). */
        double clockS();
    }

    /** Sector angle ξ (rad): a quarter of the dome. Voight &amp; Elsworth give no value; flagged. */
    public static final double SECTOR_RAD = Math.PI / 2;
    /** Bisectors looked at, evenly round the vent: numerical. */
    public static final int SECTORS = 8;
    /** Planes looked at (°): from, to and by. Numerical. */
    public static final double ALPHA_MIN_DEG = 6, ALPHA_MAX_DEG = 84, ALPHA_STEP_DEG = 2;
    /** Strength of the hot core: Voight &amp; Elsworth's assumption for hot dome lava, c 0.5 MPa, φ 25°. Flagged. */
    public static final double CORE_COHESION_PA = 0.5e6, CORE_FRICTION_DEG = 25;
    /** Strength of the fractured carapace: Voight &amp; Elsworth's frictional, interlocked solid, c 0, φ 60°. Flagged. */
    public static final double CARAPACE_COHESION_PA = 0, CARAPACE_FRICTION_DEG = 60;
    /** Permeability of the dome rock (m²; 0.1 mD) and its deformation modulus (Pa): Voight &amp; Elsworth's. Flagged. */
    public static final double DOME_PERMEABILITY_M2 = 1e-16, DOME_MODULUS_PA = 1e10;
    /** Intervals of the snapshot's side: numerical. */
    public static final int GRID = 64;
    /** Numerical: a share by which the dome's height at the vent or the gas in it moves before it is looked at again. */
    public static final double WAKE_SHARE = 0.01;
    /** Numerical: least gas pressure change that wakes a dome (Pa). */
    static final double WAKE_MIN_PA = 1e4;
    /** Numerical: points of the gas's pressure table over the radius. */
    static final int TABLE = 256;
    /** Numerical: sub-samples up each side's column. */
    static final int FACE_SAMPLES = 4;
    /** Numerical: the farthest the snapshot reaches from the vent (blocks). */
    static final int MAX_REACH_BLOCKS = 512;

    private final DepositLedger ledger;
    private final World world;
    private Pdc pdc;
    private PdcListener.Events events = (uid, e) -> {};
    private final Map<Key, Dome> domes = new LinkedHashMap<>();

    // books
    /** Collapses, and what they took (m³), handed to the currents (kg) and booked as talus (m³). */
    public long collapses, sweeps;
    public double removedM3, hotM3, hotKg, talusM3;

    public DomeCollapse(DepositLedger ledger, World world) {
        this.ledger = ledger;
        this.world = world;
    }

    /** Where the hot cores go. */
    public void pdc(Pdc pdc) {
        this.pdc = pdc;
    }

    @Override
    public void events(PdcListener.Events events) {
        this.events = events == null ? (uid, e) -> {} : events;
    }

    record Key(long uid, String vent) {}

    /** Domes looked after now. */
    public int domes() {
        return domes.size();
    }

    /** The first dome looked after, or null (tests). */
    Dome first() {
        return domes.isEmpty() ? null : domes.values().iterator().next();
    }

    // ---- the plumbing's steps ----

    @Override
    public void step(long uid, ConduitState c, double nowS, double shakeMPerS2, ConduitConfig config, GeoScale scale) {
        // a dome: stiff lava piled over the vent (the classifier's rule), or a plug under it
        VentOutput o = c.lastOutput;
        boolean stiff = c.plug != null || o != null && !(o.fragmentationDepthM > 0) && o.exitViscosityPaS >= EruptionClassifier.VISCOUS_MAGMA_PA_S;
        watch(uid, c.vent, c.ventX, c.ventY, c.ventZ, stiff, c.radiusM, kappa(config.gasViscosityPaS), c.carapace, nowS, shakeMPerS2, scale);
    }

    /** κ = k E/μ of the dome rock (m²/s): {@link #DOME_PERMEABILITY_M2}, {@link #DOME_MODULUS_PA} and the gas's viscosity. */
    public static double kappa(double gasViscosityPaS) {
        return DOME_PERMEABILITY_M2 * DOME_MODULUS_PA / Math.max(1e-9, gasViscosityPaS);
    }

    /**
     * A vent's step: the dome over it is looked after from when stiff lava ({@code stiff}) stands at least a block over it,
     * until no lava stands there; it is woken where its height, its gas or the plug's shaking moved.
     */
    void watch(long uid, String vent, int x, int y, int z, boolean stiff, double cavityM, double kappa, CarapaceGas gas, double nowS,
               double shakeMPerS2, GeoScale scale) {
        Key key = new Key(uid, vent);
        Dome d = domes.get(key);
        LavaField field = world.field(uid, vent);
        double h = field != null ? field.standingM(x, z) : 0;
        if (d == null) {
            if (!stiff || field == null || !(h >= field.blockM()) || !(cavityM > 0)) return;
            d = new Dome(key, x, y, z);
            domes.put(key, d);
            d.due = true;
        } else if (field == null || !(h > 0)) {
            if (d.job == null) domes.remove(key);
            return;
        }
        d.scale = scale;
        if (cavityM > 0) d.cavityM = cavityM;
        d.kappa = kappa;
        d.steps = gas.copy(d.times, d.deltas);
        d.nowS = nowS;
        d.pressurePa = gas.pressurePa();
        if (shakeMPerS2 > 0) {
            d.shake = Math.max(d.shake, shakeMPerS2);
            d.due = true;
        }
        if (Math.abs(h - d.sweptH) > WAKE_SHARE * Math.max(d.sweptH, field.blockM())) d.due = true;
        double indicator = d.gasIndicator();
        if (Math.abs(indicator - d.sweptGas) > Math.max(WAKE_MIN_PA, WAKE_SHARE * Math.abs(d.pressurePa))) d.due = true;
    }

    // ---- the engine's step ----

    /** Looks at the woken domes and lets go what fails, within the budget. */
    public void step(double clockS, StepBudget budget) {
        if (domes.isEmpty()) return;
        ArrayList<Dome> list = new ArrayList<>(domes.values());
        for (Dome d : list) {
            if (budget.spent()) return;
            if (d.job == null && d.due) {
                LavaField field = world.field(d.key.uid(), d.key.vent());
                if (field == null) {
                    domes.remove(d.key);
                    continue;
                }
                d.due = false;
                d.job = new Sweep(d, field);
                d.sweptH = field.standingM(d.x, d.z);
                d.sweptGas = d.gasIndicator();
                d.sweptShake = d.shake;
                d.shake = 0;
            }
            if (d.job != null && d.job.step(budget)) d.job = null;
        }
    }

    // ---- a dome ----

    static final class Dome {
        final Key key;
        final int x, y, z;
        GeoScale scale;
        double cavityM, kappa, nowS, pressurePa;
        final double[] times = new double[CarapaceGas.MAX_STEPS], deltas = new double[CarapaceGas.MAX_STEPS];
        int steps;
        /** Shaking owed to the next look (m/s²). */
        double shake, sweptShake;
        boolean due;
        double sweptH = Double.NaN, sweptGas = Double.NaN, radiusM, outerM;
        Sweep job;

        Dome(Key key, int x, int y, int z) {
            this.key = key;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        /** The gas's pressure at a third and two thirds of the way through the dome last looked at: what wakes it. */
        double gasIndicator() {
            double b = outerM > cavityM ? outerM : 3 * cavityM;
            double a = cavityM;
            return CarapaceGas.pressurePa(times, deltas, steps, a + (b - a) / 3, a, b, kappa, nowS)
                    + CarapaceGas.pressurePa(times, deltas, steps, a + 2 * (b - a) / 3, a, b, kappa, nowS);
        }
    }

    /** The snapshot of a dome: columns on a square lattice of spacing {@code s} centred on the vent, heights from the vent's floor. */
    static final class Grid {
        final int n, centre;
        final double s;
        final double[] floor, top, crust, density, coreC, silica, porosity;
        final boolean[] lava;

        Grid(int n, double s) {
            this.n = n;
            this.s = s;
            this.centre = (n - 1) / 2;
            int c = n * n;
            floor = new double[c];
            top = new double[c];
            crust = new double[c];
            density = new double[c];
            coreC = new double[c];
            silica = new double[c];
            porosity = new double[c];
            lava = new boolean[c];
        }

        int index(int i, int j) {
            return j * n + i;
        }

        /** The sample nearest to an offset (m) from the vent, or −1 off the grid. */
        int nearest(double dx, double dz) {
            int i = centre + (int) Math.round(dx / s), j = centre + (int) Math.round(dz / s);
            return i < 0 || j < 0 || i >= n || j >= n ? -1 : index(i, j);
        }

        /** Equivalent hemisphere radius of the lava's volume over the floor (m). */
        double outerRadiusM() {
            double v = 0;
            for (int k = 0; k < lava.length; k++) if (lava[k]) v += Math.max(0, top[k] - floor[k]) * s * s;
            return Math.cbrt(3 * v / (2 * Math.PI));
        }
    }

    /** The gas's pressure against the distance from the cavity's centre, tabulated for one look. */
    static final class GasTable {
        final double step;
        final double[] p = new double[TABLE + 1];

        GasTable(double[] times, double[] deltas, int steps, double a, double b, double kappa, double nowS) {
            step = b / TABLE;
            for (int i = 0; i <= TABLE; i++) p[i] = CarapaceGas.pressurePa(times, deltas, steps, i * step, a, b, kappa, nowS);
        }

        double at(double r) {
            if (!(step > 0)) return 0;
            double f = r / step;
            if (f >= TABLE) return 0;
            int i = (int) f;
            double t = f - i;
            return p[i] * (1 - t) + p[i + 1] * t;
        }
    }

    /** One plane's sums for a sector: F_s = (n0 − δ n1)/(d0 + δ d1). */
    static final class Plane {
        double n0, n1, d0, d1, weightN, centroidM, toeM, toeFloorM, heightM, tanPhi;
        int samples;

        double factor(double delta) {
            double den = d0 + delta * d1;
            return den > 0 ? (n0 - delta * n1) / den : Double.POSITIVE_INFINITY;
        }
    }

    /**
     * A sector's plane over a snapshot: its sums. {@code theta} the bisector (rad), {@code alpha} the plane's inclination.
     * Returns false where the sector holds no lava.
     */
    static boolean plane(Grid g, GasTable gas, double theta, double alpha, Plane out) {
        out.n0 = out.n1 = out.d0 = out.d1 = out.weightN = out.centroidM = out.heightM = out.tanPhi = 0;
        out.samples = 0;
        double cx = Math.cos(theta), cz = Math.sin(theta), half = SECTOR_RAD / 2, cosHalf = Math.cos(half);
        // the toe: the last lava along the bisector from the vent
        double toe = -1, toeFloor = 0;
        int steps = g.centre + 1;
        for (int m = 0; m <= steps * 2; m++) {
            double r = m * g.s * 0.5;
            int k = g.nearest(r * cx, r * cz);
            if (k < 0) break;
            if (g.lava[k]) {
                toe = r + g.s * 0.5;
                toeFloor = g.floor[k];
            } else if (toe >= 0 && r > toe) {
                break;
            }
        }
        if (!(toe > 0)) return false;
        out.toeM = toe;
        out.toeFloorM = toeFloor;
        double tanA = Math.tan(alpha), sinA = Math.sin(alpha), cosA = Math.cos(alpha), area = g.s * g.s, baseArea = area / cosA;
        double tanCore = Math.tan(Math.toRadians(CORE_FRICTION_DEG)), tanCarapace = Math.tan(Math.toRadians(CARAPACE_FRICTION_DEG));
        double weight = 0, moment = 0, height = 0, phiSum = 0;
        for (int j = 0; j < g.n; j++) {
            double dz = (j - g.centre) * g.s;
            for (int i = 0; i < g.n; i++) {
                int k = g.index(i, j);
                if (!g.lava[k]) continue;
                double dx = (i - g.centre) * g.s, r = Math.hypot(dx, dz), along = dx * cx + dz * cz;
                if (r > 0 && along < r * cosHalf - 1e-9) continue; // outside the sector
                double zp = toeFloor + (toe - along) * tanA, base = Math.max(zp, g.floor[k]), thick = g.top[k] - base;
                if (!(thick > 0)) continue;
                double w = g.density[k] * Magma.GRAVITY * thick * area;
                boolean carapace = g.top[k] - base <= g.crust[k];
                double c = carapace ? CARAPACE_COHESION_PA : CORE_COHESION_PA, tanPhi = carapace ? tanCarapace : tanCore;
                double uplift = gas.at(Math.hypot(r, base)) * baseArea;
                out.n0 += c * baseArea + Math.max(0, w * cosA - uplift) * tanPhi;
                // the shaking's share: only while the normal force stays above 0 (as the clamp above)
                if (w * cosA - uplift > 0) out.n1 += w * sinA * tanPhi;
                weight += w;
                moment += w * r;
                height += w * (base + thick / 2 - toeFloor);
                phiSum += w * tanPhi;
                out.samples++;
            }
        }
        if (!(weight > 0)) return false;
        // the gas on the sector's two sides
        double sides = 0;
        for (int sgn = -1; sgn <= 1; sgn += 2) {
            double ang = theta + sgn * half, sx = Math.cos(ang), sz = Math.sin(ang);
            for (int m = 0; m < steps * 2; m++) {
                double r = (m + 0.5) * g.s;
                int k = g.nearest(r * sx, r * sz);
                if (k < 0) break;
                if (!g.lava[k]) continue;
                double along = r * cosHalf, zp = toeFloor + (toe - along) * tanA, base = Math.max(zp, g.floor[k]), span = g.top[k] - base;
                if (!(span > 0)) continue;
                double dz = span / FACE_SAMPLES;
                for (int q = 0; q < FACE_SAMPLES; q++) sides += gas.at(Math.hypot(r, base + (q + 0.5) * dz)) * dz * g.s;
            }
        }
        out.d0 = weight * sinA + sides * Math.sin(half);
        out.d1 = weight * cosA;
        out.weightN = weight;
        out.centroidM = moment / weight;
        out.heightM = height / weight;
        out.tanPhi = phiSum / weight;
        return true;
    }

    /** The critical plane of a snapshot: its sector, angle and factor of safety under {@code shakeMPerS2} at the plug's margin. */
    record Critical(int sector, double alpha, double factor, double delta) {}

    /** The shaking at the block's centre (in g): the plug's acceleration spread as 1/r from its margin. */
    static double delta(double shakeMPerS2, double cavityM, double centroidM) {
        if (!(shakeMPerS2 > 0)) return 0;
        return shakeMPerS2 / Magma.GRAVITY * Math.min(1, cavityM / Math.max(cavityM, centroidM));
    }

    /** Every sector and plane of a snapshot in one go (tests; the world's looks go piece by piece in {@link Sweep}). */
    static Critical critical(Grid g, GasTable gas, double shakeMPerS2, double cavityM) {
        Plane p = new Plane();
        Critical best = null;
        int planes = planes();
        for (int s = 0; s < SECTORS; s++) {
            for (int a = 0; a < planes; a++) {
                double alpha = alphaRad(a);
                if (!plane(g, gas, theta(s), alpha, p)) continue;
                double delta = delta(shakeMPerS2, cavityM, p.centroidM), f = p.factor(delta);
                if (best == null || f < best.factor) best = new Critical(s, alpha, f, delta);
            }
        }
        return best;
    }

    static int planes() {
        return (int) Math.round((ALPHA_MAX_DEG - ALPHA_MIN_DEG) / ALPHA_STEP_DEG) + 1;
    }

    static double alphaRad(int a) {
        return Math.toRadians(ALPHA_MIN_DEG + a * ALPHA_STEP_DEG);
    }

    static double theta(int s) {
        return 2 * Math.PI * s / SECTORS;
    }

    // ---- a look at one dome, piece by piece ----

    final class Sweep {
        private final Dome d;
        private final LavaField field;
        private final LavaField.MoltenRead read = new LavaField.MoltenRead();
        private int phase, row, sector, angle;
        private double reachM;
        private Grid grid;
        private GasTable gas;
        private final Plane plane = new Plane();
        private Critical best;
        private Plane bestPlane;
        // the removal
        private int x0, z0, x1, z1, rx, rz;
        private double tanA, cx, cz, toeFloorAbs, ventFloor;
        private double takenM3, hotM3, carapaceM3, hotKgSum, hotHeat, hotSilica, carapaceSilica, densitySum;
        private double carapaceTemp;

        Sweep(Dome d, LavaField field) {
            this.d = d;
            this.field = field;
            double h = Math.max(field.blockM(), field.standingM(d.x, d.z));
            reachM = Math.max(d.radiusM * 1.25, Math.max(8 * field.blockM(), 4 * h));
        }

        /** @return true when done */
        boolean step(StepBudget budget) {
            while (!budget.spent()) {
                switch (phase) {
                    case 0 -> start();
                    case 1 -> {
                        if (snapshotRow(budget)) phase = 2;
                    }
                    case 2 -> {
                        if (!grown()) return true;
                    }
                    case 3 -> {
                        if (search(budget)) {
                            if (best == null || best.factor() > 1) {
                                finishLook();
                                return true;
                            }
                            startRemoval();
                        }
                    }
                    case 4 -> {
                        if (removeRow(budget)) {
                            book();
                            return true;
                        }
                    }
                    default -> {
                        return true;
                    }
                }
            }
            return false;
        }

        private void start() {
            double block = field.blockM();
            int stride = Math.max(1, (int) Math.ceil(2 * reachM / GRID / block));
            int half = (int) Math.ceil(reachM / (stride * block));
            grid = new Grid(2 * half + 1, stride * block);
            row = 0;
            phase = 1;
            if (field.readMolten(Keys.column(d.x, d.z), read)) ventFloor = (read.base + 1) * block;
            else ventFloor = (d.y + 1) * block;
        }

        private boolean snapshotRow(StepBudget budget) {
            double block = field.blockM();
            int stride = (int) Math.round(grid.s / block);
            for (; row < grid.n; row++) {
                if (budget.spent()) return false;
                int z = d.z + (row - grid.centre) * stride;
                for (int i = 0; i < grid.n; i++) {
                    int x = d.x + (i - grid.centre) * stride, k = grid.index(i, row);
                    if (field.readMolten(Keys.column(x, z), read) && read.h > 0) {
                        grid.lava[k] = true;
                        grid.floor[k] = (read.base + 1) * block - ventFloor;
                        grid.top[k] = grid.floor[k] + read.h;
                        grid.crust[k] = read.crustM;
                        grid.coreC[k] = read.coreC;
                        grid.silica[k] = read.silicaWt;
                        grid.porosity[k] = read.porosity;
                        grid.density[k] = field.config.densityKgPerM3 * (1 - Math.clamp(read.porosity, 0, 1));
                    }
                }
                budget.work(grid.n);
            }
            return true;
        }

        /** Whether the snapshot holds the dome: lava a block thick at its edge asks for a wider one. False: nothing to look at. */
        private boolean grown() {
            double block = field.blockM();
            boolean edge = false;
            for (int t = 0; t < grid.n && !edge; t++) {
                int[] ks = {grid.index(t, 0), grid.index(t, grid.n - 1), grid.index(0, t), grid.index(grid.n - 1, t)};
                for (int k : ks) if (grid.lava[k] && grid.top[k] - grid.floor[k] >= block) edge = true;
            }
            if (edge && reachM * 2 <= MAX_REACH_BLOCKS * block) {
                reachM *= 2;
                phase = 0;
                return true;
            }
            double b = grid.outerRadiusM();
            d.outerM = b;
            if (!(b > d.cavityM) || !(d.cavityM > 0)) {
                finishLook();
                return false;
            }
            gas = new GasTable(d.times, d.deltas, d.steps, d.cavityM, b, d.kappa, d.nowS);
            sector = angle = 0;
            best = null;
            phase = 3;
            return true;
        }

        private boolean search(StepBudget budget) {
            int planes = planes();
            for (; sector < SECTORS; sector++, angle = 0) {
                for (; angle < planes; angle++) {
                    if (budget.spent()) return false;
                    double alpha = alphaRad(angle);
                    boolean any = plane(grid, gas, theta(sector), alpha, plane);
                    budget.work(Math.max(1, grid.n * grid.n / 16));
                    if (!any) continue;
                    double delta = delta(d.sweptShake, d.cavityM, plane.centroidM), f = plane.factor(delta);
                    if (best == null || f < best.factor()) {
                        best = new Critical(sector, alpha, f, delta);
                        if (bestPlane == null) bestPlane = new Plane();
                        copy(plane, bestPlane);
                    }
                }
            }
            return true;
        }

        private void finishLook() {
            sweeps++;
            d.radiusM = grid != null ? grid.centre * grid.s : d.radiusM;
            phase = 5;
        }

        private void startRemoval() {
            double block = field.blockM();
            double theta = theta(best.sector());
            cx = Math.cos(theta);
            cz = Math.sin(theta);
            tanA = Math.tan(best.alpha());
            toeFloorAbs = bestPlane.toeFloorM;
            int reach = (int) Math.ceil(bestPlane.toeM / block) + 1;
            x0 = d.x - reach;
            z0 = d.z - reach;
            x1 = d.x + reach;
            z1 = d.z + reach;
            rz = z0;
            phase = 4;
        }

        private boolean removeRow(StepBudget budget) {
            double block = field.blockM(), area = block * block, cosHalf = Math.cos(SECTOR_RAD / 2);
            for (; rz <= z1; rz++) {
                if (budget.spent()) return false;
                double dz = (rz - d.z) * block;
                for (rx = x0; rx <= x1; rx++) {
                    double dx = (rx - d.x) * block, r = Math.hypot(dx, dz), along = dx * cx + dz * cz;
                    if (r > 0 && along < r * cosHalf - 1e-9) continue;
                    if (!field.readMolten(Keys.column(rx, rz), read) || !(read.h > 0)) continue;
                    double floor = (read.base + 1) * block - ventFloor, top = floor + read.h;
                    double zp = toeFloorAbs + (bestPlane.toeM - along) * tanA, base = Math.max(zp, floor), thick = top - base;
                    if (!(thick > 0)) continue;
                    double crustPart = Math.min(thick, read.crustM);
                    double taken = field.remove(rx, rz, thick * area);
                    if (!(taken > 0)) continue;
                    double carapace = Math.min(taken, crustPart * area), hot = taken - carapace;
                    double density = field.config.densityKgPerM3 * (1 - Math.clamp(read.porosity, 0, 1));
                    takenM3 += taken;
                    carapaceM3 += carapace;
                    carapaceSilica += carapace * read.silicaWt;
                    // the carapace's mean temperature: linear from the solidus at its base to the air at its top (flag)
                    carapaceTemp += carapace * 0.5 * (LavaRheology.solidusC(read.silicaWt) + read.airC);
                    hotM3 += hot;
                    hotKgSum += hot * density;
                    hotHeat += hot * density * read.coreC;
                    hotSilica += hot * density * read.silicaWt;
                    densitySum += hot * density * density;
                }
                budget.work(x1 - x0 + 1);
            }
            return true;
        }

        /** The block's books: talus at its toe, its hot core to the currents, the event. */
        private void book() {
            finishLook();
            d.due = true; // the dome changed: look again
            if (!(takenM3 > 0)) return;
            double block = field.blockM(), now = world.clockS();
            int toeX = d.x + (int) Math.round(cx * bestPlane.toeM / block), toeZ = d.z + (int) Math.round(cz * bestPlane.toeM / block);
            int toeY = (int) Math.floor((toeFloorAbs + ventFloor) / block) - 1;
            collapses++;
            removedM3 += takenM3;
            if (carapaceM3 > 0) talus(toeX, toeY, toeZ, carapaceM3, carapaceSilica / carapaceM3, carapaceTemp / carapaceM3, now);
            double tanPhi = bestPlane.tanPhi, sinA = Math.sin(best.alpha()), cosA = Math.cos(best.alpha());
            double drop = Math.max(0, bestPlane.heightM);
            DomeCollapse.this.hotM3 += hotM3;
            hotKg += hotKgSum;
            if (hotKgSum > 0 && pdc != null) {
                // what is left of the fall to the toe after the plane's friction, and the time of the slide
                double fall = drop * Math.max(0, 1 - tanPhi / Math.tan(best.alpha()));
                double accel = Magma.GRAVITY * (sinA - cosA * tanPhi);
                double duration = accel > 0 && sinA > 0 ? Math.sqrt(2 * (drop / sinA) / accel) : Math.sqrt(2 * Math.max(drop, block) / Magma.GRAVITY);
                double magmaDensity = densitySum / hotKgSum, silica = hotSilica / hotKgSum;
                pdc.collapse(d.key.uid(), d.key.vent(), toeX, toeY, toeZ, d.scale, hotKgSum, Math.max(duration, 1), fall, hotHeat / hotKgSum,
                        magmaDensity, field.config.specificHeatJPerKgK, silica, true);
            }
            events.event(d.key.uid(), new PlumbingEvent.DomeCollapse(d.key.vent(), toeX, toeY, toeZ, takenM3, hotKgSum, carapaceM3,
                    best.factor(), Math.toDegrees(best.alpha()), d.pressurePa, best.delta()));
        }

        /**
         * Talus of {@code m3} at the toe: a wedge against the dome at the angle of repose over the sector's arc beyond the
         * toe, thickest at the toe and thinning to nothing at its foot, all of the volume booked (flag: no bulking).
         */
        private void talus(int toeX, int toeY, int toeZ, double m3, double silica, double tempC, double now) {
            double block = field.blockM(), area = block * block, half = SECTOR_RAD / 2, cosHalf = Math.cos(half);
            double tanRepose = Math.tan(Math.toRadians(AshDeposits.REPOSE_DRY_DEG)), toe = bestPlane.toeM;
            // the apron's width w: ξ/2 ((t + w)² − t²) · w tan β / 3 = V (a wedge falling linearly to 0 over w)
            double lo = 0, hi = Math.max(block, Math.cbrt(m3)) * 4;
            while (apron(hi, toe, half, tanRepose) < m3) hi *= 2;
            for (int i = 0; i < 60; i++) {
                double mid = 0.5 * (lo + hi);
                if (apron(mid, toe, half, tanRepose) < m3) lo = mid;
                else hi = mid;
            }
            double width = Math.max(hi, block);
            int reach = (int) Math.ceil((toe + width) / block) + 1;
            BlockKind kind = MagmaCells.law(silica);
            // weights first, so that what is booked sums to the volume exactly
            double total = 0;
            for (int pass = 0; pass < 2; pass++) {
                double scale = pass == 0 ? 0 : m3 / total;
                for (int z = d.z - reach; z <= d.z + reach; z++) {
                    double dz = (z - d.z) * block;
                    for (int x = d.x - reach; x <= d.x + reach; x++) {
                        double dx = (x - d.x) * block, r = Math.hypot(dx, dz), along = dx * cx + dz * cz;
                        if (r < toe || r > toe + width || along < r * cosHalf - 1e-9) continue;
                        double w = 1 - (r - toe) / width;
                        if (!(w > 0)) continue;
                        if (pass == 0) {
                            total += w * area;
                            continue;
                        }
                        int floor = world.floorY(x, z);
                        if (floor == HostWorld.UNKNOWN) floor = toeY;
                        ledger.book(x, z, floor, w * scale, block, kind, DepositGround.Source.AVALANCHE, silica, tempC, now, false);
                    }
                }
                if (pass == 0 && !(total > 0)) {
                    // the sector's arc holds no column at this resolution: all of it at the toe
                    ledger.book(toeX, toeZ, toeY, m3 / area, block, kind, DepositGround.Source.AVALANCHE, silica, tempC, now, false);
                    talusM3 += m3;
                    return;
                }
            }
            talusM3 += m3;
        }
    }

    /** Volume of a talus wedge of width w at the angle of repose over an arc of half angle {@code half} beyond radius {@code toe}. */
    static double apron(double w, double toe, double half, double tanRepose) {
        // thickness w tanβ (1 − (r − t)/w) over r from t to t + w, times the arc 2·half·r
        double h = w * tanRepose;
        // ∫ h (1 − (r − t)/w) 2 half r dr = 2 half h [w t/2 + w²/6]
        return 2 * half * h * (w * toe / 2 + w * w / 6);
    }

    private static void copy(Plane from, Plane to) {
        to.n0 = from.n0;
        to.n1 = from.n1;
        to.d0 = from.d0;
        to.d1 = from.d1;
        to.weightN = from.weightN;
        to.centroidM = from.centroidM;
        to.toeM = from.toeM;
        to.toeFloorM = from.toeFloorM;
        to.heightM = from.heightM;
        to.tanPhi = from.tanPhi;
        to.samples = from.samples;
    }
}
