package me.alex4386.typhon.core.physics;

/**
 * Names an eruption from what it did, the way an observatory would. It only watches: nothing in
 * the physics reads its answer.
 *
 * <p>Lava here is what an observer would call lava: the effused lava and the fountain clots estimated to land hot
 * and coalesce ({@link VentOutput#hotFallKgPerS}); bombs are the rest of what was thrown. A Hawaiian fountain is
 * named by the lava it feeds, though the launcher lands every clot of it.
 */
public final class EruptionClassifier {
    /**
     * Same names as the plugin's {@code VolcanoEruptStyle}. Surtseyan: a jet of water-fragmented magma through standing water
     * into the air (products P15a).
     */
    public enum Style { HAWAIIAN, STROMBOLIAN, VULCANIAN, PELEAN, PLINIAN, LAVA_DOME, SURTSEYAN }

    /** Same names as the plugin's {@code VolcanoEruptCauseType}. */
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
    public double massKg, lavaKg, bombKg, burstKg, ashKg, pdcKg, wetKg;
    /** Of {@link #wetKg}, what the jet carried through standing water into the air (kg), fading the same way. */
    public double surfacedKg;
    /** Highest column within the window (m). */
    public double recentPlumeHeightM;
    /** Whole-eruption totals: fragmented mass (kg), highest column (m), time since onset (s). */
    public double tephraKg, peakPlumeHeightM, durationS;
    private double logViscosityMass;

    public void reset() {
        massKg = lavaKg = bombKg = burstKg = ashKg = pdcKg = wetKg = surfacedKg = 0;
        recentPlumeHeightM = tephraKg = peakPlumeHeightM = durationS = logViscosityMass = 0;
    }

    public void observe(VentOutput vent, double dtS) {
        durationS += dtS;
        double fade = Math.exp(-dtS / windowS);
        massKg *= fade;
        lavaKg *= fade;
        bombKg *= fade;
        burstKg *= fade;
        ashKg *= fade;
        pdcKg *= fade;
        wetKg *= fade;
        surfacedKg *= fade;
        logViscosityMass *= fade;
        recentPlumeHeightM = Math.max(recentPlumeHeightM * fade, vent.plumeHeightM);
        if (vent.massRateKgPerS <= 0) return;
        double hot = vent.hotFallKgPerS(), cold = Math.max(0, vent.bombKgPerS - hot);
        tephraKg += (cold + vent.ashKgPerS + vent.pdcKgPerS) * dtS;
        massKg += vent.massRateKgPerS * dtS;
        lavaKg += (vent.lavaKgPerS + hot) * dtS;
        bombKg += cold * dtS;
        burstKg += vent.burstKgPerS * dtS;
        ashKg += vent.ashKgPerS * dtS;
        pdcKg += vent.pdcKgPerS * dtS;
        wetKg += vent.wetKgPerS * dtS;
        surfacedKg += vent.wetSurfacedKgPerS * dtS;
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
        return style(massKg, lavaKg, bombKg, burstKg, ashKg, pdcKg, surfacedKg, meanViscosityPaS(), recentPlumeHeightM);
    }

    /** The style of an output held steady: what {@link #style()} says after observing nothing else. */
    public static Style style(VentOutput o) {
        double hot = o.hotFallKgPerS();
        return style(o.massRateKgPerS, o.lavaKgPerS + hot, Math.max(0, o.bombKgPerS - hot), o.burstKgPerS, o.ashKgPerS,
                o.pdcKgPerS, o.wetSurfacedKgPerS, o.exitViscosityPaS, o.plumeHeightM);
    }

    /**
     * The naming rule, as a pure function of the product shares, the vent viscosity and the column
     * height: the classifier and the style solver both use it, so they cannot disagree. A dome is named by its stiff lava
     * (the viscosity), not by a product of its own: whether that lava runs off or piles up is the lava field's. Surtseyan first: at least half the
     * mass fragmented by water and carried through standing water into the air ({@code surfaced}), as the cause is named
     * phreatomagmatic at half the mass.
     */
    public static Style style(double mass, double lava, double bomb, double burst, double ash, double pdc, double surfaced,
                              double viscosityPaS, double plumeHeightM) {
        if (!(mass > 0)) return null;
        if (surfaced >= 0.5 * mass) return Style.SURTSEYAN;
        boolean viscous = viscosityPaS >= VISCOUS_MAGMA_PA_S;
        if (ash + pdc >= 0.5 * mass) { // dominated by fine fragments
            if (plumeHeightM >= PLINIAN_COLUMN_HEIGHT_M && ash >= pdc) return Style.PLINIAN;
            if (viscous) return pdc > ash ? Style.PELEAN : Style.VULCANIAN;
            return Style.STROMBOLIAN;
        }
        if (bomb >= lava) return viscous ? Style.VULCANIAN : Style.STROMBOLIAN;
        if (viscous) { // stiff lava piles up or creeps as a thick coulée; the style list calls both a dome
            return pdc >= PELEAN_COLLAPSE_SHARE * (lava + pdc) ? Style.PELEAN : Style.LAVA_DOME;
        }
        boolean bursts = burst >= STROMBOLIAN_BURST_SHARE * mass && burst >= 0.5 * (bomb + ash + pdc);
        return bursts ? Style.STROMBOLIAN : Style.HAWAIIAN;
    }

    /**
     * Whether an output of this viscosity at the vent can be named {@code style} at all, whatever its
     * product shares: the rule above names fluid magma only Hawaiian, Strombolian or Plinian, and viscous
     * magma only Vulcanian, Pelean, a dome or Plinian.
     */
    public static boolean possible(Style style, double viscosityPaS) {
        boolean viscous = viscosityPaS >= VISCOUS_MAGMA_PA_S;
        return switch (style) {
            case HAWAIIAN, STROMBOLIAN -> !viscous;
            case VULCANIAN, PELEAN, LAVA_DOME -> viscous;
            case PLINIAN, SURTSEYAN -> true;
        };
    }

    /**
     * How far inside its style's region an output is, in normalised parameters (0 on a boundary): the
     * smallest relative distance to a threshold the rule above tested on the way to its answer.
     */
    public static double margin(VentOutput o) {
        double mass = o.massRateKgPerS;
        if (!(mass > 0)) return 0;
        double surfaced = Math.abs(o.wetSurfacedKgPerS / mass - 0.5) * 2;
        if (o.wetSurfacedKgPerS >= 0.5 * mass) return surfaced;
        double fine = (o.ashKgPerS + o.pdcKgPerS) / mass, v = Math.log10(Math.max(1e-3, o.exitViscosityPaS)) - Math.log10(VISCOUS_MAGMA_PA_S);
        double margin = Math.min(Math.abs(fine - 0.5) * 2, surfaced);
        if (fine >= 0.5) {
            double column = o.plumeHeightM / PLINIAN_COLUMN_HEIGHT_M - 1;
            boolean plinian = column >= 0 && o.ashKgPerS >= o.pdcKgPerS;
            margin = Math.min(margin, Math.abs(column));
            if (!plinian) margin = Math.min(margin, Math.abs(v) / 4);
            if (plinian || v >= 0) margin = Math.min(margin, Math.abs(o.ashKgPerS - o.pdcKgPerS) / (o.ashKgPerS + o.pdcKgPerS));
            return margin;
        }
        double hot = o.hotFallKgPerS(), bomb = Math.max(0, o.bombKgPerS - hot), solid = o.lavaKgPerS + hot;
        margin = Math.min(margin, Math.abs(bomb - solid) / Math.max(1e-300, bomb + solid));
        margin = Math.min(margin, Math.abs(v) / 4);
        if (bomb >= solid) return margin;
        if (v >= 0) {
            double share = o.pdcKgPerS / Math.max(1e-300, solid + o.pdcKgPerS);
            return Math.min(margin, Math.abs(share - PELEAN_COLLAPSE_SHARE) / PELEAN_COLLAPSE_SHARE);
        }
        return Math.min(margin, Math.abs(o.burstKgPerS / mass - STROMBOLIAN_BURST_SHARE) / STROMBOLIAN_BURST_SHARE);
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
