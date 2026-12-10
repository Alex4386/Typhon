package me.alex4386.typhon.core.platform;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The new HostWorld methods must work on a host that only implements the column API, until steps C and D. */
class HostWorldDefaultsTest {
    /** Implements only what was abstract before this step. */
    static final class OldWorld implements HostWorld {
        final Map<BlockPos, BlockKind> blocks = new HashMap<>();
        int closedX = Integer.MAX_VALUE;

        @Override public int minY() { return -64; }
        @Override public int maxY() { return 320; }
        @Override public int surfaceY(int x, int z) {
            for (int y = 319; y >= -64; y--) if (kind(x, y, z) != BlockKind.AIR) return y;
            return -65;
        }
        @Override public BlockKind kind(int x, int y, int z) { return blocks.getOrDefault(new BlockPos(x, y, z), BlockKind.AIR); }
        @Override public void place(int x, int y, int z, BlockKind kind) { blocks.put(new BlockPos(x, y, z), kind); }
        @Override public boolean open(int x, int z) { return x != closedX; }
    }

    @Test
    void probeAnswersFromTheColumnApi() {
        OldWorld world = new OldWorld();
        world.place(0, 70, 0, BlockKind.ROCK);
        world.place(0, 71, 0, BlockKind.WATER);
        world.place(0, 72, 0, BlockKind.WATER);
        world.place(1, 64, 0, BlockKind.BASALT);
        world.place(1, 65, 0, BlockKind.VEGETATION);
        world.place(3, 64, 0, BlockKind.ROCK);
        world.closedX = 3;
        int[] xs = {0, 1, 2, 3}, zs = new int[4], floor = new int[4], water = new int[4];
        byte[] state = new byte[4];
        world.probe(4, xs, zs, null, 32, floor, water, state);
        assertEquals(HostWorld.STATE_OPEN, state[0]);
        assertEquals(70, floor[0]);
        assertEquals(2, water[0]);
        assertEquals(HostWorld.STATE_OPEN, state[1]);
        assertEquals(64, floor[1]);
        assertEquals(0, water[1]);
        assertEquals(HostWorld.STATE_UNKNOWN, state[2], "an empty column has no floor");
        assertEquals(HostWorld.STATE_CLOSED, state[3]);
    }

    @Test
    void whatStandsOverTheWaterIsNotWater() {
        OldWorld world = new OldWorld();
        world.place(0, 60, 0, BlockKind.ROCK);
        world.place(0, 61, 0, BlockKind.WATER);
        world.place(0, 62, 0, BlockKind.WATER);
        world.place(0, 63, 0, BlockKind.LAVA); // lava shown over the sea is not sea
        world.place(0, 64, 0, BlockKind.WATER);
        int[] floor = new int[1], water = new int[1];
        byte[] state = new byte[1];
        world.probe(1, new int[1], new int[1], null, 32, floor, water, state);
        assertEquals(HostWorld.STATE_OPEN, state[0]);
        assertEquals(60, floor[0]);
        assertEquals(2, water[0], "the water that stands on the floor, no further");
    }

    @Test
    void sectionsOutsideTheVerticalRangeAreNotLoaded() {
        OldWorld world = new OldWorld();
        assertTrue(world.loaded(0, 0, 0));
        assertTrue(world.loaded(0, -4, 0));
        assertTrue(world.loaded(0, 19, 0));
        assertFalse(world.loaded(0, -5, 0));
        assertFalse(world.loaded(0, 20, 0));
        world.closedX = 16;
        assertFalse(world.loaded(1, 0, 0));
        assertFalse(world.open(16, 70, 5));
        assertTrue(world.open(15, 70, 5));
        assertEquals(HostWorld.UNKNOWN, world.seaLevel());
        assertNull(world.saveDirectory());
    }

    @Test
    void convertOnlyTouchesSolidGround() {
        OldWorld world = new OldWorld();
        world.place(0, 64, 0, BlockKind.ROCK);
        world.place(1, 64, 0, BlockKind.WATER);
        world.place(3, 64, 0, BlockKind.ROCK);
        BlockKind[] kinds = {BlockKind.BASALT, BlockKind.BASALT, BlockKind.BASALT, BlockKind.LAVA};
        byte[] modes = {HostWorld.MODE_CONVERT, HostWorld.MODE_CONVERT, HostWorld.MODE_CONVERT, HostWorld.MODE_PLACE};
        world.place(4, new int[] {0, 1, 2, 3}, new int[] {64, 64, 64, 64}, new int[4], kinds, modes);
        assertEquals(BlockKind.BASALT, world.kind(0, 64, 0));
        assertEquals(BlockKind.WATER, world.kind(1, 64, 0), "water is not ground");
        assertEquals(BlockKind.AIR, world.kind(2, 64, 0), "nothing to convert");
        assertEquals(BlockKind.LAVA, world.kind(3, 64, 0), "PLACE replaces");
    }
}
