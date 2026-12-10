package me.alex4386.plugin.typhon.volcano.lavaflow;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.command.ConfigNode;
import me.alex4386.typhon.core.command.ConfigNodes;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.physics.ConduitConfig;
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
        // what a volcano that was just created has: a site fed with the default melt, and a vent nobody tuned
        Magma supply = Plumbing.defaultSupply();
        VolcanoLavaFlowSettings settings = new VolcanoLavaFlowSettings();
        settings.follow(supply);
        assertEquals(supply.silicaWt(), settings.silicateLevel * 100, 1e-9);
    }

    @Test
    void theTimersAreNoConfigNodesAndTheSupplyIsOne() {
        assertNull(ConfigNodes.get(ConfigNode.Kind.VENT, "lava.flowed"));
        assertNull(ConfigNodes.get(ConfigNode.Kind.VENT, "lava.delay"));
        assertNotNull(ConfigNodes.get(ConfigNode.Kind.VENT, "lava.supply"));
        assertNotNull(ConfigNodes.get(ConfigNode.Kind.VENT, "magma.silica"));
        assertNotNull(ConfigNodes.get(ConfigNode.Kind.VENT, "magma.water"));
        assertNotNull(ConfigNodes.get(ConfigNode.Kind.VOLCANO, "lava.acceptPoured"));
        assertNotNull(ConfigNodes.get(ConfigNode.Kind.VOLCANO, "lava.allowPickUp"));
    }
}
