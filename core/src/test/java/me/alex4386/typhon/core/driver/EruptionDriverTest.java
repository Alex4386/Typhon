package me.alex4386.typhon.core.driver;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.driver.EruptionDriver.Alert;
import me.alex4386.typhon.core.driver.EruptionDriver.Feed;
import me.alex4386.typhon.core.driver.EruptionDriver.Placed;
import me.alex4386.typhon.core.driver.EruptionDriver.Tick;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.MagmaSystemConfig;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.settings.GeoScale;
import org.junit.jupiter.api.Test;

class EruptionDriverTest {
    /** One block = 10 m and 1000 m³. The tests step one physical second per tick. */
    static final GeoScale SCALE = new GeoScale(10, 40, 63, 1);

    /** A flat world that counts how often the water over the vent was looked at. */
    static class World implements HostWorld {
        int water = 0, asked = 0;
        public int minY() { return -64; }
        public int maxY() { return 320; }
        public int surfaceY(int x, int z) { return 64 + water; }
        public BlockKind kind(int x, int y, int z) { return y <= 64 ? BlockKind.ROCK : BlockKind.AIR; }
        public int waterDepth(BlockPos floor) { asked++; return water; }
        public void place(int x, int y, int z, BlockKind kind) { throw new UnsupportedOperationException(); }
    }

    static final BlockPos FLOOR = new BlockPos(0, 64, 0);

    @Test
    void aQuietVolcanoIsSteppedWithoutLookingAtTheWorld() {
        EruptionDriver driver = new EruptionDriver();
        World world = new World();
        Tick tick = driver.step(20, SCALE, world, () -> FLOOR);
        assertFalse(tick.started() || tick.ended());
        assertEquals(Alert.DORMANT, tick.alert());
        assertEquals(0, world.asked);
        assertSame(tick.vent(), driver.lastOutput);
        assertSame(tick.unrest(), driver.lastUnrest);
    }

    @Test
    void aFailingWallStartsAnEruptionAndTheVentIsLookedAt() {
        EruptionDriver driver = new EruptionDriver();
        World world = new World();
        driver.system.overpressurePa = driver.system.wallStrengthPa;
        Tick tick = driver.step(20, SCALE, world, () -> FLOOR);
        assertTrue(tick.started());
        assertTrue(tick.vent().massRateKgPerS > 0);
        assertEquals(1, world.asked);
    }

    @Test
    void alertFollowsTheQuakeRateAndAFrozenUnfedChamberIsExtinct() {
        EruptionDriver driver = new EruptionDriver();
        driver.system.overpressurePa = 0.999 * driver.system.wallStrengthPa;
        assertEquals(Alert.ERUPTION_IMMINENT, driver.step(1, SCALE, new World(), () -> FLOOR).alert());

        driver.reset(new MagmaSystemConfig());
        driver.config.supplyRateM3PerS = 0;
        Magma m = driver.system.magma;
        driver.system.magma = new Magma(m.silicaWt(), driver.config.hostTemperatureC, m.waterWt(), Magma.MAX_PACKING);
        assertEquals(Alert.EXTINCT, driver.step(1, SCALE, new World(), () -> FLOOR).alert());
    }

    @Test
    void quakesAreCarriedBetweenStepsUntilOneIsDue() {
        EruptionDriver driver = new EruptionDriver(); // background: one quake a day
        int quakes = 0;
        for (int hour = 0; hour < 48; hour++) {
            if (driver.step(3600, SCALE, new World(), () -> FLOOR).quake()) quakes++;
        }
        assertTrue(quakes >= 1 && quakes <= 4, "about two in two days, got " + quakes);
    }

    @Test
    void lavaIsFedOnlyWhileItsVolumeIsOwed() {
        EruptionDriver driver = new EruptionDriver();
        VentOutput out = new VentOutput();
        out.magmaDensityKgPerM3 = 2500;
        out.lavaKgPerS = 2500 * 1000; // 1000 m³/s = one block per tick
        driver.takeOver(new Placed(500, 0, 0));

        Feed first = driver.feed(out, SCALE, 20, 20, new Placed(500, 0, 0), 0, 0, 1);
        assertEquals(20.0, first.lavaBlocksPerS(), 1e-9); // 20 blocks owed over 20 ticks = 1 s
        assertEquals(0, first.bombs());
        assertFalse(first.ashPlume() || first.pdc());

        // the engine placed 100 blocks where 20 had erupted: nothing more until the eruption catches up
        Feed ahead = driver.feed(out, SCALE, 20, 20, new Placed(600, 0, 0), 0, 0, 1);
        assertEquals(0.0, ahead.lavaBlocksPerS());
        // a counter that starts again (a new dome) is not read as lava taken back
        driver.feed(out, SCALE, 20, 20, new Placed(0, 0, 0), 0, 0, 1);
        for (int i = 0; i < 2; i++) driver.feed(out, SCALE, 20, 20, new Placed(0, 0, 0), 0, 0, 1);
        assertEquals(20.0, driver.feed(out, SCALE, 20, 20, new Placed(0, 0, 0), 0, 0, 1).lavaBlocksPerS(), 1e-9);
    }

    @Test
    void bombsAreThrownForTheOwedVolumeWithinTheRoomTheHostHas() {
        EruptionDriver driver = new EruptionDriver();
        VentOutput out = new VentOutput();
        out.bombKgPerS = driver.config.clastDensityKgPerM3 * 1000 * 100; // 100 blocks per tick
        driver.takeOver(new Placed(0, 0, 0));

        // 100 blocks owed, a bomb of radius 1 is 4.19 blocks: 24 bombs, but the host only has room for 10
        assertEquals(10, driver.feed(out, SCALE, 1, 1, new Placed(0, 0, 0), 0, 10, 1).bombs());
        // those 10 landed and placed 200 blocks (20 each): 200 - 200 owed, nothing to throw
        assertEquals(0, driver.feed(out, SCALE, 1, 1, new Placed(0, 200, 0), 0, 10, 1).bombs());
        // 100 more owed; with 2 of the 10 still flying, 8 landed at 25 blocks each: 4 bombs, 2 of them under way
        assertEquals(2, driver.feed(out, SCALE, 1, 1, new Placed(0, 200, 0), 2, 10, 1).bombs());
    }

    @Test
    void ashAndFlowsAreAskedForOnlyWhileOwedAndErupting() {
        EruptionDriver driver = new EruptionDriver();
        VentOutput out = new VentOutput();
        out.ashKgPerS = driver.config.clastDensityKgPerM3 * 1000 * 5;
        driver.takeOver(new Placed(0, 0, 0));
        Feed feed = driver.feed(out, SCALE, 1, 1, new Placed(0, 0, 0), 0, 0, 1);
        assertTrue(feed.ashPlume());
        assertFalse(feed.pdc());

        out.pdcKgPerS = out.ashKgPerS;
        out.ashKgPerS = 0;
        feed = driver.feed(out, SCALE, 1, 1, new Placed(0, 0, 0), 0, 0, 1);
        assertTrue(feed.pdc());
        assertFalse(feed.ashPlume());

        feed = driver.feed(out, SCALE, 1, 1, new Placed(0, 0, 50), 0, 0, 1); // the plume rained more than was owed
        assertFalse(feed.pdc() || feed.ashPlume());
    }

    @Test
    void theSummitEruptsUnlessItIsSpentOrTooHigh() {
        EruptionDriver driver = new EruptionDriver();
        driver.system.overpressurePa = driver.system.wallStrengthPa;
        assertFalse(driver.opensOnFlank(0, false));
        assertTrue(driver.opensOnFlank(0, true));
        assertTrue(driver.opensOnFlank(1e6, false));
    }

    @Test
    void aCalderaFormsOnlyWhenTheRoofFailsAndHoldsWhatErupted() {
        EruptionDriver driver = new EruptionDriver();
        assertEquals(0, driver.calderaRadiusBlocks(SCALE));
        driver.system.overpressurePa = -driver.config.roofStrengthPa;
        driver.system.classifier.tephraKg = driver.system.magma.density() * 1000 * 6e5; // 600 000 blocks
        int radius = driver.calderaRadiusBlocks(SCALE);
        assertEquals(100, radius, 1); // cbrt(5.25 * 6e5 / pi)
    }

    @Test
    void theMagmaSectionOfVolcanoJsonRoundTripsAndIsStrict() throws java.io.IOException {
        EruptionDriver driver = new EruptionDriver();
        driver.config.chamberVolumeM3 = 3e9;
        driver.setSupplyMagma(62, 950, 3.5);
        driver.system.overpressurePa = driver.system.wallStrengthPa;
        assertTrue(driver.step(20, SCALE, new World(), () -> FLOOR).started());
        VentOutput out = new VentOutput();
        out.lavaKgPerS = 2500 * 1000;
        out.magmaDensityKgPerM3 = 2500;
        driver.takeOver(new Placed(7, 8, 9));
        driver.feed(out, SCALE, 20, 20, new Placed(7, 8, 9), 0, 0, 1);

        com.google.gson.JsonObject saved = driver.save();
        // through text, as the store writes it
        saved = me.alex4386.typhon.core.store.Json.parse(me.alex4386.typhon.core.store.Json.bytes(saved));
        EruptionDriver loaded = new EruptionDriver();
        loaded.load(saved);
        assertEquals(3e9, loaded.config.chamberVolumeM3);
        assertEquals(driver.config.supply, loaded.config.supply);
        assertEquals(driver.system.magma, loaded.system.magma);
        assertEquals(driver.system.overpressurePa, loaded.system.overpressurePa);
        assertEquals(driver.system.wallStrengthPa, loaded.system.wallStrengthPa);
        assertTrue(loaded.system.erupting);
        assertEquals(driver.system.eruptionElapsedS, loaded.system.eruptionElapsedS);
        assertEquals(EruptionDriver.STYLE_WINDOW_S, loaded.system.classifier.windowS);
        assertEquals(saved, loaded.save(), "the books (owed volume, counters) are in it as well");
        // the debt of 20 blocks is still open after the load

        com.google.gson.JsonObject missing = saved.deepCopy();
        missing.getAsJsonObject("config").remove("chamberDepthM");
        assertThrows(java.io.IOException.class, () -> new EruptionDriver().load(missing));
        com.google.gson.JsonObject unknown = saved.deepCopy();
        unknown.getAsJsonObject("state").addProperty("eruptionTimer", 5);
        assertThrows(java.io.IOException.class, () -> new EruptionDriver().load(unknown));
        EruptionDriver untouched = new EruptionDriver();
        double before = untouched.config.chamberVolumeM3;
        assertThrows(java.io.IOException.class, () -> untouched.load(unknown));
        assertEquals(before, untouched.config.chamberVolumeM3, "a failed load changes nothing");
    }
}
