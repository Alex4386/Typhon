package me.alex4386.typhon.core.water;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.field.Iapws97;
import me.alex4386.typhon.core.field.WaterViscosity;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.products.flank.Bishop3D;
import me.alex4386.typhon.core.products.flank.FlankColumns;
import me.alex4386.typhon.core.products.flank.TrialSurface;
import me.alex4386.typhon.core.settings.GeoScale;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * Thermal pressurisation of pore water (products plan P22d): Rice (2006) eq. 10–11 and the Lee &amp; Delaney Green's
 * function (eq. B3), Reid's (2004) far-field pressurisation, the water's properties (IAPWS-IF97, IAPWS 2008), and what
 * it does to a flank's factor of safety.
 */
class ThermalPressureTest {
    static final double YEAR = 365.25 * 86400;

    // ---- the water ----

    /** α_v and κ_T from IF97's Gibbs energy: water at 25 °C and 0.1 MPa (IAPWS-95: 2.57e-4 /K, 4.52e-10 /Pa). */
    @Test
    void expansivityOfLiquidWaterAtRoomConditions() {
        double[] out = new double[3];
        Iapws97.expansivity(0.1e6, 298.15, out);
        assertEquals(2.57e-4, out[Iapws97.ALPHA], 0.02e-4);
        assertEquals(4.52e-10, out[Iapws97.KAPPA], 0.03e-10);
        assertEquals(997.0, out[Iapws97.DENSITY], 0.5);
    }

    /** Rice (2006) table 2, water at 70 MPa and 210 °C: λ_f 1.08e-3 /K, β_f 0.64e-9 /Pa, η_f 1.48e-4 Pa·s. */
    @Test
    void waterAtRicesFaultConditions() {
        double[] out = new double[3];
        Iapws97.expansivity(70e6, 483.15, out);
        assertEquals(1.08e-3, out[Iapws97.ALPHA], 0.03 * 1.08e-3);
        assertEquals(0.64e-9, out[Iapws97.KAPPA], 0.03 * 0.64e-9);
        // Rice took η from Keenan et al.'s (1978) steam tables; IAPWS 2008 gives 3 % less there
        assertEquals(1.48e-4, WaterViscosity.viscosityPaS(483.15, out[Iapws97.DENSITY]), 0.04 * 1.48e-4);
    }

    /** Steam: close to an ideal gas at low pressure, α ≈ 1/T, κ ≈ 1/p. */
    @Test
    void expansivityOfSteam() {
        double[] out = new double[3];
        Iapws97.expansivity(0.1e6, 573.15, out);
        assertEquals(1 / 573.15, out[Iapws97.ALPHA], 0.02 / 573.15);
        assertEquals(1 / 0.1e6, out[Iapws97.KAPPA], 0.02 / 0.1e6);
    }

    /** IAPWS R12-08 table 4, μ2 = 1: the verification values to 1e-6 relative. */
    @Test
    void viscosityReproducesTheReleasesTable() {
        double[][] table = {{298.15, 998, 889.735100}, {298.15, 1200, 1437.649467}, {373.15, 1000, 307.883622}, {433.15, 1, 14.538324},
                {433.15, 1000, 217.685358}, {873.15, 1, 32.619287}, {873.15, 100, 35.802262}, {873.15, 600, 77.430195}, {1173.15, 1, 44.217245},
                {1173.15, 100, 47.640433}, {1173.15, 400, 64.154608}};
        for (double[] row : table) {
            double mu = WaterViscosity.viscosityPaS(row[0], row[1]) * 1e6;
            assertEquals(row[2], mu, row[2] * 1e-6, "T " + row[0] + " K, ρ " + row[1]);
        }
    }

    // ---- the solver ----

    /** One vertical column of cells, {@code dy} thick each. */
    static ThermalPressure.Geometry column(int layers, double dx, double dy) {
        double[] d = new double[layers];
        java.util.Arrays.fill(d, dy);
        return new ThermalPressure.Geometry(1, 1, dx, d);
    }

    /** Undrained heating (k 0): Δp = Λ ΔT, Λ = (λ_f − λ_n) / (β_f + β_n) of the water and rock at that state. */
    @Test
    void undrainedHeatingGivesLambdaTimesTheRise() {
        ThermalPressure.Geometry g = column(3, 100, 100);
        double[] centre = {-250, -150, -50};
        ThermalPressure.Input in = new ThermalPressure.Input(g);
        for (int c = 0; c < 3; c++) {
            in.tC[c] = 150;
            in.porosity[c] = 0.05;
            in.rho[c] = 2600;
            in.k[c] = 0;
            in.dT[c] = c == 1 ? 1 : 0;
        }
        in.tableM[0] = 0;
        in.groundM[0] = 0;
        double betaD = betaD(30e9, 0.25);
        ThermalPressure.Solver s = new ThermalPressure.Solver();
        s.properties(g, centre, in, betaD, 1);
        s.advance(g, 1e6, in.dT, in.dp);
        double[] w = new double[3];
        Iapws97.expansivity(101_325 + 1000 * 9.81 * 150, 423.15, w);
        double betaN = Math.max(0, (betaD - ThermalPressure.GRAIN_COMPRESSIBILITY) / 0.05 - ThermalPressure.GRAIN_COMPRESSIBILITY);
        double lambda = (w[Iapws97.ALPHA] - ThermalPressure.GRAIN_EXPANSION) / (w[Iapws97.KAPPA] + betaN);
        System.out.printf("undrained: Λ %.3f MPa/K at 150 °C and 1.5 MPa; Δp %.4f MPa for 1 K%n", lambda / 1e6, in.dp[1] / 1e6);
        assertEquals(lambda, in.dp[1], 1e-6 * lambda);
        assertEquals(0, in.dp[0]);
        assertEquals(0, in.dp[2]);
        assertTrue(lambda > 0.5e6 && lambda < 3e6, "about 1 MPa/K for liquid water (Rice table 2: 0.3–1.0 with a softer pore space)");
    }

    static double betaD(double mu, double nu) {
        return 3 * (1 - 2 * nu) / (2 * mu * (1 + nu));
    }

    /** Lee &amp; Delaney's 1-D pore pressure Green's function (Rice 2006 eq. B2, B3) for a unit heat pulse on a plane. */
    static double green(double y, double t, double a) {
        return Math.exp(-y * y / (4 * a * t)) / (2 * Math.sqrt(Math.PI * a * t));
    }

    static double pulsePressure(double y, double t, double lambda, double rhoC, double ahy, double ath) {
        return lambda / rhoC * (ahy * green(y, t, ahy) - ath * green(y, t, ath)) / (ahy - ath);
    }

    /** A heat pulse on a plane: the pressure follows eq. B3 within a few per cent. */
    @Test
    void aHeatPulseFollowsTheLeeDelaneyGreensFunction() {
        double ath = 1, ahy = 4, lambda = 1, rhoC = 1, beta = 1;
        int layers = 2001;
        double dy = 0.05, half = (layers - 1) / 2.0;
        ThermalPressure.Geometry g = column(layers, 1, dy);
        ThermalPressure.Solver s = new ThermalPressure.Solver();
        s.uniform(g, beta, ahy * beta, lambda);
        double t0 = 1, t1 = 4, dt = 0.002;
        double[] dp = new double[layers], dT = new double[layers];
        for (int l = 0; l < layers; l++) dp[l] = pulsePressure((l - half) * dy, t0, lambda, rhoC, ahy, ath);
        for (double t = t0; t < t1 - 1e-9; t += dt) {
            for (int l = 0; l < layers; l++) {
                double y = (l - half) * dy;
                dT[l] = (green(y, t + dt, ath) - green(y, t, ath)) / rhoC;
            }
            s.advance(g, dt, dT, dp);
        }
        for (double y : new double[] {0, 1, 3, 6}) {
            int l = (int) Math.round(y / dy + half);
            double want = pulsePressure(y, t1, lambda, rhoC, ahy, ath);
            System.out.printf("pulse: y %.0f, p %.5f against eq. B3 %.5f%n", y, dp[l], want);
            assertEquals(want, dp[l], 0.03 * pulsePressure(0, t1, lambda, rhoC, ahy, ath), "y " + y);
        }
    }

    /** The diffusion step moves water between cells and loses none: Σ β V Δp holds in a closed box. */
    @Test
    void theDiffusionStepConservesWater() {
        double[] dy = {50, 80, 120, 200};
        ThermalPressure.Geometry g = new ThermalPressure.Geometry(6, 5, 100, dy);
        ThermalPressure.Solver s = new ThermalPressure.Solver();
        s.uniform(g, 1e-10, 1e-12, 1e6);
        java.util.Random random = new java.util.Random(7);
        for (int c = 0; c < g.cells(); c++) {
            s.beta[c] = 1e-11 * (1 + 9 * random.nextDouble());
            s.mobility[c] = Math.pow(10, -14 + 3 * random.nextDouble());
        }
        double[] dp = new double[g.cells()];
        dp[g.index(2, 2, 1)] = 5e6;
        dp[g.index(0, 4, 3)] = -1e6;
        double before = s.storedM3(g, dp);
        for (int k = 0; k < 20; k++) s.advance(g, 1e7, null, dp);
        double after = s.storedM3(g, dp);
        assertTrue(s.converged);
        assertEquals(before, after, 1e-8 * Math.abs(before));
        double spread = 0;
        for (double v : dp) spread = Math.max(spread, Math.abs(v));
        assertTrue(spread < 5e6, "it spread out: " + spread);
    }

    /** A step allocates nothing once the solver's arrays have grown. */
    @Test
    void aStepAllocatesNothing() {
        java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();
        org.junit.jupiter.api.Assumptions.assumeTrue(bean instanceof com.sun.management.ThreadMXBean t && t.isThreadAllocatedMemorySupported());
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) bean;
        threads.setThreadAllocatedMemoryEnabled(true);
        ThermalPressure.Geometry g = column(40, 100, 50);
        double[] centre = new double[40];
        for (int l = 0; l < 40; l++) centre[l] = -2000 + 50 * (l + 0.5);
        ThermalPressure.Input in = new ThermalPressure.Input(g);
        for (int c = 0; c < 40; c++) {
            in.tC[c] = 100;
            in.porosity[c] = 0.05;
            in.rho[c] = 2600;
            in.k[c] = 1e-16;
            in.dT[c] = c == 10 ? 1 : 0;
        }
        ThermalPressure.Solver s = new ThermalPressure.Solver();
        long id = Thread.currentThread().getId();
        for (int round = 0; round < 3; round++) {
            long bytes = threads.getThreadAllocatedBytes(id);
            for (int k = 0; k < 50; k++) {
                s.properties(g, centre, in, betaD(30e9, 0.25), 1);
                s.advance(g, 1e5, in.dT, in.dp);
            }
            long allocated = threads.getThreadAllocatedBytes(id) - bytes;
            if (round == 2) assertTrue(allocated < 1024, "allocated " + allocated + " bytes in 50 steps");
        }
    }

    // ---- Reid (2004) ----

    /**
     * A column through an edifice like Reid's (2004): ground and water table at 2500 m, a 900 °C intrusion placed at
     * 0 m (2.5 km under the peak), rock of porosity 0.05. The heat spreads by conduction from the intrusion's top
     * (prescribed: a plane held at 900 °C, κ 1e-6 m²/s); the pore pressure is the field's. Returns the excess at the
     * edifice's core, 1 km above the intrusion, over its hydrostatic pressure, and the temperature rise there, at the
     * given times.
     */
    static double[][] reidColumn(double k, double[] timesS) {
        double dy = 10, bottom = -500, top = 2500, kappa = 1e-6, hot = 900;
        // a cell of air over the ground: the water drains through the table
        int layers = (int) Math.round((top - bottom) / dy) + 1;
        ThermalPressure.Geometry g = column(layers, 100, dy);
        double[] centre = new double[layers];
        for (int l = 0; l < layers; l++) centre[l] = bottom + dy * (l + 0.5);
        ThermalPressure.Input in = new ThermalPressure.Input(g);
        in.tableM[0] = top;
        in.groundM[0] = top;
        // the intrusion's top at 0 m: the cells below it are magma
        int core = (int) Math.floor((1000 - bottom) / dy), intrusion = (int) Math.floor((0 - bottom) / dy) - 1;
        for (int l = 0; l < layers; l++) {
            in.porosity[l] = 0.05;
            in.rho[l] = 2600;
            in.k[l] = k;
            in.molten[l] = l <= intrusion;
            in.tC[l] = ambient(centre[l], top);
        }
        ThermalPressure.Solver s = new ThermalPressure.Solver();
        double[][] out = new double[timesS.length][2];
        double t = 0, dt = 1e4;
        int next = 0;
        double hydro = 1000 * 9.81 * (top - centre[core]);
        while (next < timesS.length) {
            double step = Math.min(dt, timesS[next] - t);
            for (int l = 0; l < layers; l++) {
                double now = l <= intrusion ? hot : heated(centre[l] - dy / 2, centre[l] + dy / 2, t + step, kappa, hot, top);
                in.dT[l] = in.molten[l] ? 0 : now - in.tC[l];
                in.tC[l] = now;
            }
            s.properties(g, centre, in, betaD(30e9, 0.25), 1);
            s.advance(g, step, in.dT, in.dp);
            t += step;
            dt = Math.min(dt * 1.05, 1e6);
            if (t >= timesS[next] - 1e-6) {
                out[next][0] = in.dp[core] / hydro;
                out[next][1] = in.tC[core] - ambient(centre[core], top);
                next++;
            }
        }
        return out;
    }

    /** Ambient temperature: 15 °C at the ground and 30 K/km below it. */
    static double ambient(double e, double ground) {
        return 15 + 0.03 * (ground - e);
    }

    /**
     * Mean temperature between two elevations above 0 m, where a plane is held hot from time 0 and the heat conducts
     * up (the cell's mean, as the field takes a section's): the ambient plus the mean of the erfc profile,
     * ∫ erfc u du = u erfc u − e^(−u²)/√π.
     */
    static double heated(double e0, double e1, double t, double kappa, double hot, double ground) {
        double a = ambient((e0 + e1) / 2, ground), at0 = ambient(0, ground);
        if (!(t > 0)) return a;
        double w = 2 * Math.sqrt(kappa * t), u0 = e0 / w, u1 = e1 / w;
        double mean = w / (e1 - e0) * (integral(u1) - integral(u0));
        return a + (hot - at0) * mean;
    }

    private static double integral(double u) {
        return u * erfc(u) - Math.exp(-u * u) / Math.sqrt(Math.PI);
    }

    /** The complementary error function, to 1.2e-7 (Press et al., Numerical Recipes, erfcc). */
    static double erfc(double x) {
        double z = Math.abs(x), t = 1 / (1 + 0.5 * z);
        double r = t * Math.exp(-z * z - 1.26551223 + t * (1.00002368 + t * (0.37409196 + t * (0.09678418 + t * (-0.18628806
                + t * (0.27886807 + t * (-1.13520398 + t * (1.48851587 + t * (-0.82215223 + t * 0.17087277)))))))));
        return x >= 0 ? r : 2 - r;
    }

    /** k 5e-16 m² (Reid's fig. 2): the pressure reaches the core within a year, long before the heat does. */
    @Test
    void reidsPressureFrontReachesTheCoreLongBeforeTheHeat() {
        double[] times = {0.1 * YEAR, YEAR, 10 * YEAR};
        double[][] r = reidColumn(5e-16, times);
        for (int i = 0; i < times.length; i++)
            System.out.printf("Reid k 5e-16: %.1f yr, core Δp / hydrostatic %.3f, core ΔT %.3g K%n", times[i] / YEAR, r[i][0], r[i][1]);
        assertTrue(r[1][0] > 0.05, "over 5 % at the core in a year: " + r[1][0]);
        assertTrue(r[1][1] < 0.01, "while the heat has not come: " + r[1][1] + " K");
    }

    /** k 1e-13 m²: the water drains and the core sees under 5 % (Reid's fig. 3, high diffusivity). */
    @Test
    void reidsPermeableRockDrains() {
        double[] times = {0.01 * YEAR, 0.03 * YEAR, 0.1 * YEAR, 0.2 * YEAR, 0.3 * YEAR, 0.4 * YEAR, 0.5 * YEAR, 0.7 * YEAR, YEAR, 3 * YEAR, 10 * YEAR};
        double[][] r = reidColumn(1e-13, times);
        double most = 0;
        for (int i = 0; i < times.length; i++) {
            System.out.printf("Reid k 1e-13: %.2f yr, core Δp / hydrostatic %.4f%n", times[i] / YEAR, r[i][0]);
            most = Math.max(most, r[i][0]);
        }
        assertTrue(most < 0.05, "under 5 %: " + most);
    }

    // ---- what it does to a flank ----

    /** Excess pore pressure in an edifice's core lowers the factor of safety of a deep surface more than a shallow one's. */
    @Test
    void excessInTheCoreLowersADeepSurfaceMoreThanAShallowOne() {
        int n = 120;
        double cell = 20, half = n * cell / 2, height = 1000, slope = Math.tan(Math.toRadians(30));
        int levels = 40;
        double levelM = 50;
        FlankColumns g = new FlankColumns(n, n, cell, -half, -half, levels, levelM);
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                int c = i + j * n;
                double x = -half + (i + 0.5) * cell, y = -half + (j + 0.5) * cell;
                g.ground[c] = Math.max(0, height - Math.hypot(x, y) * slope);
                g.unitWeight[c] = 24e3;
                for (int k = 0; k < levels; k++) {
                    g.levelCohesion[c * levels + k] = 500e3f;
                    g.levelTanPhi[c * levels + k] = (float) Math.tan(Math.toRadians(35));
                }
            }
        }
        g.cornersFromGround();
        // a deep surface through the core and a shallow slab on the same flank
        TrialSurface deep = new TrialSurface().sphere(600, 0, 1400, 1250);
        TrialSurface shallow = new TrialSurface().sphere(900, 0, 1500, 1060);
        Bishop3D b = new Bishop3D();
        b.solve(g, deep);
        b.solve(g, shallow);
        double deep0 = deep.f, shallow0 = shallow.f;
        // 3 MPa in the core: under 300 m of the ground within 600 m of the axis
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                int c = i + j * n;
                double x = -half + (i + 0.5) * cell, y = -half + (j + 0.5) * cell;
                if (Math.hypot(x, y) > 600) continue;
                for (int k = 6; k < levels; k++) g.levelExtraPore[c * levels + k] = 3e6f;
            }
        }
        b.solve(g, deep);
        b.solve(g, shallow);
        System.out.printf("core excess: deep F %.3f → %.3f (%d columns, %.2g m³), shallow F %.3f → %.3f (%d columns, %.2g m³)%n", deep0, deep.f,
                deep.columns, deep.volume, shallow0, shallow.f, shallow.columns, shallow.volume);
        assertTrue(deep.columns > 200 && shallow.columns > 200, "both surfaces hold enough columns");
        double dropDeep = (deep0 - deep.f) / deep0, dropShallow = (shallow0 - shallow.f) / shallow0;
        assertTrue(dropDeep > 0.05, "the deep surface loses: " + dropDeep);
        assertTrue(dropDeep > 3 * dropShallow, "more than the shallow one: " + dropDeep + " against " + dropShallow);
    }

    // ---- on the world's thread ----

    /** A small world: one heated section under a flat ground; nothing runs while nothing changes. */
    static final class World implements ThermalPressure.World {
        final GeoScale scale;
        final java.util.HashMap<Long, Double> means = new java.util.HashMap<>();
        double table = 100, ground = 100, k = 5e-16;
        int reads;

        World(GeoScale scale) {
            this.scale = scale;
        }

        @Override
        public double sectionMeanC(long sectionKey) {
            Double t = means.get(sectionKey);
            return t == null ? Double.NaN : t;
        }

        @Override
        public double backgroundC(int x, int y, int z) {
            return 15 + 0.03 * (ground - scale.elevationM(y + 0.5));
        }

        @Override
        public double tableM(int x, int z) {
            return table;
        }

        @Override
        public double groundM(int x, int z) {
            return ground;
        }

        @Override
        public double permeabilityM2(int x, int z, double depthM) {
            reads++;
            return k;
        }

        @Override
        public BlockKind kind(int x, int y, int z) {
            return scale.elevationM(y + 0.5) < ground ? BlockKind.ANDESITE : BlockKind.AIR;
        }
    }

    static void settle(ThermalPressure tp, double clockS) {
        for (int i = 0; i < 1000 && (i == 0 || tp.busy()); i++) tp.step(clockS, StepBudget.unlimited());
    }

    /** Heating a section raises the excess there, tells its columns, and a quiet field runs no pass. */
    @Test
    void aHeatedSectionPressurisesAndAQuietFieldRestsUntilTheHeatSteps() {
        GeoScale scale = new GeoScale(10, 10, 0, 1);
        World w = new World(scale);
        ThermalPressure tp = new ThermalPressure(scale, -64, -64, 8, 8, -4, 1, 30e9, 0.25, () -> 1, w, Runnable::run);
        List<int[]> told = new ArrayList<>();
        tp.listen((x0, z0, x1, z1) -> told.add(new int[] {x0, z0}));
        settle(tp, 0);
        long first = tp.passes;
        for (int s = 1; s < 5; s++) settle(tp, s * 1e5);
        assertEquals(first, tp.passes, "nothing changed: no pass");
        long key = Keys.section(0, -2, 0);
        w.means.put(key, 120.0);
        tp.sectionStepped(key);
        settle(tp, 6e5);
        double t = scale.elevationM(-2 * 16 + 8);
        double here = tp.excessPa(5, t, 5);
        System.out.printf("a section heated: Δp %.2f MPa there, %d columns told%n", here / 1e6, told.size());
        assertTrue(here > 1e6, "it pressurised: " + here);
        assertTrue(!told.isEmpty());
        assertEquals(0, tp.excessPa(5, 200, 5), "above the water table nothing");
        int reads = w.reads;
        settle(tp, 7e5);
        assertEquals(reads, w.reads, "nothing marked: the rock is not read again");
    }
}
