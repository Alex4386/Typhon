package me.alex4386.typhon.core.radiant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.heat.SurfaceBalance;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.lava.LavaWorld;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.testing.TerrainWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

/** Exitance, surface temperatures, transmissivity and view factors of P29 (radiant heat, step R1). */
class RadianceTest {
    static final double K = 273.15, FLYNN_EMISSIVITY = 0.995;

    /** Flynn's Q/A: gross exitance, F = τ = 1, ε 0.995 for both components (Flynn 1992, p. 97). */
    static double flynn(double hotC, double crustC, double hotShare) {
        return Radiance.grossExitance(FLYNN_EMISSIVITY, 1 - hotShare, crustC + K, FLYNN_EMISSIVITY, hotC + K);
    }

    static void within3Percent(double expectedW, double actualW, String what) {
        assertEquals(expectedW, actualW, 0.03 * expectedW, what + ": " + actualW + " W/m²");
    }

    @Test
    void flynnSurfaceFluxesComeFromTheFormulaAlone() {
        // cooling lobe, Tables 4.1 and 4.2 (pp. 158-159): 72 kW/m² at t = 0, 13 kW/m² at 52 and 59 min
        within3Percent(72e3, flynn(1150, 768, 3.6e-2), "lobe, 0 min");
        within3Percent(13e3, flynn(900, 410, 5.3e-3), "lobe, 52 min");
        within3Percent(13e3, flynn(900, 390, 2.1e-2), "lobe, 59 min");
        // lava lake, Stage 3, Table 3.1 (p. 108): the ends of the range 3.0-6.3 kW/m² (examples 11 and 2)
        within3Percent(3.0e3, flynn(900, 208, 9.4e-7), "lake stage 3, low end");
        within3Percent(6.3e3, flynn(900, 304, 3.5e-6), "lake stage 3, high end");
        // lake fountains and vents, Table 3.5 (p. 113): about 25 kW/m² (examples 28 and 29, active vent)
        within3Percent(25e3, flynn(900, 528, 1.9e-2), "active vent");
        within3Percent(25e3, flynn(900, 528, 2.1e-2), "active vent");
        // channel centre near the fountain (p. 148): 10 % at 1100 °C, crust 970 °C; over 140 kW/m² (p. 155)
        double channel = flynn(1100, 970, 0.10);
        assertTrue(channel > 140e3, "channel: " + channel);
    }

    @Test
    void netExitanceTakesOffWhatTheAirSendsBack() {
        double gross = Radiance.grossExitance(0.95, 0.9, 900, 0.6, 1400), air = 293.15;
        double back = Radiance.SIGMA * (0.95 * 0.9 + 0.6 * 0.1) * Math.pow(air, 4);
        assertEquals(gross - back, Radiance.netExitance(0.95, 0.9, 900, 0.6, 1400, air), 1e-9 * gross);
        assertEquals(0, Radiance.netExitance(0.95, air, air), 1e-12, "a surface at the air temperature gives nothing");
    }

    @Test
    void wayneTransmissivity() {
        // HSE RR1196 eqs. 104-106 at 25 °C and 60 % RH, our calc in RadiantHeat-lava-radiance-summary.md
        assertEquals(0.84, Radiance.transmissivity(10, 25, 0.6), 0.01);
        assertEquals(0.68, Radiance.transmissivity(100, 25, 0.6), 0.01);
        assertEquals(0.47, Radiance.transmissivity(1000, 25, 0.6), 0.01);
        // under 10 m the air takes nothing; past 1 km the 1 km value holds (Johnson 1992)
        assertEquals(1, Radiance.transmissivity(9.9, 25, 0.6));
        assertEquals(Radiance.transmissivity(1000, 25, 0.6), Radiance.transmissivity(5000, 25, 0.6));
        // dry air: X(H2O) = 1, a finite τ under 1
        double dry = Radiance.transmissivity(100, 25, 0);
        assertTrue(Double.isFinite(dry) && dry > Radiance.transmissivity(100, 25, 0.6) && dry < 1.01, "dry: " + dry);
        // outside 253-313 K the air is clamped
        assertEquals(Radiance.transmissivity(100, 313 - K, 0.6), Radiance.transmissivity(100, 60, 0.6));
        assertEquals(Radiance.transmissivity(100, 253 - K, 0.6), Radiance.transmissivity(100, -60, 0.6));
        assertTrue(Double.isFinite(Radiance.transmissivity(100, -60, 0.6)));
    }

    @Test
    void onePatchFollowsTheInverseSquareAndNearsB12() {
        double side = 10, area = side * side;
        // straight below a receiver facing down, in the far field: F d² is constant
        double at3 = Radiance.farField(area, 0, 3 * side, 0, 0, 1, 0, 0, -1, 0) * 9 * side * side;
        for (double d : new double[] {5 * side, 10 * side, 100 * side}) {
            assertEquals(at3, Radiance.farField(area, 0, d, 0, 0, 1, 0, 0, -1, 0) * d * d, 1e-12 * at3);
        }
        // at 2.5 sides, against a coaxial disc of the same area (B-12): the far form is r²/h² high,
        // 5.1 % of B-12, 4.9 % of the far value
        double h = 2.5 * side, r = Math.sqrt(area / Math.PI);
        double far = Radiance.farField(area, 0, h, 0, 0, 1, 0, 0, -1, 0), exact = Radiance.coaxialDisc(h, r);
        assertEquals(1 + r * r / (h * h), far / exact, 1e-12);
        assertTrue(far > exact && (far - exact) / far < 0.05, "far " + far + " against B-12 " + exact);
        assertTrue(Radiance.near(2.5 * side, side) && !Radiance.near(3 * side, side));
    }

    @Test
    void aDiscOfSmallFarCellsSumsToB12() {
        double h = 10, radius = 10, ring = 0.25, sum = 0;
        for (double r0 = 0; r0 < radius - 1e-9; r0 += ring) {
            double r1 = r0 + ring, mid = 0.5 * (r0 + r1);
            int segments = Math.max(4, (int) Math.ceil(2 * Math.PI * mid / ring));
            double area = Math.PI * (r1 * r1 - r0 * r0) / segments;
            for (int i = 0; i < segments; i++) {
                double angle = 2 * Math.PI * (i + 0.5) / segments, x = mid * Math.cos(angle), z = mid * Math.sin(angle);
                double distance = Math.sqrt(h * h + mid * mid), cellSide = Math.max(ring, 2 * Math.PI * mid / segments);
                assertFalse(Radiance.near(distance, cellSide), "each cell is beyond the near switch");
                sum += Radiance.farField(area, -x, h, -z, 0, 1, 0, 0, -1, 0);
            }
        }
        assertEquals(Radiance.coaxialDisc(h, radius), sum, 1e-3 * sum);
    }

    /** cos θ_s cos θ_r / (π d²) over a rectangle of the lava top, {@code c} under the receiver, by the midpoint rule. */
    static double integrated(int nx, int ny, int nz, double x0, double x1, double z0, double z1, double c) {
        int n = 600;
        double dx = (x1 - x0) / n, dz = (z1 - z0) / n, sum = 0;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                double x = x0 + (i + 0.5) * dx, z = z0 + (j + 0.5) * dz;
                sum += Radiance.farField(dx * dz, -x, c, -z, 0, 1, 0, nx, ny, nz);
            }
        }
        return sum;
    }

    @Test
    void cornersAddUpToTheWholeRectangle() {
        // B-3, the foot inside: the four corner rectangles
        double whole = Radiance.toTop(0, -1, 0, -1, 3, -2, 4, 2);
        double parts = Radiance.parallelCorner(1, 2, 2) + Radiance.parallelCorner(3, 2, 2) + Radiance.parallelCorner(1, 4, 2)
                + Radiance.parallelCorner(3, 4, 2);
        assertEquals(parts, whole, 1e-15);
        assertEquals(integrated(0, -1, 0, -1, 3, -2, 4, 2), whole, 1e-4 * whole);
        // and off to one side, by differences
        double off = Radiance.toTop(0, -1, 0, 2, 5, 1, 4, 2);
        assertEquals(integrated(0, -1, 0, 2, 5, 1, 4, 2), off, 1e-4 * off);
        assertEquals(1, Radiance.toTop(0, -1, 0, -1e7, 1e7, -1e7, 1e7, 2), 1e-6, "a plane fills the view");

        // B-4, a face looking along +x: the two corner rectangles either side of its foot
        double wall = Radiance.toTop(1, 0, 0, 0, 5, -2, 3, 1.5);
        assertEquals(Radiance.perpendicularCorner(5, 2, 1.5) + Radiance.perpendicularCorner(5, 3, 1.5), wall, 1e-15);
        assertEquals(integrated(1, 0, 0, 0, 5, -2, 3, 1.5), wall, 1e-4 * wall);
        double aside = Radiance.toTop(0, 0, -1, 2, 6, -4, -1, 1.5);
        assertEquals(integrated(0, 0, -1, 2, 6, -4, -1, 1.5), aside, 1e-4 * aside);
        assertEquals(0.5, Radiance.toTop(-1, 0, 0, -1e7, 1e7, -1e7, 1e7, 2), 1e-6, "a side face sees the plane below with half its view");
        // a rectangle straddling the face's plane counts only in front of it
        assertEquals(Radiance.toTop(1, 0, 0, 0, 5, -2, 3, 1.5), Radiance.toTop(1, 0, 0, -4, 5, -2, 3, 1.5), 1e-15);
    }

    @Test
    void aFaceSeesTheTopOnlyFromAboveAndFacingIt() {
        // a vertical face beside a 10 m cell, a metre over its top, the cell's edge in the face's plane
        double side = Radiance.toTop(1, 0, 0, 0, 10, -5, 5, 1);
        assertEquals(2 * Radiance.perpendicularCorner(10, 5, 1), side, 1e-15, "B-4");
        assertEquals(0, Radiance.toTop(-1, 0, 0, 0, 10, -5, 5, 1), "facing away");
        // an upward face below the lava top, or above it: the top's back, or nothing in front
        assertEquals(0, Radiance.toTop(0, 1, 0, -5, 5, -5, 5, -1));
        assertEquals(0, Radiance.toTop(0, 1, 0, -5, 5, -5, 5, 1));
        // a side face below the top and a downward face below it see nothing of it either
        assertEquals(0, Radiance.toTop(1, 0, 0, 0, 10, -5, 5, -1));
        assertEquals(0, Radiance.toTop(0, -1, 0, -5, 5, -5, 5, -1));
        assertEquals(0, Radiance.farField(100, 0, -5, 0, 0, 1, 0, 0, -1, 0), "far: below the source's plane");
        assertEquals(0, Radiance.farField(100, 0, 5, 0, 0, 1, 0, 0, 1, 0), "far: facing away");
    }

    @Test
    void theSurfaceSolveIsTheOneLavaFieldCooledWithBeforeTheMove() {
        // LavaField.surfaceLoss's loop as it stood before SurfaceBalance: the same bits
        double radiation = 0.95 * Radiance.SIGMA, convection = 50;
        for (double coreC : new double[] {700, 1000, 1150, 1250}) {
            for (double crust : new double[] {1e-5, 1e-3, 0.044, 0.4, 3}) {
                for (double airC : new double[] {-30, 20, 45}) {
                    double conductance = 1 / crust, core = coreC + 273.15, air = airC + 273.15;
                    double air4 = air * air * air * air, surface = core;
                    for (int i = 0; i < 6; i++) {
                        double cubed = surface * surface * surface;
                        double balance = conductance * (core - surface) - radiation * (cubed * surface - air4)
                                - convection * (surface - air);
                        surface += balance / (conductance + 4 * radiation * cubed + convection);
                    }
                    assertEquals(surface, SurfaceBalance.surfaceK(conductance, core, air, radiation, convection), 0.0);
                }
            }
        }
    }

    @Test
    void aThinSlabLeavesTheHalfSpace() {
        LavaConfig config = new LavaConfig();
        double kappa = config.groundConductivityWPerMK / config.groundHeatCapacityJPerM3K;
        double rhoC = RockTable.density(BlockKind.SCORIA) * RockTable.specificHeat(BlockKind.SCORIA);
        double slab = 0.02, frozenC = 1100, airC = 20, eps = config.emissivity, h = config.convectionWPerM2K;
        double switchS = slab * slab / (Math.PI * kappa);
        assertTrue(Radiance.halfSpace(slab, 0.9 * switchS, kappa) && !Radiance.halfSpace(slab, 1.1 * switchS, kappa));
        // before the switch: the half-space surface
        double t = 0.5 * switchS, depth = Math.sqrt(Math.PI * kappa * t);
        assertEquals(SurfaceBalance.surfaceK(kappa * rhoC / depth, frozenC + K, airC + K, eps * Radiance.SIGMA, h),
                Radiance.depositSurfaceK(frozenC, slab, t, kappa, rhoC, airC, eps, h), 0.0);
        // after it: the ledger's slab temperature, where that is below the half-space surface
        for (double late : new double[] {1.1 * switchS, 10 * switchS, 1e4 * switchS}) {
            double ledger = DepositLedger.slabTemperatureC(frozenC, slab, late, kappa, airC) + K;
            double halfSpace = SurfaceBalance.surfaceK(kappa * rhoC / Math.sqrt(Math.PI * kappa * late), frozenC + K, airC + K,
                    eps * Radiance.SIGMA, h);
            double surface = Radiance.depositSurfaceK(frozenC, slab, late, kappa, rhoC, airC, eps, h);
            assertEquals(Math.min(ledger, halfSpace), surface, 0.0, "at " + late + " s");
            System.out.printf("deposit at %.0f s: half-space %.1f K, ledger slab %.1f K%n", late, halfSpace, ledger);
        }
        // at the switch the ledger's slab is the warmer: alone it would make the surface jump up
        double justAfter = 1.0001 * switchS;
        assertTrue(DepositLedger.slabTemperatureC(frozenC, slab, justAfter, kappa, airC) + K
                > Radiance.depositSurfaceK(frozenC, slab, 0.9999 * switchS, kappa, rhoC, airC, eps, h) + 100);
        // and the surface never warms as the deposit cools, across the switch too
        double previous = Double.POSITIVE_INFINITY;
        for (double s = 0.01 * switchS; s < 1e5 * switchS; s *= 1.05) {
            double surface = Radiance.depositSurfaceK(frozenC, slab, s, kappa, rhoC, airC, eps, h);
            assertTrue(surface <= previous, "at " + s + " s: " + surface + " after " + previous);
            previous = surface;
        }
        assertEquals(frozenC + K, Radiance.depositSurfaceK(frozenC, slab, 0, kappa, rhoC, airC, eps, h), "just laid");
    }

    /** The expiry as it was solved before the closed form: bisection on log t over the surface (about 60 surface solves). */
    static double bisectedExpiryS(double frozenC, double slabM, double kappa, double rhoC, double airC, double eps, double h, double floor) {
        double air = airC + K;
        if (!(Radiance.netExitance(eps, frozenC + K, air) >= floor)) return 0;
        double lo = 1e-3, hi = 1;
        while (hi < 1e13 && Radiance.netExitance(eps, Radiance.depositSurfaceK(frozenC, slabM, hi, kappa, rhoC, airC, eps, h), air) >= floor) {
            lo = hi;
            hi *= 16;
        }
        if (hi >= 1e13) return 1e13;
        for (int i = 0; i < 48; i++) {
            double mid = Math.sqrt(lo * hi);
            if (Radiance.netExitance(eps, Radiance.depositSurfaceK(frozenC, slabM, mid, kappa, rhoC, airC, eps, h), air) >= floor) lo = mid;
            else hi = mid;
        }
        return hi;
    }

    @Test
    void theClosedFormExpiryIsTheBisectedOne() {
        LavaConfig config = new LavaConfig();
        double kappa = config.groundConductivityWPerMK / config.groundHeatCapacityJPerM3K, eps = config.emissivity, h = config.convectionWPerM2K;
        double worst = 0;
        int hot = 0, cases = 0;
        for (double rhoC : new double[] {1.5e6, 2.4e6, 3.0e6})
            for (double frozenC = 30; frozenC <= 1250; frozenC += 13.7)
                for (double lg = -4; lg <= 2; lg += 0.0731)
                    for (double airC = -30; airC <= 40; airC += 7.1) {
                        double slab = Math.pow(10, lg);
                        double bisected = bisectedExpiryS(frozenC, slab, kappa, rhoC, airC, eps, h, Radiance.Q_FLOOR);
                        double closed = Radiance.depositExpiryS(frozenC, slab, kappa, rhoC, airC, eps, h, Radiance.Q_FLOOR);
                        cases++;
                        // under the floor when laid: both 0
                        if (bisected == 0) {
                            assertEquals(0.0, closed, frozenC + " °C into " + airC + " °C");
                            continue;
                        }
                        hot++;
                        // the bisection starts at 1 ms: below that it cannot tell
                        if (bisected <= 2e-3) {
                            assertTrue(closed <= bisected, frozenC + " °C, " + slab + " m: " + closed + " s against " + bisected);
                            continue;
                        }
                        worst = Math.max(worst, Math.abs(closed / bisected - 1));
                        // the exitance crosses the floor at the closed form's expiry (at the switch it may drop past it)
                        if (closed < 1e13) {
                            String what = frozenC + " °C, " + slab + " m into " + airC + " °C at " + closed + " s";
                            double before = Radiance.depositSurfaceK(frozenC, slab, 0.999 * closed, kappa, rhoC, airC, eps, h);
                            double after = Radiance.depositSurfaceK(frozenC, slab, 1.001 * closed, kappa, rhoC, airC, eps, h);
                            assertTrue(Radiance.netExitance(eps, before, airC + K) >= Radiance.Q_FLOOR, what);
                            assertTrue(Radiance.netExitance(eps, after, airC + K) < Radiance.Q_FLOOR, what);
                        }
                    }
        System.out.printf("expiry: closed form against bisection over %d cases (%d hot): largest relative difference %.2g%n", cases, hot, worst);
        assertTrue(hot > 1000, "the sweep reaches hot deposits: " + hot);
        assertTrue(worst < 1e-5, "largest relative difference " + worst);
    }

    // ---- from the lava field's own state ----

    static final Magma BASALT = new Magma(50, 1150, 0.1, 0);
    /** One block = 5 m, as in LavaFieldTest. */
    static final GeoScale SCALE = new GeoScale(5, 40, 63, 1);

    static LavaConfig unbounded() {
        LavaConfig config = new LavaConfig();
        config.maxCellUpdatesPerStep = config.maxBlocksPerStep = Integer.MAX_VALUE;
        return config;
    }

    static LavaWorld lavaWorld(TerrainWorld world, double airC) {
        LavaWorld lava = new LavaWorld(new WorldReads(world));
        lava.defaultAmbientC = airC;
        return lava;
    }

    static LavaField field(LavaWorld lava, LavaConfig config) {
        return lava.field(1, "main", config, SCALE, new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE), 0, 0);
    }

    static void run(LavaWorld lava, LavaField field, TerrainWorld world, int seconds) {
        for (int t = 0; t < seconds; t += 10) {
            lava.advance(world, 10);
            field.step(world, 10);
        }
    }

    static double exitance(LavaField field, LavaConfig config, int x, int z, double airC) {
        double surface = Radiance.lavaSurfaceK(field.temperatureC(x, z), field.crustM(x, z), airC, config);
        return Radiance.grossExitance(config.emissivity, surface);
    }

    @Test
    void aStillPondRadiatesAsFlynnsLake() {
        // a basalt pond in a pit, 3 × 3 cells of 5 m, about 5 m deep, in air of 20 °C
        double airC = 20;
        TerrainWorld world = new TerrainWorld((x, z) -> Math.abs(x) <= 1 && Math.abs(z) <= 1 ? 98 : 100);
        LavaWorld lava = lavaWorld(world, airC);
        LavaConfig config = unbounded();
        LavaField pond = field(lava, config);
        pond.add(0, 0, 9 * 5 * SCALE.columnAreaM2(), BASALT);
        run(lava, pond, world, 20 * 60);
        double at20 = exitance(pond, config, 0, 0, airC);
        System.out.printf("pond at 20 min: crust %.4f m, core %.1f °C, surface %.1f °C, gross exitance %.2f kW/m²%n",
                pond.crustM(0, 0), pond.temperatureC(0, 0),
                Radiance.lavaSurfaceK(pond.temperatureC(0, 0), pond.crustM(0, 0), airC, config) - K, at20 / 1e3);
        run(lava, pond, world, 10 * 60);
        double at30 = exitance(pond, config, 0, 0, airC);
        System.out.printf("pond at 30 min: crust %.4f m, core %.1f °C, surface %.1f °C, gross exitance %.2f kW/m²%n",
                pond.crustM(0, 0), pond.temperatureC(0, 0),
                Radiance.lavaSurfaceK(pond.temperatureC(0, 0), pond.crustM(0, 0), airC, config) - K, at30 / 1e3);
        // Flynn's lake, Stage 3: 3.0-6.3 kW/m² for crust under 30 min old
        assertTrue(at30 >= 3.0e3 && at30 <= 6.3e3, "pond at 30 min: " + at30);
        // a pond does not inflate: under the lobe at equal age (Table 4.2: 34 kW/m² at 20 min, 27 at 29)
        assertTrue(at20 < 18760 / 0.55 && at30 < 14736 / 0.55, at20 + ", " + at30);
    }

    @Test
    void aChannelCellNearTheVentRadiatesAsFlynnsChannel() {
        // ground falling one block every three blocks towards +x; a vent erupting 5 m³/s
        double airC = 20;
        TerrainWorld world = new TerrainWorld((x, z) -> 100 - Math.floorDiv(x, 3));
        LavaWorld lava = lavaWorld(world, airC);
        LavaConfig config = unbounded();
        LavaField field = field(lava, config);
        field.source(0, 0, 5, BASALT);
        run(lava, field, world, 10 * 60);
        double e = exitance(field, config, 1, 0, airC);
        System.out.printf("channel cell (1, 0) at 10 min: crust %.5f m, core %.1f °C, gross exitance %.1f kW/m²%n",
                field.crustM(1, 0), field.temperatureC(1, 0), e / 1e3);
        // Flynn's channel near a fountain: over 140 kW/m² (p. 155)
        assertTrue(e > 140e3, "channel: " + e);
    }

    @Test
    void thePolygonFormMatchesB3AndB4AndClipsWhatIsBehind() {
        double[] scratch = new double[15];
        // B-3: a parallel rectangle a × b at c, the normal through a corner
        double a = 3, b = 2, c = 1.5;
        double[] parallel = {0, 0, c, a, 0, c, a, b, c, 0, b, c};
        assertEquals(Radiance.parallelCorner(a, b, c), Radiance.polygon(parallel, 4, 0, 0, 1, scratch), 1e-12, "B-3");
        // B-4: a perpendicular rectangle, a along the element's normal (up), b wide, c away, one bottom corner in line
        double[] wall = {0, 0, c, b, 0, c, b, a, c, 0, a, c};
        assertEquals(Radiance.perpendicularCorner(a, b, c), Radiance.polygon(wall, 4, 0, 1, 0, scratch), 1e-12, "B-4");
        // the same wall reaching as far below the element's plane: the half behind it is not seen
        double[] through = {0, -a, c, b, -a, c, b, a, c, 0, a, c};
        assertEquals(Radiance.perpendicularCorner(a, b, c), Radiance.polygon(through, 4, 0, 1, 0, scratch), 1e-12, "clipped");
        // wholly behind: nothing; the corners' order does not matter
        double[] behind = {0, -1, c, b, -1, c, b, -a, c, 0, -a, c};
        assertEquals(0, Radiance.polygon(behind, 4, 0, 1, 0, scratch));
        double[] reversed = {0, b, c, a, b, c, a, 0, c, 0, 0, c};
        assertEquals(Radiance.parallelCorner(a, b, c), Radiance.polygon(reversed, 4, 0, 0, 1, scratch), 1e-12, "reversed");
    }
}
