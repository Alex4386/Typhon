package me.alex4386.typhon.core.plumbing;

import java.util.Locale;

/**
 * Where on a plate a volcano's mantle source melts. It sets how much of the source melts (F), the
 * source's oxygen fugacity and its chlorine: the inputs of {@link MantleMelting}. Each number is a
 * literature value cited from memory: verify.
 *
 * @param meltFraction mean degree of melting F of the aggregated primary melt
 * @param fo2Dfmq oxygen fugacity of the source (log units relative to FMQ)
 * @param clPpm Cl of the source (ppm); it is incompatible, so the primary melt has clPpm / F
 */
public enum TectonicSetting {
    /**
     * Subduction under a continent or an island arc. F about 0.2 (Kelley et al. 2010, J. Petrol. 51:1711,
     * Mariana). Source fO2 as MORB's: V/Sc shows arc sources about as oxidised as MORB sources (Lee et al.
     * 2005, 2012); erupted arc basalts at FMQ +1 to +2 (Kelley & Cottrell 2009) got there in the crust.
     * Cl: slab fluids give arc primary melts about 0.1 wt% (Wallace 2005, JVGR 140:217), so 200 ppm at F = 0.2.
     */
    ARC(0.20, 0.1, 200),
    /** Continental rift: small-degree alkali basalt, F about 0.05 (verify). MORB-like source, primitive-mantle Cl. */
    RIFT(0.05, 0.1, 17),
    /**
     * Mantle plume: hot, high-degree melting, F about 0.28 for Hawaiian primary magmas (Herzberg &amp;
     * Gazel 2009, Nature 458:619; verify). Ocean-island sources slightly oxidised, FMQ +0.5 (verify).
     */
    HOTSPOT(0.28, 0.5, 17),
    /**
     * Old, thick continental lithosphere: very small-degree melts at depth (kimberlite, F below 0.01,
     * verify). Its deep mantle is reduced, FMQ −2 (Frost &amp; McCammon 2008, Annu. Rev. Earth Planet. Sci.; verify).
     */
    CRATON(0.01, -2.0, 17),
    /**
     * Mid-ocean ridge: F about 0.1 (Klein &amp; Langmuir 1987, JGR 92:8089: 0.08–0.2). Source fO2 FMQ +0.1
     * (Cottrell &amp; Kelley 2011, EPSL 305:270). Cl of the primitive mantle, 17 ppm (McDonough &amp; Sun 1995).
     */
    OCEAN(0.10, 0.1, 17);

    public final double meltFraction, fo2Dfmq, clPpm;

    TectonicSetting(double meltFraction, double fo2Dfmq, double clPpm) {
        this.meltFraction = meltFraction;
        this.fo2Dfmq = fo2Dfmq;
        this.clPpm = clPpm;
    }

    /**
     * Where nothing says otherwise and the world tells nothing: the mid-ocean ridge, which makes about
     * three quarters of the Earth's magma (Crisp 1984, JVGR 20:177).
     */
    public static final TectonicSetting FALLBACK = OCEAN;

    /** The setting a {@code deep.province} value names (auto, then the settings in this order), or null for auto. */
    public static TectonicSetting ofChoice(double value) {
        int i = (int) value - 1;
        return i >= 0 && i < values().length ? values()[i] : null;
    }

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }
}
