package me.alex4386.typhon.core.inspect;

/**
 * One player's inspect mode in one world. The host writes the look target from the player's own
 * thread; the inspector reads it under the world lock.
 */
public final class InspectSession {
    public volatile InspectLayer layer = InspectLayer.HEAT;
    /** The block looked at; {@link #lookedTick} is the inspector's tick when the host last said so (−1: never). */
    volatile int x, y, z;
    volatile long lookedTick = -1;
    volatile boolean hasTarget;
}
