package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The dense layer on synthetic ground (products plan P11a). Its sources are the ones {@code Pdc} sends since P12b: a dome
 * collapse entering at rest, a column collapse entering the surge.
 */
class DenseLayerTest {
    static final double RHO = 1200, T0 = DenseLayer.RETARDING_STRESS_PA;

    static DenseLayer.Input input(int nx, int nz, double dx, float[] ground, boolean[] water, double kgPerS, double durationS,
                                  double cx, double cz, double ring, double speed, double maxS) {
        return new DenseLayer.Input(nx, nz, dx, 0, 0, ground, water, kgPerS, durationS, cx, cz, ring, speed, RHO, 700,
                2400, 0.6, T0, DenseLayer.VELOCITY_COEFF, maxS);
    }

    /**
     * A dome collapse as {@code Pdc} sends it (products plan P12b): solids entering the dense layer at rest on the ring of the
     * vent cell's neighbours, no surge source.
     */
    static DenseLayer.Input domeCollapse(int nx, int nz, double dx, float[] ground, boolean[] water, double kgPerS, double durationS,
                                         double cx, double cz, double maxS) {
        return input(nx, nz, dx, ground, water, kgPerS, durationS, cx, cz, DenseLayer.ringRadiusM(dx), 0, maxS);
    }

    /**
     * A column collapse as {@code Pdc} sends it (P12b): nothing enters the dense layer; the surge enters on the ring at
     * √(2 g H) from the collapse height, as the collapsing mixture of Neri et al. 2003's A1 run that {@code ColumnTest} solves
     * (9.7 kg/m³ at 1114 K, its gas air at that temperature and 1 atm), over standard air. The dense layer forms from what the
     * surge settles (Doyle et al. 2010).
     */
    static DenseLayer.Input columnCollapse(int nx, int nz, double dx, float[] ground, boolean[] water, double surgeKgPerS,
                                           double durationS, double cx, double cz, double collapseM, double maxS) {
        double density = 9.7, c = 1114 - 273.15, carried = DiluteLayer.gasDensity(c, 101_325) / density;
        DiluteLayer.Input surge = new DiluteLayer.Input(DiluteLayer.standardAir(ground), DiluteLayer.standardAirTemperature(ground),
                surgeKgPerS, density, DenseLayer.entrySpeed(collapseM), c, 2400, DiluteLayer.FITTED_DIAMETER_M, DenseLayer.STANDARD_CLAST_HEAT,
                DiluteLayer.Params.MERAPI_26_OCTOBER, carried, me.alex4386.typhon.core.physics.Column.C_AIR);
        return new DenseLayer.Input(nx, nz, dx, 0, 0, ground, water, 0, durationS, cx, cz, DenseLayer.ringRadiusM(dx), 0, RHO, c, 2400,
                0.6, T0, DenseLayer.VELOCITY_COEFF, maxS, surge);
    }

    /** A cone of the given flank slope, apex at the middle of a square grid. */
    static float[] cone(int n, double dx, double slopeDeg, double flatBeyondM) {
        float[] g = new float[n * n];
        double tan = Math.tan(Math.toRadians(slopeDeg)), mid = n * dx / 2;
        for (int k = 0; k < n; k++)
            for (int i = 0; i < n; i++) {
                double r = Math.hypot((i + 0.5) * dx - mid, (k + 0.5) * dx - mid);
                g[i + k * n] = (float) (2000 - Math.min(r, flatBeyondM) * tan);
            }
        return g;
    }

    @Test
    void aSheetOnAnInclineRestsAtThePlasticStoppingThickness() {
        // a one-cell-wide channel down a uniform 10° incline
        int nx = 600;
        double dx = 5, theta = Math.toRadians(10);
        float[] ground = new float[nx];
        for (int i = 0; i < nx; i++) ground[i] = (float) ((nx - i) * dx * Math.tan(theta));
        DenseLayer.Result r = DenseLayer.solve(input(nx, 1, dx, ground, new boolean[nx], 2000, 1800, 10 * dx + dx / 2, dx / 2,
                0, 0, 7200));
        double hs = T0 / (RHO * DenseLayer.G * Math.sin(theta));
        assertEquals(0, r.books().flowingKg(), "the flow stopped");
        assertEquals(0, r.books().leftKg(), 1e-9, "it stayed in the domain");
        // the trail between the source and the snout: the middle half of the deposit's length
        int first = -1, last = -1;
        for (int i = 12; i < nx; i++)
            if (r.depositM()[i] >= DenseLayer.INUNDATED_M) {
                if (first < 0) first = i;
                last = i;
            }
        int len = last - first;
        double sum = 0;
        int m = 0;
        for (int i = first + len / 4; i <= first + 3 * len / 4; i++) {
            sum += r.depositM()[i];
            m++;
        }
        double mean = sum / m;
        System.out.printf("incline: h_s %.3f m, trail mean %.3f m over cells %d..%d, deposit %d..%d%n", hs, mean,
                first + len / 4, first + 3 * len / 4, first, last);
        assertEquals(hs, mean, 0.05 * hs, "the trail rests at T0 / (rho g sin theta)");
    }

    /**
     * Kelfoun et al. 2017, Merapi 5 November 2010 (T₀ 2.5 kPa, a1 0.01, ρd 1600): mass on the ground flows on where
     * h sin α > T₀ / (ρd g) ≈ 16 cm, about 90 cm on a 10° slope. With that fitted T₀ taken at the flow's own density
     * ({@link DenseLayer#retardingStress}), a flow of andesite clasts (1200 kg/m³) and one of pumice (250 kg/m³) both rest
     * at that thickness down the incline. The same volume enters both, slowly: fed four times faster (1000 kg/s of
     * andesite), the plastic flow runs away in slugs and its trail drains to three quarters of that; at the incline test's
     * 2000 kg/s, to under half.
     */
    @Test
    void merapisFittedStressStopsAndesiteAndPumiceAtTheSameThickness() {
        int nx = 600;
        double dx = 5, theta = Math.toRadians(10), fitted = 2_500;
        double hs = fitted / (DenseLayer.FITTED_DENSITY * DenseLayer.G * Math.sin(theta));
        float[] ground = new float[nx];
        for (int i = 0; i < nx; i++) ground[i] = (float) ((nx - i) * dx * Math.tan(theta));
        for (double[] flow : new double[][] {{1200, 2400}, {250, 500}}) {
            double rho = flow[0];
            DenseLayer.Result r = DenseLayer.solve(new DenseLayer.Input(nx, 1, dx, 0, 0, ground, new boolean[nx], 250 * rho / RHO, 3600,
                    10 * dx + dx / 2, dx / 2, 0, 0, rho, 700, flow[1], 0.6, DenseLayer.retardingStress(fitted, rho),
                    DenseLayer.VELOCITY_COEFF, 14_400));
            assertEquals(0, r.books().flowingKg(), "the flow stopped");
            assertEquals(0, r.books().leftKg(), 1e-9, "it stayed in the domain");
            int first = -1, last = -1;
            for (int i = 12; i < nx; i++)
                if (r.depositM()[i] >= DenseLayer.INUNDATED_M) {
                    if (first < 0) first = i;
                    last = i;
                }
            int len = last - first;
            double sum = 0;
            int m = 0;
            for (int i = first + len / 4; i <= first + 3 * len / 4; i++) {
                sum += r.depositM()[i];
                m++;
            }
            double mean = sum / m;
            System.out.printf("Merapi 5 Nov T0 at rho %.0f: %.0f Pa, trail mean %.3f m, T0/(1600 g sin 10) %.3f m (paper: ~0.9 m)%n",
                    rho, DenseLayer.retardingStress(fitted, rho), mean, hs);
            assertEquals(hs, mean, 0.05 * hs, "the trail rests at T0 / (1600 g sin theta) at " + rho + " kg/m3");
        }
    }

    /** Mirror symmetry in x, z and the diagonal of a field on a square grid, to a millionth of its largest value. */
    static void assertSymmetric(float[] d, int n, String what) {
        double max = 0;
        for (float v : d) max = Math.max(max, v);
        double tol = 1e-6 * max;
        for (int k = 0; k < n; k++)
            for (int i = 0; i < n; i++) {
                double v = d[i + k * n];
                assertEquals(v, d[(n - 1 - i) + k * n], tol, what + ": mirror in x");
                assertEquals(v, d[i + (n - 1 - k) * n], tol, what + ": mirror in z");
                assertEquals(v, d[k + i * n], tol, what + ": mirror on the diagonal");
            }
    }

    @Test
    void aDomeCollapseOnFlatGroundSpreadsSymmetrically() {
        int n = 41;
        double dx = 20, mid = n * dx / 2;
        DenseLayer.Result r = DenseLayer.solve(domeCollapse(n, n, dx, new float[n * n], new boolean[n * n], 5e4, 60, mid, mid, 3600));
        System.out.printf("flat, dome: in %.3e kg, deposited %.3e, lofted %.3e, max %.3f m%n", r.books().inKg(), r.books().depositedKg(),
                r.books().loftedKg(), max(r.depositM()));
        assertEquals(0, r.books().flowingKg(), "the flow stopped");
        assertTrue(max(r.depositM()) > DenseLayer.INUNDATED_M, "a deposit formed");
        assertSymmetric(r.depositM(), n, "deposit");
        assertSymmetric(r.peakPressurePa(), n, "peak pressure");
    }

    @Test
    void aColumnCollapseOnFlatGroundSpreadsSymmetrically() {
        int n = 41;
        double dx = 20, mid = n * dx / 2;
        DenseLayer.Result r = DenseLayer.solve(columnCollapse(n, n, dx, new float[n * n], new boolean[n * n], 5e5, 60, mid, mid, 50,
                3600));
        DenseLayer.Books b = r.books();
        System.out.printf("flat, column: in %.3e kg, from the surge %.3e, lofted %.3e, left %.3e, flowing %.3e, max %.4f m%n", b.inKg(),
                b.surgeDepositedKg(), b.loftedKg(), b.leftKg(), b.flowingKg(), max(r.depositM()));
        assertEquals(0, b.flowingKg(), "the flow stopped");
        assertTrue(b.surgeDepositedKg() > 0, "the surge settled a deposit");
        assertSymmetric(r.depositM(), n, "deposit");
        assertSymmetric(r.surgePressurePa(), n, "surge pressure");
        assertSymmetric(r.loftedKg(), n, "lofted");
    }

    static double max(float[] a) {
        double m = 0;
        for (float v : a) m = Math.max(m, v);
        return m;
    }

    static void print(String what, DenseLayer.Books b) {
        System.out.printf("%s: in %.6e, deposited %.6e, from the surge %.6e, water %.6e, lofted %.6e, left %.6e, flowing %.6e%n", what,
                b.inKg(), b.depositedKg(), b.surgeDepositedKg(), b.underWaterKg(), b.loftedKg(), b.leftKg(), b.flowingKg());
    }

    /** A 20° cone with a lake on its west side, small enough that the flow runs off its edges. */
    static DenseLayer.Input lakeCone(boolean column) {
        int n = 40;
        double dx = 40, mid = n * dx / 2;
        float[] g = cone(n, dx, 20, 1e9);
        boolean[] water = new boolean[n * n];
        for (int k = 0; k < n; k++)
            for (int i = 0; i < 8; i++) water[i + k * n] = true;
        return column ? columnCollapse(n, n, dx, g, water, 2e7, 120, mid, mid, 500, 600)
                : domeCollapse(n, n, dx, g, water, 2e7, 120, mid, mid, 600);
    }

    @Test
    void aDomeCollapsesSolidsAreConservedIntoDepositWaterAndTheEdge() {
        DenseLayer.Books b = DenseLayer.solve(lakeCone(false)).books();
        print("books, dome", b);
        assertEquals(2e7 * 120, b.inKg(), 1e-9 * b.inKg());
        assertEquals(0, b.imbalanceKg(), 1e-9 * b.inKg());
        assertTrue(b.depositedKg() > 0 && b.underWaterKg() > 0 && b.leftKg() > 0, "every book is used");
    }

    /**
     * The surge's deposition: what a column collapse settles and what it lofts closes the books. With the air the surge takes
     * in (Dellino et al. 2019) this one lofts before it reaches the lake or the edge, so those books are printed, not asked
     * for (products plan, the surge entrainment step's open failures).
     */
    @Test
    void aColumnCollapsesSolidsAreConservedIntoTheSurgesDepositAndTheLoft() {
        DenseLayer.Input in = lakeCone(true);
        DenseLayer.Books b = DenseLayer.solve(in).books();
        print("books, column", b);
        assertEquals(2e7 * 120, b.inKg(), 1e-9 * b.inKg(), "the source, its carried gas with it");
        assertEquals(2e7 * 120 * in.surge().sourceCarriedShare(), b.carriedInKg(), 1e-9 * b.inKg(), "the carried gas");
        assertEquals(0, b.imbalanceKg(), 1e-9 * b.inKg());
        assertTrue(b.surgeDepositedKg() > 0 && b.loftedKg() > 0, "the surge settled and lofted");
        assertEquals(0, b.flowingKg(), "nothing still moves");
    }

    @Test
    void twoRunsAreEqualBitForBit() {
        int n = 50;
        double dx = 40;
        DenseLayer.Input in = input(n, n, dx, cone(n, dx, 15, 1e9), new boolean[n * n], 1e6, 60, n * dx / 2 + 7, n * dx / 2 - 3,
                dx, 50, 3600);
        DenseLayer.Result a = DenseLayer.solve(in), b = DenseLayer.solve(in);
        assertArrayEquals(a.depositM(), b.depositM());
        assertArrayEquals(a.peakPressurePa(), b.peakPressurePa());
        assertArrayEquals(a.arrivalS(), b.arrivalS());
        assertArrayEquals(a.flowX(), b.flowX());
        assertEquals(a.books(), b.books());
        assertEquals(a.event(), b.event());
        assertEquals(a.substeps(), b.substeps());
    }

    @Test
    void aDomeCollapsesRunoutGrowsWithVolumeOnACone() {
        int n = 120;
        double dx = 40;
        float[] g = cone(n, dx, 12, 1500);
        double previous = 0;
        for (double kgPerS : new double[] {2e5, 2e6, 2e7}) {
            DenseLayer.Result r = DenseLayer.solve(domeCollapse(n, n, dx, g, new boolean[n * n], kgPerS, 120, n * dx / 2, n * dx / 2,
                    7200));
            DenseLayer.Event e = r.event();
            double vKm3 = e.volumeM3() / 1e9;
            // FlowDat's global block-and-ash regression, H/L = 0.11 V^-0.14 (V in km³; Ogburn & Calder 2017 eq. 2), for the record only:
            // a cone is not a valley, and channelling sets much of the scatter
            System.out.printf("cone: V %.3e m³, L %.0f m, H %.0f m, H/L %.3f (FlowDat global %.3f), area %.3e m², %d steps%n",
                    e.volumeM3(), e.runoutM(), e.dropM(), e.hOverL(), 0.11 * Math.pow(vKm3, -0.14), e.areaM2(), r.substeps());
            assertEquals(0, r.books().flowingKg(), "the flow stopped");
            assertTrue(e.runoutM() > previous, "runout grows with volume");
            previous = e.runoutM();
        }
    }

    @Test
    void costProbe() {
        int n = 112; // 12 544 cells
        double dx = 40;
        DenseLayer.Input in = input(n, n, dx, cone(n, dx, 12, 1500), new boolean[n * n], 2e6, 120, n * dx / 2, n * dx / 2, dx, 40,
                7200);
        DenseLayer.solve(in); // warm-up
        long t0 = System.nanoTime();
        DenseLayer.Result r = DenseLayer.solve(in);
        double ms = (System.nanoTime() - t0) / 1e6;
        System.out.printf("cost: %d cells, %d substeps, %.1f ms, %.3e ms per cell-substep, flow %.0f s%n", n * n, r.substeps(), ms,
                ms / ((double) r.substeps() * n * n), r.endS());
    }
}
