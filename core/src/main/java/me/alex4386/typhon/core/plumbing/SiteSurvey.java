package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.water.CaveObserver;

import java.util.List;

/**
 * Where Gaia puts a volcano, and what it is fed with. Candidates are the lava pockets the cave
 * observer found in loaded chunks: an elevated lava-filled cave raises the score, as does distance
 * from the sites that exist. The best candidate wins, ties by coordinate order. Which supply and
 * composition a site gets is world generation: one draw from a hash of the seed and the site's
 * coordinates, made once per site and never per event.
 */
public final class SiteSurvey {
    private SiteSurvey() {}

    /** Distance from other sites counts up to this many blocks, at one point per {@link #DISTANCE_BLOCKS_PER_POINT}. */
    static final double MAX_DISTANCE_BLOCKS = 2048, DISTANCE_BLOCKS_PER_POINT = 64;

    public record Candidate(int x, int y, int z, double score) {}

    /**
     * @param sites x and z of the sites that exist, alternating
     * @param lavaLevelY the world's lava level (the top of the deep melt); a pocket at or below it is no elevated cave
     * @param centreX the middle of the searched square, and half its side (blocks)
     * @return the best candidate in the square, or null if no pocket lies in it
     */
    public static Candidate best(List<CaveObserver.LavaPocket> pockets, int[] sites, int lavaLevelY, int centreX, int centreZ, int radius) {
        Candidate best = null;
        for (CaveObserver.LavaPocket p : pockets) {
            if (Math.abs((long) p.x() - centreX) > radius || Math.abs((long) p.z() - centreZ) > radius) continue;
            double nearest = MAX_DISTANCE_BLOCKS;
            for (int i = 0; i + 1 < sites.length; i += 2) nearest = Math.min(nearest, Math.hypot(sites[i] - p.x(), sites[i + 1] - p.z()));
            double score = Math.log1p(p.blocks()) * Math.max(0, p.y() - lavaLevelY) + nearest / DISTANCE_BLOCKS_PER_POINT;
            if (best == null || score > best.score || score == best.score && (p.x() < best.x || p.x() == best.x && p.z() < best.z))
                best = new Candidate(p.x(), p.y(), p.z(), score);
        }
        return best;
    }

    /**
     * Where Gaia puts its next volcano: the best of all observed pockets that lie at least
     * {@code spacingBlocks} from every site, or null if no pocket does (the host then falls back to a
     * column drawn from the seed, {@link #draw}).
     */
    public static Candidate choose(List<CaveObserver.LavaPocket> pockets, int[] sites, int lavaLevelY, int spacingBlocks) {
        java.util.ArrayList<CaveObserver.LavaPocket> free = new java.util.ArrayList<>();
        outer:
        for (CaveObserver.LavaPocket p : pockets) {
            for (int i = 0; i + 1 < sites.length; i += 2) if (Math.hypot(sites[i] - p.x(), sites[i + 1] - p.z()) < spacingBlocks) continue outer;
            free.add(p);
        }
        return best(free, sites, lavaLevelY, 0, 0, Integer.MAX_VALUE);
    }

    /** A number in [0, 1) that the seed and a column (or any two integers) give, one per stream: world generation, never per event. */
    public static double draw(long seed, int x, int z, int stream) {
        return unit(seed, x, z, stream);
    }

    private static double unit(long seed, int x, int z, int stream) {
        long h = seed ^ x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL ^ stream * 0x165667B19E3779F9L;
        h = (h ^ h >>> 30) * 0xBF58476D1CE4E5B9L;
        h = (h ^ h >>> 27) * 0x94D049BB133111EBL;
        h ^= h >>> 31;
        return (h >>> 11) * 0x1.0p-53;
    }

    /** The magma a site at a column is fed with: basalt to andesite at its liquidus, with its volatiles. A boundary condition. */
    public static Magma supplyMagma(long seed, int x, int z) {
        double silica = 48 + 12 * unit(seed, x, z, 1), water = 0.3 + 2.7 * unit(seed, x, z, 2) * Magma.felsic(silica + 20);
        double co2 = 0.05 + 0.3 * unit(seed, x, z, 3), sulfur = 0.05 + 0.15 * unit(seed, x, z, 4);
        return new Magma(silica, PhaseModel.liquidusC(silica, water), water, co2, sulfur, 0);
    }

    /** The supply of a site (m³/s): 0.01 to 0.3, log-uniform. A boundary condition. */
    public static double supplyM3PerS(long seed, int x, int z) {
        return 0.01 * Math.pow(30, unit(seed, x, z, 5));
    }
}
