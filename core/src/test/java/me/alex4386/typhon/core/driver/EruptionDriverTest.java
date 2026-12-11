package me.alex4386.typhon.core.driver;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.driver.EruptionDriver.Alert;
import me.alex4386.typhon.core.driver.EruptionDriver.Feed;
import me.alex4386.typhon.core.driver.EruptionDriver.Placed;
import me.alex4386.typhon.core.driver.EruptionDriver.Tick;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.Unrest;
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
    static class World extends me.alex4386.typhon.core.testing.TerrainWorld {
        int asked = 0;

        World() {
            super((x, z) -> 64);
        }

        @Override
        public BlockKind kind(int x, int y, int z) {
            if (y == 65) asked++;
            return super.kind(x, y, z);
        }
    }

    static final BlockPos FLOOR = new BlockPos(0, 64, 0);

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
    void alertComparesTheDaysQuakesWithTheVolcanosOwnYear() {
        double mean = 4;
        assertEquals(Alert.DORMANT, EruptionDriver.alert(new Unrest(mean, mean, 0, 0, 0)));
        assertEquals(Alert.MINOR_ACTIVITY, EruptionDriver.alert(new Unrest(3 * mean, mean, 0, 0, 0)));
        assertEquals(Alert.MAJOR_ACTIVITY, EruptionDriver.alert(new Unrest(6 * mean, mean, 0, 0, 0)));
        assertEquals(Alert.ERUPTION_IMMINENT, EruptionDriver.alert(new Unrest(50 * mean, mean, 0, 0, 0)));
        // a volcano silent for a year: one quake is not an alert, a swarm is
        assertEquals(Alert.DORMANT, EruptionDriver.alert(new Unrest(1, 0, 0, 0, 0)));
        assertEquals(Alert.ERUPTION_IMMINENT, EruptionDriver.alert(new Unrest(30, 0, 0, 0, 0)));
    }

    @Test
    void theMagmaSectionOfVolcanoJsonRoundTripsAndIsStrict() throws java.io.IOException {
        EruptionDriver driver = new EruptionDriver();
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
        assertEquals(saved, loaded.save(), "the books (owed volume, counters) are in it");

        com.google.gson.JsonObject unknown = saved.deepCopy();
        unknown.getAsJsonObject("state").addProperty("eruptionTimer", 5);
        assertThrows(java.io.IOException.class, () -> new EruptionDriver().load(unknown));
        // the coefficients are settings now: a file that still has the reflected config is not read
        com.google.gson.JsonObject old = saved.deepCopy();
        com.google.gson.JsonObject config = new com.google.gson.JsonObject();
        config.addProperty("permeabilityM2", 3e-12);
        old.add("config", config);
        assertThrows(java.io.IOException.class, () -> new EruptionDriver().load(old));
    }

    @Test
    void theConduitCoefficientsAreTheVolcanosSettings() {
        me.alex4386.typhon.core.settings.SettingsLayer layer = new me.alex4386.typhon.core.settings.SettingsLayer(
                me.alex4386.typhon.core.settings.SettingsLayer.Level.GLOBAL, "test", null, null);
        me.alex4386.typhon.core.physics.ConduitConfig config = new me.alex4386.typhon.core.physics.ConduitConfig();
        double builtIn = config.permeabilityM2;
        config.read(layer);
        assertEquals(builtIn, config.permeabilityM2, "the built-in default of the setting is the field's");
        layer.set(me.alex4386.typhon.core.settings.Settings.CONDUIT_PERMEABILITY, 3e-12);
        layer.set(me.alex4386.typhon.core.settings.Settings.CLAST_DENSITY, 1800);
        config.read(layer);
        assertEquals(3e-12, config.permeabilityM2);
        assertEquals(1800, config.clastDensityKgPerM3);
    }
}
