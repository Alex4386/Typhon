package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.products.BombField;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

/**
 * The bombs of a vent under standing water (products P15b): the floor throws nothing into the air, the column's fall-back
 * leaves from the water's surface, and the submarine fountain is laid on the floor within its run-out. The vent's output is
 * the conduit's own under that water (P15a); the field is fed as the plumbing feeds it.
 */
class SubmergedBombsTest {
    static final int TOP = PlumbingRig.VENT_Y + 1;
    static final ConduitConfig C = new ConduitConfig();

    /** A bomb field over flat ground at {@code TOP} under {@code water} blocks of standing water. */
    static final class Run implements BombField.World {
        final int water;
        final DepositLedger ledger;
        final BombField bombs;
        final ConduitState conduit = new ConduitState("main", 0, PlumbingRig.VENT_Y, 0, 0, null, C);
        double clock;

        Run(int water, double radiusM) {
            this.water = water;
            conduit.radiusM = radiusM;
            ledger = new DepositLedger(new WorldReads(new TestWorld()), null, new DepositLedger.Context() {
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
        }

        /** The conduit's output under this water, fed to the field for {@code dtS}, then landed. */
        VentOutput erupt(double wt, double drivePa, double dtS) {
            double depthM = PlumbingRig.SCALE.blocksToMetres(water);
            VentOutput out = Conduit.solve(new ConduitInput(3000, conduit.radiusM, 2700, C), new Magma(48, 1150, wt, 0.3, 0.05, 0.05), drivePa,
                    new VentEnvironment(depthM));
            bombs.step(PlumbingRig.UID, conduit, out, dtS, PlumbingRig.SCALE, new PlumbingRig().settings);
            return out;
        }

        void land() {
            for (int i = 0; i < 400 && bombs.busy(); i++) {
                clock += 1;
                bombs.step(clock, StepBudget.unlimited());
            }
            assertFalse(bombs.busy(), "all has landed");
        }

        /** Furthest column from the vent with a deposit (m), within {@code reach} blocks. */
        double farthestM(int reach) {
            double far = 0;
            for (int x = -reach; x <= reach; x++) {
                for (int z = -reach; z <= reach; z++) {
                    DepositGround.Column g = ledger.stored(x, TOP - 1, z);
                    if (g != null && (g.owed > 0 || g.residualM > 0)) far = Math.max(far, Math.hypot(x, z) * PlumbingRig.SCALE.metresPerBlock());
                }
            }
            return far;
        }

        @Override
        public double surfaceY(int x, int z) {
            return TOP;
        }

        @Override
        public double waterBlocks(int x, int z) {
            return water;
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

    /** A pipe of 5 m under 30 m of water: half its column passes up unmixed, and its fall-back leaves from the water's surface. */
    @Test
    void aSubmergedVentLaunchesItsFallFromTheWatersSurface() {
        Run run = new Run(3, 5);
        VentOutput out = run.erupt(0.5, 2e6, 1);
        assertTrue(out.columnFallKgPerS > 0 && out.fountainKgPerS > 0, "the column throws a fall-back, the floor a fountain");
        assertEquals(TOP + run.water, run.bombs.launchTopY(PlumbingRig.UID, "main", BombField.FALL), "the fall leaves from the water's surface");
        assertEquals(Integer.MIN_VALUE, run.bombs.launchTopY(PlumbingRig.UID, "main", BombField.JET), "nothing flies from the floor");
        assertEquals(Integer.MIN_VALUE, run.bombs.launchTopY(PlumbingRig.UID, "main", BombField.BURST), "nothing bursts from the floor");
        assertTrue(run.bombs.seaKg(PlumbingRig.UID, "main") > 0, "the floor's clots are laid on the floor");
        run.land();
        BombField b = run.bombs;
        assertEquals(b.launchedKg, b.depositedKg + b.splashedKg + b.airborneKg(), 1e-9 * b.launchedKg, "the books close");
        assertEquals(b.depositedKg, b.underwaterKg, 1e-9 * b.depositedKg, "all of it landed under water");
    }

    /**
     * A narrow pipe under 50 m whose mixed jet falls back short of the surface (Head &amp; Wilson 2003): nothing flies, and the
     * submarine fountain is laid on the floor within its run-out, about 2 h_f.
     */
    @Test
    void aJetShortOfTheSurfaceLaunchesNothingAndLaysItsFountainUnderWater() {
        Run run = new Run(5, 2);
        VentOutput out = run.erupt(1, 1e7, 1);
        assertEquals(0, out.columnKgPerS, "no column");
        assertTrue(out.submarineFountainKgPerS > 0 && out.submarineRunoutM > 0, "a submarine fountain");
        assertEquals(out.pdcSolidsKgPerS() - out.submarineFountainSolidsKgPerS(), out.currentSolidsKgPerS(), 1e-9 * out.pdcSolidsKgPerS(),
                "the density currents take the rest of the collapse");
        for (int l = 0; l < BombField.STEADY; l++) assertEquals(Integer.MIN_VALUE, run.bombs.launchTopY(PlumbingRig.UID, "main", l), "launch " + l);
        run.land();
        BombField b = run.bombs;
        double expected = (out.fountainKgPerS + out.burstKgPerS + out.submarineFountainSolidsKgPerS()) * 1;
        assertEquals(expected, b.launchedKg, 1e-9 * expected, "the floor's clots and the fountain's solids");
        assertEquals(b.launchedKg, b.depositedKg + b.splashedKg + b.airborneKg(), 1e-9 * b.launchedKg, "the books close");
        assertEquals(b.depositedKg, b.underwaterKg, 1e-9 * b.depositedKg, "all of it under water");
        double far = run.farthestM(40), half = PlumbingRig.SCALE.metresPerBlock() / 2;
        assertTrue(far > 0, "laid away from the vent");
        assertTrue(far <= out.submarineRunoutM + half, "within the run-out " + out.submarineRunoutM + " m: " + far);
    }
}
