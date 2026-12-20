package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.TephraFall;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

/**
 * Tephra block writes, roof loads and fluoride (products plan P7): what lands on the raster is booked into
 * the ledger when its chunk is open, the same whether it was open or loaded later; it moves down to its angle
 * of repose; roofs carry it, shed it by pitch, take the rain and collapse at their class's load.
 */
class AshDepositsTest {
    static final double MPB = 10, ASH_DENSITY = 2400, CHUNK_M2 = 256 * MPB * MPB;

    static final class Rig implements DepositLedger.Context {
        final TestWorld world;
        final WorldReads reads;
        final DepositLedger ledger;
        final BlockWriter writer = new BlockWriter();
        final AshGround ground = new AshGround(null);
        final BombTargets roofs = new BombTargets();
        final AshDeposits deposits;
        double clock, rain, display = 0.1, step = 3.6;
        double landedKg;

        Rig(TestWorld world) {
            this.world = world;
            reads = new WorldReads(world);
            ledger = new DepositLedger(reads, null, this);
            ledger.writer = writer;
            writer.receipt(BlockWriter.DEPOSIT, ledger::receipt);
            deposits = new AshDeposits(ground, ledger, writer, new AshDeposits.World() {
                @Override
                public double clockS() {
                    return clock;
                }

                @Override
                public int floorY(int x, int z) {
                    int f = reads.floorY(x, z, HostWorld.UNKNOWN);
                    return reads.state(x, z) == HostWorld.STATE_OPEN ? f : AshDeposits.NO_FLOOR;
                }

                @Override
                public int knownFloorY(int x, int z) {
                    int f = reads.floorY(x, z, HostWorld.UNKNOWN);
                    return reads.state(x, z) == HostWorld.STATE_OPEN ? f : HostWorld.UNKNOWN;
                }

                @Override
                public int waterBlocks(int x, int z) {
                    return reads.water(x, z);
                }

                @Override
                public double metresPerBlock(int x, int z) {
                    return MPB;
                }

                @Override
                public double rainMPerS(int x, int z) {
                    return rain;
                }

                @Override
                public double airC(int x, int z) {
                    return 15;
                }

                @Override
                public long roof(int x, int z) {
                    return roofs.roofAt(x, z);
                }

                @Override
                public double displayM() {
                    return display;
                }
            });
            writer.receipt(BlockWriter.ALTER, deposits::receipt);
        }

        void tick() {
            writer.newTick(100_000);
            deposits.step(StepBudget.unlimited());
            ledger.drain(StepBudget.unlimited());
            writer.flushAll(world);
            clock += step;
        }

        void ticks(int n) {
            for (int i = 0; i < n; i++) tick();
        }

        /** Tephra lands evenly on a chunk: ash of the glass's density, and lapilli of their own. */
        void land(int cx, int cz, double ashKg, double lapKg, double lapDensity, double wetShare, double fluorideKg) {
            AshRaster.Tile t = ground.tileForWrite(cx >> 2, cz >> 2);
            double[] c = t.cells(AshGround.CHANNELS);
            int cell = AshGround.cellOfChunk(cx, cz);
            double kg = ashKg + lapKg;
            add(c, TephraFall.FINE_BIN, cell, ashKg);
            add(c, 2, cell, lapKg);
            add(c, AshGround.VOLUME, cell, ashKg / ASH_DENSITY + (lapKg > 0 ? lapKg / lapDensity : 0));
            add(c, AshGround.WET, cell, kg * wetShare);
            add(c, AshGround.FLUORIDE, cell, fluorideKg);
            add(c, AshGround.SILICA, cell, kg * 55);
            add(c, AshGround.BOOK_MASS, cell, kg);
            add(c, AshGround.BOOK_ASH_VOLUME, cell, ashKg / ASH_DENSITY);
            add(c, AshGround.BOOK_LAPILLI_VOLUME, cell, lapKg > 0 ? lapKg / lapDensity : 0);
            add(c, AshGround.BOOK_LAPILLI_MASS, cell, lapKg);
            add(c, AshGround.BOOK_WET, cell, kg * wetShare);
            add(c, AshGround.BOOK_FLUORIDE, cell, fluorideKg);
            add(c, AshGround.BOOK_SILICA, cell, kg * 55);
            landedKg += kg;
            deposits.landed(cx >> 2, cz >> 2);
        }

        private static void add(double[] cells, int channel, int cell, double v) {
            cells[channel * AshRaster.CELLS + cell] += v;
        }

        /** Ash of the glass's density that lies {@code thicknessM} thick over a chunk (kg). */
        static double ashKgFor(double thicknessM) {
            return thicknessM * CHUNK_M2 * AshDeposits.PACKING * ASH_DENSITY;
        }

        /** Tephra listed on a column (true metres): its top tephra layers. */
        double tephraM(int x, int z) {
            int floor = reads.floorY(x, z, HostWorld.UNKNOWN);
            for (int y = floor; y >= floor - 40; y--) {
                DepositGround.Column g = ledger.stored(x, y, z);
                if (g == null || g.topY != y) continue;
                double sum = 0;
                for (int i = 0; i < g.layers(); i++) if (g.source(i) == DepositGround.Source.TEPHRA) sum += g.thicknessM(i) / g.blockM * MPB;
                return sum;
            }
            return 0;
        }

        DepositGround.Column entry(int x, int floor, int z) {
            DepositGround.Column g = ledger.stored(x, floor, z);
            return g != null && g.topY == floor ? g : null;
        }

        double pendingKg(int cx, int cz) {
            return ground.toBook(cx, cz);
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
        world.ground(-32, -32, 63, 63, 40, 64);
        return world;
    }

    @Test
    void anOpenChunkBooksWhatLandsWithTheDisplayThickness() {
        Rig r = new Rig(flat());
        r.deposits.chunkLoaded(0, 0);
        r.land(0, 0, Rig.ashKgFor(0.05), 0, 0, 0, 0);
        r.ticks(3);
        assertEquals(0, r.pendingKg(0, 0), 1e-6, "all taken from the raster");
        assertEquals(0.05, r.tephraM(3, 4), 1e-6, "listed at its true thickness");
        assertEquals(BlockKind.AIR, r.world.kind(3, 65, 4), "thinner than the display thickness: only drawn");
        r.land(0, 0, Rig.ashKgFor(0.06), 0, 0, 0, 0);
        r.ticks(3);
        assertEquals(BlockKind.ASH, r.world.kind(3, 65, 4), "0.11 m reaches the display thickness of 0.1 m: one block");
        assertEquals(BlockKind.ASH, r.world.kind(15, 65, 15), "the whole chunk alike");
        assertEquals(BlockKind.AIR, r.world.kind(16, 65, 15), "nothing landed beyond the chunk");
        assertEquals(0.11, r.tephraM(3, 4), 1e-6, "the ledger keeps the true thickness");
        assertEquals(r.landedKg, r.deposits.bookedKg, 1e-6 * r.landedKg, "booked = landed");
    }

    @Test
    void aChunkThatLoadsLaterBooksTheSame() {
        Rig always = new Rig(flat()), later = new Rig(flat());
        always.deposits.chunkLoaded(1, 1);
        for (Rig r : new Rig[] {always, later}) {
            r.land(1, 1, Rig.ashKgFor(0.07), Rig.ashKgFor(0.02) / 3, 800, 0.3, 50);
            r.ticks(2);
            r.land(1, 1, Rig.ashKgFor(0.08), 0, 0, 0, 20);
            r.ticks(2);
        }
        assertTrue(later.pendingKg(1, 1) > 0, "closed: it waits in the raster");
        assertEquals(0, later.tephraM(20, 20), 0);
        later.deposits.chunkLoaded(1, 1);
        later.ticks(4);
        for (int x = 16; x < 32; x++) {
            for (int z = 16; z < 32; z++) {
                assertEquals(always.tephraM(x, z), later.tephraM(x, z), 1e-9, "catch-up books what was booked as it landed");
                assertEquals(always.world.kind(x, 65, z), later.world.kind(x, 65, z));
                assertEquals(always.world.kind(x, 66, z), later.world.kind(x, 66, z));
                int f = always.reads.floorY(x, z, HostWorld.UNKNOWN);
                assertEquals(f, later.reads.floorY(x, z, HostWorld.UNKNOWN));
                DepositGround.Column a = always.entry(x, f, z), b = later.entry(x, f, z);
                assertEquals(a.solubleFKgPerM2, b.solubleFKgPerM2, 1e-12);
                assertEquals(a.residualM, b.residualM, 1e-6);
                assertEquals(a.layers(), b.layers());
                for (int i = 0; i < a.layers(); i++) assertEquals(a.kind(i), b.kind(i));
            }
        }
        assertEquals(always.deposits.bookedKg, later.deposits.bookedKg, 1e-6 * always.deposits.bookedKg);
    }

    @Test
    void lapilliLighterThanWaterArePumiceAndDenserOnesScoria() {
        Rig r = new Rig(flat());
        r.display = 1000; // no block raised: the ledger entry stays readable
        r.deposits.chunkLoaded(0, 0);
        r.deposits.chunkLoaded(1, 0);
        r.land(0, 0, 0, Rig.ashKgFor(0.05), 700, 0, 0);
        r.land(1, 0, 0, Rig.ashKgFor(0.05), 2000, 0, 0);
        r.ticks(3);
        assertEquals(BlockKind.PUMICE, r.entry(5, 64, 5).kind(0));
        assertEquals(BlockKind.SCORIA, r.entry(20, 64, 5).kind(0));
    }

    @Test
    void fluorideIsBookedPerArea() {
        Rig r = new Rig(flat());
        r.deposits.chunkLoaded(0, 0);
        r.land(0, 0, Rig.ashKgFor(0.01), 0, 0, 0, 256.0);
        r.ticks(2);
        assertEquals(256.0 / CHUNK_M2, r.entry(7, 64, 9).solubleFKgPerM2, 1e-9, "the chunk's fluoride over its area");
    }

    @Test
    void cropsAreLostWhenTheTephraPassesWhatTheySurvive() {
        Rig r = new Rig(flat());
        r.display = 1; // no block in the way of the crops
        r.deposits.chunkLoaded(0, 0);
        r.land(0, 0, Rig.ashKgFor(0.06), 0, 0, 0, 0);
        r.ticks(2);
        assertEquals(0, r.world.altered(Alteration.CROP_LOSS.ordinal()), "6 cm: below the loss");
        r.land(0, 0, Rig.ashKgFor(0.06), 0, 0, 0, 0);
        r.ticks(2);
        assertEquals(256, r.world.altered(Alteration.CROP_LOSS.ordinal()), "12 cm: every column's crop, once");
        r.land(0, 0, Rig.ashKgFor(0.06), 0, 0, 0, 0);
        r.ticks(2);
        assertEquals(256, r.world.altered(Alteration.CROP_LOSS.ordinal()), "not again");
    }

    /**
     * The plants under a fall die by its true thickness, not by the blocks shown for it (P25a): 15 cm raise a 10 m block
     * at a display thickness of 10 cm, and kill the mosses and lichens only.
     */
    @Test
    void thePlantsAreBuriedByTheTrueThicknessNotTheBlocksShown() {
        Rig r = new Rig(flat());
        r.deposits.chunkLoaded(0, 0);
        r.clock = 50;
        r.land(0, 0, Rig.ashKgFor(0.15), 0, 0, 0, 0);
        r.ticks(3);
        assertEquals(BlockKind.ASH, r.world.kind(3, 65, 4), "a block is shown");
        DepositGround.Column g = r.entry(3, 65, 4);
        int herb = me.alex4386.typhon.core.succession.SuccessionConstants.HERB, tree = me.alex4386.typhon.core.succession.SuccessionConstants.TREE;
        assertEquals(0b1110, g.survivors(), "the cryptogams died; herbs, shrubs and trees stand");
        assertEquals(0.15, g.burialM[herb], 1e-6);
        assertEquals(0.15, g.burialM[tree], 1e-6);
        assertEquals(Double.NEGATIVE_INFINITY, g.vegStartS);
    }

    /** A ramp of 45° (a block per block) from x 0 to 15 between a plateau and a plain: steeper than any angle of repose. */
    private static TestWorld ramp() {
        TestWorld world = new TestWorld();
        for (int x = -32; x < 64; x++) {
            int top = x < 0 ? 80 : x < 16 ? 80 - x : 64;
            for (int z = -32; z < 64; z++) world.fill(x, z, 40, top, BlockKind.ROCK);
        }
        return world;
    }

    @Test
    void slumpingStopsAtTheAngleOfRepose() {
        Rig r = new Rig(ramp());
        r.display = 1000;
        r.deposits.chunkLoaded(0, 0);
        double h = 0.4;
        r.land(0, 0, Rig.ashKgFor(h), 0, 0, 0, 0);
        r.ticks(3);
        double sum = 0;
        double tan = Math.tan(Math.toRadians(AshDeposits.REPOSE_DRY_DEG));
        for (int x = -4; x < 24; x++) {
            for (int z = -2; z < 18; z++) {
                double d = r.tephraM(x, z);
                sum += d;
                if (!(d > 0)) continue;
                // what lies on a column stands no steeper than its repose above any neighbour
                double ground = r.reads.floorY(x, z, HostWorld.UNKNOWN) * MPB;
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dz == 0) continue;
                        double run = (dx != 0 && dz != 0 ? Math.sqrt(2) : 1) * MPB;
                        double there = r.reads.floorY(x + dx, z + dz, HostWorld.UNKNOWN) * MPB + r.tephraM(x + dx, z + dz);
                        assertTrue(d <= Math.max(0, there + tan * run - ground) + 1e-6,
                                "at " + x + "," + z + ": " + d + " m stands steeper than its repose towards " + dx + "," + dz);
                    }
                }
            }
        }
        assertEquals(256 * h, sum, 1e-6 * 256 * h, "nothing is lost on the way down (stored as floats)");
        assertEquals(0, r.tephraM(8, 8), 0, "the ramp keeps none");
        assertTrue(r.tephraM(16, 8) > 10 * h, "it gathers at the foot");
    }

    @Test
    void aRoofCollapsesAtItsClassLoadAndWhatLayOnItFallsIn() {
        Rig r = new Rig(flat());
        r.display = 1000;
        r.world.build(5, 68, 5, BlockKind.OTHER); // planks on posts: a timber roof over open space
        r.roofs.roof(5, 5, 68, BombImpact.Cladding.TIMBER, true, false, true);
        r.deposits.chunkLoaded(0, 0);
        double collapseKgPerM2 = AshDeposits.collapsePa(BombImpact.Cladding.TIMBER) / TephraFall.G;
        assertEquals(3000, AshDeposits.collapsePa(BombImpact.Cladding.TIMBER), 0, "medium weak: 3.0 kPa (Spence et al. 2005)");
        r.land(0, 0, collapseKgPerM2 * 0.97 * CHUNK_M2, 0, 0, 0, 0);
        r.ticks(3);
        DepositGround.Column e = r.entry(5, 64, 5);
        assertEquals(collapseKgPerM2 * 0.97 * TephraFall.G, AshDeposits.loadPa(e), 1, "the roof carries it");
        assertEquals(0, r.world.altered(Alteration.COLLAPSE.ordinal()), "below its class's load");
        assertEquals(0, r.tephraM(5, 5), 0, "nothing under the roof");
        assertTrue(r.tephraM(6, 5) > 0, "beside it, on the ground");
        r.land(0, 0, collapseKgPerM2 * 0.05 * CHUNK_M2, 0, 0, 0, 0);
        r.ticks(3);
        assertEquals(1, r.world.altered(Alteration.COLLAPSE.ordinal()), "at its class's load the roof collapses");
        assertEquals(1, r.deposits.collapses);
        assertEquals(0, e.roofKgPerM2, 0, "its load is gone from it");
        assertEquals(r.tephraM(6, 5), r.tephraM(5, 5), 1e-6, "and lies on the floor under it");
        assertEquals(r.landedKg, r.deposits.bookedKg + r.deposits.roofKg + r.deposits.fallingKg, 1e-6 * r.landedKg, "books close");
    }

    @Test
    void aSteepRoofShedsItsTephraBesideTheBuilding() {
        Rig r = new Rig(flat());
        r.display = 1000;
        r.world.build(5, 68, 5, BlockKind.OTHER);
        r.roofs.roof(5, 5, 68, BombImpact.Cladding.TILE, false, true, true); // stairs: 45°
        r.deposits.chunkLoaded(0, 0);
        r.land(0, 0, Rig.ashKgFor(0.05), Rig.ashKgFor(0.05) / 3, 2000, 0, 0);
        r.ticks(3);
        assertEquals(0, r.entry(5, 64, 5).roofKgPerM2, 0, "nothing stays on a 45° roof (Osman et al. 2023)");
        assertEquals(2 * r.tephraM(6, 6), r.tephraM(4, 4), 1e-6, "it lands on the nearest ground beside it");
        assertTrue(r.deposits.shedKg > 0);
        assertEquals(r.landedKg, r.deposits.bookedKg + r.deposits.roofKg + r.deposits.fallingKg, 1e-6 * r.landedKg, "books close");
        assertEquals(1, AshDeposits.staysOnRoof(15, true, false), 0);
        assertEquals(0.5, AshDeposits.staysOnRoof(25, true, false), 1e-12);
        assertEquals(1, AshDeposits.staysOnRoof(30, false, true), 0, "thin wet ash holds to 30°");
        assertEquals(0, AshDeposits.staysOnRoof(35, false, false), 0);
    }

    @Test
    void rainInTheAshOnARoofCanBringItDown() {
        Rig r = new Rig(flat());
        r.display = 1000;
        r.world.build(5, 68, 5, BlockKind.OTHER);
        r.roofs.roof(5, 5, 68, BombImpact.Cladding.TIMBER, true, false, true);
        r.deposits.chunkLoaded(0, 0);
        // 0.18 m of dry ash: 259 kg/m², under the 306 of 3 kPa; saturated, 72 kg/m² of water more
        r.land(0, 0, Rig.ashKgFor(0.18), 0, 0, 0, 0);
        r.ticks(3);
        assertEquals(0, r.world.altered(Alteration.COLLAPSE.ordinal()), "dry, it holds");
        r.rain = 1e-4;
        for (int i = 0; i < 400 && r.world.altered(Alteration.COLLAPSE.ordinal()) == 0; i++) r.tick();
        assertEquals(1, r.world.altered(Alteration.COLLAPSE.ordinal()), "wet, it collapses");
        assertTrue(r.clock > 450, "once the rain has put about 47 kg/m² of water in its pores");
    }

    @Test
    void aChunkThatClosesWhileBookingKeepsTheRest() {
        Rig r = new Rig(flat());
        r.deposits.chunkLoaded(0, 0);
        double kg = Rig.ashKgFor(0.05);
        r.land(0, 0, kg, 0, 0, 0, 0);
        r.writer.newTick(100_000);
        r.deposits.step(StepBudget.ofUnits(150)); // part of the chunk
        assertTrue(r.deposits.bookedKg > 0 && r.deposits.bookedKg < kg, "booked part of it");
        r.deposits.chunkUnloaded(0, 0);
        double part = r.deposits.bookedKg;
        r.ticks(2);
        assertEquals(part, r.deposits.bookedKg, 1e-9, "nothing is booked while it is closed");
        assertTrue(r.deposits.due() > 0, "the rest waits with its job");
        r.deposits.chunkLoaded(0, 0);
        r.ticks(3);
        assertEquals(kg, r.deposits.bookedKg, 1e-6 * kg, "and is booked when it opens again");
        assertFalse(r.deposits.due() > 0);
        assertEquals(0.05, r.tephraM(15, 15), 1e-6);
        assertEquals(0.05, r.tephraM(0, 0), 1e-6);
    }

    @Test
    void closingTheWorldGivesWhatIsNotBookedBackToTheRaster() {
        Rig r = new Rig(flat());
        r.deposits.chunkLoaded(0, 0);
        double kg = Rig.ashKgFor(0.05);
        r.land(0, 0, kg, 0, 0, 0, 0);
        r.writer.newTick(100_000);
        r.deposits.step(StepBudget.ofUnits(150));
        r.deposits.close();
        assertEquals(kg, r.deposits.bookedKg + r.pendingKg(0, 0), 1e-6 * kg, "the rest waits in the raster");
        assertTrue(r.ground.toBook(0, 0) > 0);
    }
}
