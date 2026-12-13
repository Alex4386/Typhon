package me.alex4386.typhon.core.engine;

import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

/** The serve of a world with one thread: its block writes and its reads share one budget. */
class WorldServiceTest {
    /**
     * A flow that queues more writes than a serve's budget takes, tick after tick, does not keep the
     * world unread: each serve still reads a section of what the engines asked for.
     */
    @Test
    void writesThatFillTheBudgetDoNotStarveTheReads() {
        TestWorld world = new TestWorld();
        BlockWriter writes = new BlockWriter();
        WorldService service = new WorldService(new WorldReads(world), new SurfaceModel(null), new EngineSet(), writes);
        int sections = 8;
        for (int sy = 0; sy < sections; sy++) service.requestSection(Keys.section(10, sy, 10), 1);
        for (int tick = 0; service.sectionsRead < sections; tick++) {
            long before = service.sectionsRead;
            writes.newTick(Integer.MAX_VALUE);
            service.newTick(64);
            for (int i = 0; i < 4096; i++) writes.place(BlockWriter.LAVA, i & 15, 64 + (i >> 8), i >> 4 & 15, BlockKind.BASALT, HostWorld.MODE_PLACE);
            StepBudget budget = StepBudget.ofUnits(64);
            service.serveAll(world, budget);
            assertTrue(writes.pending() > 0, "the writes fill the budget");
            assertTrue(service.sectionsRead > before, "a section is read in serve " + tick);
            assertTrue(tick < sections, "one serve for each section at most");
        }
    }
}
