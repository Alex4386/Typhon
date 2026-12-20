package me.alex4386.typhon.core.deposit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround.Column;
import me.alex4386.typhon.core.deposit.DepositGround.Source;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.ByteSink;
import me.alex4386.typhon.core.succession.SuccessionConstants;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** The one deposit ledger: booking by column, blocks raised by the residual rule, refused writes kept, catch-up on load. */
class DepositLedgerTest {
    /** A ledger over a test world, with the world's writer, as a runtime wires it. */
    static final class Rig implements DepositLedger.Context {
        final TestWorld world;
        final WorldReads reads;
        final DepositLedger ledger;
        final BlockWriter writer = new BlockWriter();
        final List<String> moves = new ArrayList<>();
        double clock;

        Rig(TestWorld world) {
            this(world, null);
        }

        Rig(TestWorld world, me.alex4386.typhon.core.store.WorldStore store) {
            this.world = world;
            reads = new WorldReads(world);
            ledger = new DepositLedger(reads, store, this);
            ledger.writer = writer;
            writer.receipt(BlockWriter.DEPOSIT, ledger::receipt);
            ledger.listen((x, z, topY, wet) -> moves.add(x + "," + z + ":" + topY));
        }

        /** One tick: the owed blocks queued, then written. */
        void tick() {
            writer.newTick(800);
            ledger.drain(StepBudget.unlimited());
            writer.flushAll(world);
            clock += 0.05;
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

    private static TestWorld flat() {
        TestWorld world = new TestWorld();
        world.ground(0, 0, 47, 15, 40, 64);
        return world;
    }

    @Test
    void theHotExpiryOrderHoldsOneEntryPerHotColumn() {
        Rig rig = new Rig(flat());
        // hot bookings again and again on the same columns: each replaces the column's entry
        for (int n = 0; n < 50; n++) {
            for (int x = 0; x < 4; x++) rig.ledger.book(x, 0, 47, 0.2, 1, BlockKind.SCORIA, Source.BALLISTIC, 50, 1100, rig.clock, false);
            rig.tick();
        }
        assertEquals(4, rig.ledger.hotColumns());
        assertEquals(4, rig.ledger.hotExpiryEntries());
        // a cold booking takes its column off both
        rig.ledger.book(0, 0, 47, 0.2, 1, BlockKind.SCORIA, Source.BALLISTIC, 50, 10, rig.clock, false);
        assertEquals(3, rig.ledger.hotColumns());
        assertEquals(3, rig.ledger.hotExpiryEntries());
    }

    /**
     * The expiry buckets drop each column at its own expiry, as the sorted set did (owner decision 10 of 2026-12-19): over
     * random bookings, hot and cold, and clock steps from a tick to minutes, a column is listed with the expiry its last
     * booking solved exactly while that is ahead of the clock, and not once the clock has passed it.
     */
    @Test
    void theExpiryBucketsDropEachColumnAtItsExpiry() {
        Rig rig = new Rig(flat());
        java.util.Random random = new java.util.Random(20261219);
        java.util.Map<Long, Double> expiry = new java.util.HashMap<>();
        DepositLedger.HotRead read = new DepositLedger.HotRead();
        int dropped = 0, steps = 0;
        for (int n = 0; n < 4000; n++) {
            int x = random.nextInt(12), z = random.nextInt(12);
            double tempC = random.nextDouble() < 0.1 ? 10 : 20 + 1080 * random.nextDouble();
            double th = Math.pow(10, -4 + 3.5 * random.nextDouble());
            rig.ledger.book(x, z, 47, th, 1, BlockKind.SCORIA, Source.BALLISTIC, 50, tempC, rig.clock, false);
            long col = Keys.column(x, z);
            if (rig.ledger.readHot(col, read)) expiry.put(col, read.expiryS);
            else expiry.remove(col);
            if (random.nextInt(8) == 0) {
                rig.clock += random.nextDouble() < 0.5 ? 0.05 : 60 * random.nextDouble();
                rig.ledger.pruneHot();
                steps++;
                for (java.util.Iterator<java.util.Map.Entry<Long, Double>> it = expiry.entrySet().iterator(); it.hasNext(); ) {
                    java.util.Map.Entry<Long, Double> e = it.next();
                    boolean listed = rig.ledger.readHot(e.getKey(), read);
                    if (e.getValue() <= rig.clock) {
                        assertFalse(listed, "past its expiry " + e.getValue() + " at " + rig.clock);
                        it.remove();
                        dropped++;
                    } else {
                        assertTrue(listed, "listed until " + e.getValue() + " at " + rig.clock);
                        assertEquals(e.getValue(), read.expiryS);
                    }
                }
                assertEquals(expiry.size(), rig.ledger.hotColumns());
                assertEquals(expiry.size(), rig.ledger.hotExpiryEntries());
            }
        }
        assertTrue(dropped > 100 && steps > 100, "the clock passed many expiries: " + dropped + " in " + steps + " steps");
    }

    @Test
    void aHeldColumnWritesItsBlockWhenTheHoldEndsAndOthersGoOn() {
        Rig r = new Rig(flat());
        r.reads.floorY(3, 4, 64);
        r.reads.floorY(5, 4, 64);
        r.ledger.hold(3, 4, 1.0);
        r.ledger.book(3, 4, 64, 1.2, 1, BlockKind.SCORIA, Source.BALLISTIC, 50, 300, 0, false);
        r.ledger.book(5, 4, 64, 1.2, 1, BlockKind.SCORIA, Source.BALLISTIC, 50, 300, 0, false);
        r.tick();
        assertEquals(BlockKind.AIR, r.world.kind(3, 65, 4), "held: the drawn bomb has not landed yet");
        assertEquals(BlockKind.SCORIA, r.world.kind(5, 65, 4), "a column not held is written at once");
        assertEquals(1.2, r.ledger.at(3, 64, 4).owed + r.ledger.at(3, 64, 4).residualM, 1e-6, "booked at once all the same");
        while (r.clock < 1.0) r.tick();
        r.tick();
        assertEquals(BlockKind.SCORIA, r.world.kind(3, 65, 4), "written when the hold ends");
    }

    /**
     * A crater dug through a column while its deposit waited for its writes: the deposit moves to the new
     * floor, below where it was based, and the save reads back what it wrote (the reader once refused it:
     * "deposits that end below their start").
     */
    @Test
    void aDepositMovedBelowItsBaseRoundTrips() throws IOException {
        Rig r = new Rig(flat());
        r.reads.floorY(3, 4, 64);
        r.ledger.hold(3, 4, Double.POSITIVE_INFINITY);
        r.ledger.book(3, 4, 64, 2.5, 1, BlockKind.SCORIA, Source.BALLISTIC, 50, 20, 0, false);
        for (int y = 56; y <= 64; y++) {
            r.world.set(3, y, 4, BlockKind.AIR);
            r.reads.blockChanged(3, y, 4);
        }
        r.ledger.unhold(Keys.column(3, 4));
        for (int i = 0; i < 5; i++) r.tick();
        assertTrue(r.ledger.refloored > 0, "the refused write moved the deposit to the crater's floor");
        Column moved = null;
        for (int y = 50; y <= 70 && moved == null; y++) {
            Column c = r.ledger.stored(3, y, 4);
            if (c != null && c.topY == y) moved = c;
        }
        assertNotNull(moved, "listed in the crater");
        assertTrue(moved.topY < 64, "on the crater's floor or the blocks written on it: " + moved.topY);
        assertEquals(BlockKind.SCORIA, r.world.kind(3, 56, 4), "its blocks were written on the crater's floor");
        assertTrue(moved.baseY <= moved.topY, "its deposits start at or under the floor they lie on: " + moved.baseY + " over " + moved.topY);
        ByteSink out = new ByteSink(1 << 12);
        long key = Keys.regionOf(3, moved.topY, 4);
        r.ledger.layer().write(r.ledger.store().region(key), out);
        DepositGround.Region back = r.ledger.layer().read(key, new DataInputStream(new ByteArrayInputStream(out.toByteArray())));
        Column read = back.columns.get(DepositGround.local(3, 4));
        assertNotNull(read, "read back");
        assertEquals(moved.topY, read.topY);
        assertEquals(moved.baseY, read.baseY);
        assertEquals(moved.totalM(), read.totalM(), 1e-6);
    }

    /** The writer refuses a column the reader would refuse: nothing unreadable is written. */
    @Test
    void theWriterRefusesWhatTheReaderRefuses() {
        DepositGround layer = new DepositGround();
        DepositGround.Region region = layer.empty(Keys.regionOf(0, 64, 0));
        Column g = new Column();
        g.topY = 64;
        g.baseY = 66;
        region.columns.put(0, g);
        IOException e = org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> layer.write(region, new ByteSink(256)));
        assertEquals("deposits that end below their start", e.getMessage());
    }

    @Test
    void aHoldWithoutEndWaitsForUnhold() {
        Rig r = new Rig(flat());
        r.reads.floorY(3, 4, 64);
        r.ledger.hold(3, 4, Double.POSITIVE_INFINITY);
        r.ledger.book(3, 4, 64, 1.2, 1, BlockKind.ARGILLIC, Source.BALLISTIC, 50, 20, 0, false);
        for (int i = 0; i < 20; i++) r.tick();
        assertEquals(BlockKind.AIR, r.world.kind(3, 65, 4), "held: the crater is still being written");
        r.ledger.unhold(me.alex4386.typhon.core.platform.Keys.column(3, 4));
        r.tick();
        assertEquals(BlockKind.ARGILLIC, r.world.kind(3, 65, 4), "written once released");
        assertEquals(0, r.ledger.holds());
    }

    @Test
    void aDepositThinnerThanABlockRaisesNothingAndTheNextRaisesIt() {
        Rig r = new Rig(flat());
        assertEquals(64, r.reads.floorY(3, 4, 64), "the column is read: the ledger knows what it covers");
        assertEquals(0, r.ledger.book(3, 4, 64, 0.6, 1, BlockKind.ASH, Source.TEPHRA, 60, 200, 0, false));
        r.tick();
        assertEquals(BlockKind.AIR, r.world.kind(3, 65, 4), "0.6 m: no block");
        Column c = r.ledger.at(3, 64, 4);
        assertEquals(0.6, c.residualM, 1e-6);
        assertEquals(1, r.ledger.book(3, 4, 64, 0.6, 1, BlockKind.ASH, Source.TEPHRA, 60, 200, 1, false));
        r.tick();
        assertEquals(BlockKind.ASH, r.world.kind(3, 65, 4), "1.2 m: one block, 0.2 m over it");
        assertEquals(65, r.ledger.stored(3, 64, 4).topY, "the entry moved up with the floor");
        c = r.ledger.at(3, 65, 4);
        assertNotNull(c);
        assertEquals(0, c.owed);
        assertEquals(64, c.baseY);
        assertEquals(0.2, c.residualM, 1e-6);
        assertEquals(1, c.layers(), "the same product is one bed");
        assertEquals(1.2, c.thicknessM(0), 1e-6);
        assertEquals(BlockKind.ROCK.ordinal(), c.substrate, "it covered the rock");
        assertEquals(List.of("3,4:65"), r.moves, "the surface is told when the top moves");
    }

    @Test
    void aDisplayThicknessThinnerThanABlockRaisesItAheadOfTheDeposit() {
        Rig r = new Rig(flat());
        r.reads.floorY(3, 4, 64);
        assertEquals(0, r.ledger.book(3, 4, 64, 0.05, 10, BlockKind.ASH, Source.TEPHRA, 60, 200, 0, false, 0.1));
        assertEquals(1, r.ledger.book(3, 4, 64, 0.1, 10, BlockKind.ASH, Source.TEPHRA, 60, 200, 1, false, 0.1));
        r.tick();
        assertEquals(BlockKind.ASH, r.world.kind(3, 65, 4), "0.15 m passes the 0.1 m shown as a block");
        Column c = r.ledger.at(3, 65, 4);
        assertEquals(-9.85, c.residualM, 1e-5, "the block stands ahead of the deposit by what it lacks");
        assertEquals(0.15, c.thicknessM(0), 1e-6, "the thickness is the deposit's, not the block's");
        assertEquals(0, r.ledger.book(3, 4, 65, 9.9, 10, BlockKind.ASH, Source.TEPHRA, 60, 200, 2, false, 0.1));
        assertEquals(1, r.ledger.book(3, 4, 65, 0.06, 10, BlockKind.ASH, Source.TEPHRA, 60, 200, 3, false, 0.1),
                "the next block shows at one block and the display thickness");
    }

    @Test
    void aThickDepositGoesUpABlockAtATimeAndTheBlocksFollowItsLayers() {
        Rig r = new Rig(flat());
        r.ledger.book(0, 0, 64, 2, 1, BlockKind.PUMICE, Source.TEPHRA, 72, 300, 0, false);
        r.ledger.book(0, 0, 64, 1.5, 1, BlockKind.ASH, Source.TEPHRA, 72, 300, 1, false);
        assertEquals(3, r.ledger.owedBlocks(), "3.5 m: three blocks owed");
        DepositGround.Region region = r.ledger.store().ifLoaded(Keys.regionOf(0, 64, 0));
        assertTrue(r.ledger.layer().keep(region), "a region that owes blocks is kept");
        for (int i = 0; i < 3; i++) r.tick();
        assertEquals(BlockKind.PUMICE, r.world.kind(0, 65, 0));
        assertEquals(BlockKind.PUMICE, r.world.kind(0, 66, 0));
        assertEquals(BlockKind.ASH, r.world.kind(0, 67, 0), "pumice under, ash over: the order it fell in");
        assertEquals(BlockKind.AIR, r.world.kind(0, 68, 0));
        assertEquals(0, r.ledger.owedBlocks());
        assertFalse(r.ledger.layer().keep(r.ledger.store().ifLoaded(Keys.regionOf(0, 67, 0))),
                "its owed blocks written, it is not");
    }

    @Test
    void aRefusedWriteStaysOwedAndIsMadeWhenTheChunkLoads() {
        TestWorld world = flat();
        world.unload(1, 4, 0);
        Rig r = new Rig(world);
        r.ledger.book(20, 3, 64, 2.5, 1, BlockKind.SCORIA, Source.BALLISTIC, 50, 900, 0, false);
        for (int i = 0; i < 5; i++) r.tick();
        assertEquals(BlockKind.AIR, world.kind(20, 65, 3));
        assertEquals(2, r.ledger.owedBlocks(), "the ledger still owes them");
        assertEquals(1, r.ledger.blocksRefused, "refused once, then left until the chunk loads: no retry every tick");
        world.load(1, 4, 0);
        r.ledger.columnLoaded(1, 0);
        for (int i = 0; i < 2; i++) r.tick();
        assertEquals(BlockKind.SCORIA, world.kind(20, 65, 3));
        assertEquals(BlockKind.SCORIA, world.kind(20, 66, 3));
        assertEquals(0, r.ledger.owedBlocks());
    }

    @Test
    void aWriteRefusedByWhatStandsThereIsTriedAgainWhenTheColumnChanges() {
        TestWorld world = flat();
        world.set(5, 65, 5, BlockKind.OTHER);
        Rig r = new Rig(world);
        r.ledger.book(5, 5, 64, 1, 1, BlockKind.ASH, Source.TEPHRA, 60, 100, 0, false);
        r.tick();
        r.tick();
        assertEquals(1, r.ledger.blocksRefused);
        world.set(5, 65, 5, BlockKind.AIR);
        r.ledger.blockChanged(5, 65, 5);
        r.tick();
        assertEquals(BlockKind.ASH, world.kind(5, 65, 5));
    }

    /** The same deposits, booked with the chunk loaded throughout or unloaded until after: the same world and ledger. */
    @Test
    void catchUpOnLoadEqualsAlwaysLoaded() throws IOException {
        Rig always = new Rig(flat());
        TestWorld late = flat();
        for (int sy = 0; sy < 8; sy++) late.unload(2, sy, 0);
        Rig later = new Rig(late);
        for (Rig r : new Rig[] {always, later}) {
            for (int step = 0; step < 40; step++) {
                for (int x = 32; x < 40; x++) {
                    double th = 0.07 + 0.01 * ((x + step) % 5);
                    r.ledger.book(x, 7, top(r, x, 7), th, 1, step < 20 ? BlockKind.PUMICE : BlockKind.ASH,
                            Source.TEPHRA, 70, 250, step, false);
                }
                r.tick();
            }
        }
        for (int sy = 0; sy < 8; sy++) late.load(2, sy, 0);
        later.ledger.columnLoaded(2, 0);
        for (int i = 0; i < 10; i++) {
            always.tick();
            later.tick();
        }
        for (int x = 32; x < 40; x++) {
            for (int y = 60; y < 70; y++) assertEquals(always.world.kind(x, y, 7), late.kind(x, y, 7), x + "," + y);
        }
        assertArrayEquals(bytes(always, 32, 7), bytes(later, 32, 7), "the ledgers are the same, byte for byte");
        assertEquals(always.ledger.bookedM, later.ledger.bookedM);
    }

    /** The floor of the column's ledger entry, 64 where it has none: what a product books on. */
    private static int top(Rig r, int x, int z) {
        for (int y = 80; y >= 64; y--) {
            Column c = r.ledger.stored(x, y, z);
            if (c != null && c.topY == y) return y;
        }
        return 64;
    }

    private static byte[] bytes(Rig r, int x, int z) throws IOException {
        ByteSink out = new ByteSink(1 << 12);
        r.ledger.layer().write(r.ledger.store().region(Keys.regionOf(x, 64, z)), out);
        return out.toByteArray();
    }

    @Test
    void depositedThicknessIsConservedThroughMergesAndScales() {
        Rig r = new Rig(flat());
        double booked = 0;
        BlockKind[] kinds = {BlockKind.ASH, BlockKind.PUMICE, BlockKind.SCORIA, BlockKind.DEBRIS, BlockKind.TUFF};
        Source[] sources = Source.values();
        for (int i = 0; i < 50; i++) {
            double th = 0.05 + 0.013 * (i % 7);
            // half of it booked by a product of half the block length: the same share of a block is twice the metres there
            double blockM = i % 2 == 0 ? 1 : 0.5;
            r.ledger.book(9, 9, top(r, 9, 9), th, blockM, kinds[i % kinds.length], sources[i % sources.length], 50 + i % 20, 400, i, false);
            booked += th / blockM;
            r.tick();
        }
        int top = top(r, 9, 9);
        Column c = r.ledger.at(9, top, 9);
        assertNotNull(c);
        assertTrue(c.layers() <= DepositGround.MAX_LAYERS, c.layers() + " layers");
        assertEquals(booked, c.totalM() / c.blockM, 1e-4, "every booked share of a block is in the layers");
        assertEquals(booked, (top - 64) + c.residualM / c.blockM + c.owed, 1e-4, "and in the blocks, the owed blocks and the residual");
    }

    @Test
    void theFormatRoundTripsAndRunsAreBitForBit() throws IOException {
        byte[] first = null;
        for (int run = 0; run < 2; run++) {
            Rig r = new Rig(flat());
            for (int i = 0; i < 30; i++) {
                r.ledger.book(i % 6, 2, top(r, i % 6, 2), 0.37, 1, i % 3 == 0 ? BlockKind.ASH : BlockKind.PUMICE, Source.TEPHRA, 65, 300, i, i % 4 == 0);
                r.tick();
            }
            Column c = r.ledger.stored(0, top(r, 0, 2), 2);
            c.voidBaseY = 50;
            c.voidTopY = 52;
            c.underfillM = 0.25f;
            c.voidM = 1.4f;
            c.tubeRoofM = 0.6f;
            c.voidOverM = 0.3f;
            c.debrisLo = 50;
            c.debrisHi = 51;
            c.solubleFKgPerM2 = 0.001f;
            c.roofAshM = 0.12f;
            c.roofLapilliM = 0.03f;
            c.roofKgPerM2 = 210f;
            c.roofWaterKgPerM2 = 40f;
            c.roofFKgPerM2 = 0.002f;
            byte[] b = bytes(r, 0, 2);
            if (first == null) first = b;
            else assertArrayEquals(first, b, "the same bookings make the same ledger");
            DepositGround.Region back = r.ledger.layer().read(Keys.regionOf(0, 64, 2), new DataInputStream(new ByteArrayInputStream(b)));
            DepositGround.Region region = r.ledger.store().region(Keys.regionOf(0, 64, 2));
            assertEquals(region.columns.keySet(), back.columns.keySet());
            for (int local : region.columns.keySet())
                assertArrayEquals(column(r, region.columns.get(local)), column(r, back.columns.get(local)), "what is read writes back the same");
            Column read = back.columns.get(DepositGround.local(0, 2));
            assertEquals(50, read.voidBaseY);
            assertEquals(52, read.voidTopY);
            assertEquals(1.4f, read.voidM);
            assertEquals(0.6f, read.tubeRoofM);
            assertEquals(0.3f, read.voidOverM);
            assertEquals(50, read.debrisLo);
            assertEquals(51, read.debrisHi);
            assertEquals(DepositGround.NO_Y, read.fallTo);
            assertEquals(0.25f, read.underfillM);
            assertEquals(210f, read.roofKgPerM2);
            assertEquals(40f, read.roofWaterKgPerM2);
            assertEquals(0.002f, read.roofFKgPerM2);
        }
    }

    private static byte[] column(Rig r, Column c) throws IOException {
        DepositGround.Region one = new DepositGround.Region(0);
        one.columns.put(0, c);
        ByteSink out = new ByteSink(256);
        r.ledger.layer().write(one, out);
        return out.toByteArray();
    }

    @Test
    void lavaRockUnderTephraIsListedUnderIt() {
        Rig r = new Rig(flat());
        r.world.fill(1, 1, 65, 66, BlockKind.BASALT);
        r.ledger.lavaFroze(1, 1, 64, 2, 0.3, 0, 1, 1100, 2.3, 0, 600, 50, BlockKind.BASALT, false);
        Column c = r.ledger.at(1, 66, 1);
        assertTrue(c.lavaOnTop());
        r.ledger.book(1, 1, 66, 0.4, 1, BlockKind.ASH, Source.TEPHRA, 65, 300, 10, false);
        assertEquals(2, c.layers());
        assertEquals(Source.TEPHRA, c.source(0));
        assertEquals(Source.LAVA, c.source(1));
        assertEquals(2.3, c.thicknessM(1), 1e-6, "two blocks and 0.3 m of lava");
        assertEquals(0.7, c.residualM, 1e-6, "the ash lies on the lava's residual");
        assertTrue(!c.lavaOnTop());
    }

    /** A drained lava tube (products P18c): the ledger keeps its void, which is no deposit, and later rock leaves it. */
    @Test
    void aDrainedTubeKeepsItsVoidAndTheVoidIsNoRock() {
        Rig r = new Rig(flat());
        r.world.fill(1, 1, 65, 66, BlockKind.BASALT);
        r.world.set(1, 65, 1, BlockKind.AIR);
        // two blocks over the floor at 64 and 0.3 m more; the void the lower block is drawn as is 1.8 m of it, under a 0.9 m roof
        r.ledger.lavaFroze(1, 1, 64, 2, 0.3, 0, 1, 1100, 2.3, 0, 600, 50, BlockKind.BASALT, false, 65, 65, 1.8, 0.9);
        Column c = r.ledger.at(1, 66, 1);
        assertNotNull(c);
        assertEquals(65, c.voidBaseY);
        assertEquals(65, c.voidTopY);
        assertEquals(1.8f, c.voidM);
        assertEquals(0.9f, c.tubeRoofM);
        assertEquals(0.5, c.thicknessM(0), 1e-6, "the lava's layer is its rock: 2.3 m less the void");

        // lava without a void over it: the column carries on, and keeps the void under it
        r.world.fill(1, 1, 67, 67, BlockKind.BASALT);
        r.ledger.lavaFroze(1, 1, 66, 1, 0, 0.3, 1, 1100, 1, 10, 600, 50, BlockKind.BASALT, false);
        Column over = r.ledger.at(1, 67, 1);
        assertEquals(65, over.voidBaseY);
        assertEquals(1.8f, over.voidM);
        assertEquals(0.9f, over.tubeRoofM);
    }

    // ---- roofs of booked voids under loads (products P18e) ----

    /** A 2.5 m void under a 0.5 m roof, thinner than a block at 10 m a block and not drawn: lava 3 m thick froze on the floor at 64. */
    private static Column undrawnTube(Rig r, int x, int z, double roofM) {
        r.ledger.lavaFroze(x, z, 64, 0, 2.5 + roofM, 0, 10, 1100, 3, 0, 600, 50, BlockKind.BASALT, false, DepositGround.NO_Y,
                DepositGround.NO_Y, 2.5, roofM);
        return r.ledger.at(x, 64, z);
    }

    @Test
    void ashOnATubeRoofBreaksItOnlyAboveTheBeamLoadAndTheRubbleIsTheRoof() {
        Rig r = new Rig(flat());
        Column c = undrawnTube(r, 1, 1, 0.5);
        me.alex4386.typhon.core.lava.LavaConfig rock = new me.alex4386.typhon.core.lava.LavaConfig();
        // a lone tube spans the 4 m sub-grid tube: q = 2 c² T / L² − ρ g c
        double capacity = me.alex4386.typhon.core.lava.TubeRoof.capacityPa(0.5, rock.tubeWidthM, rock.densityKgPerM3, rock.crustTensileStrengthPa);
        assertEquals(2 * 0.25 * rock.crustTensileStrengthPa / 16 - rock.densityKgPerM3 * me.alex4386.typhon.core.physics.Magma.GRAVITY * 0.5,
                capacity, 1e-6);
        assertEquals(capacity, r.ledger.roofSparePa(1, 1, c), 1e-6);
        double ashKgPerM3 = me.alex4386.typhon.core.field.RockTable.density(BlockKind.ASH);
        double atCapacityM = capacity / (ashKgPerM3 * me.alex4386.typhon.core.physics.Magma.GRAVITY);

        // just under the beam load: it stands, and the ash's weight is the roof's load
        r.ledger.book(1, 1, 64, atCapacityM - 0.01, 10, BlockKind.ASH, Source.TEPHRA, 65, 300, 10, false);
        assertTrue(c.roofedVoid(), "it stands under " + (atCapacityM - 0.01) + " m of ash");
        assertEquals((atCapacityM - 0.01) * ashKgPerM3 * me.alex4386.typhon.core.physics.Magma.GRAVITY, r.ledger.voidRoofLoadPa(c), 1e-2);
        assertEquals(0, r.ledger.roofsFallen);
        double total = c.totalM(), height = 64 * 10 + c.residualM;

        // past it: the roof falls in
        r.ledger.book(1, 1, 64, 0.02, 10, BlockKind.ASH, Source.TEPHRA, 65, 300, 11, false);
        assertEquals(1, r.ledger.roofsFallen);
        assertFalse(c.roofedVoid());
        assertEquals(0, c.voidM);
        assertEquals(0, c.tubeRoofM);
        assertEquals(DepositGround.NO_Y, c.voidBaseY);
        assertEquals(total + 0.02, c.totalM(), 1e-5, "every layer keeps its thickness: the rubble is the roof");
        assertEquals(BlockKind.ASH, c.kind(0));
        assertEquals(BlockKind.DEBRIS, c.kind(1));
        assertEquals(0.5, c.thicknessM(1), 1e-5, "the rubble is as thick as the roof was");
        assertEquals(Source.LAVA, c.source(1));
        assertEquals(64, c.topY, "a void thinner than a block takes no block away");
        assertEquals(height + 0.02 - 2.5, 64 * 10 + c.residualM, 1e-4, "the column came down by the void's height");
        assertFalse(c.falling());

        // a thick roof carries the same ash
        Column thick = undrawnTube(r, 3, 1, 2);
        r.ledger.book(3, 1, 64, atCapacityM + 0.01, 10, BlockKind.ASH, Source.TEPHRA, 65, 300, 12, false);
        assertTrue(thick.roofedVoid());
        assertEquals(1, r.ledger.roofsFallen);
    }

    @Test
    void aFallenRoofsRubbleFillsItsPassageAndTheColumnComesDownABlockAtATimeWithinTheAllowance() {
        Rig r = new Rig(flat());
        // passages carved in the floor blocks at 64 under one-block roofs at 65, at x 1 and 2 (P18c)
        for (int x = 1; x <= 2; x++) {
            r.world.set(x, 64, 1, BlockKind.AIR);
            r.world.set(x, 65, 1, BlockKind.BASALT);
            r.ledger.lavaFroze(x, 1, 64, 1, -7, 0, 10, 1100, 3, 0, 600, 50, BlockKind.BASALT, false, 64, 64, 2.5, 0.5);
        }
        Column c = r.ledger.at(1, 65, 1), next = r.ledger.at(2, 65, 1);
        assertEquals(0.5, c.thicknessM(0), 1e-6);
        // the tube runs along x: across it each is a lone 4 m tube
        assertTrue(r.ledger.roofSparePa(1, 1, c) > 0);
        // a booking clears a residual below 0 that is not a display thickness's (book): the ash comes on 65 * 10 + 0
        double before = 65 * 10 + Math.max(0, c.residualM + 2) - 2;

        r.ledger.book(1, 1, 65, 2, 10, BlockKind.ASH, Source.TEPHRA, 65, 300, 10, false);
        assertEquals(1, r.ledger.roofsFallen);
        assertTrue(c.falling());
        assertEquals(1, r.ledger.fallingColumns());
        assertTrue(next.roofedVoid(), "the tube beyond keeps its void and roof");
        assertEquals(2.5f, next.voidM);

        // one block a tick: the rubble first, into the passage; the top stays until its block is taken away
        r.writer.newTick(1);
        r.ledger.drain(StepBudget.unlimited());
        r.writer.flushAll(r.world);
        assertEquals(BlockKind.DEBRIS, r.world.kind(1, 64, 1));
        assertEquals(BlockKind.BASALT, r.world.kind(1, 65, 1));
        assertEquals(65, c.topY);
        assertEquals(c, r.ledger.at(1, 65, 1), "the entry keeps the floor the world still shows");
        r.writer.newTick(1);
        r.ledger.drain(StepBudget.unlimited());
        r.writer.flushAll(r.world);
        assertEquals(BlockKind.AIR, r.world.kind(1, 65, 1));
        assertEquals(64, c.topY);
        assertFalse(c.falling());
        assertEquals(0, r.ledger.fallingColumns());
        assertEquals(c, r.ledger.at(1, 64, 1));
        assertTrue(r.moves.contains("1,1:64"), "the listeners hear the top come down");
        assertEquals(before + 2 - 2.5, 64 * 10 + c.residualM, 1e-4, "the column came down by the void's height");
        assertEquals(BlockKind.DEBRIS, c.kind(1));
        assertEquals(0.5, c.thicknessM(1), 1e-5);
        // the passage beyond stays as it was
        assertEquals(BlockKind.AIR, r.world.kind(2, 64, 1));
        assertEquals(BlockKind.BASALT, r.world.kind(2, 65, 1));
    }

    @Test
    void aFallenRoofsBlocksAreWrittenAfterARestart(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws IOException {
        TestWorld world = flat();
        world.set(1, 64, 1, BlockKind.AIR);
        world.set(1, 65, 1, BlockKind.BASALT);
        me.alex4386.typhon.core.store.StoreIo io = me.alex4386.typhon.core.store.StoreIo.inline((level, message) -> {});
        try (me.alex4386.typhon.core.store.WorldStore store = me.alex4386.typhon.core.store.WorldStore.open(dir, io)) {
            Rig r = new Rig(world, store);
            r.ledger.lavaFroze(1, 1, 64, 1, -7, 0, 10, 1100, 3, 0, 600, 50, BlockKind.BASALT, false, 64, 64, 2.5, 0.5);
            r.ledger.book(1, 1, 65, 2, 10, BlockKind.ASH, Source.TEPHRA, 65, 300, 10, false);
            assertEquals(1, r.ledger.fallingColumns());
            store.save();
        }
        assertEquals(BlockKind.AIR, world.kind(1, 64, 1), "nothing written before the restart");
        try (me.alex4386.typhon.core.store.WorldStore store = me.alex4386.typhon.core.store.WorldStore.open(dir, io)) {
            Rig r = new Rig(world, store);
            for (int i = 0; i < 4; i++) r.tick();
            assertEquals(BlockKind.DEBRIS, world.kind(1, 64, 1));
            assertEquals(BlockKind.AIR, world.kind(1, 65, 1));
            Column c = r.ledger.at(1, 64, 1);
            assertNotNull(c);
            assertFalse(c.falling());
            assertEquals(BlockKind.DEBRIS, c.kind(1));
            assertEquals(0, r.ledger.fallingColumns());
        }
    }

    /** Grass, flowers and a snow layer are buried; a trunk or a block a player built is not. */
    @Test
    void aDepositBuriesThinCoverAndNotWhatStands() {
        TestWorld world = flat();
        world.set(2, 65, 2, BlockKind.VEGETATION);
        world.thin.add(new me.alex4386.typhon.core.platform.BlockPos(2, 65, 2));
        world.set(3, 65, 2, BlockKind.OTHER);
        world.thin.add(new me.alex4386.typhon.core.platform.BlockPos(3, 65, 2));
        world.set(4, 65, 2, BlockKind.VEGETATION);
        Rig r = new Rig(world);
        for (int x = 2; x <= 4; x++) r.ledger.book(x, 2, 64, 1, 1, BlockKind.ASH, Source.TEPHRA, 60, 100, 0, false);
        r.tick();
        r.tick();
        assertEquals(BlockKind.ASH, world.kind(2, 65, 2), "grass is buried");
        assertEquals(BlockKind.ASH, world.kind(3, 65, 2), "a snow layer is buried");
        assertEquals(BlockKind.VEGETATION, world.kind(4, 65, 2), "a trunk is not");
        assertEquals(1, r.ledger.blocksRefused);
    }

    /** Lava over blocks booked and not yet written: they stay owed and go on top, so the blocks hold every booked metre. */
    @Test
    void lavaOverOwedBlocksKeepsTheirThickness() {
        TestWorld world = flat();
        world.unload(0, 4, 0);
        Rig r = new Rig(world);
        r.ledger.book(1, 1, 64, 2.4, 1, BlockKind.ASH, Source.TEPHRA, 60, 100, 0, false);
        r.tick();
        assertEquals(2, r.ledger.owedBlocks(), "refused: the chunk is not loaded");
        world.load(0, 4, 0);
        world.fill(1, 1, 65, 67, BlockKind.BASALT);
        r.ledger.lavaFroze(1, 1, 64, 3, 0.3, 0.4, 1, 1100, 3.3, r.clock, 600, 50, BlockKind.BASALT, false);
        r.ledger.columnLoaded(0, 0);
        for (int i = 0; i < 4; i++) r.tick();
        Column c = r.ledger.at(1, 69, 1);
        assertNotNull(c, "two blocks over the lava's three");
        assertEquals(0, c.owed);
        assertEquals(BlockKind.BASALT, world.kind(1, 68, 1));
        assertEquals(c.totalM(), (c.topY - 64) * c.blockM + c.residualM, 1e-5, "the blocks and the residual hold all the layers list");
        assertEquals(Source.LAVA, c.source(0));
        assertEquals(Source.TEPHRA, c.source(1), "the ash stays listed under the lava");
    }

    /** Owed blocks outlive a restart: the regions that had them are read again and their columns written. */
    @Test
    void owedBlocksAreWrittenAfterARestart(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws IOException {
        TestWorld world = flat();
        world.unload(0, 4, 0);
        me.alex4386.typhon.core.store.StoreIo io = me.alex4386.typhon.core.store.StoreIo.inline((level, message) -> {});
        try (me.alex4386.typhon.core.store.WorldStore store = me.alex4386.typhon.core.store.WorldStore.open(dir, io)) {
            Rig r = new Rig(world, store);
            r.ledger.book(5, 6, 64, 2.2, 1, BlockKind.PUMICE, Source.TEPHRA, 70, 100, 0, false);
            r.tick();
            assertEquals(2, r.ledger.owedBlocks());
            store.save();
        }
        world.load(0, 4, 0);
        try (me.alex4386.typhon.core.store.WorldStore store = me.alex4386.typhon.core.store.WorldStore.open(dir, io)) {
            Rig r = new Rig(world, store);
            for (int i = 0; i < 4; i++) r.tick();
            assertEquals(BlockKind.PUMICE, world.kind(5, 65, 6));
            assertEquals(BlockKind.PUMICE, world.kind(5, 66, 6));
            assertEquals(0, r.ledger.owedBlocks());
        }
    }

    /** A tick's work is the columns it serves, not the whole backlog. */
    @Test
    void drainingWorksOnlyOnWhatItServes() {
        Rig r = new Rig(flat());
        for (int x = 0; x < 48; x++) for (int z = 0; z < 16; z++) r.ledger.book(x, z, 64, 1, 1, BlockKind.ASH, Source.TEPHRA, 60, 100, 0, false);
        r.writer.newTick(10);
        StepBudget budget = StepBudget.unlimited();
        r.ledger.drain(budget);
        assertTrue(budget.units() <= 2 * 10, "ten served, at most two units each: " + budget.units());
        assertEquals(48 * 16, r.ledger.owingColumns());
        r.writer.flushAll(r.world);
        assertEquals(48 * 16 - 10, r.ledger.owingColumns());
    }

    /** The ground's deformation moves a column up and down again (products P20c): its ash layer keeps its thickness and kind, and its Ys follow the blocks. */
    @Test
    void anAshLayerKeepsItsThicknessAndKindAcrossAColumnMove() {
        Rig rig = new Rig(flat());
        assertEquals(64, rig.reads.floorY(3, 3, me.alex4386.typhon.core.platform.HostWorld.UNKNOWN));
        rig.ledger.book(3, 3, 64, 2.5, 1, BlockKind.ASH, Source.TEPHRA, 60, 20, rig.clock, false);
        for (int i = 0; i < 4; i++) rig.tick();
        Column g = rig.ledger.stored(3, 66, 3);
        assertEquals(66, g.topY);
        assertEquals(64, g.baseY);

        // three blocks up from the ground under the ash
        assertEquals(66, rig.world.shiftColumn(3, 3, 64, 3));
        rig.ledger.moved(3, 3, 64, 3);
        assertEquals(69, g.topY);
        assertEquals(67, g.baseY);
        assertEquals(g, rig.ledger.stored(3, 69, 3));
        assertEquals(1, g.layers());
        assertEquals(BlockKind.ASH, g.kind(0));
        assertEquals(2.5, g.thicknessM(0), 1e-6);
        assertEquals(BlockKind.ASH, rig.world.kind(3, 68, 3));
        assertEquals(BlockKind.ASH, rig.world.kind(3, 69, 3));
        assertEquals(BlockKind.ROCK, rig.world.kind(3, 67, 3));

        // and two down from the same ground: the blocks it stood on went, so it stands on the one under them
        rig.reads.update(3, 3, 69, 0, BlockKind.ASH);
        assertEquals(69, rig.world.shiftColumn(3, 3, 67, -2));
        rig.ledger.moved(3, 3, 67, -2);
        assertEquals(67, g.topY);
        assertEquals(65, g.baseY);
        assertEquals(2.5, g.totalM(), 1e-6);
        assertEquals(BlockKind.ASH, rig.world.kind(3, 66, 3));
        assertEquals(BlockKind.ASH, rig.world.kind(3, 67, 3));
        assertEquals(BlockKind.ROCK, rig.world.kind(3, 65, 3));
        assertEquals(BlockKind.AIR, rig.world.kind(3, 68, 3));
    }

    // ---- plants (succession, P25a) ----

    private static final int C = SuccessionConstants.bit(SuccessionConstants.CRYPTOGAM), H = SuccessionConstants.bit(SuccessionConstants.HERB),
            S = SuccessionConstants.bit(SuccessionConstants.SHRUB), T = SuccessionConstants.bit(SuccessionConstants.TREE);

    /** Tephra {@code m} thick on an untouched column, at 100 s; its entry. Thinner than a block: the entry stays at the floor. */
    private static Column tephra(Rig r, double m) {
        r.reads.floorY(3, 4, 64);
        r.ledger.book(3, 4, 64, m, 1, BlockKind.PUMICE, Source.TEPHRA, 65, 15, 100, false);
        return r.ledger.stored(3, 64, 4);
    }

    /** Lava rock leaves nothing standing: the succession begins on the rock, and nothing survived. */
    @Test
    void lavaResetsTheClockAndClearsTheSurvivors() {
        Rig r = new Rig(flat());
        r.world.fill(1, 1, 65, 66, BlockKind.BASALT);
        r.ledger.lavaFroze(1, 1, 64, 2, 0.3, 0, 1, 1100, 2.3, 500, 600, 50, BlockKind.BASALT, false);
        Column c = r.ledger.at(1, 66, 1);
        assertEquals(500, c.vegStartS);
        assertEquals(0, c.survivors());
        for (int f = 0; f < SuccessionConstants.FORMS; f++) {
            assertEquals(500, c.killedAtS[f]);
            assertEquals(0, c.burialM[f]);
        }
    }

    /** Grishin et al. 1996, Table 7: under 10 cm of pumice nothing is lost. */
    @Test
    void fiveCentimetresOfTephraKeepEverySurvivor() {
        Column c = tephra(new Rig(flat()), 0.05);
        assertEquals(SuccessionConstants.ALL, c.survivors());
        assertEquals(Double.NEGATIVE_INFINITY, c.vegStartS);
        assertEquals(0.05, c.burialM[SuccessionConstants.TREE], 1e-6, "the trees stand in it");
    }

    /** 10-20 cm eliminated mosses and lichens and only reduced herbs and dwarf shrubs. */
    @Test
    void fifteenCentimetresKillTheCryptogamsOnly() {
        Column c = tephra(new Rig(flat()), 0.15);
        assertEquals(H | S | T, c.survivors());
        assertEquals(100, c.killedAtS[SuccessionConstants.CRYPTOGAM]);
        assertEquals(0, c.burialM[SuccessionConstants.CRYPTOGAM], "what grows back grows on the new ground");
        assertEquals(Double.NEGATIVE_INFINITY, c.vegStartS, "the succession did not begin again");
    }

    /** 30-70 cm: herbs and most shrubs lost, isolated trees survive. */
    @Test
    void fiftyCentimetresKeepTheTreesOnly() {
        Column c = tephra(new Rig(flat()), 0.5);
        assertEquals(T, c.survivors());
        assertEquals(Double.NEGATIVE_INFINITY, c.vegStartS);
    }

    /** Over 70 cm every layer of the vegetation is destroyed. */
    @Test
    void eightyCentimetresKillEverything() {
        Column c = tephra(new Rig(flat()), 0.8);
        assertEquals(0, c.survivors());
        assertEquals(100, c.vegStartS, "the succession begins on the new pumice");
    }

    /** A fall too thin to kill moves the time of the last deposit and not the clock of the succession. */
    @Test
    void thinAshDoesNotMoveTheSuccessionClock() {
        Rig r = new Rig(flat());
        Column c = tephra(r, 0.8);
        r.ledger.book(3, 4, 64, 0.02, 1, BlockKind.ASH, Source.TEPHRA, 65, 15, 5000, false);
        assertEquals(5000, c.lastAtS);
        assertEquals(100, c.vegStartS);
        assertEquals(0.02, c.burialM[SuccessionConstants.CRYPTOGAM], 1e-6);
    }

    /** A fall in many bookings buries as one fall: the trees die when the whole passes 70 cm, and the clock begins then. */
    @Test
    void burialAddsUpOverBookings() {
        Rig r = new Rig(flat());
        r.reads.floorY(3, 4, 64);
        for (int i = 1; i <= 8; i++) r.ledger.book(3, 4, 64, 0.125, 1000, BlockKind.ASH, Source.TEPHRA, 65, 15, i, false);
        Column c = r.ledger.stored(3, 64, 4);
        assertEquals(0, c.survivors());
        assertEquals(6, c.killedAtS[SuccessionConstants.TREE], "the sixth 12.5 cm passed 70 cm");
        assertEquals(6, c.vegStartS);
        assertEquals(6, c.killedAtS[SuccessionConstants.HERB], "the herbs that came back after the third died again under the sixth");
        assertEquals(8, c.killedAtS[SuccessionConstants.CRYPTOGAM], "the cryptogams that came back died again under the eighth");
        assertEquals(0.25, c.burialM[SuccessionConstants.TREE], 1e-6, "what grows back lies under the last two only");
    }

    /** A deposit hotter than roots live in kills whatever it covers, however thin: a density current's. */
    @Test
    void aHotDepositKillsEverythingItCovers() {
        Rig r = new Rig(flat());
        r.reads.floorY(3, 4, 64);
        r.ledger.book(3, 4, 64, 0.02, 1, BlockKind.ASH, Source.PDC, 65, 400, 30, false);
        Column c = r.ledger.stored(3, 64, 4);
        assertEquals(0, c.survivors());
        assertEquals(30, c.vegStartS);
    }

    /** Plants killed where nothing is deposited get an entry without layers, so their succession has a clock, and it is saved. */
    @Test
    void aDisturbanceWithoutADepositIsBookedAndRoundTrips() throws IOException {
        Rig r = new Rig(flat());
        r.reads.floorY(5, 5, 64);
        r.ledger.disturbed(5, 5, 64, C | H | S, 40, 1);
        Column c = r.ledger.stored(5, 64, 5);
        assertNotNull(c);
        assertEquals(0, c.layers());
        assertEquals(T, c.survivors(), "acid gas: the trees stand");
        assertEquals(Double.NEGATIVE_INFINITY, c.vegStartS);
        r.ledger.disturbed(5, 5, 64, SuccessionConstants.ALL, 70, 1);
        assertEquals(70, c.vegStartS);
        c.shownStage = SuccessionConstants.HERB;
        r.ledger.disturbed(5, 5, 63, SuccessionConstants.ALL, 90, 1);
        assertEquals(70, c.vegStartS, "an entry of another floor is not booked on");
        DepositGround.Region back = r.ledger.layer().read(Keys.regionOf(5, 64, 5),
                new DataInputStream(new ByteArrayInputStream(bytes(r, 5, 5))));
        Column read = back.columns.get(DepositGround.local(5, 5));
        assertEquals(70, read.vegStartS);
        assertEquals(SuccessionConstants.HERB, read.shownStage);
        for (int f = 0; f < SuccessionConstants.FORMS; f++) assertEquals(70, read.killedAtS[f]);
        r.ledger.disturbed(5, 5, 64, H, 95, 1);
        assertEquals(SuccessionConstants.SHOWN_NONE, c.shownStage, "the herbs shown died");
    }

    /** The writer refuses plants that are not a column's: a time that is not one, a burial below nothing. */
    @Test
    void theWriterRefusesPlantsThatAreNotAColumns() {
        DepositGround layer = new DepositGround();
        DepositGround.Region region = layer.empty(Keys.regionOf(0, 64, 0));
        Column g = new Column();
        g.topY = g.baseY = 64;
        g.killedAtS[1] = Double.NaN;
        region.columns.put(0, g);
        IOException e = org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> layer.write(region, new ByteSink(256)));
        assertEquals("plants that are not a column's", e.getMessage());
        g.killedAtS[1] = 3;
        g.burialM[2] = -1;
        assertEquals("plants that are not a column's",
                org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> layer.write(region, new ByteSink(256))).getMessage());
    }
    // ---- erosion (products P26b) ----

    /** A deposit of pumice under ash, three blocks of it written over the floor at 64. */
    private static Rig layered() {
        Rig r = new Rig(flat());
        r.ledger.book(0, 0, 64, 2, 1, BlockKind.PUMICE, Source.TEPHRA, 72, 300, 0, false);
        r.ledger.book(0, 0, 64, 1.5, 1, BlockKind.ASH, Source.TEPHRA, 72, 300, 1, false);
        for (int i = 0; i < 3; i++) r.tick();
        assertEquals(67, r.ledger.at(0, 67, 0).topY);
        return r;
    }

    @Test
    void erosionTakesTheTopLayersFirstAndKeepsTheirOrder() {
        Rig r = layered();
        Column c = r.ledger.at(0, 67, 0);
        assertEquals(1.0, r.ledger.erode(0, 0, 67, 1.0, 1), 1e-6);
        assertEquals(2, c.layers());
        assertEquals(BlockKind.ASH, c.kind(0));
        assertEquals(0.5, c.thicknessM(0), 1e-6, "the ash lost a metre");
        assertEquals(BlockKind.PUMICE, c.kind(1));
        assertEquals(2, c.thicknessM(1), 1e-6, "the pumice under it is untouched");
        assertFalse(c.falling(), "the top block still holds half a block of ash: it stays, as a block shown ahead of its deposit");
        // another metre: the ash is gone, and the top block with it
        assertEquals(1.0, r.ledger.erode(0, 0, 67, 1.0, 1), 1e-6);
        assertEquals(1, c.layers());
        assertEquals(BlockKind.PUMICE, c.kind(0));
        assertEquals(1.5, c.thicknessM(0), 1e-6);
        assertTrue(c.falling());
        r.tick();
        assertEquals(BlockKind.AIR, r.world.kind(0, 67, 0), "the block is taken away by the deposit class");
        assertEquals(BlockKind.PUMICE, r.world.kind(0, 66, 0));
        assertEquals(66, c.topY);
        assertFalse(c.falling());
        assertTrue(r.moves.contains("0,0:66"), "the listeners hear the top come down");
        assertEquals(c.totalM(), (c.topY - 64) * c.blockM + c.residualM, 1e-5, "the blocks and the residual hold all the layers list");
        assertEquals(2.0, r.ledger.erodedM, 1e-6);
        // more than is listed: only what is listed goes, and the column's blocks with it
        assertEquals(1.5, r.ledger.erode(0, 0, 66, 5, 1), 1e-6);
        assertEquals(0, c.layers());
        for (int i = 0; i < 3; i++) r.tick();
        assertEquals(BlockKind.AIR, r.world.kind(0, 65, 0));
        assertEquals(64, c.topY, "down to the ground the deposits lay on, no further");
        assertEquals(BlockKind.ROCK, r.world.kind(0, 64, 0));
        assertEquals(0, r.ledger.erode(0, 0, 64, 1, 1), 0, "nothing left to take");
    }

    @Test
    void erosionCancelsOwedBlocksBeforeItTakesWrittenOnes() {
        Rig r = new Rig(flat());
        r.ledger.book(3, 3, 64, 3, 1, BlockKind.ASH, Source.TEPHRA, 60, 15, 0, false);
        assertEquals(3, r.ledger.owedBlocks());
        assertEquals(2, r.ledger.erode(3, 3, 64, 2, 1), 1e-6);
        assertEquals(1, r.ledger.owedBlocks(), "two owed blocks are never written");
        for (int i = 0; i < 3; i++) r.tick();
        assertEquals(BlockKind.ASH, r.world.kind(3, 65, 3));
        assertEquals(BlockKind.AIR, r.world.kind(3, 66, 3));
        assertEquals(0, r.ledger.blocksRefused);
    }

    @Test
    void erosionWaitsForAWriteOnItsWay() {
        Rig r = new Rig(flat());
        r.ledger.book(4, 4, 64, 1, 1, BlockKind.ASH, Source.TEPHRA, 60, 15, 0, false);
        r.writer.newTick(800);
        r.ledger.drain(StepBudget.unlimited());
        assertTrue(r.ledger.writing(4, 4));
        assertTrue(Double.isNaN(r.ledger.erode(4, 4, 64, 0.5, 1)), "asked again once the write is answered");
        assertEquals(1, r.ledger.at(4, 64, 4).thicknessM(0), 1e-6, "nothing taken meanwhile");
        r.writer.flushAll(r.world);
        assertFalse(r.ledger.writing(4, 4));
        assertEquals(0.5, r.ledger.erode(4, 4, 65, 0.5, 1), 1e-6);
    }

    @Test
    void anErodedBlockRefusedInAClosedChunkIsTakenWhenItLoads() {
        Rig r = layered();
        r.world.unload(0, 4, 0);
        r.ledger.erode(0, 0, 67, 2.5, 1);
        Column c = r.ledger.at(0, 67, 0);
        assertTrue(c.falling());
        for (int i = 0; i < 3; i++) r.tick();
        assertEquals(BlockKind.ASH, r.world.kind(0, 67, 0), "refused while the chunk is closed");
        assertEquals(67, c.topY);
        r.world.load(0, 4, 0);
        r.ledger.columnLoaded(0, 0);
        for (int i = 0; i < 3; i++) r.tick();
        assertEquals(BlockKind.AIR, r.world.kind(0, 67, 0));
        assertEquals(BlockKind.AIR, r.world.kind(0, 66, 0));
        assertEquals(BlockKind.PUMICE, r.world.kind(0, 65, 0));
        assertEquals(65, c.topY);
        assertEquals(c.totalM(), (c.topY - 64) * c.blockM + c.residualM, 1e-5);
    }

    @Test
    void anErodedColumnComesDownAfterARestart(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws IOException {
        TestWorld world = flat();
        me.alex4386.typhon.core.store.StoreIo io = me.alex4386.typhon.core.store.StoreIo.inline((level, message) -> {});
        try (me.alex4386.typhon.core.store.WorldStore store = me.alex4386.typhon.core.store.WorldStore.open(dir, io)) {
            Rig r = new Rig(world, store);
            r.ledger.book(0, 0, 64, 3, 1, BlockKind.ASH, Source.TEPHRA, 60, 15, 0, false);
            for (int i = 0; i < 3; i++) r.tick();
            r.ledger.erode(0, 0, 67, 2, 1);
            assertTrue(r.ledger.at(0, 67, 0).falling());
            store.save();
        }
        assertEquals(BlockKind.ASH, world.kind(0, 67, 0), "nothing taken before the restart");
        try (me.alex4386.typhon.core.store.WorldStore store = me.alex4386.typhon.core.store.WorldStore.open(dir, io)) {
            Rig r = new Rig(world, store);
            for (int i = 0; i < 4; i++) r.tick();
            assertEquals(BlockKind.AIR, world.kind(0, 67, 0));
            assertEquals(BlockKind.AIR, world.kind(0, 66, 0));
            assertEquals(BlockKind.ASH, world.kind(0, 65, 0));
            Column c = r.ledger.at(0, 65, 0);
            assertNotNull(c);
            assertEquals(1, c.thicknessM(0), 1e-6);
            assertEquals(Source.TEPHRA, c.source(0));
        }
    }

    @Test
    void aDepositOnAColumnComingDownKeepsTheBlocksItFills() {
        Rig r = layered();
        r.ledger.erode(0, 0, 67, 2.5, 1);
        Column c = r.ledger.at(0, 67, 0);
        assertEquals(65, c.fallTo);
        // a lahar lays 1.2 m back before the blocks are taken: one block fewer goes
        r.ledger.book(0, 0, 67, 1.2, 1, BlockKind.DEBRIS, Source.LAHAR, 60, 15, 2, false);
        assertEquals(66, c.fallTo);
        for (int i = 0; i < 3; i++) r.tick();
        assertEquals(BlockKind.AIR, r.world.kind(0, 67, 0));
        assertEquals(66, c.topY);
        assertEquals(Source.LAHAR, c.source(0));
        assertEquals(c.totalM(), (c.topY - 64) * c.blockM + c.residualM, 1e-5);
    }
}
