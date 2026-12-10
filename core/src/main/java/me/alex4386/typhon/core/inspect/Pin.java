package me.alex4386.typhon.core.inspect;

/**
 * A point an inspecting player pinned: sampled every {@link Inspector#PIN_TICKS} ticks, its last
 * {@link #HISTORY} values of every layer kept in a ring.
 */
public final class Pin {
    public static final int HISTORY = 120;

    public final int x, y, z;
    public final String label;
    final float[][] values = new float[InspectLayer.values().length][HISTORY];
    final double[] clockS = new double[HISTORY];
    final long[] tick = new long[HISTORY];
    /** Samples taken so far (the ring holds the last {@link #HISTORY}). */
    long samples;

    Pin(int x, int y, int z, String label) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.label = label;
    }

    void record(InspectSample s, long tickCount, double clock) {
        int i = (int) (samples % HISTORY);
        for (InspectLayer layer : InspectLayer.values()) values[layer.ordinal()][i] = (float) layer.value(s);
        clockS[i] = clock;
        tick[i] = tickCount;
        samples++;
    }

    /** Samples held, at most {@link #HISTORY}. */
    public int held() {
        return (int) Math.min(samples, HISTORY);
    }

    /** The value of a layer {@code back} samples ago (0: the last); NaN if not held. */
    public double value(InspectLayer layer, int back) {
        if (back < 0 || back >= held()) return Double.NaN;
        return values[layer.ordinal()][(int) ((samples - 1 - back) % HISTORY)];
    }

    /** The server tick of the sample {@code back} samples ago; −1 if not held. */
    public long tick(int back) {
        return back < 0 || back >= held() ? -1 : tick[(int) ((samples - 1 - back) % HISTORY)];
    }

    /** The world clock (s) of the sample {@code back} samples ago; NaN if not held. */
    public double clockS(int back) {
        return back < 0 || back >= held() ? Double.NaN : clockS[(int) ((samples - 1 - back) % HISTORY)];
    }

    /** The last {@code n} values of a layer, oldest first; NaN where not held. */
    public float[] history(InspectLayer layer, int n) {
        float[] out = new float[n];
        for (int i = 0; i < n; i++) out[i] = (float) value(layer, n - 1 - i);
        return out;
    }
}
