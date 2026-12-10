package me.alex4386.typhon.core.visual;

import java.util.List;

/**
 * Everything a client needs to draw one volcano right now. Sent whole each time: a client that
 * missed a message is right again with the next one, and a vent missing from the list is gone.
 *
 * @param volcano name of the volcano, the key a client keeps its state under
 * @param tick server tick the state was taken at, for interpolation and for dropping stale messages
 */
public record VolcanoVisual(String volcano, long tick, List<VentVisual> vents) implements VisualMessage {
    public VolcanoVisual {
        vents = List.copyOf(vents);
    }
}
