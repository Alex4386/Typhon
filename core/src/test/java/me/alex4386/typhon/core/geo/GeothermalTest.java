package me.alex4386.typhon.core.geo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.express.AlterationTable;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.heat.HeatBudget;
import me.alex4386.typhon.core.lava.LavaRheology;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.water.WaterBudget;
import me.alex4386.typhon.core.water.WaterPatch;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/**
 * The geothermal features as a host runs them: named from the fields of their cells, drawn as
 * blocks through the block writer, kept across a save, and gone when their fields say so. The
 * scenario is {@link GeoRig}: a hot shallow body under a slope that crosses the water table.
 */
class GeothermalTest {
    /** Two runs of the same scenario: every test that only reads uses the first. */
    private static GeoRig grown, again;

    @BeforeAll
    static void grow() throws IOException {
        grown = new GeoRig(null);
        grown.grow();
        again = new GeoRig(null);
        again.grow();
    }

    @AfterAll
    static void close() {
        grown.close();
        again.close();
    }

    private static FeatureKind name(double shallowC, double steam, boolean tableBelowFloor, boolean springing, boolean standing, double saturation,
                                    double resupply, boolean sulfur) {
        // air of 15 °C, soil that condenses 1e-5 kg/m²/s, water boiling at 100 °C at the ground and at 120 °C a reservoir depth down
        return Geothermal.classify(shallowC, 15, steam, 1e-5, tableBelowFloor, springing, standing, saturation, 100, 120, resupply, sulfur);
    }

    @Test
    void aCellIsNamedFromItsFieldsAlone() {
        assertEquals(FeatureKind.NONE, name(Double.NaN, 0, true, false, false, 0, 1, false), "nothing warms it");
        assertEquals(FeatureKind.NONE, name(15, 0, true, false, false, 0, 1, false), "at its air");
        assertEquals(FeatureKind.NONE, name(-3, 0, true, false, false, 0, 1, false), "warmer than a frozen air, and still frozen");
        assertEquals(FeatureKind.WARM_GROUND, name(15.5, 0, true, false, false, 0, 1, false));
        assertEquals(FeatureKind.WARM_GROUND, name(36.9, 0, false, true, false, 1, 1, false), "a spring colder than a body is no hot spring");
        assertEquals(FeatureKind.HOT_SPRING, name(37, 0, false, true, false, 1, 1, false));
        assertEquals(FeatureKind.WARM_GROUND, name(60, 0, true, false, false, 1, 1, false), "hot and wet, and no water at the ground");
        assertEquals(FeatureKind.WARM_GROUND, name(60, 0, false, true, true, 1, 1, false), "under a lake no pool is dug");
        assertEquals(FeatureKind.HOT_SPRING, name(100, 1e-3, false, true, false, 1, 1, false), "a boiling spring: fed faster than it boils off");
        assertEquals(FeatureKind.GEYSER_PERIODIC, name(100, 1e-3, false, true, false, 1, 1e-4, false), "the same, fed slower");
        assertEquals(FeatureKind.GEYSER_PERIODIC, name(120, 1e-3, true, false, false, 0.6, 1e-4, false), "the table may lie under the ground");
        assertEquals(FeatureKind.FUMAROLE, name(120, 1e-3, true, false, false, 0.59, 1e-4, false), "not enough liquid for a geyser: the steam leaves dry");
        assertEquals(FeatureKind.GEYSER_CONTINUOUS, name(120.1, 1e-3, true, false, false, 1, 1e-3, false), "above boiling at depth and fed as fast as it boils");
        assertEquals(FeatureKind.FUMAROLE, name(120.1, 1e-3, true, false, false, 1, 1e-4, false), "not fed: it steams");
        assertEquals(FeatureKind.WARM_GROUND, name(100, 1e-5, true, false, false, 0, 1, false), "the soil condenses all of that steam");
        assertEquals(FeatureKind.FUMAROLE, name(100, 1.1e-5, true, false, false, 0, 1, false));
        assertEquals(FeatureKind.WARM_GROUND, name(100, 1e-3, false, false, false, 0, 1, false), "steam into ground that is full of water is no vent");
        assertEquals(FeatureKind.SULFUR_DEPOSIT, name(Double.NaN, 0, true, false, false, 0, 1, true));
        assertEquals(FeatureKind.SULFUR_DEPOSIT, name(40, 0, true, false, false, 0, 1, true), "sulfur names warm ground");
        assertEquals(FeatureKind.FUMAROLE, name(100, 1e-3, true, false, false, 0, 1, true), "and not a vent");
        // the soil's share: k (boil − air) / R / L
        assertEquals(2.5 * 85 / 10 / 2.257e6, Geothermal.condenses(2.5, 100, 15, 10), 1e-7);
        assertEquals(0, Geothermal.condenses(2.5, 100, 130, 10), "air hotter than boiling condenses nothing");
        assertEquals(2070 * 0.02 * 100, Geothermal.sulfurBlockKg(0.02, 100), 1e-9, "one block: the display thickness over one block column");
    }

    @Test
    void aHotBodyUnderAWaterTableGrowsItsFeaturesAndTwoRunsAgree() {
        GeoRig rig = grown;
        Geothermal geo = rig.runtime.geo;
        assertTrue(rig.count(FeatureKind.FUMAROLE) >= 1, rig.kinds());
        assertTrue(rig.count(FeatureKind.HOT_SPRING) + rig.count(FeatureKind.GEYSER_PERIODIC) + rig.count(FeatureKind.GEYSER_CONTINUOUS) >= 2, rig.kinds());
        assertTrue(rig.count(FeatureKind.SULFUR_DEPOSIT) >= 1, rig.kinds());
        assertTrue(rig.count(FeatureKind.WARM_GROUND) > 20, rig.kinds());
        TestWorld world = rig.world;
        int pools = 0, potent = 0, crust = 0, spikes = 0, cinnabar = 0;
        for (Feature f : geo.all()) {
            if (f.poolDepth() > 0) {
                pools++;
                assertTrue(f.poolDepth() <= Geothermal.MAX_POOL_DEPTH);
                for (int level = 0; level < f.poolDepth(); level++) {
                    boolean stands = (f.water & 1 << level) != 0;
                    if (stands) assertEquals(BlockKind.WATER, world.kind(f.anchorX(), f.anchorY() - level, f.anchorZ()), "the pool's water");
                }
                assertEquals(f.potent(), world.kind(f.anchorX(), f.bedY(), f.anchorZ()) == BlockKind.POTENT_SULFUR, "its bed");
                if (f.potent()) potent++;
                for (int i = 0; i < 4; i++) {
                    if ((f.cinnabar & 1 << i) == 0) continue;
                    int dx = i == 0 ? -1 : i == 1 ? 1 : 0, dz = i == 2 ? -1 : i == 3 ? 1 : 0;
                    assertEquals(BlockKind.CINNABAR, world.kind(f.anchorX() + dx, f.anchorY(), f.anchorZ() + dz), "its rim");
                    cinnabar++;
                }
            }
            crust += f.crustBlocks();
            spikes += f.spikeSegments();
        }
        assertTrue(pools >= 2 && potent >= 1 && crust >= 16 && spikes >= 1 && cinnabar >= 1,
                pools + " pools, " + potent + " potent, " + crust + " crust, " + spikes + " spikes, " + cinnabar + " cinnabar");
        assertEquals(crust, rig.count(BlockKind.SULFUR), "every block of the crust stands in the world, and no other");
        assertEquals(spikes, rig.count(BlockKind.SULFUR_SPIKE));
        // a retired pool leaves its bed: every bed ever laid stands, unless a new pool at its column dug through it
        assertTrue(potent <= geo.potentBlocks - geo.bedsDug);
        assertEquals(geo.potentBlocks - geo.bedsDug, rig.count(BlockKind.POTENT_SULFUR));
        assertTrue(cinnabar <= geo.cinnabarBlocks, "and its rim");
        assertEquals(geo.cinnabarBlocks, rig.count(BlockKind.CINNABAR));
        // a spike stands on sulfur or on a spike
        for (int x = GeoRig.MIN; x < GeoRig.MAX; x++) {
            for (int z = GeoRig.MIN; z < GeoRig.MAX; z++) {
                for (int y = GeoRig.ground(x, z); y <= GeoRig.ground(x, z) + 3; y++) {
                    if (world.kind(x, y, z) != BlockKind.SULFUR_SPIKE) continue;
                    BlockKind under = world.kind(x, y - 1, z);
                    assertTrue(under == BlockKind.SULFUR || under == BlockKind.SULFUR_SPIKE, "a spike on " + under);
                }
            }
        }

        // nothing was rolled: the same inputs give the same features and the same blocks
        assertEquals(geo.signature(), again.runtime.geo.signature());
        for (int x = GeoRig.MIN; x < GeoRig.MAX; x++)
            for (int z = GeoRig.MIN; z < GeoRig.MAX; z++)
                for (int y = GeoRig.ground(x, z) - 6; y <= GeoRig.ground(x, z) + 3; y++)
                    assertEquals(world.kind(x, y, z), again.world.kind(x, y, z), "block " + x + " " + y + " " + z);
        assertTrue(rig.runtime.writes.peakPerTick <= rig.runtime.writes.limit(), "within world.blockWrites");
        assertTrue(geo.stats().blocksWritten() > 0 && geo.stats().activeCells() == geo.features());
    }

    @Test
    void sulfurBlocksAreTheDepositAtTheDisplayThickness() {
        GeoRig rig = grown;
        Geothermal geo = rig.runtime.geo;
        int crust = 0;
        for (Feature f : geo.all()) crust += f.crustBlocks() + f.spikeSegments();
        assertEquals(crust, geo.sulfurBlocks + geo.spikeBlocks);
        long blocks = geo.sulfurBlocks + geo.spikeBlocks + geo.potentBlocks - geo.bedsDug;
        assertEquals(blocks, rig.count(BlockKind.SULFUR) + rig.count(BlockKind.SULFUR_SPIKE) + rig.count(BlockKind.POTENT_SULFUR));
        // a block column is 10 m × 10 m here; a tenth of a millimetre of sulfur over it is 20.7 kg
        double blockKg = Geothermal.sulfurBlockKg(1e-4, rig.volcano.domain().grid.areaTopM2() / rig.volcano.domain().grid.blocksPerCell());
        assertEquals(20.7, blockKg, 1e-9);
        assertTrue(blocks >= 17);
        // a bed a later pool dug through took its mass too
        assertEquals((blocks + geo.bedsDug) * blockKg, geo.sulfurTakenKg(), blocks * blockKg * 1e-5, "each block took its mass out of the ground");
        // what the gas left is in the ground or in the blocks
        double deposited = rig.runtime.gas.totalBudget().depositedSulfurKg;
        assertEquals(deposited, rig.runtime.gas.sulfurKg() + geo.sulfurTakenKg(), deposited * 1e-4, "sulfur is neither made nor lost");
        // no cell shows a block before its deposit is as thick as the display thickness, and none holds a block's mass undrawn for long
        for (Feature f : geo.all()) if (f.kind() == FeatureKind.SULFUR_DEPOSIT) assertTrue(f.crustBlocks() > 0 || rig.runtime.gas.sulfurKgPerM2(f.x(), f.z()) / Geothermal.SULFUR_DENSITY >= 1e-4);
    }

    @Test
    void featuresDoNotLineUpWithTheCells() {
        Set<Integer> offsets = new HashSet<>();
        int placed = 0, offCentre = 0;
        for (Feature f : grown.runtime.geo.all()) {
            if (!f.anchored()) continue;
            placed++;
            offsets.add((f.anchorX() & 3) << 2 | f.anchorZ() & 3);
            if (f.anchorX() != f.x() || f.anchorZ() != f.z()) offCentre++;
            // a pool stands in ground that holds it: no neighbour lower than its water
            if (f.poolDepth() > 0) {
                for (int d = 0; d < 4; d++) {
                    int x = f.anchorX() + (d == 0 ? -1 : d == 1 ? 1 : 0), z = f.anchorZ() + (d == 2 ? -1 : d == 3 ? 1 : 0);
                    assertTrue(GeoRig.ground(x, z) >= f.anchorY(), "water would run off at " + x + " " + z);
                }
            }
        }
        assertTrue(placed >= 3 && offsets.size() >= 2 && offCentre >= 1, placed + " placed at " + offsets + ", " + offCentre + " away from the middle of their cell");
    }

    @Test
    void whatAFeatureTakesLeavesTheFields() {
        GeoRig rig = grown;
        Geothermal geo = rig.runtime.geo;
        WaterBudget water = rig.runtime.water.totalBudget();
        assertTrue(geo.poolWaterKg() > 0 && geo.waterBlocks > 0);
        assertTrue(water.poolsKg >= geo.poolWaterKg() - 1e-6, "the water of the pools came out of the ground: " + water.poolsKg + " kg against " + geo.poolWaterKg());
        double[] balance = rig.runtime.water.balanceKg();
        assertEquals(balance[1], balance[0], 1e-9 * balance[2], "the groundwater budget closes with the pools in it");
        HeatBudget heat = rig.runtime.heat.budget;
        assertTrue(geo.dischargedJ >= 0);
        assertEquals(heat.expectedJ(), rig.runtime.heat.energyJ(), 1e-9 * (Math.abs(heat.sourceJ) + heat.steamJ + heat.lostToAirJ), "and every joule is booked");
    }

    @Test
    void aPlayerNearAFeatureSeesHearsAndFindsItsGroundChanged() throws IOException {
        GeoRig rig = grown;
        // steam puffs: driver steamFlux > 0, one puff per kilogram-accumulator crossing
        assertTrue(rig.effects[WorldEffect.FUMAROLE.ordinal()] > 0, "fumarole puffs");
        assertTrue(rig.effects[WorldEffect.STEAM.ordinal()] >= 0);
        for (int[] e : rig.effectAt) {
            if (e[0] != WorldEffect.FUMAROLE.ordinal()) continue;
            assertEquals(GeoRig.ground(e[1], e[3]) + 1, e[2], "a puff leaves the ground of its vent");
        }
        // vegetation die-off: driver soil > 60 °C; snow: driver ground > 0 °C
        assertTrue(rig.world.altered(Alteration.SCORCH.ordinal()) > 0 && rig.world.altered(Alteration.KILL_TREE.ordinal()) > 0, "hot soil");
        assertTrue(rig.world.altered(Alteration.MELT_SNOW.ordinal()) > 0, "warm ground melts what lies on it");
        // burnt trees: driver > 300 °C, reached only over the intrusion under the tight rock (x 44), and in the
        // cell past its edge since S8 step 4 (broken rock changes where the hot water goes)
        assertTrue(rig.world.altered(Alteration.BURN_TREE.ordinal()) > 0, "the hottest ground burns its trees");
        for (int[] a : rig.world.alterations) if (a[3] == Alteration.BURN_TREE.ordinal()) assertTrue(a[0] >= 40 && a[0] < 64, "burnt at " + a[0]);
        // sour air: driver SO2 at the level that irritates
        assertTrue(rig.world.altered(Alteration.KILL_PLANT.ordinal()) >= 0);
        for (int[] a : rig.world.alterations) {
            if (a[3] == Alteration.BAKE.ordinal() || AlterationTable.contact(Alteration.of(a[3]))) continue; // the body's own aureole
            assertTrue(Math.abs(a[0] - rig.viewerX[0]) <= Geothermal.VIEW_BLOCKS + 4 && Math.abs(a[2] - rig.viewerZ[0]) <= Geothermal.VIEW_BLOCKS + 4, "only near the player");
            assertTrue(a[1] <= GeoRig.ground(a[0], a[2]) + 1 && a[1] >= GeoRig.ground(a[0], a[2]) - Geothermal.MAX_POOL_DEPTH, "at the ground");
        }

        // nobody near: the features are there, and nothing is shown, played or altered
        try (GeoRig alone = new GeoRig(null)) {
            alone.watching = false;
            alone.heat();
            for (int day = 0; day < 14; day++) alone.day();
            assertTrue(alone.runtime.geo.features() > 10 && alone.count(FeatureKind.FUMAROLE) >= 1, alone.kinds());
            int shown = 0;
            for (int n : alone.effects) shown += n;
            assertEquals(0, shown);
            int altered = 0;
            for (int[] a : alone.world.alterations) if (a[3] != Alteration.BAKE.ordinal() && !AlterationTable.contact(Alteration.of(a[3]))) altered++;
            assertEquals(0, altered);
        }
    }

    /** A cell with sulfur in its ground, and a feature of it that a test names. */
    private static Feature sulfurCell(GeoRig rig, int x, int z) {
        // a tenth of a millimetre shown as a block: 20.7 kg of sulfur each, 0.207 kg/m² before the first
        rig.runtime.settings.set(Settings.SCALE_SULFUR_DISPLAY_THICKNESS, 1e-4);
        for (int day = 0; day < 40 && rig.runtime.gas.sulfurKgPerM2(x, z) < 0.25; day++) {
            rig.so2(x, z, 20_000);
            rig.hours(24);
        }
        assertTrue(rig.runtime.gas.sulfurKgPerM2(x, z) >= 0.25 || rig.runtime.geo.feature(x, z).crustBlocks() > 0, "sulfur in the ground: " + rig.runtime.gas.sulfurKgPerM2(x, z) + " kg/m2");
        return rig.runtime.geo.feature(x, z);
    }

    @Test
    void aPoolStandsOnWhatItsKindIs() throws IOException {
        try (GeoRig rig = new GeoRig(null)) {
            rig.runtime.settings.set(Settings.WORLD_BIOME_CHANGES, 1);
            int x = 30, z = 30;
            sulfurCell(rig, x, z);
            Geothermal geo = rig.runtime.geo;
            TestWorld world = rig.world;
            double poolsBefore = rig.runtime.water.totalBudget().poolsKg - geo.poolBoiledKg - geo.poolLostKg;

            // a periodic geyser: water over potent sulfur over molten crust (vanilla: dormant, erupting)
            Feature f = geo.assume(x, z, FeatureKind.GEYSER_PERIODIC);
            f.evalC = 100;
            rig.ticks(400);
            assertTrue(f.anchored() && f.poolDepth() >= 1, "a pool at " + f.anchorX() + " " + f.anchorY() + " " + f.anchorZ());
            int ax = f.anchorX(), ay = f.anchorY(), az = f.anchorZ(), depth = f.poolDepth();
            assertEquals(GeoRig.ground(ax, az), ay, "its top water block is the block that was the ground");
            for (int level = 0; level < depth; level++) assertEquals(BlockKind.WATER, world.kind(ax, ay - level, az));
            assertEquals(BlockKind.POTENT_SULFUR, world.kind(ax, ay - depth, az));
            assertEquals(BlockKind.MOLTEN_CRUST, world.kind(ax, ay - depth - 1, az));
            assertEquals(Feature.UNDER_CRUST, f.under());
            assertFalse(geo.holds(ax, ay - depth - 1, az), "a magma block is not held");
            assertEquals(Geothermal.SULFUR_BIOME, world.biome, "world.biomeChanges is on");
            assertEquals(1, world.biomes.size());
            assertEquals(ax, world.biomes.get(0)[0]);
            double blockKg = 1000 * rig.volcano.domain().grid.blockVolumeM3(ay);
            assertEquals(depth * blockKg, f.storedWaterKg(), 1e-6 * blockKg, "the pool holds what its blocks are");
            assertEquals(depth * blockKg, rig.runtime.water.totalBudget().poolsKg - poolsBefore, 1e-6 * blockKg, "and the ground gave it");
            // cinnabar on the rim: 100 °C is inside its range, the ground is wet enough only where the table is near
            assertTrue(f.cinnabarBlocks() == 0 || world.kind(ax - 1, ay, az) == BlockKind.CINNABAR);

            // a continuous geyser: the crust becomes lava that Typhon holds
            geo.assume(x, z, FeatureKind.GEYSER_CONTINUOUS);
            rig.ticks(200);
            assertEquals(BlockKind.LAVA, world.kind(ax, ay - depth - 1, az));
            assertTrue(geo.holds(ax, ay - depth - 1, az));
            assertTrue(rig.runtime.view().holds(ax, ay - depth - 1, az), "vanilla is kept off it");
            assertTrue(rig.runtime.view().holds(FieldView.HOLD_FEATURE, ax, ay - depth - 1, az));
            assertFalse(rig.runtime.express.holds(ax, ay - depth - 1, az), "it is nobody's magma");
            assertTrue(geo.holdsColumn(ax, az), "and no lava pocket for the cave observer");

            // the blocks win: a player takes the top water and mines the lava; the pool is read again and made whole
            world.set(ax, ay, az, BlockKind.AIR);
            rig.runtime.blockChanged(ax, ay, az);
            world.set(ax, ay - depth - 1, az, BlockKind.ROCK);
            rig.runtime.blockChanged(ax, ay - depth - 1, az);
            rig.ticks(300);
            assertEquals(BlockKind.WATER, world.kind(ax, ay, az), "refilled from the ground");
            assertEquals(BlockKind.LAVA, world.kind(ax, ay - depth - 1, az));
            assertEquals(depth * blockKg, f.storedWaterKg(), 1e-6 * blockKg);

            // a hot spring stands on rock
            geo.assume(x, z, FeatureKind.HOT_SPRING);
            rig.ticks(200);
            // of the local silica: here the crust's, there being no magma under it
            assertEquals(LavaRheology.rock(rig.runtime.heat.silicaWt(BlockKind.ROCK.ordinal()), false, 0, 0), world.kind(ax, ay - depth - 1, az),
                    "the lava under it became rock");
            assertFalse(rig.runtime.view().holds(ax, ay - depth - 1, az));
            assertEquals(BlockKind.POTENT_SULFUR, world.kind(ax, ay - depth, az), "the bed stays (vanilla: a bubbling pool)");

            // retired: the water seeps back, the sulfur stays, the pit is left
            geo.assume(x, z, FeatureKind.NONE);
            for (int hour = 0; hour < 24 * 60 && f.poolDepth() > 0; hour++) rig.hours(1);
            assertEquals(0, f.poolDepth(), "drained: " + f.storedWaterKg() + " kg left");
            for (int level = 0; level < depth; level++) assertEquals(BlockKind.AIR, world.kind(ax, ay - level, az), "the pit");
            assertEquals(BlockKind.POTENT_SULFUR, world.kind(ax, ay - depth, az));
            assertEquals(0, f.storedWaterKg());
            assertEquals(poolsBefore + geo.poolBoiledKg + geo.poolLostKg, rig.runtime.water.totalBudget().poolsKg, 1e-6 * blockKg, "the ground has back what did not boil off and nobody took");
            double[] balance = rig.runtime.water.balanceKg();
            assertEquals(balance[1], balance[0], 1e-9 * balance[2]);
        }
    }

    @Test
    void aSpringThatLosesItsWaterTableRetires() throws IOException {
        try (GeoRig rig = new GeoRig(null)) {
            rig.heat();
            Feature spring = null;
            for (int day = 0; day < 40 && spring == null; day++) {
                rig.hours(24);
                for (Feature f : rig.runtime.geo.all()) if (f.kind() == FeatureKind.HOT_SPRING && f.waterBlocks() == f.poolDepth() && f.poolDepth() > 0) spring = f;
            }
            assertNotNull(spring, "a hot spring with its pool: " + rig.kinds());
            int ax = spring.anchorX(), ay = spring.anchorY(), az = spring.anchorZ(), depth = spring.poolDepth(), x = spring.x(), z = spring.z();
            assertEquals(BlockKind.WATER, rig.world.kind(ax, ay, az));
            assertTrue(rig.runtime.water.shallowC(x, z) >= Geothermal.HOT_SPRING_C);
            // a well beside it: the table falls away from the ground, and with it the reason for the pool
            int hours = 0;
            for (; hours < 24 * 30 && spring.poolDepth() > 0; hours++) {
                for (int dx = -8; dx <= 8; dx += 4) for (int dz = -8; dz <= 8; dz += 4) rig.runtime.water.withdrawKg(x + dx, z + dz, 4e6, WaterBudget.Use.CONDUIT);
                rig.hours(1);
            }
            assertEquals(0, spring.poolDepth(), "retired after " + hours + " h: " + spring.kind() + ", " + spring.storedWaterKg() + " kg");
            assertTrue(spring.kind() != FeatureKind.HOT_SPRING);
            for (int level = 0; level < depth; level++) assertEquals(BlockKind.AIR, rig.world.kind(ax, ay - level, az));
            double[] balance = rig.runtime.water.balanceKg();
            assertEquals(balance[1], balance[0], 1e-9 * balance[2]);
        }
    }

    @Test
    void seaWaterIsNeverBoiledAway() throws IOException {
        // the lower part of the slope lies under a lake two blocks deep; a puddle is put on boiling ground above it
        TestWorld world = GeoRig.terrain();
        for (int x = 40; x < GeoRig.MAX; x++) for (int z = GeoRig.MIN; z < GeoRig.MAX; z++) world.fill(x, z, GeoRig.ground(x, z) + 1, GeoRig.ground(40, GeoRig.MIN) + 2, BlockKind.WATER);
        try (GeoRig rig = new GeoRig(world, null)) {
            rig.heat();
            Feature vent = null;
            for (int day = 0; day < 40 && vent == null; day++) {
                rig.hours(24);
                for (Feature f : rig.runtime.geo.all())
                    if (f.x() < 36 && rig.runtime.water.steamFluxKgPerM2S(f.x(), f.z()) > 0 && EffectRules.boils(f.evalC, 0)) vent = f;
            }
            assertNotNull(vent, "boiling ground above the lake: " + rig.kinds());
            assertTrue((rig.runtime.water.flags(46, 8) & WaterPatch.FIXED_SURFACE) != 0, "the lake holds the water table");
            int px = vent.x() + 1, pz = vent.z(), py = GeoRig.ground(px, pz) + 1; // beside the column the cell is observed through
            rig.world.set(px, py, pz, BlockKind.WATER);
            rig.runtime.blockChanged(px, py, pz);
            rig.viewerX[0] = px;
            rig.viewerZ[0] = pz;
            boolean boiled = false;
            for (int hour = 0; hour < 24 * 20 && !boiled; hour++) {
                rig.hours(1);
                for (int[] a : rig.world.alterations) if (a[3] == Alteration.EVAPORATE.ordinal() && a[0] == px && a[1] == py && a[2] == pz) boiled = true;
            }
            assertTrue(boiled, "the puddle boils away: driver shallowC >= boil_s and the steam leaving the ground");
            for (int[] a : rig.world.alterations) {
                if (a[3] != Alteration.EVAPORATE.ordinal()) continue;
                assertTrue(a[0] < 40, "a block of the lake was boiled away at " + a[0] + " " + a[1] + " " + a[2]);
            }
            // with the effect off nothing boils away
            rig.runtime.settings.set(Settings.EFFECTS_EVAPORATION, 0);
            int before = rig.world.altered(Alteration.EVAPORATE.ordinal());
            rig.world.set(px, py, pz, BlockKind.WATER);
            rig.runtime.blockChanged(px, py, pz);
            rig.hours(48);
            assertEquals(before, rig.world.altered(Alteration.EVAPORATE.ordinal()));
        }
    }

    @Test
    void featuresAreKeptAcrossASaveAndTheBlocksWin(@TempDir Path dir) throws IOException {
        String signature;
        int ax, ay, az, depth;
        TestWorld world;
        try (GeoRig rig = new GeoRig(dir)) {
            sulfurCell(rig, 30, 30);
            Feature f = rig.runtime.geo.assume(30, 30, FeatureKind.GEYSER_CONTINUOUS);
            rig.ticks(600);
            assertTrue(f.potent() && f.under() == Feature.UNDER_LAVA && f.crustBlocks() > 0, rig.runtime.geo.signature());
            signature = rig.runtime.geo.signature();
            ax = f.anchorX();
            ay = f.anchorY();
            az = f.anchorZ();
            depth = f.poolDepth();
            world = rig.world;
        }
        assertTrue(java.nio.file.Files.isDirectory(dir.resolve("typhon/regions/geo.features")), "the layer has its folder");
        // while the server was down somebody took the water of the pool
        world.set(ax, ay, az, BlockKind.AIR);
        try (GeoRig rig = new GeoRig(world, dir)) {
            Geothermal geo = rig.runtime.geo;
            Feature f = geo.feature(30, 30);
            assertNotNull(f, "read back");
            assertEquals(FeatureKind.GEYSER_CONTINUOUS, f.kind());
            // the test's naming is not saved: named again before the fields are asked
            geo.assume(30, 30, FeatureKind.GEYSER_CONTINUOUS);
            rig.ticks(1);
            assertEquals(depth, f.poolDepth());
            assertTrue(f.potent() && f.under() == Feature.UNDER_LAVA && f.crustBlocks() > 0);
            // as it was saved, less the water block that is gone
            int full = (1 << depth) - 1;
            assertEquals(signature.replace("pool " + depth + "/" + full, "pool " + depth + "/" + (full & ~1)), geo.signature(), "as it was saved");
            assertTrue(rig.runtime.view().holds(ax, ay - depth - 1, az), "the lava under it is held again");
            assertEquals(BlockKind.AIR, world.kind(ax, ay, az), "nothing is written before the blocks were read");
            // the store said water, the world says air: the world is right, and the pool is refilled from the ground
            double before = rig.runtime.water.totalBudget().poolsKg;
            rig.ticks(40);
            assertEquals(BlockKind.WATER, world.kind(ax, ay, az));
            assertEquals(1000 * rig.volcano.domain().grid.blockVolumeM3(ay), rig.runtime.water.totalBudget().poolsKg - before, 1e-3, "one block of water");
            assertEquals(signature, geo.signature());
            assertEquals((f.crustBlocks() + f.spikeSegments() + 1) * 20.7, geo.sulfurTakenKg(), 0.01, "the sulfur taken is kept");
        }
    }

    @Test
    void theLayerIsGeoFeatures() {
        FeatureLayer layer = new FeatureLayer(null, null);
        assertEquals("geo.features", layer.id());
        assertEquals(1, layer.version());
        assertTrue(layer.isEmpty(layer.empty(0)));
        assertNull(layer.empty(0).domain);
    }
}
