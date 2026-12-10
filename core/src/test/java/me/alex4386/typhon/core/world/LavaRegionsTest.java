package me.alex4386.typhon.core.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.SubsurfaceRuntimeTest.GuardedWorld;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The lava engine on a host where no thread owns the whole world: the fields are stepped in the
 * tick, which owns no chunk, and every read and write of the world is made by the task of the chunk
 * it is in. A front that crosses from one region into another must come out as on a host with one
 * world thread, or the arrangement is not kept.
 */
class LavaRegionsTest {
    static final Magma BASALT = new Magma(50, 1150, 0.1, 0);
    static final long NO_LIMIT = Long.MAX_VALUE;
    static final int R = 80;

    private final List<String> log = new ArrayList<>();
    private final StoreIo io = StoreIo.inline((level, message) -> log.add(message));

    /** A plain that falls gently to the east, so that the flow runs across chunk after chunk. */
    private static <W extends TestWorld> W slope(W world) {
        for (int x = -R; x < R; x++) for (int z = -R; z < R; z++) world.fill(x, z, 80, 100 - Math.floorDiv(x + R, 16), BlockKind.ROCK);
        return world;
    }

    private static LavaField field(WorldRuntime runtime) {
        WorldVolcano volcano = runtime.create("Etna", -40, 100, 0);
        LavaConfig config = new LavaConfig();
        config.maxCellUpdatesPerStep = config.maxBlocksPerStep = Integer.MAX_VALUE;
        LavaField field = volcano.lava("main", config, -40, 0);
        field.source(-40, 0, 300, BASALT);
        return field;
    }

    private static long molten(TestWorld world, int[] reach) {
        long n = 0;
        reach[0] = Integer.MIN_VALUE;
        for (int x = -R; x < R; x++) for (int z = -R; z < R; z++) for (int y = 81; y <= 120; y++) {
            BlockKind kind = world.kind(x, y, z);
            if (kind != BlockKind.LAVA && kind != BlockKind.MOLTEN_CRUST) continue;
            n++;
            reach[0] = Math.max(reach[0], x);
        }
        return n;
    }

    @Test
    void aFrontThatCrossesRegionsComesOutAsOnOneThread() throws IOException {
        SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
        TestWorld plain = slope(new TestWorld());
        GuardedWorld guarded = slope(new GuardedWorld());
        try (WorldRuntime one = WorldRuntime.open(plain, "one", global, io); WorldRuntime regions = WorldRuntime.open(guarded, "regions", global, io)) {
            LavaField a = field(one), b = field(regions);
            int[] reachA = new int[1], reachB = new int[1];
            int worst = 0, chunksServed = 0, crossed = 0;
            for (int t = 0; t < 900; t++) {
                one.tick(1, NO_LIMIT);
                one.serveAll();

                guarded.owned = GuardedWorld.NOTHING; // the tick owns no chunk: any world access fails the test
                regions.tick(1, NO_LIMIT);
                List<Long> chunks = new ArrayList<>();
                regions.pendingChunks(chunks::add);
                for (long chunk : chunks) {
                    guarded.owned = chunk;
                    regions.serve(Keys.columnX(chunk), Keys.columnZ(chunk));
                    chunksServed++;
                }
                guarded.owned = GuardedWorld.ANYTHING;

                if (t % 30 != 29) continue;
                long blocksA = molten(plain, reachA), blocksB = molten(guarded, reachB);
                if (reachA[0] > Integer.MIN_VALUE && reachB[0] > Integer.MIN_VALUE) worst = Math.max(worst, Math.abs(reachA[0] - reachB[0]));
                if (reachB[0] >> 4 > -40 >> 4) crossed = Math.max(crossed, (reachB[0] >> 4) - (-40 >> 4));
                assertTrue(Math.abs(blocksA - blocksB) <= Math.max(8, blocksA / 10), "tick " + t + ": " + blocksA + " blocks on one thread, " + blocksB + " by regions");
            }
            LavaField.Stats sa = a.stats(), sb = b.stats();
            System.out.printf("lava across regions: front at x = %d on one thread, %d by regions (worst difference %d blocks over the run); "
                            + "%d and %d cells, %.0f and %.0f m long; %d chunk tasks, %d blocks written%n", reachA[0], reachB[0], worst,
                    sa.cells(), sb.cells(), sa.lengthM(), sb.lengthM(), chunksServed, regions.writes.written(BlockWriter.LAVA));
            assertTrue(crossed >= 2, "the flow crossed " + crossed + " chunk borders");
            assertEquals(sa.eruptedM3(), sb.eruptedM3(), sa.eruptedM3() * 1e-9, "the same lava was erupted");
            assertTrue(worst <= 2, "the front of the region host is within two blocks of the other's at every look: " + worst);
            assertEquals(sa.lengthM(), sb.lengthM(), Math.max(20, sa.lengthM() * 0.05));
        }
        assertTrue(log.isEmpty(), log.toString());
    }
}
