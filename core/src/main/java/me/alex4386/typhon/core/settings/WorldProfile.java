package me.alex4386.typhon.core.settings;

/**
 * What a world is, as far as scales need it. Any field may be {@link #UNKNOWN}: a cubic-chunk world
 * has no vertical range, a host may report no sea level, the lava level may not have been observed.
 *
 * @param minY lowest block Y (inclusive)
 * @param maxY end of the vertical range (exclusive)
 * @param seaLevelY sea level as the host reports it
 * @param lavaLevelY the observed level of the lava at the world's bottom (the top lava block)
 */
public record WorldProfile(int minY, int maxY, int seaLevelY, int lavaLevelY) {
    public static final int UNKNOWN = Integer.MIN_VALUE;
    /** Nothing known: the profile of the global layer. */
    public static final WorldProfile NONE = new WorldProfile(UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN);

    public WorldProfile {
        if (minY != UNKNOWN && maxY != UNKNOWN && maxY <= minY)
            throw new IllegalArgumentException("maxY must be above minY");
    }

    /** Both ends of the vertical range are known. */
    public boolean verticallyBounded() {
        return minY != UNKNOWN && maxY != UNKNOWN;
    }

    public boolean lavaLevelObserved() {
        return lavaLevelY != UNKNOWN;
    }

    public WorldProfile withLavaLevel(int y) {
        return new WorldProfile(minY, maxY, seaLevelY, y);
    }
}
