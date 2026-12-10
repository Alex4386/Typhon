package me.alex4386.typhon.core.engine;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongIterator;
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
 * ({@link #requestSurface}, answered into the world's {@link SurfaceModel}). Block writes join in the
 * expression step.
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
    /** Chunks to serve, and chunks found unloaded that wait for {@link #chunkLoaded}. By {@code Keys.column} of the chunk. */
    private final Long2ObjectOpenHashMap<Work> ready = new Long2ObjectOpenHashMap<>(), waiting = new Long2ObjectOpenHashMap<>();
    private final LongArrayFIFOQueue urgent = new LongArrayFIFOQueue(), order = new LongArrayFIFOQueue();
    private final byte[] kinds = new byte[4096];
    private final float[] climate = new float[2];

    /** Since construction: sections read, chunks whose surface was probed, chunks set aside as not loaded. */
    public long sectionsRead, surfacesRead, setAside;
    /** Wall time of the bulk reads, for the cost per section that benchmarks and diagnostics report. */
    public long readNanos;

    public WorldService(WorldReads reads, SurfaceModel surface, EngineSet engines) {
        this.reads = reads;
        this.surface = surface;
        this.engines = engines;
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
     * @param priority above 0 is served before everything that is not (a viewer is near)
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
        for (LongIterator it = ready.keySet().iterator(); it.hasNext(); ) chunkKeys.accept(it.nextLong());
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
                    if (reads.cached(x, z) && reads.state(x, z) == HostWorld.STATE_OPEN) {
                        surface.observe(x, z, reads.floorY(x, z, HostWorld.UNKNOWN), reads.water(x, z) > 0);
                    } else {
                        reads.invalidate(x, z);
                        reads.request(x, z, HostWorld.UNKNOWN);
                        asked++;
                    }
                }
            }
            reads.flush(); // open columns reach the surface model through the reads' floor observer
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
        for (int i = 0; i < w.n; i++) {
            long section = w.sections[i];
            int sy = Keys.sectionY(section);
            boolean outside = min != HostWorld.UNKNOWN && (sy << 4) + 15 < min || max != HostWorld.UNKNOWN && sy << 4 >= max;
            long start = System.nanoTime();
            if (outside) {
                Arrays.fill(kinds, (byte) BlockKind.AIR.ordinal()); // no block exists there, loaded or not
            } else if (budget.spent() || !world.readSection(chunkX, sy, chunkZ, kinds)) {
                w.sections[kept++] = section;
                continue;
            } else {
                sectionsRead++;
                readNanos += System.nanoTime() - start;
                budget.work(SECTION_UNITS);
            }
            engines.sectionObserved(section, kinds);
        }
        w.n = kept;
        if (w.empty()) return;
        if (budget.spent() && kept > 0 && world.loaded(chunkX, Keys.sectionY(w.sections[0]), chunkZ)) {
            // out of time, not out of world: due again
            ready.put(key, w);
            order.enqueue(key);
            w.queued = true;
        } else {
            waiting.put(key, w);
            setAside++;
        }
    }

    /** Serves queued chunks, urgent ones first, until the budget is spent: for hosts with one world thread. */
    public void serveAll(HostWorld world, StepBudget budget) {
        for (int n = urgent.size(); n > 0 && !budget.spent(); n--) {
            long key = urgent.dequeueLong();
            serve(Keys.columnX(key), Keys.columnZ(key), world, budget);
        }
        for (int n = order.size(); n > 0 && !budget.spent(); n--) {
            long key = order.dequeueLong();
            serve(Keys.columnX(key), Keys.columnZ(key), world, budget);
        }
    }
}
