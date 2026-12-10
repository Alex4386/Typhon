package me.alex4386.typhon.core.inspect;

/** What the inspect display shows of the block looked at. Lava, magma and an overview join with the full tool. */
public enum InspectLayer {
    HEAT, WATER, GAS;

    /** The layer of that name (any case), or null. */
    public static InspectLayer of(String name) {
        for (InspectLayer layer : values()) if (layer.name().equalsIgnoreCase(name)) return layer;
        return null;
    }
}
