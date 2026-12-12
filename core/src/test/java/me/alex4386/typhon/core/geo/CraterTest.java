package me.alex4386.typhon.core.geo;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.water.Groundwater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * The crater of a hydrothermal explosion, written directly until the products stage throws ejecta:
 * a cone from the ground down to the focus at its middle, and an apron of argillic debris from one to
 * two radii. The scenario's slope of scoria, at 10 m a block.
 */
class CraterTest {
    @Test
    void anExplosionDigsAConeAndThrowsAnApron() throws IOException {
        try (GeoRig rig = new GeoRig(null)) {
            int x = -10, z = 10;
            double depth = 90, radius = depth / Math.tan(Groundwater.CRATER_WALL_RAD), rim = depth / 9;
            int[] before = new int[64 * 64];
            for (int dz = -32; dz < 32; dz++) for (int dx = -32; dx < 32; dx++) before[(dz + 32) * 64 + dx + 32] = rig.world.surfaceY(x + dx, z + dz);
            rig.ticks(2);
            rig.runtime.geo.crater(new Groundwater.Explosion(x, GeoRig.ground(x, z), z, depth, radius, rim, 1e6));
            rig.ticks(40);
            assertEquals(0, rig.runtime.geo.cratersPending(), "written");

            GeoScale scale = rig.runtime.domainAt(x, z).scale;
            double radiusBlocks = radius / scale.horizontalMetresPerBlock();
            int middle = before[32 * 64 + 32];
            // the focus lies below the datum, where a block is 40 m: the floor is the block whose middle is below it
            double focusY = scale.yAtElevation(scale.elevationM(middle + 1) - depth);
            assertEquals(Math.ceil(focusY - 0.5) - 1, rig.world.surfaceY(x, z), "the middle is dug to the focus");
            int apron = 0, dug = 0;
            for (int dz = -32; dz < 32; dz++) {
                for (int dx = -32; dx < 32; dx++) {
                    double r = Math.hypot(dx, dz);
                    int was = before[(dz + 32) * 64 + dx + 32], now = rig.world.surfaceY(x + dx, z + dz);
                    if (r <= radiusBlocks) {
                        // walls at the angle of repose: as deep as the cone, to the block
                        double floor = scale.yAtElevation(scale.elevationM(was + 1) - depth * (1 - r / radiusBlocks));
                        assertEquals(Math.ceil(floor - 0.5) - 1, now, "dug at " + dx + " " + dz);
                        if (now < was) dug++;
                    } else if (r <= 2 * radiusBlocks && now > was) {
                        assertEquals(BlockKind.ARGILLIC, rig.world.kind(x + dx, was + 1, z + dz), "the apron is argillic debris");
                        assertEquals(1, now - was, "a block of debris: " + rim + " m");
                        apron++;
                    } else if (r > 2 * radiusBlocks + 1) {
                        assertEquals(was, now, "nothing beyond the apron");
                    }
                }
            }
            assertTrue(dug > Math.PI * radiusBlocks * radiusBlocks / 2, dug + " columns dug");
            assertTrue(apron > Math.PI * 3 * radiusBlocks * radiusBlocks / 2, apron + " columns of apron");
            assertEquals(rig.runtime.geo.apronBlocks, apron, "every block of the apron stands (a dry slope)");
        }
    }

    /** Blocks a tick may write in the tests below: fewer than the crater's deepest column. */
    private static final int SMALL_LIMIT = 2;
    private static final int X = -10, Z = 10;
    private static final double DEPTH = 90;

    private static Groundwater.Explosion explosion() {
        return new Groundwater.Explosion(X, GeoRig.ground(X, Z), Z, DEPTH, DEPTH / Math.tan(Groundwater.CRATER_WALL_RAD), DEPTH / 9, 1e6);
    }

    /** The ground around the crater: the surface of each column and the block on it. */
    private static int[] ground(TestWorld world) {
        int[] out = new int[2 * 64 * 64];
        for (int dz = -32; dz < 32; dz++) {
            for (int dx = -32; dx < 32; dx++) {
                int k = (dz + 32) * 64 + dx + 32, y = world.surfaceY(X + dx, Z + dz);
                out[2 * k] = y;
                out[2 * k + 1] = world.kind(X + dx, y, Z + dz).ordinal();
            }
        }
        return out;
    }

    private static void finish(GeoRig rig) {
        for (int i = 0; i < 4000 && rig.runtime.geo.cratersPending() > 0; i++) rig.ticks(1);
        assertEquals(0, rig.runtime.geo.cratersPending(), "written");
    }

    /** The crater with every block a tick allows: the reference the others are held to. */
    private static int[] whole() throws IOException {
        try (GeoRig rig = new GeoRig(null)) {
            rig.ticks(2);
            rig.runtime.geo.crater(explosion());
            finish(rig);
            return ground(rig.world);
        }
    }

    @Test
    void aColumnDeeperThanTheTicksBlocksIsWrittenOverTicks() throws IOException {
        int[] expected = whole();
        try (GeoRig rig = new GeoRig(null)) {
            int middle = rig.world.surfaceY(X, Z);
            rig.ticks(2);
            rig.runtime.settings.set(Settings.WORLD_BLOCK_WRITES, SMALL_LIMIT);
            rig.runtime.geo.crater(explosion());
            finish(rig);
            assertTrue(middle - rig.world.surfaceY(X, Z) > SMALL_LIMIT, "the middle column is deeper than a tick's blocks");
            assertArrayEquals(expected, ground(rig.world), "the same crater, a few blocks a tick");
        }
    }

    @Test
    void aCraterHalfWrittenIsFinishedAfterASave(@TempDir Path dir) throws IOException {
        int[] expected = whole();
        TestWorld world;
        try (GeoRig rig = new GeoRig(dir)) {
            rig.ticks(2);
            rig.runtime.settings.set(Settings.WORLD_BLOCK_WRITES, SMALL_LIMIT);
            rig.runtime.geo.crater(explosion());
            rig.ticks(7);
            assertEquals(1, rig.runtime.geo.cratersPending(), "still being written when the server stops");
            assertTrue(!Arrays.equals(expected, ground(rig.world)), "part of it is written");
            world = rig.world;
        }
        try (GeoRig rig = new GeoRig(world, dir)) {
            assertEquals(1, rig.runtime.geo.cratersPending(), "read back");
            rig.runtime.settings.set(Settings.WORLD_BLOCK_WRITES, SMALL_LIMIT);
            finish(rig);
            assertArrayEquals(expected, ground(rig.world), "the same crater as one written without a stop");
        }
    }
}
