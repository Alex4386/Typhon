package me.alex4386.typhon.core.engine;

import me.alex4386.typhon.core.job.StepBudget;

/**
 * One subsurface engine of a world (heat, later water, gas, plumbing, expression). Engines are
 * stepped by the world's {@link EngineSet} under the world lock, on whatever thread the host ticks on.
 *
 * <p>An engine never calls {@code HostWorld}: what it wants read from the world it asks of
 * {@link WorldService}, and the answer comes back through {@link #sectionObserved} from a thread that
 * owns the chunk.
 */
public interface Engine {
    /** Short lower-case name: "heat", "water", "gas", "plumbing", "lava", "caves", "geo", "express". */
    String id();

    /**
     * Does the work due at {@code clockS} (the world's physical clock, s). Resumable: returns when that
     * work is done or the budget is spent; what is left stays due. Never touches the world.
     */
    void step(double clockS, StepBudget budget);

    /** A block of a section this engine holds state for was changed by something else. */
    void blockChanged(int x, int y, int z);

    /**
     * A bulk read was served: the kinds of the section's 4096 blocks ({@code BlockKind} ordinals at
     * index {@code Keys.local}). The array is reused by the caller: copy what is kept.
     */
    void sectionObserved(long sectionKey, byte[] kinds4096);

    void sectionUnloaded(long sectionKey);

    /** Called before the world's store is saved: mark dirty regions, prune. */
    void beforeSave();

    /**
     * {@link #beforeSave} within a budget, for a save taken in pieces: called again until it returns
     * true. The default does it all at once.
     */
    default boolean beforeSave(StepBudget budget) {
        beforeSave();
        return true;
    }

    EngineStats stats();
}
