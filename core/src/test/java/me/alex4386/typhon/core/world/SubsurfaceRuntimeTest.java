package me.alex4386.typhon.core.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineSet;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.FieldSample;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.heat.HeatBudget;
import me.alex4386.typhon.core.heat.HeatSection;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.testing.TestWorld;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The subsurface engines as a host runs them: one clock, one budget, world access only where a chunk is owned. */
class SubsurfaceRuntimeTest {
    static final Magma BASALT = new Magma(50, 1150, 0.1, 0);
    static final long NO_LIMIT = Long.MAX_VALUE;

    @TempDir
    Path dir;

    private final List<String> log = new ArrayList<>();
    private final StoreIo io = StoreIo.inline((level, message) -> log.add(message));

    private static SettingsLayer global() {
        // these tests were written when the slow domain ran 1000 times faster by default; they keep that pace explicitly
        SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
        global.set(Settings.SPEED_PLUMBING, 1000);
        return global;
    }

    /**
     * A world that fails any access outside the chunk the caller was handed, as a server with region
     * threads does. The vertical range and the sea level are constants of the world: free to ask.
     */
    static final class GuardedWorld extends TestWorld {
        static final long NOTHING = Long.MIN_VALUE, ANYTHING = Long.MAX_VALUE;
        long owned = ANYTHING;
        int served;

        private void check(int chunkX, int chunkZ) {
            if (owned != ANYTHING && owned != Keys.column(chunkX, chunkZ))
                throw new AssertionError("chunk " + chunkX + ", " + chunkZ + " was touched by a thread that does not own it");
            served++;
        }

        @Override
        public BlockKind kind(int x, int y, int z) {
            check(x >> 4, z >> 4);
            return super.kind(x, y, z);
        }

        @Override
        public boolean loaded(int sx, int sy, int sz) {
            check(sx, sz);
            return super.loaded(sx, sy, sz);
        }

        @Override
        public boolean readSection(int sx, int sy, int sz, byte[] kinds) {
            check(sx, sz);
            return super.readSection(sx, sy, sz, kinds);
        }

        @Override
        public boolean climate(int x, int z, float[] out) {
            check(x >> 4, z >> 4);
            return super.climate(x, z, out);
        }

        @Override
        public boolean open(int x, int y, int z) {
            check(x >> 4, z >> 4);
            return super.open(x, y, z);
        }

        @Override
        public void probe(int n, int[] xs, int[] zs, int[] hintY, int reach, int[] floorY, int[] water, byte[] state) {
            for (int i = 0; i < n; i++) check(xs[i] >> 4, zs[i] >> 4);
            super.probe(n, xs, zs, hintY, reach, floorY, water, state);
        }

        @Override
        public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes) {
            for (int i = 0; i < n; i++) check(xs[i] >> 4, zs[i] >> 4);
            super.place(n, xs, ys, zs, kinds, modes);
        }
    }

    /** Rock from Y 40 up to Y 100. */
    private static <W extends TestWorld> W ground(W world) {
        world.ground(-48, -48, 47, 47, 40, 100);
        return world;
    }

    /** One tick of a host with region threads: the simulation, then one task per chunk that has work. */
    private static void foliaTick(WorldRuntime runtime, GuardedWorld world) {
        world.owned = GuardedWorld.NOTHING;
        runtime.tick(1, NO_LIMIT);
        List<Long> chunks = new ArrayList<>();
        runtime.pendingChunks(chunks::add);
        for (long chunk : chunks) {
            world.owned = chunk;
            runtime.serve(Keys.columnX(chunk), Keys.columnZ(chunk));
        }
        world.owned = GuardedWorld.NOTHING;
    }

    private static void tick(WorldRuntime runtime, int ticks) {
        for (int i = 0; i < ticks; i++) {
            runtime.tick(1, NO_LIMIT);
            runtime.serveAll();
        }
    }

    private static double flows(HeatBudget b) {
        return Math.abs(b.sourceJ) + Math.abs(b.surfaceJ) + Math.abs(b.sourceConductedJ) + Math.abs(b.deepJ) + Math.abs(b.lostToAirJ)
                + Math.abs(b.relaxedJ) + Math.abs(b.catchUpJ) + Math.abs(b.materialJ);
    }

    private static void assertBooksClose(WorldRuntime runtime) {
        HeatBudget b = runtime.heat.budget;
        assertEquals(b.expectedJ(), runtime.heat.energyJ(), flows(b) * 1e-9, "every joule is booked");
        assertTrue(Math.abs(b.roundedJ) < flows(b) * 1e-5, "float rounding: " + b.roundedJ + " of " + flows(b));
    }

    @Test
    void aWorldWithoutAVolcanoHoldsNoHeatAndCostsNothing() throws IOException {
        TestWorld world = ground(new TestWorld());
        world.saveDirectory = dir;
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            int kinds = world.kindCalls, probes = world.probeCalls, loads = world.loadedCalls;
            tick(runtime, 200);
            for (int cx = -3; cx < 3; cx++) for (int cz = -3; cz < 3; cz++) runtime.chunkLoaded(cx, cz);
            runtime.blockChanged(3, 100, 3);
            tick(runtime, 200);
            assertEquals(0, runtime.heat.sectionCount());
            assertEquals(0, runtime.heat.allocated());
            assertEquals(0, runtime.heat.steps());
            assertEquals(Double.POSITIVE_INFINITY, runtime.heat.nextDueS(), "nothing is due, ever");
            assertEquals(0, runtime.service.pending() + runtime.service.waiting());
            assertEquals(0, world.sectionReads);
            assertEquals(probes, world.probeCalls);
            assertEquals(0, runtime.engines.dueWork(), "no work was counted");
            assertTrue(runtime.domains.all().isEmpty(), "not even a geometry");
            assertEquals(me.alex4386.typhon.core.settings.Clock.seconds(runtime.settings, 400), runtime.clockS(), 1e-6, "the clock runs all the same");
            assertTrue(Float.isNaN(runtime.view().groundC(3, 3)), "nothing warmed");
            assertTrue(world.kindCalls >= kinds && world.loadedCalls >= loads);
        }
    }

    @Test
    void theHeatFieldReachesTheWorldOnlyThroughTheChunkItIsHanded() throws IOException {
        GuardedWorld world = ground(new GuardedWorld());
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            WorldVolcano volcano = runtime.create("Etna", 0, 100, 0);
            ScaleDomain domain = volcano.domain();
            assertNotNull(domain);
            assertEquals(volcano.uid(), domain.ownerUid());
            world.owned = GuardedWorld.NOTHING;
            world.served = 0;
            // nothing is known of the ground yet: the field takes it to reach the datum
            runtime.heat.addJ(18, 60, 18, 3e13);
            runtime.heat.addJ(-30, 60, 2, 3e13);
            HeatSection section = runtime.heat.section(Keys.sectionOf(18, 60, 18));
            assertNotNull(section);
            assertSame(domain, section.domain);
            assertFalse(section.materialVerified());
            assertEquals(0, world.served, "allocating a section asks, it does not read");
            assertTrue(runtime.service.pending() >= 2);

            for (int i = 0; i < 40; i++) foliaTick(runtime, world);
            assertTrue(world.sectionReads > 0 && world.served > 0);
            assertEquals(world.sectionReads, runtime.service.sectionsRead);
            assertTrue(section.materialVerified(), "the bulk read came back");
            assertTrue(runtime.surface.observed(18, 18), "and the surface of the chunk");
            assertEquals(100, runtime.surface.topY(18, 18, 0));
            assertTrue(runtime.surface.climateKnown(18, 18));
            assertEquals(15, runtime.surface.climateC(18, 18), 1e-6);
            assertEquals(BlockKind.ROCK, runtime.heat.material(18, 60, 18));
            assertEquals(BlockKind.ROCK, runtime.heat.material(18, 63, 18), "rock above what was taken for the surface");
            assertTrue(runtime.service.pending() <= 1, "all served but what the cave observer asked for this tick");
            assertBooksClose(runtime);
            assertTrue(runtime.heat.temperatureC(18, 60, 18) > runtime.heat.backgroundC(18, 60, 18) + 5);

            // a block changes: one flag in the listener, the read comes with the next task of that chunk
            int reads = world.sectionReads;
            world.owned = Keys.column(1, 1);
            world.set(18, 60, 18, BlockKind.AIR);
            runtime.blockChanged(18, 60, 18);
            world.owned = GuardedWorld.NOTHING;
            assertFalse(section.materialVerified());
            assertEquals(reads, world.sectionReads);
            foliaTick(runtime, world);
            // one chunk is owned: what is asked of it is read, the limit is not checked inside a chunk once begun
            assertTrue(section.materialVerified() && world.sectionReads > reads, "the changed section was read");

            // sections unload: the field steps on, its reads wait for the chunk and no load path reads
            for (int sx = -16; sx < 16; sx++) for (int sz = -16; sz < 16; sz++) for (int sy = -4; sy < 20; sy++) world.unload(sx, sy, sz);
            world.owned = Keys.column(1, 1);
            runtime.blockChanged(18, 61, 18);
            long steps = runtime.heat.steps();
            reads = world.sectionReads;
            for (int i = 0; i < 20; i++) foliaTick(runtime, world);
            assertTrue(runtime.heat.steps() > steps, "heat needs no loaded section to step");
            assertEquals(reads, world.sectionReads);
            assertTrue(runtime.service.waiting() > 0, "the read waits for its chunk");
            assertEquals(0, runtime.service.pending(), "and is not asked again every tick");
            world.unloaded.clear();
            world.owned = Keys.column(1, 1);
            runtime.chunkLoaded(1, 1);
            assertEquals(reads, world.sectionReads, "a chunk load performs no bulk read");
            assertTrue(runtime.service.pending() > 0);
            foliaTick(runtime, world);
            assertTrue(world.sectionReads > reads && section.materialVerified());
            assertBooksClose(runtime);
            world.owned = GuardedWorld.ANYTHING;
        }
    }

    @Test
    void lavaLosesToTheGroundWhatTheGroundGains() throws IOException {
        TestWorld world = ground(new TestWorld());
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            assertNull(runtime.save(), "a world without a save directory lives in memory");
            WorldVolcano volcano = runtime.create("Etna", 0, 100, 0);
            LavaConfig config = new LavaConfig();
            config.maxCellUpdatesPerStep = config.maxBlocksPerStep = Integer.MAX_VALUE;
            LavaField field = volcano.lava("main", config, 0, 0);
            field.source(0, 0, 40, BASALT);
            double background = runtime.heat.backgroundC(0, 100, 0);
            for (int t = 0; t < 600; t++) {
                int kinds = world.kindCalls, probes = world.probeCalls, loads = world.loadedCalls, reads = world.sectionReads;
                runtime.tick(1, NO_LIMIT);
                assertTrue(kinds == world.kindCalls && probes == world.probeCalls && loads == world.loadedCalls && reads == world.sectionReads,
                        "a tick of the engines reads nothing from the world");
                runtime.serveAll();
                if (t == 300) field.source(0, 0, 0, BASALT);
            }
            double lost = field.groundLossJ(), delivered = runtime.heat.deliveredJ(runtime.lava);
            assertTrue(lost > 0 && delivered > 0, "lava heated the ground: " + lost + " J");
            assertEquals(lost, delivered + runtime.lava.owedJ(), lost * 1e-9, "joule for joule");
            assertEquals(0, runtime.heat.budget.rejectedJ);
            assertEquals(delivered, runtime.heat.budget.sourceJ, delivered * 1e-12);
            assertBooksClose(runtime);
            assertTrue(runtime.heat.temperatureC(0, 100, 0) > background + 1, "the rock under the flow is warm: "
                    + runtime.heat.temperatureC(0, 100, 0) + " °C against " + background);
            assertTrue(runtime.heat.section(Keys.sectionOf(0, 100, 0)).materialVerified());
            assertTrue(world.sectionReads > 0);
            assertNull(runtime.save());

            // what the engines say of themselves, as the debug commands print it
            List<String> engines = runtime.diagnostics.engines();
            assertTrue(engines.stream().anyMatch(line -> line.startsWith("heat ")), engines.toString());
            assertTrue(engines.stream().anyMatch(line -> line.startsWith("heat budget")), engines.toString());
            List<String> cell = runtime.diagnostics.cell(0, 100, 0);
            assertTrue(cell.stream().anyMatch(line -> line.contains("heat cell: ROCK (read)")), cell.toString());
            assertTrue(runtime.diagnostics.cell(4000, 10, 4000).stream().anyMatch(line -> line.contains("no heat section")));
            EngineStats stats = runtime.heat.stats();
            assertTrue(stats.activeCells() > 0 && stats.lagS() == 0 && stats.skippedS() == 0, stats.toString());
            FieldSample sample = new FieldSample();
            runtime.fields.sample(0, 100, 0, sample);
            assertEquals(volcano.uid(), sample.volcanoUid);
            assertEquals(volcano.uid(), runtime.fields.volcanoAt(0, 0));
            assertEquals(100, sample.topY);
        }
    }

    @Test
    void listenersReadTheGroundTemperatureWithoutTheWorldLock() throws Exception {
        TestWorld world = ground(new TestWorld());
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            runtime.create("Etna", 0, 100, 0);
            // the surface is asked for and seen first, as it is wherever something allocated a section
            for (int cx = -2; cx < 2; cx++) for (int cz = -2; cz < 2; cz++) runtime.service.requestSurface(cx, cz);
            tick(runtime, 2);
            assertTrue(runtime.surface.observed(6, 6));
            runtime.heat.addSurfaceHeat(6, 6, 4e12);
            runtime.heat.addSurfaceHeat(-20, 9, 1e12);
            for (int i = 0; i < 30; i++) {
                runtime.tick(500, NO_LIMIT);
                runtime.serveAll();
            }
            assertTrue(runtime.heat.steps() > 0);
            double[] fields = new double[64 * 64];
            for (int x = -32; x < 32; x++) for (int z = -32; z < 32; z++) fields[(x + 32) * 64 + z + 32] = runtime.fields.groundC(x, z);
            float[] seen = new float[64 * 64];
            Thread listener = new Thread(() -> {
                for (int x = -32; x < 32; x++) for (int z = -32; z < 32; z++) seen[(x + 32) * 64 + z + 32] = runtime.view().groundC(x, z);
            });
            listener.start();
            listener.join();
            int warm = 0;
            for (int x = -32; x < 32; x++) for (int z = -32; z < 32; z++) {
                int i = (x + 32) * 64 + z + 32;
                if (Float.isNaN(seen[i])) {
                    assertEquals(runtime.heat.backgroundC(x, 100, z), fields[i], 0.5, "not warmed: within half a kelvin of the background");
                } else {
                    assertEquals(fields[i], seen[i], 0.05, "the view is what the fields held at the end of the tick (to its 0.05 K quantum)");
                    warm++;
                }
            }
            assertTrue(warm >= 32, "two warm spots: " + warm + " columns");
            assertTrue(runtime.view().groundC(6, 6) > runtime.heat.backgroundC(6, 100, 6) + 1);
            assertEquals(runtime.fields.groundC(6, 6), runtime.fields.surfaceTemperatureC(6, 6), 1e-9, "no lava there");
        }
    }

    @Test
    void heatAndTheSurfaceSurviveASaveAndAReopen() throws IOException {
        TestWorld world = ground(new TestWorld());
        world.saveDirectory = dir;
        world.climate = new float[] {22f, 0.8f};
        double clock, held, hot, peak;
        int domainId, sections;
        long uid;
        HeatBudget budget;
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            WorldVolcano volcano = runtime.create("Etna", 0, 100, 0);
            uid = volcano.uid();
            domainId = volcano.domain().id;
            world.ground(-208, 288, -193, 303, 40, 100);
            runtime.service.requestSurface(1, 1);
            runtime.service.requestSurface(-13, 18);
            tick(runtime, 2);
            assertTrue(runtime.surface.observed(18, 18) && runtime.surface.observed(-200, 300));
            runtime.heat.addJ(18, 95, 18, 8e12);
            runtime.heat.addJ(-200, 95, 300, 2e13); // another region file
            tick(runtime, 100);
            assertTrue(runtime.save().regionsWritten() >= 3, "heat.cells and field.surface");
            clock = runtime.clockS();
            held = runtime.heat.energyJ();
            hot = runtime.heat.temperatureC(18, 95, 18);
            peak = runtime.heat.peakC(-200, 95, 300);
            sections = runtime.heat.sectionCount();
            budget = runtime.heat.budget;
            assertTrue(peak > 300 && sections > 1 && held > 0);
            assertFalse(runtime.save().wroteAnything(), "nothing stepped, nothing is written");
        }
        assertTrue(log.isEmpty(), log.toString());
        assertTrue(Files.isDirectory(dir.resolve("typhon")));

        int probes = world.probeCalls, reads = world.sectionReads;
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            assertEquals(clock, runtime.clockS());
            WorldVolcano volcano = runtime.volcano("Etna");
            assertEquals(uid, volcano.uid());
            assertEquals(domainId, volcano.domain().id, "the volcano has its domain again");
            assertEquals(budget.sourceJ, runtime.heat.budget.sourceJ);
            assertEquals(budget.lostToAirJ, runtime.heat.budget.lostToAirJ);
            assertEquals(budget.roundedJ, runtime.heat.budget.roundedJ);
            assertEquals(0, runtime.heat.sectionCount(), "nothing is read at open");
            assertEquals(held, runtime.heat.energyJ(), held * 1e-12, "what is on disk counts as held");
            // read where it is asked for, before any tick
            assertEquals(hot, runtime.heat.temperatureC(18, 95, 18), 1e-9);
            assertEquals(peak, runtime.heat.peakC(-200, 95, 300), peak * 0.02, "the peak is kept to a few per cent");
            assertTrue(runtime.surface.observed(18, 18));
            assertEquals(100, runtime.surface.topY(18, 18, 0));
            assertEquals(22, runtime.surface.climateC(18, 18), 1e-6);
            assertEquals(0.8, runtime.surface.downfall(18, 18), 1e-6);
            assertEquals(probes, world.probeCalls, "from the files, not from the world");
            HeatSection section = runtime.heat.section(Keys.sectionOf(18, 95, 18));
            assertEquals(domainId, section.domain.id);
            assertFalse(section.materialVerified(), "the world may have changed while it was closed: read again");
            // the rest comes in over the first steps
            runtime.tick(1, NO_LIMIT);
            assertEquals(sections, runtime.heat.sectionCount());
            runtime.serveAll();
            tick(runtime, 3);
            assertTrue(section.materialVerified() && world.sectionReads > reads);
            assertBooksClose(runtime);
            assertEquals(held, runtime.heat.energyJ(), held * 1e-3, "a few ticks later it holds what it held");

            // a deleted volcano leaves its domain to the sections that are in it
            runtime.delete(volcano);
            assertEquals(0, runtime.domains.byId(domainId).ownerUid());
            assertSame(runtime.domains.byId(domainId), runtime.heat.section(Keys.sectionOf(18, 95, 18)).domain);
            tick(runtime, 5);
            assertEquals(0, runtime.fields.volcanoAt(18, 18));
            runtime.save();
        }
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            assertTrue(runtime.volcanoes().isEmpty());
            assertEquals(hot, runtime.heat.temperatureC(18, 95, 18), 5, "the ground stays warm in the geometry it was heated in");
            assertEquals(domainId, runtime.heat.section(Keys.sectionOf(18, 95, 18)).domain.id);
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void theTickBudgetIsSharedByTheWorkThatWasDue() throws IOException {
        long[] out = new long[4];
        StepBudget.slices(2_000_000, new long[] {0, 100, 300, 0}, out);
        assertEquals(2_000_000, out[0] + out[1] + out[2] + out[3], "the shares sum to the total");
        assertTrue(out[0] >= 100_000 && out[3] >= 100_000, "an idle world keeps 5 %");
        assertEquals(3.0, (out[2] - 100_000) / (double) (out[1] - 100_000), 1e-3, "the rest goes by the work due");
        StepBudget.slices(1_000_003, new long[] {0, 0, 0, 0}, out);
        assertEquals(1_000_003, out[0] + out[1] + out[2] + out[3]);
        long[] many = new long[64], share = new long[64];
        many[5] = 9;
        StepBudget.slices(1_000_000, many, share);
        long sum = 0;
        for (long s : share) sum += s;
        assertEquals(1_000_000, sum, "more worlds than twenty floors of 5 %");

        TestWorld idle = ground(new TestWorld()), busy = ground(new TestWorld());
        try (WorldRuntime a = WorldRuntime.open(idle, "a", global(), io); WorldRuntime b = WorldRuntime.open(busy, "b", global(), io)) {
            b.create("Etna", 0, 100, 0);
            b.heat.addJ(3, 95, 3, 1e13);
            for (int i = 0; i < 20; i++) {
                long[] slices = WorldRuntime.slices(new WorldRuntime[] {a, b}, 2_000_000);
                assertEquals(2_000_000, slices[0] + slices[1]);
                a.tick(5000, slices[0]);
                b.tick(5000, slices[1]);
                b.serveAll();
            }
            long[] slices = WorldRuntime.slices(new WorldRuntime[] {a, b}, 2_000_000);
            assertEquals(100_000, slices[0], "the world with nothing to do has the floor");
            assertEquals(1_900_000, slices[1]);
        }

        // a spent budget leaves the work due, and it is done later: nothing is dropped
        StepBudget budget = new StepBudget(0);
        assertTrue(budget.spent());
        assertFalse(StepBudget.unlimited().spent());
        EngineSet set = new EngineSet();
        int[] calls = new int[1];
        set.add(new Engine() {
            @Override public String id() { return "probe"; }
            @Override public void step(double clockS, StepBudget b) {
                calls[0]++;
                assertTrue(b.spent(), "an engine given no time is told so");
            }
            @Override public void blockChanged(int x, int y, int z) {}
            @Override public void sectionObserved(long sectionKey, byte[] kinds4096) {}
            @Override public void sectionUnloaded(long sectionKey) {}
            @Override public void beforeSave() {}
            @Override public EngineStats stats() { return EngineStats.NONE; }
        }, 1);
        set.step(1, 0);
        assertEquals(1, calls[0]);

        // an engine after one that took the whole slice still gets the floor of its own share
        EngineSet overrun = new EngineSet();
        boolean[] given = new boolean[1];
        overrun.add(probe("hog", b -> {
            long end = System.nanoTime() + 3_000_000;
            while (System.nanoTime() < end) Thread.onSpinWait();
        }), 1);
        overrun.add(probe("after", b -> given[0] = !b.spent()), 1);
        overrun.step(1, 2_000_000);
        assertTrue(given[0], "the engine after the overrun got its floor");
    }

    private static Engine probe(String id, java.util.function.Consumer<StepBudget> step) {
        return new Engine() {
            @Override public String id() { return id; }
            @Override public void step(double clockS, StepBudget b) { step.accept(b); }
            @Override public void blockChanged(int x, int y, int z) {}
            @Override public void sectionObserved(long sectionKey, byte[] kinds4096) {}
            @Override public void sectionUnloaded(long sectionKey) {}
            @Override public void beforeSave() {}
            @Override public EngineStats stats() { return EngineStats.NONE; }
        };
    }

    @Test
    void workLeftByASpentBudgetStaysDue() throws IOException {
        TestWorld world = ground(new TestWorld());
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            runtime.create("Etna", 0, 100, 0);
            runtime.heat.maxLagS = Double.MAX_VALUE;
            runtime.heat.addJ(3, 95, 3, 1e13);
            for (int i = 0; i < 20; i++) runtime.tick(1000, 0); // no time at all
            assertEquals(0, runtime.heat.steps());
            assertTrue(runtime.heat.stats().lagS() > 0, "the lag is reported");
            double held = runtime.heat.energyJ();
            runtime.tick(1, NO_LIMIT);
            assertTrue(runtime.heat.steps() > 0);
            assertEquals(0, runtime.heat.stats().lagS());
            assertTrue(held > 0);
            assertBooksClose(runtime);
        }
    }
}
