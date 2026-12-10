package me.alex4386.typhon.core.gas;

/**
 * What a gas concentration does to somebody breathing it, as three levels. The limits are health
 * limits, not physics: the concentration where SO2 and H2S start to irritate, and the concentrations
 * immediately dangerous to life (NIOSH IDLH). Hosts decide the consequence: nausea at
 * {@link #NAUSEA}, damage at {@link #DAMAGE}.
 */
public final class GasHazard {
    private GasHazard() {}

    public static final int NONE = 0, NAUSEA = 1, DAMAGE = 2;
    public static final double SO2_NAUSEA_PPM = 5, SO2_DAMAGE_PPM = 100;
    public static final double H2S_NAUSEA_PPM = 100, H2S_DAMAGE_PPM = 500;
    public static final double CO2_DAMAGE_PPM = 40_000;

    /** The level of air holding these concentrations (ppm by volume). */
    public static int level(double co2Ppm, double so2Ppm, double h2sPpm) {
        if (so2Ppm >= SO2_DAMAGE_PPM || h2sPpm >= H2S_DAMAGE_PPM || co2Ppm >= CO2_DAMAGE_PPM) return DAMAGE;
        if (so2Ppm >= SO2_NAUSEA_PPM || h2sPpm >= H2S_NAUSEA_PPM) return NAUSEA;
        return NONE;
    }

    /** How near the worst of the three is to its damage limit: 1 at the limit. */
    public static double fraction(double co2Ppm, double so2Ppm, double h2sPpm) {
        return Math.max(co2Ppm / CO2_DAMAGE_PPM, Math.max(so2Ppm / SO2_DAMAGE_PPM, h2sPpm / H2S_DAMAGE_PPM));
    }
}
