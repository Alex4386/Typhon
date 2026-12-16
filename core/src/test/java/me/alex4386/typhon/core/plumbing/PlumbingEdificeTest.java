package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.AshDeposits;
import me.alex4386.typhon.core.products.AshGround;
import me.alex4386.typhon.core.products.BombField;
import me.alex4386.typhon.core.products.BombTargets;
import me.alex4386.typhon.core.products.Edifice;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.products.Tephra;
import me.alex4386.typhon.core.products.pdc.Pdc;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.terrain.TerrainView;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

/**
 * The edifice of a pre-aged site (products plan P8): the eruptions of a coarse sprint are recorded with their
 * product split and built through the bomb, tephra and lava kernels into the deposit ledger. The books close,
 * the ledger holds the volume the products booked, runs repeat, and a vent under water records wet eruptions.
 */
class PlumbingEdificeTest {
    /** Chunks open on each side of the vent, and the ground's top (floor Y). */
    static final int N = 16, FLOOR = 64;

    static final class Run implements Tephra.World, BombField.World, DepositLedger.Context {
        final PlumbingRig rig = new PlumbingRig().crust(PlumbingRig.SCALE.elevationM(0)).observe(40).dynamics(0.05, 1e10);
        final TestWorld world = new TestWorld();
        final WorldReads reads = new WorldReads(world);
        final DepositLedger ledger = new DepositLedger(reads, null, this);
        final BlockWriter writer = new BlockWriter();
        final AshGround ground = new AshGround(null);
        final Solvers solvers = new Solvers(Runnable::run);
        final ApplyQueue queue = new ApplyQueue();
        final Tephra tephra = new Tephra(ground, solvers, this);
        final BombField bombs = new BombField(ledger, this);
        final AshDeposits deposits;
        final Edifice edifice;
        final Pdc pdc;
        double clock;

        Run(int waterBlocks) {
            world.ground(-16 * N, -16 * N, 16 * N - 1, 16 * N - 1, 60, FLOOR);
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
                    return floorY(x, z);
                }

                @Override
                public int waterBlocks(int x, int z) {
                    return waterBlocks;
                }

                @Override
                public double metresPerBlock(int x, int z) {
                    return PlumbingRig.SCALE.metresPerBlock();
                }

                @Override
                public double rainMPerS(int x, int z) {
                    return 0;
                }

                @Override
                public double airC(int x, int z) {
                    return 15;
                }

                @Override
                public long roof(int x, int z) {
                    return BombTargets.NO_ROOF;
                }

                @Override
                public double displayM() {
                    return 0.1;
                }
            });
            writer.receipt(BlockWriter.ALTER, deposits::receipt);
            tephra.landing(deposits::landed);
            for (int cx = -N; cx < N; cx++) for (int cz = -N; cz < N; cz++) deposits.chunkLoaded(cx, cz);
            edifice = new Edifice(ground, bombs, tephra, new Edifice.World() {
                @Override
                public double clockS() {
                    return clock;
                }

                @Override
                public Column.Air air(int x, int ventY, int z) {
                    return Column.Air.standard(PlumbingRig.SCALE.elevationM(ventY + 1));
                }

                @Override
                public double airC(int x, int z) {
                    return 15;
                }

                @Override
                public double sinSlope(int x, int z) {
                    return 0;
                }
            });
            edifice.deposits(deposits);
            pdc = new Pdc(solvers, ledger, new Pdc.World() {
                @Override
                public double clockS() {
                    return clock;
                }

                @Override
                public void require(int x0, int z0, int x1, int z1) {
                    rig.world.terrain.require(x0, z0, x1, z1);
                }

                @Override
                public TerrainView terrain() {
                    return rig.world.terrain.snapshot();
                }

                @Override
                public boolean onDisk(int x0, int z0, int x1, int z1) {
                    return false;
                }

                @Override
                public double surfaceY(int x, int z) {
                    double y = Run.this.surfaceY(x, z);
                    return y == y ? y : FLOOR + 1;
                }

                @Override
                public boolean wet(int x, int z) {
                    return waterBlocks > 0;
                }

                @Override
                public int floorY(int x, int z) {
                    int f = reads.floorY(x, z, HostWorld.UNKNOWN);
                    return reads.state(x, z) == HostWorld.STATE_OPEN ? f : HostWorld.UNKNOWN;
                }

                @Override
                public double airC(int x, int z) {
                    return 15;
                }

                @Override
                public void heat(int x, int z, double joules) {}

                @Override
                public double displayM() {
                    return 0.1;
                }
            });
            edifice.pdc(pdc);
            rig.world.pdc(pdc);
            rig.world.bombs(bombs);
            rig.world.tephra(tephra);
            rig.world.aged(edifice);
            rig.world.standingWater((x, z) -> waterBlocks);
            rig.tick(1);
        }

        /** Runs the coarse sprint, then builds its eruptions until nothing is left to build, fly or fall. */
        void age(double years) {
            rig.coarse(years);
            Plumbing p = rig.plumbing;
            for (int i = 0; i < 2_000_000; i++) {
                p.buildAged(StepBudget.unlimited());
                // the chunks book what landed now and then, as a server's budget would leave it to gather: the books are the same
                book = p.agedToBuild() == 0 || i % 64 == 0;
                step();
                if (p.agedToBuild() == 0 && edifice.shields() == 0 && !tephra.busy() && !bombs.busy() && !pdc.busy()) break;
                clock += p.agedToBuild() > 0 ? 600 : 86_400;
            }
            book = true;
            step();
        }

        boolean book = true;

        void step() {
            bombs.step(clock, StepBudget.unlimited());
            tephra.step(clock, StepBudget.unlimited());
            solvers.step(StepBudget.unlimited(), queue);
            queue.drain(StepBudget.unlimited());
            tephra.step(clock, StepBudget.unlimited());
            pdc.step(clock, StepBudget.unlimited());
            solvers.step(StepBudget.unlimited(), queue);
            queue.drain(StepBudget.unlimited());
            pdc.step(clock, StepBudget.unlimited());
            edifice.step(clock, StepBudget.unlimited());
            if (book) {
                writer.newTick(1_000_000);
                deposits.step(StepBudget.unlimited());
                ledger.drain(StepBudget.unlimited());
                writer.flushAll(world);
            }
        }

        // ---- the worlds ----

        @Override
        public double clockS() {
            return clock;
        }

        @Override
        public double humidity(int x, int z) {
            return 0.5;
        }

        @Override
        public double rainMPerS(int x, int z) {
            return 0;
        }

        @Override
        public boolean known(int x, int z) {
            return true;
        }

        @Override
        public boolean wet(int x, int z) {
            return false;
        }

        @Override
        public boolean loaded(int x, int z) {
            return Math.abs(x) < 16 * N && Math.abs(z) < 16 * N;
        }

        @Override
        public double surfaceY(int x, int z) {
            int f = reads.floorY(x, z, HostWorld.UNKNOWN);
            return f == HostWorld.UNKNOWN ? Double.NaN : f + 1;
        }

        @Override
        public double waterBlocks(int x, int z) {
            return 0;
        }

        @Override
        public boolean splash(long uid, String vent, int x, int z, double volumeM3, Magma magma) {
            return false;
        }

        @Override
        public double ambientC(int x, int z) {
            return 15;
        }

        @Override
        public double diffusivity() {
            return 1e-6;
        }

        /** Everything the sprint's eruptions erupted (kg). */
        double recordedKg() {
            double sum = 0;
            for (Plumbing.AgedEruption e : rig.plumbing.agedEruptions()) if (e.sprint()) sum += e.massKg();
            return sum;
        }

        /** What the ledger lists over the open ground (m³). */
        double ledgerM3() {
            return ledger.bookedM * PlumbingRig.SCALE.columnAreaM2();
        }

        /** The books of every product, as a vector two runs are compared by. */
        double[] books() {
            double[] v = new double[AshGround.CHANNELS + 11];
            for (int k = 0; k < AshGround.CHANNELS; k++) v[k] = ground.total(k);
            int i = AshGround.CHANNELS;
            v[i++] = ledger.bookedM;
            v[i++] = deposits.bookedKg;
            v[i++] = deposits.lavaKg;
            v[i++] = bombs.depositedKg;
            v[i++] = tephra.landedKg;
            v[i++] = tephra.loftedKg;
            v[i++] = edifice.handedKg;
            v[i++] = pdc.bookedKg;
            v[i++] = pdc.surgeBookedKg;
            v[i++] = pdc.underWaterKg;
            v[i] = ledger.blocksWritten;
            return v;
        }
    }

    @Tag("long")
    @Test
    void aTenThousandYearSiteBuildsAnEdificeFromItsRecordAndTheBooksClose() {
        Run run = new Run(0);
        run.age(10_000);
        Edifice e = run.edifice;
        assertTrue(run.rig.plumbing.agedEruptions().size() > 10, "eruptions were recorded: " + run.rig.plumbing.agedEruptions().size());
        double recorded = run.recordedKg();
        assertTrue(recorded > 0, "the sprint erupted");
        // every eruption was handed over, and what was handed over is all accounted for
        assertEquals(0, run.rig.plumbing.agedToBuild());
        assertEquals(recorded, e.handedKg, 1e-9 * recorded, "handed = recorded");
        assertEquals(e.handedKg, e.bombKg + e.ashKg + e.lavaKg + e.pdcKg + e.noColumnKg, 1e-9 * recorded, "handed = by product");
        BombField b = run.bombs;
        assertEquals(e.bombKg, b.agedKg, 1e-9 * recorded, "the bombs took theirs");
        assertEquals(b.launchedKg, b.depositedKg + b.splashedKg + b.airborneKg(), 1e-9 * recorded, "bombs: launched = deposited + splashed + airborne");
        Tephra t = run.tephra;
        assertEquals(e.ashKg, t.eruptedKg, 1e-9 * recorded, "the tephra took its ash");
        assertEquals(t.eruptedKg, t.landedKg + t.intoWaterKg + t.loftedKg + t.airborneKg(), 1e-9 * recorded,
                "ash: erupted = landed + into water + lofted + airborne");
        assertEquals(b.splashedKg, e.clotsKg, 1e-9 * recorded, "the clots that coalesced went to the lava");
        assertEquals(e.lavaKg + e.clotsKg, e.lavaLaidKg + e.layingKg(), 1e-9 * recorded, "lava handed and clots = laid + still to lay");
        AshDeposits d = run.deposits;
        assertEquals(e.lavaLaidKg, d.lavaKg + run.ground.total(AshGround.BOOK_LAVA_MASS), 1e-9 * recorded, "lava laid = booked + waiting");
        assertEquals(t.landedKg + t.intoWaterKg, d.bookedKg + d.roofKg + d.fallingKg + run.ground.total(AshGround.BOOK_MASS), 1e-9 * recorded,
                "ash landed = booked + waiting");
        Pdc c = run.pdc;
        assertEquals(e.pdcKg, c.agedKg, 1e-9 * recorded, "the density currents took their collapse");
        assertEquals(c.collapsedKg, c.bookedKg + c.surgeBookedKg + c.underWaterKg + c.loftedKg + c.leftKg + c.unsettledKg + c.failedKg + c.roundedKg + c.inFlightKg(),
                1e-9 * recorded, "currents: collapsed = booked + under water + lofted + left + unsettled + failed + rounded + in flight");
        assertEquals(0, c.inFlightKg(), 1e-9 * recorded, "every current booked");
        System.out.printf("density currents: %.4g of %.4g kg recorded, %d phases, booked %.4g, left %.4g%n", c.agedKg, recorded, c.phases, c.bookedKg, c.leftKg);
        // the whole: erupted = deposited + airborne + lofted + what the currents left off the ground they were solved over
        double deposited = b.depositedKg + d.lavaKg + run.ground.total(AshGround.BOOK_LAVA_MASS) + t.landedKg + t.intoWaterKg + c.bookedKg + c.surgeBookedKg + c.underWaterKg;
        assertEquals(recorded, deposited + b.airborneKg() + t.airborneKg() + t.loftedKg + e.layingKg() + c.loftedKg + c.leftKg + c.unsettledKg + c.failedKg + c.roundedKg
                + e.noColumnKg, 1e-9 * recorded, "erupted = deposited + airborne + lofted + what the currents lofted, left, left unsettled, failed or rounded + no column");
        assertTrue(d.lavaKg + b.depositedKg + d.bookedKg > 0, "an edifice was built");

        // the edifice's volume: what the ledger lists is what the products booked
        double bulk = run.rig.settings.get(Settings.CLAST_DENSITY) * run.rig.settings.get(Settings.BOMBS_PACKING);
        double booked = d.lavaM3 + d.bookedM3 + b.depositedKg / bulk + run.pdc.bookedM3;
        assertEquals(booked, run.ledgerM3(), 1e-6 * booked, "the ledger holds the volume the products booked");
        assertEquals(e.lavaLaidM3, d.lavaM3 + run.ground.total(AshGround.BOOK_LAVA_VOLUME), 1e-9 * Math.max(1, e.lavaLaidM3), "lava volume");
        // it stands highest at the vent
        assertTrue(height(run, 0, 0) > height(run, 16 * N - 8, 0), "highest at the vent: " + height(run, 0, 0) + " against " + height(run, 16 * N - 8, 0));
    }

    /** Deposit over the ground at a column (m): the ledger's layers. */
    private static double height(Run run, int x, int z) {
        int floor = run.reads.floorY(x, z, HostWorld.UNKNOWN);
        DepositGround.Column g = run.ledger.stored(x, floor, z);
        double blocks = floor - FLOOR;
        return blocks * PlumbingRig.SCALE.metresPerBlock() + (g == null ? 0 : (g.owed + g.residualM / g.blockM) * PlumbingRig.SCALE.metresPerBlock());
    }

    @Test
    void twoRunsBuildTheSameEdifice() {
        double[][] books = new double[2][];
        for (int i = 0; i < 2; i++) {
            Run run = new Run(0);
            run.age(300);
            books[i] = run.books();
        }
        assertTrue(books[0][AshGround.CHANNELS + 6] > 0, "something was built");
        assertEquals(Arrays.toString(books[0]), Arrays.toString(books[1]));
    }

    @Test
    void aVentUnderWaterRecordsWetEruptions() {
        Run run = new Run(3);
        run.age(300);
        boolean any = false, wet = false;
        for (Plumbing.AgedEruption e : run.rig.plumbing.agedEruptions()) {
            if (!e.sprint()) continue;
            any = true;
            assertEquals(30, e.waterDepthM(), 1e-9, "the water over the vent");
            wet |= e.wetKg() > 0;
        }
        assertTrue(any, "eruptions were recorded");
        assertTrue(wet, "water fragmented some of the magma");
        // its lava lies as pillows or hyaloclastite, never as lava rock of the dry land
        for (int x = -8; x <= 8; x++) {
            int floor = run.reads.floorY(x, 0, HostWorld.UNKNOWN);
            DepositGround.Column g = run.ledger.stored(x, floor, 0);
            if (g == null) continue;
            for (int i = 0; i < g.layers(); i++) {
                if (g.source(i) != DepositGround.Source.LAVA) continue;
                BlockKind k = g.kind(i);
                assertTrue(k == BlockKind.PILLOW || k == BlockKind.HYALOCLASTITE || k == BlockKind.ANDESITE || k == BlockKind.DACITE
                        || k == BlockKind.RHYOLITE, "lava under water: " + k);
            }
        }
        assertFalse(run.rig.plumbing.agedEruptions().isEmpty());
    }

    @Test
    void theRecordAndWhatIsToBuildSurviveASave() throws Exception {
        Run run = new Run(0);
        run.rig.coarse(300);
        Plumbing p = run.rig.plumbing;
        assertTrue(p.agedToBuild() > 0, "eruptions wait to be built");
        com.google.gson.JsonObject saved = p.toJson();
        PlumbingRig other = new PlumbingRig().crust(PlumbingRig.SCALE.elevationM(0)).observe(40).dynamics(0.05, 1e10);
        other.plumbing.load(saved);
        assertEquals(p.agedToBuild(), other.plumbing.agedToBuild());
        assertEquals(p.agedEruptions(), other.plumbing.agedEruptions());
        assertEquals(saved.toString(), other.plumbing.toJson().toString());
    }
}
