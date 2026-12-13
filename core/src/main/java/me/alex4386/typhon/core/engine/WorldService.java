package me.alex4386.typhon.core.engine;

import me.alex4386.typhon.core.job.StepBudget;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.world.WorldReads;

import java.util.Arrays;
import java.util.function.LongConsumer;

/**
 * Everything the subsurface engines want from the world itself, queued per chunk while they step and
 * performed by a thread that owns the chunk ({@link #serve}). This is what lets the simulation run on
 * a thread that owns no chunk (Folia's global tick) and never wait for one.
 *
 * <p>Three kinds of work: a bulk read of one section ({@link #requestSection}, answered through
 * {@link Engine#sectionObserved}), the surface of a chunk's columns and its climate
 * ({@link #requestSurface}, answered into the world's {@link SurfaceModel}), the columns the cached
 * reads were asked for while the simulation stepped, and the block writes and alterations queued in
 * the world's {@link BlockWriter}.
 *
 * <p>Work for a chunk that turns out not to be loaded is set aside and costs nothing until the host
 * says the chunk loaded ({@link #chunkLoaded}). Used under the world lock.
 */
public final class WorldService {
    private static final byte SURFACE = 1, CLIMATE = 2;
    /** Work units a bulk section read counts as against a {@link StepBudget}. */
    private static final int SECTION_UNITS = 32, SURFACE_UNITS = 8;

    private static final class Work {
        byte flags;
        long[] sections = new long[4];
        int n;
        boolean urgent, queued;

        void add(long sectionKey) {
            for (int i = 0; i < n; i++) if (sections[i] == sectionKey) return;
            if (n == sections.length) sections = Arrays.copyOf(sections, n * 2);
            sections[n++] = sectionKey;
        }

        boolean empty() {
            return flags == 0 && n == 0;
        }
    }

    private final WorldReads reads;
    private final SurfaceModel surface;
    private final EngineSet engines;
    private final BlockWriter writes;
    /** Chunks to serve, and chunks found unloaded that wait for {@link #chunkLoaded}. By {@code Keys.column} of the chunk. */
    private final Long2ObjectOpenHashMap<Work> ready = new Long2ObjectOpenHashMap<>(), waiting = new Long2ObjectOpenHashMap<>();
    private final LongArrayFIFOQueue urgent = new LongArrayFIFOQueue(), order = new LongArrayFIFOQueue();
    private final byte[] kinds = new byte[4096];
    private final float[] climate = new float[2];

    /** Most bulk section reads per tick ({@code water.scanSectionsPerTick}), and those done since {@link #newTick}. */
    private int sectionsPerTick = Integer.MAX_VALUE, readThisTick;

    /** A tick begins: at most {@code sectionsPerTick} sections are read from the world until the next one. */
    public void newTick(int sectionsPerTick) {
        this.sectionsPerTick = sectionsPerTick;
        readThisTick = 0;
    }

    private boolean limited() {
        return readThisTick >= sectionsPerTick;
    }

    /** Since construction: sections read, chunks whose surface was probed, chunks set aside as not loaded. */
    public long sectionsRead, surfacesRead, setAside;
    /** Wall time of the bulk reads, for the cost per section that benchmarks and diagnostics report. */
    public long readNanos;

    public WorldService(WorldReads reads, SurfaceModel surface, EngineSet engines) {
        this(reads, surface, engines, new BlockWriter());
    }

    public WorldService(WorldReads reads, SurfaceModel surface, EngineSet engines, BlockWriter writes) {
        this.reads = reads;
        this.surface = surface;
        this.engines = engines;
        this.writes = writes;
    }

    private Work work(long chunkKey, boolean urgentNow) {
        Work w = ready.get(chunkKey);
        if (w == null) {
            w = waiting.get(chunkKey);
            if (w != null) return w; // stays set aside until its chunk loads
            ready.put(chunkKey, w = new Work());
        }
        if (urgentNow && !w.urgent) {
            urgent.enqueue(chunkKey);
            w.urgent = true;
        } else if (!w.queued && !w.urgent) {
            order.enqueue(chunkKey);
            w.queued = true;
        }
        return w;
    }

    /**
     * Asks for a bulk read of a section. Asking again before it was served changes nothing.
     *
     * @param priority above 0 is served before everything that is not: a section an engine computes
     *                 with, or one whose blocks changed, before the walk that looks for caves
     */
    public void requestSection(long sectionKey, int priority) {
        work(Keys.column(Keys.sectionX(sectionKey), Keys.sectionZ(sectionKey)), priority > 0).add(sectionKey);
    }

    /** Asks for the surface (floor and standing water of the model's columns) and the climate of a chunk. */
    public void requestSurface(int chunkX, int chunkZ) {
        work(Keys.column(chunkX, chunkZ), false).flags |= SURFACE | CLIMATE;
    }

    /** Chunks with queued work that is not set aside: a host with region threads schedules one {@link #serve} for each. */
    public void pendingChunks(LongConsumer chunkKeys) {
        // such a host never calls serveAll: its order queues would only grow
        urgent.clear();
        order.clear();
        // the reads an engine computes with come before the cave walk: the tick's allowance of sections is theirs first
        for (var e : ready.long2ObjectEntrySet()) if (e.getValue().urgent) chunkKeys.accept(e.getLongKey());
        for (var e : ready.long2ObjectEntrySet()) if (!e.getValue().urgent) chunkKeys.accept(e.getLongKey());
        // chunks with nothing but writes or column reads: a chunk told twice is scheduled once by the host
        writes.pendingChunks(key -> {
            if (!ready.containsKey(key)) chunkKeys.accept(key);
        });
        reads.pendingChunks(key -> {
            if (!ready.containsKey(key) && !writes.pending(key)) chunkKeys.accept(key);
        });
    }

    /** Chunks to serve, and chunks whose work waits for them to load. */
    public int pending() {
        return ready.size();
    }

    public int waiting() {
        return waiting.size();
    }

    /** The host loaded a chunk (or a section of it): work set aside for it is due again. */
    public void chunkLoaded(int chunkX, int chunkZ) {
        if (waiting.isEmpty()) return;
        long key = Keys.column(chunkX, chunkZ);
        Work w = waiting.remove(key);
        if (w == null) return;
        w.queued = w.urgent = false;
        ready.put(key, w);
        order.enqueue(key);
        w.queued = true;
    }

    /**
     * Serves one chunk: performs its bulk reads, probes its surface columns and reads its climate.
     * The caller owns the chunk. What cannot be read because it is not loaded is set aside.
     */
    public void serve(int chunkX, int chunkZ, HostWorld world, StepBudget budget) {
        long key = Keys.column(chunkX, chunkZ);
        // writes first: what is read after them is what the world now holds. Writes the budget does not
        // reach wait for the next serve, and so do the chunk's reads
        if (!writes.flush(chunkX, chunkZ, world, budget)) {
            Work waitingWork = ready.get(key);
            if (waitingWork != null) {
                if (waitingWork.urgent) urgent.enqueue(key);
                else order.enqueue(key);
            }
            return;
        }
        if (reads.pendingColumns() > 0) reads.flushChunk(chunkX, chunkZ);
        Work w = ready.remove(key);
        if (w == null) return;
        w.queued = w.urgent = false;
        int min = world.minY(), max = world.maxY();
        if ((w.flags & CLIMATE) != 0 && world.climate((chunkX << 4) + 8, (chunkZ << 4) + 8, climate)) {
            surface.climate(chunkX, chunkZ, climate[0], climate[1]);
            w.flags &= ~CLIMATE;
        }
        if ((w.flags & SURFACE) != 0) {
            // the columns the surface model keeps: one per cell of SurfaceModel.CELL blocks
            int step = 1 << SurfaceModel.SHIFT, at = step >> 1, asked = 0;
            for (int dz = at; dz < 16; dz += step) {
                for (int dx = at; dx < 16; dx += step) {
                    int x = (chunkX << 4) + dx, z = (chunkZ << 4) + dz;
                    if (!reads.tell(x, z)) {
                        reads.invalidate(x, z);
                        reads.request(x, z, HostWorld.UNKNOWN);
                        asked++;
                    }
                }
            }
            reads.flushChunk(chunkX, chunkZ); // open columns reach the surface model through the reads' floor observer
            boolean any = asked == 0;
            for (int dz = at; dz < 16 && !any; dz += step)
                for (int dx = at; dx < 16 && !any; dx += step)
                    any = reads.state((chunkX << 4) + dx, (chunkZ << 4) + dz) != HostWorld.STATE_CLOSED;
            if (any) {
                w.flags &= ~SURFACE;
                surfacesRead++;
            }
            budget.work(SURFACE_UNITS);
        }
        int kept = 0;
        // once one section of the chunk is read, the rest asked for go too, past the tick's count of
        // sections (a host reads a chunk at a time: Paper takes a snapshot of the whole chunk), but
        // never past the time budget, which is read at every section: what the engines do with a
        // section they observe is not counted in work units
        boolean begun = false;
        for (int i = 0; i < w.n; i++) {
            long section = w.sections[i];
            int sy = Keys.sectionY(section);
            boolean outside = min != HostWorld.UNKNOWN && (sy << 4) + 15 < min || max != HostWorld.UNKNOWN && sy << 4 >= max;
            long start = System.nanoTime();
            if (outside) {
                Arrays.fill(kinds, (byte) BlockKind.AIR.ordinal()); // no block exists there, loaded or not
            } else if (begun && (budget.spent() || budget.remainingNanos() == 0) || !begun && (budget.spent() || limited()) || !world.readSection(chunkX, sy, chunkZ, kinds)) {
                w.sections[kept++] = section;
                continue;
            } else {
                begun = true;
                sectionsRead++;
                readThisTick++;
                readNanos += System.nanoTime() - start;
                budget.work(SECTION_UNITS);
            }
            engines.sectionObserved(section, kinds);
        }
        w.n = kept;
        if (w.empty()) return;
        if ((budget.spent() || limited()) && kept > 0 && world.loaded(chunkX, Keys.sectionY(w.sections[0]), chunkZ)) {
            // out of time, not out of world: due again
            ready.put(key, w);
            order.enqueue(key);
            w.queued = true;
        } else {
            waiting.put(key, w);
            setAside++;
        }
    }

    /**
     * Serves queued chunks, urgent ones first, until the budget is spent: for hosts with one world
     * thread. Writes that fill the budget in every serve (a large flow) do not keep the world unread:
     * a serve that read nothing else reads the first queued chunk's surface or one of its sections.
     */
    public void serveAll(HostWorld world, StepBudget budget) {
        long read = sectionsRead + surfacesRead;
        writes.flushAll(world, budget);
        reads.flushNow(budget);
        for (int n = urgent.size(); n > 0 && !budget.spent(); n--) {
            long key = urgent.dequeueLong();
            if (onlyLimited(key)) urgent.enqueue(key);
            else serve(Keys.columnX(key), Keys.columnZ(key), world, budget);
        }
        for (int n = order.size(); n > 0 && !budget.spent(); n--) {
            long key = order.dequeueLong();
            if (onlyLimited(key)) order.enqueue(key);
            else serve(Keys.columnX(key), Keys.columnZ(key), world, budget);
        }
        if (sectionsRead + surfacesRead == read) serveLeast(world);
    }

    /** The first queued chunk (urgent ones first) with a budget of its surface and one section; it goes to the back if more is left. */
    private void serveLeast(HostWorld world) {
        LongArrayFIFOQueue queue = !urgent.isEmpty() ? urgent : order;
        if (queue.isEmpty()) return;
        long key = queue.dequeueLong();
        if (onlyLimited(key)) {
            queue.enqueue(key);
            return;
        }
        // spent by the first section read, whether or not the surface came first: one section, never two
        serve(Keys.columnX(key), Keys.columnZ(key), world, StepBudget.ofUnits(SURFACE_UNITS + 1));
    }

    /** Whether a queued chunk waits for nothing but section reads that this tick has no allowance left for. */
    private boolean onlyLimited(long chunkKey) {
        if (!limited()) return false;
        Work w = ready.get(chunkKey);
        return w != null && w.flags == 0;
    }
}
