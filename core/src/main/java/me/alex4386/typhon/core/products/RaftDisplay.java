package me.alex4386.typhon.core.products;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import me.alex4386.typhon.core.display.DisplayLook;
import me.alex4386.typhon.core.display.DisplayMotion;
import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Palette;

import me.alex4386.typhon.core.job.StepBudget;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pumice rafts as the players see them (products P15d): one flat block display per parcel ({@link Rafts}), and the blocks
 * where a standable top should be under each player on a raft.
 *
 * <ul>
 * <li>A parcel is drawn as a square slab of the pumice stand-in, its top at the water's surface. Its area is the bulk
 * volume afloat over {@link Rafts#THICKNESS_M}; it shrinks as clasts sink and grows as parcels merge.</li>
 * <li>Its keyframes follow the drift: the velocity since it last moved, in real ticks. Rafts are drawn on the world clock,
 * with no display time dilation.</li>
 * <li>Foveated as every display ({@link Displays}): near and in view in full detail, far ones in longer steps; a raft
 * smaller than a pixel at a distance is not sent there.</li>
 * <li>Players with the mod are sent the displays too: the mod does not draw rafts.</li>
 * <li>Within a budget: the parcels within {@link #NEAR_BLOCKS} of a player first, in {@link #NEAR_SHARE} of it, nearly
 * nearest first and the players in turn; then the rest in a round that goes on where the last tick stopped. A parcel that goes takes its display with it at
 * once.</li>
 * <li>Standable tops: the blocks under and around a player over a raft, whose middle the raft covers, just under the
 * water's surface ({@link DisplayViewer#tops}). The host keeps an invisible solid entity in each, so that the player stands
 * on the raft and the server sees them on ground.</li>
 * </ul>
 *
 * <p>Under the world lock, once a tick ({@link #tick}).
 */
public final class RaftDisplay {
    /** The thickness a raft is drawn with (m): {@link Rafts#THICKNESS_M}. */
    public static final double THICKNESS_M = Rafts.THICKNESS_M;
    /**
     * How far above a raft's top a player's feet may be and still get standable tops under them (blocks): a falling player
     * covers at most about 4 blocks a tick, and a top is placed a tick after the player is reported. A presentation choice,
     * flagged.
     */
    public static final double TOP_REACH_BLOCKS = 8;
    /**
     * How far from a player a raft is drawn before the round over every parcel (blocks): eight chunks. A presentation
     * choice, flagged: past it a raft is far enough that a few ticks' lag in its keyframes does not show.
     */
    public static final double NEAR_BLOCKS = 128;
    /**
     * Share of a tick's budget the rafts near players take first; the round over every parcel takes what is left. A
     * performance choice, flagged: without it the rafts near players would use every tick's budget, and the rest would never
     * be drawn.
     */
    public static final double NEAR_SHARE = 0.5;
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
        /** The tick it was last drawn in. */
        long drawnTick = Long.MIN_VALUE;
        /** Its look's side and thickness, in pixels. */
        int sidePx, thickPx;
    }

    private final Displays displays;
    private final Surface surface;
    private final Map<Rafts.Parcel, Shown> shown = new IdentityHashMap<>();
    private final Long2IntOpenHashMap tops = new Long2IntOpenHashMap();
    /** The rafts drawn; told when a parcel goes. */
    private Rafts rafts;
    /** Parcels gone since the last tick: their displays go next tick. */
    private final ArrayList<Rafts.Parcel> gone = new ArrayList<>();
    /** The parcels of one ring of the index near a player; those near a player's feet, for the tops. */
    private final ArrayList<Rafts.Parcel> ring = new ArrayList<>(), underFeet = new ArrayList<>();
    /** Where the round over every parcel goes on. */
    private int cursor;

    public RaftDisplay(Displays displays, Surface surface) {
        this.displays = displays;
        this.surface = surface;
        tops.defaultReturnValue(Integer.MIN_VALUE);
    }

    /** The side of a parcel's square (blocks): its bulk volume afloat over {@link #THICKNESS_M}, at its scale. */
    public static double sideBlocks(Rafts.Parcel p) {
        return 2 * p.half();
    }

    /** The look of a raft {@code side} blocks across and {@code thick} blocks thick: the pumice stand-in, sized to a pixel. */
    static DisplayLook look(double side, double thick) {
        float s = Math.max(1 / 16f, Math.round(side * 16) / 16f), t = Math.max(1 / 16f, Math.round(thick * 16) / 16f);
        float range = (float) Math.max(1, s / BombDisplay.PIXEL_RAD);
        return DisplayLook.block(Palette.placed(BlockKind.PUMICE), s, t, s, 0, 0, 0, 1, -1, range);
    }

    /**
     * Draws the parcels afloat, within the budget: those near players first, then the rest in a round; takes away the
     * displays of parcels gone; sets each player's standable tops ({@code footing} off: none).
     */
    public void tick(Rafts rafts, Collection<DisplayViewer> viewers, boolean footing, long tick, StepBudget budget) {
        if (rafts != this.rafts) {
            if (this.rafts != null) this.rafts.onGone(null);
            this.rafts = rafts;
            rafts.onGone(gone::add);
        }
        // gone: each display goes, budget or not, as one left behind would stay on screen
        for (int i = 0; i < gone.size(); i++) {
            Shown s = shown.remove(gone.get(i));
            if (s != null) displays.remove(s.id);
        }
        budget.work(gone.size());
        gone.clear();
        // near players first, ring by ring of the index out from each in turn, within a share of the budget
        StepBudget near = budget.part(NEAR_SHARE);
        int rings = Rafts.rings(NEAR_BLOCKS);
        for (int r = 0; r <= rings && !near.spent(); r++)
            for (DisplayViewer v : viewers) {
                if (near.spent()) break;
                near.work(Rafts.units(rafts.ring(v.x(), v.z(), r, NEAR_BLOCKS, ring)));
                for (int i = 0; i < ring.size() && !near.spent(); i++) draw(ring.get(i), tick, near);
            }
        ring.clear();
        budget.work((int) Math.min(Integer.MAX_VALUE, near.units()));
        // then the rest, from where the last tick stopped
        List<Rafts.Parcel> all = rafts.parcels();
        for (int i = 0, n = all.size(); i < n && !budget.spent(); i++) {
            if (cursor >= all.size()) cursor = 0;
            draw(all.get(cursor++), tick, budget);
        }
        for (DisplayViewer v : viewers) v.tops(footing ? tops(v.x(), v.feetY(), v.z()) : NONE);
    }

    /** Draws one parcel where it is now, once a tick at most; where no water's surface is known, its display goes. */
    private void draw(Rafts.Parcel p, long tick, StepBudget budget) {
        Shown s = shown.get(p);
        if (s != null && s.drawnTick == tick) return;
        budget.work(1);
        int bx = (int) Math.floor(p.x()), bz = (int) Math.floor(p.z());
        int top = surface.waterTopY(bx, bz);
        if (top == HostWorld.UNKNOWN) {
            if (s != null) {
                displays.remove(s.id);
                shown.remove(p);
            }
            return;
        }
        double side = sideBlocks(p), thick = THICKNESS_M / p.metresPerBlock;
        int sidePx = pixels(side), thickPx = pixels(thick);
        double y = top - thickPx / 32.0;
        if (s == null) {
            s = new Shown();
            DisplayLook look = look(side, thick);
            s.motion = DisplayMotion.at(p.x(), y, p.z(), tick);
            s.look = look;
            s.id = displays.add(look, s.motion, Long.MAX_VALUE, true);
            s.movedX = p.x();
            s.movedZ = p.z();
            s.movedTick = tick;
            shown.put(p, s);
        } else {
            if (sidePx != s.sidePx || thickPx != s.thickPx) displays.look(s.id, s.look = look(side, thick));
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
        s.sidePx = sidePx;
        s.thickPx = thickPx;
        s.x = p.x();
        s.z = p.z();
        s.half = sidePx / 32.0;
        s.top = top;
        s.drawnTick = tick;
    }

    /** A length as {@link #look} rounds it, in pixels: at least one. */
    private static int pixels(double blocks) {
        return (int) Math.max(1, Math.round(blocks * 16));
    }

    private static final int[] NONE = new int[0];

    /**
     * The blocks a standable top should fill for feet at (x, y, z): of the 3 × 3 columns around them, those whose middle a
     * raft covers, where the feet are at or up to {@link #TOP_REACH_BLOCKS} over its top; the block just under the top.
     * Where rafts overlap, the highest top. Sorted by x, z.
     */
    int[] tops(double x, double feetY, double z) {
        tops.clear();
        if (rafts == null) return NONE;
        int fx = (int) Math.floor(x), fz = (int) Math.floor(z);
        // a drawn square is its parcel's to within half a pixel; a parcel drawn ticks ago, to within its drift since
        rafts.near(x, z, 3, underFeet);
        // the parcels near feet are few: not counted against the budget
        for (int i = 0; i < underFeet.size(); i++) {
            Shown s = shown.get(underFeet.get(i));
            if (s == null) continue;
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
