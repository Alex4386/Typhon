package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.palette.PaletteCells;
import me.alex4386.typhon.core.palette.PaletteWorld;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.stress.StressField;
import me.alex4386.typhon.core.testing.TestWorld;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The ground's deformation written to blocks (products P20c): column moves, their writer class, and what follows them. */
class ColumnMoveTest {
    private static final double NU = 0.25;

    /** Rock, then soil, then a player's wall on the soil. */
    private static TestWorld walled(int x, int z) {
        TestWorld world = new TestWorld();
        world.ground(-32, -32, 31, 31, 40, 60);
        world.fill(x, z, 61, 63, BlockKind.SOIL);
        for (int y = 64; y <= 66; y++) world.build(x, y, z, BlockKind.ROCK);
        return world;
    }

    private static BlockKind[] column(HostWorld world, int x, int z, int y0, int y1) {
        BlockKind[] out = new BlockKind[y1 - y0 + 1];
        for (int y = y0; y <= y1; y++) out[y - y0] = world.kind(x, y, z);
        return out;
    }

    /** A column raised and lowered again holds its blocks in their order, and a built wall rides on top, marks and all. */
    @Test
    void aRaisedThenLoweredColumnHoldsItsBlocksAndTheWallRidesOnTop() {
        TestWorld host = walled(3, 4);
        PaletteWorld world = new PaletteWorld(host, new PaletteCells(null));
        BlockKind[] before = column(world, 3, 4, 50, 80);
        BlockWriter writer = new BlockWriter();
        List<String> receipts = new ArrayList<>();
        writer.receipt(BlockWriter.MOVE, (x, y, z, dy, mode, done) -> receipts.add(y + ":" + dy + ":" + done));
        writer.newTick(800);
        // queued from the floor, the wall's top: the move starts under the wall, at the soil
        writer.move(3, 66, 4, 2, 5);
        writer.flush(0, 0, world);
        assertEquals(List.of("63:2:true"), receipts);
        assertEquals(BlockKind.SOIL, world.kind(3, 65, 4), "the soil filled the gap");
        for (int y = 66; y <= 68; y++) {
            assertEquals(BlockKind.BUILT, world.kind(3, y, 4), "the wall rode up two blocks: " + y);
            assertTrue(host.built(3, y, 4));
        }
        assertFalse(host.built(3, 64, 4), "its old marks went with it");
        assertEquals(BlockKind.AIR, world.kind(3, 69, 4));

        writer.newTick(800);
        writer.move(3, 68, 4, -2, 4);
        writer.flush(0, 0, world);
        assertEquals("65:-2:true", receipts.get(1));
        for (int y = 50; y <= 80; y++) assertEquals(before[y - 50], world.kind(3, y, 4), "back as it was at " + y);
        for (int y = 64; y <= 66; y++) assertTrue(host.built(3, y, 4));
        assertFalse(host.built(3, 67, 4) || host.built(3, 68, 4));
    }

    /** A move refused (a protected column, a drawn magma body in the way) changes nothing and names where it was asked. */
    @Test
    void aRefusedMoveChangesNothing() {
        TestWorld host = walled(3, 4);
        host.closed.add(Keys.column(5, 4));
        BlockWriter writer = new BlockWriter();
        writer.guard((x, y, z) -> x == 6 && y == 60);
        List<String> receipts = new ArrayList<>();
        writer.receipt(BlockWriter.MOVE, (x, y, z, dy, mode, done) -> receipts.add(x + ":" + y + ":" + done));
        writer.newTick(800);
        writer.move(5, 60, 4, 1, 1);
        writer.move(6, 60, 4, 1, 1);
        writer.flush(0, 0, host);
        assertEquals(List.of("5:60:false", "6:60:false"), receipts);
        assertEquals(2, writer.refused(BlockWriter.MOVE));
        assertEquals(BlockKind.AIR, host.kind(5, 61, 4));
        assertEquals(BlockKind.AIR, host.kind(6, 61, 4));
        assertEquals(0, host.shifts);
    }

    /** A move is charged the blocks it sets, within the MOVE share when every class asks. */
    @Test
    void movesAreChargedTheirBlocksWithinTheirShare() {
        BlockWriter writer = new BlockWriter();
        writer.newTick(800);
        for (int cls = 0; cls < BlockWriter.CLASSES; cls++) writer.unmet(cls, 10_000);
        writer.newTick(800);
        assertEquals((int) Math.ceil(800 * BlockWriter.SHARE[BlockWriter.MOVE]), writer.allowance(BlockWriter.MOVE));
        writer.move(0, 60, 0, 3, 7);
        assertEquals(7, writer.queuedThisTick(BlockWriter.MOVE));
        assertEquals((int) Math.ceil(800 * BlockWriter.SHARE[BlockWriter.MOVE]) - 7, writer.allowance(BlockWriter.MOVE));
    }

    /** The column writer: a field that raises the ground is written as moves, which the written offset takes; the ledger and listeners are told. */
    @Test
    void owedMovesAreWrittenAndBooked() {
        TestWorld world = new TestWorld();
        world.ground(-64, -64, 63, 63, 0, 60);
        Deformation d = new Deformation(null);
        DeformationWriter w = new DeformationWriter(d, null, (x, z) -> 1);
        BlockWriter writer = new BlockWriter();
        w.writer = writer;
        writer.receipt(BlockWriter.MOVE, w::receipt);
        w.columns = (x, z, out) -> {
            out[0] = out[1] = world.surfaceY(x, z);
            return x != 0 || z != 0; // a column under lava waits
        };
        List<String> moved = new ArrayList<>();
        w.listen((x, z, fromY, dy) -> moved.add(x + "," + z));
        d.mogi(0.5, 0.5, 40, 2e4, NU, 1);
        w.scan(StepBudget.unlimited());
        int[] owed = new int[3];
        w.owed(5, 0, owed);
        int up = owed[0];
        assertTrue(up >= 1, "the source lifts the column by a block or more: " + up);
        for (int tick = 0; tick < 20; tick++) {
            writer.newTick(800);
            w.drain(StepBudget.unlimited());
            writer.flushAll(world);
        }
        int[] written = new int[3];
        w.written(5, 0, written);
        assertEquals(up, written[0]);
        assertEquals(60 + up, world.surfaceY(5, 0));
        w.owed(5, 0, owed);
        assertEquals(0, owed[0]);
        assertTrue(moved.contains("5,0"));
        w.owed(0, 0, owed);
        assertTrue(owed[0] >= 1, "the column under lava still owes its move");
        assertEquals(60, world.surfaceY(0, 0));
        assertEquals(1, w.waitingMoves());
        int[] owing = {0};
        w.forEachOwed((x, z, u, east, north) -> {
            if (u != 0) owing[0]++;
        });
        assertEquals(1, owing[0], "only the waiting column owes a move up or down");
    }

    /** A refused move waits for its chunk to load again, then is written. */
    @Test
    void aRefusedMoveIsTriedAgainWhenItsChunkLoads() {
        TestWorld world = new TestWorld();
        world.ground(-64, -64, 63, 63, 0, 60);
        Deformation d = new Deformation(null);
        DeformationWriter w = new DeformationWriter(d, null, (x, z) -> 1);
        BlockWriter writer = new BlockWriter();
        w.writer = writer;
        writer.receipt(BlockWriter.MOVE, w::receipt);
        w.columns = (x, z, out) -> {
            out[0] = out[1] = world.surfaceY(x, z);
            return true;
        };
        d.mogi(0.5, 0.5, 40, 2e4, NU, 1);
        w.scan(StepBudget.unlimited());
        for (int sy = 0; sy < 8; sy++) world.unload(0, sy, 0);
        for (int tick = 0; tick < 20 && w.waitingMoves() > 0; tick++) {
            writer.newTick(800);
            w.drain(StepBudget.unlimited());
            writer.flushAll(world);
        }
        assertEquals(0, w.waitingMoves());
        assertEquals(256, w.parkedMoves(), "the moves of the unloaded chunk wait");
        int parked = w.parkedMoves();
        writer.newTick(800);
        w.drain(StepBudget.unlimited());
        writer.flushAll(world);
        assertEquals(parked, w.parkedMoves(), "and are not tried while it stays unloaded");
        for (int sy = 0; sy < 8; sy++) world.load(0, sy, 0);
        w.columnLoaded(0, 0);
        for (int tick = 0; tick < 20; tick++) {
            writer.newTick(800);
            w.drain(StepBudget.unlimited());
            writer.flushAll(world);
        }
        assertEquals(0, w.parkedMoves());
        assertEquals(0, w.waitingMoves());
        int[] owed = new int[3];
        w.owed(3, 3, owed);
        assertEquals(0, owed[0]);
    }

    /** Ten thousand owed moves drain within the writes per tick: never more blocks queued in a tick than {@code world.blockWrites}. */
    @Test
    void tenThousandOwedMovesDrainWithinTheWritesPerTick() {
        TestWorld world = new TestWorld();
        world.ground(-64, -64, 63, 63, 50, 60);
        Deformation d = new Deformation(null);
        // the ground has a scale where it is: no column elsewhere owes anything
        DeformationWriter w = new DeformationWriter(d, null, (x, z) -> x >= -64 && x < 64 && z >= -64 && z < 64 ? 0.01 : 0);
        BlockWriter writer = new BlockWriter();
        w.writer = writer;
        writer.receipt(BlockWriter.MOVE, w::receipt);
        w.columns = (x, z, out) -> {
            out[0] = out[1] = world.surfaceY(x, z);
            return true;
        };
        d.mogi(0.5, 0.5, 400, 2e5, NU, 0.01);
        w.scan(StepBudget.unlimited());
        int columns = w.waitingMoves();
        assertTrue(columns >= 10_000, "columns that owe a move: " + columns);
        int limit = 800, ticks = 0;
        long worst = 0;
        while (w.owedBlocks() > 0 && ticks < 10_000) {
            writer.newTick(limit);
            long t0 = System.nanoTime();
            w.drain(StepBudget.ofUnits(20_000));
            writer.flushAll(world);
            worst = Math.max(worst, System.nanoTime() - t0);
            assertTrue(writer.queuedThisTick() <= limit, "queued " + writer.queuedThisTick() + " blocks in a tick");
            ticks++;
        }
        assertEquals(0, w.owedBlocks(), "all written in " + ticks + " ticks");
        assertTrue(writer.peakPerTick <= limit);
        System.out.printf("%d columns, %d blocks moved in %d ticks; slowest tick %.2f ms%n", columns, w.blocksMoved, ticks, worst / 1e6);
    }

    /** A deformation write adds no load on the crust; a deposit of the same height does. */
    @Test
    void aDeformationWriteAddsNoLoad() {
        PlumbingRig rig = new PlumbingRig().observe(40);
        StressField field = new StressField(CrustColumn.uniform(PlumbingRig.SCALE.elevationM(PlumbingRig.VENT_Y + 1), BlockKind.ROCK), 3e10, NU,
                PlumbingRig.SCALE.horizontalMetresPerBlock());
        double[] ground = new double[4];
        for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++) ground[j * 2 + i] = rig.world.loadSurfaceM(rig.domain, i * 16 + 8, j * 16 + 8);
        field.surface(0, 0, 2, 2, ground);
        // the ground rose two blocks at the first cell, and the writer wrote them
        rig.world.written.wrote(10, 10, 2, 0, 0);
        rig.surface.observe(10, 10, PlumbingRig.VENT_Y + 2, false);
        assertEquals(0, field.surfaceCell(8, 8, rig.world.loadSurfaceM(rig.domain, 8, 8)), 1e-6);
        // two blocks of deposit at the second
        rig.surface.observe(26, 10, PlumbingRig.VENT_Y + 2, false);
        assertTrue(field.surfaceCell(24, 8, rig.world.loadSurfaceM(rig.domain, 24, 8)) > 0);
    }
}
