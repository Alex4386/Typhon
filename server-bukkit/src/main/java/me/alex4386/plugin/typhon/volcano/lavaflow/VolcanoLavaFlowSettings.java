package me.alex4386.plugin.typhon.volcano.lavaflow;

import me.alex4386.plugin.typhon.TyphonUtils;
import org.json.simple.JSONObject;

/** The manual inputs of a vent's lava. The physics reads them; nothing here is a timer. */
public class VolcanoLavaFlowSettings {
    /** Whether the vent is supplying lava. */
    public boolean flowing = false;

    /**
     * SiO2 of the lava as a fraction (0.45 = 45 wt%): viscosity, yield strength, and the rock it freezes to.
     * A new volcano's is its magma system's ({@link #follow}); this is only what a vent has before it is told.
     */
    public double silicateLevel = 0.63;
    public double gasContent = 0.4;

    /** Effusion rate of a manual eruption (m³/s); 0 or less takes the typical rate of the eruption style. */
    public double supplyM3PerS = -1;

    public boolean allowPickUp = false;
    public boolean usePouredLava = true;

    /** The lava is the melt of the volcano's magma system, until the composition is set by hand. */
    public void follow(me.alex4386.typhon.core.physics.Magma melt) {
        this.silicateLevel = melt.silicaWt() / 100;
    }

    /** Every key is required: a section without one is not of this version. */
    public void importConfig(JSONObject configData) {
        this.flowing = (boolean) TyphonUtils.need(configData, "flowing");

        this.silicateLevel = ((Number) TyphonUtils.need(configData, "silicateLevel")).doubleValue();
        this.gasContent = ((Number) TyphonUtils.need(configData, "gasContent")).doubleValue();
        this.supplyM3PerS = ((Number) TyphonUtils.need(configData, "supplyM3PerS")).doubleValue();

        this.allowPickUp = (boolean) TyphonUtils.need(configData, "allowPickUp");
        this.usePouredLava = (boolean) TyphonUtils.need(configData, "usePouredLava");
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
