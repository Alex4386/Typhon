package me.alex4386.typhon.core.geo;

/**
 * What {@link Geothermal} keeps of one column of cells: what the ground there is ({@link #kind}),
 * and what of it stands in the world as blocks. The blocks are the feature's expression: a pool at
 * its anchor column, a crust of sulfur with spikes, cinnabar on the pool's rim.
 *
 * <p>A pool is {@link #depth} blocks of water from {@code ay} down, over its bed (potent sulfur once
 * the cell holds the sulfur for it), over what vanilla reads the state of the bed from: molten
 * crust under a periodic geyser, held lava under a continuous one.
 */
public final class Feature {
    /** Nothing under the bed, molten crust, lava. */
    public static final int UNDER_NONE = 0, UNDER_CRUST = 1, UNDER_LAVA = 2;

    final GeoPatch patch;
    final int cell;

    // saved
    FeatureKind kind = FeatureKind.NONE;
    /** The shallow temperature the feature was last named at (°C; NaN: nothing warms the cell) and the steam leaving its ground, averaged over time (kg/m²/s). */
    float evalC = Float.NaN, steamAvg;
    /** The clock the feature was last looked at (s). */
    double seenS = Double.NaN;
    /** Whether {@link #ax}, {@link #ay}, {@link #az} are set: the block column of the pool (ay: its top water block) or of the vent. */
    boolean anchored;
    int ax, ay, az;
    /** Blocks of water the pool is deep; 0: no pool. */
    int depth;
    /** Bit i: the water block at ay − i stands. */
    int water;
    int under;
    /** Whether the bed is potent sulfur. */
    boolean potent;
    /** Bit i: the rim block towards −x, +x, −z, +z is cinnabar. */
    int cinnabar;
    /** Water the pool holds (kg): what it took from the ground and has not given back. */
    double storedWaterKg;
    /** One bit per block column of the cell (z × side + x): the ground is sulfur, it carries a spike, the spike has a second segment. Null until used. */
    long[] crust, spike, spike2;
    /** Steam not yet shown as a puff (kg) and water not yet boiled off as a block (kg). */
    float puffKg, evapKg;
    /** Stages of copper weathering the cell's acid dose has been shown as. */
    int acidStage;

    // not saved
    /** Columns with a sulfur write under way, and columns that refused one since the last review. */
    long[] pending, refused;
    int pendingSulfur, waterPending, cinnabarPending, cinnabarRefused;
    boolean bedPending, underPending;
    /** Y of an old bed this pool's water replaces when it is dug; {@code HostWorld.UNKNOWN}: none. */
    int dugBedY = me.alex4386.typhon.core.platform.HostWorld.UNKNOWN;
    /** A block of the pool was changed by something else: its blocks are read again before anything more is written. */
    boolean check;
    int checkWait;
    long checkStep = Long.MIN_VALUE / 2, refusedStep = Long.MIN_VALUE / 2;
    double drainS = Double.NaN;
    boolean touched, working, visible, awaiting, altered;
    /** What the ground of the cell is owed as alterations (melt, scorch, burn, sour), and what the last finished sweep gave it. */
    int alterWant, alterDone;
    /** The next block column the alteration sweep looks at; −1: the sweep is done until the next review. */
    int sweep;
    boolean sawWater;
    int slot = -1;
    /** Named by a test, not by its fields. */
    boolean assumed;

    Feature(GeoPatch patch, int cell) {
        this.patch = patch;
        this.cell = cell;
    }

    public FeatureKind kind() {
        return kind;
    }

    /** A block column in the middle of the cell. */
    public int x() {
        return patch.x(cell);
    }

    public int z() {
        return patch.z(cell);
    }

    public boolean anchored() {
        return anchored;
    }

    public int anchorX() {
        return ax;
    }

    /** Y of the pool's top water block. */
    public int anchorY() {
        return ay;
    }

    public int anchorZ() {
        return az;
    }

    public int poolDepth() {
        return depth;
    }

    /** Water blocks of the pool that stand. */
    public int waterBlocks() {
        return Integer.bitCount(water);
    }

    public boolean potent() {
        return potent;
    }

    public int under() {
        return under;
    }

    public double storedWaterKg() {
        return storedWaterKg;
    }

    public int cinnabarBlocks() {
        return Integer.bitCount(cinnabar);
    }

    /** Sulfur blocks of the crust, and spike segments on it. */
    public int crustBlocks() {
        return count(crust);
    }

    public int spikeSegments() {
        return count(spike) + count(spike2);
    }

    static int count(long[] bits) {
        int n = 0;
        if (bits != null) for (long b : bits) n += Long.bitCount(b);
        return n;
    }

    static boolean get(long[] bits, int i) {
        return bits != null && (bits[i >> 6] & 1L << i) != 0;
    }

    long[] bits(long[] bits) {
        return bits != null ? bits : new long[patch.words];
    }

    static void set(long[] bits, int i, boolean on) {
        if (on) bits[i >> 6] |= 1L << i;
        else bits[i >> 6] &= ~(1L << i);
    }

    boolean inFlight() {
        return pendingSulfur > 0 || waterPending != 0 || cinnabarPending != 0 || bedPending || underPending || checkWait > 0;
    }

    /** Whether anything of the feature stands in the world or is owed to it. */
    boolean drawn() {
        return depth > 0 || crust != null || spike != null || storedWaterKg > 0;
    }

    int bedY() {
        return ay - depth;
    }

    int underY() {
        return ay - depth - 1;
    }
}
