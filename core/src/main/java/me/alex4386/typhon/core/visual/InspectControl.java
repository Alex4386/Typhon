package me.alex4386.typhon.core.visual;

/**
 * What a client with the mod asks of its inspect session: a key, a click or the scroll wheel. The
 * server checks the permission {@code typhon.inspect} and takes at most {@link #PER_SECOND} a second.
 *
 * @param op one of the constants
 * @param arg the layer ordinal for {@link #LAYER_SET}, the pin number for {@link #UNPIN}, the probe
 *            depth in blocks for {@link #DEPTH}; else unused
 */
public record InspectControl(int op, int arg) implements VisualMessage {
    public static final int ON = 0, OFF = 1, LAYER_NEXT = 2, LAYER_PREV = 3, LAYER_SET = 4, PIN = 5, UNPIN = 6, CLEAR = 7,
            OVERLAY_ON = 8, OVERLAY_OFF = 9, SUBSCRIBE = 10, DEPTH = 11;
    /** The highest op. */
    public static final int LAST = DEPTH;
    /** Controls a server takes from one player per second. */
    public static final int PER_SECOND = 10;
}
