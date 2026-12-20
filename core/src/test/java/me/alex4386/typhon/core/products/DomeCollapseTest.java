package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.lava.LavaWorld;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.plumbing.CarapaceGas;
import me.alex4386.typhon.core.plumbing.PlumbingEvent;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.testing.TerrainWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * The collapse of gas-pressurized domes (products P17c) against Voight &amp; Elsworth 2000 (read in full): their dome of
 * b = 200 m over a cavity of a = 15 m, unit weight 23.5 kN/m³, c 0.5 MPa and φ 25°, and their timing for κ = 10³ m²/day.
 */
class DomeCollapseTest {
    static final double B = 200, A = 15, UNIT_WEIGHT = 23.5e3, DAY = 86400;

    /** Their hemispherical dome on a lattice of {@code s} metres; all of it carapace where {@code carapace}, else all core. */
    static DomeCollapse.Grid hemisphere(double s, boolean carapace) {
        int half = (int) Math.ceil(B / s);
        DomeCollapse.Grid g = new DomeCollapse.Grid(2 * half + 1, s);
        for (int j = 0; j < g.n; j++) {
            for (int i = 0; i < g.n; i++) {
                double r = Math.hypot((i - g.centre) * s, (j - g.centre) * s);
                if (r >= B) continue;
                int k = g.index(i, j);
                g.lava[k] = true;
                g.floor[k] = 0;
                g.top[k] = Math.sqrt(B * B - r * r);
                g.crust[k] = carapace ? g.top[k] : 0;
                g.density[k] = UNIT_WEIGHT / Magma.GRAVITY;
            }
        }
        return g;
    }

    /** The steady gas of a cavity held at {@code pi} for ever. */
    static DomeCollapse.GasTable steady(double pi) {
        return new DomeCollapse.GasTable(new double[] {0}, new double[] {pi}, pi == 0 ? 0 : 1, A, B, Double.POSITIVE_INFINITY, 1);
    }

    @Test
    void anUnpressurisedDomeStandsAndTenMegapascalsBringItToFailureNearThirtyFiveDegrees() {
        DomeCollapse.Grid g = hemisphere(4, false);
        DomeCollapse.Critical none = DomeCollapse.critical(g, steady(0), 0, A);
        DomeCollapse.Critical five = DomeCollapse.critical(g, steady(5e6), 0, A);
        DomeCollapse.Critical ten = DomeCollapse.critical(g, steady(10e6), 0, A);
        assertNotNull(none);
        assertTrue(none.factor() > 1.1, "an unpressurised dome stands: " + none);
        assertTrue(five.factor() < none.factor() && ten.factor() < five.factor(), "gas lowers it: " + five + " " + ten);
        assertTrue(ten.factor() > 0.85 && ten.factor() <= 1.05, "10 MPa brings it to about 1: " + ten);
        double deg = Math.toDegrees(ten.alpha());
        assertTrue(deg >= 30 && deg <= 46, "on a plane near 35°: " + deg);
    }

    @Test
    void aFracturedCarapaceExfoliatesOnSteepPlanes() {
        DomeCollapse.Grid g = hemisphere(4, true);
        DomeCollapse.Critical c = DomeCollapse.critical(g, steady(0), 0, A);
        assertTrue(c.factor() < 1, "it fails: " + c);
        assertTrue(Math.toDegrees(c.alpha()) > 60, "on a plane steeper than its friction: " + Math.toDegrees(c.alpha()));
        DomeCollapse.Plane p = new DomeCollapse.Plane();
        assertTrue(DomeCollapse.plane(g, steady(0), 0, Math.toRadians(50), p));
        assertEquals(Math.tan(Math.toRadians(60)) / Math.tan(Math.toRadians(50)), p.factor(0), 1e-9, "c = 0: tan φ/tan α");
    }

    @Test
    void theGasTakesDaysToBringTheDomeDownWithShaking() {
        DomeCollapse.Grid g = hemisphere(4, false);
        double kappa = 1e3 / DAY, alpha = Math.toRadians(34);
        DomeCollapse.Plane p = new DomeCollapse.Plane();
        double[] t = {0}, dp = {10e6};
        double before = Double.NaN, crossed = Double.NaN;
        for (double days = 0.1; days <= 30; days *= 1.05) {
            DomeCollapse.GasTable gas = new DomeCollapse.GasTable(t, dp, 1, A, B, kappa, days * DAY);
            assertTrue(DomeCollapse.plane(g, gas, 0, alpha, p));
            double f = p.factor(0.1);
            if (before == before) assertTrue(f <= before + 1e-12, "it only falls while the gas spreads");
            if (f <= 1 && crossed != crossed) crossed = days;
            before = f;
        }
        assertTrue(crossed >= 1.5 && crossed <= 6, "it fails after days (about 4 in fig. 3): " + crossed);
        DomeCollapse.GasTable early = new DomeCollapse.GasTable(t, dp, 1, A, B, kappa, 0.1 * DAY);
        assertTrue(DomeCollapse.plane(g, early, 0, alpha, p));
        assertTrue(p.factor(0) > 1.2, "at first the gas has not reached the plane");
    }

    @Test
    void theShellsPressureIsVoightAndElsworthsErfcEarlyAndSteadyLate() {
        double kt = 0.25 * (B - A) * (B - A);
        for (double r = 20; r < B; r += 15) {
            double below = CarapaceGas.shell(r, A, B, kt * (1 - 1e-9)), above = CarapaceGas.shell(r, A, B, kt * (1 + 1e-9));
            assertEquals(below, above, 1e-6, "images and Fourier series meet at " + r);
            double steady = A / r * (B - r) / (B - A);
            assertEquals(steady, CarapaceGas.shell(r, A, B, 1e3 * kt), 1e-9, "steady");
        }
        double early = 50 * 50, r = 30;
        assertEquals(A / r * CarapaceGas.erfc((r - A) / (2 * Math.sqrt(early))), CarapaceGas.shell(r, A, B, early), 1e-6, "(a/r) erfc near the cavity");
        assertEquals(1, CarapaceGas.shell(A, A, B, early));
        assertEquals(0, CarapaceGas.shell(B, A, B, early));
    }

    @Test
    void theGasHistoryAddsItsStepsAndKeepsAFewOfThem() throws Exception {
        CarapaceGas g = new CarapaceGas();
        for (int i = 1; i <= 40; i++) g.record(i * 100, i * 1e5);
        assertEquals(CarapaceGas.MAX_STEPS, g.steps());
        assertEquals(40e5, g.pressurePa(), 1e-6);
        double r = 50, kappa = 1e3 / DAY;
        assertEquals(40e5 * CarapaceGas.shell(r, A, B, Double.POSITIVE_INFINITY), g.pressurePa(r, A, B, Double.POSITIVE_INFINITY, 1e9), 1e-3,
                "steady, the sum of the steps");
        g.record(5000, 40e5 + 10); // too small a change to keep
        assertEquals(40e5, g.pressurePa(), 1e-6);
        CarapaceGas back = new CarapaceGas();
        java.lang.reflect.Method read = CarapaceGas.class.getDeclaredMethod("read", com.google.gson.JsonObject.class);
        java.lang.reflect.Method json = CarapaceGas.class.getDeclaredMethod("toJson");
        read.setAccessible(true);
        json.setAccessible(true);
        read.invoke(back, json.invoke(g));
        assertEquals(g.pressurePa(r, A, B, kappa, 6000), back.pressurePa(r, A, B, kappa, 6000));
    }

    // ---- a dome in a lava field ----

    /** One block = 5 m. */
    static final GeoScale SCALE = new GeoScale(5, 40, 63, 1);

    static final class Rig implements DomeCollapse.World {
        final TerrainWorld ground = new TerrainWorld((x, z) -> 100);
        final LavaField field;
        final DepositLedger ledger;
        final DomeCollapse domes;
        final List<PlumbingEvent> events = new ArrayList<>();
        double clock;

        Rig() {
            LavaConfig config = new LavaConfig();
            config.maxCellUpdatesPerStep = config.maxBlocksPerStep = Integer.MAX_VALUE;
            field = new LavaWorld(new WorldReads(ground)).field(1, "main", config, SCALE,
                    new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE), 0, 0);
            ledger = new DepositLedger(new WorldReads(ground), null, new DepositLedger.Context() {
                @Override
                public double clockS() {
                    return clock;
                }

                @Override
                public double ambientC(int x, int z) {
                    return 15;
                }

                @Override
                public double diffusivity() {
                    return 1e-6;
                }
            });
            domes = new DomeCollapse(ledger, this);
            domes.events((uid, e) -> events.add(e));
            // a rhyolite dome, its crust grown for two hours
            Magma dome = new Magma(74, 850, 0.1, 0.45);
            field.source(0, 0, 5, dome);
            run(1800);
            field.source(0, 0, 0, dome);
            run(7200);
        }

        void run(int seconds) {
            for (int t = 0; t < seconds; t += 10) {
                field.lava.advance(ground, 10);
                field.step(ground, 10);
                clock += 10;
            }
        }

        @Override
        public LavaField field(long uid, String vent) {
            return field;
        }

        @Override
        public int floorY(int x, int z) {
            return 100;
        }

        @Override
        public double clockS() {
            return clock;
        }

        /** The cavity held at {@code pi} since long ago, shaken by {@code shake}; looked at under {@code budget} until done. */
        void look(double pi, double shake, java.util.function.Supplier<StepBudget> budget) {
            CarapaceGas gas = new CarapaceGas();
            gas.record(0, pi);
            domes.watch(1, "main", 0, 100, 0, true, 5, 1, gas, 1e9, shake, SCALE);
            for (int i = 0; i < 1_000_000 && domes.domes() > 0; i++) {
                DomeCollapse.Dome d = domes.first();
                if (d.job == null && !d.due) break;
                domes.step(clock, budget.get());
                if (d.job == null && domes.collapses > 0) break;
            }
        }
    }

    @Test
    void aFailingSectorGoesAsTalusAndAHotCoreWithItsMassKept() {
        Rig rig = new Rig();
        double before = rig.field.stats().removedM3();
        rig.look(12e6, 0, StepBudget::unlimited);
        assertTrue(rig.domes.collapses > 0, "a dome under 12 MPa fails");
        PlumbingEvent.DomeCollapse e = (PlumbingEvent.DomeCollapse) rig.events.get(0);
        assertTrue(e.factorOfSafety() <= 1, "at F_s ≤ 1: " + e);
        DomeCollapse d = rig.domes;
        assertEquals(d.removedM3, rig.field.stats().removedM3() - before, 1e-9 * d.removedM3, "the lava taken is the field's");
        assertEquals(d.removedM3, d.talusM3 + d.hotM3, 1e-9 * d.removedM3, "talus and hot core make up the block");
        assertTrue(d.talusM3 > 0, "its carapace piles up as talus");
        assertTrue(d.hotM3 > 0 && d.hotKg > 0, "its hot core runs");
        double density = d.hotKg / d.hotM3;
        assertTrue(density > 1000 && density < rig.field.config.densityKgPerM3 + 1e-9, "the core's mass is its volume at its density: " + density);
        assertEquals(e.volumeM3(), e.talusM3() + e.hotKg() / density, 1e-6 * e.volumeM3());
    }

    /** Without gas or shaking its hot core stands; its margin, steeper than the carapace's friction, sheds carapace as talus. */
    @Test
    void aDomeWithoutGasOrShakingOnlyShedsItsCarapace() {
        Rig rig = new Rig();
        rig.look(0, 0, StepBudget::unlimited);
        assertTrue(rig.domes.sweeps > 0, "it was looked at");
        assertEquals(0, rig.domes.hotKg, "no hot core goes");
        for (PlumbingEvent e : rig.events) {
            PlumbingEvent.DomeCollapse c = (PlumbingEvent.DomeCollapse) e;
            assertTrue(c.planeDeg() > DomeCollapse.CARAPACE_FRICTION_DEG, "on a plane steeper than 60°: " + c);
            assertEquals(c.volumeM3(), c.talusM3(), 1e-9 * c.volumeM3());
        }
    }

    @Test
    void aLookInSmallPiecesEndsAsOneInOneGoAndRunsAgainTheSame() {
        Rig whole = new Rig(), pieces = new Rig(), again = new Rig();
        whole.look(12e6, 0, StepBudget::unlimited);
        pieces.look(12e6, 0, () -> StepBudget.ofUnits(50));
        again.look(12e6, 0, StepBudget::unlimited);
        assertTrue(whole.domes.collapses > 0);
        for (Rig r : new Rig[] {pieces, again}) {
            assertEquals(whole.domes.collapses, r.domes.collapses);
            assertEquals(whole.domes.removedM3, r.domes.removedM3);
            assertEquals(whole.domes.talusM3, r.domes.talusM3);
            assertEquals(whole.domes.hotKg, r.domes.hotKg);
            assertEquals(whole.field.stateHash(), r.field.stateHash(), "bit for bit");
            assertEquals(whole.events, r.events);
        }
    }
}
