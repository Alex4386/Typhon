package me.alex4386.typhon.core.products.lahar;

import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.plumbing.IceCover;

/**
 * The snow and ice over the ground of a world (products P26d), as vents under a glacier see it: the SNOW and ICE blocks of a
 * column from its floor down, and the blocks of an ice cauldron sinking.
 *
 * <ul>
 *   <li>Reads: a column's floor as the world's reads hold it (a column not read yet is asked for and counts as none: never a
 *       synchronous read), and the blocks under it in loaded sections, at most {@link #MAX_BLOCKS}. A count is kept while the
 *       floor stays where it was read.
 *   <li>Writes: a sunk block goes through the alteration class ({@link Alteration#SINK_ICE}) within its allowance. The reads
 *       hold the column one block lower at once, as a crater lake's drained water is held.
 * </ul>
 *
 * Not saved: the counts are read again, and a block queued but not written when the world closes stays (flag). Used on the
 * world's thread.
 */
public final class Glacier implements IceCover {
    /** What the glacier reads and writes of the world. */
    public interface World {
        /** The floor block of a column as the reads hold it; {@link HostWorld#UNKNOWN} where not read yet (it is asked for). */
        int floorY(int x, int z);

        /** The kind of a block in a loaded section; null where its section is not loaded. */
        BlockKind kind(int x, int y, int z);

        /** The reads hold the column's floor one block lower, at {@code floorY}, of {@code kind}. */
        void lowered(int x, int z, int floorY, BlockKind kind);

        /** The air's temperature over a column (°C). */
        double airC(int x, int z);
    }

    /** Most snow and ice blocks a column counts from its floor down (a work bound, flag): 1 km at 1 m a block. */
    public static final int MAX_BLOCKS = 1024;
    /** Most sunk blocks waiting for the writer's allowance (a work bound): past it a sink waits in the vault's books. */
    static final int MAX_QUEUED = 8192;

    private final World world;
    private BlockWriter writer;
    /** Counts read: column → floor Y (high 32 bits) and its {@link #frozen} count (low 32 bits). */
    private final Long2LongOpenHashMap counts = new Long2LongOpenHashMap();
    /** Sunk blocks waiting for the writer's allowance: x, y, z. */
    private final IntArrayFIFOQueue sinks = new IntArrayFIFOQueue();
    /** Blocks sunk and handed to the writer since this was made. */
    public long sunk, handed;

    public Glacier(World world) {
        this.world = world;
    }

    private Jokulhlaups drainage;

    /** Where vaults' water drains (products P26e); none until one is set (the vaults keep their water). */
    public void drainage(Jokulhlaups drainage) {
        this.drainage = drainage;
    }

    @Override
    public void vault(int ventX, int ventZ, me.alex4386.typhon.core.plumbing.SubglacialVault vault, me.alex4386.typhon.core.settings.GeoScale scale) {
        if (drainage != null) drainage.vault(ventX, ventZ, vault, scale);
    }

    /** Where sunk blocks are written; none until one is set (they are counted and dropped). */
    public void writer(BlockWriter writer) {
        this.writer = writer;
    }

    /** The floor block of a column as the reads hold it; {@link HostWorld#UNKNOWN} where not read yet (it is asked for). */
    public int floorY(int x, int z) {
        return world.floorY(x, z);
    }

    @Override
    public int frozen(int x, int z) {
        int floor = world.floorY(x, z);
        if (floor == HostWorld.UNKNOWN) return 0;
        long key = Keys.column(x, z);
        if (counts.containsKey(key)) {
            long held = counts.get(key);
            if ((int) (held >>> 32) == floor) return (int) held;
        }
        int snow = 0, ice = 0;
        for (int y = floor; y > floor - MAX_BLOCKS; y--) {
            BlockKind k = world.kind(x, y, z);
            if (k == BlockKind.SNOW) snow++;
            else if (k == BlockKind.ICE) ice++;
            else break;
        }
        int count = ice << 16 | snow;
        counts.put(key, (long) floor << 32 | (count & 0xFFFFFFFFL));
        return count;
    }

    @Override
    public double top(int x, int z) {
        int floor = world.floorY(x, z);
        if (floor == HostWorld.UNKNOWN) return -1;
        BlockKind k = world.kind(x, floor, z);
        if (k == null) return -1;
        return k == BlockKind.ICE ? ICE : k == BlockKind.SNOW ? FIRN : 0;
    }

    @Override
    public boolean sink(int x, int z) {
        if (sinks.size() >= 3 * MAX_QUEUED) return false;
        int floor = world.floorY(x, z);
        if (floor == HostWorld.UNKNOWN) return false;
        BlockKind k = world.kind(x, floor, z);
        if (k != BlockKind.ICE && k != BlockKind.SNOW) return false;
        BlockKind under = world.kind(x, floor - 1, z);
        sinks.enqueue(x);
        sinks.enqueue(floor);
        sinks.enqueue(z);
        sunk++;
        // the column's count goes with its floor: one block fewer of the kind that went
        long key = Keys.column(x, z);
        if (counts.containsKey(key)) {
            long held = counts.get(key);
            int count = (int) held;
            if ((int) (held >>> 32) == floor && IceCover.blocks(count) > 0) {
                count -= k == BlockKind.ICE ? 1 << 16 : 1;
                counts.put(key, (long) (floor - 1) << 32 | (count & 0xFFFFFFFFL));
            } else {
                counts.remove(key);
            }
        }
        world.lowered(x, z, floor - 1, under != null ? under : BlockKind.OTHER);
        return true;
    }

    @Override
    public double iceC(int x, int z) {
        double c = world.airC(x, z);
        return c == c ? Math.min(0, c) : 0;
    }

    /** Hands the sunk blocks to the writer, as many as the alteration class may queue this tick. */
    public void step(StepBudget budget) {
        if (sinks.isEmpty()) return;
        if (writer == null) {
            sinks.clear();
            return;
        }
        int room = writer.allowance(BlockWriter.ALTER);
        if (room <= 0) writer.unmet(BlockWriter.ALTER, sinks.size() / 3);
        while (room > 0 && !sinks.isEmpty() && !budget.spent()) {
            int x = sinks.dequeueInt(), y = sinks.dequeueInt(), z = sinks.dequeueInt();
            writer.alter(BlockWriter.ALTER, x, y, z, Alteration.SINK_ICE.ordinal());
            handed++;
            room--;
            budget.work(1);
        }
    }

    /** Sunk blocks waiting for the writer. */
    public int waiting() {
        return sinks.size() / 3;
    }
}
