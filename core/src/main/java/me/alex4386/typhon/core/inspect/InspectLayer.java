package me.alex4386.typhon.core.inspect;

import me.alex4386.typhon.core.gas.GasHazard;

/**
 * What the inspect display shows of the sampled block. Each layer has one primary value: what pins
 * record, what the boss bar measures and what the overlay draws.
 */
public enum InspectLayer {
    /** The volcano whose ground it is, temperature, water table and the worst gas; the bar is its chamber pressure. */
    OVERVIEW,
    HEAT,
    WATER,
    GAS,
    LAVA,
    MAGMA,
    /** The volcano's stress field: load over strength, the plane, slip and damage. */
    STRESS,
    /** The ground's displacement, what of it is written to blocks and owed, trace steps, cracks and ridges. */
    GROUND,
    /** The plants of the column (vegetation succession): the stage shown and the model's, cover, age, survivors, tree line, what holds it. */
    PLANTS,
    /** The air at the block: wind, the jet at the tropopause, temperature, pressure, rain. */
    WIND,
    /** Fallen tephra at the column: thickness, load, wet share, fluoride, and the load on a roof there. */
    ASH,
    /** The last lahar over the column: its thickness, speed, concentration and class, and whether it still passes. */
    LAHAR,
    /** The snow and ice of the column: thickness, Shreve's head at its bed, and the vault nearest it. */
    ICE,
    /** The flank's stability at the column: the lowest factor of safety of the trial surfaces through it, and that mass's volume. */
    FLANK,
    /** Ash in the air near the ground. */
    AIRBORNE_ASH;

    private static final InspectLayer[] VALUES = values();

    /** The layer of that name (any case), or null. */
    public static InspectLayer of(String name) {
        for (InspectLayer layer : VALUES) if (layer.name().equalsIgnoreCase(name)) return layer;
        return null;
    }

    /** The layer of an ordinal, or null if there is none. */
    public static InspectLayer of(int ordinal) {
        return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : null;
    }

    /** The layer {@code step} places further in the cycle (negative: back). */
    public InspectLayer cycle(int step) {
        return VALUES[Math.floorMod(ordinal() + step, VALUES.length)];
    }

    public String lower() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    /** Unit of {@link #value}. */
    public String unit() {
        return switch (this) {
            case OVERVIEW, HEAT -> "C";
            case WATER -> "m";
            case GAS -> "of limit";
            case LAVA -> "m";
            case MAGMA -> "magma";
            case STRESS -> "of strength";
            case WIND -> "m/s";
            case ASH -> "m";
            case AIRBORNE_ASH -> "ug/m3";
            case GROUND -> "m";
            case PLANTS -> "stage";
            case LAHAR, ICE -> "m";
            case FLANK -> "F";
        };
    }

    /**
     * The layer's primary value at a sample: temperature (°C) for the overview and heat; depth of
     * the water table (m); the worst gas as a share of its damage limit; lava thickness (m); the
     * magma fraction of the cell; the rock's load over its strength; the wind speed (m/s); the
     * ground's displacement up (m); the plants' stage shown (0 bare, 1 moss to 4 trees; NaN where nothing was killed); the
     * last lahar's peak thickness (m); the snow and ice's thickness (m); the lowest factor of safety through the column.
     */
    public double value(InspectSample s) {
        return switch (this) {
            case OVERVIEW, HEAT -> s.f.temperatureC;
            case WATER -> s.f.tableDepthM;
            case GAS -> worstGas(s.f.co2Ppm, s.f.so2Ppm, s.f.h2sPpm);
            case LAVA -> s.f.lavaThicknessM;
            case MAGMA -> s.f.magmaFraction;
            case STRESS -> s.stressRatio;
            case WIND -> s.windMPerS;
            case ASH -> s.ashM;
            case AIRBORNE_ASH -> s.airborneAshKgPerM3 * 1e9;
            case GROUND -> s.f.upM;
            case PLANTS -> s.plantShown + 1;
            case LAHAR -> s.laharDepthM;
            case ICE -> s.iceM;
            case FLANK -> s.flankF;
        };
    }

    /** The highest share of its damage limit any gas reaches. */
    public static double worstGas(double co2Ppm, double so2Ppm, double h2sPpm) {
        return Math.max(co2Ppm / GasHazard.CO2_DAMAGE_PPM, Math.max(so2Ppm / GasHazard.SO2_DAMAGE_PPM, h2sPpm / GasHazard.H2S_DAMAGE_PPM));
    }

    /** A primary value as a byte for the overlay: 0 is nothing to show. */
    public int quantise(double value) {
        if (!(value == value)) return 0;
        return switch (this) {
            case OVERVIEW, HEAT -> me.alex4386.typhon.core.visual.VisualProtocol.temperatureByte(value);
            case WATER -> (int) Math.clamp(Math.round(255 - value * 4), 0, 255); // shallow water bright, 64 m and deeper dark
            case GAS, MAGMA, STRESS -> me.alex4386.typhon.core.visual.VisualProtocol.fractionByte(value);
            case LAVA -> (int) Math.clamp(Math.round(value * 16), 0, 255);
            case WIND -> (int) Math.clamp(Math.round(value * 4), 0, 255); // a quarter m/s per step, 64 m/s and more bright
            case ASH -> (int) Math.clamp(Math.round(value * 1000), 0, 255); // a millimetre per step, 25.5 cm and more bright
            case AIRBORNE_ASH -> (int) Math.clamp(Math.round(Math.log10(1 + Math.max(0, value)) * 42), 0, 255); // log: 1e6 ug/m3 bright
            case GROUND -> (int) Math.clamp(Math.round(Math.log10(1 + Math.abs(value) * 100) * 85), 0, 255); // log of the size: 10 m bright
            case PLANTS -> (int) Math.clamp(Math.round(value * 63), 0, 255); // bare 0, trees bright
            case LAHAR -> (int) Math.clamp(Math.round(value * 32), 0, 255); // 3 cm a step, 8 m and deeper bright
            case ICE -> (int) Math.clamp(Math.round(Math.log10(1 + Math.max(0, value)) * 85), 0, 255); // log: 1 km bright
            case FLANK -> me.alex4386.typhon.core.visual.VisualProtocol.fractionByte(fraction(value)); // F 1 and below bright, F 10 dim
        };
    }

    /** Where a primary value lies on the layer's colour ramp, 0 to 1. */
    public double fraction(double value) {
        if (!(value == value)) return 0;
        return switch (this) {
            case OVERVIEW, HEAT -> Math.clamp(value / 1200, 0, 1);
            case WATER -> Math.clamp(1 - value / 64, 0, 1);
            case GAS, MAGMA, STRESS -> Math.clamp(value, 0, 1);
            case LAVA -> Math.clamp(value / 8, 0, 1);
            case WIND -> Math.clamp(value / 50, 0, 1);
            case ASH -> Math.clamp(value / 0.5, 0, 1);
            case AIRBORNE_ASH -> Math.clamp(Math.log10(1 + Math.max(0, value)) / 6, 0, 1);
            case GROUND -> Math.clamp(Math.log10(1 + Math.abs(value) * 100) / 3, 0, 1);
            case PLANTS -> Math.clamp(value / 4, 0, 1);
            case LAHAR -> Math.clamp(value / 5, 0, 1);
            case ICE -> Math.clamp(Math.log10(1 + Math.max(0, value)) / 3, 0, 1);
            case FLANK -> value > 0 ? Math.clamp(1 / value, 0, 1) : 1; // 1/F: failing ground full, twice as safe half
        };
    }
}
