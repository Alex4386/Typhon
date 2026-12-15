package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.gas.GasHazard;

/**
 * What a player breathes in ash and volcanic gas, and what a respirator takes out of it (products plan P9,
 * decision D30). Ash does no damage: above the WHO's daily PM10 guideline, or above the hourly level at which
 * Montserrat's ash alerts ask everyone to wear a mask, it irritates. Gas keeps its
 * {@link GasHazard} levels, on what gets through the mask. Pure: the hosts keep a {@link Dose} per player and
 * the wear on the item.
 *
 * <p>Respirators:
 * <ul>
 * <li>A dust mask is a filtering facepiece (an N95): assigned protection factor 10 (29 CFR 1910.134, Table 1:
 * half masks, filtering facepieces included). Particles only. It is used up when it has collected the 200 mg
 * of the NIOSH loading test (42 CFR 84.174) — the mass a certified filter takes while it still filters.
 * <li>A gas mask is a full facepiece, protection factor 50 (the same table), with a combined filter: an acid-gas
 * and inorganic-gas cartridge (EN 14387 types E and B, class 1) and a particle stage. The cartridge is spent
 * when it has taken the dose of its class-1 breakthrough test: 1000 ppm for 20 min of SO2, 40 min of H2S; HCl and
 * HF as SO2 (type E's "acid gases", flagged). A spent cartridge lets the gas through; the particle stage still
 * holds.
 * </ul>
 * Both are worn at the standards' test breathing rate, 30 L/min (EN 14387), so the test doses are the wearer's.
 * CO2 is not filtered: no air-purifying respirator helps against too little oxygen.
 */
public final class Breathing {
    private Breathing() {}

    /** What a player wears over their face. */
    public enum Respirator {
        NONE(1, 1),
        DUST_MASK(10, 1),
        GAS_MASK(50, 50);

        /** Factors the concentration of particles and of filtered gas is cut by while the filter holds. */
        public final double particleFactor, gasFactor;

        Respirator(double particleFactor, double gasFactor) {
            this.particleFactor = particleFactor;
            this.gasFactor = gasFactor;
        }
    }

    /** WHO 2021 air quality guideline for PM10, 24-hour mean (kg/m³): 45 µg/m³ (section 3.3.2). */
    public static final double WHO_PM10_24H = 45e-9;
    /** The guideline's averaging time (s): a day. */
    public static final double AVERAGING_S = 86_400;
    /**
     * Hourly PM10 (kg/m³) above which Montserrat's ash alert says masks should be worn: 100 µg/m³, the top of
     * "raised" (51–100, masks at hand for those with past effects) and the start of "very high" (101–300) and
     * "alert" (over 300). Horwell &amp; Baxter 2006, Bull. Volcanol. 69, Table 5, after Searl et al. 2002 (read).
     * The levels come from the UK 24-hour PM10 standard of 50 µg/m³ and the US crystalline-silica limit; the
     * authors say the studies do not yet support ash-specific limits. Used on what the player breathes in, so a
     * mask that cuts it below the level keeps them clear, as the alert intends.
     */
    public static final double MASKS_PM10_1H = 100e-9;
    /** The alert levels' averaging time (s): an hour. */
    public static final double HOUR_S = 3600;
    /** Breathing rate the filters are rated at (m³/s): EN 14387's test flow, 30 L/min. */
    public static final double BREATHING_M3_PER_S = 30e-3 / 60;
    /** Particle mass a dust mask takes (kg): the 200 mg of 42 CFR 84.174's loading test. */
    public static final double DUST_MASK_CAPACITY_KG = 200e-6;
    /** Share of the particles reaching a dust mask's filter that it holds: N95, at least 95 % (42 CFR 84.174). */
    public static final double DUST_MASK_EFFICIENCY = 0.95;
    /** EN 14387 class-1 test: concentration (ppm) and breakthrough times (s) of SO2 (type E) and H2S (type B). */
    public static final double FILTER_TEST_PPM = 1000, SO2_BREAKTHROUGH_S = 20 * 60, H2S_BREAKTHROUGH_S = 40 * 60;
    /** HCl and HF: not test gases of EN 14387; taken as SO2, type E's other acid gases (flagged). */
    public static final double ACID_BREAKTHROUGH_S = SO2_BREAKTHROUGH_S;

    /**
     * Durability points of the items, a display resolution of their wear (flagged presentation): one per mg a dust
     * mask holds, one per thousandth of a cartridge.
     */
    public static final int DUST_MASK_DAMAGE = 200, GAS_MASK_DAMAGE = 1000;
    /** Item data the hosts and the datapack share: the custom-data compound (Paper's persistent data) and its keys. */
    public static final String ITEM_DATA = "PublicBukkitValues", ITEM_KIND = "typhon:respirator", ITEM_WEAR = "typhon:wear";
    /** {@link #ITEM_KIND} values. */
    public static final String KIND_DUST_MASK = "dust_mask", KIND_GAS_MASK = "gas_mask";

    /** The respirator of an item's {@link #ITEM_KIND} value, or {@link Respirator#NONE}. */
    public static Respirator respirator(String kind) {
        if (KIND_DUST_MASK.equals(kind)) return Respirator.DUST_MASK;
        if (KIND_GAS_MASK.equals(kind)) return Respirator.GAS_MASK;
        return Respirator.NONE;
    }

    /** One player's running dose: the 24-hour and the 1-hour mean of the PM10 they breathed in. Kept by the host. */
    public static final class Dose {
        /** Exponential running mean over {@link #AVERAGING_S} of the inhaled PM10 (kg/m³). */
        public double pm10Mean;
        /** Exponential running mean over {@link #HOUR_S} of the inhaled PM10 (kg/m³). */
        public double pm10HourMean;
        double lastClockS = Double.NaN;
    }

    /**
     * What a stretch of breathing did. {@code irritated}: the day's running mean of inhaled PM10 is above the WHO
     * guideline, or the hour's above {@link #MASKS_PM10_1H}. {@code gasLevel}: the {@link GasHazard} level of the gas that got through. {@code dustWear},
     * {@code filterWear}: the share of the dust mask's or the gas cartridge's life used in it (add it to the item's).
     */
    public record Result(boolean irritated, int gasLevel, double dustWear, double filterWear) {}

    /**
     * Breathing from the dose's last call to {@code clockS} (the world's physical clock) in this air: the ash of
     * the chunk ({@code air}) and the gas of the column ({@code ppm}: CO2, SO2, H2S), through {@code respirator}
     * whose gas cartridge is {@code spent} or not. HCl and HF are not in the gas field yet.
     */
    public static Result breathe(Dose dose, double clockS, FieldView.Air air, float[] ppm, Respirator respirator, boolean spent) {
        double dt = dose.lastClockS == dose.lastClockS ? Math.max(0, clockS - dose.lastClockS) : 0;
        dose.lastClockS = clockS;
        double particleFactor = respirator.particleFactor;
        double inhaled = air.pm10KgPerM3() / particleFactor;
        dose.pm10Mean += (inhaled - dose.pm10Mean) * (1 - Math.exp(-dt / AVERAGING_S));
        dose.pm10HourMean += (inhaled - dose.pm10HourMean) * (1 - Math.exp(-dt / HOUR_S));
        double gasFactor = spent ? 1 : respirator.gasFactor;
        int level = GasHazard.level(ppm[0], ppm[1] / gasFactor, ppm[2] / gasFactor);
        double dustWear = respirator == Respirator.DUST_MASK ? dustWear(air.inhalableKgPerM3(), dt) : 0;
        double filterWear = respirator == Respirator.GAS_MASK && !spent ? filterWear(ppm[1], ppm[2], 0, 0, dt) : 0;
        boolean irritated = dose.pm10Mean > WHO_PM10_24H || dose.pm10HourMean > MASKS_PM10_1H;
        return new Result(irritated, level, dustWear, filterWear);
    }

    /**
     * Share of a dust mask's life used by dt seconds in inhalable ash of this concentration (kg/m³): the mass its filter
     * holds over its capacity. Only the inhalable part is drawn in ({@code AshAir#inhalableShare}).
     */
    public static double dustWear(double ashKgPerM3, double dtS) {
        return Math.max(0, ashKgPerM3) * BREATHING_M3_PER_S * dtS * DUST_MASK_EFFICIENCY / DUST_MASK_CAPACITY_KG;
    }

    /** Share of a class-1 gas cartridge's life used by dt seconds in these concentrations (ppm): each gas's dose over its test dose. */
    public static double filterWear(double so2Ppm, double h2sPpm, double hclPpm, double hfPpm, double dtS) {
        return dtS / FILTER_TEST_PPM * (Math.max(0, so2Ppm) / SO2_BREAKTHROUGH_S + Math.max(0, h2sPpm) / H2S_BREAKTHROUGH_S
                + (Math.max(0, hclPpm) + Math.max(0, hfPpm)) / ACID_BREAKTHROUGH_S);
    }
}
