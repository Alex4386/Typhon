package me.alex4386.typhon.core.store;

import me.alex4386.typhon.core.platform.HostWorld;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * One kind of data an engine keeps per 256³ region of a world: the lava cells, the frozen ground,
 * later the heat field and the chamber. The store owns the files, the dirty set and the writer;
 * the layer owns the region object and its payload.
 *
 * @param <R> the in-memory region
 */
public interface RegionLayer<R> {
    /** Folder name under {@code regions/}: lower-case letters, digits, '.', '_' and '-'. */
    String id();

    /** Version of the payload. A file of another version is not read: it is set aside. */
    int version();

    /** A region with nothing in it. */
    R empty(long regionKey);

    void write(R region, DataOutput out) throws IOException;

    /**
     * What a save writes of a region, taken now on the world's thread and written out later on the
     * store's writer thread. A layer whose regions are large gives a copy of their arrays here, so that
     * the world's thread only copies and the encoding happens on the writer; the default serialises at
     * once with {@link #write}.
     */
    default Payload snapshot(R region) throws IOException {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream(1 << 12);
        java.io.DataOutputStream out = new java.io.DataOutputStream(buffer);
        write(region, out);
        out.flush();
        byte[] raw = buffer.toByteArray();
        return new Payload() {
            @Override
            public void write(DataOutput to) throws IOException {
                to.write(raw);
            }

            @Override
            public long size() {
                return raw.length;
            }
        };
    }

    /** A region's payload taken for a save ({@link #snapshot}): owns everything it writes, so any thread may write it. */
    interface Payload {
        void write(DataOutput out) throws IOException;

        /** About how many bytes it writes. */
        long size();
    }

    R read(long regionKey, DataInput in) throws IOException;

    /** A region that is empty when saved has its file deleted. */
    boolean isEmpty(R region);

    /** Called on a dirty region right before it is saved: the place to prune what need not be kept. */
    default void beforeSave(R region) {}

    /**
     * Whether the region has to stay in memory although it is clean and idle: the engine holds
     * references into it (the live lava cells of a region).
     */
    default boolean keep(R region) {
        return false;
    }

    /**
     * Compares what a region read from disk holds in one section with the blocks, and drops what
     * does not match: the block world always wins and nothing is written to repair it. Called once
     * per section, and only while that section is loaded.
     *
     * @return whether anything was dropped (the region is then written again by the next save)
     */
    boolean reconcile(R region, long sectionKey, HostWorld world);
}
