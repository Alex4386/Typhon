package me.alex4386.typhon.core.radiant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.EngineSet;
import me.alex4386.typhon.core.job.JobScheduler;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.lava.LavaWorld;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.terrain.TerrainView;
import me.alex4386.typhon.core.testing.TerrainWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/** The source set, section store, reach, shielding and receivers of P29 (radiant heat, step R2). */
class RadiantFieldTest {
    static final GeoScale SCALE = new GeoScale(5, 40, 63, 1);
    static final Magma BASALT = new Magma(50, 1150, 0.1, 0);
    static final double AIR_C = 20, HUMIDITY = 0.6;

    /** A world for the field: a lava world on a terrain function, jobs stepped by the test, workers inline. */
    static final class Rig implements RadiantField.World {
        final TerrainWorld host;
        final LavaWorld lava;
        final JobScheduler jobs = new JobScheduler();
        final RadiantField field;
        final LongArrayList asked = new LongArrayList();
        final List<double[]> vents = new ArrayList<>();
        /** Blocks the section copies show as other than air. */
        final Map<Long, BlockKind> blocks = new HashMap<>();
        boolean on = true;
        long tick;

        Rig(TerrainWorld host) {
            this.host = host;
            this.lava = new LavaWorld(new WorldReads(host));
            lava.defaultAmbientC = AIR_C;
            this.field = new RadiantField(this);
            field.gate = () -> on;
        }

        LavaField field(LavaConfig config) {
            return lava.field(1, "main", config, SCALE, new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE), 0, 0);
        }

        /** A hot spatter deposit 1 m thick at 1100 °C, laid now on the floor at {@code floorY}. */
        void spatter(int x, int z, int floorY) {
            lava.deposits.book(x, z, floorY, 1.0, SCALE.metresPerBlock(), BlockKind.SCORIA, DepositGround.Source.BALLISTIC, 50, 1100,
                    lava.clockS(), false);
        }

        void tick() {
            tick++;
            field.tick();
            jobs.run(StepBudget.unlimited());
        }

        /** Answers every section asked for from {@link #blocks}: air where nothing is set. */
        void serve() {
            for (int i = 0; i < asked.size(); i++) {
                long key = asked.getLong(i);
                byte[] kinds = new byte[4096];
                int bx = Keys.sectionX(key) << 4, by = Keys.sectionY(key) << 4, bz = Keys.sectionZ(key) << 4;
                for (int l = 0; l < 4096; l++) {
                    BlockKind k = blocks.get(pos(bx + Keys.localX(l), by + Keys.localY(l), bz + Keys.localZ(l)));
                    kinds[l] = (byte) (k == null ? BlockKind.AIR : k).ordinal();
                }
                field.sections.sectionObserved(key, kinds);
            }
            asked.clear();
        }

        static long pos(int x, int y, int z) {
            return RadiantField.pack(x, y, z);
        }

        @Override public double clockS() { return lava.clockS(); }
        @Override public long tickCount() { return tick; }
        @Override public LavaWorld lava() { return lava; }
        @Override public GeoScale scaleAt(int x, int z) { return SCALE; }
        @Override public int floorY(int x, int z) { return HostWorld.UNKNOWN; }

        @Override
        public void vents(RadiantField.VentSink sink) {
            for (double[] v : vents) sink.vent((int) v[0], (int) v[1], (int) v[2], v[3], v[4], v[5], AIR_C, SCALE);
        }

        @Override public TerrainView terrain() { return null; }

        @Override
        public void air(int x, int y, int z, double[] out) {
            out[0] = AIR_C;
            out[1] = HUMIDITY;
        }

        @Override public int minY() { return host.minY(); }
        @Override public int maxY() { return host.maxY(); }
        @Override public void requestSection(long sectionKey) { asked.add(sectionKey); }
        @Override public JobScheduler jobs() { return jobs; }
        @Override public Executor workers() { return Runnable::run; }
    }

    static Rig flat() {
        return new Rig(new TerrainWorld((x, z) -> 99));
    }

    static LavaConfig unbounded() {
        LavaConfig config = new LavaConfig();
        config.maxCellUpdatesPerStep = config.maxBlocksPerStep = Integer.MAX_VALUE;
        return config;
    }

    static double skin(Rig rig, long key) {
        RadiantField.Flux flux = rig.field.flux(key);
        assertNotNull(flux, "no result for " + key);
        return flux.skinWPerM2();
    }

    @Test
    void aStoneWallAndAPlankWallShieldAll() {
        Rig rig = flat();
        rig.spatter(0, 0, 99);
        rig.field.passNow();
        assertEquals(1, rig.field.sources().elements());
        // a receiver three blocks off, half a block over the hot top (y 100)
        rig.field.request(1, 3.5, 100.5, 0.5);
        rig.tick();
        double open = skin(rig, 1);
        assertTrue(open > Radiance.Q_FLOOR, "open: " + open);
        assertFalse(rig.asked.isEmpty(), "the sections around the receiver are asked for");
        // the same, with the sections copied and nothing in the way
        rig.serve();
        rig.field.request(1, 3.5, 100.5, 0.5);
        rig.tick();
        assertEquals(open, skin(rig, 1), 1e-9 * open, "an empty section shields nothing");
        for (BlockKind wall : new BlockKind[] {BlockKind.ROCK, BlockKind.VEGETATION}) {
            for (int y = 99; y <= 102; y++) for (int z = -2; z <= 2; z++) rig.blocks.put(Rig.pos(2, y, z), wall);
            // a block placed in a copied section drops its copy, and it is asked for again
            rig.field.sections.blockChanged(2, 100, 0);
            assertFalse(rig.field.sections.holds(Keys.sectionOf(2, 100, 0)));
            assertTrue(rig.asked.contains(Keys.sectionOf(2, 100, 0)));
            rig.serve();
            rig.field.request(1, 3.5, 100.5, 0.5);
            rig.tick();
            assertEquals(0, skin(rig, 1), "a wall of " + wall);
            for (double face : rig.field.flux(1).facesWPerM2()) assertEquals(0, face);
        }
    }

    @Test
    void lavaOverAHotColumnHidesIt() {
        TerrainWorld world = new TerrainWorld((x, z) -> Math.abs(x) <= 1 && Math.abs(z) <= 1 ? 98 : 100);
        Rig rig = new Rig(world);
        rig.spatter(0, 0, 98);
        rig.spatter(40, 0, 100);
        assertEquals(2, rig.lava.deposits.hotColumns());
        LavaField pond = rig.field(unbounded());
        pond.add(0, 0, 9 * 5 * SCALE.columnAreaM2(), BASALT);
        for (int t = 0; t < 120; t += 10) {
            rig.lava.advance(world, 10);
            pond.step(world, 10);
        }
        assertTrue(rig.lava.moltenAt(0, 0));
        rig.field.passNow();
        RadianceSources s = rig.field.sources();
        int columns = 0, cells = 0;
        for (int i = 0; i < s.elements(); i++) {
            if (s.type[i] == RadianceSources.COLUMN) {
                columns++;
                assertEquals(40.5, s.ex[i], "the column the lava does not cover");
            } else if (s.type[i] == RadianceSources.CELL) {
                cells++;
            }
        }
        assertEquals(1, columns);
        assertTrue(cells > 0);
    }

    /** A square of lava tops at 1100 °C under a 1 cm crust, {@code n} × {@code n} blocks from (0, 0), tops at y 100. */
    static RadianceSources field(int n) {
        RadianceSources.Copy copy = new RadianceSources.Copy();
        LavaConfig config = new LavaConfig();
        for (int x = 0; x < n; x++)
            for (int z = 0; z < n; z++) copy.cells.add(new RadianceSources.Copy.Cell(x, z, 100, 1100, 0.01, AIR_C, SCALE, config));
        return RadianceSources.build(copy);
    }

    /** A pass's copy is used again by the next: emptied and filled, it builds what a new copy of the same surfaces builds. */
    @Test
    void aCopyUsedAgainBuildsWhatANewOneBuilds() {
        LavaConfig config = new LavaConfig();
        RadianceSources.Copy used = new RadianceSources.Copy();
        // a larger pass before: more tops and columns than the next, which must leave nothing behind
        for (int x = 0; x < 90; x++)
            for (int z = 0; z < 3; z++) {
                used.cells.add(x, z, 100, 1150, 0.02, AIR_C, SCALE, config);
                used.columns.add(x, z + 10, 99, 900, 0.5, 0, 2.5e6, AIR_C, SCALE);
            }
        RadianceSources.build(used);
        used.clear();
        RadianceSources.Copy fresh = new RadianceSources.Copy();
        for (RadianceSources.Copy c : new RadianceSources.Copy[] {used, fresh}) {
            c.clockS = 100;
            c.diffusivity = 1e-6;
            for (int x = 0; x < 20; x++) c.cells.add(new RadianceSources.Copy.Cell(x, 0, 100, 1100, 0.01, AIR_C, SCALE, config));
            for (int x = 0; x < 7; x++) c.columns.add(new RadianceSources.Copy.Column(x, 5, 99, 800, 0.4, 50, 2.6e6, AIR_C, SCALE));
        }
        RadianceSources a = RadianceSources.build(used), b = RadianceSources.build(fresh);
        assertEquals(b.elements(), a.elements());
        assertEquals(b.patches(), a.patches());
        assertEquals(b.totalPowerW(), a.totalPowerW());
        RadiantField.Flux fa = new RadiantField.Tracer(a, new Long2ObjectOpenHashMap<>(), null, true).flux(10, 103, 3, AIR_C, HUMIDITY);
        RadiantField.Flux fb = new RadiantField.Tracer(b, new Long2ObjectOpenHashMap<>(), null, true).flux(10, 103, 3, AIR_C, HUMIDITY);
        assertEquals(fb.skinWPerM2(), fa.skinWPerM2());
    }

    @Test
    void theReachLeavesOutLessThanTheFloor() {
        RadianceSources src = field(64);
        RadiantField.Tracer reach = new RadiantField.Tracer(src, new Long2ObjectOpenHashMap<>(), null, false);
        RadiantField.Tracer full = new RadiantField.Tracer(src, new Long2ObjectOpenHashMap<>(), null, true);
        int fullProbes = 0;
        for (int[] at : new int[][] {{32, 102, 32}, {-3, 101, 10}, {80, 103, 20}, {200, 110, 32}, {400, 100, -50}, {900, 105, 900}}) {
            RadiantField.Flux a = reach.flux(at[0], at[1], at[2], AIR_C, HUMIDITY), b = full.flux(at[0], at[1], at[2], AIR_C, HUMIDITY);
            fullProbes = b.probes();
            System.out.printf("receiver at (%d, %d, %d): reach %.1f W/m² in %d probes, full sum %.1f W/m² in %d%n", at[0], at[1], at[2],
                    a.skinWPerM2(), a.probes(), b.skinWPerM2(), b.probes());
            assertTrue(Math.abs(a.skinWPerM2() - b.skinWPerM2()) < Radiance.Q_FLOOR, "skin at " + at[0] + ", " + at[2]);
            for (int f = 0; f < 6; f++) assertTrue(Math.abs(a.facesWPerM2()[f] - b.facesWPerM2()[f]) < Radiance.Q_FLOOR, "face " + f);
            assertTrue(a.probes() <= b.probes());
        }
        // every node of the grid, visited by the full sum: 1 coarse cell, 16 chunks, 256 patches
        assertEquals(1 + 16 + 256, fullProbes);
    }

    @Test
    void aFarReceiverFromALargeFieldCostsABoundedNumberOfProbes() {
        RadianceSources src = field(128);
        RadiantField.Tracer reach = new RadiantField.Tracer(src, new Long2ObjectOpenHashMap<>(), null, false);
        // all the power at the nearest coarse cell is under the floor: one probe
        RadiantField.Flux far = reach.flux(20_000, 100, 64, AIR_C, HUMIDITY);
        assertEquals(1, far.probes());
        assertFalse(src.reaches(20_000.5, 64.5));
        // near the edge of the reach: only the nearest nodes, until the power left is under the floor at their distance
        RadiantField.Flux edge = reach.flux(900, 100, 64, AIR_C, HUMIDITY);
        assertTrue(src.reaches(900.5, 64.5));
        System.out.printf("receiver 772 blocks off a 128² field: %.1f W/m² in %d probes (grid: %d patches)%n", edge.skinWPerM2(),
                edge.probes(), src.patches());
        assertTrue(edge.probes() < src.patches() / 2, "probes: " + edge.probes());
    }

    @Test
    void aFountainFallsOffAsTheFarFieldAndItsSegmentsAddUp() {
        RadianceSources.Copy copy = new RadianceSources.Copy();
        double radius = 5, height = 47, exitK = 1373;
        copy.vents.add(new RadianceSources.Copy.Vent(0, 100, 0, radius, height, exitK, AIR_C, SCALE));
        RadianceSources src = RadianceSources.build(copy);
        double sum = 0;
        int segments = 0;
        for (int i = 0; i < src.elements(); i++) {
            assertEquals(RadianceSources.SEGMENT, src.type[i]);
            sum += src.heightM[i];
            segments++;
        }
        assertEquals(10, segments);
        assertEquals(height, sum, 1e-9);
        double e = Radiance.netExitance(copy.surface.emissivity, exitK, AIR_C + Radiance.ZERO_C);
        RadiantField.Tracer tracer = new RadiantField.Tracer(src, new Long2ObjectOpenHashMap<>(), null, false);
        // receivers on +x at the fountain's middle height (y 104.7); the -x face looks at it
        double[] ratio = new double[2];
        int[] blocks = {60, 120};
        for (int i = 0; i < 2; i++) {
            RadiantField.Flux flux = tracer.flux(blocks[i], 104, 0, AIR_C, HUMIDITY);
            double d = blocks[i] * SCALE.metresPerBlock();
            double tau = Radiance.transmissivity(d, AIR_C, HUMIDITY);
            double expected = e * tau * 2 * radius * height / (Math.PI * d * d);
            System.out.printf("fountain at %.0f m: %.1f W/m² (far field of the whole cylinder %.1f)%n", d, flux.facesWPerM2()[1], expected);
            assertEquals(expected, flux.facesWPerM2()[1], 0.02 * expected);
            ratio[i] = flux.facesWPerM2()[1] * d * d / tau;
        }
        assertEquals(ratio[0], ratio[1], 0.02 * ratio[0], "1/d² with τ taken out");
    }

    /** A fissure's curtain of {@code n} segments of {@code lengthM} along the strike (3-4-5 triangle), centred on (0, 0), its foot at y 100. */
    static RadianceSources.Copy curtain(int n, double lengthM, double widthM, double heightM, double exitK) {
        RadianceSources.Copy copy = new RadianceSources.Copy();
        double strike = Math.atan2(3, 4), bm = SCALE.metresPerBlock();
        for (int i = 0; i < n; i++) {
            double along = (i - (n - 1) / 2.0) * lengthM / bm;
            int ends = (i == 0 ? RadianceSources.Copy.Curtain.OPEN_START : 0) | (i == n - 1 ? RadianceSources.Copy.Curtain.OPEN_END : 0);
            copy.curtains.add(new RadianceSources.Copy.Curtain(along * 0.8, 100, along * 0.6, lengthM, widthM, strike, ends, heightM, exitK, AIR_C,
                    SCALE));
        }
        return copy;
    }

    @Test
    void aCurtainOfFireIsHotterBesideItThanOffItsEndAndSumsAsACylinderOfItsArea() {
        int n = 5;
        double length = 40, width = 2, height = 100, exitK = 1373, bm = SCALE.metresPerBlock();
        RadianceSources.Copy copy = curtain(n, length, width, height, exitK);
        RadianceSources src = RadianceSources.build(copy);
        // stacked about square: 40, 40 and 20 m high, five times
        assertEquals(15, src.elements());
        double area = 0;
        for (int i = 0; i < src.elements(); i++) {
            assertEquals(RadianceSources.CURTAIN, src.type[i]);
            area += src.area[i];
        }
        // both faces, the two open ends and the top: inner ends touch the next segment
        double lateral = 2 * n * length * height + 2 * width * height;
        assertEquals(lateral + n * length * width, area, 1e-6);
        RadiantField.Tracer tracer = new RadiantField.Tracer(src, new Long2ObjectOpenHashMap<>(), null, true);
        double midY = 100 + height / 2 / bm, cos = 0.8, sin = 0.6, half = n * length / 2 / bm;

        // beside the middle against off its end, the same distance from the curtain
        for (double d : new double[] {20, 100, 400}) {
            double b = d / bm;
            double beside = tracer.at(-sin * b, midY, cos * b, AIR_C, HUMIDITY).skinWPerM2();
            double end = tracer.at(cos * (half + b), midY, sin * (half + b), AIR_C, HUMIDITY).skinWPerM2();
            System.out.printf("curtain %.0f m beside: %.0f W/m², %.0f m off its end: %.0f W/m²%n", d, beside, d, end);
            assertTrue(beside > 2 * end, d + " m: beside " + beside + ", end " + end);
        }

        // far off, around the curtain at its middle height: the mean is a cylinder's of the same emitting area
        RadianceSources.Copy pipe = new RadianceSources.Copy();
        double radius = lateral / (2 * Math.PI * height);
        pipe.vents.add(new RadianceSources.Copy.Vent(0, 100, 0, radius, height, exitK, AIR_C, SCALE));
        RadiantField.Tracer cylinder = new RadiantField.Tracer(RadianceSources.build(pipe), new Long2ObjectOpenHashMap<>(), null, true);
        double ring = 3000 / bm, sumCurtain = 0, sumCylinder = 0;
        int around = 72;
        for (int k = 0; k < around; k++) {
            double a = 2 * Math.PI * (k + 0.5) / around;
            // the pipe's cylinder stands on the middle of block (0, 0)
            sumCurtain += tracer.at(ring * Math.cos(a), midY, ring * Math.sin(a), AIR_C, HUMIDITY).skinWPerM2();
            sumCylinder += cylinder.at(0.5 + ring * Math.cos(a), midY, 0.5 + ring * Math.sin(a), AIR_C, HUMIDITY).skinWPerM2();
        }
        System.out.printf("3 km around: curtain %.3f W/m², cylinder of r %.1f m %.3f W/m² (mean)%n", sumCurtain / around, radius,
                sumCylinder / around);
        // stated tolerance: 3 %, the ring's 72 samples of |cos φ| and the stacking of the curtain
        assertEquals(sumCylinder, sumCurtain, 0.03 * sumCylinder);
    }

    @Test
    void aCurtainsNearAndFarFormsMeetAndItsInsideSeesItAllAround() {
        double length = 40, height = 40, exitK = 1373, bm = SCALE.metresPerBlock();
        RadianceSources src = RadianceSources.build(curtain(1, length, 2, height, exitK));
        assertEquals(1, src.elements());
        RadiantField.Tracer tracer = new RadiantField.Tracer(src, new Long2ObjectOpenHashMap<>(), null, true);
        double midY = 100 + height / 2 / bm;
        // the near form is exact within 3 sides (120 m); beyond it the far form takes over. They meet there to within
        // the far form's own error for a square seen from 3 sides off, about 3.5 % high (stated tolerance 5 %)
        double near = 119.9 / bm, far = 120.1 / bm;
        double qNear = tracer.at(-0.6 * near, midY, 0.8 * near, AIR_C, HUMIDITY).skinWPerM2();
        double qFar = tracer.at(-0.6 * far, midY, 0.8 * far, AIR_C, HUMIDITY).skinWPerM2();
        System.out.printf("curtain face-on at 120 m: near form %.1f, far form %.1f W/m²%n", qNear, qFar);
        assertEquals(qNear, qFar, 0.05 * qNear);
        assertTrue(qFar >= qNear, "the far form is the upper one");
        // close to its face it is nearly a plane: almost all of E
        double e = Radiance.netExitance(new RadianceSources.Copy().surface.emissivity, exitK, AIR_C + Radiance.ZERO_C);
        double close = 1.5 / bm;
        double q = tracer.at(-0.6 * close, midY, 0.8 * close, AIR_C, HUMIDITY).skinWPerM2();
        assertTrue(q > 0.9 * e && q <= e * (1 + 1e-9), "1.5 m off the face: " + q + " of " + e);
        RadiantField.Flux inside = tracer.at(0, midY, 0, AIR_C, HUMIDITY);
        for (double face : inside.facesWPerM2()) assertEquals(e, face, 1e-9 * e);
    }

    @Test
    void anUnloadedChunkDropsOnlyItsOwnCopies() {
        RadiantSections store = new RadiantSections(k -> {});
        LongOpenHashSet want = new LongOpenHashSet();
        for (int x = 0; x < 4; x++) for (int z = 0; z < 4; z++) for (int y = 0; y < 3; y++) want.add(Keys.section(x, y, z));
        store.want(want);
        for (long key : want) store.sectionObserved(key, new byte[4096]);
        assertEquals(48, store.size());
        assertEquals(16, store.columnsIndexed());
        store.chunkUnloaded(1, 2);
        assertEquals(45, store.size());
        assertEquals(15, store.columnsIndexed());
        assertFalse(store.holds(Keys.section(1, 0, 2)));
        assertTrue(store.holds(Keys.section(1, 0, 1)));
        // a block change and an unwanted column leave the index as the copies
        store.blockChanged(0, 0, 0);
        LongOpenHashSet fewer = new LongOpenHashSet();
        for (int y = 0; y < 3; y++) fewer.add(Keys.section(3, y, 3));
        store.want(fewer);
        assertEquals(3, store.size());
        assertEquals(1, store.columnsIndexed());
        store.chunkUnloaded(3, 3);
        assertEquals(0, store.size());
        assertEquals(0, store.columnsIndexed());
    }

    @Test
    void aReceiverOverTheFountainSeesOnlyItsOpenTop() {
        RadianceSources.Copy copy = new RadianceSources.Copy();
        double radius = 5, height = 47, exitK = 1373;
        copy.vents.add(new RadianceSources.Copy.Vent(0, 100, 0, radius, height, exitK, AIR_C, SCALE));
        RadianceSources src = RadianceSources.build(copy);
        double e = Radiance.netExitance(copy.surface.emissivity, exitK, AIR_C + Radiance.ZERO_C);
        RadiantField.Tracer tracer = new RadiantField.Tracer(src, new Long2ObjectOpenHashMap<>(), null, true);
        double top = SCALE.elevationM(100) + height;
        for (double above : new double[] {2, 20, 300}) {
            RadiantField.Flux flux = tracer.at(0.5, SCALE.yAtElevation(top + above), 0.5, AIR_C, HUMIDITY);
            // the open top end-on: a coaxial disc of radius r (B-12), here taken as a square of the same area
            double expected = e * Radiance.coaxialDisc(above, radius) * Radiance.transmissivity(above, AIR_C, HUMIDITY);
            System.out.printf("%.0f m over the fountain: %.1f W/m² down, %.1f skin (disc %.1f)%n", above, flux.facesWPerM2()[3],
                    flux.skinWPerM2(), expected);
            assertEquals(expected, flux.facesWPerM2()[3], 0.05 * expected, above + " m over the top");
            assertEquals(0, flux.facesWPerM2()[2], "the up face looks away");
            assertTrue(flux.skinWPerM2() < 1.05 * expected, "skin " + above + " m over the top");
        }
        // inside the clot column, at its middle height, it is all around
        RadiantField.Flux inside = tracer.at(0.5, SCALE.yAtElevation(SCALE.elevationM(100) + height / 2), 0.5, AIR_C, HUMIDITY);
        for (double face : inside.facesWPerM2()) assertEquals(e, face, 1e-9 * e);
    }

    @Test
    void aFountainDoesNotLiftTheCentreOfItsPatchsTops() {
        LavaConfig config = new LavaConfig();
        RadianceSources.Copy tops = new RadianceSources.Copy(), vent = new RadianceSources.Copy(), both = new RadianceSources.Copy();
        for (int x = 0; x < 4; x++)
            for (int z = 0; z < 4; z++) {
                RadianceSources.Copy.Cell c = new RadianceSources.Copy.Cell(x, z, 100, 1100, 0.01, AIR_C, SCALE, config);
                tops.cells.add(c);
                both.cells.add(c);
            }
        RadianceSources.Copy.Vent fountain = new RadianceSources.Copy.Vent(1, 100, 1, 5, 300, 1373, AIR_C, SCALE);
        vent.vents.add(fountain);
        both.vents.add(fountain);
        RadianceSources s = RadianceSources.build(both);
        assertEquals(1, s.patches());
        assertEquals(100, s.cy[0], 1e-9, "the centre of the tops, not of the fountain");
        // 200 m off and 50 m over the pool: the tops in the far form, and the fountain, add up
        double[] at = {41.5, SCALE.yAtElevation(SCALE.elevationM(100) + 50), 1.5};
        double[] faces = new double[6];
        for (RadianceSources set : new RadianceSources[] {RadianceSources.build(tops), RadianceSources.build(vent)}) {
            RadiantField.Flux f = new RadiantField.Tracer(set, new Long2ObjectOpenHashMap<>(), null, true).at(at[0], at[1], at[2], AIR_C,
                    HUMIDITY);
            for (int k = 0; k < 6; k++) faces[k] += f.facesWPerM2()[k];
        }
        RadiantField.Flux f = new RadiantField.Tracer(s, new Long2ObjectOpenHashMap<>(), null, true).at(at[0], at[1], at[2], AIR_C, HUMIDITY);
        System.out.printf("pool and fountain 200 m off: -x %.1f, down %.1f W/m² (apart %.1f, %.1f)%n", f.facesWPerM2()[1], f.facesWPerM2()[3],
                faces[1], faces[3]);
        assertTrue(faces[3] > 0, "the down face sees the pool");
        for (int k = 0; k < 6; k++) assertEquals(faces[k], f.facesWPerM2()[k], 0.01 * faces[k] + 1e-9, "face " + k);
    }

    @Test
    void aDepositColumnIsPrunedAtItsExpiryWithTheSwitchesOff() {
        Rig rig = flat();
        rig.on = false;
        rig.spatter(0, 0, 99);
        assertEquals(1, rig.lava.deposits.hotColumns());
        DepositLedger.HotRead hot = new DepositLedger.HotRead();
        assertTrue(rig.lava.deposits.readHot(rig.lava.deposits.hotKeys()[0], hot));
        assertTrue(hot.expiryS > rig.lava.clockS());
        System.out.printf("1 m of spatter at 1100 °C radiates over the floor for %.0f s%n", hot.expiryS - rig.lava.clockS());
        // its exitance at the expiry is the floor
        double surface = Radiance.depositSurfaceK(hot.frozenC, hot.slabM, hot.expiryS - hot.frozenAtS,
                rig.lava.rock.groundConductivityWPerMK / rig.lava.rock.groundHeatCapacityJPerM3K, hot.volumetricHeat, AIR_C,
                rig.lava.rock.emissivity, rig.lava.rock.convectionWPerM2K);
        assertEquals(Radiance.Q_FLOOR, Radiance.netExitance(rig.lava.rock.emissivity, surface, AIR_C + Radiance.ZERO_C), 1);
        rig.lava.clock(hot.expiryS - 1);
        rig.tick();
        rig.lava.deposits.drain(StepBudget.unlimited());
        assertEquals(1, rig.lava.deposits.hotColumns());
        rig.lava.clock(hot.expiryS + 1);
        rig.tick();
        rig.lava.deposits.drain(StepBudget.unlimited());
        assertEquals(0, rig.lava.deposits.hotColumns());
        assertEquals(0, rig.field.passes);
    }

    @Test
    void aCopyIsDroppedWhenItsSectionChangesOrUnloads() {
        LongArrayList asked = new LongArrayList();
        RadiantSections sections = new RadiantSections(asked::add);
        EngineSet engines = new EngineSet();
        engines.observe(sections);
        long a = Keys.section(0, 6, 0), b = Keys.section(1, 6, 0), other = Keys.section(9, 9, 9);
        sections.want(new LongOpenHashSet(new long[] {a, b}));
        assertEquals(2, asked.size());
        byte[] kinds = new byte[4096];
        engines.sectionObserved(a, kinds);
        engines.sectionObserved(b, kinds);
        engines.sectionObserved(other, kinds);
        assertTrue(sections.holds(a) && sections.holds(b));
        assertFalse(sections.holds(other), "a section nobody wants passes by");
        kinds[0] = 5;
        assertEquals(0, sections.snapshot().get(a)[0], "the copy is its own");
        // a block placed in a copied section drops the copy, which is asked for again
        engines.blockChanged(3, 100, 4);
        assertFalse(sections.holds(a));
        assertEquals(a, asked.getLong(asked.size() - 1));
        engines.sectionUnloaded(b);
        assertFalse(sections.holds(b));
        engines.sectionObserved(a, kinds);
        assertTrue(sections.holds(a));
        sections.chunkUnloaded(0, 0);
        assertFalse(sections.holds(a));
    }

    @Test
    void theSectionCapHoldsUnderManyReceivers() {
        Rig rig = flat();
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) rig.spatter(x, z, 99);
        rig.field.passNow();
        long key = 0;
        for (int round = 0; round < 2; round++) {
            for (int cx = -1; cx <= 1; cx++)
                for (int cz = -1; cz <= 1; cz++)
                    for (int k = -100; k <= 100; k++) rig.field.request(key++, cx * 16 + 0.5, k * 16 + 0.5 + round, cz * 16 + 0.5);
            rig.tick();
            assertTrue(rig.asked.size() <= RadiantSections.CAP, "asked: " + rig.asked.size());
            rig.serve();
            assertTrue(rig.field.sections.size() <= RadiantSections.CAP, "held: " + rig.field.sections.size());
        }
        assertTrue(rig.field.sections.size() > RadiantSections.CAP / 2);
    }

    @Test
    void resultsHoldOnlyTheLastBatchsKeys() {
        Rig rig = flat();
        rig.spatter(0, 0, 99);
        rig.field.passNow();
        rig.field.request(1, 2.5, 100.5, 0.5);
        rig.field.request(2, 2.7, 100.2, 0.9);
        rig.field.request(4, 400.5, 100.5, 0.5);
        rig.tick();
        assertNotNull(rig.field.flux(1));
        assertTrue(rig.field.flux(1) == rig.field.flux(2), "one block, one computation");
        assertEquals(0, skin(rig, 4), "out of reach");
        rig.field.request(3, -2.5, 100.5, 0.5);
        rig.tick();
        assertNotNull(rig.field.flux(3));
        assertNull(rig.field.flux(1));
        assertNull(rig.field.flux(4));
        assertEquals(1, rig.field.results());
        // switched off: everything goes, and nothing waits
        rig.field.request(5, 2.5, 100.5, 0.5);
        rig.on = false;
        rig.tick();
        assertNull(rig.field.flux(3));
        assertTrue(rig.field.sources().isEmpty());
        assertEquals(0, rig.field.sections.size());
        rig.on = true;
        rig.tick();
        assertNull(rig.field.flux(5), "a request made before the switch went off is dropped");
    }

    /** The same pond and deposit, read by the source job every 10 s or never. */
    static long[] pond(boolean read) {
        TerrainWorld world = new TerrainWorld((x, z) -> Math.abs(x) <= 2 && Math.abs(z) <= 2 ? 97 : 100);
        Rig rig = new Rig(world);
        LavaField pond = rig.field(unbounded());
        pond.add(0, 0, 25 * 6 * SCALE.columnAreaM2(), BASALT);
        int sleeping = 0;
        for (int t = 0; t < 1800; t += 10) {
            rig.lava.advance(world, 10);
            pond.step(world, 10);
            if (t == 600) rig.spatter(20, 0, 100);
            if (read) {
                rig.field.passNow();
                assertTrue(rig.field.sources().elements() > 0);
            }
            sleeping = Math.max(sleeping, pond.stats().sleepingCells());
        }
        assertTrue(sleeping > 0, "the pond's cells sleep");
        DepositLedger ledger = rig.lava.deposits;
        DepositGround.Column g = ledger.stored(20, 100, 0);
        DepositLedger.HotRead hot = new DepositLedger.HotRead();
        assertTrue(ledger.readHot(Keys.column(20, 0), hot));
        return new long[] {pond.stateHash(), Double.doubleToLongBits(ledger.bookedM), ledger.hotColumns(), Double.doubleToLongBits(hot.expiryS),
                g.topY, Float.floatToIntBits(g.frozenC), Float.floatToIntBits(g.slabM), Double.doubleToLongBits(g.frozenAtS)};
    }

    @Test
    void readingTheSourcesChangesNoState() {
        long[] read = pond(true), unread = pond(false);
        assertEquals(java.util.Arrays.toString(unread), java.util.Arrays.toString(read));
    }
}
