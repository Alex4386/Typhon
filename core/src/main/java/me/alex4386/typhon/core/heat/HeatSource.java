package me.alex4386.typhon.core.heat;

import java.util.function.LongConsumer;

/**
 * Something that puts heat into the ground: surface lava, later conduits, thin sheets, ash and
 * bombs. Everything is in joules, so that every joule is booked once.
 */
public interface HeatSource {
    /** Adds what the source delivered between two times on the world's clock into the field through {@code sink}. */
    void deliver(double fromS, double toS, HeatSink sink);

    /** Whether the source has anything to deliver; one that has not costs no work of the step's budget. */
    default boolean owes() {
        return true;
    }

    /** Sections the source touches, so that they are allocated and kept awake. */
    void sections(LongConsumer sectionKeys);

    /**
     * Whether the source lies on the surface of this block column and books the loss to the air
     * itself: the heat field then closes its own face to the air there. Only asked while
     * {@link #coversAny} is true.
     */
    default boolean covers(int x, int z) {
        return false;
    }

    default boolean coversAny() {
        return false;
    }
}
