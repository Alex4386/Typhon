package me.alex4386.plugin.typhon.volcano.vent;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptCauseType;
import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptStyle;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.MagmaSystemConfig;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.junit.jupiter.api.Test;

class VolcanoAutoStartTest {
    @Test
    void autostartFileFromBeforeTheMagmaSystemStillLoads() throws Exception {
        JSONObject old = (JSONObject) new JSONParser().parse("{\"canAutoStart\":true,\"pourLavaStart\":true,"
                + "\"createSubVent\":true,\"eruptionTimer\":36000,\"statusCheckInterval\":72000,\"probability\":"
                + "{\"dormant\":{\"increase\":0.05,\"decrease\":0.001}}}");
        VolcanoAutoStart autoStart = new VolcanoAutoStart(null);
        autoStart.importConfig(old);
        assertTrue(autoStart.canAutoStart);
        assertFalse(autoStart.exportConfig().containsKey("magma"), "magma is derived from the vent on first use");

        autoStart.importConfig(new JSONObject());
        assertFalse(autoStart.canAutoStart);
    }

    @Test
    void everyTunableIsAConfigNode() {
        for (String key : new String[] {"autostart:enable", "magma:supplyRateM3PerS", "magma:supplySilicaWt",
                "magma:supplyTemperatureC", "magma:supplyWaterWt", "magma:wallStrengthPa", "magma:conduitRadiusM",
                "scale:metresPerBlock", "scale:secondsPerTick", "scale:cubicMetresPerBlock", "erupt:style"}) {
            assertNotNull(VolcanoVentConfigNodeManager.getInfo(key), key);
        }
    }

    @Test
    void magmaSystemSurvivesSaveAndLoad() throws Exception {
        VolcanoAutoStart saved = new VolcanoAutoStart(null);
        saved.canAutoStart = true;
        saved.reset(MagmaSystemConfig.forMagma(66, 4, 0.02));
        saved.config.chamberVolumeM3 = 5e9;
        saved.system.overpressurePa = 1.2e7;
        saved.system.erupting = true;
        saved.activeVent = "fiss_1";

        // through text, as on disk: numbers come back as Long or Double
        JSONObject json = (JSONObject) new JSONParser().parse(saved.exportConfig().toJSONString());
        VolcanoAutoStart loaded = new VolcanoAutoStart(null);
        loaded.importConfig(json);

        assertTrue(loaded.canAutoStart);
        assertEquals(saved.config.supply, loaded.config.supply);
        assertEquals(0.02, loaded.config.supplyRateM3PerS);
        assertEquals(5e9, loaded.config.chamberVolumeM3);
        assertEquals(saved.config.conduitRadiusM, loaded.config.conduitRadiusM);
        assertEquals(saved.system.magma, loaded.system.magma);
        assertEquals(1.2e7, loaded.system.overpressurePa);
        assertEquals(saved.system.wallStrengthPa, loaded.system.wallStrengthPa);
        assertTrue(loaded.system.erupting);
        assertEquals("fiss_1", loaded.activeVent);
        assertEquals(json, loaded.exportConfig());
    }

    @Test
    void anEruptionStoppedByHandIsNotResumedAfterARestart() throws Exception {
        VolcanoAutoStart saved = new VolcanoAutoStart(null);
        saved.reset(MagmaSystemConfig.forMagma(50, 2, 0.01));
        saved.system.erupting = true; // the chamber still drains, but the bridge has let go of the vent
        JSONObject json = (JSONObject) new JSONParser().parse(saved.exportConfig().toJSONString());
        assertEquals(false, ((JSONObject) json.get("state")).get("driving"));

        // only an eruption the bridge was driving is picked up again, and stays so until the first step
        ((JSONObject) json.get("state")).put("driving", true);
        VolcanoAutoStart loaded = new VolcanoAutoStart(null);
        loaded.importConfig(json);
        assertEquals(true, ((JSONObject) loaded.exportConfig().get("state")).get("driving"));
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
    }
}
