package me.alex4386.typhon.core.reward;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround.Column;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Palette;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

/** Amethyst geodes as a reward option (P27d): off, nothing; on, a shell inside thick mafic flows once they have cooled. */
class GeodesTest {
    /** The flow: a square of columns, from FLOOR + 1 up. */
    static final int HALF = 60, FLOOR = 63, AIR_C = 15;
    static final double KAPPA = 1e-6;

    /** A ledger with its geodes over a flat test world, and the world's writer. */
    static final class Rig implements DepositLedger.Context, Geodes.Context {
        final TestWorld world;
        final DepositLedger ledger;
        final BlockWriter writer = new BlockWriter();
        boolean on;
        double minFlowM = 5, clock;

        Rig(TestWorld world, WorldStore store, boolean on, boolean geodes) {
            this.world = world;
            this.on = on;
            ledger = new DepositLedger(new WorldReads(world), store, this);
            ledger.writer = writer;
            if (geodes) ledger.geodes = new Geodes(ledger, store, this);
            writer.receipt(BlockWriter.DEPOSIT, ledger::receipt);
            writer.receipt(BlockWriter.FEATURE, (x, y, z, kind, mode, done) -> {
                if (ledger.geodes != null) ledger.geodes.receipt(x, y, z, kind, mode, done);
            });
        }

        Rig(boolean on) {
            this(ground(), null, on, true);
        }

        Geodes geodes() {
            return ledger.geodes;
        }

        /** A flow {@code blocks} thick of silica {@code silica}, frozen at the clock now, written and booked. */
        Rig flow(int blocks, double silica) {
            BlockKind kind = silica < 52 ? BlockKind.BASALT : silica < 63 ? BlockKind.ANDESITE : BlockKind.RHYOLITE;
            for (int x = -HALF; x <= HALF; x++)
                for (int z = -HALF; z <= HALF; z++) {
                    world.fill(x, z, FLOOR + 1, FLOOR + blocks, kind);
                    ledger.lavaFroze(x, z, FLOOR, blocks, 0, 0, 1, 1100, blocks, clock, 0, silica, kind, false);
                }
            return this;
        }

        void tick() {
            writer.newTick(5000);
            ledger.drain(StepBudget.unlimited());
            writer.flushAll(world);
        }

        void runTo(double s) {
            clock = s;
            for (int i = 0; i < 6; i++) tick();
        }

        @Override
        public boolean enabled() {
            return on;
        }

        @Override
        public double minFlowM() {
            return minFlowM;
        }

        @Override
        public double clockS() {
            return clock;
        }

        @Override
        public double ambientC(int x, int z) {
            return AIR_C;
        }

        @Override
        public double diffusivity() {
            return KAPPA;
        }
    }

    static TestWorld ground() {
        TestWorld world = new TestWorld();
        world.ground(-HALF - 4, -HALF - 4, HALF + 4, HALF + 4, 0, FLOOR);
        return world;
    }

    static boolean geodeBlock(BlockKind k) {
        return k == BlockKind.AMETHYST || k == BlockKind.BUDDING_AMETHYST || k == BlockKind.CALCITE;
    }

    /** The kinds of the flow's box, a block over and under it. */
    static BlockKind[] blocks(TestWorld world, int top) {
        int side = 2 * HALF + 1;
        BlockKind[] out = new BlockKind[side * side * (top - FLOOR + 2)];
        int n = 0;
        for (int x = -HALF; x <= HALF; x++)
            for (int z = -HALF; z <= HALF; z++)
                for (int y = FLOOR; y <= top + 1; y++) out[n++] = world.kind(x, y, z);
        return out;
    }

    static int count(TestWorld world, int top) {
        int n = 0;
        for (BlockKind k : blocks(world, top)) if (geodeBlock(k)) n++;
        return n;
    }

    /** Ten years on the clock: long past any shell's cooling in these flows. */
    static final double LATE = 10 * 365.25 * 86400;

    @Test
    void shellsAreAHollowAnAmethystLiningAndACalciteRim() {
        int[][] parts = {null, {1, 6, 20}, {7, 26, 48}};
        for (int r = 1; r <= 2; r++) {
            Geodes.Shell s = Geodes.SHELLS[r];
            int[] got = new int[3];
            for (int i = 0; i < s.n; i++) got[s.part[i]]++;
            assertArrayEquals(parts[r], got, "radius " + r);
            for (int i = 0; i < s.n; i++) assertEquals(i, s.at(s.dx[i], s.dy[i], s.dz[i]));
        }
        for (BlockKind k : new BlockKind[] {BlockKind.CALCITE, BlockKind.BUDDING_AMETHYST, BlockKind.AMETHYST}) {
            String id = Palette.placed(k);
            assertTrue(id.startsWith("minecraft:"), id);
            assertEquals(null, Palette.modPlaced(k), "no mod block: " + k);
            assertEquals(k, Palette.natural(id), "reads back as itself");
            assertTrue(HostWorld.ground(k) && DepositLedger.solid(k) && !RockTable.isVoid(k));
        }
        // calcite and budding amethyst read as the world's rock before they had kinds: they keep its row
        assertEquals(RockTable.density(BlockKind.ROCK), RockTable.density(BlockKind.CALCITE));
        assertEquals(RockTable.conductivity(BlockKind.ROCK), RockTable.conductivity(BlockKind.BUDDING_AMETHYST));
    }

    @Test
    void coolingIsTheSlabSeries() {
        double h = 8, from = 1100, to = Geodes.FILL_C;
        double r = (to - AIR_C) / (from - AIR_C);
        // at the base the late series is its first term: θ = (4/π) e^(−π² κ t / 4H²)
        double base = Geodes.coolingS(h, h, from, AIR_C, to, KAPPA);
        double oneTerm = 4 * h * h / (Math.PI * Math.PI * KAPPA) * Math.log(4 / (Math.PI * r));
        assertEquals(oneTerm, base, 1e-6 * oneTerm);
        // shallower cools sooner; the point reaches the bound at the time found
        double mid = Geodes.coolingS(h, 4, from, AIR_C, to, KAPPA);
        assertTrue(mid < base, mid + " " + base);
        assertEquals(r, Geodes.theta(1 - 4 / h, mid * KAPPA / (h * h)), 1e-9);
        // about a year for an 8 m flow (5 m: half that), not centuries
        assertTrue(base > 0.5 * 365.25 * 86400 && base < 3 * 365.25 * 86400, base / 86400 + " days");
        assertEquals(Double.POSITIVE_INFINITY, Geodes.coolingS(h, h, from, 60, to, KAPPA), "air no colder than the bound");
        assertEquals(0, Geodes.coolingS(h, h, 50, AIR_C, to, KAPPA), "froze no warmer than the bound");
    }

    @Test
    void offBooksNothingAndWritesNothing() {
        Rig off = new Rig(false).flow(8, 50), none = new Rig(ground(), null, false, false).flow(8, 50);
        off.runTo(LATE);
        none.runTo(LATE);
        assertEquals(0, off.geodes().booked);
        assertEquals(0, off.geodes().pending());
        assertEquals(0, off.geodes().store().loaded(), "no region made");
        assertEquals(0, off.writer.written(BlockWriter.FEATURE) + off.writer.refused(BlockWriter.FEATURE));
        assertArrayEquals(blocks(none.world, FLOOR + 8), blocks(off.world, FLOOR + 8));
        // and on, the ledger lists exactly what it lists off
        Rig on = new Rig(true).flow(8, 50);
        on.runTo(LATE);
        assertTrue(on.geodes().written > 0, "on, geodes are written");
        for (int x = -HALF; x <= HALF; x++)
            for (int z = -HALF; z <= HALF; z++) {
                Column a = off.ledger.stored(x, FLOOR + 8, z), b = on.ledger.stored(x, FLOOR + 8, z);
                assertEquals(a.topY, b.topY);
                assertEquals(a.baseY, b.baseY);
                assertEquals(a.layers(), b.layers());
                assertEquals(a.thicknessM(0), b.thicknessM(0));
                assertEquals(a.frozenAtS, b.frozenAtS);
            }
    }

    @Test
    void aThickBasaltFlowGetsGeodesOnlyOnceItsShellsHaveCooled() {
        int top = FLOOR + 8;
        Rig rig = new Rig(true).flow(8, 50);
        Geodes g = rig.geodes();
        assertTrue(g.booked >= 5, "sites over 121² m² at 1e-3: " + g.booked);
        // the earliest shell: a 1-block shell right under the cover, in this 8 m flow
        double first = Geodes.coolingS(8, 3.5, 1100, AIR_C, Geodes.FILL_C, KAPPA);
        rig.runTo(0.99 * first);
        assertEquals(0, count(rig.world, top), "nothing before the first shell is below 60 °C");
        rig.runTo(LATE);
        assertTrue(g.written >= 3, "written: " + g.written + " of " + g.booked);
        assertEquals(g.booked, g.written + g.dropped, "every geode written or dropped at the edge");
        assertEquals(0, g.pending());
        int amethyst = 0, budding = 0, hollow = 0;
        for (int x = -HALF; x <= HALF; x++)
            for (int z = -HALF; z <= HALF; z++)
                for (int y = FLOOR; y <= top + 1; y++) {
                    BlockKind k = rig.world.kind(x, y, z);
                    if (k == BlockKind.AIR && y <= top) hollow++;
                    if (k == BlockKind.AMETHYST) amethyst++;
                    if (k == BlockKind.BUDDING_AMETHYST) budding++;
                    if (!geodeBlock(k) && !(k == BlockKind.AIR && y <= top)) continue;
                    // the shell stays inside the flow, under a block of its rock
                    assertTrue(y > FLOOR && y < top, "inside the flow: " + x + "," + y + "," + z + " " + k);
                    assertEquals(BlockKind.BASALT, rig.world.kind(x, top, z), "covered");
                }
        assertTrue(amethyst > 0 && hollow > 0, amethyst + " amethyst, " + hollow + " hollow");
        assertTrue(budding < amethyst, budding + " budding of " + (amethyst + budding) + " lining blocks");
    }

    @Test
    void thinOrFelsicFlowsGetNone() {
        Rig thin = new Rig(true).flow(4, 50);
        assertEquals(0, thin.geodes().booked, "4 m: under the 5 m minimum");
        thin = new Rig(true);
        thin.minFlowM = 3;
        thin.flow(4, 50);
        assertEquals(0, thin.geodes().booked, "4 blocks hold no shell with a block over it in the flow's upper half");
        Rig felsic = new Rig(true).flow(8, 70);
        assertEquals(0, felsic.geodes().booked, "rhyolite: no geodes");
        Rig andesite = new Rig(true).flow(8, 58);
        assertTrue(andesite.geodes().booked > 0, "andesite: geodes");
    }

    @Test
    void geodesAreDeterministic() {
        Rig a = new Rig(true).flow(9, 50), b = new Rig(true).flow(9, 50);
        a.runTo(LATE);
        b.runTo(LATE);
        assertTrue(a.geodes().written > 0);
        assertArrayEquals(blocks(a.world, FLOOR + 9), blocks(b.world, FLOOR + 9));
    }

    @Test
    void unloadedChunksCatchUpWhenTheyLoad() {
        Rig loaded = new Rig(true).flow(8, 50);
        loaded.runTo(LATE);
        Rig later = new Rig(true).flow(8, 50);
        int c0 = (-HALF - 4) >> 4, c1 = (HALF + 4) >> 4;
        for (int cx = c0; cx <= c1; cx++) for (int cz = c0; cz <= c1; cz++) later.world.unloadChunk(cx, cz);
        later.runTo(LATE);
        assertEquals(0, count(later.world, FLOOR + 8), "nothing written while unloaded");
        assertTrue(later.geodes().pending() > 0, "the geodes wait");
        for (int cx = c0; cx <= c1; cx++)
            for (int cz = c0; cz <= c1; cz++) {
                later.world.loadChunk(cx, cz);
                later.ledger.columnLoaded(cx, cz);
            }
        later.runTo(LATE);
        assertEquals(0, later.geodes().pending());
        assertArrayEquals(blocks(loaded.world, FLOOR + 8), blocks(later.world, FLOOR + 8), "the same blocks as always loaded");
    }

    @Test
    void pendingGeodesOutliveASaveAndReload(@TempDir Path dir) throws IOException {
        Rig memory = new Rig(true).flow(8, 50);
        memory.runTo(LATE);
        TestWorld world = ground();
        StoreIo io = StoreIo.inline((level, message) -> {});
        long booked;
        try (WorldStore store = WorldStore.open(dir, io)) {
            Rig rig = new Rig(world, store, true, true).flow(8, 50);
            rig.runTo(1000);
            booked = rig.geodes().pending();
            assertTrue(booked > 0);
            store.save();
        }
        try (WorldStore store = WorldStore.open(dir, io)) {
            Rig rig = new Rig(world, store, true, true);
            rig.clock = 1000;
            rig.tick();
            assertEquals(booked, rig.geodes().pending(), "read back and waiting");
            rig.runTo(LATE);
            assertEquals(0, rig.geodes().pending());
            assertArrayEquals(blocks(memory.world, FLOOR + 8), blocks(world, FLOOR + 8), "the same blocks as without the restart");
        }
    }
}
