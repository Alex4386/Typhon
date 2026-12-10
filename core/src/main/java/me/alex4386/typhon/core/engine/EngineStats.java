package me.alex4386.typhon.core.engine;

/**
 * What an engine cost and holds, for {@link Diagnostics#engines}.
 *
 * @param lastNanos wall time of the last step
 * @param avgNanos exponential mean of the step time
 * @param activeCells cells in objects that step (sections or patches that are due at some time)
 * @param sleepingCells cells held that are not scheduled
 * @param lagS physical time the most overdue work is behind the clock
 * @param skippedS physical time given up because the lag grew past what the engine may owe
 * @param blocksWritten blocks this engine wrote to the world
 * @param cellsAwaitingLoad cells that wait for a section to be loaded or observed
 */
public record EngineStats(long lastNanos, long avgNanos, int activeCells, int sleepingCells, double lagS,
                          double skippedS, long blocksWritten, int cellsAwaitingLoad) {
    public static final EngineStats NONE = new EngineStats(0, 0, 0, 0, 0, 0, 0, 0);

    /** The same statistics with the times an {@link EngineSet} measured. */
    public EngineStats timed(long lastNanos, long avgNanos) {
        return new EngineStats(lastNanos, avgNanos, activeCells, sleepingCells, lagS, skippedS, blocksWritten, cellsAwaitingLoad);
    }
}
