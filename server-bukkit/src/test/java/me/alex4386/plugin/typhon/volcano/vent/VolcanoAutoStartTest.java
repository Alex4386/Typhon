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
        for (String key : new String[] {"conduit.friction", "conduit.fragmentationPorosity", "clast.density", "unrest.seismicEfficiency",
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
        VolcanoAutoStart.Drive main = new VolcanoAutoStart.Drive("main", saved.driver), flank = new VolcanoAutoStart.Drive("flank-1",
                new EruptionDriver(saved.driver.config));
        main.driving = true;
        main.userBombCount = new int[] {3, 5};
        flank.driving = true;
        saved.drives.put("main", main);
        saved.drives.put("flank-1", flank);

        // through text, as on disk: numbers come back as Long or Double
        JSONObject json = (JSONObject) new JSONParser().parse(saved.exportConfig().toJSONString());
        assertEquals(1, json.size(), "only the eruptions the bridge drives: " + json.keySet());
        VolcanoAutoStart loaded = new VolcanoAutoStart(null);
        loaded.importConfig(json);
        assertEquals(java.util.List.of("main", "flank-1"), new java.util.ArrayList<>(loaded.drives.keySet()), "every driven conduit, in order");
        assertEquals(json, new JSONParser().parse(loaded.exportConfig().toJSONString()));
    }

    @Test
    void anEruptionStoppedByHandIsNotResumedAfterARestart() throws Exception {
        // the bridge has let go of every vent: nothing is picked up again
        VolcanoAutoStart saved = new VolcanoAutoStart(null);
        JSONObject json = (JSONObject) new JSONParser().parse(saved.exportConfig().toJSONString());
        assertTrue(((java.util.List<?>) json.get("drives")).isEmpty());

        // an eruption the bridge was driving stays marked until the first step, which lets go unless its conduit still erupts
        VolcanoAutoStart.Drive d = new VolcanoAutoStart.Drive("main", saved.driver);
        d.driving = true;
        saved.drives.put("main", d);
        json = (JSONObject) new JSONParser().parse(saved.exportConfig().toJSONString());
        VolcanoAutoStart loaded = new VolcanoAutoStart(null);
        loaded.importConfig(json);
        assertEquals(json, loaded.exportConfig(), "still marked as driven");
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
