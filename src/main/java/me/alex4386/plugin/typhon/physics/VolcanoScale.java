package me.alex4386.plugin.typhon.physics;

/**
 * The one place where real-world units meet Minecraft units. The physics runs in SI on one physical
 * clock; only what is placed in the world or scheduled on the server goes through here.
 *
 * @param metresPerBlock real metres one block edge stands for
 * @param secondsPerTick physical seconds simulated per server tick (0.05 = real time)
 * @param cubicMetresPerBlock real magma volume one placed block stands for (metresPerBlock³ unless
 *     volumes are deliberately exaggerated or reduced)
 */
public record VolcanoScale(double metresPerBlock, double secondsPerTick, double cubicMetresPerBlock) {
    /** Real height the whole build-height span stands for by default: the relief of a large stratovolcano (m). */
    public static final double DEFAULT_REAL_HEIGHT_SPAN_M = 4000;
    /** Real seconds in one server tick. */
    public static final double REAL_TIME_SECONDS_PER_TICK = 0.05;

    /** One Minecraft day (24000 ticks) stands for one real day. */
    public static final double DAY_PER_MINECRAFT_DAY_SECONDS_PER_TICK = 86400.0 / 24000;

    public VolcanoScale {
        if (!(metresPerBlock > 0 && secondsPerTick > 0 && cubicMetresPerBlock > 0))
            throw new IllegalArgumentException("scale factors must be positive");
    }

    /** World height first: the build-height span [minY, maxY) stands for {@code realHeightSpanM}. */
    public static VolcanoScale forWorld(int minY, int maxY, double realHeightSpanM, double secondsPerTick) {
        double length = realHeightSpanM / (maxY - minY);
        return new VolcanoScale(length, secondsPerTick, length * length * length);
    }

    public static VolcanoScale forWorld(int minY, int maxY) {
        return forWorld(minY, maxY, DEFAULT_REAL_HEIGHT_SPAN_M, REAL_TIME_SECONDS_PER_TICK);
    }

    public VolcanoScale withSecondsPerTick(double value) {
        return new VolcanoScale(metresPerBlock, value, cubicMetresPerBlock);
    }

    public VolcanoScale withCubicMetresPerBlock(double value) {
        return new VolcanoScale(metresPerBlock, secondsPerTick, value);
    }

    public double metresToBlocks(double metres) { return metres / metresPerBlock; }
    public double blocksToMetres(double blocks) { return blocks * metresPerBlock; }
    public double secondsToTicks(double seconds) { return seconds / secondsPerTick; }
    public double ticksToSeconds(double ticks) { return ticks * secondsPerTick; }
    public double cubicMetresToBlocks(double cubicMetres) { return cubicMetres / cubicMetresPerBlock; }
    public double blocksToCubicMetres(double blocks) { return blocks * cubicMetresPerBlock; }

    /** m/s to blocks per tick (launch speeds, flow fronts). */
    public double speedToBlocksPerTick(double metresPerSecond) {
        return metresPerSecond * secondsPerTick / metresPerBlock;
    }

    /** m³/s to blocks per tick (lava supply at the vent). */
    public double dischargeToBlocksPerTick(double cubicMetresPerSecond) {
        return cubicMetresPerSecond * secondsPerTick / cubicMetresPerBlock;
    }
}
