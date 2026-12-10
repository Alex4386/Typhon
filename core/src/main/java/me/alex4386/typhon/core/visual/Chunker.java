package me.alex4386.typhon.core.visual;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits encoded messages longer than {@link VisualProtocol#PART_BYTES} into {@link Part}s, each of
 * which fits one plugin message or payload; shorter ones go as they are. One chunker per peer; the
 * stream numbers come from one counter for the whole process, so a player who changes worlds (a new
 * viewer, a new chunker) never gets a number an unfinished stream of the old one still holds.
 */
public final class Chunker {
    /** Bytes of a PART before its piece: type, stream, index, count. */
    public static final int HEADER = 1 + 4 + 2 + 2;
    /** Bytes of a message a PART carries at most. */
    public static final int PIECE = VisualProtocol.PART_BYTES - HEADER;

    private static final java.util.concurrent.atomic.AtomicInteger STREAMS = new java.util.concurrent.atomic.AtomicInteger();

    /** The encoded message itself if it is short enough, else its parts, each encoded. */
    public List<byte[]> split(byte[] encoded) {
        if (encoded.length <= VisualProtocol.PART_BYTES) return List.of(encoded);
        int count = (encoded.length + PIECE - 1) / PIECE;
        if (count > 0xFFFF) throw new IllegalArgumentException(encoded.length + " bytes is too long to split");
        int id = STREAMS.incrementAndGet();
        List<byte[]> parts = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int from = i * PIECE, to = Math.min(encoded.length, from + PIECE);
            parts.add(VisualProtocol.encode(new Part(id, i, count, java.util.Arrays.copyOfRange(encoded, from, to))));
        }
        return parts;
    }
}
