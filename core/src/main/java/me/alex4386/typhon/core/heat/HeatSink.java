package me.alex4386.typhon.core.heat;

/** Where a {@link HeatSource} delivers to: the heat field. */
public interface HeatSink {
    /**
     * Adds heat to the rock cell holding a block. A block above the ground gives it to the top rock
     * cell of its column. What cannot be placed (no geometry there) is booked as rejected, not lost silently.
     */
    void addJ(int x, int y, int z, double joules);

    /** Temperature of the rock cell holding a block (°C); the background where the field holds nothing. */
    double temperatureC(int x, int y, int z);
}
