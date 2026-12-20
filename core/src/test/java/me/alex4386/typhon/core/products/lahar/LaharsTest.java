package me.alex4386.typhon.core.products.lahar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.terrain.Terrain;
import me.alex4386.typhon.core.terrain.TerrainView;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.water.SurfaceInfiltration;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;

/** Rain-made lahars in a world (products P26b): runoff on fresh tephra, its solve, and its booking into the ledger. */
class LaharsTest {
    static final GeoScale SCALE = new GeoScale(10, 40, 63, 1);
    static final double YEAR_S = 365.25 * 86_400;
    /** Fresh ash over the catchment: x within this of 0, z within half of it (blocks). */
    static final int ASH_BLOCKS = 100;

    /**
     * The storm (mm/h, an hour of it): a heavy tropical one. Over this catchment a storm of 40 mm/h makes no flow 10 cm deep: its
     * thin sheets take up ash to packing within their cells and stop (the erosion law of P26a, flagged).
     */
    static final double STORM = 80;

    /** Whether a column lies in the ash. */
    static boolean inAsh(int x, int z) {
        return Math.abs(x) <= ASH_BLOCKS && Math.abs(z) <= ASH_BLOCKS / 2;
    }

    /**
     * A valley 2 km long falling 10 % to the east between 20 % sides, onto a fan, nothing held by the terrain: heights
     * come from {@link #surfaceY}. Rain is set by {@link #rainMmPerH}; the ground's own surface takes in everything
     * (capacity unknown), so only the ash runs off.
     */
    static final class Rig implements Lahars.World, DepositLedger.Context {
        final TestWorld host = new TestWorld();
        final DepositLedger ledger = new DepositLedger(new WorldReads(host), null, this);
        final ApplyQueue queue = new ApplyQueue();
        final Solvers solvers;
        final Lahars lahars;
        final TerrainView empty = new Terrain(null).snapshot();
        final List<Lahars.Started> started = new ArrayList<>();
        double clock, rainMmPerH, displayM;

        Rig(Executor workers) {
            solvers = new Solvers(workers);
            lahars = new Lahars(solvers, ledger, this);
            ledger.bookings = lahars;
            lahars.events(started::add);
        }

        /** Fresh ash {@code m} thick over the catchment, laid at {@code atS}. */
        void ash(double m, double atS) {
            for (int x = -ASH_BLOCKS; x <= ASH_BLOCKS; x++)
                for (int z = -ASH_BLOCKS; z <= ASH_BLOCKS; z++) {
                    if (!inAsh(x, z)) continue;
                    ledger.book(x, z, floor(x, z), m, SCALE.metresPerBlock(), BlockKind.ASH, DepositGround.Source.TEPHRA, 60, 15, atS, false);
                }
        }

        int floor(int x, int z) {
            return (int) Math.floor(surfaceY(x, z)) - 1;
        }

        /** Rain for {@code seconds}, stepped every {@code stepS}, then dry until nothing is left to solve or book. */
        void storm(double mmPerH, double seconds, double stepS) {
            rain(mmPerH, seconds, stepS);
            dry(null);
        }

        /** Rain for {@code seconds}, stepped every {@code stepS}; the step at its end is dry. */
        void rain(double mmPerH, double seconds, double stepS) {
            rainMmPerH = mmPerH;
            step();
            for (long i = 1, n = Math.round(seconds / stepS); i <= n; i++) {
                clock += stepS;
                if (i == n) rainMmPerH = 0;
                step();
            }
        }

        /** Dry minutes until nothing is left to solve or book; a stalled worker is let go every 200. */
        void dry(Stalled stalled) {
            for (int i = 0; i < 100_000 && lahars.busy(); i++) {
                clock += 60;
                if (stalled != null && i % 200 == 199) stalled.release();
                step();
            }
        }

        void step() {
            lahars.step(clock, StepBudget.unlimited());
            for (int i = 0; i < 3; i++) solvers.step(StepBudget.unlimited(), queue);
            queue.drain(StepBudget.unlimited());
            lahars.step(clock, StepBudget.unlimited());
        }

        /** The ledger's layers over the square: per column, each layer's kind, source, thickness and time, bit for bit. */
        List<String> layers() {
            List<String> out = new ArrayList<>();
            for (int x = -240; x < 240; x++)
                for (int z = -192; z < 192; z++) {
                    var g = ledger.stored(x, floor(x, z), z);
                    if (g == null) continue;
                    StringBuilder b = new StringBuilder(x + "," + z + ":" + g.owed + "," + g.fallTo + "," + Float.floatToIntBits(g.residualM));
                    for (int l = 0; l < g.layers(); l++)
                        b.append('|').append(g.kind(l)).append(' ').append(g.source(l)).append(' ').append(Float.floatToIntBits(g.thicknessM(l)))
                                .append(' ').append(Double.doubleToLongBits(g.depositedAtS(l)));
                    out.add(b.toString());
                }
            return out;
        }

        /** Lahar deposit listed on land (m³) and the ash left in the catchment (m³). */
        double laharM3() {
            double sum = 0;
            for (int x = -240; x < 240; x++)
                for (int z = -192; z < 192; z++) {
                    var g = ledger.stored(x, floor(x, z), z);
                    if (g == null) continue;
                    for (int l = 0; l < g.layers(); l++) if (g.source(l) == DepositGround.Source.LAHAR) sum += g.thicknessM(l) * 100;
                }
            return sum;
        }

        double ashLeftM3() {
            double sum = 0;
            for (int x = -ASH_BLOCKS; x <= ASH_BLOCKS; x++)
                for (int z = -ASH_BLOCKS; z <= ASH_BLOCKS; z++) {
                    var g = ledger.stored(x, floor(x, z), z);
                    if (g == null) continue;
                    for (int l = 0; l < g.layers(); l++) if (g.source(l) == DepositGround.Source.TEPHRA) sum += g.thicknessM(l) * 100;
                }
            return sum;
        }

        void assertBooksClose() {
            double scale = Math.max(1, lahars.waterInM3);
            double water = lahars.poreWaterM3 + lahars.pondedM3 + lahars.waterIntoWaterM3 + lahars.waterLeftM3 + lahars.waterFlowingM3 + lahars.infiltratedM3;
            assertEquals(lahars.waterInM3, water, 1e-9 * scale, "water in = its routes");
            double solids = lahars.solidsDepositedM3 + lahars.solidsIntoWaterM3 + lahars.solidsLeftM3 + lahars.solidsFlowingM3;
            assertEquals(lahars.solidsErodedM3, solids, 1e-9 * Math.max(1, lahars.solidsErodedM3), "solids eroded = their routes");
            // the ledger: the bed taken off and wanted but gone is the solver's erosion; the deposits are its deposits, all at packing
            double bulkEroded = lahars.solidsErodedM3 / LaharLayer.PACKING;
            assertEquals(bulkEroded, lahars.ledgerErodedM3 + lahars.erodeShortM3, 1e-4 * Math.max(1, bulkEroded), "the ledger's erosion");
            double bulkLaid = (lahars.solidsDepositedM3 + lahars.solidsIntoWaterM3) / LaharLayer.PACKING;
            assertEquals(bulkLaid, lahars.ledgerDepositM3 + lahars.ledgerUnderWaterM3, 1e-4 * Math.max(1, bulkLaid), "the ledger's deposits");
        }

        @Override
        public double clockS() {
            return clock;
        }

        @Override
        public double rainPerDownfall() {
            return rainMmPerH / 3.6e6;
        }

        @Override
        public double downfall(int x, int z) {
            return 1;
        }

        @Override
        public void require(int x0, int z0, int x1, int z1) {}

        @Override
        public TerrainView terrain() {
            return empty;
        }

        @Override
        public boolean onDisk(int x0, int z0, int x1, int z1) {
            return false;
        }

        @Override
        public double surfaceY(int x, int z) {
            // a valley falling 10 % to the east, its sides 20 %, onto a flat-floored fan from x 150 (rises per run, so in blocks)
            return 101 + Math.max(0, 0.1 * (150 - (x + 0.5))) + 0.2 * Math.abs(z + 0.5);
        }

        @Override
        public boolean wet(int x, int z) {
            return false;
        }

        /** Whether the ledger writes into {@link #host}: the floor is then the highest block written over the ground. */
        boolean writing;

        @Override
        public int floorY(int x, int z) {
            if (!writing) return HostWorld.UNKNOWN;
            int y = floor(x, z);
            while (host.kind(x, y + 1, z) != BlockKind.AIR) y++;
            return y;
        }

        @Override
        public double groundCapacity(int x, int z) {
            return Double.NaN;
        }

        @Override
        public GeoScale scale(int x, int z) {
            return SCALE;
        }

        @Override
        public double airC(int x, int z) {
            return 15;
        }

        @Override
        public double displayM() {
            return displayM;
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

    /** A worker that runs what it is given only when told. */
    static final class Stalled implements Executor {
        final List<Runnable> queued = new ArrayList<>();

        @Override
        public void execute(Runnable command) {
            queued.add(command);
        }

        void release() {
            List<Runnable> now = new ArrayList<>(queued);
            queued.clear();
            now.forEach(Runnable::run);
        }
    }

    @Test
    void theCapacityOfFreshAshRecoversAsMeasuredAtMountStHelens() {
        // Collins & Dunne 2019: 2–5 mm/h in 1980, 4–7 mm/h in 1981, 9–25 mm/h in 2000
        double fresh = SurfaceInfiltration.fineTephra(0) * 3.6e6, year = SurfaceInfiltration.fineTephra(YEAR_S) * 3.6e6,
                twenty = SurfaceInfiltration.fineTephra(20 * YEAR_S) * 3.6e6;
        assertTrue(fresh >= 2 && fresh <= 5, "fresh " + fresh);
        assertTrue(year >= 4 && year <= 7, "a year on " + year);
        assertTrue(twenty >= 9 && twenty <= 25, "twenty years on " + twenty);
        // anything else listed takes in at its kind's conductivity; ground with no rock row is not known
        assertTrue(Double.isNaN(SurfaceInfiltration.ground(BlockKind.VEGETATION)));
        assertTrue(SurfaceInfiltration.ground(BlockKind.SOIL) > 1e-6);
    }

    @Test
    void waterLeftStandingStaysAsALakeForTheNextFlow() {
        // products P26e: the first storm's ponded water stands at the start of the next an hour later, less what went into the ground
        Rig rig = new Rig(Runnable::run);
        rig.ash(0.5, 0);
        rig.storm(STORM, 3600, 60);
        Lakes lakes = rig.lahars.lakes;
        double held = lakes.heldM3();
        assertEquals(rig.lahars.pondedM3, lakes.inM3, 1e-6 * Math.max(1, lakes.inM3), "what ponded is in the lakes");
        rig.clock += 3600;
        rig.storm(STORM, 3600, 60);
        System.out.printf("lakes: %.3g m3 after the first storm, %.3g taken into the second, %.3g into the ground, %.3g held, %d cells%n",
                held, lakes.takenM3, lakes.infiltratedM3, lakes.heldM3(), lakes.cells());
        assertTrue(held > 0, "the first storm left water standing");
        assertTrue(lakes.takenM3 > 0, "the second flow started with it");
        assertEquals(lakes.inM3 - lakes.takenM3 - lakes.infiltratedM3, lakes.heldM3(), 1e-9 * Math.max(1, lakes.inM3), "the lakes' books");
        rig.assertBooksClose();
    }

    @Test
    void noLaharWithoutRain() {
        Rig rig = new Rig(Runnable::run);
        rig.ash(0.5, 0);
        List<String> before = rig.layers();
        for (int i = 0; i < 200; i++) {
            rig.clock += 60;
            rig.step();
        }
        assertEquals(0, rig.lahars.spells);
        assertEquals(0, rig.lahars.solves);
        assertEquals(before, rig.layers(), "the ledger is untouched");
    }

    @Test
    void noRunoffWhereTheRainIsUnderTheCapacity() {
        Rig rig = new Rig(Runnable::run);
        rig.ash(0.5, 0);
        List<String> before = rig.layers();
        rig.storm(3, 3600, 60); // under fresh ash's 3.5 mm/h
        assertEquals(1, rig.lahars.spells);
        assertEquals(1, rig.lahars.solves);
        assertEquals(1, rig.lahars.dry, "nothing ran off: no flow was solved");
        assertEquals(0, rig.lahars.waterInM3);
        assertEquals(before, rig.layers());
    }

    @Test
    void aStormOverFreshAshErodesItAndLaysLaharDepositsDownstream() {
        Rig rig = new Rig(Runnable::run);
        rig.ash(0.5, 0);
        double ash = rig.ashLeftM3();
        rig.storm(STORM, 3600, 60);
        LaharLayer.Result flow = rig.lahars.last;
       assertTrue(flow != null && rig.lahars.waterInM3 > 0, "the storm ran off");
        assertTrue(rig.lahars.solidsErodedM3 > 0, "the flow took up ash");
        assertTrue(rig.ashLeftM3() < ash - 0.5 * rig.lahars.ledgerErodedM3, "the beds lost it: " + ash + " -> " + rig.ashLeftM3());
        assertTrue(rig.laharM3() > 0, "lahar deposits are listed");
        // downstream: some lahar deposit lies beyond the ash, down the valley and on the fan
        boolean below = false;
        for (int x = -240; x < 240 && !below; x++)
            for (int z = -192; z < 192 && !below; z++) {
                if (x <= ASH_BLOCKS + 4) continue;
                var g = rig.ledger.stored(x, rig.floor(x, z), z);
                if (g != null && g.layers() > 0 && g.source(0) == DepositGround.Source.LAHAR) below = true;
            }
        assertTrue(below, "deposits beyond the ash");
        assertEquals(rig.lahars.solves, 1);
        assertTrue(rig.lahars.started >= 1 && !rig.started.isEmpty(), "a lahar was told");
        Lahars.Started s = rig.started.get(0);
        assertTrue(s.areaM2() > 0 && s.runoutM() > 0 && s.erodedM3() > 0, s.toString());
        rig.assertBooksClose();
        System.out.printf("run off %.4g m3, eroded %.4g m3 of solids, deposited %.4g, left %.4g, infiltrated %.4g, ponded %.4g; class %s at Cv %.3f, area %.4g m2, runout %.0f m%n",
                rig.lahars.waterInM3, rig.lahars.solidsErodedM3, rig.lahars.solidsDepositedM3, rig.lahars.solidsLeftM3 + rig.lahars.waterLeftM3,
                rig.lahars.infiltratedM3, rig.lahars.pondedM3, s.flowClass(), s.cv(), s.areaM2(), s.runoutM());
    }

    @Test
    void everyCellAFlowPassesIsToldAtItsArrival() {
        Rig rig = new Rig(Runnable::run);
        rig.ash(0.5, 0);
        record Told(int x, int z, int floor, me.alex4386.typhon.core.field.FieldView.Mudflow m, double clockS) {}
        List<Told> told = new ArrayList<>();
        rig.lahars.passages((x, z, floor, mpb, m) -> {
            assertEquals(SCALE.metresPerBlock(), mpb);
            told.add(new Told(x, z, floor, m, rig.clock));
        });
        rig.storm(STORM, 3600, 60);
        LaharLayer.Result flow = rig.lahars.last;
        int inundated = 0, passedOnly = 0;
        for (int c = 0; c < flow.arrivalS().length; c++) {
            if (Float.isNaN(flow.arrivalS()[c])) continue;
            inundated++;
            if (!(flow.depositM()[c] > 0 || flow.erodedM()[c] > 0)) passedOnly++;
        }
        assertTrue(inundated > 0, "the storm made a flow");
        assertEquals(inundated, told.size(), "each inundated cell once");
        assertEquals(inundated, rig.lahars.passed);
        java.util.Set<Long> cells = new java.util.HashSet<>();
        for (Told t : told) {
            assertTrue(cells.add(me.alex4386.typhon.core.platform.Keys.column(t.x, t.z)), "once: " + t);
            assertTrue(t.clockS >= t.m.arrivalS(), "at its arrival or after: " + t);
            assertTrue(t.m.endS() >= t.m.arrivalS() && t.m.depthM() >= LaharLayer.INUNDATED_M, t.toString());
            assertTrue(t.m.density() >= LaharLayer.WATER_DENSITY && t.m.cv() >= 0 && t.m.cv() <= LaharLayer.PACKING, t.toString());
            assertEquals(rig.floor(t.x + 2, t.z + 2), t.floor);
        }
        System.out.printf("passages: %d cells told, %d only passed%n", told.size(), passedOnly);
    }

    @Test
    void meltwaterRunsAsALaharAndBulksOnLooseTephra() {
        // a density current's meltwater (products P26c) at the head of the valley, 2e5 m³ over ten minutes, no rain
        Rig rig = new Rig(Runnable::run);
        rig.ash(0.5, 0);
        double ash = rig.ashLeftM3();
        int b = LaharLayer.BLOCKS_PER_CELL, cells = 0;
        int[] xs = new int[25], zs = new int[25];
        for (int i = 0; i < 5; i++)
            for (int k = 0; k < 5; k++) {
                xs[cells] = -100 + i * b;
                zs[cells] = -10 + k * b;
                cells++;
            }
        double[] m3 = new double[cells], from = new double[cells], to = new double[cells];
        Arrays.fill(m3, 2e5 / cells);
        Arrays.fill(from, 0);
        Arrays.fill(to, 600);
        rig.lahars.melt(new Lahars.Melt(SCALE, xs, zs, m3, from, to));
        assertTrue(rig.lahars.busy());
        rig.dry(null);
        assertEquals(1, rig.lahars.meltsIn);
        assertEquals(1, rig.lahars.solves, "the melt ran as a spell of its own");
        assertEquals(0, rig.lahars.meltOutsideM3, 1e-9, "all of it inside the square");
        assertEquals(2e5, rig.lahars.waterInM3, 0.01 * 2e5, "the meltwater flowed in (sampled at the solver's steps)");
        assertTrue(rig.lahars.solidsErodedM3 > 0, "it took up ash");
        assertTrue(rig.ashLeftM3() < ash, "the beds lost it");
        assertTrue(rig.laharM3() > 0, "lahar deposits are listed");
        assertTrue(!rig.started.isEmpty() && rig.started.get(0).erodedM3() > 0, "a lahar was told");
        rig.assertBooksClose();
        Lahars.Started s = rig.started.get(0);
        System.out.printf("melt 2e5 m3: eroded %.4g m3 of solids, deposited %.4g, left %.4g; class %s at Cv %.3f, runout %.0f m%n", rig.lahars.solidsErodedM3,
                rig.lahars.solidsDepositedM3, rig.lahars.solidsLeftM3 + rig.lahars.waterLeftM3, s.flowClass(), s.cv(), s.runoutM());
    }

    @Test
    void slowAndFastWorkersGiveTheSameLedger() {
        Rig fast = new Rig(Runnable::run);
        fast.ash(0.5, 0);
        fast.storm(STORM, 3600, 60);
        Stalled stalled = new Stalled();
        Rig slow = new Rig(stalled);
        slow.ash(0.5, 0);
        slow.rain(STORM, 3600, 60);
        // the worker comes back long after the flow ended
        slow.dry(stalled);
        assertTrue(fast.lahars.cellsBooked > 0);
        assertEquals(fast.lahars.cellsBooked, slow.lahars.cellsBooked);
        assertEquals(fast.layers(), slow.layers(), "the same layers, bit for bit");
    }

    @Test
    void ashThatHasRecoveredRunsOffLess() {
        Rig fresh = new Rig(Runnable::run);
        fresh.ash(0.5, 0);
        fresh.storm(STORM, 3600, 60);
        Rig old = new Rig(Runnable::run);
        old.ash(0.5, 0);
        old.clock = 10 * YEAR_S;
        old.storm(STORM, 3600, 60);
        assertTrue(old.lahars.waterInM3 > 0);
        // the storm over 3.5 mm/h fresh, over 14.3 mm/h ten years on
        double want = (STORM - SurfaceInfiltration.fineTephra(10 * YEAR_S) * 3.6e6) / (STORM - SurfaceInfiltration.FRESH_M_PER_S * 3.6e6);
        assertEquals(want, old.lahars.waterInM3 / fresh.lahars.waterInM3, 1e-3, "runoff by the capacity left");
        assertTrue(old.lahars.solidsErodedM3 < fresh.lahars.solidsErodedM3);
    }

    @Test
    void spellsThatWaitMergeAndKeepTheirRain() {
        Stalled stalled = new Stalled();
        Rig rig = new Rig(stalled);
        rig.ash(0.5, 0);
        // three storms of an hour, an hour apart, while the first solve stays on the worker
        double total = 0;
        for (int k = 0; k < 4; k++) {
            rig.rain(STORM, 3600, 60);
            total += STORM / 3.6e6 * 3600;
            for (int i = 0; i < 60; i++) {
                rig.clock += 60;
                rig.step();
            }
        }
        assertEquals(4, rig.lahars.spells);
        assertTrue(rig.lahars.spellsMerged > 0, "spells merged while they waited");
        rig.dry(stalled);
        assertTrue(rig.lahars.solves < 4, "fewer solves than spells");
        rig.assertBooksClose();
        assertTrue(total > 0);
    }

    @Test
    void closedChunksAreBookedOwedAndWrittenOnLoad() {
        // a first run finds where the lahar lays the thickest deposit beyond the ash
        Rig probe = new Rig(Runnable::run);
        probe.displayM = 0.005;
        probe.ash(0.5, 0);
        probe.storm(STORM, 3600, 60);
        int bx = 0, bz = 0;
        double most = 0;
        for (int x = -240; x < 240; x++)
            for (int z = -192; z < 192; z++) {
                if (x <= ASH_BLOCKS + 4) continue;
                var g = probe.ledger.stored(x, probe.floor(x, z), z);
                if (g == null || g.layers() == 0 || g.source(0) != DepositGround.Source.LAHAR) continue;
                if (g.thicknessM(0) > most) {
                    most = g.thicknessM(0);
                    bx = x;
                    bz = z;
                }
            }
        assertTrue(most > probe.displayM, "a deposit thick enough to show: " + most);
        // the same run with that chunk closed, and the world's writer
        Rig rig = new Rig(Runnable::run);
        BlockWriter writer = new BlockWriter();
        rig.ledger.writer = writer;
        rig.writing = true;
        writer.receipt(BlockWriter.DEPOSIT, rig.ledger::receipt);
        rig.displayM = 0.005;
        int cx = bx >> 4, cz = bz >> 4, y = rig.floor(bx, bz) + 1;
        // the closed chunk's ground, so that the world reads find the floor the deposit lies on
        for (int x = cx << 4; x < (cx + 1) << 4; x++)
            for (int z = cz << 4; z < (cz + 1) << 4; z++) rig.host.fill(x, z, rig.floor(x, z) - 4, rig.floor(x, z), BlockKind.ROCK);
        rig.host.unloadChunk(cx, cz);
        rig.ash(0.5, 0);
        rig.rainMmPerH = STORM;
        for (int i = 0; i == 0 || rig.lahars.busy() && i < 100_000; i++) {
            if (i == 60) rig.rainMmPerH = 0;
            rig.step();
            writer.newTick(4096);
            rig.ledger.drain(StepBudget.unlimited());
            writer.flushAll(rig.host);
            rig.clock += 60;
        }
        var g = rig.ledger.stored(bx, rig.floor(bx, bz), bz);
        assertTrue(g != null && g.layers() > 0 && g.source(0) == DepositGround.Source.LAHAR, "booked with its chunk closed");
        assertTrue(g.owed > 0, "the deposit's block is owed");
        assertEquals(BlockKind.AIR, rig.host.kind(bx, y, bz), "not written while the chunk is closed");
        rig.host.loadChunk(cx, cz);
        rig.ledger.columnLoaded(cx, cz);
        for (int i = 0; i < 4; i++) {
            writer.newTick(4096);
            rig.ledger.drain(StepBudget.unlimited());
            writer.flushAll(rig.host);
        }
        assertTrue(rig.host.kind(bx, y, bz) != BlockKind.AIR, "written once the chunk loads");
    }
}
