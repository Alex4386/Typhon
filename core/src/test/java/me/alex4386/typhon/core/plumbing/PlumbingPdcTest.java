package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.products.pdc.Pdc;
import me.alex4386.typhon.core.terrain.Terrain;
import me.alex4386.typhon.core.terrain.TerrainView;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * The plumbing's column collapse runs over the ground through the density-current phases (products P11): deposits are
 * booked into the ledger near the vent, the books close, runs repeat whatever the workers, and a flow over closed chunks
 * is booked and its blocks owed until they load.
 */
class PlumbingPdcTest {
    static final double DT = 30;
    /** The flat ground around the vent: block columns the test world holds, and chunks the surface model observes. */
    static final int HALF = 256;

    static class Run implements Pdc.World, DepositLedger.Context {
        final PlumbingRig rig = new PlumbingRig().crust(-1500).observe(HALF);
        final Terrain terrain = rig.world.terrain;
        final Forest world = new Forest();
        final WorldReads reads = new WorldReads(world);
        final DepositLedger ledger = new DepositLedger(reads, null, this);
        final BlockWriter writer = new BlockWriter();
        final Solvers solvers;
        final ApplyQueue queue = new ApplyQueue();
        final Pdc pdc;
        /** Where the booked cells' passages are published (products P13a). */
        final me.alex4386.typhon.core.field.FieldView view = new me.alex4386.typhon.core.field.FieldView();
        final List<PlumbingEvent.PdcStarted> started = new ArrayList<>();
        final List<PlumbingEvent.LittoralBlast> blasts = new ArrayList<>();
        double clock, heatJ, steamKg;
        /** Standing water on columns with x at or past this (products P12d); none by default. */
        int wetFromX = Integer.MAX_VALUE;
        boolean waitForWorkers = true;

        Run(Executor workers) {
            this(workers, false);
        }

        /** @param alters whether the passages' alterations go to the writer (products P13b) */
        Run(Executor workers, boolean alters) {
            world.ground(-HALF, -HALF, HALF - 1, HALF - 1, 60, PlumbingRig.VENT_Y);
            ledger.writer = writer;
            writer.receipt(BlockWriter.DEPOSIT, ledger::receipt);
            solvers = new Solvers(workers);
            pdc = new Pdc(solvers, ledger, this);
            pdc.view(view);
            if (alters) pdc.writer(writer);
            rig.world.pdc(pdc);
        }

        /**
         * The host's side of the trees (products P13b): tree columns recorded with their wood, measured as a 6-block trunk
         * one block wide, felled where {@link me.alex4386.typhon.core.products.pdc.TreeFall} says so with the passage
         * published there when the op is applied. No tree blocks are in the world, so the deposits are those of a bare
         * ground.
         */
        final class Forest extends TestWorld {
            final java.util.Map<Long, String> trees = new java.util.LinkedHashMap<>();
            final java.util.Map<Long, me.alex4386.typhon.core.products.pdc.TreeFall.Fall> felled = new java.util.LinkedHashMap<>();
            final java.util.Set<Long> stood = new java.util.LinkedHashSet<>();

            @Override
            public void alter(int n, int[] xs, int[] ys, int[] zs, byte[] ops) {
                super.alter(n, xs, ys, zs, ops);
                for (int i = 0; i < n; i++) {
                    if (ops[i] != me.alex4386.typhon.core.express.Alteration.TOPPLE.ordinal()) continue;
                    long key = me.alex4386.typhon.core.platform.Keys.column(xs[i], zs[i]);
                    String wood = trees.get(key);
                    if (wood == null || felled.containsKey(key)) continue;
                    var tree = me.alex4386.typhon.core.products.pdc.TreeFall.size(me.alex4386.typhon.core.products.pdc.TreeFall.Mode.REAL, wood, 6, 1,
                            PlumbingRig.SCALE.metresPerBlock());
                    var fall = me.alex4386.typhon.core.products.pdc.TreeFall.fall(view.passage(xs[i], zs[i]), tree);
                    if (fall != null) {
                        felled.put(key, fall);
                        stood.remove(key);
                    } else {
                        stood.add(key);
                    }
                }
            }
        }

        void step() {
            terrain.step(clock, StepBudget.unlimited());
            pdc.step(clock, StepBudget.unlimited());
            solvers.step(StepBudget.unlimited(), queue);
            while (waitForWorkers && solvers.inFlight() > 0) {
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                solvers.step(StepBudget.unlimited(), queue);
            }
            queue.drain(StepBudget.unlimited());
            pdc.step(clock, StepBudget.unlimited());
            writer.newTick(1_000_000);
            ledger.drain(StepBudget.unlimited());
            // the runtime publishes at the end of its tick and flushes the writes when the world is served after it
            view.publish();
            writer.flushAll(world);
            rig.plumbing.drainEvents(e -> {
                if (e instanceof PlumbingEvent.PdcStarted s) started.add(s);
                if (e instanceof PlumbingEvent.LittoralBlast b) blasts.add(b);
            });
        }

        void erupt(Style style, double intensityKgPerS, double hours, Runnable eachTick) {
            Plumbing p = rig.plumbing;
            p.mode(ControlMode.GUIDED);
            Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, style, null, intensityKgPerS, hours * 3600,
                    Plumbing.defaultSupply());
            assertNotNull(start.conduit(), style + " is feasible here: " + start.solution());
            for (int i = 0; i < hours * 3600 / DT; i++) {
                rig.tick(DT);
                clock += DT;
                eachTick.run();
                step();
            }
        }

        /** The clock runs on until every phase is solved and every cell booked, and every alteration of theirs made. */
        void settle(Runnable eachStep) {
            for (int i = 0; i < 10_000 && pdc.busy(); i++) {
                clock += DT;
                eachStep.run();
                step();
            }
            for (int i = 0; i < 1000 && pdc.pendingAlterations() > 0; i++) step();
            assertEquals(0, pdc.pendingAlterations(), "every alteration handed to the writer");
        }

        void assertBooksClose() {
            Pdc p = pdc;
            assertTrue(p.collapsedKg > 0, "the column collapsed");
            double sum = p.bookedKg + p.surgeBookedKg + p.underWaterKg + p.loftedKg + p.leftKg + p.unsettledKg + p.failedKg + p.roundedKg + p.inFlightKg();
            assertEquals(p.collapsedKg, sum, 1e-9 * p.collapsedKg,
                    "collapsed = booked dense + booked surge + under water + lofted + left + unsettled + failed + rounded + in flight");
            assertTrue(Math.abs(p.roundedKg) < 1e-5 * p.collapsedKg, "rounding of the float fields: " + p.roundedKg);
        }

        // ---- the world the phases read ----

        @Override
        public double clockS() {
            return clock;
        }

        @Override
        public void require(int x0, int z0, int x1, int z1) {
            terrain.require(x0, z0, x1, z1);
        }

        @Override
        public TerrainView terrain() {
            return terrain.snapshot();
        }

        @Override
        public boolean onDisk(int x0, int z0, int x1, int z1) {
            return false;
        }

        @Override
        public double surfaceY(int x, int z) {
            return terrain.surfaceY(x, z);
        }

        @Override
        public boolean wet(int x, int z) {
            return x >= wetFromX;
        }

        @Override
        public void steam(long uid, int x, int z, double kg) {
            assertEquals(PlumbingRig.UID, uid);
            assertTrue(x >= wetFromX, "steam over the water");
            steamKg += kg;
        }

        @Override
        public int floorY(int x, int z) {
            int f = reads.floorY(x, z, HostWorld.UNKNOWN);
            if (f != HostWorld.UNKNOWN && reads.state(x, z) == HostWorld.STATE_OPEN) return f;
            double y = terrain.knownY(x, z);
            return y == y ? (int) Math.floor(y) - 1 : HostWorld.UNKNOWN;
        }

        @Override
        public double airC(int x, int z) {
            return 15;
        }

        @Override
        public void heat(int x, int z, double joules) {
            heatJ += joules;
        }

        @Override
        public double displayM() {
            return 0.1;
        }

        // ---- the ledger's context ----

        @Override
        public double ambientC(int x, int z) {
            return 15;
        }

        @Override
        public double diffusivity() {
            return 1e-6;
        }
    }

    /** A Pelean collapse at 1e6 kg/s: its column stalls a few hundred metres up and falls back as dense currents (probed). */
    static void pelean(Run run, double hours) {
        run.erupt(Style.PELEAN, 1e6, hours, () -> {});
    }

    /** A column's ledger entry over the ground or the blocks the deposit raised since, or null. */
    static DepositGround.Column entry(Run run, int x, int z) {
        for (int y = PlumbingRig.VENT_Y; y < PlumbingRig.VENT_Y + 100; y++) {
            DepositGround.Column g = run.ledger.stored(x, y, z);
            if (g != null && g.topY == y) return g;
        }
        return null;
    }

    /** The PDC layers the ledger lists over a square around the vent: per column, thickness, kind, temperature and time of each. */
    static List<String> layers(Run run) {
        List<String> out = new ArrayList<>();
        for (int x = -HALF; x < HALF; x++) {
            for (int z = -HALF; z < HALF; z++) {
                DepositGround.Column g = entry(run, x, z);
                if (g == null) continue;
                StringBuilder b = new StringBuilder(x + "," + z + ":" + g.owed + ":" + Float.floatToIntBits(g.residualM));
                for (int l = 0; l < g.layers(); l++) {
                    b.append('|').append(g.source(l)).append(' ').append(g.kind(l)).append(' ').append(Float.floatToIntBits(g.thicknessM(l))).append(' ')
                            .append(Float.floatToIntBits(g.depositedC(l))).append(' ').append(Double.doubleToLongBits(g.depositedAtS(l)));
                }
                out.add(b.toString());
            }
        }
        return out;
    }

    @Test
    void aCollapsingColumnBooksDensityCurrentDepositsNearTheVent() {
        Run run = new Run(Runnable::run);
        pelean(run, 0.5);
        run.assertBooksClose();
        run.settle(() -> {});
        run.assertBooksClose();
        Pdc p = run.pdc;
        assertEquals(0, p.inFlightKg(), 1e-9 * p.collapsedKg, "all booked");
        // on the ground: the dense layer's own and what settled from the surge (products P12b split the book)
        assertTrue(p.bookedKg + p.surgeBookedKg > 0.5 * p.collapsedKg, "most of it rests on the ground: " + p.bookedKg + " dense and " + p.surgeBookedKg
                + " from the surge, " + p.loftedKg + " lofted, " + p.leftKg + " left, of " + p.collapsedKg);
        assertTrue(p.started > 0 && run.started.size() == p.started, "the flows were told: " + run.started.size());
        assertEquals("main", run.started.get(0).vent());
        assertTrue(run.heatJ > 0 && run.heatJ == p.heatJ, "the deposit's heat went to the ground");
        // the ledger holds the deposit, listed as PDC, around the vent
        double nearM = 0, columns = 0;
        for (int x = -40; x < 40; x++) {
            for (int z = -40; z < 40; z++) {
                DepositGround.Column g = entry(run, x, z);
                if (g == null || g.layers() == 0) continue;
                for (int l = 0; l < g.layers(); l++) assertEquals(DepositGround.Source.PDC, g.source(l));
                nearM += g.totalM();
                columns++;
            }
        }
        assertTrue(columns > 0 && nearM > 0, "PDC deposit within 400 m of the vent: " + columns + " columns, " + nearM + " m");
        System.out.printf("collapsed %.4g kg in %d phases (%d merged), booked %.4g dense and %.4g from the surge, lofted %.4g, left %.4g, unsettled %.4g, "
                + "rounded %.3g; %d cells, %d flows started, first runout %.0f m, surge over %.3g m²; %.3g J; %d blocks owed, %d written%n", p.collapsedKg,
                p.phases, p.phasesMerged, p.bookedKg, p.surgeBookedKg, p.loftedKg, p.leftKg, p.unsettledKg, p.roundedKg, p.cellsBooked, p.started,
                run.started.get(0).runoutM(), run.started.get(0).surgeAreaM2(), p.heatJ, run.ledger.owedBlocks(), run.ledger.blocksWritten);
    }

    /** A feed that holds still: the conduit only names the vent and its magma for the phases. */
    static final class Still implements MagmaFeed {
        final me.alex4386.typhon.core.physics.Magma magma = Plumbing.defaultSupply();

        @Override public me.alex4386.typhon.core.physics.Magma magma() { return magma; }
        @Override public double overpressurePa() { return 0; }
        @Override public void overpressurePa(double pa) {}
        @Override public double capacityM3PerPa() { return 1; }
        @Override public double inflowM3PerS() { return 0; }
        @Override public double conduitLengthM() { return 3000; }
        @Override public double conduitRadiusM() { return 10; }
        @Override public double meanCrustDensityKgPerM3() { return 2700; }
        @Override public boolean open() { return true; }
        @Override public void withdraw(double m3, me.alex4386.typhon.core.physics.VentOutput out) {}
    }

    /**
     * The first column past the top-hat limit, the way {@code ColumnTest} finds it: 1 wt% gas, 150 m/s, 1000 °C, ash of
     * 0.5 mm (σφ 2), over the vent's standard air. Its margins rise and its core collapses.
     */
    static me.alex4386.typhon.core.physics.VentOutput partialCollapse() {
        me.alex4386.typhon.core.physics.Column.Air air = me.alex4386.typhon.core.physics.Column.Air.standard(PlumbingRig.SCALE.elevationM(PlumbingRig.VENT_Y + 1));
        for (double q = 1e6; q <= 1e10; q *= 1.5) {
            me.alex4386.typhon.core.physics.Column.Result r = me.alex4386.typhon.core.physics.Column.solve(new me.alex4386.typhon.core.physics.Column.Source(
                    q * 0.99, q * 0.01, 0, 150, 1273.15, 1200, 1500, 0.5, 5e-4, 2, Double.POSITIVE_INFINITY, 1), air);
            if (r == null || !(r.collapseShare() > 0)) continue;
            me.alex4386.typhon.core.physics.VentOutput out = new me.alex4386.typhon.core.physics.VentOutput();
            out.columnKgPerS = q;
            out.column = r;
            out.exitGasFraction = 0.01;
            out.pdcKgPerS = q * r.collapseShare();
            out.columnTemperatureK = 1273.15;
            out.exitTemperatureK = 1273.15;
            out.columnGrainMedianM = 5e-4;
            out.grainMedianM = 5e-4;
            out.grainSigmaPhi = 2;
            return out;
        }
        throw new AssertionError("no partial collapse");
    }

    /** Feeds {@code out} to the phases as the plumbing would, for {@code steps} steps, then runs the clock on until all is booked. */
    static void feed(Run run, me.alex4386.typhon.core.physics.VentOutput out, int steps) {
        me.alex4386.typhon.core.physics.ConduitConfig config = new me.alex4386.typhon.core.physics.ConduitConfig();
        ConduitState c = new ConduitState("main", 0, PlumbingRig.VENT_Y, 0, ConduitState.SOURCE, new Still(), config);
        for (int i = 0; i < steps; i++) {
            run.clock += DT;
            run.pdc.step(PlumbingRig.UID, c, out, config, DT, PlumbingRig.SCALE);
            run.step();
        }
        run.settle(() -> {});
    }

    /**
     * The passages published at the booked cells (products P13a): at every cell whose columns hold a PDC layer, a
     * published passage has arrival &lt;= end, came no later than the layer was booked, and carries the surge's state
     * where the surge came. Returns the cells with a passage; fringe cells (never 10 cm deep) have none.
     */
    static int assertPublished(Run run) {
        int cells = 0, booked = 0, b = me.alex4386.typhon.core.products.pdc.DenseLayer.BLOCKS_PER_CELL;
        for (int x = -HALF; x < HALF; x += b) {
            for (int z = -HALF; z < HALF; z += b) {
                DepositGround.Column g = entry(run, x, z);
                if (g == null) continue;
                // the last booking published the passage, or left an earlier one where its own cell was fringe
                double last = Double.NEGATIVE_INFINITY;
                for (int l = 0; l < g.layers(); l++) if (g.source(l) == DepositGround.Source.PDC) last = Math.max(last, g.depositedAtS(l));
                if (last == Double.NEGATIVE_INFINITY) continue;
                booked++;
                me.alex4386.typhon.core.field.FieldView.Current c = run.view.passage(x, z);
                if (c == null) continue;
                cells++;
                assertTrue(c.arrivalS() <= c.endS(), "arrival before the end at " + x + "," + z + ": " + c);
                assertTrue(c.arrivalS() <= last + 1e-6, "arrived by the time it was booked at " + x + "," + z + ": " + c + ", booked " + last);
                assertTrue(!(c.surgeArrivalS() == c.surgeArrivalS()) || c.surgeArrivalS() <= c.surgeEndS() && c.surgeThicknessM() >= 0.1f
                        && c.surgeDensity() > 0, "the surge's state at " + x + "," + z + ": " + c);
                assertTrue(!(c.denseArrivalS() == c.denseArrivalS()) || c.denseArrivalS() <= c.denseEndS(), "the dense layer's at " + x + "," + z + ": " + c);
                assertEquals(c, run.view.passage(x + b - 1, z + b - 1), "one passage per cell");
            }
        }
        assertTrue(cells > 0, "passages published at " + cells + " of " + booked + " booked cells");
        System.out.printf("passages published at %d of %d booked cells in %d chunks%n", cells, booked, run.view.passageChunks());
        return cells;
    }

    /** Farthest block column from the vent with a PDC layer of a kind, and the most of it in any column there. */
    static double farthest(Run run, me.alex4386.typhon.core.platform.BlockKind kind) {
        double far = 0;
        for (int x = -HALF; x < HALF; x++) {
            for (int z = -HALF; z < HALF; z++) {
                DepositGround.Column g = entry(run, x, z);
                if (g == null) continue;
                for (int l = 0; l < g.layers(); l++) if (g.source(l) == DepositGround.Source.PDC && g.kind(l) == kind) far = Math.max(far, Math.hypot(x, z));
            }
        }
        return far;
    }

    @Test
    void aPartlyCollapsingPlinianColumnBooksSurgeAshBeyondTheDomeShortcutsDenseDeposit() {
        // products P12b: the column's collapse enters the surge, the dense layer forms from it by sedimentation (Doyle et al.
        // 2010) and what settled from the surge is booked as ash; the dome shortcut enters the dense layer at rest (Kelfoun
        // et al. 2017) and books a dense deposit near the vent
        me.alex4386.typhon.core.physics.VentOutput column = partialCollapse();
        assertTrue(column.column.collapseShare() < 1 && column.column.buoyant(), "the margins rise: " + column.column.collapseShare());
        Run surge = new Run(Runnable::run);
        feed(surge, column, 2);
        surge.assertBooksClose();
        Pdc p = surge.pdc;
        assertEquals(0, p.inFlightKg(), 1e-9 * p.collapsedKg, "all booked");
        assertTrue(p.surgeBookedKg > 0, "the surge's sediment was booked");
        double ashFar = farthest(surge, me.alex4386.typhon.core.platform.BlockKind.ASH);
        assertPublished(surge);

        // the same solids as a dome's collapse
        me.alex4386.typhon.core.physics.VentOutput dome = new me.alex4386.typhon.core.physics.VentOutput();
        dome.pdcKgPerS = column.pdcSolidsKgPerS();
        dome.domeCollapseKgPerS = dome.pdcKgPerS;
        dome.exitTemperatureK = 1273.15;
        dome.grainMedianM = 5e-4;
        dome.grainSigmaPhi = 2;
        Run dense = new Run(Runnable::run);
        feed(dense, dome, 2);
        dense.assertBooksClose();
        assertEquals(p.collapsedKg, dense.pdc.collapsedKg, 1e-9 * p.collapsedKg, "the same solids");
        assertTrue(dense.pdc.bookedKg > 0, "the dome shortcut books a dense deposit");
        assertPublished(dense);
        double denseFar = 0;
        for (me.alex4386.typhon.core.platform.BlockKind k : me.alex4386.typhon.core.platform.BlockKind.values()) denseFar = Math.max(denseFar, farthest(dense, k));
        assertTrue(denseFar > 0 && denseFar < 200, "near the vent: " + denseFar + " blocks");
        assertTrue(ashFar > denseFar, "surge ash at " + ashFar + " blocks, beyond the dense deposit's edge at " + denseFar);
        System.out.printf("partial collapse %.3f of %.3g kg/s at %.0f m, %.2f kg/m³, %.0f K, solids %.3f: %.4g kg collapsed, booked %.4g dense and %.4g "
                        + "from the surge, %.4g under water, %.4g lofted, %.4g left, %.4g unsettled; surge ash to %.0f blocks; the dome's deposit to %.0f "
                        + "blocks (%.4g booked dense, %.4g from its surge)%n", column.column.collapseShare(), column.columnKgPerS, column.column.collapseM(),
                column.column.collapseDensity(), column.column.collapseTemperatureK(), column.column.collapseSolidsShare(), p.collapsedKg, p.bookedKg,
                p.surgeBookedKg, p.underWaterKg, p.loftedKg, p.leftKg, p.unsettledKg, ashFar, denseFar, dense.pdc.bookedKg, dense.pdc.surgeBookedKg);
    }

    @Test
    void aCollapseReachingTheSeaBooksItUnderWaterAndLetsOutItsSteam() {
        // products P12d: the dense layer of a vesicular dome's collapse runs into water 8 blocks east of the vent; what enters
        // it is booked under water and boils v_e of its heat into steam (Dufek et al. 2007 eq. 6), let out as H2O there
        me.alex4386.typhon.core.physics.VentOutput dome = new me.alex4386.typhon.core.physics.VentOutput();
        dome.pdcKgPerS = 3e7;
        dome.domeCollapseKgPerS = dome.pdcKgPerS;
        dome.exitTemperatureK = 1273.15;
        dome.grainMedianM = 5e-4;
        dome.grainSigmaPhi = 2;
        dome.porosity = 0.4;
        Run run = new Run(Runnable::run);
        run.wetFromX = 8;
        feed(run, dome, 2);
        run.assertBooksClose();
        Pdc p = run.pdc;
        assertEquals(0, p.inFlightKg(), 1e-9 * p.collapsedKg, "all booked");
        assertTrue(p.underWaterKg > 0, "some of it entered the water");
        me.alex4386.typhon.core.physics.ConduitConfig config = new me.alex4386.typhon.core.physics.ConduitConfig();
        double perKg = me.alex4386.typhon.core.products.pdc.Littoral.steamPerKg(config.clastHeatCapacityJPerKgK, 1000, 15);
        assertEquals(perKg * p.underWaterKg, p.steamKg, 1e-9 * p.steamKg, "the steam of what entered the water, eq. 6");
        assertEquals(p.steamKg, run.steamKg, 1e-12 * p.steamKg, "all of it let out as H2O");
        double heat = p.underWaterKg * config.clastHeatCapacityJPerKgK * (1000 - 15);
        assertEquals((1 - me.alex4386.typhon.core.products.pdc.Littoral.STEAM_EFFICIENCY) * heat, p.waterHeatJ, 1e-9 * heat, "the rest to the water");
        assertEquals(p.littoralBlasts, run.blasts.size(), "each blast was told");
        for (PlumbingEvent.LittoralBlast b : run.blasts) {
            assertEquals("main", b.vent());
            assertTrue(b.x() >= 8 && b.steamKgPerS() > 0 && b.areaM2() > 0, "over the water: " + b);
        }
        System.out.printf("into the sea: %.4g kg collapsed, %.4g under water, %.4g dense on land, %.4g from the surge, %.4g lofted; steam %.4g kg, "
                + "%.4g J to the water; %d littoral blasts%s%n", p.collapsedKg, p.underWaterKg, p.bookedKg, p.surgeBookedKg, p.loftedKg, p.steamKg,
                p.waterHeatJ, run.blasts.size(), run.blasts.isEmpty() ? "" : ", first " + run.blasts.get(0));

        // the same collapse of dense clasts (no pores): booked under water as well, no steam, no blast, all its heat to the water
        dome.porosity = 0;
        Run dense = new Run(Runnable::run);
        dense.wetFromX = 8;
        feed(dense, dome, 2);
        dense.assertBooksClose();
        assertEquals(p.underWaterKg, dense.pdc.underWaterKg, 1e-9 * p.underWaterKg, "the same flow");
        assertEquals(0, dense.steamKg);
        assertEquals(0, dense.pdc.littoralBlasts);
        assertEquals(dense.pdc.underWaterKg * config.clastHeatCapacityJPerKgK * (1000 - 15), dense.pdc.waterHeatJ, 1e-9 * dense.pdc.waterHeatJ);
    }

    /** A worker that sleeps before it runs what it is given: results come back later than the tick that asked. */
    static final class Slow implements Executor {
        @Override
        public void execute(Runnable command) {
            Thread t = new Thread(() -> {
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
                command.run();
            });
            t.setDaemon(true);
            t.start();
        }
    }

    @Test
    void theLedgerIsTheSameWithASlowAndAFastWorker() {
        Run fast = new Run(Runnable::run, true), slow = new Run(new Slow(), true);
        pelean(fast, 0.25);
        pelean(slow, 0.25);
        fast.settle(() -> {});
        slow.settle(() -> {});
        assertEquals(fast.pdc.phases, slow.pdc.phases);
        assertEquals(fast.pdc.phasesMerged, slow.pdc.phasesMerged);
        assertEquals(fast.pdc.collapsedKg, slow.pdc.collapsedKg);
        assertEquals(fast.pdc.bookedKg, slow.pdc.bookedKg);
        assertEquals(fast.pdc.surgeBookedKg, slow.pdc.surgeBookedKg);
        assertEquals(fast.pdc.loftedKg, slow.pdc.loftedKg);
        assertEquals(fast.pdc.leftKg, slow.pdc.leftKg);
        assertEquals(fast.pdc.unsettledKg, slow.pdc.unsettledKg);
        assertEquals(fast.pdc.cellsBooked, slow.pdc.cellsBooked);
        List<String> a = layers(fast), b = layers(slow);
        assertTrue(!a.isEmpty());
        assertEquals(a, b, "the same layers, bit for bit");
        // the passages' alterations (products P13b): the same ops on the same blocks
        assertTrue(fast.world.alterations.size() > 0, "alterations were made");
        assertEquals(java.util.Arrays.toString(fast.pdc.altered), java.util.Arrays.toString(slow.pdc.altered));
        assertEquals(ops(fast), ops(slow), "the same alterations");
    }

    /** The alterations the world was given, as text, sorted. */
    static List<String> ops(Run run) {
        List<String> out = new ArrayList<>();
        for (int[] a : run.world.alterations) out.add(a[0] + "," + a[1] + "," + a[2] + ":" + me.alex4386.typhon.core.express.Alteration.of(a[3]));
        java.util.Collections.sort(out);
        return out;
    }

    /**
     * Products P13b: a partial collapse over ground with recorded tree columns queues TOPPLE at every tree under a
     * published passage, which falls where {@code TreeFall} says so, the heat's op there, and CHAR on the blocks its hot
     * deposit raises. The ledger and the books are the same bit for bit as without the alterations.
     */
    @Test
    void aCollapseOverTreesTopplesThemWhereTreeFallSaysAndCharsWhatItBuries() {
        me.alex4386.typhon.core.physics.VentOutput column = partialCollapse();
        Run plain = new Run(Runnable::run);
        feed(plain, column, 2);
        Run run = new Run(Runnable::run, true);
        String[] woods = {"minecraft:oak_log", "minecraft:spruce_log", "minecraft:birch_log", "minecraft:acacia_log", "minecraft:jungle_log"};
        int[][] rays = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, 1}, {1, -1}, {-1, -1}};
        int n = 0;
        for (int r = 6; r < HALF - 8; r += 6) {
            for (int[] d : rays) run.world.trees.put(me.alex4386.typhon.core.platform.Keys.column(d[0] * r, d[1] * r), woods[n++ % woods.length]);
        }
        feed(run, column, 2);
        run.assertBooksClose();

        // the ledger and the books are as without the alterations
        Pdc a = plain.pdc, b = run.pdc;
        assertEquals(a.collapsedKg, b.collapsedKg);
        assertEquals(a.bookedKg, b.bookedKg);
        assertEquals(a.surgeBookedKg, b.surgeBookedKg);
        assertEquals(a.underWaterKg, b.underWaterKg);
        assertEquals(a.loftedKg, b.loftedKg);
        assertEquals(a.leftKg, b.leftKg);
        assertEquals(a.unsettledKg, b.unsettledKg);
        assertEquals(a.heatJ, b.heatJ);
        assertEquals(a.cellsBooked, b.cellsBooked);
        assertEquals(layers(plain), layers(run), "the same layers, bit for bit");
        assertEquals(0, plain.world.alterations.size(), "no alterations without the writer");

        // TOPPLE at every tree under a passage, on the block over the ground; decided by TreeFall there
        int topple = me.alex4386.typhon.core.express.Alteration.TOPPLE.ordinal(), charOp = me.alex4386.typhon.core.express.Alteration.CHAR.ordinal();
        java.util.Set<Long> toppled = new java.util.HashSet<>();
        for (int[] op : run.world.alterations) {
            if (op[3] != topple) continue;
            toppled.add(me.alex4386.typhon.core.platform.Keys.column(op[0], op[2]));
            // over the test world's ground (its top is VENT_Y); past it the floor is the terrain's
            if (Math.max(Math.abs(op[0]), Math.abs(op[2])) < HALF) assertTrue(op[1] >= PlumbingRig.VENT_Y + 1, "over the ground: " + op[1]);
        }
        int under = 0;
        for (long key : run.world.trees.keySet()) {
            int x = me.alex4386.typhon.core.platform.Keys.columnX(key), z = me.alex4386.typhon.core.platform.Keys.columnZ(key);
            if (run.view.passage(x, z) == null) continue;
            under++;
            assertTrue(toppled.contains(key), "a tree under a passage was asked about at " + x + "," + z);
            assertTrue(run.world.felled.containsKey(key) || run.world.stood.contains(key), "decided at " + x + "," + z);
        }
        assertTrue(under > 0, "trees under the current");
        assertTrue(!run.world.felled.isEmpty(), "some trees fell: " + run.world.felled.size() + " of " + under);
        for (var e : run.world.felled.entrySet()) {
            int x = me.alex4386.typhon.core.platform.Keys.columnX(e.getKey()), z = me.alex4386.typhon.core.platform.Keys.columnZ(e.getKey());
            // a tree on a ray from the vent falls away from it (the current spreads outward over flat ground)
            int sx = e.getValue().stepX(), sz = e.getValue().stepZ();
            assertTrue(sx * x + sz * z > 0, "felled outward at " + x + "," + z + ": " + e.getValue());
        }
        // the heat's op with each TOPPLE (a current hotter than 60 °C)
        int heat = run.world.altered(me.alex4386.typhon.core.express.Alteration.KILL_TREE.ordinal())
                + run.world.altered(me.alex4386.typhon.core.express.Alteration.BURN_TREE.ordinal());
        assertEquals(run.world.altered(topple), heat, "the heat's op on each column the current passed");
        // CHAR on blocks the hot deposit raised: deposit blocks now, over the ground
        int chars = 0;
        for (int[] op : run.world.alterations) {
            if (op[3] != charOp) continue;
            chars++;
            if (Math.max(Math.abs(op[0]), Math.abs(op[2])) >= HALF) continue;
            assertTrue(op[1] >= PlumbingRig.VENT_Y + 1, "over the ground: " + op[1]);
            me.alex4386.typhon.core.platform.BlockKind k = run.world.kind(op[0], op[1], op[2]);
            assertTrue(k != me.alex4386.typhon.core.platform.BlockKind.AIR, "buried by the deposit at " + op[0] + "," + op[1] + "," + op[2] + ": " + k);
        }
        assertTrue(chars > 0, "the 1000 °C deposit chars what it buries");
        assertEquals(b.altered[topple], run.world.altered(topple));
        System.out.printf("trees: %d under the current, %d felled, %d standing; %d TOPPLE, %d heat, %d CHAR ops%n", under, run.world.felled.size(),
                run.world.stood.size(), run.world.altered(topple), heat, chars);
    }

    @Test
    void aFlowOverClosedChunksIsBookedAndItsBlocksWrittenWhenTheyLoad() {
        Run run = new Run(Runnable::run);
        int chunks = HALF >> 4;
        for (int cx = -chunks; cx < chunks; cx++) for (int cz = -chunks; cz < chunks; cz++) run.world.unloadChunk(cx, cz);
        pelean(run, 0.5);
        run.settle(() -> {});
        run.assertBooksClose();
        assertTrue(run.pdc.bookedKg > 0, "booked with its chunks closed");
        long owed = run.ledger.owedBlocks();
        assertTrue(owed > 0, "its blocks are owed");
        assertEquals(0, run.ledger.blocksWritten, "none written while closed");
        for (int cx = -chunks; cx < chunks; cx++) {
            for (int cz = -chunks; cz < chunks; cz++) {
                run.world.loadChunk(cx, cz);
                run.ledger.columnLoaded(cx, cz);
            }
        }
        for (int i = 0; i < 20 && run.ledger.owedBlocks() > 0; i++) run.step();
        assertEquals(0, run.ledger.owedBlocks(), "written on load");
        assertEquals(owed, run.ledger.blocksWritten);
        System.out.printf("%d blocks owed while closed, written on load%n", owed);
    }
}
