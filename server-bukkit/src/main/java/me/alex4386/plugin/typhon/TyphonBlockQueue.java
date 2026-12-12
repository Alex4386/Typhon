package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.job.Jobs;
import me.alex4386.typhon.core.job.Priority;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * The block writes of a vent's own systems (caldera, bombs, flows of the older engines, succession),
 * queued on the plugin's one {@link TyphonWork#QUEUE}: each block is set within the shared per-tick
 * budget, on the thread that owns its chunk, nearest-asked first within a chunk. "Immediate" writes
 * go before the others of their chunk. A callback runs right after its block is set.
 */
public class TyphonBlockQueue {
    /** Work units a block set is charged: a few µs with light, physics and protection checks. */
    private static final int BLOCK_WORK = 16;

    private final AtomicLong pending = new AtomicLong();
    private final AtomicLong processedCount = new AtomicLong();
    private long lastCalcTime = 0;
    private volatile double processedPerSecond = 0;
    /** Bumped when the vent stops: writes queued before are dropped. */
    private volatile int generation;
    /** The chunk last reported changed, so a run of writes in one chunk reports it once. */
    private volatile long lastDirty = Long.MIN_VALUE;
    private volatile Consumer<Set<Chunk>> dirtyChunkListener = null;

    public TyphonBlockQueue() {}

    public void setDirtyChunkListener(Consumer<Set<Chunk>> listener) {
        this.dirtyChunkListener = listener;
    }

    // ── Enqueue ──

    public void add(Block block, Material material) {
        this.add(block, material, null);
    }

    public void add(Block block, Material material, Consumer<Block> callback) {
        submit(block, material, callback, Priority.NORMAL);
    }

    public void addImmediate(Block block, Material material) {
        submit(block, material, null, Priority.IMMEDIATE);
    }

    private void submit(Block block, Material material, Consumer<Block> callback, Priority priority) {
        if (cannotSchedule()) {
            TyphonBlocks.setBlockType(block, material);
            if (callback != null) callback.accept(block);
            return;
        }
        int gen = generation;
        pending.incrementAndGet();
        // the place from the coordinates: Block.getChunk() would load the chunk
        World world = block.getWorld();
        TyphonWork.QUEUE.submit(Jobs.of(budget -> {
            pending.decrementAndGet();
            if (gen != generation) return true;
            TyphonBlocks.setBlockType(block, material);
            budget.work(BLOCK_WORK);
            processedCount.incrementAndGet();
            if (callback != null) callback.accept(block);
            Consumer<Set<Chunk>> listener = dirtyChunkListener;
            long chunkKey = (long) (block.getX() >> 4) << 32 | (block.getZ() >> 4) & 0xffffffffL;
            if (listener != null && chunkKey != lastDirty && world.isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)) {
                lastDirty = chunkKey;
                Set<Chunk> one = ConcurrentHashMap.newKeySet();
                one.add(world.getChunkAt(block.getX() >> 4, block.getZ() >> 4));
                listener.accept(one);
            }
            return true;
        }).at(TyphonWork.at(world, block.getX(), block.getZ())).withPriority(priority).named("v0 block"));
        updateRate();
    }

    // ── Query ──

    public long unprocessedCount() {
        return Math.max(0, pending.get());
    }

    public double getProcessedPerSecond() {
        updateRate();
        return processedPerSecond;
    }

    // ── Lifecycle ──

    /**
     * While the plugin is being disabled no task can be registered (the server throws), and none
     * would run: a block is set where it is asked for instead of being queued.
     */
    private static boolean cannotSchedule() {
        return TyphonPlugin.isShuttingdown || (TyphonPlugin.plugin != null && !TyphonPlugin.plugin.isEnabled());
    }

    /** The vent stops: the writes it queued and that are not done yet are dropped. */
    public void shutdown() {
        generation++;
    }

    // ── Rate tracking ──

    private synchronized void updateRate() {
        long now = System.currentTimeMillis();
        if (lastCalcTime == 0) {
            lastCalcTime = now;
            return;
        }
        long elapsedMs = now - lastCalcTime;
        if (elapsedMs >= 1000) {
            long counted = processedCount.getAndSet(0);
            processedPerSecond = counted / (elapsedMs / 1000.0);
            lastCalcTime = now;
        }
    }
}
