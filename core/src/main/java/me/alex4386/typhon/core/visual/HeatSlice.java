package me.alex4386.typhon.core.visual;

/**
 * Temperatures of the cells of one 16³ section ({@code VisualProtocol.temperatureByte}) and their
 * state: {@link #ROCK}, {@link #MUSH}, {@link #MELT} or {@link #VOID}. Cell order as {@link MagmaCellsState}.
 */
public record HeatSlice(long sectionKey, int shift, byte[] temperature, byte[] state) implements VisualMessage {
    public static final int ROCK = 0, MUSH = 1, MELT = 2, VOID = 3;
}
