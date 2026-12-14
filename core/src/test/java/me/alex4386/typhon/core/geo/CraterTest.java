package me.alex4386.typhon.core.geo;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.products.BombField;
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
 * The crater of a hydrothermal explosion: a cone dug from the ground down to the focus at its middle;
 * what was in it is thrown out as ejecta through the bomb field (products plan P5). The scenario's slope
 * of scoria, at 10 m a block.
 */
class CraterTest {
    @Test
    void anExplosionDigsAConeAndThrowsItsCapOutAsEjecta() throws IOException {
        try (GeoRig rig = new GeoRig(null)) {
            int x = -10, z = 10;
            double depth = 90, radius = depth / Math.tan(Groundwater.CRATER_WALL_RAD), rim = depth / 9;
            int[] before = new int[64 * 64];
            for (int dz = -32; dz < 32; dz++) for (int dx = -32; dx < 32; dx++) before[(dz + 32) * 64 + dx + 32] = rig.world.surfaceY(x + dx, z + dz);
            rig.ticks(2);
            BombField bombs = rig.runtime.products.bombs();
            double launchedBefore = bombs.launchedKg;
            long writtenBefore = rig.runtime.products.ledger.blocksWritten;
            rig.runtime.hydrothermalExplosion(new Groundwater.Explosion(x, GeoRig.ground(x, z), z, depth, radius, rim, 1e6));
            rig.ticks(40);
            assertEquals(0, rig.runtime.geo.cratersPending(), "dug");
            for (int i = 0; i < 400 && bombs.busy(); i++) rig.ticks(1);
            assertTrue(!bombs.busy(), "the ejecta have landed");

            GeoScale scale = rig.runtime.domainAt(x, z).scale;
            double radiusBlocks = radius / scale.horizontalMetresPerBlock();
            int middle = before[32 * 64 + 32];
            // the focus lies below the datum, where a block is 40 m: the floor is the block whose middle is below it
            double focusY = scale.yAtElevation(scale.elevationM(middle + 1) - depth);
            assertEquals(Math.ceil(focusY - 0.5) - 1, rock(rig.world, x, z), "the middle is dug to the focus");
            int dug = 0;
            for (int dz = -32; dz < 32; dz++) {
                for (int dx = -32; dx < 32; dx++) {
                    double r = Math.hypot(dx, dz);
                    int was = before[(dz + 32) * 64 + dx + 32], now = rock(rig.world, x + dx, z + dz);
                    if (r <= radiusBlocks) {
                        // walls at the angle of repose: as deep as the cone, to the block (under the ejecta that fell back in)
                        double floor = scale.yAtElevation(scale.elevationM(was + 1) - depth * (1 - r / radiusBlocks));
                        assertEquals(Math.ceil(floor - 0.5) - 1, now, "dug at " + dx + " " + dz);
                        if (now < was) dug++;
                    }
                }
            }
            assertTrue(dug > Math.PI * radiusBlocks * radiusBlocks / 2, dug + " columns dug");

            // the cone's rock left with all its mass as lithic clasts, and all of it landed
            double cap = Math.PI * radius * radius * depth / 3 * BombField.LITHIC_DENSITY;
            assertEquals(cap, bombs.blastKg, 1e-9 * cap, "the crater's cap was thrown");
            assertEquals(cap, bombs.launchedKg - launchedBefore, 1e-9 * cap, "nothing else was thrown");
            assertEquals(bombs.launchedKg, bombs.depositedKg + bombs.splashedKg + bombs.airborneKg(), 1e-9 * cap,
                    "thrown = deposited + splashed + airborne");
            assertEquals(0, bombs.splashedKg, "cold lithics never flow");
            assertEquals(cap, bombs.depositedKg, 1e-9 * cap, "the apron is the ejecta that landed");
            assertTrue(bombs.blastReachM > radius, "thrown past the crater's rim: " + bombs.blastReachM + " m");

            // the ledger writes what landed into the world as argillic breccia, around and past the rim
            var ledger = rig.runtime.products.ledger;
            // until what is owed stops changing (blocks owed out of the loaded test ground wait for their chunk)
            for (int i = 0, still = 0; i < 4000 && still < 200; i++) {
                long owed = ledger.owedBlocks();
                rig.ticks(1);
                still = ledger.owedBlocks() == owed ? still + 1 : 0;
            }
            assertTrue(ledger.blocksWritten > writtenBefore, "the ledger wrote the ejecta's blocks");
            int argillic = 0, beyond = 0;
            for (int dz = -32; dz < 32; dz++) {
                for (int dx = -32; dx < 32; dx++) {
                    int y = rig.world.surfaceY(x + dx, z + dz);
                    if (rig.world.kind(x + dx, y, z + dz) == BlockKind.ARGILLIC) argillic++;
                    // past the rim the apron is thin: booked, if thinner than a block
                    var entry = ledger.stored(x + dx, y, z + dz);
                    if (Math.hypot(dx, dz) > radiusBlocks && entry != null && entry.topY == y && (entry.owed > 0 || entry.residualM > 0)) beyond++;
                }
            }
            assertTrue(argillic > 0, "the ejecta are in the world as argillic blocks");
            assertTrue(beyond > 0, "some landed past the rim");
        }
    }

    /** The top of the ground under the argillic ejecta lying on a column. */
    private static int rock(TestWorld world, int x, int z) {
        int y = world.surfaceY(x, z);
        while (world.kind(x, y, z) == BlockKind.ARGILLIC) y--;
        return y;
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
