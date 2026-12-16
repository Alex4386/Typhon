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
        /** The writer's budget a step (world.blockWrites). */
        int blockWrites = 1_000_000;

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
            /**
             * The host's side of the glass (products P13c): the record of placed glass, where a WRECK applied takes the glass
             * out as a host's report does; and the passages seen at the columns with glass each time ops came.
             */
            me.alex4386.typhon.core.products.pdc.Windows glass;
            final java.util.Map<Long, List<Seen>> passages = new java.util.LinkedHashMap<>();
            /** The floors beside each column with glass as the step began (x+1, x−1, z+1, z−1): what the booking read. */
            final java.util.Map<Long, int[]> floors = new java.util.HashMap<>();

            void stepBegins() {
                for (long key : passages.keySet()) {
                    int x = me.alex4386.typhon.core.platform.Keys.columnX(key), z = me.alex4386.typhon.core.platform.Keys.columnZ(key);
                    floors.put(key, new int[] {Run.this.floorY(x + 1, z), Run.this.floorY(x - 1, z), Run.this.floorY(x, z + 1), Run.this.floorY(x, z - 1)});
                }
            }

            @Override
            public void alter(int n, int[] xs, int[] ys, int[] zs, byte[] ops) {
                super.alter(n, xs, ys, zs, ops);
                for (var e : passages.entrySet()) {
                    var c = view.passage(me.alex4386.typhon.core.platform.Keys.columnX(e.getKey()), me.alex4386.typhon.core.platform.Keys.columnZ(e.getKey()));
                    List<Seen> seen = e.getValue();
                    if (c != null && (seen.isEmpty() || seen.get(seen.size() - 1).c() != c)) seen.add(new Seen(c, floors.get(e.getKey())));
                }
                for (int i = 0; i < n && glass != null; i++) {
                    if (ops[i] != me.alex4386.typhon.core.express.Alteration.WRECK.ordinal()) continue;
                    int[] left = glass.at(xs[i], zs[i]);
                    if (left == null) continue;
                    int y = ys[i];
                    glass.column(xs[i], zs[i], java.util.Arrays.stream(left).filter(g -> me.alex4386.typhon.core.products.pdc.Windows.y(g) != y).toArray());
                }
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
            world.stepBegins();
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
            writer.newTick(blockWrites);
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
        // the heat's op with each TOPPLE where the current was hotter than 60 °C; the surge's fringe may pass cooler and
        // leave none (owner decision of 2026-12-16)
        java.util.Map<Long, Integer> heatOps = heatOps(run);
        int heat = heatOps.values().stream().mapToInt(Integer::intValue).sum(), hot = 0;
        for (long key : toppled) {
            int x = me.alex4386.typhon.core.platform.Keys.columnX(key), z = me.alex4386.typhon.core.platform.Keys.columnZ(key);
            if (!hotterThanPlants(run.view.passage(x, z))) continue;
            hot++;
            assertTrue(heatOps.containsKey(key), "the heat's op on a column a current hotter than 60 °C passed: " + x + "," + z);
        }
        assertTrue(hot > 0, "hot passages");
        assertTrue(toppled.containsAll(heatOps.keySet()), "a heat's op only with a TOPPLE");
        assertTrue(heat <= run.world.altered(topple), "at most one heat's op a TOPPLE");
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
        System.out.printf("trees: %d under the current, %d felled, %d standing; %d TOPPLE (%d columns, %d hotter than 60 C), %d heat, %d CHAR ops%n",
                under, run.world.felled.size(), run.world.stood.size(), run.world.altered(topple), toppled.size(), hot, heat, chars);
    }

    /** Whether a passage had a layer hotter than {@link me.alex4386.typhon.core.geo.EffectRules#PLANT_C} (60 °C). */
    static boolean hotterThanPlants(me.alex4386.typhon.core.field.FieldView.Current c) {
        if (c == null) return false;
        double t = Double.NEGATIVE_INFINITY;
        if (c.denseArrivalS() == c.denseArrivalS()) t = Math.max(t, c.denseC());
        if (c.surgeArrivalS() == c.surgeArrivalS()) t = Math.max(t, c.surgeC());
        return t > me.alex4386.typhon.core.geo.EffectRules.PLANT_C;
    }

    /** The heat's ops handed over (KILL_TREE or BURN_TREE), by column. */
    static java.util.Map<Long, Integer> heatOps(Run run) {
        int kill = me.alex4386.typhon.core.express.Alteration.KILL_TREE.ordinal(), burn = me.alex4386.typhon.core.express.Alteration.BURN_TREE.ordinal();
        java.util.Map<Long, Integer> out = new java.util.HashMap<>();
        for (int[] op : run.world.alterations)
            if (op[3] == kill || op[3] == burn) out.merge(me.alex4386.typhon.core.platform.Keys.column(op[0], op[2]), 1, Integer::sum);
        return out;
    }

    /**
     * Two collapses over the same ground while the writer has no room: a column whose ops still wait gets no second entry.
     * The queue holds one entry a column, so it is bounded by the ground the currents reached, not by how often they
     * passed (products P13b), and each column gets one TOPPLE and one heat's op.
     */
    @Test
    void passagesOverAColumnWhoseOpsStillWaitJoinItsEntry() {
        me.alex4386.typhon.core.physics.VentOutput column = partialCollapse();
        Run run = new Run(Runnable::run, true);
        run.blockWrites = 0;
        me.alex4386.typhon.core.physics.ConduitConfig config = new me.alex4386.typhon.core.physics.ConduitConfig();
        int[] pending = new int[2];
        for (int pass = 0; pass < 2; pass++) {
            ConduitState c = new ConduitState("main", 0, PlumbingRig.VENT_Y, 0, ConduitState.SOURCE, new Still(), config);
            for (int i = 0; i < 2; i++) {
                run.clock += DT;
                run.pdc.step(PlumbingRig.UID, c, column, config, DT, PlumbingRig.SCALE);
                run.step();
            }
            for (int i = 0; i < 10_000 && run.pdc.busy(); i++) {
                run.clock += DT;
                run.step();
            }
            pending[pass] = run.pdc.pendingAlterations();
        }
        assertEquals(0, run.world.alterations.size(), "nothing handed over without room");
        assertTrue(pending[0] > 0, "the first collapse queued ops");
        run.blockWrites = 1_000_000;
        for (int i = 0; i < 1000 && run.pdc.pendingAlterations() > 0; i++) run.step();
        assertEquals(0, run.pdc.pendingAlterations());
        int topple = me.alex4386.typhon.core.express.Alteration.TOPPLE.ordinal();
        java.util.Map<Long, Integer> perColumn = new java.util.HashMap<>();
        for (int[] op : run.world.alterations) if (op[3] == topple) perColumn.merge(me.alex4386.typhon.core.platform.Keys.column(op[0], op[2]), 1, Integer::sum);
        long twice = perColumn.values().stream().filter(v -> v > 1).count();
        // one heat's op a column where a current hotter than 60 °C passed; the surge's fringe may pass cooler and leave none
        // (owner decision of 2026-12-16)
        java.util.Map<Long, Integer> heatOps = heatOps(run);
        int hot = 0;
        for (long key : perColumn.keySet()) {
            int x = me.alex4386.typhon.core.platform.Keys.columnX(key), z = me.alex4386.typhon.core.platform.Keys.columnZ(key);
            if (!hotterThanPlants(run.view.passage(x, z))) continue;
            hot++;
            assertTrue(heatOps.containsKey(key), "the heat's op on a column a current hotter than 60 °C passed: " + x + "," + z);
        }
        System.out.printf("ops waiting: %d after one collapse, %d after two; %d columns, %d hotter than 60 C, %d with a heat's op%n", pending[0],
                pending[1], perColumn.size(), hot, heatOps.size());
        assertEquals(0, twice, "one TOPPLE a column");
        assertTrue(hot > 0, "hot passages");
        assertTrue(perColumn.keySet().containsAll(heatOps.keySet()), "a heat's op only with a TOPPLE");
        assertTrue(heatOps.values().stream().allMatch(v -> v == 1), "one heat's op a column");
        assertTrue(run.pdc.altered[topple] == perColumn.size());
    }

    /**
     * Whether a published passage breaks the glass of a window entry at (x, z), by the rule the plan states (products P13c):
     * the face looking into a layer's flow is shown, and that layer's mean load over the face, the face's height counted
     * over the floor in front at 1 m a block, passes {@code Glass.breakPa} at its temperature.
     */
    /** A passage seen at a column with glass, and the floors beside it (x+1, x−1, z+1, z−1) as it was booked. */
    record Seen(me.alex4386.typhon.core.field.FieldView.Current c, int[] floors) {}

    static boolean breaksGlass(Seen seen, int entry) {
        me.alex4386.typhon.core.field.FieldView.Current c = seen.c();
        if (c == null) return false;
        int y = me.alex4386.typhon.core.products.pdc.Windows.y(entry), faces = me.alex4386.typhon.core.products.pdc.Windows.faces(entry);
        me.alex4386.typhon.core.products.pdc.Impact.Profile[] layers = {me.alex4386.typhon.core.products.pdc.TreeFall.dense(c),
                me.alex4386.typhon.core.products.pdc.TreeFall.surge(c)};
        float[][] vectors = {{c.denseX(), c.denseZ()}, {c.surgeX(), c.surgeZ()}};
        double[] temps = {c.denseC(), c.surgeC()};
        for (int i = 0; i < 2; i++) {
            if (layers[i] == null) continue;
            var to = me.alex4386.typhon.core.products.pdc.TreeFall.direction(vectors[i][0], vectors[i][1]);
            if (to == null || (faces & me.alex4386.typhon.core.products.pdc.Windows.face(-to.stepX(), -to.stepZ())) == 0) continue;
            // the column in front, upstream: x−1 for a flow toward +x
            int ground = seen.floors()[to.stepX() > 0 ? 1 : to.stepX() < 0 ? 0 : to.stepZ() > 0 ? 3 : 2];
            if (y <= ground) continue;
            double h0 = y - ground - 1;
            if (me.alex4386.typhon.core.products.pdc.Glass.breaks(layers[i].loadPa(h0, h0 + 1), temps[i])) return true;
        }
        return false;
    }

    /**
     * Products P13c: walls with glass stand on four rays from the vent. On +x the panes run along z and on +z the glass is
     * whole blocks: both show a face to the vent. On −x and −z the panes run along the ray: only their edges meet the
     * flow. WRECK goes only on glass whose face toward the flow carries more than its breaking load, on every such glass,
     * and once. The glass of each WRECK applied is booked into its column: the deposits there are thicker than in a run
     * without the glass by just that, the rest of the ledger is the same, and the books close.
     */
    @Test
    void aCollapseBreaksTheGlassFacingItsFlowAndBooksItInTheDeposit() {
        me.alex4386.typhon.core.physics.VentOutput column = partialCollapse();
        Run plain = new Run(Runnable::run, true);
        feed(plain, column, 2);
        Run run = new Run(Runnable::run, true);
        me.alex4386.typhon.core.products.pdc.Windows windows = new me.alex4386.typhon.core.products.pdc.Windows();
        run.pdc.windows(windows);
        run.world.glass = windows;
        run.writer.receipt(BlockWriter.ALTER, run.pdc::receipt);
        int w = me.alex4386.typhon.core.products.pdc.Windows.WEST, e = me.alex4386.typhon.core.products.pdc.Windows.EAST,
                s = me.alex4386.typhon.core.products.pdc.Windows.SOUTH, n = me.alex4386.typhon.core.products.pdc.Windows.NORTH;
        // per ray: its step and what its glass shows; at each wall glass 1, 2 and 3 blocks over the ground, and one 40 up
        int[][] rays = {{1, 0, w | e, 1}, {0, 1, me.alex4386.typhon.core.products.pdc.Windows.ALL, 0}, {-1, 0, s | n, 1}, {0, -1, w | e, 1}};
        java.util.Map<Long, int[]> walls = new java.util.LinkedHashMap<>();
        for (int r = 9; r < HALF - 8; r += 12) {
            for (int[] ray : rays) {
                int[] glass = new int[4];
                int[] heights = {1, 2, 3, 40};
                for (int i = 0; i < 4; i++)
                    glass[i] = me.alex4386.typhon.core.products.pdc.Windows.entry(PlumbingRig.VENT_Y + heights[i], ray[2], ray[3] == 1);
                windows.column(ray[0] * r, ray[1] * r, glass);
                walls.put(me.alex4386.typhon.core.platform.Keys.column(ray[0] * r, ray[1] * r), glass);
                run.world.passages.put(me.alex4386.typhon.core.platform.Keys.column(ray[0] * r, ray[1] * r), new ArrayList<>());
            }
        }
        feed(run, column, 2);
        for (int i = 0; i < 100 && run.pdc.pendingWrecks() > 0; i++) run.step();
        assertEquals(0, run.pdc.pendingWrecks(), "every WRECK applied and booked");
        run.assertBooksClose();

        // WRECK only at glass a passage there breaks by the rule, once each; and at every glass one breaks
        int wreck = me.alex4386.typhon.core.express.Alteration.WRECK.ordinal();
        java.util.Set<String> wrecked = new java.util.HashSet<>();
        for (int[] op : run.world.alterations) {
            if (op[3] != wreck) continue;
            assertTrue(wrecked.add(op[0] + "," + op[1] + "," + op[2]), "once at " + op[0] + "," + op[1] + "," + op[2]);
            int[] glass = walls.get(me.alex4386.typhon.core.platform.Keys.column(op[0], op[2]));
            assertNotNull(glass, "at a wall: " + op[0] + "," + op[2]);
            int entry = Integer.MIN_VALUE;
            for (int g : glass) if (me.alex4386.typhon.core.products.pdc.Windows.y(g) == op[1]) entry = g;
            assertTrue(entry != Integer.MIN_VALUE, "at its glass: " + op[1]);
            assertTrue(op[0] >= 0 && op[2] >= 0, "only the glass facing the vent: " + op[0] + "," + op[2]);
        }
        int facing = 0, held = 0;
        for (var wall : walls.entrySet()) {
            int x = me.alex4386.typhon.core.platform.Keys.columnX(wall.getKey()), z = me.alex4386.typhon.core.platform.Keys.columnZ(wall.getKey());
            List<Seen> seen = run.world.passages.get(wall.getKey());
            for (int g : wall.getValue()) {
                String at = x + "," + me.alex4386.typhon.core.products.pdc.Windows.y(g) + "," + z;
                boolean breaks = false;
                for (Seen c : seen) breaks |= breaksGlass(c, g);
                assertEquals(breaks, wrecked.contains(at), "WRECK where a passage breaks the glass by the rule, and only there: " + at + ", " + seen.size()
                        + " passages");
                if (x >= 0 && z >= 0 && !seen.isEmpty()) {
                    facing++;
                    if (!breaks) held++;
                }
            }
        }
        assertTrue(!wrecked.isEmpty(), "glass facing the flow broke");
        assertTrue(held > 0, "and some held: " + held + " of " + facing);
        assertEquals(wrecked.size(), run.pdc.windowsBroken);
        assertEquals(wrecked.size(), run.pdc.altered[wreck]);

        // the PDC's own books are as without the glass; the glass is booked on top of its column's deposit
        Pdc a = plain.pdc, b = run.pdc;
        assertEquals(a.collapsedKg, b.collapsedKg);
        assertEquals(a.bookedKg, b.bookedKg);
        assertEquals(a.surgeBookedKg, b.surgeBookedKg);
        assertEquals(a.leftKg, b.leftKg);
        double mpb = PlumbingRig.SCALE.metresPerBlock(), glassM = 0;
        for (String at : wrecked) {
            String[] p = at.split(",");
            int x = Integer.parseInt(p[0]), z = Integer.parseInt(p[2]);
            int[] glass = walls.get(me.alex4386.typhon.core.platform.Keys.column(x, z));
            boolean pane = me.alex4386.typhon.core.products.pdc.Windows.pane(glass[0]);
            glassM += (pane ? me.alex4386.typhon.core.products.pdc.Glass.PANE_SHARE : me.alex4386.typhon.core.products.pdc.Glass.BLOCK_SHARE) * mpb;
        }
        assertEquals(glassM * mpb * mpb * me.alex4386.typhon.core.products.pdc.Glass.DENSITY, b.wreckedKg, 1e-9 * b.wreckedKg, "the glass booked (kg)");
        double extraM = 0;
        for (int x = -HALF; x < HALF; x++) {
            for (int z = -HALF; z < HALF; z++) {
                DepositGround.Column ga = entry(plain, x, z), gb = entry(run, x, z);
                double ta = ga == null ? 0 : ga.totalM(), tb = gb == null ? 0 : gb.totalM();
                if (walls.containsKey(me.alex4386.typhon.core.platform.Keys.column(x, z))) extraM += tb - ta;
                else assertEquals(ta, tb, "the same deposit away from the walls at " + x + "," + z);
            }
        }
        assertEquals(glassM, extraM, 1e-4 * glassM, "the walls' columns hold their glass besides the deposit (m)");
        System.out.printf("glass: %d broken of %d facing the flow under a passage (%d held); %.4g kg booked as debris%n", wrecked.size(), facing, held,
                b.wreckedKg);
    }

    /** {@link #breaksGlass} for any class of {@code Walls}: the entry's own class decides the pressure. */
    static boolean breaksBlock(Seen seen, int entry) {
        me.alex4386.typhon.core.field.FieldView.Current c = seen.c();
        if (c == null) return false;
        int y = me.alex4386.typhon.core.products.pdc.Windows.y(entry), faces = me.alex4386.typhon.core.products.pdc.Windows.faces(entry),
                kind = me.alex4386.typhon.core.products.pdc.Windows.kind(entry);
        me.alex4386.typhon.core.products.pdc.Impact.Profile[] layers = {me.alex4386.typhon.core.products.pdc.TreeFall.dense(c),
                me.alex4386.typhon.core.products.pdc.TreeFall.surge(c)};
        float[][] vectors = {{c.denseX(), c.denseZ()}, {c.surgeX(), c.surgeZ()}};
        double[] temps = {c.denseC(), c.surgeC()};
        for (int i = 0; i < 2; i++) {
            if (layers[i] == null) continue;
            var to = me.alex4386.typhon.core.products.pdc.TreeFall.direction(vectors[i][0], vectors[i][1]);
            if (to == null || (faces & me.alex4386.typhon.core.products.pdc.Windows.face(-to.stepX(), -to.stepZ())) == 0) continue;
            int ground = seen.floors()[to.stepX() > 0 ? 1 : to.stepX() < 0 ? 0 : to.stepZ() > 0 ? 3 : 2];
            if (y <= ground) continue;
            double h0 = y - ground - 1;
            if (me.alex4386.typhon.core.products.pdc.Walls.breaks(kind, layers[i].loadPa(h0, h0 + 1), temps[i])) return true;
        }
        return false;
    }

    /**
     * Products P13 (Spence et al. 2005 Table 7): on four rays from the vent stand a wooden door, a terracotta in-fill block, a
     * tuff block and a basalt block, each 1 block over the ground, and the same 2 blocks up. The doors on +x and +z face the
     * vent; on −x and −z they meet the flow edge-on. WRECK goes on every block whose class's pressure a passage passes on its
     * face toward the flow, and only there, once. Masonry is booked whole into its column; a door leaves nothing.
     */
    @Test
    void aCollapseBreaksDoorsAndMasonryByTheirClassAndBooksTheRubble() {
        me.alex4386.typhon.core.physics.VentOutput column = partialCollapse();
        Run plain = new Run(Runnable::run, true);
        feed(plain, column, 2);
        Run run = new Run(Runnable::run, true);
        me.alex4386.typhon.core.products.pdc.Windows windows = new me.alex4386.typhon.core.products.pdc.Windows();
        run.pdc.windows(windows);
        run.world.glass = windows;
        run.writer.receipt(BlockWriter.ALTER, run.pdc::receipt);
        int all = me.alex4386.typhon.core.products.pdc.Windows.ALL;
        int[] kinds = {me.alex4386.typhon.core.products.pdc.Walls.DOOR, me.alex4386.typhon.core.products.pdc.Walls.INFILL,
                me.alex4386.typhon.core.products.pdc.Walls.TUFF, me.alex4386.typhon.core.products.pdc.Walls.VOLCANIC};
        // per ray: its step and the faces of its doors (facing along the ray on +x and +z, across it on −x and −z)
        int[][] rays = {{1, 0, me.alex4386.typhon.core.products.pdc.Walls.doorFaces(true, false)},
                {0, 1, me.alex4386.typhon.core.products.pdc.Walls.doorFaces(false, false)},
                {-1, 0, me.alex4386.typhon.core.products.pdc.Walls.doorFaces(false, false)},
                {0, -1, me.alex4386.typhon.core.products.pdc.Walls.doorFaces(true, false)}};
        java.util.Map<Long, int[]> walls = new java.util.LinkedHashMap<>();
        for (int[] ray : rays) {
            for (int k = 0, r = 9; k < kinds.length; k++, r += 3) {
                int faces = kinds[k] == me.alex4386.typhon.core.products.pdc.Walls.DOOR ? ray[2] : all;
                int[] blocks = new int[2];
                for (int h = 0; h < 2; h++) blocks[h] = me.alex4386.typhon.core.products.pdc.Windows.entry(PlumbingRig.VENT_Y + 1 + h, faces, kinds[k]);
                long key = me.alex4386.typhon.core.platform.Keys.column(ray[0] * r, ray[1] * r);
                windows.column(ray[0] * r, ray[1] * r, blocks);
                walls.put(key, blocks);
                run.world.passages.put(key, new ArrayList<>());
            }
        }
        feed(run, column, 2);
        for (int i = 0; i < 100 && run.pdc.pendingWrecks() > 0; i++) run.step();
        assertEquals(0, run.pdc.pendingWrecks(), "every WRECK applied and booked");
        run.assertBooksClose();

        int wreck = me.alex4386.typhon.core.express.Alteration.WRECK.ordinal();
        java.util.Set<String> wrecked = new java.util.HashSet<>();
        for (int[] op : run.world.alterations) {
            if (op[3] != wreck) continue;
            assertTrue(wrecked.add(op[0] + "," + op[1] + "," + op[2]), "once at " + op[0] + "," + op[1] + "," + op[2]);
            assertNotNull(walls.get(me.alex4386.typhon.core.platform.Keys.column(op[0], op[2])), "at a wall: " + op[0] + "," + op[2]);
        }
        int[] broken = new int[8], underPassage = new int[8];
        double rubbleM = 0, rubbleKg = 0, mpb = PlumbingRig.SCALE.metresPerBlock();
        for (var wall : walls.entrySet()) {
            int x = me.alex4386.typhon.core.platform.Keys.columnX(wall.getKey()), z = me.alex4386.typhon.core.platform.Keys.columnZ(wall.getKey());
            List<Seen> seen = run.world.passages.get(wall.getKey());
            for (int g : wall.getValue()) {
                String at = x + "," + me.alex4386.typhon.core.products.pdc.Windows.y(g) + "," + z;
                boolean breaks = false;
                for (Seen c : seen) breaks |= breaksBlock(c, g);
                assertEquals(breaks, wrecked.contains(at), "WRECK where a passage breaks the block by its class, and only there: " + at);
                int kind = me.alex4386.typhon.core.products.pdc.Windows.kind(g);
                if (!seen.isEmpty()) underPassage[kind]++;
                if (breaks) {
                    broken[kind]++;
                    double share = me.alex4386.typhon.core.products.pdc.Walls.share(kind);
                    rubbleM += share * mpb;
                    rubbleKg += share * mpb * mpb * mpb * me.alex4386.typhon.core.products.pdc.Walls.density(kind);
                }
            }
        }
        assertEquals(wrecked.size(), run.pdc.wallsBroken);
        assertEquals(0, run.pdc.windowsBroken, "no glass here");
        assertEquals(rubbleKg, run.pdc.wreckedKg, 1e-9 * Math.max(1, rubbleKg), "the rubble booked (kg)");
        Pdc a = plain.pdc, b = run.pdc;
        assertEquals(a.bookedKg, b.bookedKg);
        assertEquals(a.surgeBookedKg, b.surgeBookedKg);
        double extraM = 0;
        for (int x = -HALF; x < HALF; x++) {
            for (int z = -HALF; z < HALF; z++) {
                DepositGround.Column ga = entry(plain, x, z), gb = entry(run, x, z);
                double ta = ga == null ? 0 : ga.totalM(), tb = gb == null ? 0 : gb.totalM();
                if (walls.containsKey(me.alex4386.typhon.core.platform.Keys.column(x, z))) extraM += tb - ta;
                else assertEquals(ta, tb, "the same deposit away from the walls at " + x + "," + z);
            }
        }
        assertEquals(rubbleM, extraM, 1e-4 * Math.max(mpb, rubbleM), "the walls' columns hold their rubble besides the deposit (m)");
        System.out.printf("broken of those under a passage: door %d/%d, in-fill %d/%d, tuff %d/%d, basalt %d/%d; %.4g kg of rubble%n",
                broken[2], underPassage[2], broken[3], underPassage[3], broken[4], underPassage[4], broken[5], underPassage[5], rubbleKg);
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
