package me.alex4386.typhon.core.testing;

import me.alex4386.typhon.core.inspect.InspectView;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.visual.VisualFeed;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A world in memory as a host runs it: rock from Y −64 to Y 100 over a square of {@code 2 r} blocks,
 * one volcano at 0, 100, 0, and a way to drain what the feed has for a player like a host would.
 */
public final class RuntimeRig implements AutoCloseable {
    public static final Magma BASALT = new Magma(50, 1200, 0.5, 0);
    public static final long NO_LIMIT = Long.MAX_VALUE;

    public final List<String> log = new ArrayList<>();
    public final StoreIo io = StoreIo.inline((level, message) -> log.add(message));
    public final SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
    public final TestWorld world = new TestWorld();
    public final WorldRuntime runtime;
    public final WorldVolcano volcano;

    public RuntimeRig(int r) throws IOException {
        world.ground(-r, -r, r - 1, r - 1, -64, 100);
        runtime = WorldRuntime.open(world, "w", global, io);
        volcano = runtime.create("Etna", 0, 100, 0);
    }

    /** Fills the cells of a box of blocks with magma to a fraction. */
    public void magma(int x0, int y0, int z0, int x1, int y1, int z1, double fraction, Magma magma) {
        var grid = volcano.domain().grid;
        int size = 1 << grid.shift;
        for (int y = y0; y <= y1; y++)
            for (int z = z0; z <= z1; z += size)
                for (int x = x0; x <= x1; x += size) runtime.plumbing.cells.intrude(x, y, z, fraction * grid.volumeM3(y), magma, y);
    }

    public void tick(int ticks) {
        for (int i = 0; i < ticks; i++) {
            runtime.tick(1, NO_LIMIT);
            runtime.serveAll();
        }
    }

    /** What a host got for a player in one drain. */
    public static final class Received implements VisualFeed.Out {
        public final List<byte[]> messages = new ArrayList<>();
        public InspectView view;
        public int hides;
        public long bytes;

        @Override
        public void send(byte[] message) {
            messages.add(message);
            bytes += message.length;
        }

        @Override
        public void show(InspectView view) {
            this.view = view;
        }

        @Override
        public void hide() {
            view = null;
            hides++;
        }
    }

    /** Drains a player's outbox into {@code into}, as a host does once a tick. */
    public Received drain(UUID player, Received into) {
        runtime.feed.drain(player, into);
        return into;
    }

    @Override
    public void close() {
        runtime.close();
    }

    public static boolean solid(BlockKind kind) {
        return kind != BlockKind.AIR && kind != BlockKind.WATER;
    }
}
