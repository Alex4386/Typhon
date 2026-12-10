package me.alex4386.plugin.typhon.volcano.vent;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptCauseType;
import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptStyle;
import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.junit.jupiter.api.Test;

class VolcanoAutoStartTest {
    @Test
    void anAutostartSectionFromBeforeV1IsRefused() throws Exception {
        JSONObject old = (JSONObject) new JSONParser().parse("{\"canAutoStart\":true,\"pourLavaStart\":true,"
                + "\"createSubVent\":true,\"eruptionTimer\":36000,\"statusCheckInterval\":72000,\"probability\":"
                + "{\"dormant\":{\"increase\":0.05,\"decrease\":0.001}}}");
        assertThrows(IllegalArgumentException.class, () -> new VolcanoAutoStart(null).importConfig(old));
        assertThrows(IllegalArgumentException.class, () -> new VolcanoAutoStart(null).importConfig(new JSONObject()));
    }

    @Test
    void theOldTunablesAreSettingsAndNodesNow() {
        // what were reflected "magma:" fields and plugin nodes are core settings and nodes, under their new names
        for (String key : new String[] {"conduit.friction", "conduit.fragmentationPorosity", "clast.density", "unrest.backgroundQuakes",
                "scale.horizontal", "scale.time", "scale.volume", "scale.lavaDisplayThickness"}) {
            assertNotNull(me.alex4386.typhon.core.settings.Settings.byKey(key), key);
        }
        for (String key : new String[] {"source.silica", "source.temperature", "source.water"})
            assertNotNull(me.alex4386.typhon.core.command.ConfigNodes.get(me.alex4386.typhon.core.command.ConfigNode.Kind.VOLCANO, key), key);
        for (String key : new String[] {"eruption.style", "lava.supply", "magma.silica", "magma.water", "bombs.power.min", "vent.shape"})
            assertNotNull(me.alex4386.typhon.core.command.ConfigNodes.get(me.alex4386.typhon.core.command.ConfigNode.Kind.VENT, key), key);
    }

    @Test
    void thePluginsOwnStateSurvivesSaveAndLoad() throws Exception {
        VolcanoAutoStart saved = new VolcanoAutoStart(null);
        saved.activeVent = "fiss_1";

        // through text, as on disk: numbers come back as Long or Double
        JSONObject json = (JSONObject) new JSONParser().parse(saved.exportConfig().toJSONString());
        assertFalse(json.containsKey("magma") || json.containsKey("state") || json.containsKey("uid") || json.containsKey("plumbing")
                || json.containsKey("settings") || json.containsKey("pins") || json.containsKey("canAutoStart"),
                "the magma system, the settings and the on/off switch are volcano.json's");
        VolcanoAutoStart loaded = new VolcanoAutoStart(null);
        loaded.importConfig(json);
        assertEquals("fiss_1", loaded.activeVent);
        assertEquals(json, new JSONParser().parse(loaded.exportConfig().toJSONString()));
        assertFalse(json.containsKey("seeded"), "the magma is the source.* nodes of the core");
        assertEquals(-1L, json.get("userBombCountMin"));
    }

    @Test
    void anEruptionStoppedByHandIsNotResumedAfterARestart() throws Exception {
        // the bridge has let go of the vent: whatever the conduit still does, nothing is picked up again
        VolcanoAutoStart saved = new VolcanoAutoStart(null);
        JSONObject json = (JSONObject) new JSONParser().parse(saved.exportConfig().toJSONString());
        assertEquals(false, json.get("driving"));
        assertNull(json.get("conduitVent"));

        // an eruption the bridge was driving stays marked until the first step, which lets go unless its conduit still erupts
        json.put("driving", true);
        json.put("conduitVent", "main");
        VolcanoAutoStart loaded = new VolcanoAutoStart(null);
        loaded.importConfig(json);
        assertEquals(true, loaded.exportConfig().get("driving"));
        assertEquals("main", loaded.exportConfig().get("conduitVent"));
        assertFalse(loaded.isDriving(), "not before the step has seen the conduit erupt");
        assertFalse(loaded.erupting(), "a bridge without a volcano follows no conduit");
    }

    // lives here, not in core: core must not know the plugin's enums
    @Test
    void styleNamesMatchThePluginEnums() {
        for (EruptionClassifier.Style style : EruptionClassifier.Style.values()) {
            assertNotNull(VolcanoEruptStyle.valueOf(style.name()));
        }
        for (EruptionClassifier.Cause cause : EruptionClassifier.Cause.values()) {
            assertNotNull(VolcanoEruptCauseType.valueOf(cause.name()));
        }
        for (EruptionDriver.Alert alert : EruptionDriver.Alert.values()) {
            assertNotNull(VolcanoVentStatus.valueOf(alert.name()));
        }
    }
}
