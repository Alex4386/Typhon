package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import me.alex4386.typhon.core.physics.Column;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The surge stepped with the dense layer, on synthetic ground (products plan P12a). */
class DiluteLayerTest {
    static final double RHO = 1200, T0 = DenseLayer.RETARDING_STRESS_PA, RHO_P = 2400, DP = DiluteLayer.FITTED_DIAMETER_M;
    /**
     * Kelfoun et al. 2017's air and gas at Merapi (Table 1): ρa 1, ρg 0.64 for gas at 150 °C. The surge enters at 150 °C
     * and the air is at 0.64 of its temperature, so that its gas is 0.64 kg/m³ where it has not cooled.
     */
    static final double RHO_A = 1, RHO_G = 0.64, SURGE_C = 150, AIR_K = RHO_G * (SURGE_C + 273.15), CP = 1200;
    static final DiluteLayer.Params K = DiluteLayer.Params.MERAPI_26_OCTOBER;

    static DiluteLayer.Input surge(int n, double kgPerS, double density, double speed, DiluteLayer.Params p) {
        float[] air = new float[n];
        Arrays.fill(air, (float) RHO_A);
        return surge(air, kgPerS, density, speed, p);
    }

    static DiluteLayer.Input surge(float[] air, double kgPerS, double density, double speed, DiluteLayer.Params p) {
        return surge(air, kgPerS, density, speed, p, DiluteLayer.Grains.one(DP, DiluteLayer.DEFAULT_DRAG));
    }

    static DiluteLayer.Input surge(float[] air, double kgPerS, double density, double speed, DiluteLayer.Params p, DiluteLayer.Grains grains) {
        float[] airK = new float[air.length];
        Arrays.fill(airK, (float) AIR_K);
        return new DiluteLayer.Input(air, airK, kgPerS, density, speed, SURGE_C, RHO_P, grains, CP, p, 0, Column.C_AIR);
    }

    /**
     * Neri et al. 2002's mixture (read): 30 µm and 500 µm clasts, 50 wt% each. The 30 µm half is finer than the loft cut
     * ({@link DiluteLayer#LOFT_CUT_M}): it settles slowly and rises with a cloud that lifts off. The 500 µm half settles
     * within seconds and falls out. Owner decision of 2026-12-16: the checks written for Kelfoun's single 0.25 mm class
     * with Cd 32 take a mix with fines, since at its terminal speed that class barely lofts.
     */
    static DiluteLayer.Grains neriMix() {
        return new DiluteLayer.Grains(new double[] {30e-6, 500e-6}, new double[] {0.5, 0.5}, DiluteLayer.DEFAULT_DRAG);
    }

    /**
     * A log-normal of median {@code medianM} and sorting {@code sigmaPhi}, in the column's three classes ({@link Pdc#sizeClasses}),
     * the classes with no share left out.
     */
    static DiluteLayer.Grains logNormal(double medianM, double sigmaPhi) {
        double[] c = Pdc.sizeClasses(medianM, sigmaPhi);
        int count = 0;
        for (int k = 0; k < 3; k++) if (c[2 * k] > 0) count++;
        double[] d = new double[count], share = new double[count];
        double sum = 0;
        for (int k = 0, i = 0; k < 3; k++) {
            if (!(c[2 * k] > 0)) continue;
            d[i] = c[2 * k + 1];
            share[i] = c[2 * k];
            sum += share[i++];
        }
        for (int i = 0; i < count; i++) share[i] /= sum;
        return new DiluteLayer.Grains(d, share, DiluteLayer.DEFAULT_DRAG);
    }

    static DiluteLayer.Input mixedSurge(int n, double kgPerS, double density, double speed, DiluteLayer.Params p, DiluteLayer.Grains grains) {
        float[] air = new float[n];
        Arrays.fill(air, (float) RHO_A);
        return surge(air, kgPerS, density, speed, p, grains);
    }

    static DenseLayer.Input input(int nx, int nz, double dx, float[] ground, boolean[] water, double kgPerS, double durationS, double cx,
                                  double cz, double ring, double speed, double zeta, double maxS, DiluteLayer.Input surge) {
        return new DenseLayer.Input(nx, nz, dx, 0, 0, ground, water, kgPerS, durationS, cx, cz, ring, speed, RHO, 700, RHO_P, 0.6, T0, zeta,
                maxS, surge);
    }

    @Test
    void aStillLayerOverAFlowAtTheBalanceSpeedNeitherGainsNorLoses() {
        double rhoS = 5, hs = 50;
        double w = DiluteLayer.terminalSpeed(RHO_P, RHO_G, DiluteLayer.gasViscosity(SURGE_C + 273.15), DP, DiluteLayer.DEFAULT_DRAG);
        double phiS = DiluteLayer.settlingFlux(rhoS, RHO_G, w);
        double u = Math.cbrt((rhoS - RHO_G) * w / K.entrainment());
        double phiM = DiluteLayer.entrainmentFlux(K.entrainment(), u);
        System.out.printf("balance: w_sed %.3f m/s, phi_s %.3f kg/m2/s at u %.2f m/s%n", w, phiS, u);
        assertEquals(phiS, phiM, 1e-12 * phiS, "phi_m = phi_s at u = ((rho_s - rho_g) w_sed / a3)^(1/3)");
        // one cell of the solver's exchange: a dense layer moving at u under a still surge of density rho_s
        DiluteLayer layer = new DiluteLayer(1, 1, 40, surge(1, 0, 0, 0, K), SURGE_C);
        layer.hs[0] = hs;
        layer.m[0] = rhoS * hs;
        double h0 = 2, dt = 1e-3;
        double[] h = {h0}, qx = {u * h0}, qz = {0}, tr = {0};
        layer.exchange(0, dt, h, qx, qz, tr, RHO);
        double change = layer.m[0] - rhoS * hs;
        System.out.printf("balance: surge mass change %.3e kg/m2 against phi_m dt %.3e%n", change, phiM * dt);
        assertEquals(0, change, 1e-4 * phiM * dt, "the surge's mass holds");
        assertEquals(h0 * RHO, h[0] * RHO, 1e-4 * phiM * dt, "so does the dense layer's");
        assertEquals(u, qx[0] / h[0], 1e-3 * u, "the flow's speed is unchanged");
    }

    /**
     * Kelfoun et al. 2017, Merapi 5 November 2010 (a3 6.6e-4): the flow at 50 m/s on the cone loses about 80 kg/m²/s to the
     * surge, a layer of 5 cm a second at their ρd 1600.
     */
    @Test
    void merapisFlowAtFiftyMetresASecondFeedsTheSurgeEightyKgPerSquareMetreASecond() {
        double phi = DiluteLayer.entrainmentFlux(6.6e-4, 50);
        System.out.printf("Merapi 5 Nov: phi_m %.1f kg/m2/s at 50 m/s, %.3f m/s of a 1600 kg/m3 flow%n", phi, phi / DenseLayer.FITTED_DENSITY);
        assertEquals(80, phi, 0.05 * 80, "about 80 kg/m2/s");
        assertEquals(0.05, phi / DenseLayer.FITTED_DENSITY, 0.05 * 0.05, "about 5 cm a second");
    }

    /** Eq. 23 of Kelfoun 2017: the speed of a steady plastic flow of volume rate q in a channel of width w (m/s). */
    static double eq23(double slopeDeg, double q, double width) {
        return q * Math.sin(Math.toRadians(slopeDeg)) * RHO * DenseLayer.G / (width * T0);
    }

    /**
     * A purely plastic flow (ζ 0) fed at a constant rate for three hours down a one-cell-wide channel; the surge it makes
     * over the third quarter of the channel (kg per cell). The surge is a sensor: a3 is tiny, so the flow does not feel it,
     * and the air is denser than ρm, so what rises lifts off in the cell it rose from: of φm, the fines of
     * {@link #neriMix} that did not settle in the step, a fixed share. The 500 µm half falls out there.
     */
    static double surgeMade(double slopeDeg, double kgPerS) {
        int nx = 400;
        double dx = 10, tan = Math.tan(Math.toRadians(slopeDeg)), s = 3 * 3600;
        float[] ground = new float[nx], air = new float[nx];
        for (int i = 0; i < nx; i++) ground[i] = (float) ((nx - i) * dx * tan);
        Arrays.fill(air, (float) (2 * K.mixtureDensity()));
        DiluteLayer.Params sensor = new DiluteLayer.Params(K.surgeDrag(), 1e-9, K.mixtureDensity());
        DenseLayer.Result r = DenseLayer.solve(input(nx, 1, dx, ground, new boolean[nx], kgPerS, s, dx / 2, dx / 2, dx,
                eq23(slopeDeg, kgPerS / RHO, dx), 0, s, surge(air, 0, 0, 0, sensor, neriMix())));
        double sum = 0;
        for (int i = nx / 2; i < 3 * nx / 4; i++) sum += r.loftedKg()[i];
        return sum / (nx / 4);
    }

    @Tag("long")
    @Test
    void aSteadyPlasticFlowMakesAboutTwentyFourTimesMoreSurgeOnThirtyDegreesThanOnTen() {
        // Kelfoun 2017 eqs. 22-24: h = T0 / (rho g sin a), u = Q sin a rho g / (w T0), phi_m = a3 u^3 ~ sin^3 a
        double kgPerS = 2e5;
        double ratio = surgeMade(30, kgPerS) / surgeMade(10, kgPerS);
        double expected = Math.pow(Math.sin(Math.toRadians(30)) / Math.sin(Math.toRadians(10)), 3);
        System.out.printf("steady: eq. 23 speeds %.2f and %.2f m/s; surge made on 30 degrees / on 10 degrees %.1f, (sin30/sin10)^3 %.1f%n",
                eq23(10, kgPerS / RHO, 10), eq23(30, kgPerS / RHO, 10), ratio, expected);
        assertEquals(expected, ratio, 0.15 * expected, "phi_m(30)/phi_m(10) = (sin 30 / sin 10)^3");
    }

    static final double RIDGE_DX = 10, RIDGE_FLANK_DEG = 25;
    static final int RIDGE_FOOT = 14;

    /** The first cell past the far foot of a ridge of height {@code ridgeM} (see {@link #channel}). */
    static int pastRidge(double ridgeM) {
        return RIDGE_FOOT + 2 * (int) Math.ceil(ridgeM / Math.tan(Math.toRadians(RIDGE_FLANK_DEG)) / RIDGE_DX) + 2;
    }

    /**
     * A surge of {@link #neriMix} fed into a flat channel that meets a ridge of height {@code ridgeM}; the arrivals of its
     * surge. The ridge's near foot is at cell {@link #RIDGE_FOOT} whatever its height, its flanks at 25°. The surge is
     * depth-averaged over horizontal cells: its slope term brakes it by sin α per horizontal metre where a climb takes
     * tan α, so it crosses steep flanks too easily (a 480 m ridge 80 m wide was crossed by a surge with a 60 m head).
     * At 25° that is within 10 %. The channel runs 30 cells past the highest ridge's far foot.
     */
    static DenseLayer.Result channel(double ridgeM) {
        double tan = Math.tan(Math.toRadians(RIDGE_FLANK_DEG)), top = RIDGE_FOOT * RIDGE_DX + ridgeM / tan;
        int nx = pastRidge(ridgeM) + 30;
        float[] ground = new float[nx];
        for (int i = 0; i < nx; i++) ground[i] = (float) Math.max(0, ridgeM - Math.abs((i + 0.5) * RIDGE_DX - top) * tan);
        return DenseLayer.solve(input(nx, 1, RIDGE_DX, ground, new boolean[nx], 0, 60, RIDGE_DX / 2, RIDGE_DX / 2, RIDGE_DX, 0,
                DenseLayer.VELOCITY_COEFF, 3600, mixedSurge(nx, 2e3, 5, 25, K, neriMix())));
    }

    @Test
    void aRidgeIsCrossedWhenLowerThanTheSurgesHeadAndNotWhenMuchHigher() {
        // the surge on a flat channel, where the ridge would begin
        DenseLayer.Result flat = channel(0);
        int probe = RIDGE_FOOT;
        double p = flat.surgePressurePa()[probe], v = Math.hypot(flat.surgeX()[probe], flat.surgeZ()[probe]);
        double rhoS = 2 * p / (v * v), gPrime = DenseLayer.G * (rhoS - RHO_A) / rhoS;
        double kinetic = v * v / (2 * gPrime), head = flat.surgeThicknessM()[probe] + kinetic;
        System.out.printf("ridge: at the foot v %.1f m/s, rho_s %.2f, hs peak %.1f m, v^2/2g' %.1f m, head bound %.1f m%n", v, rhoS,
                flat.surgeThicknessM()[probe], kinetic, head);
        assertTrue(v > 0 && rhoS > RHO_A, "the surge reached the foot");
        double lowM = 0.5 * kinetic, highM = 3 * head;
        DenseLayer.Result low = channel(lowM), high = channel(highM);
        int lowPast = pastRidge(lowM), highPast = pastRidge(highM);
        System.out.printf("ridge: %.1f m crossed %b, %.1f m crossed %b%n", lowM, !Float.isNaN(low.surgeArrivalS()[lowPast]), highM,
                !Float.isNaN(high.surgeArrivalS()[highPast]));
        assertTrue(!Float.isNaN(low.surgeArrivalS()[lowPast]), "lower than the head: crossed");
        assertTrue(Float.isNaN(high.surgeArrivalS()[highPast]), "three times the head: not crossed");
    }

    @Test
    void atABendTheSurgeRunsOnPastTheOuterBankWhereTheFlowDoesNot() {
        // Kelfoun 2017 fig. 5c: a sinusoidal valley 20 m deep, 100 m wide, down a slope; straight, then turning 45°.
        // The surge takes that run's constants (Kelfoun 2017 Table 1: a2 0.1, a3 0.01, rho_m 10) and its dp 62.5 um (4 phi)
        // as the median of a log-normal, sorting 1 phi (chosen): 70 % finer than the loft cut, 30 % at 128 um.
        // With the Merapi 26 October set (a3 7e-4, rho_m 3) the risen mixture is near the air's density and lofts within
        // seconds, before the bend, whatever its sizes.
        DiluteLayer.Params fig5c = new DiluteLayer.Params(0.1, 0.01, 10);
        int nx = 100, nz = 70;
        double dx = 10, slope = Math.tan(Math.toRadians(15)), depth = 20, halfWidth = 50;
        double z0 = 15 * dx, xb = 35 * dx, c45 = Math.sqrt(0.5);
        float[] ground = new float[nx * nz];
        double[] dist = new double[nx * nz];
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                double x = (i + 0.5) * dx, z = (k + 0.5) * dx;
                // distance to the axis and the length along it: a straight reach to (xb, z0), then 45° towards +z
                double s1 = Math.clamp(x, 0, xb), d1 = Math.hypot(x - s1, z - z0);
                double ax = x - xb, az = z - z0, s2 = Math.max(0, ax * c45 + az * c45), d2 = Math.hypot(ax - s2 * c45, az - s2 * c45);
                double d, s;
                if (d1 <= d2) {
                    d = d1;
                    s = s1;
                } else {
                    d = d2;
                    s = xb + s2;
                }
                dist[i + k * nx] = d;
                ground[i + k * nx] = (float) (2000 - s * slope + depth * 0.5 * (1 - Math.cos(Math.PI * Math.min(d, halfWidth) / halfWidth)));
            }
        DenseLayer.Result r = DenseLayer.solve(input(nx, nz, dx, ground, new boolean[nx * nz], 5e6, 120, 3 * dx, z0, 0, 10,
                DenseLayer.VELOCITY_COEFF, 3600, mixedSurge(nx * nz, 0, 0, 0, fig5c, logNormal(62.5e-6, 1))));
        int surgeOnly = 0, outer = 0;
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                int c = i + k * nx;
                double x = (i + 0.5) * dx, z = (k + 0.5) * dx;
                // past the bend on its outer side: beyond the outer bank, ahead of the upstream reach
                if (x <= xb || dist[c] <= halfWidth || z > z0 + (x - xb)) continue;
                outer++;
                if (!Float.isNaN(r.surgeArrivalS()[c]) && Float.isNaN(r.arrivalS()[c])) surgeOnly++;
            }
        DenseLayer.Books b = r.books();
        System.out.printf("bend: %d of %d cells past the outer bank had the surge and not the flow; lofted %.3e of %.3e kg, surge-deposited %.3e%n",
                surgeOnly, outer, b.loftedKg(), b.inKg(), b.surgeDepositedKg());
        assertTrue(surgeOnly > 0, "the surge runs on past the outer bank where the flow does not");
    }

    @Test
    void aSurgeWithNoSupplyLoftsAllItHasNotSettled() {
        int n = 61;
        double dx = 20, mid = n * dx / 2;
        DenseLayer.Result r = DenseLayer.solve(input(n, n, dx, new float[n * n], new boolean[n * n], 0, 30, mid, mid, dx, 0, DenseLayer.VELOCITY_COEFF,
                7200, surge(n * n, 5e4, 5, 20, K)));
        DenseLayer.Books b = r.books();
        System.out.printf("loft: in %.4e, lofted %.4e, settled %.4e, left %.4e, flowing %.4e, dense %.4e, %.0f s%n", b.inKg(), b.loftedKg(),
                b.surgeDepositedKg(), b.leftKg(), b.flowingKg(), b.depositedKg(), r.endS());
        assertEquals(0, b.flowingKg(), "nothing still moves");
        assertEquals(0, b.leftKg(), "nothing left the domain");
        assertTrue(b.loftedKg() > 0 && b.surgeDepositedKg() > 0, "part settled, part lofted");
        // the surge takes in air on the way (Dellino et al. 2019), and that air lofts with it
        assertTrue(b.entrainedKg() > 0, "air taken in");
        assertEquals(b.inKg() + b.entrainedKg() - b.surgeDepositedKg() - b.depositedKg(), b.loftedKg(), 1e-9 * b.inKg(),
                "lofted = in + air taken in - settled");
        double lofted = 0;
        for (int c = 0; c < n * n; c++) {
            lofted += r.loftedKg()[c];
            if (r.loftedKg()[c] > 0) assertTrue(r.loftedS()[c] > 0 && r.loftedS()[c] <= r.endS(), "lofted with its time");
        }
        assertEquals(b.loftedKg(), lofted, 1e-6 * b.loftedKg(), "lofted per cell");
    }

    @Test
    void theEntrainmentLawIsDellinosPowerLawWithinItsRange() {
        // Dellino et al. 2019 eq. 11: E = 0.21 Ri0^-1.1, verified for Ri0 0.25-5.95
        assertEquals(0.21, DiluteLayer.airEntrainment(1), 1e-12);
        assertEquals(0.21 * Math.pow(2, -1.1), DiluteLayer.airEntrainment(2), 1e-12);
        assertEquals(DiluteLayer.airEntrainment(0.25), DiluteLayer.airEntrainment(0.01), 0, "held at the range's low end");
        assertEquals(DiluteLayer.airEntrainment(5.95), DiluteLayer.airEntrainment(100), 0, "and at its high end");
        // eq. 3: g' over the air's density
        assertEquals(DenseLayer.G * (5 - 1) / 1.0 * 50 / 400, DiluteLayer.richardson(5, 1, 50, 1, 20), 1e-12);
    }

    @Test
    void theAirTakenInIsEVdtAndMixesToOneTemperature() {
        // one cell of a surge moving at 20 m/s, 50 m thick at 5 kg/m3, 0.64 kg/m3 of it gas, all at 1100 K; no dense layer under it
        DiluteLayer.Params noRise = new DiluteLayer.Params(K.surgeDrag(), 0, K.mixtureDensity());
        DiluteLayer layer = new DiluteLayer(1, 1, 40, surge(1, 0, 0, 0, noRise), SURGE_C);
        layer.maxSpeed(new float[1], new double[1]); // flat: cos a 1
        double hs = 50, rhoS = 5, gas = 0.64 * hs, v = 20, tk = 1100, dt = 0.1;
        layer.hs[0] = hs;
        layer.m[0] = rhoS * hs;
        layer.g[0] = gas;
        layer.px[0] = rhoS * hs * v;
        double clasts = rhoS * hs - gas, cap = clasts * CP + gas * Column.C_AIR;
        layer.q[0] = cap * tk;
        double e = DiluteLayer.airEntrainment(DenseLayer.G * (rhoS - RHO_A) / RHO_A * hs / (v * v)), m3 = e * v * dt, kg = RHO_A * m3;
        double mixed = (cap * tk + kg * Column.C_AIR * AIR_K) / (cap + kg * Column.C_AIR);
        double expectedHs = clasts / RHO_P + (hs - clasts / RHO_P) * mixed / tk + m3 * mixed / AIR_K;
        layer.exchange(0, dt, new double[1], new double[1], new double[1], new double[1], RHO);
        System.out.printf("air: E %.3f, %.3f m3/m2 of air at %.0f K into %.0f K: %.2f K, hs %.4f -> %.4f m%n", e, m3, AIR_K, tk,
                layer.temperatureK(0), hs, layer.hs[0]);
        assertEquals(gas + kg, layer.g[0], 1e-12 * gas, "the air joins the carried mass");
        assertEquals(kg, layer.a[0], 1e-12 * kg, "and is traced as air");
        // the air comes in at rest: the momentum is kept, then what settles takes its share at the mixture's speed
        assertEquals(rhoS * hs * v * layer.m[0] / (rhoS * hs + kg), layer.px[0], 1e-9 * layer.px[0], "momentum");
        assertEquals(mixed, layer.temperatureK(0), 1e-9 * tk, "one temperature, by heat over heat capacity");
        assertEquals(expectedHs, layer.hs[0], 1e-9 * hs, "the gas swells with the heat it takes, the air with the heat it gains");
        assertTrue(layer.hs[0] > hs + m3, "the air heated by the clasts takes more room than it came in with");
    }

    @Test
    void aSurgeCoolsAndThinsInDensityAsItRunsOut() {
        int n = 61;
        double dx = 20, mid = n * dx / 2;
        DenseLayer.Result r = DenseLayer.solve(input(n, n, dx, new float[n * n], new boolean[n * n], 0, 30, mid, mid, dx, 0, DenseLayer.VELOCITY_COEFF,
                7200, surge(n * n, 5e4, 5, 20, K)));
        // the mean temperature at its peak of the cells in rings around the source
        double[] sum = new double[n], cnt = new double[n];
        for (int k = 0; k < n; k++)
            for (int i = 0; i < n; i++) {
                float c = r.surgePeakC()[i + k * n];
                if (c != c) continue;
                int ring = (int) (Math.hypot((i + 0.5) * dx - mid, (k + 0.5) * dx - mid) / dx);
                sum[ring] += c;
                cnt[ring]++;
                assertTrue(c <= SURGE_C + 1e-3 && c >= AIR_K - 273.15 - 1e-3, "between the air's and the source's temperature");
            }
        int near = 2, far = 0;
        for (int i = 0; i < n; i++) if (cnt[i] > 0) far = i;
        System.out.printf("cooling: %.1f C at %d m, %.1f C at %d m (source %.0f C, air %.1f C); lofted at %.1f C, %.3e kg of air of %.3e kg lofted%n",
                sum[near] / cnt[near], near * (int) dx, sum[far] / cnt[far], far * (int) dx, SURGE_C, AIR_K - 273.15,
                r.lofting().temperatureK() - 273.15, r.lofting().airKg(), r.books().loftedKg());
        assertTrue(far > near && sum[far] / cnt[far] < sum[near] / cnt[near], "cooler farther out");
        assertTrue(r.lofting().airKg() > 0 && r.lofting().airKg() <= r.lofting().carriedKg(), "the lofted air is carried mass");
        assertTrue(r.lofting().temperatureK() > AIR_K && r.lofting().temperatureK() < SURGE_C + 273.15, "what lofted is warmer than the air");
    }

    static DenseLayer.Input cone(double surgeKgPerS) {
        int n = 40;
        double dx = 40;
        float[] g = DenseLayerTest.cone(n, dx, 20, 1e9);
        boolean[] water = new boolean[n * n];
        for (int k = 0; k < n; k++)
            for (int i = 0; i < 8; i++) water[i + k * n] = true; // a lake on the west side
        return input(n, n, dx, g, water, 2e7, 120, n * dx / 2, n * dx / 2, dx, 60, DenseLayer.VELOCITY_COEFF, 200,
                surge(n * n, surgeKgPerS, 5, 40, K));
    }

    @Test
    void theBooksCloseOverBothLayers() {
        DenseLayer.Result r = DenseLayer.solve(cone(2e6));
        DenseLayer.Books b = r.books();
        System.out.printf("books: in %.6e, deposited %.6e, from the surge %.6e, water %.6e, lofted %.6e, left %.6e, flowing %.6e%n", b.inKg(),
                b.depositedKg(), b.surgeDepositedKg(), b.underWaterKg(), b.loftedKg(), b.leftKg(), b.flowingKg());
        assertEquals((2e7 + 2e6) * 120, b.inKg(), 1e-9 * b.inKg());
        assertEquals(0, b.imbalanceKg(), 1e-9 * b.inKg(), "in = deposited + surge-deposited + under water + lofted + left + flowing");
        assertTrue(b.depositedKg() > 0 && b.surgeDepositedKg() > 0 && b.underWaterKg() > 0 && b.loftedKg() > 0 && b.leftKg() > 0,
                "every book is used");
    }

    @Test
    void twoRunsAreEqualBitForBit() {
        DenseLayer.Input in = cone(2e6);
        DenseLayer.Result a = DenseLayer.solve(in), b = DenseLayer.solve(in);
        assertArrayEquals(a.depositM(), b.depositM());
        assertArrayEquals(a.surgeDepositM(), b.surgeDepositM());
        assertArrayEquals(a.surgePressurePa(), b.surgePressurePa());
        assertArrayEquals(a.surgeX(), b.surgeX());
        assertArrayEquals(a.surgeDensity(), b.surgeDensity());
        assertArrayEquals(a.surgeArrivalS(), b.surgeArrivalS());
        assertArrayEquals(a.loftedKg(), b.loftedKg());
        assertArrayEquals(a.loftedS(), b.loftedS());
        assertEquals(a.books(), b.books());
        assertEquals(a.substeps(), b.substeps());
    }

    @Test
    void costProbe() {
        // the same run as DenseLayerTest.costProbe (P11a measured 14 ns a cell-substep), now with its surge
        int n = 112; // 12 544 cells
        double dx = 40;
        DenseLayer.Input in = DenseLayerTest.input(n, n, dx, DenseLayerTest.cone(n, dx, 12, 1500), new boolean[n * n], 2e6, 120, n * dx / 2,
                n * dx / 2, dx, 40, 7200);
        DenseLayer.solve(in); // warm-up
        long t0 = System.nanoTime();
        DenseLayer.Result r = DenseLayer.solve(in);
        double ms = (System.nanoTime() - t0) / 1e6;
        System.out.printf("cost: %d cells, %d substeps, %.1f ms, %.1f ns per cell-substep (P11a: 14 ns), flow %.0f s, lofted %.3e of %.3e kg%n",
                n * n, r.substeps(), ms, 1e6 * ms / ((double) r.substeps() * n * n), r.endS(), r.books().loftedKg(), r.books().inKg());
    }
}
