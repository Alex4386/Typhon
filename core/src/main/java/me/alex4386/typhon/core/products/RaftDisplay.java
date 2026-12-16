package me.alex4386.typhon.core.products;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import me.alex4386.typhon.core.display.DisplayLook;
import me.alex4386.typhon.core.display.DisplayMotion;
import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Palette;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Pumice rafts as the players see them (products P15d): one flat block display per parcel ({@link Rafts}), and the blocks
 * where a standable top should be under each player on a raft.
 *
 * <ul>
 * <li>A parcel is drawn as a square slab of the pumice stand-in, its top at the water's surface. Its area is the bulk
 * volume afloat over {@link #THICKNESS_M}; it shrinks as clasts sink.</li>
 * <li>Its keyframes follow the drift: the velocity since it last moved, in real ticks. Rafts are drawn on the world clock,
 * with no display time dilation.</li>
 * <li>Foveated as every display ({@link Displays}): near and in view in full detail, far ones in longer steps; a raft
 * smaller than a pixel at a distance is not sent there.</li>
 * <li>Players with the mod are sent the displays too: the mod does not draw rafts.</li>
 * <li>Standable tops: the blocks under and around a player over a raft, whose middle the raft covers, just under the
 * water's surface ({@link DisplayViewer#tops}). The host keeps an invisible solid entity in each, so that the player stands
 * on the raft and the server sees them on ground.</li>
 * </ul>
 *
 * <p>Under the world lock, once a tick ({@link #tick}).
 */
public final class RaftDisplay {
    /**
     * Thickness a raft is drawn with (m): its area is the bulk volume afloat over it. Jutzeler et al. 2014 (Methods, read):
     * the thickest part of the Havre raft averaged 50 cm three weeks on, its edge 10–20 cm, and at least 50–70 cm a day after
     * the eruption. Flag: one thickness for every raft, as no spreading is simulated.
     */
    public static final double THICKNESS_M = 0.5;
    /**
     * How far above a raft's top a player's feet may be and still get standable tops under them (blocks): a falling player
     * covers at most about 4 blocks a tick, and a top is placed a tick after the player is reported. A presentation choice,
     * flagged.
     */
    public static final double TOP_REACH_BLOCKS = 8;
    /** A raft moves on screen when it is this far off its keyframes (blocks): a pixel. */
    static final double MOVE_BLOCKS = 1 / 16.0;

    /** The water's surface at a column: the top of its highest water block (y), or {@link HostWorld#UNKNOWN} where no water stands. */
    public interface Surface {
        int waterTopY(int x, int z);
    }

    /** One parcel as drawn: its footprint and display. */
    static final class Shown {
        int id;
        DisplayLook look;
        DisplayMotion motion;
        /** The middle (blocks), half the side (blocks) and the top (y). */
        double x, z, half, top;
        /** Where the parcel was when it last moved on screen, and the tick. */
        double movedX, movedZ;
        long movedTick;
        long seen;
    }

    private final Displays displays;
    private final Surface surface;
    private final Map<Rafts.Parcel, Shown> shown = new IdentityHashMap<>();
    private final List<Shown> drawn = new ArrayList<>();
    private final Long2IntOpenHashMap tops = new Long2IntOpenHashMap();
    private long pass;

    public RaftDisplay(Displays displays, Surface surface) {
        this.displays = displays;
        this.surface = surface;
        tops.defaultReturnValue(Integer.MIN_VALUE);
    }

    /** The side of a parcel's square (blocks): its bulk volume afloat over {@link #THICKNESS_M}, at its scale. */
    public static double sideBlocks(Rafts.Parcel p) {
        double volume = p.totalKg() / (p.clastDensity() * Rafts.PACKING);
        return Math.sqrt(Math.max(0, volume) / THICKNESS_M) / p.metresPerBlock;
    }

    /** The look of a raft {@code side} blocks across and {@code thick} blocks thick: the pumice stand-in, sized to a pixel. */
    static DisplayLook look(double side, double thick) {
        float s = Math.max(1 / 16f, Math.round(side * 16) / 16f), t = Math.max(1 / 16f, Math.round(thick * 16) / 16f);
        float range = (float) Math.max(1, s / BombDisplay.PIXEL_RAD);
        return DisplayLook.block(Palette.placed(BlockKind.PUMICE), s, t, s, 0, 0, 0, 1, -1, range);
    }

    /**
     * Draws the parcels afloat now, takes away those gone, and sets each player's standable tops ({@code footing} off: none).
     */
    public void tick(List<Rafts.Parcel> parcels, Collection<DisplayViewer> viewers, boolean footing, long tick) {
        pass++;
        drawn.clear();
        for (Rafts.Parcel p : parcels) {
            int bx = (int) Math.floor(p.x()), bz = (int) Math.floor(p.z());
            int top = surface.waterTopY(bx, bz);
            if (top == HostWorld.UNKNOWN) continue;
            double side = sideBlocks(p), thick = THICKNESS_M / p.metresPerBlock;
            DisplayLook look = look(side, thick);
            double y = top - look.sy() / 2.0;
            Shown s = shown.get(p);
            if (s == null) {
                s = new Shown();
                s.motion = DisplayMotion.at(p.x(), y, p.z(), tick);
                s.look = look;
                s.id = displays.add(look, s.motion, Long.MAX_VALUE, true);
                s.movedX = p.x();
                s.movedZ = p.z();
                s.movedTick = tick;
                shown.put(p, s);
            } else {
                if (!look.equals(s.look)) displays.look(s.id, s.look = look);
                DisplayMotion m = s.motion;
                double off = Math.hypot(m.x(tick) - p.x(), m.z(tick) - p.z());
                if (off > MOVE_BLOCKS || Math.abs(m.y(tick) - y) > 1e-9) {
                    // the drift since it last moved on screen, per tick: the next keyframes go on with it
                    long dt = Math.max(1, tick - s.movedTick);
                    double vx = (p.x() - s.movedX) / dt, vz = (p.z() - s.movedZ) / dt;
                    displays.move(s.id, s.motion = new DisplayMotion(p.x(), y, p.z(), vx, 0, vz, 0, 0, 0, tick));
                    s.movedX = p.x();
                    s.movedZ = p.z();
                    s.movedTick = tick;
                }
            }
            s.x = p.x();
            s.z = p.z();
            s.half = look.sx() / 2.0;
            s.top = top;
            s.seen = pass;
            drawn.add(s);
        }
        for (Iterator<Shown> it = shown.values().iterator(); it.hasNext(); ) {
            Shown s = it.next();
            if (s.seen == pass) continue;
            displays.remove(s.id);
            it.remove();
        }
        for (DisplayViewer v : viewers) v.tops(footing ? tops(v.x(), v.feetY(), v.z()) : NONE);
    }

    private static final int[] NONE = new int[0];

    /**
     * The blocks a standable top should fill for feet at (x, y, z): of the 3 × 3 columns around them, those whose middle a
     * raft covers, where the feet are at or up to {@link #TOP_REACH_BLOCKS} over its top; the block just under the top.
     * Where rafts overlap, the highest top. Sorted by x, z.
     */
    int[] tops(double x, double feetY, double z) {
        tops.clear();
        int fx = (int) Math.floor(x), fz = (int) Math.floor(z);
        for (Shown s : drawn) {
            if (feetY < s.top - 0.01 || feetY > s.top + TOP_REACH_BLOCKS) continue;
            if (Math.abs(x - s.x) > s.half + 2 || Math.abs(z - s.z) > s.half + 2) continue;
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++) {
                    int cx = fx + dx, cz = fz + dz;
                    if (Math.abs(cx + 0.5 - s.x) > s.half || Math.abs(cz + 0.5 - s.z) > s.half) continue;
                    long key = ((long) cx << 32) | (cz & 0xffffffffL);
                    int y = (int) s.top - 1;
                    if (y > tops.get(key)) tops.put(key, y);
                }
        }
        if (tops.isEmpty()) return NONE;
        long[] keys = tops.keySet().toLongArray();
        java.util.Arrays.sort(keys);
        int[] out = new int[3 * keys.length];
        for (int i = 0; i < keys.length; i++) {
            out[3 * i] = (int) (keys[i] >> 32);
            out[3 * i + 1] = tops.get(keys[i]);
            out[3 * i + 2] = (int) keys[i];
        }
        return out;
    }

    /** Rafts drawn now. */
    public int size() {
        return shown.size();
    }

    /** The display of a parcel, or −1. */
    public int display(Rafts.Parcel p) {
        Shown s = shown.get(p);
        return s == null ? -1 : s.id;
    }
}
