package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.products.BombField;
import me.alex4386.typhon.core.products.ExplosionCrater;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * Discrete phreatomagmatic explosions of a wet vent (products plan P14b): a manual eruption from the
 * deep source, with a block (10 m) of standing water over the vent and an aquifer the conduit takes
 * water from. The water's work is owed by band and fires as explosions; the
 * shallow ones dig the vent's crater and throw it out through the bomb field, the deep ones stay
 * underground.
 */
class PhreatomagmaticTest {
    static final int TOP = PlumbingRig.VENT_Y + 1;
    /** Water the aquifer lets into the conduit (kg/s): beside the lake's, and alone. */
    static final double AQUIFER = 500, DEEP_AQUIFER = 5000;

    /** One run: the rig, a bomb field the crater's rock is thrown into, and what the explosions did. */
    static final class Run implements BombField.World {
        final PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        final BombField bombs;
        double clock;
        /** Each explosion as the host gets it, with the clock it was drained at. */
        final List<String> fired = new ArrayList<>();
        final List<PlumbingEvent.PhreatomagmaticExplosion> events = new ArrayList<>();
        /** The rock the crater's growth dug (kg), and each grown crater's radius in order. */
        double dugKg;
        final List<Double> radii = new ArrayList<>();
        int grown;
        /** Each sinking of the crater's floor: its radius, sink, depth thrown from and mass. */
        final List<double[]> sank = new ArrayList<>();

        Run(boolean wet) {
            this(wet ? 1 : 0, wet ? AQUIFER : 0);
        }

        /** {@code lakeBlocks} of standing water over the vent, and {@code aquifer} kg/s from the ground. */
        Run(int lakeBlocks, double aquifer) {
            DepositLedger ledger = new DepositLedger(new WorldReads(new TestWorld()), null, new DepositLedger.Context() {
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
            bombs = new BombField(ledger, this);
            rig.world.craters(new CraterListener() {
                @Override
                public void grew(long uid, int x, int topY, int z, ExplosionCrater.Blast b, double steamPa, double steamK,
                                 me.alex4386.typhon.core.settings.GeoScale scale, me.alex4386.typhon.core.settings.SettingsLayer settings) {
                    grown++;
                    radii.add(b.radiusM());
                    double kg = b.dugM3() * BombField.LITHIC_DENSITY;
                    dugKg += kg;
                    bombs.blast(x, topY, z, b.coneDepthM(), b.radiusM(), kg, steamPa, steamK, BlockKind.TUFF, Column.Air.STANDARD, scale, settings);
                    bombs.craterDug(x, z); // no digger here: the crater is written at once
                }

                @Override
                public void subsided(long uid, int x, int topY, int z, double radiusM, double sinkM, double fromDepthM, double kg, double steamPa,
                                     double steamK, me.alex4386.typhon.core.settings.GeoScale scale,
                                     me.alex4386.typhon.core.settings.SettingsLayer settings) {
                    // recorded, not thrown: the rig's ground does not sink, so the same floor would be emptied again
                    sank.add(new double[] {radiusM, sinkM, fromDepthM, kg});
                }
            });
            if (lakeBlocks > 0) rig.world.standingWater((x, z) -> x == 0 && z == 0 ? lakeBlocks : 0);
            if (aquifer > 0) rig.plumbing.aquiferForTests = c -> aquifer;
            assertNotNull(rig.plumbing.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL));
        }

        void run(int ticks, double dt) {
            for (int i = 0; i < ticks; i++) {
                rig.tick(dt);
                clock += dt;
                bombs.step(clock, StepBudget.unlimited());
                rig.plumbing.drainEvents(e -> {
                    if (e instanceof PlumbingEvent.PhreatomagmaticExplosion p) {
                        events.add(p);
                        fired.add(clock + ": " + p.x() + " " + p.y() + " " + p.z() + " " + Double.doubleToRawLongBits(p.depthM()) + " "
                                + Double.doubleToRawLongBits(p.energyJ()) + " " + Double.doubleToRawLongBits(p.radiusM()) + " " + p.contained());
                    }
                });
            }
        }

        void land() {
            for (int i = 0; i < 400 && bombs.busy(); i++) {
                clock += 1;
                bombs.step(clock, StepBudget.unlimited());
            }
            assertFalse(bombs.busy(), "the ejecta have landed");
        }

        WetBlasts state() {
            return rig.plumbing.wetBlasts("main");
        }

        @Override
        public double surfaceY(int x, int z) {
            return TOP;
        }

        @Override
        public double waterBlocks(int x, int z) {
            return 0;
        }

        @Override
        public boolean splash(long uid, String vent, int x, int z, double volumeM3, Magma magma) {
            return true;
        }

        @Override
        public double clockS() {
            return clock;
        }
    }

    static double owed(WetBlasts w) {
        double sum = 0;
        for (double j : w.owed.values()) sum += j;
        return sum;
    }

    @Test
    void twoRunsFireTheSameExplosionsBitForBit() {
        Run a = new Run(true), b = new Run(true);
        a.run(120, 30);
        b.run(120, 30);
        assertFalse(a.fired.isEmpty(), "the wet vent exploded");
        assertEquals(a.fired, b.fired, "the same explosions at the same times and depths");
        assertEquals(a.dugKg, b.dugKg);
    }

    @Test
    void theWorkOwedAndFiredIsTheWorkAccrued() {
        Run run = new Run(true);
        double lastRadius = 0;
        for (int i = 0; i < 120; i++) {
            run.run(1, 30);
            WetBlasts w = run.state();
            if (w == null) continue;
            assertTrue(w.crater.radiusM >= lastRadius, "the crater never shrinks: " + w.crater.radiusM + " after " + lastRadius);
            lastRadius = w.crater.radiusM;
        }
        WetBlasts w = run.state();
        assertNotNull(w);
        assertTrue(w.fired > 0 && w.accruedJ > 0);
        assertEquals(w.accruedJ, w.firedJ + owed(w), 1e-9 * w.accruedJ, "fired + still owed = accrued");
        assertEquals(w.fired, run.events.size(), "each explosion told");
        // the lake's water explodes at the vent and makes a crater
        assertTrue(run.events.stream().anyMatch(e -> !e.contained()), "some made a crater");
        for (PlumbingEvent.PhreatomagmaticExplosion e : run.events) {
            double dBar = ExplosionCrater.scaledDepth(e.depthM(), e.energyJ());
            assertEquals(dBar >= ExplosionCrater.CONTAINED, e.contained(), "contained past 8e-3: " + dBar);
        }
        double last = 0;
        for (double r : run.radii) {
            assertTrue(r > last, "a crater only grows");
            last = r;
        }
    }

    /**
     * The aquifer's water alone meets the magma at the middle of the 5 km conduit (no groundwater here to tell where): its
     * explosions stay underground. Nothing is dug or thrown.
     */
    @Test
    void deepWaterOnlyExplodesUnderground() {
        Run run = new Run(0, DEEP_AQUIFER);
        run.run(240, 30);
        WetBlasts w = run.state();
        assertNotNull(w);
        assertFalse(run.events.isEmpty(), "it exploded");
        for (PlumbingEvent.PhreatomagmaticExplosion e : run.events) {
            assertTrue(e.contained(), "contained: " + ExplosionCrater.scaledDepth(e.depthM(), e.energyJ()));
            assertEquals(0, e.radiusM());
            assertTrue(e.y() < PlumbingRig.VENT_Y - 10, "deep: " + e.y());
        }
        assertEquals(0, run.grown, "nothing dug");
        assertEquals(0, run.bombs.launchedKg, "nothing thrown");
        assertEquals(0, w.crater.radiusM);
        ConduitState c = run.rig.plumbing.conduit("main");
        assertEquals(c.lengthM / 2, w.deepestM, PlumbingRig.SCALE.metresPerBlock() * 4 + 1, "at the middle of the conduit: " + w.deepestM);
        assertEquals(w.accruedJ, w.firedJ + owed(w), 1e-9 * w.accruedJ);
    }

    /** As the steam blasts' craters: what the crater's growth dug is thrown and lands, all of it, as tuff. */
    @Test
    void theEjectaLandedAreTheDugConesMass() {
        Run run = new Run(true);
        run.run(120, 30);
        run.land();
        assertTrue(run.grown > 0 && run.dugKg > 0, "the crater grew");
        BombField b = run.bombs;
        assertEquals(run.dugKg, b.launchedKg, 1e-9 * run.dugKg, "the dug rock was thrown, nothing else");
        assertEquals(run.dugKg, b.depositedKg, 1e-9 * run.dugKg, "and all of it landed");
        assertEquals(0, b.splashedKg);
        WetBlasts w = run.state();
        double cone = Math.PI / 3 * w.crater.radiusM * w.crater.radiusM * w.crater.depthM * BombField.LITHIC_DENSITY;
        assertEquals(cone, run.dugKg, 1e-9 * cone, "the growths add up to the crater's cone");
    }

    @Test
    void aSaveAndReopenKeepsTheWorkOwed() throws java.io.IOException {
        Run run = new Run(true);
        run.run(60, 30);
        WetBlasts w = run.state();
        assertNotNull(w);
        assertTrue(owed(w) > 0, "some work is owed");
        JsonObject saved = run.rig.plumbing.toJson();
        PlumbingRig fresh = new PlumbingRig().crust(-1500).observe(40);
        fresh.plumbing.load(saved);
        WetBlasts back = fresh.plumbing.wetBlasts("main");
        assertNotNull(back, "read back");
        assertEquals(w.owed, back.owed, "the same work owed by band");
        assertEquals(w.crater.radiusM, back.crater.radiusM);
        assertEquals(w.crater.depthM, back.crater.depthM);
        assertEquals(w.deepestM, back.deepestM);
        assertEquals(saved.toString(), fresh.plumbing.toJson().toString(), "loading what was saved changes nothing");
    }

    /**
     * The crater's floor sinks into the room the explosions under it empty (products maar-fill, White &amp; Ross 2011): never
     * deeper than the explosions nor than its walls at repose, and the mass thrown is that room of the fill.
     */
    @Test
    void theFloorSinksIntoTheRoomTheExplosionsEmptyUnderIt() {
        Run run = new Run(true);
        run.run(120, 30);
        assertTrue(run.grown > 0, "the crater grew");
        assertFalse(run.sank.isEmpty(), "its floor sank");
        for (double[] s : run.sank) {
            double radius = s[0], sink = s[1], from = s[2], kg = s[3];
            assertTrue(sink > 0 && sink <= from * (1 + 1e-12), "no deeper than the explosion: " + sink + " m of " + from);
            assertTrue(sink <= radius * ExplosionCrater.WALL_TAN * (1 + 1e-12), "no steeper than the walls' repose");
            double room = Math.PI / 3 * radius * radius * sink * me.alex4386.typhon.core.field.RockTable.density(ExplosionCrater.FILL);
            assertEquals(room, kg, 1e-9 * room, "the room's fill thrown");
        }
    }

    @Test
    void aDryConduitNeverFires() {
        Run run = new Run(false);
        run.run(120, 30);
        assertTrue(run.rig.plumbing.conduit("main").system.erupting, "it erupts");
        assertNull(run.state(), "no water worked on its magma");
        assertTrue(run.events.isEmpty());
        assertEquals(0, run.grown);
    }
}
