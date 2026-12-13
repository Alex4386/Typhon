package me.alex4386.typhon.core;

/**
 * The one deterministic hash for ties and for draws that state, not chance, decides: the same key
 * always gives the same number, on every machine and in every run. It is the SplitMix64 finaliser
 * (Steele, Lea & Flood 2014) over the key, with a stream index so that one key gives independent
 * numbers for different uses. Nothing in the simulation uses {@code Random} or {@code Math.random}.
 */
public final class StateHash {
    private StateHash() {}

    /** A number in [0, 1) that a seed, a block (or any three integers) and a stream give. */
    public static double unit(long seed, int x, int y, int z, int stream) {
        return (bits(seed, x, y, z, stream) >>> 11) * 0x1.0p-53;
    }

    /** {@link #unit(long, int, int, int, int)} of a column: y 0. */
    public static double unit(long seed, int x, int z, int stream) {
        return unit(seed, x, 0, z, stream);
    }

    /** The 64 mixed bits behind {@link #unit(long, int, int, int, int)}. */
    public static long bits(long seed, int x, int y, int z, int stream) {
        return mix(seed ^ x * 0x9E3779B97F4A7C15L ^ y * 0xD6E8FEB86659FD93L ^ z * 0xC2B2AE3D27D4EB4FL ^ stream * 0x165667B19E3779F9L);
    }

    /** The SplitMix64 finaliser: every input bit reaches every output bit. */
    public static long mix(long h) {
        h = (h ^ h >>> 30) * 0xBF58476D1CE4E5B9L;
        h = (h ^ h >>> 27) * 0x94D049BB133111EBL;
        return h ^ h >>> 31;
    }
}
