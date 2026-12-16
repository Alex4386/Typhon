package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.geo.WorldEffect;

import java.util.Arrays;
import java.util.Collection;

/**
 * Discoloured water over a submarine fountain (products P15d): while a vent's mixed jet falls back under the water, the
 * hosts draw particles on the water's surface over the vent, as far out as the fountain's density currents run. Only near a
 * player. Display only: Head &amp; Wilson 2003 find the mixed jet denser than seawater, so no plume rises through the water.
 *
 * <p>Under the world lock: {@link #vent} for each such vent, every {@link #PERIOD_TICKS}; {@link #drainEffects} each tick.
 */
public final class DiscolouredWater {
    /** Ticks between two puffs of particles over a vent: about a dust particle's life (a presentation choice, flagged). */
    public static final int PERIOD_TICKS = 5;

    /** x, y of the water's top block, z of each patch; and its radius (blocks). */
    private int[] at = new int[12];
    private float[] radius = new float[4];
    private int count;

    /** Whether this tick draws the patches. */
    public static boolean due(long tick) {
        return tick % PERIOD_TICKS == 0;
    }

    /**
     * A vent under water whose fountain falls back now: the patch over it, with {@code radius} blocks, if a player sees it
     * (within their view distance of its edge).
     */
    public void vent(double x, int waterTopY, double z, double radiusBlocks, Collection<DisplayViewer> viewers) {
        if (!(radiusBlocks > 0)) return;
        boolean seen = false;
        for (DisplayViewer v : viewers) {
            double reach = v.viewBlocks() + radiusBlocks;
            double dx = v.x() - x, dz = v.z() - z;
            if (dx * dx + dz * dz <= reach * reach) {
                seen = true;
                break;
            }
        }
        if (!seen) return;
        if (count == radius.length) {
            at = Arrays.copyOf(at, at.length * 2);
            radius = Arrays.copyOf(radius, radius.length * 2);
        }
        at[3 * count] = (int) Math.floor(x);
        at[3 * count + 1] = waterTopY - 1;
        at[3 * count + 2] = (int) Math.floor(z);
        radius[count] = (float) radiusBlocks;
        count++;
    }

    /** Hands the patches made since the last call to a host: y is the highest water block over the vent. */
    public void drainEffects(WorldEffect.Sink sink) {
        for (int i = 0; i < count; i++)
            sink.effect(WorldEffect.DISCOLOURED_WATER, at[3 * i], at[3 * i + 1], at[3 * i + 2], radius[i]);
        count = 0;
    }
}
