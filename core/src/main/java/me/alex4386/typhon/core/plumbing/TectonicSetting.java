package me.alex4386.typhon.core.plumbing;

import java.util.Locale;

/**
 * Where on a plate a volcano's mantle source melts. It sets how much of the source melts (F), the
 * source's oxygen fugacity and its chlorine and fluorine: the inputs of {@link MantleMelting}. Each number is a
 * literature value cited from memory: verify.
 *
 * @param meltFraction mean degree of melting F of the aggregated primary melt
 * @param fo2Dfmq oxygen fugacity of the source (log units relative to FMQ)
 * @param clPpm Cl of the source (ppm); it is incompatible, so the primary melt has clPpm / F
 * @param fPpm F of the source (ppm); incompatible as Cl (its D is of the order of Nd's, about 0.01:
 *     taken as 0, flagged), so the primary melt has fPpm / F
 */
public enum TectonicSetting {
    /**
     * Subduction under a continent or an island arc. F about 0.2 (Kelley et al. 2010, J. Petrol. 51:1711,
     * Mariana). Source fO2 as MORB's: V/Sc shows arc sources about as oxidised as MORB sources (Lee et al.
     * 2005, 2012); erupted arc basalts at FMQ +1 to +2 (Kelley & Cottrell 2009) got there in the crust.
     * Cl: slab fluids give arc primary melts about 0.1 wt% (Wallace 2005, JVGR 140:217), so 200 ppm at F = 0.2.
     * F: arc melt inclusions carry about 0.05 wt% (Straub &amp; Layne 2003, GCA 67:4179; verify), so 100 ppm at F = 0.2.
     */
    ARC(0.20, 0.1, 200, 100),
    /** Continental rift: small-degree alkali basalt, F about 0.05 (verify). MORB-like source, primitive-mantle Cl and F. */
    RIFT(0.05, 0.1, 17, 25),
    /**
     * Mantle plume: hot, high-degree melting, F about 0.28 for Hawaiian primary magmas (Herzberg &amp;
     * Gazel 2009, Nature 458:619; verify). Ocean-island sources slightly oxidised, FMQ +0.5 (verify).
     */
    HOTSPOT(0.28, 0.5, 17, 25),
    /**
     * Old, thick continental lithosphere: very small-degree melts at depth (kimberlite, F below 0.01,
     * verify). Its deep mantle is reduced, FMQ −2 (Frost &amp; McCammon 2008, Annu. Rev. Earth Planet. Sci.; verify).
     */
    CRATON(0.01, -2.0, 17, 25),
    /**
     * Mid-ocean ridge: F about 0.1 (Klein &amp; Langmuir 1987, JGR 92:8089: 0.08–0.2). Source fO2 FMQ +0.1
     * (Cottrell &amp; Kelley 2011, EPSL 305:270). Cl and F of the primitive mantle, 17 and 25 ppm (McDonough
     * &amp; Sun 1995); 25 / 0.1 gives the 250 ppm inside the 100–300 ppm of MORB glass (Saal et al. 2002).
     */
    OCEAN(0.10, 0.1, 17, 25);

    public final double meltFraction, fo2Dfmq, clPpm, fPpm;

    TectonicSetting(double meltFraction, double fo2Dfmq, double clPpm, double fPpm) {
        this.meltFraction = meltFraction;
        this.fo2Dfmq = fo2Dfmq;
        this.clPpm = clPpm;
        this.fPpm = fPpm;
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
