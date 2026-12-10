package me.alex4386.typhon.core.geo;

import me.alex4386.typhon.core.field.WaterSaturation;
import me.alex4386.typhon.core.gas.GasHazard;

/**
 * What the ground's temperature and the gas over it do to what lives or lies there: pure functions
 * of the field values, asked by the hosts' listeners and by {@link Geothermal}. The limits are
 * biological or gameplay values (listed with the other chosen constants of the design); none of
 * them decides anything about the volcano.
 */
public final class EffectRules {
    private EffectRules() {}

    /** Soil above this kills roots (°C): proteins denature. */
    public static final double PLANT_C = 60;
    /** Wood lights (°C). */
    public static final double WOOD_C = 300;
    /** Ground that burns what stands on it (°C). */
    public static final double BURN_C = 120;
    /** Mobs do not spawn on ground above this (°C). */
    public static final double SPAWN_C = 50;
    /** Food cooks above this (°C); the dose is the excess over it times the time. */
    public static final double COOK_C = 70;
    /** Fire ticks per kelvin above {@link #BURN_C}, and the most one look gives: five seconds of fire at 170 °C and beyond. */
    public static final double FIRE_TICKS_PER_K = 2;
    public static final int MAX_FIRE_TICKS = 100;
    /** Blocks above and below the surface of a column within which its ground temperature is what an entity feels. */
    public static final int GROUND_REACH_UP = 3, GROUND_REACH_DOWN = 1;
    /** Blocks above the ground within which the gas layer is breathed. */
    public static final int GAS_REACH_UP = 8;
    /** Felt amplitude from which an earthquake shakes a player ({@code SeismicEvent.feltAt}); the shake grows with its logarithm. */
    public static final double FELT_AMPLITUDE = 10;

    private static boolean known(double celsius) {
        return celsius == celsius;
    }

    /** Whether water boils at a temperature at an elevation (m above the datum): the saturation temperature of the air pressure there. */
    public static boolean boils(double celsius, double elevationM) {
        return known(celsius) && celsius >= WaterSaturation.saturationTemperatureC(WaterSaturation.atmosphericPressurePa(elevationM));
    }

    /** Whether snow and ice melt on ground of this temperature, and none forms. */
    public static boolean melts(double groundC) {
        return known(groundC) && groundC > 0;
    }

    /** Whether plants live in soil of this temperature under air of this gas level ({@code GasHazard}). */
    public static boolean plantsTolerate(double soilC, int gasLevel) {
        return !(known(soilC) && soilC > PLANT_C) && gasLevel < GasHazard.NAUSEA;
    }

    /** {@link #plantsTolerate(double, int)} from the sulfur dioxide itself (ppm): plants give up where it starts to irritate people. */
    public static boolean plantsTolerate(double soilC, double so2Ppm) {
        return !(known(soilC) && soilC > PLANT_C) && so2Ppm < GasHazard.SO2_NAUSEA_PPM;
    }

    public static boolean woodBurns(double celsius) {
        return known(celsius) && celsius >= WOOD_C;
    }

    /** Fire ticks for an entity on ground of this temperature: none up to {@link #BURN_C}, then in proportion to the excess. */
    public static int fireTicks(double groundC) {
        if (!known(groundC) || groundC <= BURN_C) return 0;
        return (int) Math.min(MAX_FIRE_TICKS, Math.ceil((groundC - BURN_C) * FIRE_TICKS_PER_K));
    }

    /** Whether a mob may spawn on ground of this temperature under air of this gas level. */
    public static boolean spawnAllowed(double groundC, int gasLevel) {
        return !(known(groundC) && groundC > SPAWN_C) && gasLevel < GasHazard.NAUSEA;
    }

    /** Heat dose (K·s) an item takes in {@code seconds} of game time on ground of this temperature; cooked at {@code effects.cookDose}. */
    public static double cookDose(double groundC, double seconds) {
        return known(groundC) && groundC > COOK_C ? (groundC - COOK_C) * seconds : 0;
    }

    /** Stages copper weathers when the acid dose of its ground goes from one value to another (ppm·s), at one stage per {@code copperDose}. */
    public static int copperStages(double doseBefore, double doseAfter, double copperDose) {
        if (!(copperDose > 0)) return 0;
        return (int) Math.max(0, Math.floor(doseAfter / copperDose) - Math.floor(doseBefore / copperDose));
    }

    /** Whether an entity this many blocks above the surface of its column (negative: below) feels the column's ground temperature. */
    public static boolean onGround(int blocksAboveSurface) {
        return blocksAboveSurface >= -GROUND_REACH_DOWN && blocksAboveSurface <= GROUND_REACH_UP;
    }

    /** Whether an entity this many blocks above the surface breathes the gas layer of its column. */
    public static boolean inGas(int blocksAboveSurface) {
        return blocksAboveSurface >= -GROUND_REACH_DOWN && blocksAboveSurface <= GAS_REACH_UP;
    }

    /** How hard an earthquake of that felt amplitude shakes: 0 below {@link #FELT_AMPLITUDE}, then its logarithm, at most 3. */
    public static double shake(double feltAmplitude) {
        return feltAmplitude < FELT_AMPLITUDE ? 0 : Math.min(3, Math.log10(feltAmplitude));
    }
}
