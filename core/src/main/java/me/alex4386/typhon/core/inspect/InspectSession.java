package me.alex4386.typhon.core.inspect;

/**
 * One player's inspect mode in one world: on or off, the layer, the probe depth, the overlay and up
 * to {@link #MAX_PINS} pins. Kept from the moment a player first turns inspect on until they leave;
 * changed only under the world lock.
 */
public final class InspectSession {
    public static final int MAX_PINS = 8;

    public boolean on;
    public InspectLayer layer = InspectLayer.OVERVIEW;
    /** Whether a client with the mod wants the overlay of cells around the looked-at block. */
    public boolean overlay;
    /** Blocks below the looked-at block that are sampled; 0 is the block itself. */
    public int probeDepth;
    public final Pin[] pins = new Pin[MAX_PINS];
    /** The last sample of the looked-at block; fresh after every update. */
    public final InspectSample last = new InspectSample();
    /** Whether the player asked for the subsurface streams without inspect on (a later screen). */
    public boolean subscribed;
    /** Whether the last update had a block to sample. */
    public boolean hadTarget;
    /** An update came and its sample is not yet made (the inspect budget ran out); an overlay square being filled. */
    boolean updateDue;
    Inspector.Overlay overlayJob;
    // control rate limit: the second of the window and the controls taken in it
    long controlSecond = Long.MIN_VALUE;
    int controlsInSecond;

    /** Pins held. */
    public int pinCount() {
        int n = 0;
        for (Pin pin : pins) if (pin != null) n++;
        return n;
    }
}
