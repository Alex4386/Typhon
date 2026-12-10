package me.alex4386.typhon.core.world;

import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.WorldFile;

/**
 * Finds the level of the lava that fills the bottom of a world, by looking at loaded blocks. The
 * underground scale is derived from it ({@code scale.underground}), so it is never a constant.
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

    /** What the host says about a world, with the lava level not observed yet. */
    public static WorldProfile profile(HostWorld world) {
        return new WorldProfile(known(world.minY()), known(world.maxY()), known(world.seaLevel()), WorldProfile.UNKNOWN);
    }

    private static int known(int y) {
        return y == HostWorld.UNKNOWN ? WorldProfile.UNKNOWN : y;
    }

    /**
     * Looks for the lava level in the loaded sections around a position: in each sampled column the
     * highest lava block below sea level that has something other than lava above it. The level is
     * the Y most columns agree on, if at least {@link #MIN_AGREEING} do.
     *
     * @return the Y of the top lava block, or {@link HostWorld#UNKNOWN}
     */
    public static int observe(HostWorld world, int centreX, int centreZ) {
        int sea = world.seaLevel();
        if (sea == HostWorld.UNKNOWN) return HostWorld.UNKNOWN;
        int bottom = world.minY() != HostWorld.UNKNOWN ? world.minY() : sea - UNBOUNDED_DEPTH;
        int side = (int) Math.sqrt(MAX_COLUMNS);
        Int2IntOpenHashMap votes = new Int2IntOpenHashMap();
        for (int i = 0; i < side; i++) {
            for (int j = 0; j < side; j++) {
                int x = centreX + (i - side / 2) * STRIDE, z = centreZ + (j - side / 2) * STRIDE;
                int y = topLava(world, x, z, bottom, sea);
                if (y != HostWorld.UNKNOWN) votes.addTo(y, 1);
            }
        }
        int best = HostWorld.UNKNOWN, count = 0;
        for (Int2IntMap.Entry e : votes.int2IntEntrySet()) {
            // on a tie the lower level: lakes above the aquifer are the exception
            if (e.getIntValue() > count || e.getIntValue() == count && e.getIntKey() < best) {
                best = e.getIntKey();
                count = e.getIntValue();
            }
        }
        return count >= MIN_AGREEING ? best : HostWorld.UNKNOWN;
    }

    /** Highest lava block in [bottom, top) with a block that is not lava above it, in loaded sections only. */
    private static int topLava(HostWorld world, int x, int z, int bottom, int top) {
        int sx = x >> Keys.SECTION_SHIFT, sz = z >> Keys.SECTION_SHIFT;
        boolean aboveIsLava = false, aboveKnown = false;
        for (int y = top - 1; y >= bottom; ) {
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
                    while (y >= sectionBottom && world.kind(x, y, z) == BlockKind.LAVA) y--;
                    aboveIsLava = false;
                    aboveKnown = true;
                    continue;
                }
                aboveIsLava = world.kind(x, above, z) == BlockKind.LAVA;
                aboveKnown = true;
            }
            for (; y >= sectionBottom; y--) {
                boolean lava = world.kind(x, y, z) == BlockKind.LAVA;
                if (lava && !aboveIsLava) return y;
                aboveIsLava = lava;
            }
        }
        return HostWorld.UNKNOWN;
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
            level = observe(world, centreX, centreZ);
            if (level == HostWorld.UNKNOWN) return false;
            file.lavaLevelY(level);
        }
        WorldProfile profile = worldLayer.profile();
        if (profile.lavaLevelY() != level) worldLayer.profile(profile.withLavaLevel(level));
        return true;
    }
}
