package me.alex4386.typhon.core.driver;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.driver.EruptionDriver.Alert;
import me.alex4386.typhon.core.physics.Unrest;
import org.junit.jupiter.api.Test;

class EruptionDriverTest {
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
