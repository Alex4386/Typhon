package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.lava.LavaWorld;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.products.BombField;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.testing.TerrainWorld;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** The plumbing's bombs land through the bomb field into the deposit ledger: books close, runs repeat, cones stand at their angle. */
class PlumbingBombsTest {
    /** Ground flat at the vent's top, no writer: owed blocks stay owed, so heights are the ledger's. */
    static final int TOP = PlumbingRig.VENT_Y + 1, R = 150;

    static final class Run implements BombField.World {
        final PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        final DepositLedger ledger;
        final BombField bombs;
        double clock;
        double splashM3, maxReachM;
        /** Columns lava was poured on, packed; and the splashed mass while the eruption ran (kg). */
        final java.util.Set<Long> splashColumns = new java.util.HashSet<>();
        double splashedWhileErupting;
        /**
         * Whether to follow how far from the vent the fountain's clots coalesce ({@link BombField#coalescingReachM}), and the
         * farthest it got while the eruption ran (m).
         */
        boolean trackReach;
        double coalescingReachM;
        /**
         * Wall time the bombs get per server tick (ns), as a server's slice gives them, and the ticks per step of the run; 0
         * nanoseconds: unlimited.
         */
        long bombNanosPerTick;
        int bombTicksPerStep = 1;
        /** The bombs' budget of a tick, reset each tick as the runtime's engines reset theirs. */
        private final StepBudget tickBudget = StepBudget.unlimited();
        /**
         * The vent's lava field ({@link #withLava}), or null: none, and no pond over the vent. Its ground is flat at the vent's
         * level and does not see the ramparts, which stay in {@link #ledger} alone (flag, of the test).
         */
        LavaField lava;
        TerrainWorld ground;
        /** Columns the vent's effused lava was fed at last step. */
        private final java.util.Set<Long> fed = new java.util.HashSet<>();
        /** Called after each step of {@link #erupt}, or null. */
        Consumer<Run> perStep;
        /** The conduit as the guided start opened it, before the run's walls changed it ({@link #erupt}). */
        me.alex4386.typhon.core.physics.ConduitInput opened;

        Run(Consumer<PlumbingRig> setup) {
            ledger = new DepositLedger(new WorldReads(new TestWorld()), null, new DepositLedger.Context() {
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
            });
            bombs = new BombField(ledger, this);
            rig.world.bombs(bombs);
            setup.accept(rig);
        }

        /**
         * The vent feeds a lava field, as a world's runtime does: the clots that coalesce and the effused lava go to it, and the
         * plumbing reads the lava standing over the vent from it, which the jet goes through (Wilson, Parfitt &amp; Head 1995).
         */
        Run withLava() {
            ground = new TerrainWorld((x, z) -> PlumbingRig.VENT_Y);
            LavaWorld world = new LavaWorld(new WorldReads(ground));
            LavaConfig config = new LavaConfig();
            config.maxCellUpdatesPerStep = config.maxBlocksPerStep = Integer.MAX_VALUE;
            lava = world.field(PlumbingRig.UID, "main", config, PlumbingRig.SCALE, rig.settings, 0, 0);
            rig.world.standingLava((x, z) -> lava.standingM(x, z));
            return this;
        }

        /** What the vent effused over the step, at its columns by their shares, as the hosts feed it; then the field's step. */
        private void stepLava(double dt) {
            if (lava == null) return;
            Plumbing p = rig.plumbing;
            Plumbing.Poll poll = p.poll("main");
            ConduitState c = p.conduit("main");
            double supply = c != null && c.system.erupting && poll.seconds() > 0
                    ? poll.tick().vent().lavaM3PerS() + poll.tick().vent().domeM3PerS() : 0;
            Magma magma = c != null && c.magma() != null ? c.magma() : Plumbing.defaultSupply();
            java.util.Set<Long> columns = new java.util.HashSet<>();
            if (supply > 0) {
                for (ConduitState.Source s : c.sources(PlumbingRig.SCALE.horizontalMetresPerBlock())) {
                    columns.add((long) s.x() << 32 | s.z() & 0xffffffffL);
                    lava.source(s.x(), s.z(), supply * s.share(), magma);
                }
            }
            for (long col : fed) if (!columns.contains(col)) lava.source((int) (col >> 32), (int) col, 0, magma);
            fed.clear();
            fed.addAll(columns);
            lava.lava.advance(ground, dt);
            lava.step(ground, dt);
        }

        Plumbing.GuidedStart erupt(Style style, double intensityKgPerS, double hours) {
            return erupt(style, intensityKgPerS, hours, Plumbing.defaultSupply(), false);
        }

        /** As {@link #erupt(Style, double, double)} from that magma; {@code keepMagma} erupts it as it is (a known eruption's). */
        Plumbing.GuidedStart erupt(Style style, double intensityKgPerS, double hours, Magma magma, boolean keepMagma) {
            Plumbing p = rig.plumbing;
            p.mode(ControlMode.GUIDED);
            Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, style, null, intensityKgPerS, hours * 3600,
                    magma, keepMagma);
            assertNotNull(start.conduit(), style + " is feasible here: " + start.solution());
            ConduitState c = start.conduit();
            opened = new me.alex4386.typhon.core.physics.ConduitInput(c.lengthM, c.radiusM, c.crustDensityKgPerM3, p.config, c.fissure());
            double dt = 30;
            for (int i = 0; i < hours * 3600 / dt; i++) {
                rig.tick(dt);
                clock += dt;
                if (bombNanosPerTick > 0) {
                    for (int t = 0; t < bombTicksPerStep; t++) {
                        tickBudget.reset(bombNanosPerTick);
                        bombs.step(clock, tickBudget);
                    }
                } else {
                    bombs.step(clock, StepBudget.unlimited());
                }
                stepLava(dt);
                maxReachM = Math.max(maxReachM, bombs.reachM(PlumbingRig.UID, "main"));
                double coalescing = trackReach ? bombs.coalescingReachM(PlumbingRig.UID, "main", BombField.JET) : Double.NaN;
                if (coalescing == coalescing) coalescingReachM = Math.max(coalescingReachM, coalescing);
                if (perStep != null) perStep.accept(this);
            }
            splashedWhileErupting = bombs.splashedKg;
            // the last passes land what is still owed (a budgeted run is read as it stands)
            for (int i = 0; i < 4 && bombNanosPerTick == 0 && bombs.busy(); i++) bombs.step(clock, StepBudget.unlimited());
            return start;
        }

        @Override
        public double surfaceY(int x, int z) {
            return TOP;
        }

        @Override
        public double waterBlocks(int x, int z) {
            return 0;
        }

        @Override
        public boolean splash(long uid, String vent, int x, int z, double volumeM3, Magma magma) {
            splashM3 += volumeM3;
            splashColumns.add((long) x << 32 | z & 0xffffffffL);
            if (lava != null) lava.add(x, z, volumeM3, magma);
            return true;
        }

        @Override
        public double clockS() {
            return clock;
        }

        @Override
        public double pondM(long uid, String vent, int x, int z) {
            return lava == null ? 0 : lava.meltM(x, z);
        }

        @Override
        public double drain(long uid, String vent, int x, int z) {
            return lava == null ? 0 : lava.drain(x, z);
        }

        /** Deposit over the flat ground per column (m), in a square around the vent. */
        double[][] heights() {
            double[][] h = new double[2 * R + 1][2 * R + 1];
            double mpb = PlumbingRig.SCALE.metresPerBlock();
            for (int x = -R; x <= R; x++) {
                for (int z = -R; z <= R; z++) {
                    DepositGround.Column g = ledger.stored(x, TOP - 1, z);
                    h[x + R][z + R] = g == null ? 0 : g.owed * mpb + g.residualM / g.blockM * mpb;
                }
            }
            return h;
        }
    }

    @Test
    void aStrombolianEruptionsBombsAreAllAccountedFor() {
        Run run = new Run(rig -> {});
        run.erupt(Style.STROMBOLIAN, Double.NaN, 2);
        BombField b = run.bombs;
        assertTrue(b.launchedKg > 0, "bombs were thrown");
        assertTrue(b.depositedKg + b.splashedKg > 0.5 * b.launchedKg, "most landed: " + b.depositedKg + " + " + b.splashedKg + " of " + b.launchedKg);
        assertEquals(b.launchedKg, b.depositedKg + b.splashedKg + b.airborneKg(), 1e-9 * b.launchedKg,
                "erupted = deposited + splashed + airborne");
        // what was booked as thickness is the deposited mass at the bulk density
        double bulk = run.rig.settings.get(Settings.CLAST_DENSITY) * run.rig.settings.get(Settings.BOMBS_PACKING);
        double m3 = 0;
        for (double[] row : run.heights()) for (double h : row) m3 += h * PlumbingRig.SCALE.columnAreaM2();
        double area = PlumbingRig.SCALE.columnAreaM2();
        assertEquals(b.depositedKg / bulk, run.ledger.bookedM * area, 1e-9 * m3, "the ledger was booked what was deposited");
        // the columns hold it in single precision, summed over thousands of passes
        assertEquals(b.depositedKg / bulk, m3, 1e-2 * m3, "the columns hold what was deposited");
    }

    @Test
    void twoRunsLandTheSameBombsBitForBit() {
        Run a = new Run(rig -> {}), b = new Run(rig -> {});
        a.erupt(Style.STROMBOLIAN, Double.NaN, 1);
        b.erupt(Style.STROMBOLIAN, Double.NaN, 1);
        assertEquals(a.bombs.depositedKg, b.bombs.depositedKg);
        assertEquals(a.bombs.splashedKg, b.bombs.splashedKg);
        double[][] ha = a.heights(), hb = b.heights();
        for (int i = 0; i < ha.length; i++) for (int j = 0; j < ha.length; j++) assertEquals(ha[i][j], hb[i][j], "column " + i + "," + j);
    }

    @Test
    void aHawaiianFountainLandsWholeOnTheLauncherAndItsBooksClose() {
        // the fountain is thrown whole: the launcher decides what of it reaches the lava, and the vent effuses none of it
        Run run = new Run(rig -> {});
        run.erupt(Style.HAWAIIAN, 3e5, 1);
        BombField b = run.bombs;
        assertTrue(b.launchedKg > 0, "the fountain was thrown");
        assertEquals(b.launchedKg, b.depositedKg + b.splashedKg + b.airborneKg(), 1e-9 * b.launchedKg,
                "erupted = deposited + splashed + airborne");
        assertTrue(b.splashedKg > 0 && run.splashM3 > 0, "hot clots reached the lava");
    }

    @Test
    void twoHawaiianRunsLandTheSameClotsBitForBit() {
        Run a = new Run(rig -> {}), b = new Run(rig -> {});
        a.erupt(Style.HAWAIIAN, 3e5, 0.5);
        b.erupt(Style.HAWAIIAN, 3e5, 0.5);
        assertEquals(a.bombs.depositedKg, b.bombs.depositedKg);
        assertEquals(a.bombs.splashedKg, b.bombs.splashedKg);
        assertEquals(a.splashM3, b.splashM3);
        double[][] ha = a.heights(), hb = b.heights();
        for (int i = 0; i < ha.length; i++) for (int j = 0; j < ha.length; j++) assertEquals(ha[i][j], hb[i][j], "column " + i + "," + j);
    }

    /**
     * Heights read once per booking call, and a column's molten and cold shares booked together (owner decision 10 of
     * 2026-12-19), land the same clots as reading every neighbour on every hop and booking the shares one by one: a
     * Hawaiian fountain (welded and loose shares on the same columns), and Plinian bombs that roll down their cone.
     */
    @Test
    void bookingByHeightsReadOnceLandsWhatReadingEveryHopDid() {
        for (Style style : new Style[] {Style.HAWAIIAN, Style.PLINIAN}) {
            Run a = new Run(rig -> {}), b = new Run(rig -> {});
            b.bombs.readEveryHop(true);
            double rate = style == Style.HAWAIIAN ? 3e5 : Double.NaN, hours = style == Style.HAWAIIAN ? 0.5 : 1;
            a.erupt(style, rate, hours);
            b.erupt(style, rate, hours);
            assertTrue(a.bombs.depositedKg > 0 && a.bombs.columnsBooked > 1000, style + " booked: " + a.bombs.columnsBooked);
            assertEquals(b.bombs.depositedKg, a.bombs.depositedKg, style + " deposited");
            assertEquals(b.bombs.splashedKg, a.bombs.splashedKg, style + " splashed");
            assertEquals(b.bombs.weldedKg, a.bombs.weldedKg, style + " welded");
            assertEquals(b.bombs.columnsBooked, a.bombs.columnsBooked, style + " columns booked");
            assertEquals(b.ledger.bookedM, a.ledger.bookedM, style + " booked thickness");
            assertEquals(b.ledger.hotColumns(), a.ledger.hotColumns(), style + " hot columns");
            double[][] ha = a.heights(), hb = b.heights();
            for (int i = 0; i < ha.length; i++) for (int j = 0; j < ha.length; j++) assertEquals(hb[i][j], ha[i][j], style + " column " + i + "," + j);
        }
    }

    @Test
    void aDenseFountainSendsMoreOfItselfToTheLavaThanASparseOne() {
        // the dense fountain piles its clots faster than they freeze through (Head & Wilson 1989) and, where its clots are
        // fine enough, hides its core (Wilson & Head 1981); the sparse one lets them cool
        Run sparse = new Run(rig -> {}), dense = new Run(rig -> {});
        sparse.erupt(Style.HAWAIIAN, 3e3, 1);
        dense.erupt(Style.HAWAIIAN, 3e5, 1);
        double s = sparse.bombs.splashedKg / sparse.bombs.launchedKg, d = dense.bombs.splashedKg / dense.bombs.launchedKg;
        System.out.printf("splashed: sparse %.3g of %.3g kg (%.3f), dense %.3g of %.3g kg (%.3f)%n", sparse.bombs.splashedKg,
                sparse.bombs.launchedKg, s, dense.bombs.splashedKg, dense.bombs.launchedKg, d);
        assertTrue(d > s, "dense " + d + " against sparse " + s);
    }

    @Test
    void aFountainsCoalescingClotsPourAtTheVentAsTheyAreThrown() {
        // the share that piles up faster than it freezes through goes to the lava as it is thrown, not when a pass is
        // booked; it pours at the vent's column (a pipe here), and the passes book only the rest
        Run run = new Run(rig -> {});
        run.erupt(Style.HAWAIIAN, 3e5, 1);
        BombField b = run.bombs;
        assertTrue(run.splashedWhileErupting > 0.5 * b.splashedKg, "most of the lava came while the fountain played: "
                + run.splashedWhileErupting + " of " + b.splashedKg);
        assertEquals(java.util.Set.of(0L), run.splashColumns, "poured at the vent's column");
        assertEquals(b.launchedKg, b.accountedKg(), 1e-9 * b.launchedKg, "erupted = deposited + splashed + airborne");
        System.out.printf("coalesced %.3g of %.3g kg thrown (%.3f), welded %.3g%n", b.splashedKg, b.launchedKg,
                b.splashedKg / b.launchedKg, b.weldedKg);
    }

    /**
     * Once the fountain stops, the pond it fed over its vent drains back in (owner decision 4 of 2026-12-19; Swanson et al.
     * 1979: Mauna Ulu's pools "drained back as the fountains stopped"), also while the waning conduit still trickles less
     * than keeps its opening molten: the field's books close with what drained taken off what erupted.
     */
    @Test
    void aStoppedFountainsPondDrainsBackIntoItsVent() {
        Run run = new Run(rig -> {}).withLava();
        run.erupt(Style.HAWAIIAN, 3e5, 0.5);
        assertTrue(run.lava.stats().eruptedM3() > 0, "the fountain fed its field");
        ConduitState c = run.rig.plumbing.conduit("main");
        double ponded = 0;
        // the world goes on until the vent has stopped for a while
        for (int i = 0, after = 0; i < 2000 && after < 40; i++) {
            run.rig.tick(30);
            run.clock += 30;
            run.bombs.step(run.clock, StepBudget.unlimited());
            run.stepLava(30);
            boolean erupting = c != null && c.system.erupting;
            if (erupting) ponded = Math.max(ponded, run.lava.meltM(0, 0));
            else after++;
        }
        LavaField.Stats s = run.lava.stats();
        System.out.printf("drained back %.3g m3 of %.3g m3 erupted; melt over the vent %.3g m (%.3g m at most while it erupted)%n",
                s.drainedM3(), s.eruptedM3() + s.drainedM3(), run.lava.meltM(0, 0), ponded);
        assertTrue(s.drainedM3() > 0, "the pond drained back: " + s);
        assertEquals(s.drainedM3(), run.bombs.drainedM3, 1e-9 * s.drainedM3(), "the vent counted what its field gave back");
        assertEquals(s.eruptedM3(), s.pendingM3() + s.fieldM3() + s.solidifiedM3() + s.droppedM3(), 1e-6 * (s.eruptedM3() + s.drainedM3()),
                "erupted = pending + field + solidified + dropped, what drained taken off");
        assertTrue(!run.bombs.busy(), "nothing waits once the pond is gone");
    }

    /**
     * A vent that fountained and now only effuses through its free surface, in its waning flow's crusting tail too (its opening
     * no longer kept molten, the conduit still erupting until the aged crust freezes it over), has not stopped: nothing of its
     * own lava drains back while it still erupts. The conduit is not shown the pond here (flag, of the test), so its surface
     * is free and crusts as it wanes.
     */
    @Test
    void aVentInItsCrustingTailDrainsNothingBack() {
        Run run = new Run(rig -> {}).withLava();
        run.rig.world.standingLava((x, z) -> 0);
        // the crusting tail's length (s), what drained while the conduit erupted (m3), what had drained at the last step (m3)
        double[] tail = {0, 0, 0};
        run.perStep = r -> {
            ConduitState c = r.rig.plumbing.conduit("main");
            double drained = r.bombs.drainedM3 - tail[2];
            tail[2] = r.bombs.drainedM3;
            if (c == null || !c.system.erupting) return;
            tail[1] += drained;
            if (c.system.crustAgeS > 0) tail[0] += 30;
        };
        run.erupt(Style.HAWAIIAN, 3e5, 0.5);
        System.out.printf("%.0f s of crusting tail; drained %.3g m3 while erupting, %.3g m3 erupted%n", tail[0], tail[1],
                run.lava.stats().eruptedM3());
        assertTrue(tail[0] > 0, "the flow waned through a crusting tail");
        assertEquals(0, tail[1], "the vent kept its lava while it erupted");
    }

    /**
     * Cooled clots denser than the lava sink into it where they land in liquid, and merge once heat has crossed them, by
     * their size (owner decision 4 of 2026-12-19; Marsh et al. 2024: 0.4 min for 1 cm to 69 h for 1 m). Vesicular ones
     * (the default clast density, 1500 kg/m³) float and never sink.
     */
    @Test
    void cooledClotsDenserThanTheLavaSinkIntoItAndMergeOnceHeatedThrough() {
        Run light = new Run(rig -> {});
        light.erupt(Style.HAWAIIAN, 3e5, 0.5);
        assertEquals(0, light.bombs.sunkKg(PlumbingRig.UID, "main"), "vesicular clots float");
        Run run = new Run(rig -> rig.settings.set(Settings.CLAST_DENSITY, 3000.0));
        run.erupt(Style.HAWAIIAN, 3e5, 0.5);
        BombField b = run.bombs;
        double sunk = b.sunkKg(PlumbingRig.UID, "main"), splashed = b.splashedKg;
        assertTrue(sunk > 0, "dense cooled clots sank into the vent");
        assertEquals(b.launchedKg, b.depositedKg + b.splashedKg + b.airborneKg(), 1e-9 * b.launchedKg,
                "erupted = deposited + splashed + airborne, the sunk clots airborne until they merge");
        // the largest clots take hours to heat through: two days on, all have merged
        double before = Double.NaN;
        for (int i = 0; i < 288; i++) {
            run.clock += 600;
            b.step(run.clock, StepBudget.unlimited());
            if (i == 0) before = b.sunkKg(PlumbingRig.UID, "main");
        }
        System.out.printf("sunk %.6g kg; %.6g kg still sunk ten minutes on; merged %.6g kg%n", sunk, before, b.splashedKg - splashed);
        assertTrue(before > 0, "they do not merge at once: " + before + " of " + sunk + " still sunk ten minutes on");
        assertEquals(0, b.sunkKg(PlumbingRig.UID, "main"), "all heated through");
        assertTrue(b.splashedKg - splashed >= sunk * (1 - 1e-9), "and merged with the lava");
        assertEquals(b.launchedKg, b.accountedKg(), 1e-9 * b.launchedKg, "the books close");
    }

    /**
     * The sunk clots are kept in few records and merged within the budget: at a column, those of a launch merging within
     * {@code BombField.SUNK_JOIN} of their reheating time of each other are one record, and a step merges the due ones only
     * while its budget lasts, the earliest first.
     */
    @Test
    void sunkClotsAreFewRecordsMergedWithinTheBudget() throws java.io.IOException {
        Run run = new Run(rig -> rig.settings.set(Settings.CLAST_DENSITY, 3000.0));
        run.erupt(Style.HAWAIIAN, 3e5, 0.5);
        BombField b = run.bombs;
        int[] records = b.sunkRecords(PlumbingRig.UID, "main");
        double sunk = b.sunkKg(PlumbingRig.UID, "main"), splashed = b.splashedKg;
        System.out.printf("%d sunk records at %d columns, %.3g kg%n", records[0], records[1], sunk);
        assertTrue(records[0] > 0, "dense clots sank");
        // over half an hour the clots of a launch at a column span at most one reheating time: about 1 / SUNK_JOIN records
        assertTrue(records[0] <= records[1] * BombField.LAUNCHES * (1 / 0.02 + 2), records[0] + " records at " + records[1] + " columns");
        // saved and reopened, the records are the same
        Run reopened = new Run(rig -> rig.settings.set(Settings.CLAST_DENSITY, 3000.0));
        com.google.gson.JsonArray saved = b.toJson();
        reopened.bombs.load(saved);
        assertEquals(saved, reopened.bombs.toJson(), "the reopened field saves its sunk clots the same again");
        assertEquals(sunk, reopened.bombs.sunkKg(PlumbingRig.UID, "main"), 1e-9 * sunk);
        // three days on all are due; a step of a few units does not merge them all, the rest wait for the next steps
        run.clock += 3 * 86400;
        assertTrue(records[0] > 4, "more records than the small step's units");
        b.step(run.clock, StepBudget.ofUnits(4));
        int left = b.sunkRecords(PlumbingRig.UID, "main")[0];
        assertTrue(left > 0, left + " of " + records[0] + " records left after a small step");
        for (int i = 0; i < 10_000 && b.sunkRecords(PlumbingRig.UID, "main")[0] > 0; i++) b.step(run.clock, StepBudget.ofUnits(64));
        assertEquals(0, b.sunkKg(PlumbingRig.UID, "main"), "all merged in the end");
        assertTrue(b.splashedKg - splashed >= sunk * (1 - 1e-9), "and merged with the lava");
        assertEquals(b.launchedKg, b.accountedKg(), 1e-9 * b.launchedKg, "the books close");
    }

    @Test
    void looseBombsBuildAConeNoSteeperThanItsAngleOfRepose() {
        // cinder cones are built by Strombolian activity: Cerro Negro's of 19 November 1995, a basaltic cinder cone erupting
        // 9.4e3 kg/s (Mastin et al. 2009, table 1, after Hill et al. 1998). Its bombs land loose and roll down
        Run run = new Run(rig -> {});
        run.erupt(Style.STROMBOLIAN, 9.4e3, 1);
        assertTrue(run.bombs.splashedKg < 0.01 * run.bombs.depositedKg, "next to nothing flowed: " + run.bombs.splashedKg);
        double tan = Math.tan(Math.toRadians(run.rig.settings.get(Settings.BOMBS_REPOSE_ANGLE)));
        double mpb = PlumbingRig.SCALE.metresPerBlock(), steepest = 0, top = 0;
        double[][] h = run.heights();
        for (int x = 1; x < h.length - 1; x++) {
            for (int z = 1; z < h.length - 1; z++) {
                top = Math.max(top, h[x][z]);
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dz == 0) continue;
                        double run1 = (dx != 0 && dz != 0 ? Math.sqrt(2) : 1) * mpb;
                        steepest = Math.max(steepest, (h[x][z] - h[x + dx][z + dz]) / run1);
                    }
                }
            }
        }
        assertTrue(top > 0, "a cone grew");
        assertTrue(steepest > 0.9 * tan, "the pile grew to its angle of repose: " + Math.toDegrees(Math.atan(steepest)) + "°");
        assertTrue(steepest <= tan + 1e-6, "steepest slope " + Math.toDegrees(Math.atan(steepest)) + "°, cone " + top + " m high");
        System.out.printf("cone %.1f m high, steepest %.1f° (repose %.0f°), %.3g kg deposited%n", top, Math.toDegrees(Math.atan(steepest)),
                Math.toDegrees(Math.atan(tan)), run.bombs.depositedKg);
    }

    @Test
    void theReachIsReadOutWhileBombsFly() {
        Run run = new Run(rig -> {});
        List<Double> reach = new ArrayList<>();
        Plumbing p = run.rig.plumbing;
        p.mode(ControlMode.GUIDED);
        p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.STROMBOLIAN, null, Double.NaN, 3600, Plumbing.defaultSupply());
        for (int i = 0; i < 40; i++) {
            run.rig.tick(30);
            run.clock += 30;
            run.bombs.step(run.clock, StepBudget.unlimited());
            reach.add(run.bombs.reachM(PlumbingRig.UID, "main"));
        }
        double last = reach.get(reach.size() - 1);
        assertTrue(last > 10 && last < 5000, "reach " + reach);
    }

    /**
     * The mass still to land is saved with the world and lands after the reopen: a field taken back from the save
     * waits with what the first one had airborne, saves the same again, and books all of it by patterns worked out
     * again from the saved launches, with the eruption over.
     */
    @Test
    void theBombsStillToLandAreSavedAndLandAfterAReopen() throws java.io.IOException {
        Run run = new Run(rig -> {});
        Plumbing p = run.rig.plumbing;
        p.mode(ControlMode.GUIDED);
        p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.STROMBOLIAN, null, Double.NaN, 3600, Plumbing.defaultSupply());
        for (int i = 0; i < 40; i++) {
            run.rig.tick(30);
            run.clock += 30;
            // a short slice each step: passes are left under way and launches wait
            run.bombs.step(run.clock, StepBudget.ofUnits(400));
        }
        double airborne = run.bombs.airborneKg();
        assertTrue(airborne > 0, "bombs wait to land at the save");
        // through the text world.json is written as
        com.google.gson.JsonObject file = new com.google.gson.JsonObject();
        file.add("bombs", run.bombs.toJson());
        com.google.gson.JsonArray saved = me.alex4386.typhon.core.store.Json.parse(me.alex4386.typhon.core.store.Json.bytes(file)).getAsJsonArray("bombs");

        Run reopened = new Run(rig -> {});
        BombField b = reopened.bombs;
        b.load(saved);
        assertEquals(airborne, b.airborneKg(), 1e-9 * airborne, "the reopened field waits with what was airborne");
        assertEquals(saved, b.toJson(), "and saves it the same again");
        reopened.clock = run.clock;
        for (int i = 0; i < 200 && b.busy(); i++) {
            reopened.clock += 30;
            b.step(reopened.clock, StepBudget.unlimited());
        }
        assertTrue(!b.busy(), "all of it landed");
        assertEquals(airborne, b.depositedKg + b.splashedKg, 1e-9 * airborne, "what waited was booked");
        assertEquals(b.launchedKg, b.accountedKg(), 1e-9 * airborne, "the books close after the reopen");
    }
}
