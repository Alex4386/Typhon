package me.alex4386.plugin.typhon.volcano.lavaflow;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.plugin.typhon.volcano.vent.VolcanoVentConfigNodeManager;
import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.physics.MagmaSystemConfig;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.junit.jupiter.api.Test;

class VolcanoLavaFlowSettingsTest {
    @Test
    void aLavaFlowSectionFromBeforeV1IsRefused() throws Exception {
        JSONObject old = (JSONObject) new JSONParser().parse("{\"flowing\":true,\"flowed\":10,\"delay\":14,"
                + "\"silicateLevel\":0.47,\"gasContent\":0.2,\"allowPickUp\":true,\"usePouredLava\":false}");
        assertThrows(IllegalArgumentException.class, () -> new VolcanoLavaFlowSettings().importConfig(old));
    }

    @Test
    void theSettingsSurviveSaveAndLoad() throws Exception {
        VolcanoLavaFlowSettings settings = new VolcanoLavaFlowSettings();
        settings.silicateLevel = 0.47;
        settings.supplyM3PerS = 12.5;
        settings.usePouredLava = false;
        JSONObject saved = (JSONObject) new JSONParser().parse(settings.exportConfig().toJSONString());
        VolcanoLavaFlowSettings loaded = new VolcanoLavaFlowSettings();
        loaded.importConfig(saved);
        assertEquals(12.5, loaded.supplyM3PerS);
        assertEquals(0.47, loaded.silicateLevel);
        assertFalse(loaded.usePouredLava);
        assertEquals(saved, new JSONParser().parse(loaded.exportConfig().toJSONString()));
    }

    @Test
    void theLavaOfANewVolcanoHasTheSilicaOfItsMagmaSystem() {
        // what a volcano that was just created has: a magma system nobody tuned, and a vent nobody tuned
        EruptionDriver driver = new EruptionDriver();
        VolcanoLavaFlowSettings settings = new VolcanoLavaFlowSettings();
        settings.follow(driver.system.magma);
        assertEquals(driver.system.magma.silicaWt(), settings.silicateLevel * 100, 1e-9);
        assertEquals(new MagmaSystemConfig().supply.silicaWt(), settings.silicateLevel * 100, 1e-9);
        // and the magma derived from the vent when autostart is first enabled is that melt again
        assertEquals(driver.system.magma.silicaWt(),
                MagmaSystemConfig.forMagma(settings.silicateLevel * 100, 1, 0.01).supply.silicaWt(), 1e-9);
    }

    @Test
    void theTimersAreNoConfigNodesAndTheSupplyIsOne() {
        assertNull(VolcanoVentConfigNodeManager.getInfo("lavaflow:flowed"));
        assertNull(VolcanoVentConfigNodeManager.getInfo("lavaflow:delay"));
        for (String key : new String[] {"lavaflow:supply", "lavaflow:silicateLevel", "lavaflow:gasContent",
                "lavaflow:usePouredLava", "lavaflow:allowPickUp"}) {
            assertNotNull(VolcanoVentConfigNodeManager.getInfo(key), key);
        }
    }
}
