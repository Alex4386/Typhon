package me.alex4386.plugin.typhon.physics;

/**
 * Names an eruption from what it did, the way an observatory would. It only watches: nothing in
 * the physics reads its answer.
 */
public final class EruptionClassifier {
    /** Same names as {@code volcano.erupt.VolcanoEruptStyle}. */
    public enum Style { HAWAIIAN, STROMBOLIAN, VULCANIAN, PELEAN, PLINIAN, LAVA_DOME }

    /** Same names as {@code volcano.erupt.VolcanoEruptCauseType}. */
    public enum Cause { MAGMATIC, PHREATOMAGMATIC }

    /** A sustained column this high is (Sub-)Plinian (m); the style list has no separate Sub-Plinian. */
    public static final double PLINIAN_COLUMN_HEIGHT_M = 10_000;
    /** Magma stiffer than this at the vent is "viscous" for naming purposes (Pa·s). */
    public static final double VISCOUS_MAGMA_PA_S = 1e4;
    /** Share of a dome lost to collapses above which a dome eruption is Pelean. */
    public static final double PELEAN_COLLAPSE_SHARE = 0.1;
    /** Share of the erupted mass thrown by discrete gas bursts above which fluid activity is Strombolian. */
    public static final double STROMBOLIAN_BURST_SHARE = 0.1;
    /** Bulk density of fresh tephra for the VEI volume (kg/m³). */
    public static final double TEPHRA_BULK_DENSITY_KG_PER_M3 = 1000;

    /**
     * How far back the style looks (physical s). Infinite names the whole eruption by mass; a finite
     * window names the current phase of a long one (a Plinian onset that settles into dome growth).
     */
    public double windowS = Double.POSITIVE_INFINITY;

    /** Erupted mass by product (kg), fading over {@link #windowS}. */
    public double massKg, lavaKg, domeKg, bombKg, burstKg, ashKg, pdcKg, wetKg;
    /** Highest column within the window (m). */
    public double recentPlumeHeightM;
    /** Whole-eruption totals: fragmented mass (kg), highest column (m), time since onset (s). */
    public double tephraKg, peakPlumeHeightM, durationS;
    private double logViscosityMass;

    public void reset() {
        massKg = lavaKg = domeKg = bombKg = burstKg = ashKg = pdcKg = wetKg = 0;
        recentPlumeHeightM = tephraKg = peakPlumeHeightM = durationS = logViscosityMass = 0;
    }

    public void observe(VentOutput vent, double dtS) {
        durationS += dtS;
        double fade = Math.exp(-dtS / windowS);
        massKg *= fade;
        lavaKg *= fade;
        domeKg *= fade;
        bombKg *= fade;
        burstKg *= fade;
        ashKg *= fade;
        pdcKg *= fade;
        wetKg *= fade;
        logViscosityMass *= fade;
        recentPlumeHeightM = Math.max(recentPlumeHeightM * fade, vent.plumeHeightM);
        if (vent.massRateKgPerS <= 0) return;
        tephraKg += (vent.bombKgPerS + vent.ashKgPerS + vent.pdcKgPerS) * dtS;
        massKg += vent.massRateKgPerS * dtS;
        lavaKg += vent.lavaKgPerS * dtS;
        domeKg += vent.domeKgPerS * dtS;
        bombKg += vent.bombKgPerS * dtS;
        burstKg += vent.burstKgPerS * dtS;
        ashKg += vent.ashKgPerS * dtS;
        pdcKg += vent.pdcKgPerS * dtS;
        wetKg += vent.wetKgPerS * dtS;
        peakPlumeHeightM = Math.max(peakPlumeHeightM, vent.plumeHeightM);
        logViscosityMass += Math.log10(vent.exitViscosityPaS) * vent.massRateKgPerS * dtS;
    }

    /** Share of the recently erupted mass that left as fragments. */
    public double tephraFraction() {
        return massKg > 0 ? (bombKg + ashKg + pdcKg) / massKg : 0;
    }

    /** Mass-weighted mean vent viscosity (Pa·s). */
    public double meanViscosityPaS() {
        return massKg > 0 ? Math.pow(10, logViscosityMass / massKg) : 0;
    }

    /** The most fitting style for the recent activity, or null if nothing has erupted. */
    public Style style() {
        if (massKg <= 0) return null;
        boolean viscous = meanViscosityPaS() >= VISCOUS_MAGMA_PA_S;
        if (ashKg + pdcKg >= 0.5 * massKg) { // dominated by fine fragments
            if (recentPlumeHeightM >= PLINIAN_COLUMN_HEIGHT_M && ashKg >= pdcKg) return Style.PLINIAN;
            if (viscous) return pdcKg > ashKg ? Style.PELEAN : Style.VULCANIAN;
            return Style.STROMBOLIAN;
        }
        if (bombKg >= lavaKg + domeKg) return viscous ? Style.VULCANIAN : Style.STROMBOLIAN;
        if (viscous) { // stiff lava piles up or creeps as a thick coulée; the style list calls both a dome
            return pdcKg >= PELEAN_COLLAPSE_SHARE * (lavaKg + domeKg + pdcKg) ? Style.PELEAN : Style.LAVA_DOME;
        }
        boolean bursts = burstKg >= STROMBOLIAN_BURST_SHARE * massKg && burstKg >= 0.5 * (bombKg + ashKg + pdcKg);
        return bursts ? Style.STROMBOLIAN : Style.HAWAIIAN;
    }

    /** Whether external water did most of the fragmenting. */
    public Cause cause() {
        return wetKg >= 0.5 * massKg && massKg > 0 ? Cause.PHREATOMAGMATIC : Cause.MAGMATIC;
    }

    /** Newhall & Self (1982): from bulk tephra volume, raised to the column-height class if that is higher. */
    public int vei() {
        double volume = tephraKg / TEPHRA_BULK_DENSITY_KG_PER_M3;
        int byVolume = volume < 1e4 ? 0 : volume < 1e6 ? 1 : Math.min(8, (int) Math.floor(Math.log10(volume)) - 4);
        double km = peakPlumeHeightM / 1000;
        int byColumn = km < 0.1 ? 0 : km < 1 ? 1 : km < 5 ? 2 : km < 10 ? 3 : km < 25 ? 4 : 5;
        return Math.max(byVolume, byColumn);
    }
}
