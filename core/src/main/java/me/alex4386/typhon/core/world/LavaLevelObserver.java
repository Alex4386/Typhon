package me.alex4386.typhon.core.world;

import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.WorldFile;

/**
 * Finds the level of the lava that fills the bottom of a world, by looking at loaded blocks. The
 * underground scale is derived from it ({@code scale.underground}), so it is never a constant.
 *
 * <p>The work is bounded: at most {@link #MAX_READS} blocks are read, whatever the depth of the
 * world, the columns are sampled spread over the whole area from the first on, and the search ends
 * as soon as one level clearly leads. Lava within {@link Settings#MIN_UNDERGROUND_BLOCKS} of sea
 * level is not the world's bottom lava (the Nether's ocean lies one block under its sea level) and
 * is not looked at.
 */
public final class LavaLevelObserver {
    private LavaLevelObserver() {}

    /** Columns looked at, at most. */
    public static final int MAX_COLUMNS = 4096;
    /** Columns that have to agree on a level. */
    public static final int MIN_AGREEING = 8;
    /** Distance between sampled columns (blocks): 4096 columns cover 256×256 blocks. */
    public static final int STRIDE = 4;
    /** How far below sea level a world without a bottom is searched (blocks). */
    public static final int UNBOUNDED_DEPTH = 4096;
    /** Blocks read by one observation, at most: about what a vanilla overworld needs for every column. */
    public static final int MAX_READS = 1 << 19;
    /** Votes for one level, two thirds of all votes cast so far, that end the search early. */
    public static final int CLEAR_LEAD = 64;
    /** Sampled columns that had loaded blocks to read from which "there is no lava level here" is an answer worth remembering. */
    public static final int ENOUGH_COLUMNS = 256;

    /**
     * What one look found.
     *
     * @param levelY the Y of the top lava block, or {@link HostWorld#UNKNOWN}
     * @param columnsRead sampled columns in which at least one block could be read
     * @param reads blocks read
     */
    public record Observation(int levelY, int columnsRead, int reads) {
        /** No level, although there was enough to look at: looking again at the same place will not find one either. */
        public boolean nothingThere() {
            return levelY == HostWorld.UNKNOWN && (columnsRead >= ENOUGH_COLUMNS || reads >= MAX_READS);
        }
    }

    /** What the host says about a world, with the lava level not observed yet. */
    public static WorldProfile profile(HostWorld world) {
        return new WorldProfile(known(world.minY()), known(world.maxY()), known(world.seaLevel()), WorldProfile.UNKNOWN);
    }

    private static int known(int y) {
        return y == HostWorld.UNKNOWN ? WorldProfile.UNKNOWN : y;
    }

    /**
     * Looks for the lava level in the loaded sections around a position: in each sampled column the
     * highest lava block, at least {@link Settings#MIN_UNDERGROUND_BLOCKS} below sea level, that has
     * something other than lava above it. The level is the Y most columns agree on, if at least
     * {@link #MIN_AGREEING} and a third of those that found lava do.
     *
     * @return the Y of the top lava block, or {@link HostWorld#UNKNOWN}
     */
    public static int observe(HostWorld world, int centreX, int centreZ) {
        return look(world, centreX, centreZ).levelY();
    }

    /** {@link #observe(HostWorld, int, int)}, with what it cost: a {@link Scan} run to its end at once (tests, and hosts before any tick). */
    public static Observation look(HostWorld world, int centreX, int centreZ) {
        Scan scan = new Scan(world, centreX, centreZ);
        StepBudget unlimited = StepBudget.unlimited();
        while (!scan.step(unlimited)) {
            // an unlimited budget finishes it in one call
        }
        return scan.result();
    }

    /**
     * One look as a resumable job: it reads whole columns while the budget lasts and goes on with the
     * next column in the next call, so a look of up to {@link #MAX_READS} blocks is spread over ticks.
     * The columns, their order and the vote rule are those of {@link #look}, whatever the budget.
     * It reads the world, so it is stepped where the world is served, by the thread that owns it.
     */
    public static final class Scan implements ResumableJob<Observation> {
        private final HostWorld world;
        private final int centreX, centreZ, bottom, top, side, columns;
        private final Int2IntOpenHashMap votes = new Int2IntOpenHashMap();
        private final int[] reads = new int[1];
        private int total, columnsRead, n, k;
        private Observation result;

        public Scan(HostWorld world, int centreX, int centreZ) {
            this.world = world;
            this.centreX = centreX;
            this.centreZ = centreZ;
            int sea = world.seaLevel();
            this.side = (int) Math.sqrt(MAX_COLUMNS);
            this.columns = side * side;
            if (sea == HostWorld.UNKNOWN) {
                bottom = top = 0;
                result = new Observation(HostWorld.UNKNOWN, 0, 0);
            } else {
                bottom = world.minY() != HostWorld.UNKNOWN ? world.minY() : sea - UNBOUNDED_DEPTH;
                top = sea - Settings.MIN_UNDERGROUND_BLOCKS;
            }
        }

        @Override
        public boolean step(StepBudget budget) {
            if (result != null) return true;
            // every 1571st column of the grid (coprime to its size): the first hundred already cover the whole area
            do {
                if (n >= columns || reads[0] >= MAX_READS) {
                    result = settle();
                    return true;
                }
                int x = centreX + (k / side - side / 2) * STRIDE, z = centreZ + (k % side - side / 2) * STRIDE;
                n++;
                k = (k + 1571) % columns;
                int before = reads[0];
                int y = topLava(world, x, z, bottom, top, reads);
                // a block read is a few hundred ns: about three to a work unit
                budget.work(1 + (reads[0] - before) / 3);
                if (reads[0] > before) columnsRead++;
                if (y == HostWorld.UNKNOWN) continue;
                total++;
                int count = votes.addTo(y, 1) + 1;
                if (count >= CLEAR_LEAD && count * 3 >= total * 2) {
                    result = new Observation(y, columnsRead, reads[0]);
                    return true;
                }
            } while (!budget.spent());
            return false;
        }

        private Observation settle() {
            int best = HostWorld.UNKNOWN, count = 0;
            for (Int2IntMap.Entry e : votes.int2IntEntrySet()) {
                // on a tie the lower level: lakes above the aquifer are the exception
                if (e.getIntValue() > count || e.getIntValue() == count && e.getIntKey() < best) {
                    best = e.getIntKey();
                    count = e.getIntValue();
                }
            }
            // scattered springs at many heights are not a level
            boolean agreed = count >= MIN_AGREEING && count * 3 >= total;
            return new Observation(agreed ? best : HostWorld.UNKNOWN, columnsRead, reads[0]);
        }

        @Override
        public Observation result() {
            return result;
        }

        public int centreX() {
            return centreX;
        }

        public int centreZ() {
            return centreZ;
        }

        /** The 256-block square it looks at. */
        public long square() {
            return Keys.column(centreX >> Keys.REGION_SHIFT, centreZ >> Keys.REGION_SHIFT);
        }

        @Override
        public String name() {
            return "lava level";
        }
    }

    /** Highest lava block in [bottom, top) with a block that is not lava above it, in loaded sections only. */
    private static int topLava(HostWorld world, int x, int z, int bottom, int top, int[] reads) {
        int sx = x >> Keys.SECTION_SHIFT, sz = z >> Keys.SECTION_SHIFT;
        boolean aboveIsLava = false, aboveKnown = false;
        for (int y = top - 1; y >= bottom && reads[0] < MAX_READS; ) {
            int sy = y >> Keys.SECTION_SHIFT;
            int sectionBottom = Math.max(bottom, sy << Keys.SECTION_SHIFT);
            if (!world.loaded(sx, sy, sz)) {
                y = sectionBottom - 1;
                aboveKnown = false;
                continue;
            }
            if (!aboveKnown) {
                // what lies over the first block of this run: readable only if that section is loaded too
                int above = y + 1;
                if (!world.loaded(sx, above >> Keys.SECTION_SHIFT, sz)) {
                    // cannot tell a surface from the inside of a lava body: skip down to the first block that is not lava
                    while (y >= sectionBottom && read(world, x, y, z, reads) == BlockKind.LAVA) y--;
                    aboveIsLava = false;
                    aboveKnown = true;
                    continue;
                }
                aboveIsLava = read(world, x, above, z, reads) == BlockKind.LAVA;
                aboveKnown = true;
            }
            for (; y >= sectionBottom; y--) {
                boolean lava = read(world, x, y, z, reads) == BlockKind.LAVA;
                if (lava && !aboveIsLava) return y;
                aboveIsLava = lava;
            }
        }
        return HostWorld.UNKNOWN;
    }

    private static BlockKind read(HostWorld world, int x, int y, int z, int[] reads) {
        reads[0]++;
        return world.kind(x, y, z);
    }

    /**
     * Makes sure the world layer knows the lava level: takes the level stored in the world file, or
     * observes it around a position and stores it. Until one observation succeeds the derived
     * settings fall back to the world's bottom.
     *
     * @return whether the level is known now
     */
    public static boolean observe(HostWorld world, int centreX, int centreZ, SettingsLayer worldLayer, WorldFile file) {
        int level = file.lavaLevelY();
        if (level == WorldProfile.UNKNOWN) {
            level = look(world, centreX, centreZ).levelY();
            if (level == HostWorld.UNKNOWN) return false;
            file.lavaLevelY(level);
        }
        WorldProfile profile = worldLayer.profile();
        if (profile.lavaLevelY() != level) worldLayer.profile(profile.withLavaLevel(level));
        return true;
    }
}
