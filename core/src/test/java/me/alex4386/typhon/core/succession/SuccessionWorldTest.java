package me.alex4386.typhon.core.succession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.geo.EffectRules;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

/**
 * The succession engine (products plan P25c): the stage a chunk shows on load is the one a chunk kept loaded reached,
 * only columns whose stage moved are written, acid gas holds the stage, and a wide flow is gone over within the budget.
 */
class SuccessionWorldTest {
    static final double YEAR = SuccessionConstants.YEAR_S;

    static final class Rig implements DepositLedger.Context {
        final TestWorld world = new TestWorld();
        final WorldReads reads = new WorldReads(world);
        final DepositLedger ledger = new DepositLedger(reads, null, this);
        final BlockWriter writer = new BlockWriter();
        final SuccessionWorld engine;
        double clock, speed = 1, soilC = 15, so2Ppm;

        Rig() {
            world.ground(-64, -64, 127, 79, 40, 64);
            engine = new SuccessionWorld(ledger, writer, new SuccessionWorld.World() {
                @Override
                public double speed() {
                    return speed;
                }

                @Override
                public double metresPerBlock(int x, int z) {
                    return 10;
                }

                @Override
                public double elevationM(int x, int y, int z) {
                    return 0;
                }

                @Override
                public double climateC(int x, int z) {
                    return 15;
                }

                @Override
                public double downfall(int x, int z) {
                    return 0.8;
                }

                @Override
                public boolean tolerates(int x, int y, int z) {
                    return EffectRules.plantsTolerate(soilC, so2Ppm);
                }

                @Override
                public int minY() {
                    return world.minY;
                }

                @Override
                public int maxY() {
                    return world.maxY;
                }
            });
            engine.sweepSteps = 1;
            writer.receipt(BlockWriter.ALTER, engine::receipt);
        }

        /** Lava froze over the columns x0..x1, z0..z1 at time 0: a metre of rock, everything killed. */
        void flow(int x0, int z0, int x1, int z1) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    ledger.lavaFroze(x, z, 64, 1, 0, 0, 10, 1100, 1, 0, 0, 50, BlockKind.BASALT, false);
                    world.set(x, 65, z, BlockKind.BASALT);
                }
            }
        }

        /** One step at {@code t}: the engine, then the writes. */
        void step(double t, StepBudget budget) {
            clock = t;
            writer.newTick(Integer.MAX_VALUE);
            engine.step(t, budget);
            writer.flushAll(world);
        }

        DepositGround.Column at(int x, int z) {
            return ledger.storedIfLoaded(x, 65, z);
        }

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
    }

    /** Writes of the ops that show a life form. */
    private static int stageWrites(TestWorld world) {
        int n = 0;
        for (Alteration op : new Alteration[] {Alteration.MOSS, Alteration.HERB, Alteration.SHRUB, Alteration.TREE}) n += world.altered(op.ordinal());
        return n;
    }

    @Test
    void aChunkLoadedLateShowsWhatAChunkKeptLoadedReached() {
        Rig kept = new Rig(), late = new Rig();
        kept.flow(0, 0, 31, 15);
        late.flow(0, 0, 31, 15);
        kept.engine.chunkLoaded(0, 0);
        kept.engine.chunkLoaded(1, 0);
        double end = 60 * YEAR;
        for (double t = 0; t <= end; t += 0.25 * YEAR) kept.step(t, StepBudget.unlimited());
        kept.step(end, StepBudget.unlimited());
        late.clock = end;
        late.engine.chunkLoaded(0, 0);
        late.engine.chunkLoaded(1, 0);
        late.step(end, StepBudget.unlimited());

        int[] count = new int[SuccessionConstants.FORMS + 1];
        for (int z = 0; z <= 15; z++) {
            for (int x = 0; x <= 31; x++) {
                byte a = kept.at(x, z).shownStage, b = late.at(x, z).shownStage;
                assertEquals(a, b, "column " + x + ", " + z);
                count[a + 1]++;
            }
        }
        // a mixed ground: several stages side by side
        int stages = 0;
        for (int c : count) if (c > 0) stages++;
        assertTrue(stages >= 3, java.util.Arrays.toString(count));
        assertTrue(kept.engine.columnsWritten > late.engine.columnsWritten, "the kept chunks were written stage by stage");
        assertEquals(512 - count[0], late.engine.columnsWritten, "one write a column that moved, none for bare ground");
        assertEquals(late.engine.columnsWritten, stageWrites(late.world));
        // the first vascular stage brings its soil
        assertEquals(count[2] + count[3] + count[4], late.world.altered(Alteration.SOIL.ordinal()));
    }

    @Test
    void onlyColumnsWhoseStageMovedAreWritten() {
        Rig rig = new Rig();
        rig.flow(0, 0, 15, 15);
        rig.engine.chunkLoaded(0, 0);
        rig.step(40 * YEAR, StepBudget.unlimited());
        int first = stageWrites(rig.world);
        assertTrue(first > 0);
        // a sweep at the same time: nothing moved, nothing written
        rig.step(40 * YEAR, StepBudget.unlimited());
        rig.step(40 * YEAR, StepBudget.unlimited());
        assertEquals(first, stageWrites(rig.world));
        // a speed turned down never takes plants back
        rig.speed = 0.01;
        rig.step(41 * YEAR, StepBudget.unlimited());
        int shown = 0;
        for (int z = 0; z <= 15; z++) for (int x = 0; x <= 15; x++) if (rig.at(x, z).shownStage >= 0) shown++;
        assertEquals(first, shown);
        assertEquals(first, stageWrites(rig.world));
    }

    @Test
    void aRefusedWriteIsTriedAgain() {
        Rig rig = new Rig();
        rig.flow(0, 0, 15, 15);
        rig.world.closed.add(me.alex4386.typhon.core.platform.Keys.column(3, 3));
        rig.engine.chunkLoaded(0, 0);
        rig.step(40 * YEAR, StepBudget.unlimited());
        assertTrue(rig.engine.refused > 0 || rig.at(3, 3).shownStage < 0);
        assertEquals(0, rig.engine.inFlight(), "every write was answered");
        rig.world.closed.clear();
        rig.step(40 * YEAR, StepBudget.unlimited());
        Rig open = new Rig();
        open.flow(0, 0, 15, 15);
        open.engine.chunkLoaded(0, 0);
        open.step(40 * YEAR, StepBudget.unlimited());
        assertEquals(open.at(3, 3).shownStage, rig.at(3, 3).shownStage);
    }

    @Test
    void acidGasHoldsTheStage() {
        Rig rig = new Rig();
        rig.flow(0, 0, 15, 15);
        rig.so2Ppm = 2 * me.alex4386.typhon.core.gas.GasHazard.SO2_NAUSEA_PPM;
        rig.engine.chunkLoaded(0, 0);
        rig.step(40 * YEAR, StepBudget.unlimited());
        assertEquals(0, stageWrites(rig.world));
        assertTrue(rig.engine.held > 0);
        for (int z = 0; z <= 15; z++) for (int x = 0; x <= 15; x++) assertEquals(SuccessionConstants.SHOWN_NONE, rig.at(x, z).shownStage);
        SuccessionWorld.Report r = rig.engine.inspect(5, 5, rig.clock, new SuccessionWorld.Report());
        assertTrue(r.computed > r.shown);
        assertEquals(SuccessionWorld.Hold.HOT_OR_SOUR, r.hold);
        // the gas clears: the stage the age gives comes at once
        rig.so2Ppm = 0;
        rig.step(40 * YEAR, StepBudget.unlimited());
        assertTrue(stageWrites(rig.world) > 0);
        // hot ground too
        Rig hot = new Rig();
        hot.flow(0, 0, 15, 15);
        hot.soilC = EffectRules.PLANT_C + 10;
        hot.engine.chunkLoaded(0, 0);
        hot.step(40 * YEAR, StepBudget.unlimited());
        assertEquals(0, stageWrites(hot.world));
    }

    @Test
    void aWideFlowIsGoneOverWithinTheBudget() {
        Rig rig = new Rig();
        rig.flow(-32, -32, 79, 63);
        for (int cz = -2; cz <= 3; cz++) for (int cx = -2; cx <= 4; cx++) rig.engine.chunkLoaded(cx, cz);
        rig.engine.sweepSteps = Integer.MAX_VALUE;
        long limit = 64;
        int steps = 0;
        long most = 0;
        while (rig.engine.queued() > 0 && steps < 100_000) {
            StepBudget budget = StepBudget.ofUnits(limit);
            rig.step(40 * YEAR, budget);
            most = Math.max(most, budget.units());
            steps++;
        }
        assertEquals(0, rig.engine.queued(), "every chunk was gone over");
        assertTrue(steps > 42, "a chunk is not taken in one step: " + steps);
        // the units of a step pass its budget by at most one row of the grid and one column
        assertTrue(most <= limit + SuccessionWorld.Grid.MAX_SIDE + 10, "most units in a step: " + most);
        assertTrue(stageWrites(rig.world) > 0);
        // and in time: the steps of a sweep, each with a 20 microsecond budget, take about that much
        rig.engine.sweepSteps = 1;
        long took = 0;
        int timed = 0;
        for (int i = 0; i < 400; i++) {
            long start = System.nanoTime();
            rig.step(41 * YEAR, new StepBudget(20_000));
            if (i >= 100) {
                took += System.nanoTime() - start;
                timed++;
            }
        }
        assertTrue(took / timed < 1_000_000, "mean step " + took / timed + " ns");
    }

    @Test
    void inspectSaysWhatHoldsTheStage() {
        Rig rig = new Rig();
        rig.flow(0, 0, 15, 15);
        SuccessionWorld.Report r = new SuccessionWorld.Report();
        rig.engine.inspect(40, 40, 0, r);
        assertFalse(r.known, "ground nothing killed");
        assertEquals(SuccessionWorld.Hold.NOTHING_KILLED, r.hold);
        rig.engine.inspect(5, 5, YEAR, r);
        assertTrue(r.known);
        assertEquals(SuccessionWorld.Hold.NOT_LOADED, r.hold);
        rig.engine.chunkLoaded(0, 0);
        rig.engine.inspect(5, 5, YEAR, r);
        assertEquals(SuccessionWorld.Hold.WARM_DEPOSIT, r.hold, "a metre of lava a year old is still too warm for moss");
        assertTrue(r.sourceM > 0 && r.sourceM < Double.POSITIVE_INFINITY, "survivors within the margin: " + r.sourceM);
        rig.engine.inspect(0, 0, 40 * YEAR, r);
        assertEquals(10, r.sourceM, 1e-6, "the edge column has survivors a block away");
        assertTrue(r.cover[SuccessionConstants.CRYPTOGAM] > 0);
        assertTrue(r.treelineK > 0, "a 15 C climate at the datum grows trees");
        assertTrue(r.ageYears > 0);
        assertTrue(Double.isNaN(rig.engine.shownValue(40, 40)), "no value where nothing was killed");
        assertEquals(0, rig.engine.shownValue(5, 5), "bare");
        // under water nothing is written
        rig.at(6, 6).belowWater = true;
        rig.step(40 * YEAR, StepBudget.unlimited());
        assertEquals(SuccessionConstants.SHOWN_NONE, rig.at(6, 6).shownStage);
        rig.engine.inspect(6, 6, 40 * YEAR, r);
        assertEquals(SuccessionWorld.Hold.UNDER_WATER, r.hold);
    }
}
