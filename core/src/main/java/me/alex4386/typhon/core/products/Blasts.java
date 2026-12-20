package me.alex4386.typhon.core.products;

import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.products.pdc.Walls;
import me.alex4386.typhon.core.products.pdc.Windows;
import me.alex4386.typhon.core.settings.GeoScale;

import java.util.ArrayDeque;

/**
 * The air blasts of a world's explosions (products plan P17d): a Vulcanian plug failure and the phreatomagmatic explosions
 * that reach the air. Each one is a hemispherical surface burst ({@link BlastWave}) at the vent.
 *
 * <ul>
 * <li>Players and mobs: the blast is handed to the host ({@link #drain}), which looks at the bodies near its players and
 * applies {@link BlastHarm} on the thread that owns each (Folia: the player's scheduler).</li>
 * <li>Glass, doors and masonry players placed ({@link Windows}): looked at chunk by chunk within the blast's reach in the
 * products budget; what breaks ({@link BlastHarm#breaks}) gets {@link Alteration#WRECK} through the {@link BlockWriter#ALTER}
 * class. Its debris is not booked into the deposits (flag: shards and rubble are small beside a density current's).</li>
 * <li>All at once: the arrival time is kept on the event (for sounds, P28), the effects are not delayed (flag).</li>
 * <li>Nothing stands in the wave's way: terrain does not shadow it (flag).</li>
 * </ul>
 * Not saved: a blast is over within its step.
 */
public final class Blasts {
    /**
     * A blast for the host.
     *
     * @param x,y,z the burst: the block over the vent
     * @param energyJ the energy in its air blast
     * @param tntKg its TNT equivalent
     * @param metresPerBlock metres a block stands for above the ground (across and up)
     * @param clockS the world's clock when it went off
     */
    public record Event(int x, int y, int z, double energyJ, double tntKg, double metresPerBlock, double clockS) {
        /** How far it reaches (blocks): where its scaled range passes {@link BlastWave#Z_MAX}. */
        public double reachBlocks() {
            return metresPerBlock > 0 ? BlastWave.reachM(tntKg) / metresPerBlock : 0;
        }

        /** The range (m) of a point (dx, dy, dz) blocks from the burst. */
        public double rangeM(double dx, double dy, double dz) {
            return Math.sqrt(dx * dx + dy * dy + dz * dz) * metresPerBlock;
        }

        /** The blast at (dx, dy, dz) blocks from the burst, or null where it does not reach. */
        public BlastWave.Wave at(double dx, double dy, double dz) {
            return BlastWave.at(rangeM(dx, dy, dz), tntKg);
        }
    }

    /** Where the host takes the blasts from ({@link #drain}). */
    @FunctionalInterface
    public interface Sink {
        void blast(Event e);
    }

    /** Blasts kept for the host at most; the oldest go first (a swarm of small ones must not grow without end). Chosen. */
    public static final int MAX_TOLD = 64;

    private final ArrayDeque<Event> told = new ArrayDeque<>();
    /** Blasts whose reach is still looked over for windows, and the chunks left of the first. */
    private final ArrayDeque<Event> scanning = new ArrayDeque<>();
    private final LongArrayList chunks = new LongArrayList();
    private int nextChunk;
    /** WRECK waiting for the writer's allowance: x, y, z. */
    private final IntArrayFIFOQueue wrecks = new IntArrayFIFOQueue();
    /** Blocks with a WRECK queued here, packed ({@link #pack}). */
    private final LongOpenHashSet queued = new LongOpenHashSet();
    private BlockWriter writer;
    private Windows windows;

    /** Blasts so far, those dropped before a host took them, glass and other blocks broken (WRECK queued). Not saved. */
    public long blasts, dropped, windowsBroken, wallsBroken;

    /** Queues what breaks for {@code writer}'s {@link BlockWriter#ALTER} class. */
    public void writer(BlockWriter writer) {
        this.writer = writer;
    }

    /** The glass, doors and masonry players placed. */
    public void windows(Windows windows) {
        this.windows = windows;
    }

    /**
     * An explosion at depth {@code depthM} below the ground over it (0 at the surface) with energy {@code energyJ}: its air
     * blast is {@link BlastWave#airShare} of it, at (x, y, z).
     *
     * @param harm whether bodies are told of it ({@code effects.blastHarm})
     * @param glass whether it breaks what players placed ({@code effects.blastGlass})
     */
    public void blast(int x, int y, int z, double energyJ, double depthM, GeoScale scale, double clockS, boolean harm, boolean glass) {
        double air = energyJ * BlastWave.airShare(depthM, energyJ);
        double tnt = BlastWave.tntKg(air);
        if (!(tnt > 0) || scale == null) return;
        Event e = new Event(x, y, z, air, tnt, scale.metresPerBlock(), clockS);
        blasts++;
        if (harm) {
            if (told.size() >= MAX_TOLD) {
                told.poll();
                dropped++;
            }
            told.add(e);
        }
        if (glass && windows != null && writer != null && windows.columns() > 0) scanning.add(e);
    }

    /** Hands every blast since the last drain to the host, oldest first. Under the world lock. */
    public void drain(Sink sink) {
        while (!told.isEmpty()) sink.blast(told.poll());
    }

    /** Blasts waiting for a host. */
    public int told() {
        return told.size();
    }

    /** Blasts whose windows are still looked at, and WRECK not handed to the writer yet. */
    public int pending() {
        return scanning.size() + wrecks.size() / 3;
    }

    /** Looks over the reach of the waiting blasts for windows, chunk by chunk, and hands what breaks to the writer. */
    public void step(StepBudget budget) {
        while (!scanning.isEmpty() && !budget.spent()) {
            Event e = scanning.peek();
            if (nextChunk == 0 && chunks.isEmpty()) {
                int r = (int) Math.ceil(e.reachBlocks());
                windows.chunksWithin((e.x() - r) >> 4, (e.x() + r) >> 4, (e.z() - r) >> 4, (e.z() + r) >> 4, chunks);
                budget.work(1);
            }
            while (nextChunk < chunks.size() && !budget.spent()) {
                current = e;
                windows.columnsOf(chunks.getLong(nextChunk++), look);
                budget.work(1);
            }
            if (nextChunk >= chunks.size()) {
                scanning.poll();
                chunks.clear();
                nextChunk = 0;
            }
        }
        hand(budget);
    }

    private Event current;
    private final Windows.ColumnVisitor look = this::column;

    /** The blocks of one column under {@link #current}'s blast. */
    private void column(int x, int z, int[] entries) {
        Event e = current;
        int dx = e.x() - x, dz = e.z() - z;
        // the face that looks toward the burst, along the larger of the two steps (flag: oblique incidence is taken as head on)
        int toward = dx == 0 && dz == 0 ? 0 : Math.abs(dx) >= Math.abs(dz) ? (dx > 0 ? Windows.EAST : Windows.WEST) : (dz > 0 ? Windows.SOUTH : Windows.NORTH);
        for (int entry : entries) {
            int y = Windows.y(entry), faces = Windows.faces(entry), kind = Windows.kind(entry);
            if (faces == 0) continue;
            BlastWave.Wave w = e.at(x - e.x(), y - e.y(), z - e.z());
            if (w == null) continue;
            boolean facing = toward == 0 || (faces & toward) != 0;
            if (!BlastHarm.breaks(kind, w, facing)) continue;
            if (!queued.add(pack(x, y, z))) continue;
            wrecks.enqueue(x);
            wrecks.enqueue(y);
            wrecks.enqueue(z);
            if (Walls.glass(kind)) windowsBroken++;
            else wallsBroken++;
        }
    }

    /** Hands the waiting WRECK to the writer, as many as the {@link BlockWriter#ALTER} class may queue this tick. */
    private void hand(StepBudget budget) {
        if (writer == null || wrecks.isEmpty()) return;
        int room = writer.allowance(BlockWriter.ALTER);
        while (room > 0 && !wrecks.isEmpty() && !budget.spent()) {
            int x = wrecks.dequeueInt(), y = wrecks.dequeueInt(), z = wrecks.dequeueInt();
            queued.remove(pack(x, y, z));
            writer.alter(BlockWriter.ALTER, x, y, z, Alteration.WRECK.ordinal());
            room--;
            budget.work(1);
        }
        if (!wrecks.isEmpty()) writer.unmet(BlockWriter.ALTER, wrecks.size() / 3);
    }

    private static long pack(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (y & 0xFFF); // x, z within ±2^25, y within ±2^11
    }
}
