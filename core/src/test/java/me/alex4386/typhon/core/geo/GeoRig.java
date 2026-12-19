package me.alex4386.typhon.core.geo;

import me.alex4386.typhon.core.gas.GasSpecies;
import me.alex4386.typhon.core.heat.HeatSink;
import me.alex4386.typhon.core.heat.HeatSource;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.plumbing.Site;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.LongConsumer;

/**
 * The reference scenario of the geothermal tests: a slope of scoria that crosses the datum (sea
 * level), so that the water table lies deep under its upper part and at the ground of its lower
 * part; a band of tight rock on the lower part; a lake at the foot; a volcano; and a hot shallow
 * body, four steady intrusions a few blocks under the slope, the last near the lake's shore. Fixed inputs: nothing in it is rolled.
 */
final class GeoRig implements AutoCloseable {
    static final long NO_LIMIT = Long.MAX_VALUE;
    static final int MIN = -48, MAX = 96;
    /** One call of {@link #hours} is 1000 ticks: an hour of the world's clock at the default time scale. */
    static final int HOUR_TICKS = 1000;
    /**
     * The hour is ticked in calls of 100 ticks (360 s): an engine gives up the time it is behind past its
     * {@code maxLagS} (600 s), and a call an hour long would put every section that steps faster than
     * every 450 s that far behind at once.
     */
    static final int CALL_TICKS = 100;
    /** Surface of the lake at the foot of the slope. */
    static final int LAKE_Y = 58;

    final TestWorld world;
    final WorldRuntime runtime;
    /** Whether a player stands over the body; effects drained so far, by kind. */
    boolean watching = true;
    final int[] effects = new int[WorldEffect.values().length];
    final java.util.ArrayList<int[]> effectAt = new java.util.ArrayList<>();
    final WorldVolcano volcano;
    final int[] viewerX = {30}, viewerY = {70}, viewerZ = {8};

    /** Y of the ground at a column: one block lower every 10 blocks towards +x, along steps that run askew to the 4-block cells. */
    static int ground(int x, int z) {
        return 64 - Math.floorDiv(3 * x + z - 8, 30);
    }

    static TestWorld terrain() {
        TestWorld world = new TestWorld();
        for (int x = MIN; x < MAX; x++) {
            for (int z = MIN; z < MAX; z++) {
                world.fill(x, z, -64, -55, BlockKind.LAVA);
                world.fill(x, z, -50, ground(x, z), BlockKind.SCORIA);
                if (x >= 40 && x < 60) world.set(x, ground(x, z), z, BlockKind.ROCK);
                // a lake at the foot of the slope: it holds the water table, which meets the ground at its shore
                if (ground(x, z) < LAKE_Y) world.fill(x, z, ground(x, z) + 1, LAKE_Y, BlockKind.WATER);
            }
        }
        return world;
    }

    GeoRig(Path saveDirectory) throws IOException {
        this(terrain(), saveDirectory);
    }

    /** Over a world that exists: a reopened save. */
    GeoRig(TestWorld world, Path saveDirectory) throws IOException {
        this.world = world;
        world.saveDirectory = saveDirectory;
        runtime = open();
        volcano = runtime.volcano("Etna") != null ? runtime.volcano("Etna") : runtime.create("Etna", 60, ground(60, 60) + 1, 60);
        // the regional stress turns with the volcano's uid, which is random: two runs are only the same
        // scenario with the same direction (any fixed one; a reopened save has it from its file anyway)
        volcano.plumbing.site().stressAzimuthRad = Site.azimuth(1);
        runtime.settings.set(Settings.WATER_SCAN_SECTIONS_PER_TICK, 512);
        runtime.settings.set(Settings.WATER_INITIAL_DEPTH, 0);
    }

    private WorldRuntime open() throws IOException {
        SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
        global.set(Settings.SPEED_PLUMBING, 1000);
        global.set(Settings.SCALE_MELT_SOURCE_DEPTH, 5000);
        WorldRuntime opened = WorldRuntime.open(world, "w", global, StoreIo.inline((level, message) -> {}));
        // as a host does when the world opens: the lava level is looked for before any volcano is made
        opened.observeLavaLevel(60, 60);
        for (int i = 0; i < 10_000 && opened.lavaLevelScans() > 0; i++) opened.serveAll();
        return opened;
    }

    /** A steady supply of heat into one cell. */
    HeatSource intrusion(int x, int y, int z, double watts) {
        HeatSource source = new HeatSource() {
            @Override
            public void deliver(double fromS, double toS, HeatSink sink) {
                sink.addJ(x, y, z, watts * (toS - fromS));
            }

            @Override
            public void sections(LongConsumer sectionKeys) {
                sectionKeys.accept(Keys.sectionOf(x, y, z));
            }
        };
        runtime.heat.addSource(source);
        return source;
    }

    /** The hot shallow body. */
    void heat() {
        intrusion(8, 59, 8, 3e8);
        intrusion(30, 57, 8, 3e8);
        intrusion(44, 56, 8, 3e8);
        intrusion(66, 54, 8, 3e8);
    }

    /** Hours of the world's clock, served after every one, with a player standing over the body. */
    void hours(int hours) {
        for (int i = 0; i < hours; i++) {
            for (int t = 0; t < HOUR_TICKS; t += CALL_TICKS) {
                runtime.tick(CALL_TICKS, NO_LIMIT);
                runtime.serveAll();
            }
            if (watching && (i & 7) == 0) runtime.viewers(1, viewerX, viewerY, viewerZ);
            drain();
        }
    }

    void ticks(int ticks) {
        for (int i = 0; i < ticks; i++) {
            runtime.tick(1, NO_LIMIT);
            runtime.serveAll();
            drain();
        }
    }

    private void drain() {
        runtime.geo.drainEffects((kind, x, y, z, intensity) -> {
            effects[kind.ordinal()]++;
            if (effectAt.size() < 10_000) effectAt.add(new int[] {kind.ordinal(), x, y, z});
        });
    }

    /** A day of the scenario: its hours, and two tonnes of sulfur dioxide into the ground under each cell along the body. */
    void day() {
        hours(24);
        for (int x = 8; x < 70; x += 4) so2(x, 8, 2000);
    }

    /** The scenario the acceptance of the features is read from: the body, forty days of gas, sulfur shown at a tenth of a millimetre. */
    void grow() {
        heat();
        runtime.settings.set(Settings.SCALE_SULFUR_DISPLAY_THICKNESS, 1e-4);
        for (int day = 0; day < 40; day++) day();
    }

    /** Sulfur dioxide let into the ground one block under the surface of a column (kg). */
    void so2(int x, int z, double kg) {
        runtime.gas.injectSubsurface(x, ground(x, z) - 1, z, GasSpecies.SO2, kg, volcano.uid());
    }

    int count(BlockKind kind) {
        int n = 0;
        for (int x = MIN; x < MAX; x++) for (int z = MIN; z < MAX; z++) for (int y = ground(x, z) - 6; y <= ground(x, z) + 3; y++) if (world.kind(x, y, z) == kind) n++;
        return n;
    }

    int count(FeatureKind kind) {
        return runtime.geo.count(kind);
    }

    String kinds() {
        StringBuilder s = new StringBuilder();
        for (FeatureKind kind : FeatureKind.values()) s.append(kind).append(' ').append(count(kind)).append("  ");
        return s.toString();
    }

    @Override
    public void close() {
        runtime.close();
    }
}
