package me.alex4386.typhon.core.express;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.field.IgneousRock;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.plumbing.CavityFlow;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.Dike;
import me.alex4386.typhon.core.plumbing.MagmaBudget;
import me.alex4386.typhon.core.plumbing.MagmaCells;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.plumbing.Reservoir;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.testing.TestWorld;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/** What the magma of a world looks like in its blocks, and what the blocks do to the magma. */
class BlockExpressionTest {
    static final Magma BASALT = ExpressRig.BASALT;
    /** The body of most tests: 16 × 8 × 16 blocks of full cells, in one layer of sections. */
    static final int X0 = -8, X1 = 7, Y0 = 16, Y1 = 23, Z0 = -8, Z1 = 7;

    @TempDir
    Path dir;

    private static void body(ExpressRig rig) {
        rig.magma(X0, Y0, Z0, X1, Y1, Z1, 1, BASALT);
    }

    /** Blocks of one cell that are of a kind. */
    private static int inCell(ExpressRig rig, int x, int y, int z, BlockKind kind) {
        int cx = x & -rig.size, cz = z & -rig.size;
        return rig.count(cx, y, cz, cx + rig.size - 1, y, cz + rig.size - 1, kind);
    }

    @Test
    void aBodyIsLavaInsideAndMagmaBlocksAtItsMarginAndEveryCellShowsItsVolume() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            body(rig);
            rig.magma(8, Y0, Z0, 11, Y1, Z1, 0.25, BASALT);    // a wall that has begun to melt
            rig.magma(-12, Y0, Z0, -9, Y1, Z1, 0.75, BASALT);  // mostly magma
            rig.settle();
            assertNotNull(rig.reservoir(), "the cells are a reservoir");
            int lava = 0, crust = 0, cells = 0;
            for (int y = Y0; y <= Y1; y++) {
                for (int z = Z0; z <= Z1; z += rig.size) {
                    for (int x = -12; x <= 11; x += rig.size) {
                        MagmaCells.Section sec = rig.cells().sectionAt(x, y, z);
                        int i = rig.grid.cell(x, y, z);
                        int want = Math.round(sec.m[i] * rig.bpc);
                        int l = inCell(rig, x, y, z, BlockKind.LAVA), c = inCell(rig, x, y, z, BlockKind.MOLTEN_CRUST);
                        assertEquals(want, l + c, "blocks of the cell at " + x + ", " + y + ", " + z + " with m = " + sec.m[i]);
                        assertTrue(sec.member(i) ? c == 0 : l == 0, "lava where the cell is of the reservoir, magma blocks where it is not");
                        lava += l;
                        crust += c;
                        cells++;
                    }
                }
            }
            assertEquals(16 * 8 * 16, lava, "the full cells: the reservoir");
            assertEquals(12 * 32, rig.count(-12, Y0, Z0, -9, Y1, Z1, BlockKind.MOLTEN_CRUST), "three quarters of each cell of the west wall");
            // a quarter of magma in cold rock froze where it was put: written once as the rock it is, and let go.
            // It never belonged to a body: as small as its cell, it chilled fine-grained. Where the live body beside
            // it heats a block through to the aureole grade, that basalt is hornfels
            assertEquals(4 * 32, rig.count(8, Y0, Z0, 11, Y1, Z1, BlockKind.BASALT) + rig.count(8, Y0, Z0, 11, Y1, Z1, BlockKind.HORNFELS));
            assertTrue(rig.count(8, Y0, Z0, 11, Y1, Z1, BlockKind.BASALT) > 0);
            assertFalse(rig.express().shown(9, 20, 0));
            assertEquals(lava + crust, rig.count(-40, -64, -40, 39, 100, 39, BlockKind.LAVA) + rig.count(-40, -64, -40, 39, 100, 39, BlockKind.MOLTEN_CRUST),
                    "nothing is drawn outside the cells");
            // the drawn blocks stand for the volume the cells hold, to the half block per cell that rounding takes
            double blockM3 = rig.grid.blockVolumeM3(Y0);
            assertEquals(rig.cells().volumeM3(), (lava + crust) * blockM3, cells * blockM3 / 2);

            // held: exactly the lava
            for (int y = Y0 - 1; y <= Y1 + 1; y++)
                for (int z = Z0 - 1; z <= Z1 + 1; z++)
                    for (int x = -13; x <= 12; x++)
                        assertEquals(rig.world.kind(x, y, z) == BlockKind.LAVA, rig.runtime.view().holds(x, y, z), x + ", " + y + ", " + z);
            assertEquals(lava, rig.held(-40, 0, -40, 39, 40, 39));

            // the wall rock beside the new magma is contact rock, and nothing of the body is
            int contacts = 0;
            for (int[] a : rig.world.alterations) {
                if (!AlterationTable.contact(Alteration.of(a[3]))) continue;
                contacts++;
                assertEquals(0, rig.cells().m(a[0], a[1], a[2]), "only wall rock is altered");
            }
            assertTrue(contacts > 0);
            // nothing more is written once the world shows the cells
            long written = rig.runtime.writes.written();
            rig.tick(20);
            assertEquals(written, rig.runtime.writes.written(), "a quiet body costs no writes");
            assertEquals(0, rig.express().stats().activeCells());
        }
    }

    @Test
    void frozenMagmaIsWrittenOnceAsPlutonicRockAndTheHeatedWallIsBakedOnce() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            body(rig);
            rig.settle();
            assertEquals(2048, rig.count(X0, Y0, Z0, X1, Y1, Z1, BlockKind.LAVA));
            rig.volcano.plumbing.freeze();
            rig.settle();
            assertEquals(0, rig.count(-20, 0, -20, 19, 40, 19, BlockKind.LAVA) + rig.count(-20, 0, -20, 19, 40, 19, BlockKind.MOLTEN_CRUST));
            assertEquals(2048, rig.count(X0, Y0, Z0, X1, Y1, Z1, BlockKind.GABBRO), "basalt that froze at depth is gabbro");
            assertEquals(0, rig.held(-20, 0, -20, 19, 40, 19), "rock is the world's: nothing is held");
            assertFalse(rig.express().shown(0, 20, 0));
            // the rock is released: a player may do with it what he likes, and the simulation does not write it back
            long written = rig.runtime.writes.written(BlockWriter.MAGMA);
            rig.set(0, 20, 0, BlockKind.AIR);
            rig.set(1, 20, 0, BlockKind.SOIL);
            rig.tick(20);
            assertEquals(BlockKind.AIR, rig.world.kind(0, 20, 0));
            assertEquals(BlockKind.SOIL, rig.world.kind(1, 20, 0));
            assertEquals(written, rig.runtime.writes.written(BlockWriter.MAGMA));
            assertEquals(0, rig.express().blocksGone);

            // rock that passes the aureole grade is baked, cell by cell, once
            int before = rig.world.altered(Alteration.BAKE.ordinal());
            rig.runtime.heat.addJ(24, 40, 24, 4e13);
            rig.tick(20);
            assertTrue(rig.runtime.heat.peakC(24, 40, 24) >= HeatField.AUREOLE_C);
            int baked = rig.world.altered(Alteration.BAKE.ordinal()) - before;
            assertTrue(baked >= rig.bpc && baked % rig.bpc == 0, baked + " blocks baked");
            Set<Long> once = new HashSet<>();
            for (int[] a : rig.world.alterations) {
                if (a[3] != Alteration.BAKE.ordinal()) continue;
                assertTrue(rig.runtime.heat.peakC(a[0], a[1], a[2]) >= HeatField.AUREOLE_C, "only where it was hot");
                assertTrue(once.add(CavityFlow.pack(a[0], a[1], a[2])), "each block once");
            }
            rig.tick(20);
            assertEquals(once.size(), rig.world.altered(Alteration.BAKE.ordinal()));
        }
    }

    @Test
    void oreMeltsLikeTheRockAroundItAndIsNotBroughtBackWhenTheBodyFreezes() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            for (int i = 0; i < 6; i++) rig.world.set(X0 + 2 * i, Y0 + i, Z0 + i, BlockKind.ORE);
            rig.world.set(0, 20, 0, BlockKind.OTHER); // somebody's chest
            body(rig);
            rig.settle();
            assertEquals(0, rig.count(X0, Y0, Z0, X1, Y1, Z1, BlockKind.ORE));
            assertEquals(BlockKind.OTHER, rig.world.kind(0, 20, 0), "what is not natural ground is never replaced");
            assertEquals(2048 - 1, rig.count(X0, Y0, Z0, X1, Y1, Z1, BlockKind.LAVA));
            rig.volcano.plumbing.freeze();
            rig.settle();
            assertEquals(0, rig.count(-20, 0, -20, 19, 40, 19, BlockKind.ORE), "the pluton does not give the ore back");
            assertEquals(2048 - 1, rig.count(X0, Y0, Z0, X1, Y1, Z1, BlockKind.GABBRO));
        }
    }

    /** Every ore block in a box, by kind. */
    private static int ores(ExpressRig rig, BlockKind kind) {
        return rig.count(-20, 0, -20, 19, 40, 19, kind);
    }

    /**
     * The floor masses of a body that froze are booked to ore.cells and written in its floor cells,
     * always (reward.ores is off): massive ore where the phase fills whole blocks, the rest at a grade,
     * each as the variant of the rock the body froze to. Gabbro is a dark host, so the ore is the
     * deepslate variant although the wall was stone.
     */
    @Test
    void theFloorMassesOfAFrozenBodyAreWrittenAsOreInItsFloor() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            assertFalse(rig.volcano.plumbing.settings().enabled(Settings.REWARD_ORES));
            body(rig);
            rig.settle();
            Reservoir r = rig.reservoir();
            double v = rig.grid.blockVolumeM3(Y0);
            r.sulfide.massKg = 2.5 * OreTable.SULFIDE_KG_PER_M3 * v;
            r.sulfide.feKg = 0.6 * r.sulfide.massKg;
            r.sulfide.sKg = 0.36 * r.sulfide.massKg;
            r.sulfide.niKg = 0.05 * r.sulfide.massKg;
            r.sulfide.cuKg = 0.03 * r.sulfide.massKg;
            r.oxide.massKg = 0.9 * OreTable.MAGNETITE_KG_PER_M3 * v;
            r.oxide.feKg = 0.7 * r.oxide.massKg;
            r.oxide.crKg = 0.002 * r.oxide.massKg;
            int[] want = OreTable.blocks(r.sulfide, r.oxide, v, me.alex4386.typhon.core.field.RockTable.density(BlockKind.GABBRO));
            int total = 0;
            for (int b : want) total += b;
            assertTrue(want[OreTable.Mineral.SULFIDE.ordinal()] > 0 && want[OreTable.Mineral.COPPER.ordinal()] > 0
                    && want[OreTable.Mineral.MAGNETITE.ordinal()] > 0, "a case with every kind: " + java.util.Arrays.toString(want));
            double crKg = r.oxide.crKg;
            rig.volcano.plumbing.freeze();
            rig.settle();
            assertEquals(want[OreTable.Mineral.MASSIVE_SULFIDE.ordinal()] + want[OreTable.Mineral.MASSIVE_OXIDE.ordinal()], ores(rig, BlockKind.MASSIVE_ORE));
            assertEquals(want[OreTable.Mineral.SULFIDE.ordinal()], ores(rig, BlockKind.DEEPSLATE_SULFIDE_ORE));
            assertEquals(want[OreTable.Mineral.COPPER.ordinal()], ores(rig, BlockKind.DEEPSLATE_COPPER_ORE));
            assertEquals(want[OreTable.Mineral.MAGNETITE.ordinal()], ores(rig, BlockKind.DEEPSLATE_MAGNETITE_ORE));
            for (BlockKind light : new BlockKind[] {BlockKind.SULFIDE_ORE, BlockKind.COPPER_ORE, BlockKind.MAGNETITE_ORE})
                assertEquals(0, ores(rig, light), "no light variant in gabbro");
            assertEquals(2048 - total, rig.count(X0, Y0, Z0, X1, Y1, Z1, BlockKind.GABBRO), "the ore stands in place of the pluton's rock");
            // at the floor, iron at the base before copper
            assertEquals(total, rig.count(X0, Y0, Z0, X1, Y0, Z1, BlockKind.MASSIVE_ORE) + rig.count(X0, Y0, Z0, X1, Y0, Z1, BlockKind.DEEPSLATE_SULFIDE_ORE)
                    + rig.count(X0, Y0, Z0, X1, Y0, Z1, BlockKind.DEEPSLATE_COPPER_ORE) + rig.count(X0, Y0, Z0, X1, Y0, Z1, BlockKind.DEEPSLATE_MAGNETITE_ORE),
                    "all of it on the floor level, which has room for it");
            // the ledger: every planned block written, and the chromium booked with the oxide
            int planned = 0, written = 0;
            double booked = 0;
            for (MagmaCells.Section sec : rig.cells().sections()) {
                if (sec.ore == null) continue;
                for (var cell : sec.ore.values()) {
                    for (int m = 0; m < want.length; m++) {
                        planned += cell.planned[m];
                        written += cell.written[m];
                    }
                    booked += cell.oxide.crKg;
                }
            }
            assertEquals(total, planned);
            assertEquals(total, written);
            assertEquals(crKg, booked, 1e-6 * crKg, "chromite's Cr is booked with the oxide");
            // nothing more once written
            long before = rig.runtime.writes.written(BlockWriter.MAGMA);
            rig.tick(20);
            assertEquals(before, rig.runtime.writes.written(BlockWriter.MAGMA));
        }
    }

    /** A felsic body freezes to light rock: its ore is the stone variant. */
    @Test
    void oreInALightBodyIsTheStoneVariant() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            rig.magma(X0, Y0, Z0, X1, Y1, Z1, 1, new Magma(70, 950, 3, 0));
            rig.settle();
            Reservoir r = rig.reservoir();
            assertNotNull(r);
            double v = rig.grid.blockVolumeM3(Y0);
            r.sulfide.massKg = 0.5 * OreTable.SULFIDE_KG_PER_M3 * v;
            r.sulfide.feKg = 0.6 * r.sulfide.massKg;
            r.sulfide.cuKg = 0.05 * r.sulfide.massKg;
            rig.volcano.plumbing.freeze();
            rig.settle();
            assertTrue(ores(rig, BlockKind.COPPER_ORE) > 0, "copper ore in the stone family");
            assertEquals(0, ores(rig, BlockKind.DEEPSLATE_COPPER_ORE));
            assertEquals(0, ores(rig, BlockKind.MASSIVE_ORE), "half a block of sulfide is not massive");
        }
    }

    @Test
    void theWriteBudgetIsSharedAndLavaAndMagmaEachGetTheirShare() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            assertTrue(rig.runtime.settings.set(Settings.WORLD_BLOCK_WRITES, 100).applied());
            LavaConfig config = new LavaConfig();
            config.maxCellUpdatesPerStep = config.maxBlocksPerStep = Integer.MAX_VALUE;
            LavaField field = rig.volcano.lava("main", config, 0, 0);
            field.source(0, 0, 20_000, BASALT);
            rig.tick(30); // the flow is running and asks for more blocks than there are
            rig.magma(-16, Y0, -16, 15, Y1, 15, 1, BASALT);
            int both = 0, lavaShare = 0, magmaShare = 0;
            for (int t = 0; t < 60; t++) {
                rig.runtime.tick(1, ExpressRig.NO_LIMIT);
                BlockWriter w = rig.runtime.writes;
                assertTrue(w.queuedThisTick() <= 100, "one budget per tick: " + w.queuedThisTick());
                int lava = w.queuedThisTick(BlockWriter.LAVA), magma = w.queuedThisTick(BlockWriter.MAGMA);
                if (lava > 0 && magma > 0) both++;
                if (t >= 2 && lava >= 40) lavaShare++;
                if (t >= 2 && magma >= 20) magmaShare++;
                rig.runtime.serveAll();
            }
            assertTrue(both > 20, "lava and magma were written in the same ticks: " + both);
            assertTrue(magmaShare > 20, "magma had its quarter beside a flow that wants everything: " + magmaShare + " ticks");
            assertTrue(lavaShare > 20, "lava had its half beside a body that wants everything: " + lavaShare + " ticks");
        }
    }

    @Test
    void nothingIsWrittenOrHeldInSectionsThatAreNotLoadedAndTheyCatchUpWhenTheyAre() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            rig.world.unload(-1, 1, -1);
            rig.world.unload(-1, 1, 0);
            body(rig);
            rig.settle();
            assertEquals(1024, rig.count(0, Y0, Z0, X1, Y1, Z1, BlockKind.LAVA), "the loaded half");
            assertEquals(0, rig.count(X0, Y0, Z0, -1, Y1, Z1, BlockKind.LAVA));
            assertEquals(0, rig.held(X0, Y0, Z0, -1, Y1, Z1), "nothing is held where nothing is loaded");
            MagmaCells.Section sec = rig.cells().sectionAt(-4, 20, -4);
            assertTrue(sec.shown == null && sec.m[rig.grid.cell(-4, 20, -4)] == 1, "the simulation holds the magma, expression nothing");
            assertEquals(2, rig.express().stats().cellsAwaitingLoad());
            long written = rig.runtime.writes.written();
            rig.tick(20);
            assertEquals(written, rig.runtime.writes.written(), "waiting costs nothing");

            rig.world.load(-1, 1, -1);
            rig.world.load(-1, 1, 0);
            rig.runtime.chunkLoaded(-1, -1);
            rig.runtime.chunkLoaded(-1, 0);
            rig.settle();
            assertEquals(2048, rig.count(X0, Y0, Z0, X1, Y1, Z1, BlockKind.LAVA), "caught up when observed");
            assertEquals(2048, rig.held(X0, Y0, Z0, X1, Y1, Z1));

            // unloaded again: closed, and what happens to the magma meanwhile is drawn at the next load
            rig.world.unload(-1, 1, -1);
            rig.runtime.chunkUnloaded(-1, -1);
            rig.magma(X0, Y1 + 1, Z0, -1, Y1 + 1, -1, 1, BASALT);
            rig.settle();
            assertEquals(0, rig.count(X0, Y1 + 1, Z0, -1, Y1 + 1, -1, BlockKind.LAVA));
            rig.world.load(-1, 1, -1);
            rig.runtime.chunkLoaded(-1, -1);
            rig.settle();
            assertEquals(64, rig.count(X0, Y1 + 1, Z0, -1, Y1 + 1, -1, BlockKind.LAVA));
        }
    }

    @Test
    void aMinedBlockTakesItsMagmaAndHeatAndWaterBesideLavaIsBoiledOff() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            assertTrue(rig.runtime.settings.set(Settings.EFFECTS_BREACH, 0).applied());
            body(rig);
            rig.settle();
            Plumbing p = rig.volcano.plumbing;
            double blockM3 = rig.grid.blockVolumeM3(20), heatBefore = rig.runtime.heat.energyJ(), volumeBefore = rig.cells().volumeM3();
            rig.set(0, 20, 0, BlockKind.AIR);  // a bucket
            rig.set(5, 22, 5, BlockKind.ROCK); // a block set into the lava
            rig.tick(6);
            assertEquals(2, rig.express().blocksGone);
            assertEquals(15f / 16, rig.cells().m(0, 20, 0), 1e-6, "the cell lost a block's share");
            assertEquals(15f / 16, rig.cells().m(5, 22, 5), 1e-6);
            assertEquals(volumeBefore - 2 * blockM3, rig.cells().volumeM3(), blockM3 * 1e-4);
            assertEquals(2 * blockM3, p.budget().get(MagmaBudget.REMOVED, MagmaBudget.VOLUME), blockM3 * 1e-4, "booked as removed");
            assertTrue(rig.express().removedJ > 0 && rig.runtime.heat.energyJ() < heatBefore, "the heat left with it");
            assertEquals(BlockKind.AIR, rig.world.kind(0, 20, 0), "the block is the player's");
            assertEquals(BlockKind.ROCK, rig.world.kind(5, 22, 5));
            assertFalse(rig.runtime.view().holds(0, 20, 0));
            assertEquals(2046, rig.count(X0, Y0, Z0, X1, Y1, Z1, BlockKind.LAVA), "each cell shows the fifteen blocks it still holds");

            // water set against the lava is consumed as steam, at the cost of its heat of vaporisation
            double before = rig.runtime.heat.temperatureC(4, 23, 4);
            rig.set(4, 24, 4, BlockKind.WATER);
            rig.tick(6);
            assertEquals(BlockKind.AIR, rig.world.kind(4, 24, 4));
            assertEquals(1, rig.express().waterBoiled);
            assertEquals(1, rig.express().steam.size());
            assertEquals(CavityFlow.pack(4, 24, 4), rig.express().steam.getLong(0));
            double expected = 1000 * blockM3 * (4186 * (100 - rig.runtime.heat.backgroundC(4, 23, 4)) + 2.26e6);
            assertEquals(expected, rig.express().boiledJ, expected * 1e-9);
            assertTrue(rig.runtime.heat.temperatureC(4, 23, 4) < before, "the lava's cell paid for it");
            assertEquals(2046, rig.count(X0, Y0, Z0, X1, Y1, Z1, BlockKind.LAVA), "with the breach off the lava stays where it is");
        }
    }

    @Test
    void aBodyThatIsDugIntoFillsTheCavityAndLosesWhatItGives() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            body(rig);
            rig.settle();
            Reservoir r = rig.reservoir();
            Plumbing p = rig.volcano.plumbing;
            double held = p.heldM3(), before = r.volumeM3 + r.excessM3, blockM3 = rig.grid.blockVolumeM3(18);
            for (int x = 8; x <= 14; x++) rig.set(x, 18, 0, BlockKind.AIR); // a tunnel that ends at the body
            rig.set(14, 17, 0, BlockKind.AIR);                             // with a pit at its end
            rig.settle();
            for (int x = 8; x <= 14; x++) assertEquals(BlockKind.LAVA, rig.world.kind(x, 18, 0), "the tunnel at x = " + x);
            assertEquals(BlockKind.LAVA, rig.world.kind(14, 17, 0));
            assertEquals(1, p.flows().size());
            CavityFlow flow = p.flows().get(0);
            assertEquals(8, flow.blocks.size());
            r = rig.reservoir();
            assertEquals(8 * blockM3, before - (r.volumeM3 + r.excessM3), blockM3 * 1e-3, "the body gave what the cavity took");
            assertEquals(held, p.heldM3(), held * 1e-9, "volume is moved, not made");
            assertTrue(rig.runtime.view().holds(12, 18, 0), "it is the simulation's lava: it does not run by vanilla's rules");
            // the body's roof came down by what left it: as many blocks of lava as before
            assertEquals(2048, rig.count(-40, -64, -40, 39, 100, 39, BlockKind.LAVA), "blocks are moved, not made");
            assertEquals(2040, rig.count(X0, Y0, Z0, X1, Y1, Z1, BlockKind.LAVA));

            // mined out again: the flow, not the body's cells, is debited
            double flowBefore = flow.volumeM3;
            rig.runtime.settings.set(Settings.EFFECTS_BREACH, 0);
            rig.set(14, 17, 0, BlockKind.ROCK);
            rig.tick(6);
            assertEquals(flowBefore - blockM3, flow.volumeM3, blockM3 * 1e-3);
            assertEquals(7, flow.blocks.size());
        }
    }

    @Test
    void aLockedBodyDoesNotFlowAndNeitherDoesAnyWithTheBreachOff() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            // crystal-rich: above the lock-up fraction it is a mush that holds its shape
            rig.magma(X0, Y0, Z0, X1, Y1, Z1, 1, new Magma(50, 1050, 0.5, 0.7));
            rig.settle();
            for (int x = 8; x <= 12; x++) rig.set(x, 18, 0, BlockKind.AIR);
            rig.settle();
            for (int x = 8; x <= 12; x++) assertEquals(BlockKind.AIR, rig.world.kind(x, 18, 0));
            assertTrue(rig.volcano.plumbing.flows().isEmpty());
        }
        try (ExpressRig rig = new ExpressRig()) {
            rig.runtime.settings.set(Settings.EFFECTS_BREACH, 0);
            body(rig);
            rig.settle();
            for (int x = 8; x <= 12; x++) rig.set(x, 18, 0, BlockKind.AIR);
            rig.settle();
            for (int x = 8; x <= 12; x++) assertEquals(BlockKind.AIR, rig.world.kind(x, 18, 0));
            assertEquals(0, rig.express().wallChecks, "and no wall is checked");
        }
    }

    @Test
    void aBlockDugJustAfterTheBreachIsTurnedOnIsChecked() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            rig.runtime.settings.set(Settings.EFFECTS_BREACH, 0);
            body(rig);
            rig.settle();
            // dug before the engine steps again (as in a save in pieces, when it does not step): the setting is read when it counts
            rig.runtime.settings.set(Settings.EFFECTS_BREACH, 1);
            rig.set(X1 + 2, 18, 0, BlockKind.AIR);
            rig.settle();
            assertEquals(1, rig.express().wallChecks, "the block that was dug is checked");
        }
    }

    @Test
    void aBlockDugBesideAnySectionOfTheBodyIsChecked() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            // two sections wide: whichever is drawn first, the section beyond each end is beside the body
            rig.magma(0, Y0, 0, 31, Y1, 7, 1, BASALT);
            rig.settle();
            rig.set(-1, 18, 4, BlockKind.AIR);
            rig.set(32, 18, 4, BlockKind.AIR);
            rig.settle();
            assertEquals(2, rig.express().wallChecks, "both blocks that were dug are checked");
            assertEquals(BlockKind.LAVA, rig.world.kind(-1, 18, 4), "the west one is a breach");
            assertEquals(BlockKind.LAVA, rig.world.kind(32, 18, 4), "the east one is a breach");
        }
    }

    /** The analytic answer for a septum of {@code blocks} blocks east of the body, behind a cavity one block wide. */
    private static boolean fails(ExpressRig rig, int blocks, int y) {
        double[] feed = new double[5];
        Reservoir r = rig.reservoir();
        assertTrue(rig.volcano.plumbing.feedState(CavityFlow.RESERVOIR, r.id, feed));
        double pressure = Breach.drivingPressurePa(feed[Plumbing.FEED_PRESSURE], feed[Plumbing.FEED_ELEVATION], feed[Plumbing.FEED_DENSITY],
                rig.grid.scale.elevationM(y + 0.5));
        double strength = me.alex4386.typhon.core.field.RockTable.intactTensileStrengthPa(BlockKind.ROCK);
        if (rig.runtime.heat.peakC(X1 + blocks, y, 0) >= HeatField.AUREOLE_C) strength *= Breach.HOT_ROCK_STRENGTH;
        double radius = 0.5 * rig.grid.scale.horizontalMetresPerBlock(), thickness = blocks * rig.grid.scale.horizontalMetresPerBlock();
        double failure = Breach.failurePressurePa(strength, radius, thickness);
        assertEquals(strength, Breach.plateStressPa(failure, radius, thickness), strength * 1e-12, "the two laws are each other's inverse");
        return pressure > failure;
    }

    @Test
    void aThinWallHoldsBelowTheAnalyticPressureAndFailsAboveIt() throws IOException {
        boolean held = false, failed = false;
        for (int blocks = 1; blocks <= 3; blocks++) {
            for (double hold : new double[] {0, 4e7}) {
                try (ExpressRig rig = new ExpressRig()) {
                    body(rig);
                    rig.settle();
                    if (hold > 0) assertTrue(rig.volcano.plumbing.holdPressure(rig.reservoir().id, hold));
                    rig.tick(2);
                    rig.set(30, 90, 30, BlockKind.AIR); // far from any magma
                    rig.tick(3);
                    assertEquals(0, rig.express().wallChecks, "a change away from the body costs one lookup and no check");

                    boolean expected = fails(rig, blocks, 18);
                    int cavity = X1 + 1 + blocks;
                    rig.set(cavity, 18, 0, BlockKind.AIR);
                    rig.settle();
                    assertEquals(1, rig.express().wallChecks, "one check for the one block that was dug");
                    String what = blocks + " block(s) of wall, hold " + hold;
                    assertEquals(expected ? 1 : 0, rig.express().wallsBroken, what);
                    for (int x = X1 + 1; x <= cavity; x++)
                        assertEquals(expected ? BlockKind.LAVA : x == cavity ? BlockKind.AIR : BlockKind.ROCK, rig.world.kind(x, 18, 0), what + ", x = " + x);
                    held |= !expected;
                    failed |= expected;
                }
            }
        }
        assertTrue(held && failed, "the cases cover both sides of the limit");
    }

    @Test
    void aShaftFromTheBodyToTheSkyIsAFlankBreakout() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            body(rig);
            rig.runtime.service.requestSurface(0, 0);
            rig.settle();
            assertTrue(rig.runtime.surface.observed(3, 3));
            Plumbing p = rig.volcano.plumbing;
            // a breakout opens a conduit by itself only in dynamics mode
            rig.volcano.mode(me.alex4386.typhon.core.plumbing.ControlMode.DYNAMICS);
            rig.volcano.settings.set(me.alex4386.typhon.core.settings.Settings.PLUMBING_SUPPLY, 0.0);
            assertTrue(p.holdPressure(rig.reservoir().id, 2e7));
            for (int y = 100; y > Y1; y--) rig.set(3, y, 3, BlockKind.AIR);
            for (int i = 0; i < 200 && rig.express().breakouts == 0; i++) rig.tick(1);
            assertEquals(1, rig.express().breakouts);
            ConduitState flank = p.conduit("flank-1");
            assertNotNull(flank, "a conduit where the lava came out");
            assertEquals(3, flank.ventX);
            assertEquals(3, flank.ventZ);
            assertEquals(rig.reservoir().id, flank.feedId);
            for (int y = Y1 + 1; y <= 99; y++) assertEquals(BlockKind.LAVA, rig.world.kind(3, y, 3), "the shaft at y = " + y);
            rig.tick(20);
            assertEquals(1, rig.express().breakouts, "one breakout for one shaft");
        }
    }

    /** The drawn blocks in a box, as packed positions. */
    private static Set<Long> drawn(ExpressRig rig, int x0, int y0, int z0, int x1, int y1, int z1) {
        Set<Long> out = new HashSet<>();
        for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
            BlockKind kind = rig.world.kind(x, y, z);
            if (kind != BlockKind.LAVA && kind != BlockKind.MOLTEN_CRUST) continue;
            assertTrue(rig.express().shown(x, y, z));
            out.add(CavityFlow.pack(x, y, z));
        }
        return out;
    }

    /** Whether the blocks are one body: each reaches each through faces, edges or corners. */
    private static boolean connected(Set<Long> blocks) {
        if (blocks.isEmpty()) return false;
        Set<Long> seen = new HashSet<>();
        ArrayDeque<Long> open = new ArrayDeque<>();
        long first = blocks.iterator().next();
        seen.add(first);
        open.add(first);
        while (!open.isEmpty()) {
            long b = open.poll();
            int x = CavityFlow.x(b), y = CavityFlow.y(b), z = CavityFlow.z(b);
            for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                long n = CavityFlow.pack(x + dx, y + dy, z + dz);
                if (blocks.contains(n) && seen.add(n)) open.add(n);
            }
        }
        return seen.size() == blocks.size();
    }

    @Test
    void aDikeAMetreThickIsDrawnAsOneContinuousSheetAndMiningItNeverTakesMoreThanItHolds() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            rig.runtime.settings.set(Settings.EFFECTS_BREACH, 0);
            Plumbing p = rig.volcano.plumbing;
            p.intrude(Plumbing.Intrusion.DIKE, 4e5, 1500);
            Dike dike = p.dikes().get(0);
            double thickness = Math.max(dike.openingM, dike.thicknessM());
            // thinner than scale.sheetDisplayThickness: simulated, and not drawn
            assertTrue(rig.volcano.set(Settings.SCALE_SHEET_DISPLAY_THICKNESS, thickness * 4).applied());
            rig.tick(3);
            assertTrue(drawn(rig, -40, -64, -40, 39, 100, 39).isEmpty(), "a dike of " + thickness + " m is under the display thickness");
            // from the display thickness on it is a sheet of blocks, one block thick, without a gap
            assertTrue(thickness >= 0.5 && thickness < 3, "about a metre: " + thickness);
            assertTrue(rig.volcano.set(Settings.SCALE_SHEET_DISPLAY_THICKNESS, Math.min(1, thickness / 2)).applied());
            rig.settle();
            assertTrue(p.dikes().contains(dike) && dike.volumeM3 > 0, "the dike is still there");
            Set<Long> blocks = drawn(rig, -40, -64, -40, 39, 100, 39);
            assertFalse(blocks.isEmpty(), "a dike of " + thickness + " m is drawn");
            assertTrue(connected(blocks), blocks.size() + " blocks in one sheet");
            int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
            for (long b : blocks) {
                low = Math.min(low, CavityFlow.y(b));
                high = Math.max(high, CavityFlow.y(b));
            }
            assertTrue(high > low, "a blade, not a dot: Y " + low + " to " + high);
            for (int y = low; y <= high; y++) {
                int level = y;
                assertTrue(blocks.stream().anyMatch(b -> CavityFlow.y(b) == level), "no gap at y = " + y);
            }
            rig.tick(1);
            assertEquals(rig.count(-40, -64, -40, 39, 100, 39, BlockKind.LAVA), rig.held(-40, -64, -40, 39, 100, 39), "held: its lava");

            // every display block stands for far less than a block of magma: mining them all cannot take more than there is
            double had = dike.volumeM3;
            for (int round = 0; round < 6; round++) {
                for (long b : drawn(rig, -40, -64, -40, 39, 100, 39)) rig.set(CavityFlow.x(b), CavityFlow.y(b), CavityFlow.z(b), BlockKind.AIR);
                rig.tick(6);
                assertTrue(dike.volumeM3 >= 0 && dike.enthalpyJ >= 0, "the sheet holds " + dike.volumeM3 + " m³");
            }
            double removed = p.budget().get(MagmaBudget.REMOVED, MagmaBudget.VOLUME);
            assertTrue(removed > 0 && removed <= had * (1 + 1e-9), removed + " m³ removed of " + had);
        }
    }

    @Test
    void aFrozenDikeIsTheRockOfItsOwnSilicaAndThickness() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            rig.runtime.settings.set(Settings.EFFECTS_BREACH, 0);
            Plumbing p = rig.volcano.plumbing;
            p.intrude(Plumbing.Intrusion.DIKE, 4e5, 1500);
            Dike dike = p.dikes().get(0);
            assertTrue(rig.volcano.set(Settings.SCALE_SHEET_DISPLAY_THICKNESS, Math.min(1, Math.max(dike.openingM, dike.thicknessM()) / 2)).applied());
            rig.settle();
            Set<Long> blocks = drawn(rig, -40, -64, -40, 39, 100, 39);
            assertFalse(blocks.isEmpty());
            // a dike about a metre thick chills fine-grained: the lava of its silica, not a fixed diorite
            BlockKind expected = IgneousRock.name(dike.composition.silicaWt(), IgneousRock.grain(dike.thicknessM() / 2));
            assertEquals(IgneousRock.Grain.FINE, IgneousRock.grain(dike.thicknessM() / 2));
            p.freeze();
            rig.settle();
            for (long b : blocks) assertEquals(expected, rig.world.kind(CavityFlow.x(b), CavityFlow.y(b), CavityFlow.z(b)));
        }
    }

    /** A frozen dike's columns grow normal to its walls (DeGraff & Aydin 1987): every block carries the horizontal axis across its strike. */
    @Test
    void aFrozenDikesColumnsStandNormalToItsWalls() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            rig.runtime.settings.set(Settings.EFFECTS_BREACH, 0);
            Plumbing p = rig.volcano.plumbing;
            p.intrude(Plumbing.Intrusion.DIKE, 4e5, 1500);
            Dike dike = p.dikes().get(0);
            assertTrue(rig.volcano.set(Settings.SCALE_SHEET_DISPLAY_THICKNESS, Math.min(1, Math.max(dike.openingM, dike.thicknessM()) / 2)).applied());
            rig.settle();
            Set<Long> blocks = drawn(rig, -40, -64, -40, 39, 100, 39);
            assertFalse(blocks.isEmpty());
            double block = rig.volcano.domain().scale.horizontalMetresPerBlock();
            double lean = Math.hypot(dike.tipX - dike.baseX, dike.tipZ - dike.baseZ) * block / (dike.tipM - dike.baseM);
            assertTrue(lean < 0.5, "a steep blade: " + lean);
            // the wall normal of a steep blade is horizontal, across the strike (cos, sin): along x where the strike runs more along z
            byte expected = Math.abs(Math.sin(dike.strikeRad)) > Math.abs(Math.cos(dike.strikeRad)) ? HostWorld.AXIS_X : HostWorld.AXIS_Z;
            assertEquals(expected, BlockExpression.sheetAxis(dike, block));
            p.freeze();
            rig.settle();
            for (long b : blocks) assertEquals(expected, rig.world.axis(CavityFlow.x(b), CavityFlow.y(b), CavityFlow.z(b)),
                    "the block at " + CavityFlow.x(b) + " " + CavityFlow.y(b) + " " + CavityFlow.z(b));
        }
    }

    /** The axis of a sheet's columns from its walls alone: strike, rise and lean. */
    @Test
    void theSheetAxisIsNormalToTheWalls() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            rig.volcano.plumbing.intrude(Plumbing.Intrusion.DIKE, 4e5, 1500);
            walls(rig.volcano.plumbing.dikes().get(0));
        }
    }

    private static void walls(Dike d) {
        d.baseX = d.baseZ = d.tipX = d.tipZ = d.lateralM = 0;
        d.baseM = -2000;
        d.tipM = -1000;
        d.strikeRad = 0; // walls are planes of z
        assertEquals(HostWorld.AXIS_Z, BlockExpression.sheetAxis(d, 10));
        d.strikeRad = Math.PI / 2; // walls are planes of x
        assertEquals(HostWorld.AXIS_X, BlockExpression.sheetAxis(d, 10));
        d.strikeRad = Math.PI / 4 - 0.01;
        assertEquals(HostWorld.AXIS_Z, BlockExpression.sheetAxis(d, 10));
        // striking along x and leaning far over in z: its walls are nearly flat, the columns nearly upright
        d.strikeRad = 0;
        d.tipZ = 1000;
        assertEquals(HostWorld.AXIS_Y, BlockExpression.sheetAxis(d, 10));
        // a sill's walls are horizontal; a conduit's columns are radial and stand upright
        assertEquals(HostWorld.AXIS_Y, BlockExpression.sheetAxis(new Object(), 10));
    }

    @Test
    void aConduitIsDrawnAsOneColumnFromItsFeedToItsVent() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            body(rig);
            rig.settle();
            Plumbing p = rig.volcano.plumbing;
            ConduitState c = p.open("main", 0, 100, 0, Plumbing.FeedChoice.RESERVOIR);
            assertNotNull(c);
            assertTrue(p.holdConduit("main", true), "kept open, whatever the pressure says");
            rig.settle();
            for (int y = Y1 + 1; y <= 100; y++) {
                BlockKind kind = rig.world.kind(0, y, 0);
                assertTrue(kind == BlockKind.LAVA || kind == BlockKind.MOLTEN_CRUST, "the conduit at y = " + y + " is " + kind);
                assertTrue(rig.express().shown(0, y, 0));
            }
            assertEquals(BlockKind.ROCK, rig.world.kind(2, 60, 0), "five metres of pipe are one block");
        }
    }

    @Test
    void theHeldBlocksAreReadWithoutTheWorldsLock() throws Exception {
        try (ExpressRig rig = new ExpressRig()) {
            body(rig);
            rig.settle();
            boolean[] seen = new boolean[2];
            synchronized (rig.runtime) { // a tick is running
                Thread listener = new Thread(() -> {
                    seen[0] = rig.runtime.view().holds(0, 20, 0);
                    seen[1] = rig.runtime.view().holds(0, 40, 0);
                });
                listener.start();
                listener.join(10_000);
                assertFalse(listener.isAlive(), "a listener does not wait for the tick");
            }
            assertTrue(seen[0] && !seen[1]);
        }
    }

    @Test
    void whatIsDrawnSurvivesASaveAndWhatChangedMeanwhileIsCaughtUp() throws IOException {
        TestWorld world = ExpressRig.rock(new TestWorld());
        world.saveDirectory = dir;
        double volume;
        try (ExpressRig rig = new ExpressRig(world)) {
            body(rig);
            rig.settle();
            assertEquals(2048, rig.count(X0, Y0, Z0, X1, Y1, Z1, BlockKind.LAVA));
            // a chunk unloads, and the magma grows under it
            world.unload(0, 1, 0);
            rig.runtime.chunkUnloaded(0, 0);
            rig.magma(0, Y1 + 1, 0, X1, Y1 + 1, Z1, 1, BASALT);
            rig.tick(5);
            volume = rig.cells().volumeM3();
            assertTrue(rig.log.isEmpty(), rig.log.toString());
        }
        world.load(0, 1, 0);
        world.set(-3, 20, -3, BlockKind.AIR); // and somebody edits the save
        int placed = world.placedBlocks;
        try (ExpressRig rig = new ExpressRig(world)) {
            assertEquals(volume, rig.cells().volumeM3(), volume * 1e-6, "the magma is in the save");
            rig.runtime.settings.set(Settings.EFFECTS_BREACH, 0);
            rig.tick(1);
            assertTrue(rig.runtime.view().holds(-5, 20, -5), "held from the first tick, before anything is read");
            rig.settle();
            assertEquals(64, rig.count(0, Y1 + 1, 0, X1, Y1 + 1, Z1, BlockKind.LAVA), "what the magma did while the chunk was away");
            assertEquals(1, rig.express().blocksGone, "and what was done to the blocks while the world was closed");
            assertEquals(15f / 16, rig.cells().m(-3, 20, -3), 1e-6);
            assertEquals(64, world.placedBlocks - placed, "nothing that was there already is written again");
            assertEquals(2047 + 64, rig.held(X0, Y0, Z0, X1, Y1 + 1, Z1));
            assertTrue(rig.log.isEmpty(), rig.log.toString());
        }
    }

    @Test
    void theLavaOfAFlowIsHeldInTheViewExactlyWhereTheLavaWorldHoldsIt() throws IOException {
        try (ExpressRig rig = new ExpressRig()) {
            LavaConfig config = new LavaConfig();
            config.maxCellUpdatesPerStep = config.maxBlocksPerStep = Integer.MAX_VALUE;
            LavaField field = rig.volcano.lava("main", config, 0, 0);
            field.source(0, 0, 40, BASALT);
            for (int t = 0; t < 200; t++) {
                rig.tick(1);
                if (t == 120) field.source(0, 0, 0, BASALT);
                if (t % 20 != 19) continue;
                rig.runtime.tick(0, ExpressRig.NO_LIMIT); // publishes what the last serve wrote
                int held = 0;
                for (int y = 99; y <= 112; y++) for (int z = -40; z < 40; z++) for (int x = -40; x < 40; x++) {
                    boolean holds = rig.runtime.lava.holds(x, y, z);
                    assertEquals(holds, rig.runtime.view().holds(x, y, z), "tick " + t + " at " + x + ", " + y + ", " + z);
                    if (holds) held++;
                }
                if (t < 120) assertTrue(held > 0);
            }
            assertNull(rig.reservoir());
        }
    }

    /** A breach far from the origin and below zero: positions keep every bit, and the lowest block sorts first. */
    @Test
    void packedBlocksKeepTheirPlaceAnywhereInTheWorldAndSortLowestFirst() {
        int[][] at = {{8905452, 25, 6233004}, {-29_999_999, -64, 29_999_999}, {29_999_999, 319, -29_999_999}, {0, 0, 0}, {-1, -1, -1}, {5, -2032, 7}, {5, 2031, 7}};
        for (int[] p : at) {
            long packed = me.alex4386.typhon.core.plumbing.CavityFlow.pack(p[0], p[1], p[2]);
            assertEquals(p[0], me.alex4386.typhon.core.plumbing.CavityFlow.x(packed));
            assertEquals(p[1], me.alex4386.typhon.core.plumbing.CavityFlow.y(packed));
            assertEquals(p[2], me.alex4386.typhon.core.plumbing.CavityFlow.z(packed));
        }
        assertTrue(me.alex4386.typhon.core.plumbing.CavityFlow.pack(100, -5, -100) < me.alex4386.typhon.core.plumbing.CavityFlow.pack(-100, 0, 100));
        assertTrue(me.alex4386.typhon.core.plumbing.CavityFlow.pack(-100, 0, 100) < me.alex4386.typhon.core.plumbing.CavityFlow.pack(-30_000_000, 1, -30_000_000));
    }

    /** A slanted blade wants the sections it crosses, not those of its bounding box. */
    @Test
    void aSheetWantsTheSectionsItCrossesOnly() {
        it.unimi.dsi.fastutil.longs.LongOpenHashSet keys = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        // 500 blocks at 45 degrees: about 32 sections on the line, against 23 x 23 in the box
        BlockExpression.segment(0.5, 0.5, 354, 354, 0, keys);
        assertTrue(keys.size() <= 2 * 23 + 1, keys.size() + " sections");
        for (int i = 0; i <= 354; i++) {
            assertTrue(keys.contains(me.alex4386.typhon.core.platform.Keys.section(i >> 4, 0, i >> 4)), "the blade's own section at " + i);
        }
        keys.clear();
        BlockExpression.segment(-20.5, 3, -20.5, 3, 2, keys);
        assertEquals(1, keys.size(), "a point is one section");
        assertTrue(keys.contains(me.alex4386.typhon.core.platform.Keys.section(-2, 2, 0)));
    }
}
