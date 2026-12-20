package me.alex4386.typhon.core.products.lahar;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.products.lahar.LaharLayer.Erosion;
import me.alex4386.typhon.core.products.lahar.LaharLayer.Hydrograph;
import me.alex4386.typhon.core.products.lahar.LaharLayer.Input;
import me.alex4386.typhon.core.products.lahar.LaharLayer.Result;
import me.alex4386.typhon.core.products.lahar.LaharLayer.Rheology;
import org.junit.jupiter.api.Test;

import java.util.List;

/** The lahar solver on synthetic ground (products plan P26a). */
class LaharLayerTest {
    static final double SOLIDS = 2650, G = LaharLayer.G;
    /** No stress at all: the analytic dam breaks. */
    static final Rheology FRICTIONLESS = new Rheology(0, 0, 0, 0, 0, 0);

    static Input input(int nx, int nz, double dx, float[] ground, boolean[] water, float[] bed, float[] infiltration, float[] runoff,
                       double runoffEndS, float[] initial, double initialCv, List<Hydrograph> hydrographs, Rheology rheology,
                       Erosion erosion, double refX, double refZ, double maxS) {
        return new Input(nx, nz, dx, 0, 0, ground, water, bed, 0.6, infiltration, runoff, runoffEndS, initial, initialCv, hydrographs,
                SOLIDS, rheology, erosion, refX, refZ, maxS);
    }

    /** A flat strip {@code nx} cells long with water {@code hLeft} deep left of the middle and {@code hRight} right of it. */
    static Result damBreak(int nx, double dx, double hLeft, double hRight, double maxS) {
        float[] init = new float[nx];
        for (int i = 0; i < nx; i++) init[i] = (float) (i < nx / 2 ? hLeft : hRight);
        return LaharLayer.solve(input(nx, 1, dx, new float[nx], new boolean[nx], null, null, null, 0, init, 0, List.of(), FRICTIONLESS,
                Erosion.NONE, nx * dx / 2, dx / 2, maxS));
    }

    /**
     * Ritter's dam break on a dry bed: h = (2c₀ − x/t)² / (9g), so a depth h passes x at t = x / (2c₀ − 3√(g h)). The cell
     * at x first reaches {@link LaharLayer#INUNDATED_M} then.
     */
    @Test
    void aDamBreakOnADryBedRunsAsRitters() {
        int nx = 800;
        double dx = 1, h0 = 1, c0 = Math.sqrt(G * h0), maxS = 100;
        Result r = damBreak(nx, dx, h0, 0, maxS);
        double speed = 2 * c0 - 3 * Math.sqrt(G * LaharLayer.INUNDATED_M);
        for (int d : new int[]{100, 200, 300}) {
            int c = nx / 2 + d;
            double x = (c + 0.5) * dx - nx * dx / 2, expect = x / speed;
            System.out.printf("Ritter: x %.1f m, arrival %.2f s, analytic %.2f s%n", x, r.arrivalS()[c], expect);
            assertEquals(expect, r.arrivalS()[c], 0.05 * expect, "the 10 cm depth arrives as Ritter's");
        }
    }

    /** Stoker's dam break on a wet bed: the bore of depth h₂ runs at S, with h₂ from the bore and rarefaction conditions. */
    @Test
    void aDamBreakOnAWetBedRunsAsStokers() {
        int nx = 800;
        double dx = 1, h0 = 1, h1 = 0.05, c0 = Math.sqrt(G * h0);
        // u₂ = 2 (c₀ − √(g h₂)) from the rarefaction; u₂ = (h₂ − h₁) √(g (h₂ + h₁) / (2 h₁ h₂)) across the bore
        double lo = h1, hi = h0;
        for (int it = 0; it < 200; it++) {
            double h2 = 0.5 * (lo + hi);
            double f = 2 * (c0 - Math.sqrt(G * h2)) - (h2 - h1) * Math.sqrt(G * (h2 + h1) / (2 * h1 * h2));
            if (f > 0) lo = h2;
            else hi = h2;
        }
        double h2 = 0.5 * (lo + hi), u2 = 2 * (c0 - Math.sqrt(G * h2)), bore = u2 * h2 / (h2 - h1);
        assertTrue(h2 > LaharLayer.INUNDATED_M, "the bore is deeper than the inundation depth");
        Result r = damBreak(nx, dx, h0, h1, 60);
        for (int d : new int[]{50, 100, 150}) {
            int c = nx / 2 + d;
            double x = (c + 0.5) * dx - nx * dx / 2, expect = x / bore;
            System.out.printf("Stoker: h2 %.3f m, bore %.2f m/s, x %.1f m, arrival %.2f s, analytic %.2f s%n", h2, bore, x, r.arrivalS()[c],
                    expect);
            assertEquals(expect, r.arrivalS()[c], 0.05 * expect, "the bore arrives as Stoker's");
        }
    }

    /** A strip down a uniform incline of {@code tan} with an inflow at its head. */
    static Result incline(int nx, double dx, double tan, Hydrograph inflow, Rheology rheology, double maxS) {
        float[] ground = new float[nx];
        for (int i = 0; i < nx; i++) ground[i] = (float) ((nx - i) * dx * tan);
        return LaharLayer.solve(input(nx, 1, dx, ground, new boolean[nx], null, null, null, 0, null, 0, List.of(inflow), rheology,
                Erosion.NONE, dx / 2, dx / 2, maxS));
    }

    /** Clear water down an incline reaches Manning's normal depth, h = (q n / √S)^{3/5}, S the incline's tangent. */
    @Test
    void clearWaterOnAnInclineFlowsAtManningsNormalDepth() {
        int nx = 300;
        double dx = 10, tan = 0.02, q = 1; // m²/s
        Result r = incline(nx, dx, tan, Hydrograph.constant(0, q * dx, 0, 3600), Rheology.DEFAULT, 3600);
        double n = Rheology.DEFAULT.manningN();
        double normal = Math.pow(q * n / Math.sqrt(tan), 0.6);
        for (int c : new int[]{100, 150, 200}) {
            System.out.printf("Manning: cell %d, depth %.4f m, normal %.4f m, speed %.3f m/s%n", c, r.peakDepthM()[c], normal,
                    r.peakSpeed()[c]);
            assertEquals(normal, r.peakDepthM()[c], 0.03 * normal, "normal depth");
        }
    }

    /**
     * A mud down an incline leaves a trail at rest at its yield depth τ_y / (ρ_m g tan θ) (depths are vertical, the
     * small-slope shallow water of FLO-2D).
     */
    @Test
    void mudOnAnInclineRestsAtItsYieldThickness() {
        int nx = 400;
        double dx = 5, theta = Math.toRadians(10), cv = 0.5;
        // fed slowly: a fast feed runs away in slugs whose momentum drains the trail below the yield depth
        double feed = 0.05;
        Result r = incline(nx, dx, Math.tan(theta), Hydrograph.constant(10, feed * (1 - cv), feed * cv, 4000), Rheology.DEFAULT, 20_000);
        double hs = Rheology.DEFAULT.yieldStress(cv) / (LaharLayer.mixtureDensity(cv, SOLIDS) * G * Math.tan(theta));
        assertEquals(0, r.books().waterFlowingM3() + r.books().solidsFlowingM3(), "the flow stopped");
        int first = -1, last = -1;
        for (int i = 12; i < nx; i++)
            if (r.depositM()[i] > 0) {
                if (first < 0) first = i;
                last = i;
            }
        int len = last - first;
        double sum = 0;
        int m = 0;
        for (int i = first + len / 4; i <= first + 3 * len / 4; i++) {
            sum += r.depositM()[i] * LaharLayer.PACKING / r.depositCv()[i];
            m++;
        }
        double mean = sum / m;
        System.out.printf("mud: h_s %.3f m, trail mean %.3f m over cells %d..%d%n", hs, mean, first + len / 4, first + 3 * len / 4);
        assertEquals(hs, mean, 0.05 * hs, "the trail rests at tau_y / (rho_m g tan theta)");
    }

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
    void aMudColumnOnFlatGroundSpreadsSymmetrically() {
        int n = 41;
        double dx = 10;
        float[] init = new float[n * n];
        for (int k = 18; k <= 22; k++)
            for (int i = 18; i <= 22; i++) init[i + k * n] = 8;
        Result r = LaharLayer.solve(input(n, n, dx, new float[n * n], new boolean[n * n], null, null, null, 0, init, 0.45, List.of(),
                Rheology.DEFAULT, Erosion.NONE, n * dx / 2, n * dx / 2, 3600));
        assertEquals(0, r.books().waterFlowingM3() + r.books().solidsFlowingM3(), "the flow stopped");
        assertSymmetric(r.depositM(), n, "deposit");
        assertSymmetric(r.peakPressurePa(), n, "peak pressure");
    }

    /** A cone of the given flank slope, apex at the middle of a square grid, flat beyond a radius. */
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

    /** A cone with a lake on its west side, loose ash on its flanks, rain on its top and a flood from its summit. */
    static Input lakeCone(Erosion erosion) {
        int n = 50;
        double dx = 40, mid = n * dx / 2;
        float[] g = cone(n, dx, 12, 1e9);
        boolean[] water = new boolean[n * n];
        float[] bed = new float[n * n], infil = new float[n * n], rain = new float[n * n];
        for (int k = 0; k < n; k++)
            for (int i = 0; i < n; i++) {
                int c = i + k * n;
                if (i < 8) water[c] = true;
                bed[c] = 0.5f;
                infil[c] = (float) (3.0 / 3.6e6); // 3 mm/h
                rain[c] = (float) (30.0 / 3.6e6); // 30 mm/h
            }
        int summit = n / 2 + n / 2 * n;
        Hydrograph flood = new Hydrograph(summit, new double[]{0, 300, 900}, new double[]{0, 400, 0}, new double[]{0, 100, 0}, 0, 0);
        return input(n, n, dx, g, water, bed, infil, rain, 1800, null, 0, List.of(flood), Rheology.DEFAULT, erosion, mid, mid, 3 * 3600);
    }

    @Test
    void waterAndSolidsAreConservedIntoDepositLakeEdgeAndGround() {
        Result r = LaharLayer.solve(lakeCone(Erosion.DEFAULT));
        LaharLayer.Books b = r.books();
        System.out.printf("books: water in %.6e, solids in %.6e, eroded %.6e, deposited %.6e, pores %.6e, ponded %.6e, into water %.6e + %.6e,"
                        + " left %.6e + %.6e, flowing %.6e + %.6e, infiltrated %.6e; class %s at C_v %.3f, end %.0f s, %d steps%n",
                b.waterInM3(), b.solidsInM3(), b.erodedM3(), b.depositedM3(), b.poreWaterM3(), b.pondedM3(), b.waterIntoWaterM3(),
                b.solidsIntoWaterM3(), b.waterLeftM3(), b.solidsLeftM3(), b.waterFlowingM3(), b.solidsFlowingM3(), b.infiltratedM3(),
                r.event().flowClass(), r.event().cv(), r.endS(), r.substeps());
        double total = b.waterInM3() + b.solidsInM3() + b.erodedM3();
        assertEquals(0, b.waterImbalanceM3(), 1e-9 * total, "water");
        assertEquals(0, b.solidsImbalanceM3(), 1e-9 * total, "solids");
        assertTrue(b.erodedM3() > 0 && b.waterIntoWaterM3() > 0 && b.waterLeftM3() > 0 && b.infiltratedM3() > 0, "every book is used");
        double erodedCells = 0;
        for (float e : r.erodedM()) erodedCells += e;
        assertEquals(b.erodedM3(), erodedCells * 40 * 40 * 0.6, 1e-5 * b.erodedM3(), "the eroded thickness per cell adds up");
    }

    @Test
    void twoRunsAreEqualBitForBit() {
        Input in = lakeCone(Erosion.DEFAULT);
        Result a = LaharLayer.solve(in), b = LaharLayer.solve(in);
        assertArrayEquals(a.depositM(), b.depositM());
        assertArrayEquals(a.peakPressurePa(), b.peakPressurePa());
        assertArrayEquals(a.arrivalS(), b.arrivalS());
        assertArrayEquals(a.erodedM(), b.erodedM());
        assertEquals(a.books(), b.books());
        assertEquals(a.event(), b.event());
        assertEquals(a.substeps(), b.substeps());
    }

    /**
     * A channelled cone: a valley down one flank of a 10° cone onto a plain. A lahar of V m³ released at the valley's head
     * inundates B; LAHARZ's B = 200 V^{2/3} (Schilling 1998, read; Iverson et al. 1998) within a factor of 4 (flag, verify:
     * the scatter band of Iverson et al. 1998 is not read). All six runs come out below LAHARZ, at 0.32 to 0.58 of it.
     */
    @Test
    void aLaharDownAValleyInundatesAboutLaharzsArea() {
        List<String> outside = new java.util.ArrayList<>();
        for (double v : new double[]{1e5, 1e6, 1e7}) for (double cv : new double[]{0.3, 0.4}) {
            Result r = valley(v, cv);
            double b = r.event().areaM2(), laharz = 200 * Math.pow(v, 2.0 / 3);
            System.out.printf("LAHARZ: C_v %.1f, V %.0e m³, B %.3e m², 200 V^(2/3) %.3e m², ratio %.2f, runout %.0f m, H/L %.3f, %s, end %.0f s%n", cv, v, b,
                    laharz, b / laharz, r.event().runoutM(), r.event().dropM() / r.event().runoutM(), r.event().flowClass(), r.endS());
            if (b <= laharz / 4 || b >= laharz * 4) outside.add(String.format("C_v %.1f V %.0e: %.2f", cv, v, b / laharz));
        }
        assertTrue(outside.isEmpty(), "B within a factor of 4 of LAHARZ's: " + outside);
    }

    /** The valley cone of {@link #aLaharDownAValleyInundatesAboutLaharzsArea}, with a lahar of {@code v} m³ at {@code cv}. */
    static Result valley(double v, double cv) {
        int n = 160;
        double dx = 40, mid = n * dx / 2;
        float[] g = cone(n, dx, 10, 2500);
        // a valley along +x: 20 m deep at its axis, 200 m wide each side, from 300 m out to the plain
        for (int k = 0; k < n; k++)
            for (int i = 0; i < n; i++) {
                double x = (i + 0.5) * dx - mid, z = (k + 0.5) * dx - mid;
                if (x < 300) continue;
                double depth = 20 * Math.max(0, 1 - Math.abs(z) / 200) * Math.min(1, (x - 300) / 200) * Math.max(0, Math.min(1, (2700 - x) / 400));
                g[i + k * n] -= (float) depth;
            }
        int head = (int) ((mid + 360) / dx) + (n / 2) * n;
        double qPeak = 2 * v / 1200; // a triangle over 20 minutes
        Hydrograph h = new Hydrograph(head, new double[]{0, 300, 1200}, new double[]{0, qPeak * (1 - cv), 0}, new double[]{0, qPeak * cv, 0},
                0, 0);
        return LaharLayer.solve(input(n, n, dx, g, new boolean[n * n], null, null, null, 0, null, 0, List.of(h), Rheology.DEFAULT,
                Erosion.NONE, mid + 360, mid, 4 * 3600));
    }

    /**
     * The Rudd Creek mudflow of 1983 (O'Brien et al. 1993, read): about 64 000 m³ at C_v 0.42–0.50 down a steep canyon
     * onto a fan, over in under 7 minutes; the front on the fan at walking speed (0.6–1.2 m/s), all at rest by 15 min.
     * The ground here is a stand-in (flag): a 15 % canyon 600 m long onto a 6 % fan. The front slows down the fan; on its
     * lower part, past the peak of the feed, it walks within a factor of 2 of the observed speeds. Near the apex it runs
     * at about 2.7 m/s, faster than observed (flag).
     */
    @Test
    void aRuddCreekLikeMudflowWalksOntoItsFanAndStops() {
        int nx = 160, nz = 80;
        double dx = 10, cv = 0.45;
        float[] g = new float[nx * nz];
        int apex = 60;
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                double x = i * dx, z = Math.abs((k + 0.5) * dx - nz * dx / 2);
                double y = i < apex ? (apex - i) * dx * 0.15 : -(i - apex) * dx * 0.06;
                if (i < apex) y += Math.min(30, z * 0.5) - 3; // the canyon: 3 m deep at its axis, walls rising
                g[i + k * nx] = (float) (y + 100 - 0 * x);
            }
        double v = 64_200, peak = 2 * v / 420;
        Hydrograph h = new Hydrograph(2 + (nz / 2) * nx, new double[]{0, 120, 420}, new double[]{0, peak * (1 - cv), 0},
                new double[]{0, peak * cv, 0}, 0, 0);
        Result r = LaharLayer.solve(input(nx, nz, dx, g, new boolean[nx * nz], null, null, null, 0, null, 0, List.of(h), Rheology.DEFAULT,
                Erosion.NONE, 2.5 * dx, nz * dx / 2, 3600));
        int row = (nz / 2) * nx;
        for (int a = 5; a + 20 < nx - apex; a += 20)
            System.out.printf("Rudd Creek: front %d..%d m down the fan %.2f m/s%n", a * 10, (a + 20) * 10,
                    20 * dx / (r.arrivalS()[row + apex + a + 20] - r.arrivalS()[row + apex + a]));
        double upper = 20 * dx / (r.arrivalS()[row + apex + 25] - r.arrivalS()[row + apex + 5]);
        double t1 = r.arrivalS()[row + apex + 45], t2 = r.arrivalS()[row + apex + 65];
        double front = 20 * dx / (t2 - t1);
        System.out.printf("Rudd Creek: front on the lower fan %.2f m/s (%.0f..%.0f s), end %.0f s, runout %.0f m, area %.0f m², %s%n", front, t1, t2,
                r.endS(), r.event().runoutM(), r.event().areaM2(), r.event().flowClass());
        assertEquals(0, r.books().waterFlowingM3() + r.books().solidsFlowingM3(), "the flow stopped");
        assertTrue(r.endS() < 15 * 60, "at rest within 15 minutes");
        assertTrue(front < upper, "the front slows down the fan");
        assertTrue(front > 0.3 && front < 2.4, "the front walks on the lower fan");
    }
}
