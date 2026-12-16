package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * What a wet basaltic vent builds, run as a host runs it (products plan P14c), against Wohletz &amp;
 * Sheridan 1983 (read; Table 1 and the text). Tuff rings: water from the ground, the crater cut below
 * the old ground, rim beds dipping under 12°. Tuff cones: water standing over the vent, wetter
 * surges that stop near it, beds dipping 20–30°, the crater floor above the old ground.
 *
 * <p>Two runs of the same vent: one fed by a shallow aquifer, one with a block of water standing over it as
 * well. Nothing selects a ring or a cone: the explosions, the crater and the deposits come out of the
 * water each vent takes. What is asserted is only what the physics itself says: the groundwater vent's crater
 * floor lies below the old ground, and the vent under water carries more liquid water into its column (the
 * surges' source). The rim slopes and heights are printed against the papers' bands, not asserted.
 *
 * <p>The setup (flags, not physics): a gravel aquifer 5 blocks (50 m) thick over rock, with the ground two blocks
 * over the datum and the table at the datum, so the water meets the magma near the surface; 0.05 m³/s of
 * magma, which puts the aquifer's water near the computed peak ratio; an hour a tick, so that a few weeks of
 * eruption run in minutes.
 */
@Tag("long")
class MaarLandformTest {
    static final int GROUND = 64, TOP = 64, AQUIFER_BLOCKS = 5;
    /** Magma the manual vent erupts (m³/s) and the hours run. */
    static final double FLUX = 0.05;
    static final int HOURS = 600;

    @TempDir
    Path dir;

    /** What one run left. */
    record Landform(String name, int open, int contained, double craterRadiusM, double craterDepthM, double floorM, double crestM,
                    double crestDistanceM, double outerDipDeg, double innerDipDeg, double liquidPerKg, double[] profileM) {
        String text() {
            return String.format("%s: %d explosions made a crater, %d contained; crater %.0f m radius, %.0f m deep (dug); floor %.1f m from the old ground; "
                            + "rim crest %.1f m at %.0f m from the vent; outer dip %.1f°, inner %.1f°; liquid water in the column %.3f kg per kg of solids",
                    name, open, contained, craterRadiusM, craterDepthM, floorM, crestM, crestDistanceM, outerDipDeg, innerDipDeg, liquidPerKg);
        }
    }

    Landform run(String name, int lakeBlocks) throws IOException {
        TestWorld world = new TestWorld();
        world.saveDirectory = Files.createDirectories(dir.resolve(name));
        world.ground(-GROUND, -GROUND, GROUND - 1, GROUND - 1, -64, TOP);
        for (int x = -GROUND; x < GROUND; x++) {
            for (int z = -GROUND; z < GROUND; z++) {
                world.fill(x, z, TOP - AQUIFER_BLOCKS + 1, TOP, BlockKind.GRAVEL);
                if (lakeBlocks > 0) world.fill(x, z, TOP + 1, TOP + lakeBlocks, BlockKind.WATER);
            }
        }
        SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
        global.set(Settings.SCALE_TIME, 3600);
        global.set(Settings.WATER_INITIAL_DEPTH, 0);
        int open = 0, contained = 0;
        double liquid = 0, solids = 0;
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global, StoreIo.inline((level, message) -> {}))) {
            WorldVolcano v = runtime.create("Maar", 0, TOP, 0);
            v.mode(ControlMode.DYNAMICS);
            for (int i = 0; i < 20; i++) {
                runtime.tick(1, Long.MAX_VALUE);
                runtime.serveAll();
            }
            String vent = v.mainVent().name();
            assertTrue(v.openManual(vent, FLUX) != null, "the vent opens");
            int[] counts = new int[2];
            for (int i = 0; i < HOURS; i++) {
                runtime.tick(1, Long.MAX_VALUE);
                runtime.serveAll();
                v.plumbing.drainEvents(e -> {
                    if (e instanceof PlumbingEvent.PhreatomagmaticExplosion p) counts[p.contained() ? 1 : 0]++;
                });
                ConduitState c = v.plumbing.conduit(vent);
                if (c != null) {
                    liquid += c.lastOutput.columnWaterKgPerS;
                    solids += c.lastOutput.columnKgPerS;
                }
            }
            open = counts[0];
            contained = counts[1];
            // what is still in the air lands, what is owed is written
            for (int i = 0; i < 40; i++) {
                runtime.tick(1, Long.MAX_VALUE);
                runtime.serveAll();
            }
            WetBlasts w = v.plumbing.wetBlasts(vent);
            System.out.printf("%s: the water table at the vent %.1f m over the datum, the conductivity 30 m down %.3g m/s%n", name,
                    runtime.water.headM(0, 0), runtime.water.conductivity(0, 0, 30));
            double block = v.scale().metresPerBlock();
            double[] profile = profile(runtime, world, block);
            double craterR = w == null ? 0 : w.crater.radiusM, craterD = w == null ? 0 : w.crater.depthM;
            // the floor: the lowest ground within the crater, or at the vent where there is none
            int inside = Math.max(1, (int) Math.ceil(craterR / block));
            double floor = Double.POSITIVE_INFINITY;
            for (int r = 0; r < inside && r < profile.length; r++) floor = Math.min(floor, profile[r]);
            // the crest: the highest ring (a crater filled to above its rim has it at the vent); the dips over the half height each side of it
            int crest = 0;
            for (int r = 1; r < profile.length; r++) if (profile[r] > profile[crest]) crest = r;
            double outer = dip(profile, crest, +1, block), inner = dip(profile, crest, -1, block);
            Landform l = new Landform(name, open, contained, craterR, craterD, floor, profile[crest], crest * block, outer, inner,
                    solids > 0 ? liquid / solids : 0, profile);
            System.out.println(l.text());
            StringBuilder b = new StringBuilder(name + " profile (m over the old ground, by 10 m ring):");
            for (double h : profile) b.append(String.format(" %.1f", h));
            System.out.println(b);
            System.out.println(name + " top blocks within the crest: " + kinds(world, crest + 1));
            return l;
        }
    }

    /**
     * The mean height of the ground over the old ground (m) in each ring of one block around the vent: the top
     * block's top and what the deposits hold under a block over it.
     */
    static double[] profile(WorldRuntime runtime, TestWorld world, double block) {
        int rings = GROUND - 1;
        double[] sum = new double[rings];
        int[] n = new int[rings];
        for (int x = -rings; x < rings; x++) {
            for (int z = -rings; z < rings; z++) {
                int r = (int) Math.floor(Math.hypot(x + 0.5, z + 0.5));
                if (r >= rings) continue;
                int y = world.maxY;
                while (y > world.minY && !solid(world.kind(x, y, z))) y--;
                double h = (y - TOP) * block;
                DepositGround.Column c = runtime.lava.deposits.stored(x, y, z);
                if (c != null && c.topY == y) h += c.residualM;
                sum[r] += h;
                n[r]++;
            }
        }
        for (int r = 0; r < rings; r++) sum[r] /= Math.max(1, n[r]);
        return sum;
    }

    /** How many columns within {@code rings} of the vent have each kind on top. */
    static java.util.Map<BlockKind, Integer> kinds(TestWorld world, int rings) {
        java.util.Map<BlockKind, Integer> count = new java.util.EnumMap<>(BlockKind.class);
        for (int x = -rings; x < rings; x++) {
            for (int z = -rings; z < rings; z++) {
                if (Math.hypot(x + 0.5, z + 0.5) >= rings) continue;
                int y = world.maxY;
                while (y > world.minY && !solid(world.kind(x, y, z))) y--;
                count.merge(world.kind(x, y, z), 1, Integer::sum);
            }
        }
        return count;
    }

    static boolean solid(BlockKind kind) {
        return kind != BlockKind.AIR && kind != BlockKind.WATER;
    }

    /** The mean slope (°) from the crest to where the ground has fallen by half the crest's height over the old ground, going {@code way}. */
    static double dip(double[] profile, int crest, int way, double block) {
        double top = profile[crest], half = top / 2;
        if (!(top > 0)) return 0;
        for (int r = crest + way; r >= 0 && r < profile.length; r += way) {
            if (profile[r] <= half) return Math.toDegrees(Math.atan((top - profile[r]) / (Math.abs(r - crest) * block)));
        }
        return Double.NaN;
    }

    @Test
    void aGroundwaterVentCutsItsCraterAndAVentUnderWaterIsWetter() throws IOException {
        Landform ring = run("groundwater", 0), cone = run("standing water", 1);
        assertTrue(ring.open > 0, "the groundwater vent's explosions made a crater: " + ring.text());
        assertTrue(ring.floorM < 0, "its crater floor lies below the old ground: " + ring.text());
        assertTrue(cone.liquidPerKg > ring.liquidPerKg, "the vent under water carries more liquid water into its surges: " + cone.text() + "; " + ring.text());
        // Wohletz & Sheridan 1983: rings dip under 12°, cones 20–30°; reported, not asserted
        System.out.printf("Wohletz & Sheridan 1983: tuff ring outer dips < 12°, tuff cone 20-30°. Groundwater %.1f°, standing water %.1f°; "
                        + "rim crests %.1f m at %.0f m and %.1f m at %.0f m%n", ring.outerDipDeg, cone.outerDipDeg, ring.crestM, ring.crestDistanceM,
                cone.crestM, cone.crestDistanceM);
    }
}
