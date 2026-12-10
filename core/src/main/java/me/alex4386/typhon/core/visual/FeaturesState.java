package me.alex4386.typhon.core.visual;

import java.util.List;

/** The geothermal features near a player. */
public record FeaturesState(List<Feature> features) implements VisualMessage {
    public FeaturesState {
        features = List.copyOf(features);
    }

    /**
     * @param kind ordinal of {@code FeatureKind}
     * @param stage water blocks of a pool, spike segments of a sulfur crust, else 0
     */
    public record Feature(int kind, int stage, int x, int y, int z) {}
}
