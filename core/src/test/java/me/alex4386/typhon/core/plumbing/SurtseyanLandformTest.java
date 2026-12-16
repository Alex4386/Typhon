package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertTrue;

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
 * A basaltic vent on the sea floor, run as a host runs it (products plan P15b): its cone grows until it stands over the sea,
 * the water it can still draw goes, and the vent turns dry. Nothing selects the end: the cone, its crater and the water
 * that reaches the vent come out of what the vent throws and lays.
 *
 * <p>What is asserted is what the physics itself says: the cone emerges, the standing water stops reaching the vent, and its
 * eruption turns magmatic. The groundwater under the new island still wets it a little; that share is printed. The cone's
 * height, the time
 * it took and the water the vent drew are printed against Surtsey (1963: the vent about 130 m down, an island in days;
 * Thorarinsson 1967 **verify**), not asserted.
 *
 * <p>The setup (flags, not physics): flat ground under 40 m of sea (four blocks, the test world's sea level the datum),
 * where the vent's jet carries most of its column through the water (P15a: the mixed share is d / 6 W of a 20 m wide
 * vent); 5 m³/s of magma, a few times smaller than Surtsey's mean, so that a cone stands in a few weeks of eruption;
 * an hour a tick.
 */
@Tag("long")
class SurtseyanLandformTest {
    static final int GROUND = 64, SEA = 63, DEPTH_BLOCKS = 4, FLOOR = SEA - DEPTH_BLOCKS;
    /** Magma the manual vent erupts (m³/s), and the most hours run. */
    static final double FLUX = 5;
    static final int HOURS = 3000, AFTER_DRY_HOURS = 48;

    @TempDir
    Path dir;

    @Test
    void theConeEmergesAndTheVentTurnsDry() throws IOException {
        TestWorld world = new TestWorld();
        world.saveDirectory = Files.createDirectories(dir.resolve("surtsey"));
        world.ground(-GROUND, -GROUND, GROUND - 1, GROUND - 1, -64, FLOOR);
        for (int x = -GROUND; x < GROUND; x++) for (int z = -GROUND; z < GROUND; z++) world.fill(x, z, FLOOR + 1, SEA, BlockKind.WATER);
        SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
        global.set(Settings.SCALE_TIME, 3600);
        global.set(Settings.WATER_INITIAL_DEPTH, 0);
        int emergedAt = -1, dryAt = -1, wetHours = 0, surfacedHours = 0;
        double rimKg = 0, wetKg = 0, eruptedKg = 0;
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global, StoreIo.inline((level, message) -> {}))) {
            WorldVolcano v = runtime.create("Surtsey", 0, FLOOR, 0);
            v.mode(ControlMode.DYNAMICS);
            for (int i = 0; i < 20; i++) {
                runtime.tick(1, Long.MAX_VALUE);
                runtime.serveAll();
            }
            String vent = v.mainVent().name();
            assertTrue(v.openManual(vent, FLUX) != null, "the vent opens");
            double dt = global.get(Settings.SCALE_TIME);
            int hour = 0;
            for (; hour < HOURS; hour++) {
                runtime.tick(1, Long.MAX_VALUE);
                runtime.serveAll();
                v.plumbing.drainEvents(e -> {});
                ConduitState c = v.plumbing.conduit(vent);
                if (c == null || c.lastOutput == null) continue;
                var o = c.lastOutput;
                rimKg += o.rimWaterKgPerS * dt;
                wetKg += o.wetKgPerS * dt;
                eruptedKg += o.massRateKgPerS * dt;
                if (o.wetKgPerS > 0) wetHours++;
                if (o.wetSurfacedKgPerS > 0) surfacedHours++;
                if (emergedAt < 0 && top(world, 3) > SEA) emergedAt = hour;
                if (hour < 60 || hour % 50 == 0)
                    System.out.printf("hour %d: top %d, water over the vent %d blocks, erupted %.3g kg/s, wet %.3g kg/s, rim water %.3g kg/s, surfaced %.3g kg/s,"
                                    + " fountain under water %.3g kg/s, style %s%n", hour, top(world, 3), waterOver(world, 0, 0), o.massRateKgPerS, o.wetKgPerS,
                            o.rimWaterKgPerS, o.wetSurfacedKgPerS, o.submarineFountainKgPerS, c.system.classifier.style());
                // dry: no standing water reaches the vent any more (the ground's own water may still wet it a little)
                if (emergedAt >= 0 && dryAt < 0 && o.rimWaterKgPerS == 0 && waterOver(world, 0, 0) == 0) dryAt = hour;
                if (dryAt >= 0 && hour - dryAt >= AFTER_DRY_HOURS) break;
            }
            ConduitState c = v.plumbing.conduit(vent);
            var last = c != null ? c.lastOutput : null;
            double block = v.scale().metresPerBlock();
            int top = top(world, 12);
            System.out.printf("Surtseyan cone: the top %.0f m over the sea (%.0f m over the old floor) after %d h; emerged after %s h, dry after %s h;"
                            + " wet %d h, its jet through the sea %d h%n", (top - SEA) * block, (top - FLOOR) * block, hour,
                    emergedAt < 0 ? "never" : String.valueOf(emergedAt), dryAt < 0 ? "never" : String.valueOf(dryAt), wetHours, surfacedHours);
            System.out.printf("water drawn %.3g kg over the rim (%.3g kg/kg of the %.3g kg erupted), %d blocks of a crater lake; wet magma %.3g kg;"
                            + " the vent now %s, wet %.3g kg/s%n", rimKg, eruptedKg > 0 ? rimKg / eruptedKg : 0, eruptedKg, v.plumbing.lakeBlocksTaken,
                    wetKg, c != null ? c.system.classifier.style() : "closed", last != null ? last.wetKgPerS : 0);
            System.out.println("Surtsey 1963 (Thorarinsson 1967, verify): the vent about 130 m down, an island within days. Here the vent "
                    + (DEPTH_BLOCKS * block) + " m down, " + FLUX + " m³/s, an island after " + (emergedAt < 0 ? "never" : emergedAt + " h"));
            System.out.println("top blocks within 12 columns: " + MaarLandformTest.kinds(world, 12));
            assertTrue(emergedAt >= 0, "the cone stands over the sea");
            assertTrue(dryAt >= 0, "the vent turned dry after it emerged");
            // what wets it now is the ground's own water under the island, a small share, and its eruption is magmatic
            assertTrue(last != null && last.rimWaterKgPerS == 0, "no standing water reaches it");
            assertTrue(c.system.classifier.cause() == me.alex4386.typhon.core.physics.EruptionClassifier.Cause.MAGMATIC
                    && c.system.classifier.style() != me.alex4386.typhon.core.physics.EruptionClassifier.Style.SURTSEYAN,
                    "its eruption is magmatic after: " + c.system.classifier.style() + " " + c.system.classifier.cause());
        }
    }

    /** The highest solid block within {@code rings} columns of the vent. */
    static int top(TestWorld world, int rings) {
        int best = Integer.MIN_VALUE;
        for (int x = -rings; x <= rings; x++) {
            for (int z = -rings; z <= rings; z++) {
                int y = world.maxY;
                while (y > world.minY && !MaarLandformTest.solid(world.kind(x, y, z))) y--;
                best = Math.max(best, y);
            }
        }
        return best;
    }

    /** Blocks of water standing on a column's floor. */
    static int waterOver(TestWorld world, int x, int z) {
        int y = world.maxY;
        while (y > world.minY && world.kind(x, y, z) == BlockKind.AIR) y--;
        int n = 0;
        while (y > world.minY && world.kind(x, y, z) == BlockKind.WATER) {
            n++;
            y--;
        }
        return n;
    }
}
