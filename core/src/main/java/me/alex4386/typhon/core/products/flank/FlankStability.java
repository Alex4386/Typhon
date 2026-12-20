package me.alex4386.typhon.core.products.flank;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.settings.GeoScale;

/**
 * The flank stability of a world's volcanoes (products plan P22b): for each volcano that asks, the lowest factor of
 * safety of every column of its ground, the critical surface and the least stable surfaces of each flank, found by
 * {@link FlankSearch} off the world's thread.
 *
 * <p>A search goes through the products' {@link Solvers}: its inputs are copied on the world's thread in budgeted
 * pieces ({@link FlankSnapshot}), it runs on a worker, and its result is swapped in through the apply queue. One search
 * per volcano is in flight; a request while one runs, or while one is already waiting, is merged into the waiting one
 * and served once the running search is done. Nothing asks yet: re-testing on change is P22c.
 *
 * <p>Used on the world's thread only.
 */
public final class FlankStability {
    /** What the search reads of the world. */
    public interface World {
        /** A volcano by uid, or null where it is gone. */
        Volcano volcano(long uid);

        /** Top of the ground at a column (blocks, the floor block's Y + 1); NaN where not known. */
        double surfaceY(int x, int z);

        /**
         * What the ground of a column is made of and holds, into {@code out} (reset to dry, strengthless ground):
         * strength and weight at the base, the water table and any pore pressure beyond it.
         *
         * @param groundM elevation of the column's ground (m)
         * @param reliefM relief of the edifice (m): the slope height H of the Hoek–Brown slope strength
         */
        void inputs(long uid, int x, int z, double groundM, double reliefM, ColumnInputs out);
    }

    /** A volcano as the search sees it: its vent and its scale. */
    public record Volcano(int ventX, int ventZ, GeoScale scale) {}

    /** One column's inputs ({@link FlankColumns}'s per-column fields). */
    public static final class ColumnInputs {
        public double cohesionPa, tanPhi, unitWeight, piezometricM, extraPorePa;

        void reset() {
            cohesionPa = tanPhi = unitWeight = extraPorePa = 0;
            piezometricM = Double.NaN;
        }
    }

    /** A volcano's last search as applied: where its grid lies in blocks and what the search found. */
    public static final class Map {
        public final long uid;
        /** The grid's lower corner (blocks), the width of its columns (blocks) and their number on a side. */
        public final int originX, originZ, cellBlocks, n;
        public final GeoScale scale;
        /** Footprint radius (blocks) and relief (m) the search covered. */
        public final int footprintBlocks;
        public final double reliefM;
        /** What the search found; null where the volcano has no footprint to search. */
        public final FlankSearch.Result result;

        Map(FlankSnapshot s, FlankSearch.Result result) {
            uid = s.uid;
            originX = s.originX;
            originZ = s.originZ;
            cellBlocks = s.cellBlocks;
            n = s.n;
            scale = s.scale;
            footprintBlocks = s.footprintBlocks;
            reliefM = s.reliefM;
            this.result = result;
        }

        /** The lowest F at a block column; NaN outside the grid or where no surface was valid. */
        public double minF(int x, int z) {
            if (result == null) return Double.NaN;
            int i = Math.floorDiv(x - originX, cellBlocks), j = Math.floorDiv(z - originZ, cellBlocks);
            if (i < 0 || j < 0 || i >= n || j >= n) return Double.NaN;
            return result.minF[i + j * n];
        }
    }

    /** The source a volcano's search runs and is applied under. */
    private record Source(FlankStability owner, long uid) {}

    private final class Applied implements ApplyQueue.Result {
        final Map map;

        Applied(Map map) {
            this.map = map;
        }

        @Override
        public Object source() {
            return new Source(FlankStability.this, map.uid);
        }

        @Override
        public ApplyQueue.Result merge(ApplyQueue.Result later) {
            return later; // the later search read the later ground
        }

        @Override
        public boolean apply(StepBudget budget) {
            maps.put(map.uid, map);
            applied++;
            budget.work(1);
            return true;
        }
    }

    private final Solvers solvers;
    private final World world;
    private final LongLinkedOpenHashSet waiting = new LongLinkedOpenHashSet();
    private final Long2ObjectOpenHashMap<Map> maps = new Long2ObjectOpenHashMap<>();
    /** Requests made, merged into one waiting or running, searches started, results applied, requests of volcanoes gone. */
    public long requests, merged, started, applied, gone;

    public FlankStability(Solvers solvers, World world) {
        this.solvers = solvers;
        this.world = world;
    }

    /** Asks for a search of a volcano's flanks; merged with one waiting or running. */
    public void request(long uid) {
        requests++;
        if (!waiting.add(uid) || solvers.busy(new Source(this, uid))) merged++;
    }

    /** Whether a search of the volcano waits or runs. */
    public boolean busy(long uid) {
        return waiting.contains(uid) || solvers.busy(new Source(this, uid));
    }

    /** The volcano's last search as applied, or null. */
    public Map map(long uid) {
        return maps.get(uid);
    }

    /** Forgets a volcano (deleted). */
    public void forget(long uid) {
        waiting.remove(uid);
        maps.remove(uid);
    }

    /** Starts the waiting searches whose volcano has none in flight; their snapshots then go on in the solvers' steps. */
    public void step(StepBudget budget) {
        if (waiting.isEmpty()) return;
        long[] uids = waiting.toLongArray();
        for (long uid : uids) {
            if (budget.spent()) return;
            Source source = new Source(this, uid);
            if (solvers.busy(source)) continue;
            Volcano v = world.volcano(uid);
            waiting.remove(uid);
            budget.work(1);
            if (v == null) {
                gone++;
                continue;
            }
            FlankSnapshot snapshot = new FlankSnapshot(uid, v.ventX(), v.ventZ(), v.scale(), world);
            solvers.submit(source, snapshot, FlankStability.this::compute);
            started++;
        }
    }

    /** The search, on a worker: reads only the snapshot. */
    private ApplyQueue.Result compute(FlankSnapshot s) {
        FlankColumns g = s.columns();
        FlankSearch.Result result = null;
        if (g != null) {
            double mpb = s.scale.metresPerBlock(), r = s.footprintBlocks * mpb;
            result = new FlankSearch().search(g, (s.ventX + 0.5) * mpb, (s.ventZ + 0.5) * mpb, Math.PI * r * r);
        }
        return new Applied(new Map(s, result));
    }
}
