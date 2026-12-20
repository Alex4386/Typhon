package me.alex4386.typhon.core.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.testing.TestWorld;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/** The one writer of blocks: a budget per tick with a share for every class, modes that look before they write, receipts. */
class BlockWriterTest {
    private static void queue(BlockWriter w, int cls, int n) {
        for (int i = 0; i < n; i++) w.place(cls, i & 15, 64, cls, BlockKind.BASALT, HostWorld.MODE_PLACE);
    }

    @Test
    void aClassThatAsksAloneMayTakeTheWholeBudget() {
        BlockWriter w = new BlockWriter();
        assertEquals(Integer.MAX_VALUE, w.allowance(BlockWriter.LAVA), "no limit before the first tick");
        w.newTick(800);
        for (int cls = 0; cls < BlockWriter.CLASSES; cls++) assertEquals(800, w.allowance(cls), BlockWriter.NAMES[cls]);
        queue(w, BlockWriter.MAGMA, 300);
        assertEquals(500, w.allowance(BlockWriter.MAGMA));
        assertEquals(500, w.allowance(BlockWriter.LAVA), "one budget: what one class queued the others do not have");
        assertEquals(300, w.queuedThisTick());
        assertEquals(300, w.queuedThisTick(BlockWriter.MAGMA));
    }

    @Test
    void everyClassThatAskedLastTickHasItsShareWhoeverComesFirst() {
        BlockWriter w = new BlockWriter();
        w.newTick(800);
        // a large eruption: every class wants more than there is
        for (int cls = 0; cls < BlockWriter.CLASSES; cls++) w.unmet(cls, 10_000);
        w.newTick(800);
        // MOVE's sixteenth came half from LAVA, half from MAGMA (products P20c)
        assertEquals(325, w.allowance(BlockWriter.LAVA));
        assertEquals(125, w.allowance(BlockWriter.MAGMA));
        assertEquals(100, w.allowance(BlockWriter.FEATURE));
        assertEquals(100, w.allowance(BlockWriter.ALTER));
        assertEquals(100, w.allowance(BlockWriter.DEPOSIT));
        assertEquals(50, w.allowance(BlockWriter.MOVE));
        // whatever the order the engines run in
        queue(w, BlockWriter.ALTER, w.allowance(BlockWriter.ALTER));
        queue(w, BlockWriter.MAGMA, w.allowance(BlockWriter.MAGMA));
        queue(w, BlockWriter.MOVE, w.allowance(BlockWriter.MOVE));
        queue(w, BlockWriter.LAVA, w.allowance(BlockWriter.LAVA));
        queue(w, BlockWriter.FEATURE, w.allowance(BlockWriter.FEATURE));
        queue(w, BlockWriter.DEPOSIT, w.allowance(BlockWriter.DEPOSIT));
        assertEquals(800, w.queuedThisTick());
        for (int cls = 0; cls < BlockWriter.CLASSES; cls++) assertEquals(0, w.allowance(cls));
        assertEquals(325, w.queuedThisTick(BlockWriter.LAVA));
        assertEquals(125, w.queuedThisTick(BlockWriter.MAGMA));
        assertEquals(100, w.queuedThisTick(BlockWriter.DEPOSIT));
        assertEquals(50, w.queuedThisTick(BlockWriter.MOVE));

        // the next tick they are asked for by what they queued, not by a new note: the shares stand
        w.newTick(800);
        assertEquals(325, w.allowance(BlockWriter.LAVA));
        // a class that stops asking gives its share up from the tick after
        queue(w, BlockWriter.MAGMA, 200);
        w.unmet(BlockWriter.MAGMA, 5000);
        w.newTick(800);
        assertEquals(800, w.allowance(BlockWriter.MAGMA), "the others asked for nothing in the last tick");
        assertEquals(800, w.peakPerTick);
    }

    @Test
    void alterationsTakeOnlyWhatNobodyAskedForBeyondTheirShare() {
        BlockWriter w = new BlockWriter();
        w.newTick(800);
        queue(w, BlockWriter.LAVA, 150);
        w.unmet(BlockWriter.MAGMA, 600);
        w.newTick(800);
        // lava is expected to take 150 again and magma wants 600: 50 are nobody's, and the alteration share is 100
        assertEquals(100, w.allowance(BlockWriter.ALTER));
        assertEquals(800 - 150, w.allowance(BlockWriter.MAGMA), "magma may take what lava leaves, alterations having asked for nothing");
        w.newTick(800);
        w.newTick(800);
        assertEquals(800, w.allowance(BlockWriter.ALTER), "nobody asked: all of it");
        w.newTick(0);
        assertEquals(0, w.allowance(BlockWriter.ALTER));
        assertEquals(0, w.allowance(BlockWriter.LAVA), "world.blockWrites 0 stops every write");
    }

    @Test
    void aDepositCoversAirOrWaterAndNothingElse() {
        TestWorld world = new TestWorld();
        world.ground(0, 0, 15, 15, 60, 64);
        world.set(1, 65, 0, BlockKind.WATER);
        world.set(2, 65, 0, BlockKind.OTHER);
        BlockWriter w = new BlockWriter();
        List<String> receipts = new ArrayList<>();
        w.receipt(BlockWriter.DEPOSIT, (x, y, z, kind, mode, done) -> receipts.add(x + ":" + (done ? "written" : "refused")));
        w.newTick(800);
        for (int x = 0; x < 3; x++) w.place(BlockWriter.DEPOSIT, x, 65, 0, BlockKind.ASH, BlockWriter.MODE_COVER);
        w.flush(0, 0, world);
        assertEquals(List.of("0:written", "1:written", "2:refused"), receipts);
        assertEquals(BlockKind.ASH, world.kind(1, 65, 0), "settled under the water");
        assertEquals(BlockKind.OTHER, world.kind(2, 65, 0), "a chest stays");
    }

    @Test
    void everyModeLooksAtTheBlockBeforeItWritesAndTheReceiptSaysWhatHappened() {
        TestWorld world = new TestWorld();
        world.ground(0, 0, 31, 15, 60, 64);
        world.set(1, 64, 0, BlockKind.ORE);
        world.set(2, 64, 0, BlockKind.OTHER);
        world.set(3, 64, 0, BlockKind.LAVA);
        world.set(5, 65, 0, BlockKind.WATER);
        world.closed.add(Keys.column(7, 0));
        world.unload(1, 4, 0);
        BlockWriter w = new BlockWriter();
        List<String> receipts = new ArrayList<>();
        w.receipt(BlockWriter.MAGMA, (x, y, z, kind, mode, done) -> receipts.add(x + ":" + (done ? "written" : "refused")));
        w.newTick(800);
        w.place(BlockWriter.MAGMA, 0, 64, 0, BlockKind.LAVA, BlockWriter.MODE_NATURAL);      // rock
        w.place(BlockWriter.MAGMA, 1, 64, 0, BlockKind.LAVA, BlockWriter.MODE_NATURAL);      // ore: ground like rock
        w.place(BlockWriter.MAGMA, 1, 63, 0, BlockKind.LAVA, BlockWriter.MODE_NATURAL);      // rock
        w.place(BlockWriter.MAGMA, 2, 64, 0, BlockKind.LAVA, BlockWriter.MODE_NATURAL);      // a chest: refused
        w.place(BlockWriter.MAGMA, 3, 64, 0, BlockKind.GABBRO, BlockWriter.MODE_OWN);        // still lava
        w.place(BlockWriter.MAGMA, 4, 64, 0, BlockKind.GABBRO, BlockWriter.MODE_OWN);        // not lava any more: refused
        w.place(BlockWriter.MAGMA, 5, 65, 0, BlockKind.AIR, BlockWriter.MODE_DRY);           // water
        w.place(BlockWriter.MAGMA, 6, 65, 0, BlockKind.LAVA, BlockWriter.MODE_FILL);         // air
        w.place(BlockWriter.MAGMA, 6, 64, 0, BlockKind.LAVA, BlockWriter.MODE_FILL);         // rock: refused
        w.place(BlockWriter.MAGMA, 7, 64, 0, BlockKind.LAVA, BlockWriter.MODE_NATURAL);      // protected: refused
        w.place(BlockWriter.MAGMA, 20, 64, 0, BlockKind.LAVA, HostWorld.MODE_PLACE);         // another chunk, not loaded
        w.alter(BlockWriter.ALTER, 8, 64, 0, Alteration.BAKE.ordinal());
        assertEquals(2, w.pending());
        assertTrue(w.pending(Keys.column(0, 0)) && w.pending(Keys.column(1, 0)) && !w.pending(Keys.column(2, 0)));

        w.flush(0, 0, world);
        assertEquals(1, world.placeCalls, "one bulk call per chunk");
        assertEquals(List.of("0:written", "1:written", "1:written", "2:refused", "3:written", "4:refused", "5:written", "6:written", "6:refused",
                "7:refused"), receipts);
        assertEquals(BlockKind.LAVA, world.kind(0, 64, 0));
        assertEquals(BlockKind.LAVA, world.kind(1, 64, 0));
        assertEquals(BlockKind.LAVA, world.kind(1, 63, 0));
        assertEquals(BlockKind.OTHER, world.kind(2, 64, 0));
        assertEquals(BlockKind.GABBRO, world.kind(3, 64, 0));
        assertEquals(BlockKind.ROCK, world.kind(4, 64, 0));
        assertEquals(BlockKind.AIR, world.kind(5, 65, 0));
        assertEquals(BlockKind.LAVA, world.kind(6, 65, 0));
        assertEquals(BlockKind.ROCK, world.kind(6, 64, 0));
        assertEquals(BlockKind.ROCK, world.kind(7, 64, 0));
        assertEquals(1, world.altered(Alteration.BAKE.ordinal()));
        assertEquals(6, w.written(BlockWriter.MAGMA));
        assertEquals(4, w.refused(BlockWriter.MAGMA));
        assertEquals(1, w.written(BlockWriter.ALTER));

        receipts.clear();
        w.flushAll(world);
        assertEquals(List.of("20:refused"), receipts, "a section that is not loaded is not written");
        assertEquals(BlockKind.ROCK, world.kind(20, 64, 0));
        assertEquals(0, w.pending());
        assertFalse(w.pending(Keys.column(1, 0)));
    }

    @Test
    void aBlocksAxisReachesTheHostWithIt() {
        TestWorld world = new TestWorld();
        BlockWriter w = new BlockWriter();
        w.newTick(100);
        w.place(BlockWriter.LAVA, 0, 64, 0, BlockKind.BASALT, HostWorld.MODE_PLACE, HostWorld.AXIS_X);
        w.place(BlockWriter.LAVA, 0, 65, 0, BlockKind.BASALT, HostWorld.MODE_PLACE);
        w.place(BlockWriter.LAVA, 1, 64, 0, BlockKind.BASALT, HostWorld.MODE_PLACE, HostWorld.AXIS_Z);
        w.flushAll(world);
        assertEquals(HostWorld.AXIS_X, world.axis(0, 64, 0));
        assertEquals(HostWorld.AXIS_Y, world.axis(0, 65, 0), "upright unless told");
        assertEquals(HostWorld.AXIS_Z, world.axis(1, 64, 0));
    }
}
