package me.alex4386.typhon.core.visual;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

import java.io.IOException;

/**
 * Puts {@link Part}s back together. A receiver feeds every message it gets through {@link #accept}:
 * whole messages come back at once, parts come back as the message once its last piece arrived.
 *
 * <p>Bounded against a hostile or broken sender: a stream holds at most {@link VisualProtocol#MAX_MESSAGE}
 * bytes and announces at most as many pieces as that takes; at most {@link #MAX_STREAMS} streams are
 * open at once (a new one beyond that drops the one idle longest); a stream that got nothing for
 * {@link #IDLE_MILLIS} is dropped. A piece that contradicts its stream (another count, an index
 * past the end, a second copy) drops the stream. A part that carries a part is refused.
 */
public final class Reassembler {
    public static final int MAX_STREAMS = 64;
    public static final long IDLE_MILLIS = 10_000;
    /** Pieces a stream may announce: what {@link VisualProtocol#MAX_MESSAGE} takes. */
    public static final int MAX_PIECES = (VisualProtocol.MAX_MESSAGE + Chunker.PIECE - 1) / Chunker.PIECE;

    private static final class Stream {
        final byte[][] pieces;
        int received, bytes;
        long lastMillis;

        Stream(int count) {
            pieces = new byte[count][];
        }
    }

    private final Int2ObjectMap<Stream> streams = new Int2ObjectOpenHashMap<>();
    /** Streams dropped for breaking a rule or for idling, since this reassembler was made. */
    public long dropped;

    /**
     * Takes one received message.
     *
     * @param nowMillis any monotonic clock in milliseconds
     * @return the message, the completed message of a stream, or null while a stream is incomplete
     * @throws IOException if the bytes are not a message, or a part breaks the rules (its stream is dropped)
     */
    public VisualMessage accept(byte[] bytes, long nowMillis) throws IOException {
        VisualMessage message = VisualProtocol.decode(bytes);
        if (!(message instanceof Part part)) return message;
        sweep(nowMillis);
        if (part.count() > MAX_PIECES) throw new IOException("a stream of " + part.count() + " pieces is longer than a message may be");
        Stream s = streams.get(part.stream());
        if (s == null) {
            if (streams.size() >= MAX_STREAMS) dropIdlest();
            s = new Stream(part.count());
            streams.put(part.stream(), s);
        }
        if (s.pieces.length != part.count() || s.pieces[part.index()] != null) {
            drop(part.stream());
            throw new IOException("piece " + part.index() + " of " + part.count() + " does not fit stream " + part.stream());
        }
        s.bytes += part.bytes().length;
        if (s.bytes > VisualProtocol.MAX_MESSAGE) {
            drop(part.stream());
            throw new IOException("stream " + part.stream() + " is longer than a message may be");
        }
        s.pieces[part.index()] = part.bytes();
        s.lastMillis = nowMillis;
        if (++s.received < s.pieces.length) return null;
        streams.remove(part.stream());
        byte[] whole = new byte[s.bytes];
        int at = 0;
        for (byte[] piece : s.pieces) {
            System.arraycopy(piece, 0, whole, at, piece.length);
            at += piece.length;
        }
        VisualMessage done = VisualProtocol.decode(whole);
        if (done instanceof Part) throw new IOException("a part inside a part");
        return done;
    }

    /** Streams waiting for pieces. */
    public int open() {
        return streams.size();
    }

    /** Bytes held by incomplete streams. */
    public long heldBytes() {
        long n = 0;
        for (Stream s : streams.values()) n += s.bytes;
        return n;
    }

    public void clear() {
        streams.clear();
    }

    private void sweep(long nowMillis) {
        for (var it = streams.int2ObjectEntrySet().iterator(); it.hasNext(); ) {
            if (nowMillis - it.next().getValue().lastMillis > IDLE_MILLIS) {
                it.remove();
                dropped++;
            }
        }
    }

    private void dropIdlest() {
        int idlest = 0;
        long oldest = Long.MAX_VALUE;
        for (Int2ObjectMap.Entry<Stream> e : streams.int2ObjectEntrySet()) {
            if (e.getValue().lastMillis < oldest) {
                oldest = e.getValue().lastMillis;
                idlest = e.getIntKey();
            }
        }
        drop(idlest);
    }

    private void drop(int stream) {
        if (streams.remove(stream) != null) dropped++;
    }
}
