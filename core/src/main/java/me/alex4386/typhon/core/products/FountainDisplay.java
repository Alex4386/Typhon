package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.display.DisplayLook;
import me.alex4386.typhon.core.display.DisplayMotion;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Lava fountains for players without the mod (P10d): glowing block displays ({@link Displays}), one per
 * piece of the fountain. A pipe's fountain is one upright box as wide as its conduit; a fissure's is a
 * curtain of fire, one thin box per segment along the strike, all as high as the fountain. More segments
 * than {@code display.fountainPieces} are merged, neighbours along the strike, to fit.
 *
 * <p>Sizes are the world's geometry in blocks (the volcano's scale). A box is drawn at least
 * {@link #MIN_THICKNESS_BLOCKS} thick, so that a slot of a metre at a coarse scale can be seen. Under
 * the world lock, like the planner: {@link #fountain} for each erupting fountain, then {@link #end}.
 */
public final class FountainDisplay {
    /** The least thickness a piece is drawn with (blocks): a presentation choice, flagged. */
    public static final float MIN_THICKNESS_BLOCKS = 1;
    /** The block a piece shows, at full brightness. */
    static final String BLOCK = "minecraft:magma_block";

    /** One segment of a fissure: its middle (blocks), its length along the strike, its width across and its own fountain's height (blocks). */
    public record Part(double x, double z, double length, double width, double height) {}

    /**
     * One piece as drawn: the middle of its foot (blocks), its length along the strike, thickness across
     * and height (blocks), and the strike, along (cos, sin) in (x, z).
     */
    public record Piece(double x, double footY, double z, float length, float thickness, float height, double strikeRad) {}

    private static final class Shown {
        int[] ids = new int[0];
        DisplayMotion[] motions = new DisplayMotion[0];
        long seen;
    }

    private final Displays displays;
    private final SettingsLayer settings;
    private final Map<String, Shown> shown = new HashMap<>();
    private long pass;

    public FountainDisplay(Displays displays, SettingsLayer settings) {
        this.displays = displays;
        this.settings = settings;
    }

    /** Most pieces a fountain is drawn with now ({@code display.fountainPieces}). */
    public int cap() {
        return (int) settings.get(Settings.DISPLAY_FOUNTAIN_PIECES);
    }

    /**
     * The pieces of a fissure's curtain: its segments in order along the strike, merged into at most
     * {@code cap} runs of neighbours. A run spans from the start of its first segment to the end of its
     * last, across at the mean of its middles, as thick as its widest, as high as its segments' fountains over
     * their length. Its foot is at {@code footY}. Parts without a fountain are left out.
     */
    public static List<Piece> curtain(List<Part> parts, double strikeRad, double footY, int cap) {
        if (cap <= 0) return List.of();
        parts = parts.stream().filter(p -> p.height > 0).toList();
        if (parts.isEmpty()) return List.of();
        double cos = Math.cos(strikeRad), sin = Math.sin(strikeRad);
        Part[] sorted = parts.toArray(new Part[0]);
        Arrays.sort(sorted, (a, b) -> Double.compare(a.x * cos + a.z * sin, b.x * cos + b.z * sin));
        int n = sorted.length, runs = Math.min(cap, n);
        List<Piece> out = new ArrayList<>(runs);
        for (int r = 0; r < runs; r++) {
            int from = (int) ((long) r * n / runs), to = (int) ((long) (r + 1) * n / runs);
            double start = Double.POSITIVE_INFINITY, end = Double.NEGATIVE_INFINITY, across = 0, width = 0, height = 0, length = 0;
            for (int i = from; i < to; i++) {
                Part p = sorted[i];
                double along = p.x * cos + p.z * sin;
                start = Math.min(start, along - p.length / 2);
                end = Math.max(end, along + p.length / 2);
                across += -p.x * sin + p.z * cos;
                width = Math.max(width, p.width);
                height += p.height * p.length;
                length += p.length;
            }
            height /= length;
            across /= to - from;
            double mid = (start + end) / 2;
            out.add(new Piece(mid * cos - across * sin, footY, mid * sin + across * cos, (float) (end - start),
                    (float) Math.max(MIN_THICKNESS_BLOCKS, width), (float) height, strikeRad));
        }
        return out;
    }

    /** A pipe's fountain: one upright box as wide as the conduit. */
    public static Piece pipe(double x, double footY, double z, double diameter, double height) {
        float side = (float) Math.max(MIN_THICKNESS_BLOCKS, diameter);
        return new Piece(x, footY, z, side, side, (float) height, 0);
    }

    /** The look of a piece: magma at full brightness, turned to the strike, sized to 1/16 block (its height to whole blocks). */
    static DisplayLook look(Piece p) {
        float length = Math.max(1 / 16f, Math.round(p.length() * 16) / 16f), thickness = Math.max(1 / 16f, Math.round(p.thickness() * 16) / 16f);
        float height = Math.max(1, Math.round(p.height()));
        // about +y by −strike takes the model's x onto the strike (cos, sin) in (x, z)
        double half = -p.strikeRad() / 2;
        float range = (float) Math.max(1, Math.max(Math.max(length, thickness), height) / BombDisplay.PIXEL_RAD);
        return DisplayLook.block(BLOCK, length, height, thickness, 0, (float) Math.sin(half), 0, (float) Math.cos(half), 15, range);
    }

    /** The pieces of one erupting fountain this pass; {@code key} names it (volcano and vent). */
    public void fountain(String key, List<Piece> pieces, long tick) {
        Shown s = shown.computeIfAbsent(key, k -> new Shown());
        s.seen = pass;
        if (s.ids.length != pieces.size()) {
            for (int id : s.ids) displays.remove(id);
            s.ids = new int[pieces.size()];
            s.motions = new DisplayMotion[pieces.size()];
            for (int i = 0; i < pieces.size(); i++) {
                Piece p = pieces.get(i);
                s.motions[i] = at(p, tick);
                s.ids[i] = displays.add(look(p), s.motions[i]);
            }
            return;
        }
        for (int i = 0; i < pieces.size(); i++) {
            Piece p = pieces.get(i);
            displays.look(s.ids[i], look(p));
            DisplayMotion m = s.motions[i];
            DisplayMotion now = at(p, tick);
            // the same place keeps its motion: a new one would send every viewer a keyframe
            if (m.x() != now.x() || m.y() != now.y() || m.z() != now.z()) displays.move(s.ids[i], s.motions[i] = now);
        }
    }

    /** The centre of a piece's box, where its display stands (the look centres the model there). */
    private static DisplayMotion at(Piece p, long tick) {
        return DisplayMotion.at(p.x(), p.footY() + Math.max(1, Math.round(p.height())) / 2.0, p.z(), tick);
    }

    /** Ends a pass: fountains not given in it are taken down. */
    public void end() {
        for (Iterator<Shown> it = shown.values().iterator(); it.hasNext(); ) {
            Shown s = it.next();
            if (s.seen == pass) continue;
            for (int id : s.ids) displays.remove(id);
            it.remove();
        }
        pass++;
    }

    /** Fountains drawn now. */
    public int fountains() {
        return shown.size();
    }

    /** Displays standing for fountains now. */
    public int displays() {
        int n = 0;
        for (Shown s : shown.values()) n += s.ids.length;
        return n;
    }
}
