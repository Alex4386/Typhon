package me.alex4386.typhon.core.visual;

import java.util.List;

/** Effects made near a player this tick ({@code WorldEffect}), for a client that draws them itself. */
public record EffectsState(List<Effect> effects) implements VisualMessage {
    public EffectsState {
        effects = List.copyOf(effects);
    }

    /** @param kind ordinal of {@code WorldEffect} */
    public record Effect(int kind, int x, int y, int z, float intensity) {}
}
