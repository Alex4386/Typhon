package me.alex4386.typhon.core.geo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.water.Groundwater;
import org.junit.jupiter.api.Test;

import java.io.IOException;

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
}
