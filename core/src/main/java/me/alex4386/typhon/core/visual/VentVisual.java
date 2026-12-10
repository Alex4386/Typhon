package me.alex4386.typhon.core.visual;

import me.alex4386.typhon.core.physics.EruptionClassifier;

import java.util.List;

/**
 * One vent. Lengths are blocks, temperatures °C; a temperature of NaN means the server does not know it.
 * Everything in the lists is positioned relative to ({@link #x}, {@link #y}, {@link #z}).
 *
 * @param x,y,z top of the vent in world coordinates: where plume and fountain start
 * @param craterRadius radius of the vent opening
 * @param style what the eruption looks like so far, or null if unknown or nothing has erupted
 * @param plume the buoyant ash column, or null if there is none
 * @param fountain the lava fountain or jet, or null if there is none
 */
public record VentVisual(String name, double x, double y, double z, float craterRadius, boolean erupting,
        EruptionClassifier.Style style, UnrestVisual unrest, Plume plume, Fountain fountain,
        List<AshPuff> ash, List<PdcFront> pdcs, List<Bomb> bombs, List<LavaCell> lava) {

    public VentVisual {
        ash = List.copyOf(ash);
        pdcs = List.copyOf(pdcs);
        bombs = List.copyOf(bombs);
        lava = List.copyOf(lava);
    }

    /** What an observatory would show: {@code alertLevel} 0 (background) to 3 (eruption imminent). */
    public record UnrestVisual(int alertLevel, float quakesPerDay, float upliftM, float gasFluxKgPerS) {}

    /** The sustained column, as parameters a client grows its own cloud from. */
    public record Plume(float height, float baseRadius, float massRateKgPerS, float temperatureC) {}

    public record Fountain(float height, float massRateKgPerS, float temperatureC) {}

    /** One parcel of the ash cloud: a cube-ish blob {@code size} across, centred on dx,dy,dz. */
    public record AshPuff(float dx, float dy, float dz, float size, float temperatureC) {}

    /** The head of a pyroclastic density current. */
    public record PdcFront(float dx, float dy, float dz, float radius, float temperatureC) {}

    /**
     * A flying clast.
     *
     * @param id stable while the bomb flies, so a client can follow it between messages
     * @param vx,vy,vz velocity in blocks per tick
     */
    public record Bomb(int id, float dx, float dy, float dz, float vx, float vy, float vz, float radius,
            float temperatureC) {}

    /**
     * One column of the lava field. The values are snapped to what the wire carries (9 bytes a cell).
     *
     * @param dx,dy,dz block offset of the cell's floor from the vent, each within ±32767
     * @param thickness lava standing in the cell, 0..15.9375 in sixteenths
     * @param temperatureC of the flow interior, 0..2040 in steps of 8
     * @param crust share of the surface that has crusted over, 0..1 in 255ths
     */
    public record LavaCell(int dx, int dy, int dz, float thickness, float temperatureC, float crust) {
        public LavaCell {
            if ((short) dx != dx || (short) dy != dy || (short) dz != dz)
                throw new IllegalArgumentException("lava cell too far from its vent");
            thickness = Math.clamp(Math.round(thickness * 16), 0, 255) / 16f;
            temperatureC = Math.clamp(Math.round(temperatureC / 8), 0, 255) * 8f;
            crust = Math.clamp(Math.round(crust * 255), 0, 255) / 255f;
        }
    }
}
