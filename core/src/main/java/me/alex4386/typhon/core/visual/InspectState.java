package me.alex4386.typhon.core.visual;

import java.util.List;

/**
 * The inspect display of one player with the mod: what the vanilla action bar and boss bar show, as
 * numbers, for the HUD panel to lay out. The values are those of {@code InspectSample}, by its fixed
 * slot ids; a client that knows fewer slots ignores the rest.
 *
 * @param layer ordinal of {@code InspectLayer}
 * @param hasTarget whether the player looks at a block within reach; x, y, z are then the sampled block
 *                  (the looked-at block moved down by the probe depth)
 * @param kind {@code BlockKind} ordinal of the sampled cell's material, or −1
 * @param probeDepth blocks below the looked-at block
 * @param volcano name of the volcano whose ground it is, or ""
 * @param reservoirId the reservoir under the point (0: none)
 */
public record InspectState(int layer, boolean hasTarget, boolean overlay, int x, int y, int z, int kind, int probeDepth,
        float[] values, String volcano, int reservoirId, List<Pin> pins) implements VisualMessage {
    public InspectState {
        pins = List.copyOf(pins);
    }

    /**
     * A pinned point: its position, label, the value of the displayed layer now, and the last values
     * of that layer, oldest first (one a second).
     */
    public record Pin(int x, int y, int z, String label, float last, float[] history) {}
}
