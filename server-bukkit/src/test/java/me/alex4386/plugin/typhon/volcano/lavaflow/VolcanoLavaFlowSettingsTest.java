package me.alex4386.plugin.typhon.volcano.lavaflow;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.plugin.typhon.volcano.vent.VolcanoVentConfigNodeManager;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.junit.jupiter.api.Test;

class VolcanoLavaFlowSettingsTest {
    @Test
    void lavaFlowSectionFromBeforeTheLavaFieldStillLoads() throws Exception {
        JSONObject old = (JSONObject) new JSONParser().parse("{\"flowing\":true,\"flowed\":10,\"delay\":14,"
                + "\"silicateLevel\":0.47,\"gasContent\":0.2,\"allowPickUp\":true,\"usePouredLava\":false}");
        VolcanoLavaFlowSettings settings = new VolcanoLavaFlowSettings();
        settings.importConfig(old);
        assertTrue(settings.flowing);
        assertEquals(0.47, settings.silicateLevel);
        assertEquals(0.2, settings.gasContent);
        assertTrue(settings.allowPickUp);
        assertFalse(settings.usePouredLava);
        assertTrue(settings.supplyM3PerS <= 0, "no supply set: the style's typical rate is used");

        settings.supplyM3PerS = 12.5;
        JSONObject saved = (JSONObject) new JSONParser().parse(settings.exportConfig().toJSONString());
        assertFalse(saved.containsKey("flowed") || saved.containsKey("delay"), "the timers are gone");
        VolcanoLavaFlowSettings loaded = new VolcanoLavaFlowSettings();
        loaded.importConfig(saved);
        assertEquals(12.5, loaded.supplyM3PerS);
        assertEquals(0.47, loaded.silicateLevel);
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
