package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.TephraFall;
import me.alex4386.typhon.core.platform.Keys;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.Collection;

/**
 * Ash in the air near the ground where players are (products plan P9, decision D30): how far one sees through
 * it and how much of it is fine enough to breathe in deep (PM10). The tephra's airborne layers give the
 * concentration of each size class ({@link Tephra#air}); this turns it into an extinction coefficient and a
 * visibility, and publishes per chunk to the lock-free {@link FieldView}, where the hosts paint the ash-fog
 * biome and work out what players breathe.
 *
 * <p>Physics:
 * <ul>
 * <li>A grain much larger than the wavelength of light takes out twice its cross-section ({@link #Q_EXT}), so a
 * mass concentration C of grains of diameter d and density ρ has an extinction coefficient
 * σ = 3 Q C / (2 ρ d).
 * <li>The meteorological optical range is the path that leaves 5 % of a beam: MOR = ln(1/0.05) / σ (WMO-No. 8,
 * 2018, vol. I, eq. 9.6).
 * <li>PM10: the part of each one-φ class finer than 10 µm, taken as spread evenly over the class in φ.
 * </ul>
 *
 * <p>The fog levels are the ash-fog biomes of the built-in datapack: each ends the fog at its
 * {@link #FOG_END_BLOCKS} distance. A chunk gets the level whose end is the shortest that is still no shorter
 * than its visibility in blocks (the world's metres per block): the fog shown never hides more than the ash does.
 *
 * <p>Chunks within each player's view are sampled round robin within the products engine's budget; a chunk
 * whose ash is gone is cleared. On the world thread.
 */
public final class AshAir {
    /** What the sampler reads of the world. */
    public interface World {
        /** The players, where they are and how far they see. */
        Collection<DisplayViewer> viewers();

        /** Real metres one block stands for at a column (the surface scale). */
        double metresPerBlock(int x, int z);
    }

    /**
     * Extinction efficiency of grains much larger than the wavelength: 2, the geometric-optics limit (the
     * "extinction paradox"; Bohren &amp; Huffman 1983, van de Hulst 1957; flagged <b>verify</b>, not read). Ash of
     * φ 8 (4 µm) has a size parameter π d / λ of about 23 at 550 nm.
     */
    public static final double Q_EXT = 2;
    /** ln(1/0.05): the WMO's 5 % threshold of the meteorological optical range (WMO-No. 8, eq. 9.6). */
    public static final double MOR_LN = Math.log(20);
    /** φ of 10 µm: −log2(0.01 mm). */
    public static final double PM10_PHI = -Math.log(0.01) / Math.log(2);
    /**
     * Fog end distances (blocks) of the ash-fog levels 1 to 4, the datapack's biomes. A presentation choice
     * (flagged): four steps of about a factor of three, from a little under vanilla's default render distance
     * down to a few blocks.
     */
    public static final float[] FOG_END_BLOCKS = {128, 48, 16, 6};
    public static final int LEVELS = FOG_END_BLOCKS.length;

    /** Extinction coefficient (1/m) of grains of diameter d (m) and density ρ (kg/m³) at C kg/m³. */
    public static double extinctionPerM(double kgPerM3, double diameterM, double density) {
        if (!(kgPerM3 > 0) || !(diameterM > 0) || !(density > 0)) return 0;
        return 3 * Q_EXT * kgPerM3 / (2 * density * diameterM);
    }

    /** Meteorological optical range (m) for an extinction coefficient; infinite for none. */
    public static double visibilityM(double extinctionPerM) {
        return extinctionPerM > 0 ? MOR_LN / extinctionPerM : Double.POSITIVE_INFINITY;
    }

    /** Share of a tephra class finer than 10 µm: of a one-φ bin, the part past φ 6.64; none of the aggregates. */
    public static double pm10Share(int cls) {
        if (cls < 0 || cls >= TephraFall.BINS) return 0;
        return Math.clamp(TephraFall.phi(cls) + 0.5 - PM10_PHI, 0, 1);
    }

    /** The fog level (0 for none) of a visibility: the count of fog ends no shorter than it, in blocks. */
    public static int fogLevel(double visibilityM, double metresPerBlock) {
        double blocks = visibilityM / metresPerBlock;
        int level = 0;
        for (float end : FOG_END_BLOCKS) if (blocks <= end) level++;
        return level;
    }

    /** Most chunks around one player that are watched: the view distance's square, capped at 32 chunks each way. */
    static final int MAX_RADIUS_CHUNKS = 32;

    private final Tephra tephra;
    private final FieldView view;
    private final World world;
    private final double[] sample = new double[Tephra.AIR_SLOTS];
    private final LongArrayList watch = new LongArrayList();
    private final LongOpenHashSet watched = new LongOpenHashSet();
    /** Chunks published with ash in the air. */
    private final LongOpenHashSet published = new LongOpenHashSet();
    private int cursor;
    /** Chunks sampled since this was made. */
    public long sampled;

    public AshAir(Tephra tephra, FieldView view, World world) {
        this.tephra = tephra;
        this.view = view;
        this.world = world;
    }

    /** Samples the next chunks within the budget, at least one; a new round starts where the last one ended. */
    public void step(StepBudget budget) {
        if (cursor >= watch.size()) round();
        int cost = 1 + tephra.pending();
        boolean first = true;
        while (cursor < watch.size()) {
            if (!first && budget.spent()) break;
            first = false;
            long key = watch.getLong(cursor++);
            sample(Keys.columnX(key), Keys.columnZ(key));
            budget.work(cost);
        }
    }

    /** The chunks of the next round: around every player, near ones first, and those still published to clear them. */
    private void round() {
        watch.clear();
        watched.clear();
        cursor = 0;
        if (tephra.pending() > 0) {
            for (DisplayViewer v : world.viewers()) {
                int cx = (int) Math.floor(v.x()) >> 4, cz = (int) Math.floor(v.z()) >> 4;
                int r = Math.min(MAX_RADIUS_CHUNKS, (v.viewBlocks() + 15) >> 4);
                for (int ring = 0; ring <= r; ring++) {
                    for (int dz = -ring; dz <= ring; dz++) {
                        for (int dx = -ring; dx <= ring; dx++) {
                            if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                            long key = Keys.column(cx + dx, cz + dz);
                            if (watched.add(key)) watch.add(key);
                        }
                    }
                }
            }
        }
        var it = published.iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            if (watched.add(key)) watch.add(key);
        }
    }

    private void sample(int cx, int cz) {
        int x = (cx << 4) + 8, z = (cz << 4) + 8;
        tephra.air(x, z, sample);
        sampled++;
        long key = Keys.column(cx, cz);
        if (!(sample[Tephra.AIR_KG] > 0)) {
            if (published.remove(key)) view.air(cx, cz, null);
            return;
        }
        double visibility = visibilityM(sample[Tephra.AIR_EXTINCTION]);
        FieldView.Air air = new FieldView.Air(fogLevel(visibility, world.metresPerBlock(x, z)), (float) sample[Tephra.AIR_KG],
                (float) sample[Tephra.AIR_PM10], (float) visibility);
        published.add(key);
        view.air(cx, cz, air);
    }

    /** Clears everything published: the world closes. */
    public void close() {
        for (long key : published) view.air(Keys.columnX(key), Keys.columnZ(key), null);
        published.clear();
        watch.clear();
        watched.clear();
        cursor = 0;
    }
}
