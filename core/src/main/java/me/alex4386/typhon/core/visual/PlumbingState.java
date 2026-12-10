package me.alex4386.typhon.core.visual;

import java.util.List;

/**
 * The magma plumbing of one volcano: the hook for cross-section screens, shown so far only in the
 * inspect HUD's reservoir line. Positions are blocks; lengths, volumes, pressures and temperatures SI
 * (m, m³, Pa, °C).
 *
 * @param mode ordinal of {@code ControlMode}
 */
public record PlumbingState(long volcanoUid, String volcano, int mode, float supplyM3PerS, List<Reservoir> reservoirs,
        List<Dike> dikes, List<Sill> sills, List<Conduit> conduits) implements VisualMessage {
    public PlumbingState {
        reservoirs = List.copyOf(reservoirs);
        dikes = List.copyOf(dikes);
        sills = List.copyOf(sills);
        conduits = List.copyOf(conduits);
    }

    /** A reservoir: its bounding box and centre (blocks) and its state. {@code gasFraction}: exsolved gas by volume. */
    public record Reservoir(int id, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, float centreX, float centreY,
            float centreZ, float volumeM3, float overpressurePa, float failurePa, float temperatureC, float silicaWt,
            float crystals, float gasFraction) {}

    /**
     * A dike as a polyline from its base: {@code points} holds dx, dy, dz (blocks) of each point after
     * the base, within ±32767.
     *
     * @param state ordinal of {@code Dike.State}
     */
    public record Dike(int id, int state, int x, int y, int z, short[] points, float openingM, float breadthM) {}

    /** A sill: centre (blocks), radius and thickness (m). */
    public record Sill(float x, float y, float z, float radiusM, float thicknessM) {}

    public record Conduit(String vent, float lengthM, float radiusM, float openness) {}
}
