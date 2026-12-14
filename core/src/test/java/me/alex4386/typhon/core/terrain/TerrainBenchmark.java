package me.alex4386.typhon.core.terrain;

import me.alex4386.typhon.core.testing.BenchmarkReport;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/** What the terrain model costs: building tiles, and one update after a change. Reports; asserts no timing. */
@Tag("benchmark")
class TerrainBenchmark {
    @Test
    void report() throws IOException {
        BenchmarkReport report = new BenchmarkReport("terrain", "case                                                    value");
        TerrainTest.Ground g = new TerrainTest.Ground(TerrainTest::rough);
        Terrain t = TerrainTest.terrain(g);
        int tiles = 8;
        t.require(0, 0, tiles * TerrainTile.SIZE - 1, tiles * TerrainTile.SIZE - 1);
        long start = System.nanoTime();
        TerrainTest.settle(t);
        long took = System.nanoTime() - start;
        report.row("build %d tiles (%d columns) from exact floors: %.1f ms, %.2f ms a tile", tiles * tiles, tiles * tiles * TerrainTile.CELLS,
                took / 1e6, took / 1e6 / (tiles * tiles));

        // one column at a time, up and down, all over the model
        int n = 0;
        long cells = t.cellsWorked, total = 0, worst = 0;
        for (int z = 17; z < tiles * TerrainTile.SIZE; z += 61) {
            for (int x = 23; x < tiles * TerrainTile.SIZE; x += 67) {
                for (int dy : new int[] {-20, 20}) {
                    TerrainTest.set(t, g, x, z, TerrainTest.rough(x, z) + dy);
                    long s = System.nanoTime();
                    TerrainTest.settle(t);
                    long dt = System.nanoTime() - s;
                    total += dt;
                    worst = Math.max(worst, dt);
                    n++;
                }
            }
        }
        report.row("one column raised or lowered by 20: mean %.3f ms, worst %.3f ms over %d updates", total / 1e6 / n, worst / 1e6, n);
        report.row("    columns worked per update: %.0f", (double) (t.cellsWorked - cells) / n);

        // a wall across the whole model: every basin it crosses is worked out again
        cells = t.cellsWorked;
        for (int x = 0; x < tiles * TerrainTile.SIZE; x++) TerrainTest.set(t, g, x, 200, 400);
        start = System.nanoTime();
        TerrainTest.settle(t);
        took = System.nanoTime() - start;
        report.row("a wall %d columns long: %.1f ms, %d columns worked", tiles * TerrainTile.SIZE, took / 1e6, t.cellsWorked - cells);
        report.write();
    }
}
