package me.alex4386.typhon.core.lava;

import static me.alex4386.typhon.core.lava.LavaFieldTest.BASALT;

import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import me.alex4386.typhon.core.testing.TerrainWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * What a host tick of lava costs, at the default scale (10 m blocks, 3.6 s per tick) and with the
 * terrain re-read of a host that cannot report every block change (every 200 ticks).
 *
 * <ul>
 * <li><b>fresh</b>: by the size of the field and by how much of it moves, right after the lava was
 * put down: a sheet on a plane (its rim moves), a channel on a slope (all of it moves), a ponded lake
 * (none of it moves). The budgets are off: the numbers are the work there is.
 * <li><b>standing</b>: the large lake over the next 600 ticks, past the terrain re-read: the mean
 * and the worst tick of each stretch.
 * <li><b>default budgets</b>: the large channel as a host runs it, with {@link LavaConfig}'s
 * budgets on: what a tick costs then, and how far the field falls behind.
 * <li><b>store</b>: a sheet whose lava world is kept in a world store, saved while it flows.
 * <li><b>fields</b>: sixteen fields in one world, stepped one after the other each tick.
 * </ul>
 *
 * An update is one turn of a cell (a flow and cool step, or the cooling of a sleeping cell over the
 * time it slept); cools are the cooling sub-steps those took. Numbers are reported, never asserted.
 */
@Tag("benchmark")
class LavaTickBenchmark {
    /** One host tick at the default {@code scale.time}. */
    private static final double TICK_S = 3.6;
    /** The default geometry: 10 m blocks, so an internal step is 1 s and a tick holds 3.6. */
    private static final GeoScale DEFAULT = new GeoScale(10, 40, 63, 1);
    private static final int WARM_UP = 4, MEASURED = 6;
    private static final String ROW = "%-34s %8d %8d %8d %10.3f %10.3f %12d %12d %10.1f %s";

    @Test
    void tickCostBySizeMotionAndAge() throws IOException {
        BenchmarkReport report = new BenchmarkReport("LavaTickBenchmark", String.format("%-34s %8s %8s %8s %10s %10s %12s %12s %10s %s",
                "case", "cells", "active", "asleep", "ms/tick", "worst ms", "updates/tick", "cools/tick", "ns/update", "notes"));
        for (int cells : new int[] {1_000, 10_000, 100_000}) {
            int side = (int) Math.round(Math.sqrt(cells));
            // a square sheet two metres thick on a plane
            fresh(report, "fresh: sheet on a plane", new TerrainWorld((x, z) -> 100), 2.0, side, side, true);
            // a strip 20 columns wide down a slope of one block in three
            fresh(report, "fresh: channel on a slope", new TerrainWorld((x, z) -> 2000 - Math.floorDiv(x, 3)), 2.0, cells / 20, 20, true);
            // a basin filled level, six metres deep
            fresh(report, "fresh: ponded lake", basin(side), 6.0, side, side, true);
            if (cells == 100_000) fresh(report, "fresh: ponded lake, sleep off", basin(side), 6.0, side, side, false);
        }
        standing(report);
        defaultBudgets(report);
        stored(report);
        manyFields(report);
        report.write();
    }

    private static TerrainWorld basin(int side) {
        return new TerrainWorld((x, z) -> x >= 0 && x < side && z >= 0 && z < side ? 98 : 100);
    }

    private static LavaField filled(TerrainWorld world, LavaConfig config, double thicknessM, int length, int width) {
        LavaField field = LavaFieldTest.field(world, config, DEFAULT);
        double volume = thicknessM * DEFAULT.columnAreaM2();
        for (int x = 0; x < length; x++) for (int z = 0; z < width; z++) field.add(x, z, volume, BASALT);
        return field;
    }

    /** Ticks the fields of one world {@code ticks} times and adds a row: the mean and the worst tick. */
    private static void run(BenchmarkReport report, String name, TerrainWorld world, int ticks, String notes, LavaField... fields) {
        LavaWorld lava = fields[0].lava;
        long updates = 0, cools = 0, worst = 0, total = 0;
        for (LavaField field : fields) cools -= field.coolCalls;
        for (int i = 0; i < ticks; i++) {
            long start = System.nanoTime();
            lava.advance(world, TICK_S);
            for (LavaField field : fields) field.step(world, TICK_S);
            long nanos = System.nanoTime() - start;
            total += nanos;
            worst = Math.max(worst, nanos);
            for (LavaField field : fields) updates += field.stats().cellUpdatesLastStep();
        }
        int cells = 0, active = 0, asleep = 0;
        double lag = 0, skipped = 0;
        for (LavaField field : fields) {
            LavaField.Stats stats = field.stats();
            cools += field.coolCalls;
            cells += stats.cells();
            active += stats.activeCells();
            asleep += stats.sleepingCells();
            lag = Math.max(lag, stats.lagSeconds());
            skipped = Math.max(skipped, stats.skippedSeconds());
        }
        if (lag > TICK_S || skipped > 0) notes = String.format("behind %.0f s, gave up %.0f s%s", lag, skipped, notes.isEmpty() ? "" : "; " + notes);
        report.row(ROW, name, cells, active, asleep, total / 1e6 / ticks, worst / 1e6, updates / ticks, cools / ticks,
                updates == 0 ? 0 : (double) total / updates, notes);
    }

    private static void fresh(BenchmarkReport report, String name, TerrainWorld world, double thicknessM, int length, int width, boolean sleep) {
        LavaConfig config = LavaFieldTest.unbounded();
        config.sleep = sleep;
        LavaField field = filled(world, config, thicknessM, length, width);
        for (int i = 0; i < WARM_UP; i++) {
            field.lava.advance(world, TICK_S);
            field.step(world, TICK_S);
        }
        run(report, name, world, length * width >= 50_000 ? MEASURED / 2 : MEASURED, "", field);
    }

    /** The large lake left standing: the cost falls as its crust ages, and the terrain re-read passes over it. */
    private static void standing(BenchmarkReport report) {
        int side = 316;
        TerrainWorld world = basin(side);
        LavaField field = filled(world, LavaFieldTest.unbounded(), 6.0, side, side);
        WorldReads reads = field.lava.reads;
        int from = 0;
        for (int to : new int[] {20, 100, 300, 600}) {
            long tiles = reads.tilesRefreshed, changed = reads.columnsChanged;
            run(report, "standing: lake, ticks " + from + "-" + to, world, to - from, "", field);
            report.row("%-34s %s", "", (reads.tilesRefreshed - tiles) + " of " + reads.tiles() + " tiles re-read, "
                    + (reads.columnsChanged - changed) + " columns found changed");
            from = to;
        }
    }

    /** The large channel with the budgets a host runs with: the tick is bounded, the field falls behind. */
    private static void defaultBudgets(BenchmarkReport report) {
        TerrainWorld world = new TerrainWorld((x, z) -> 2000 - Math.floorDiv(x, 3));
        LavaConfig config = new LavaConfig();
        LavaField field = filled(world, config, 2.0, 5000, 20);
        run(report, "default budgets: channel", world, 100, config.maxCellUpdatesPerStep + " updates and "
                + config.maxBlocksPerStep + " blocks per step", field);
        TerrainWorld lake = basin(316);
        LavaField still = filled(lake, new LavaConfig(), 6.0, 316, 316);
        run(report, "default budgets: lake", lake, 100, "", still);
        run(report, "default budgets: lake, +200", lake, 200, "", still);
    }

    /** A sheet in a lava world that is kept in a store: the ground lookups go through region layers, and it is saved. */
    private static void stored(BenchmarkReport report) throws IOException {
        Path dir = Files.createTempDirectory("typhon-lava-benchmark");
        try (StoreIo io = StoreIo.threaded("typhon-benchmark-store", (level, message) -> { });
                WorldStore store = WorldStore.open(dir, io)) {
            TerrainWorld world = new TerrainWorld((x, z) -> 100);
            LavaWorld lava = new LavaWorld(new WorldReads(world), store);
            LavaField field = lava.field(1, "main", LavaFieldTest.unbounded(), DEFAULT, LavaFieldTest.settings(), 0, 0);
            double volume = 2.0 * DEFAULT.columnAreaM2();
            for (int x = 0; x < 100; x++) for (int z = 0; z < 100; z++) field.add(x, z, volume, BASALT);
            run(report, "store: sheet, 40 ticks", world, 40, "", field);
            long start = System.nanoTime();
            lava.beforeSave();
            store.save();
            double saveMs = (System.nanoTime() - start) / 1e6;
            run(report, "store: sheet, 40 ticks after save", world, 40, String.format("the save took %.3f ms on the world thread", saveMs), field);
        } finally {
            try (Stream<Path> files = Files.walk(dir)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
    }

    /** Sixteen vents of one world, each with a sheet of a thousand cells: what they share is paid once. */
    private static void manyFields(BenchmarkReport report) {
        TerrainWorld world = new TerrainWorld((x, z) -> 100);
        LavaWorld lava = new LavaWorld(new WorldReads(world));
        List<LavaField> fields = new ArrayList<>();
        double volume = 2.0 * DEFAULT.columnAreaM2();
        for (int n = 0; n < 16; n++) {
            int x0 = (n % 4) * 400, z0 = (n / 4) * 400;
            LavaField field = lava.field(n + 1, "main", LavaFieldTest.unbounded(), DEFAULT, LavaFieldTest.settings(), x0, z0);
            for (int x = 0; x < 32; x++) for (int z = 0; z < 32; z++) field.add(x0 + x, z0 + z, volume, BASALT);
            fields.add(field);
        }
        LavaField[] all = fields.toArray(new LavaField[0]);
        long tiles = lava.reads.tilesRefreshed;
        run(report, "fields: 16 sheets, ticks 0-100", world, 100, "", all);
        run(report, "fields: 16 sheets, ticks 100-400", world, 300, "", all);
        report.row("%-34s %s", "", (lava.reads.tilesRefreshed - tiles) + " tile re-reads of " + lava.reads.tiles() + " tiles in 400 ticks");
    }
}
