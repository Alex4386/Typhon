package me.alex4386.plugin.typhon.volcano.lavaflow;

import org.json.simple.JSONObject;

/** The manual inputs of a vent's lava. The physics reads them; nothing here is a timer. */
public class VolcanoLavaFlowSettings {
    /** Whether the vent is supplying lava. */
    public boolean flowing = false;

    /** SiO2 of the lava as a fraction (0.45 = 45 wt%): viscosity, yield strength, and the rock it freezes to. */
    public double silicateLevel = 0.63;
    public double gasContent = 0.4;

    /** Effusion rate of a manual eruption (m³/s); 0 or less takes the typical rate of the eruption style. */
    public double supplyM3PerS = -1;

    public boolean allowPickUp = false;
    public boolean usePouredLava = true;

    /** Reads old files too: their "flowed" and "delay" (lifetime of a lava block in ticks) are ignored. */
    public void importConfig(JSONObject configData) {
        this.flowing = (boolean) configData.getOrDefault("flowing", false);

        this.silicateLevel = ((Number) configData.getOrDefault("silicateLevel", 0.63)).doubleValue();
        this.gasContent = ((Number) configData.getOrDefault("gasContent", 0.4)).doubleValue();
        this.supplyM3PerS = ((Number) configData.getOrDefault("supplyM3PerS", -1.0)).doubleValue();

        this.allowPickUp = (boolean) configData.getOrDefault("allowPickUp", false);
        this.usePouredLava = (boolean) configData.getOrDefault("usePouredLava", true);
    }

    @SuppressWarnings("unchecked")
    public JSONObject exportConfig() {
        JSONObject configData = new JSONObject();

        configData.put("flowing", this.flowing);

        configData.put("silicateLevel", this.silicateLevel);
        configData.put("gasContent", this.gasContent);
        configData.put("supplyM3PerS", this.supplyM3PerS);

        configData.put("allowPickUp", this.allowPickUp);
        configData.put("usePouredLava", this.usePouredLava);

        return configData;
    }
}
