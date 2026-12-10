package me.alex4386.typhon.core.express;

import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.plumbing.MagmaCells;
import me.alex4386.typhon.core.plumbing.Reservoir;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * A world as a host runs it, with one volcano at 0, 100, 0 over rock from Y −64 to Y 100, and
 * magma put straight into the cells: what block expression makes of it is read from the blocks.
 */
final class ExpressRig implements AutoCloseable {
    static final Magma BASALT = new Magma(50, 1200, 0.5, 0);
    static final long NO_LIMIT = Long.MAX_VALUE;
    static final int R = 40;

    final List<String> log = new ArrayList<>();
    final StoreIo io = StoreIo.inline((level, message) -> log.add(message));
    final SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
    final TestWorld world;
    final WorldRuntime runtime;
    final WorldVolcano volcano;
    final CellGrid grid;
    final int size, bpc;

    ExpressRig() throws IOException {
        this(rock(new TestWorld()));
    }

    ExpressRig(TestWorld world) throws IOException {
        this.world = world;
        runtime = WorldRuntime.open(world, "w", global, io);
        WorldVolcano old = runtime.volcano("Etna");
        volcano = old != null ? old : runtime.create("Etna", 0, 100, 0);
        grid = volcano.domain().grid;
        size = 1 << grid.shift;
        bpc = grid.blocksPerCell();
    }

    static <W extends TestWorld> W rock(W world) {
        world.ground(-R, -R, R - 1, R - 1, -64, 100);
        return world;
    }

    BlockExpression express() {
        return runtime.express;
    }

    MagmaCells cells() {
        return runtime.plumbing.cells;
    }

    /** Fills the cells of a box of blocks with magma to a fraction. */
    void magma(int x0, int y0, int z0, int x1, int y1, int z1, double fraction, Magma magma) {
        for (int y = y0; y <= y1; y++)
            for (int z = z0; z <= z1; z += size)
                for (int x = x0; x <= x1; x += size) cells().intrude(x, y, z, fraction * grid.volumeM3(y), magma, y);
    }

    void tick(int ticks) {
        for (int i = 0; i < ticks; i++) {
            runtime.tick(1, NO_LIMIT);
            runtime.serveAll();
        }
    }

    /** Ticks until nothing was read or written for a while and expression has nothing queued. */
    void settle() {
        long written = -1, read = -1;
        for (int i = 0, quiet = 0; i < 600 && quiet < 6; i++) {
            tick(1);
            long w = runtime.writes.written() + runtime.writes.pending(), r = runtime.service.sectionsRead;
            quiet = w == written && r == read && runtime.express.stats().activeCells() == 0 ? quiet + 1 : 0;
            written = w;
            read = r;
        }
    }

    int count(int x0, int y0, int z0, int x1, int y1, int z1, BlockKind kind) {
        int n = 0;
        for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) if (world.kind(x, y, z) == kind) n++;
        return n;
    }

    int held(int x0, int y0, int z0, int x1, int y1, int z1) {
        int n = 0;
        for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) if (runtime.view().holds(x, y, z)) n++;
        return n;
    }

    /** A block changed by a player: the world, then the report a host makes. */
    void set(int x, int y, int z, BlockKind kind) {
        world.set(x, y, z, kind);
        runtime.blockChanged(x, y, z);
    }

    Reservoir reservoir() {
        List<Reservoir> all = volcano.plumbing.reservoirs();
        return all.isEmpty() ? null : all.get(0);
    }

    @Override
    public void close() {
        runtime.close();
    }
}
