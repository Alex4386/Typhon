package me.alex4386.typhon.core.display;

/**
 * A host's virtual display entities: display entities that exist only as packets sent to players near
 * them (community-frameworks decision 10). No entity is in the world: nothing is saved or ticked, and
 * nothing counts towards entity caps. Paper backs this with the vendored FancySitula, Fabric with
 * polymer-virtual-entity.
 *
 * <p>The core decides what each player is sent ({@link Displays}); the host only turns the calls of
 * {@link Out} into packets for that one player.
 */
public interface VirtualDisplay {
    /**
     * A fresh entity id from the host's own counter (any thread), so that a display never shares an id
     * with a real entity or with another plugin's packets.
     */
    int newEntityId();

    /** What one player is sent; called on a thread that may send to the player. */
    interface Out {
        /**
         * Shows a display: add entity and its data, as one bundle where the host can. The client
         * interpolates position and transform over {@code interpolationTicks} (the keyframe period).
         */
        void spawn(int id, DisplayLook look, double x, double y, double z, int interpolationTicks);

        /** New entity data of a display the player has: its look, or its keyframe period. */
        void data(int id, DisplayLook look, int interpolationTicks);

        /** A keyframe: the client moves the display there over its interpolation period. */
        void move(int id, double x, double y, double z);

        /** Takes displays away, in one packet. */
        void remove(int[] ids);
    }

    /**
     * Wire bytes of each record as the host sends it (frame included): a spawn (add entity and its
     * data), a data update, a keyframe move, a remove packet and each id in it. The planner budgets
     * with these, so they are what {@code visual.bytesPerTick} counts.
     */
    record Costs(int spawn, int data, int move, int remove, int removeId) {}

    /** No host: ids from a counter of the core's own (tests, the core running alone). */
    static VirtualDisplay counter() {
        java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger(1);
        return next::getAndIncrement;
    }
}
