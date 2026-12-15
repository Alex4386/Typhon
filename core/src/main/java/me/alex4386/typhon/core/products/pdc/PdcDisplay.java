package me.alex4386.typhon.core.products.pdc;

import me.alex4386.typhon.core.display.DisplayLook;
import me.alex4386.typhon.core.display.DisplayMotion;
import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.geo.WorldEffect;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.products.BombDisplay;
import me.alex4386.typhon.core.products.BombFlight;
import me.alex4386.typhon.core.products.Tephra;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.visual.PdcState;
import me.alex4386.typhon.core.visual.VisualFeed;
import me.alex4386.typhon.core.visual.VisualProtocol;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.PriorityQueue;

/**
 * How density currents are drawn (products plan P13d), from the passages {@link Pdc} publishes as it books each cell.
 *
 * <ul>
 * <li>Players without the mod: a grey puff (a block display, {@link Displays}) for each {@link #STRIDE}² cells of a
 * surge, as high as the surge, from the cell's arrival to the end of its passage; at most {@code display.pdcPuffs} at
 * once, later ones are not drawn while the cap is full. Smoke ({@link WorldEffect#PDC_SMOKE}) over the cells where the
 * dense layer moves, near a player, each cell once per {@link #SMOKE_TICKS}.</li>
 * <li>Players with the mod: the cells being passed and the co-PDC plumes ({@link #state}, a {@code PDC} message), which
 * the mod draws itself.</li>
 * <li>Time (decision D4): at the world clock by default. {@code display.pdcTimeScale} slows the drawing only: a time t
 * of a passage is drawn at start + k (t − start), k ≥ 1 the slow-down when the passage is handed over. The deposits,
 * the alterations and the harm stay on the world clock.</li>
 * </ul>
 *
 * Under the world lock, on the world's thread: {@link #passage} as cells are booked, {@link #tick} once a tick.
 */
public final class PdcDisplay {
    /** Cells each way that one puff stands for: a presentation choice, flagged. */
    public static final int STRIDE = 2;
    /** The block a puff shows: grey, as the ash cloud. A presentation choice, flagged. */
    public static final String PUFF_BLOCK = "minecraft:light_gray_concrete_powder";
    /** Ticks between two smokes of one cell: once a second, as the other effects near players. */
    public static final int SMOKE_TICKS = 20;

    private static final int ARRIVE = 0, PUFF_ON = 1, PUFF_OFF = 2, LEAVE = 3;

    /** A cell being drawn: its corner and floor (blocks), each layer's span at the display's clock (s; NaN where it did not come). */
    static final class Shown {
        final int x, z, floor;
        final double denseFromS, denseToS, surgeFromS, surgeToS;
        final float denseHeight, denseSpeed, surgeHeight, surgeDensity;
        int puff = -1, index = -1, tileIndex = -1;
        boolean dead;

        Shown(int x, int z, int floor, double denseFromS, double denseToS, double surgeFromS, double surgeToS, float denseHeight,
              float denseSpeed, float surgeHeight, float surgeDensity) {
            this.x = x;
            this.z = z;
            this.floor = floor;
            this.denseFromS = denseFromS;
            this.denseToS = denseToS;
            this.surgeFromS = surgeFromS;
            this.surgeToS = surgeToS;
            this.denseHeight = denseHeight;
            this.denseSpeed = denseSpeed;
            this.surgeHeight = surgeHeight;
            this.surgeDensity = surgeDensity;
        }

        boolean dense(double now) {
            return now >= denseFromS && now < denseToS;
        }

        boolean surge(double now) {
            return now >= surgeFromS && now < surgeToS;
        }

        double fromS() {
            return Math.min(nan(denseFromS, Double.POSITIVE_INFINITY), nan(surgeFromS, Double.POSITIVE_INFINITY));
        }

        double toS() {
            return Math.max(nan(denseToS, Double.NEGATIVE_INFINITY), nan(surgeToS, Double.NEGATIVE_INFINITY));
        }
    }

    private record Event(double atS, long seq, int kind, Shown shown) {}

    /** A co-PDC plume being drawn: where it rises from (blocks), its span at the display's clock (s) and the slow-down. */
    private record CoPlume(double x, double y, double z, Tephra.Lofted lofted, double fromS, double toS, double slowdown) {}

    private final Displays displays;
    private final SettingsLayer settings;
    private final PriorityQueue<Event> events = new PriorityQueue<>(Comparator.comparingDouble(Event::atS).thenComparingLong(Event::seq));
    private final HashMap<Long, Shown> byCell = new HashMap<>();
    private final ArrayList<Shown> active = new ArrayList<>();
    /** The cells of {@link #active} by tile of {@link #TILE} blocks (by their corner), for {@link #state}'s nearest. */
    private final HashMap<Long, ArrayList<Shown>> tiles = new HashMap<>();
    /** Blocks a side of the tiles {@link #state} looks through, nearest first. */
    static final int TILE = 64;
    private final ArrayList<CoPlume> plumes = new ArrayList<>();
    private long seq;
    private int smokeCursor, smokeRound;
    // smoke made since the last drain: x, y, z of each
    private int smokes;
    private int[] smoke = new int[48];
    /** Puffs standing now, and passages taken since this was made, puffs drawn and puffs not drawn for the cap. */
    private int puffs;
    public long passages, puffsDrawn, puffsCapped;

    public PdcDisplay(Displays displays, SettingsLayer settings) {
        this.displays = displays;
        this.settings = settings;
    }

    /** Most puffs at once now ({@code display.pdcPuffs}). */
    public int cap() {
        return (int) settings.get(Settings.DISPLAY_PDC_PUFFS);
    }

    /**
     * How many times slower than the world clock a current is drawn now ({@code display.pdcTimeScale}): the world's
     * physical seconds per tick over those of a display tick, at least 1.
     */
    public double slowdown() {
        double world = settings.get(Settings.SCALE_TIME);
        double drawn = BombFlight.secondsPerTick(world, settings.get(Settings.DISPLAY_PDC_TIME_SCALE));
        return drawn > 0 && world > drawn ? world / drawn : 1;
    }

    /**
     * A cell's passage was booked (its time came on the world clock): drawn over its spans at the display's clock.
     *
     * @param startS the start of its phase (world clock, s), from which the display's clock is slowed
     * @param x,z the cell's lowest corner (blocks)
     * @param floor the floor under the cell (blocks)
     * @param metresPerBlock the surface scale where it runs
     * @param clockS the world clock now (s)
     */
    public void passage(double startS, int x, int z, int floor, double metresPerBlock, FieldView.Current c, double clockS) {
        if (c == null) return;
        passages++;
        double k = slowdown();
        double denseFrom = c.denseArrivalS(), surgeFrom = c.surgeArrivalS();
        boolean dense = denseFrom == denseFrom, surge = surgeFrom == surgeFrom && c.surgeSpeed() > 0;
        double denseTo = dense ? Math.max(denseFrom, nan(c.denseEndS(), denseFrom)) : Double.NaN;
        double surgeTo = surge ? Math.max(surgeFrom, nan(c.surgeEndS(), surgeFrom)) : Double.NaN;
        Shown s = new Shown(x, z, floor, dense ? at(startS, denseFrom, k) : Double.NaN, dense ? at(startS, denseTo, k) : Double.NaN,
                surge ? at(startS, surgeFrom, k) : Double.NaN, surge ? at(startS, surgeTo, k) : Double.NaN,
                dense ? (float) (c.denseThicknessM() / metresPerBlock) : 0, dense ? c.denseSpeed() : 0,
                surge ? (float) (c.surgeThicknessM() / metresPerBlock) : 0, surge ? c.surgeDensity() : 0);
        if (!(s.toS() > clockS)) return; // over before it could be drawn
        Shown old = byCell.put(Keys.column(x, z), s);
        if (old != null) leave(old);
        events.add(new Event(s.fromS(), seq++, ARRIVE, s));
        if (surge && grid(x, z)) {
            events.add(new Event(s.surgeFromS, seq++, PUFF_ON, s));
            events.add(new Event(s.surgeToS, seq++, PUFF_OFF, s));
        }
        events.add(new Event(s.toS(), seq++, LEAVE, s));
    }

    /** A co-PDC plume rising from (x, y, z) (blocks) over its span (products plan P12c), drawn by the mod's column renderer. */
    public void plume(Tephra.Lofted l, double y, double clockS) {
        if (l == null || l.column() == null || !(l.massKg() > 0)) return;
        double k = slowdown(), to = at(l.startS(), l.endS(), k);
        if (!(to > clockS)) return;
        plumes.add(new CoPlume(l.x(), y, l.z(), l, l.startS(), to, k));
    }

    /** Draws what is due at the world clock {@code clockS}: puffs come and go, cells leave, smoke near players. */
    public void tick(double clockS, long tick) {
        while (!events.isEmpty() && events.peek().atS() <= clockS) {
            Event e = events.poll();
            Shown s = e.shown();
            if (s.dead) continue;
            switch (e.kind()) {
                case ARRIVE -> {
                    s.index = active.size();
                    active.add(s);
                    ArrayList<Shown> tile = tiles.computeIfAbsent(tileKey(s.x, s.z), k -> new ArrayList<>());
                    s.tileIndex = tile.size();
                    tile.add(s);
                }
                case PUFF_ON -> {
                    if (!(s.surgeToS > clockS)) break; // past before it was drawn
                    if (puffs >= cap()) {
                        puffsCapped++;
                        break;
                    }
                    s.puff = displays.add(look(s), DisplayMotion.at(s.x + side() / 2.0, s.floor + 1 + height(s) / 2.0, s.z + side() / 2.0, tick));
                    puffs++;
                    puffsDrawn++;
                }
                case PUFF_OFF -> unpuff(s);
                default -> {
                    if (byCell.get(Keys.column(s.x, s.z)) == s) byCell.remove(Keys.column(s.x, s.z));
                    leave(s);
                }
            }
        }
        plumes.removeIf(p -> !(p.toS() > clockS));
        smoke(clockS, tick);
    }

    /**
     * A round of smoke every {@link #SMOKE_TICKS} ticks over the cells being passed as it began, a {@link #SMOKE_TICKS}th of
     * them a tick: smoke where the dense layer moves near a player, each cell at most once a round.
     */
    private void smoke(double clockS, long tick) {
        if (tick % SMOKE_TICKS == 0) {
            smokeCursor = 0;
            smokeRound = active.size();
        }
        int n = Math.min(smokeRound, active.size());
        if (smokeCursor >= n) return;
        java.util.Collection<DisplayViewer> viewers = displays.viewers();
        if (viewers.isEmpty()) return;
        int slice = (smokeRound + SMOKE_TICKS - 1) / SMOKE_TICKS;
        for (int i = 0; i < slice && smokeCursor < n; i++) {
            Shown s = active.get(smokeCursor++);
            if (!s.dense(clockS)) continue;
            for (DisplayViewer v : viewers) {
                double dx = s.x - v.x(), dz = s.z - v.z(), r = v.viewBlocks();
                if (dx * dx + dz * dz > r * r) continue;
                if (3 * smokes + 3 > smoke.length) smoke = Arrays.copyOf(smoke, smoke.length * 2);
                smoke[3 * smokes] = s.x;
                smoke[3 * smokes + 1] = s.floor;
                smoke[3 * smokes + 2] = s.z;
                smokes++;
                break;
            }
        }
    }

    /** Hands the smoke made since the last call to a host. */
    public void drainEffects(WorldEffect.Sink sink) {
        for (int i = 0; i < smokes; i++) sink.effect(WorldEffect.PDC_SMOKE, smoke[3 * i], smoke[3 * i + 1], smoke[3 * i + 2], DenseLayer.BLOCKS_PER_CELL);
        smokes = 0;
    }

    /**
     * What a player with the mod at (x, z) is sent: the cells being passed now within {@code range} blocks, nearest
     * first, at most {@link VisualProtocol#MAX_PDC_CELLS}, and the co-PDC plumes within range. Null where there is none.
     */
    public PdcState state(double x, double z, double range, double clockS) {
        double r2 = range * range;
        // nearest first, by tile: once the nearest MAX_PDC_CELLS are held, a tile wholly farther than the farthest held is not looked at
        Comparator<Shown> nearer = Comparator.<Shown>comparingDouble(s -> (s.x - x) * (s.x - x) + (s.z - z) * (s.z - z))
                .thenComparingInt(s -> s.x).thenComparingInt(s -> s.z);
        PriorityQueue<Shown> held = new PriorityQueue<>(nearer.reversed());
        ArrayList<long[]> around = new ArrayList<>();
        if (!tiles.isEmpty()) {
            int tx0 = Math.floorDiv((int) Math.floor(x - range), TILE), tx1 = Math.floorDiv((int) Math.ceil(x + range), TILE);
            int tz0 = Math.floorDiv((int) Math.floor(z - range), TILE), tz1 = Math.floorDiv((int) Math.ceil(z + range), TILE);
            if ((long) (tx1 - tx0 + 1) * (tz1 - tz0 + 1) > tiles.size()) {
                for (long key : tiles.keySet()) {
                    int tx = Keys.columnX(key), tz = Keys.columnZ(key);
                    if (tx >= tx0 && tx <= tx1 && tz >= tz0 && tz <= tz1) around.add(new long[] {key, Double.doubleToLongBits(tileD2(tx, tz, x, z))});
                }
            } else {
                for (int tx = tx0; tx <= tx1; tx++)
                    for (int tz = tz0; tz <= tz1; tz++) {
                        long key = Keys.column(tx, tz);
                        if (tiles.containsKey(key)) around.add(new long[] {key, Double.doubleToLongBits(tileD2(tx, tz, x, z))});
                    }
            }
            around.sort(Comparator.<long[]>comparingDouble(t -> Double.longBitsToDouble(t[1])).thenComparingLong(t -> t[0]));
        }
        for (long[] t : around) {
            double tileD2 = Double.longBitsToDouble(t[1]);
            if (tileD2 > r2) break;
            if (held.size() == VisualProtocol.MAX_PDC_CELLS) {
                Shown far = held.peek();
                if (tileD2 > (far.x - x) * (far.x - x) + (far.z - z) * (far.z - z)) break;
            }
            for (Shown s : tiles.get(t[0])) {
                if (!s.dense(clockS) && !s.surge(clockS) || (short) s.floor != s.floor) continue;
                double dx = s.x - x, dz = s.z - z;
                if (dx * dx + dz * dz > r2) continue;
                if (held.size() < VisualProtocol.MAX_PDC_CELLS) held.add(s);
                else if (nearer.compare(s, held.peek()) < 0) {
                    held.poll();
                    held.add(s);
                }
            }
        }
        ArrayList<Shown> near = new ArrayList<>(held);
        ArrayList<PdcState.CoPlume> rising = new ArrayList<>();
        for (CoPlume p : plumes) {
            if (rising.size() == 255 || !(clockS >= p.fromS())) continue;
            double dx = p.x() - x, dz = p.z() - z;
            if (dx * dx + dz * dz > r2) continue;
            Tephra.Lofted l = p.lofted();
            double span = Math.max(l.endS() - l.startS(), 1e-9), age = Math.min(span, (clockS - p.fromS()) / p.slowdown());
            rising.add(new PdcState.CoPlume(p.x(), p.y(), p.z(), VisualFeed.plume(l.column(), l.massKg() / span, l.vapourKgPerS(),
                    l.liquidKgPerS(), age, l.umbrellaShape(), l.metresPerBlock())));
        }
        if (near.isEmpty() && rising.isEmpty()) return null;
        near.sort(nearer);
        List<PdcState.Cell> cells = new ArrayList<>(near.size());
        for (Shown s : near) {
            boolean d = s.dense(clockS), u = s.surge(clockS);
            cells.add(new PdcState.Cell(s.x, s.z, s.floor, d ? s.denseHeight : 0, d ? s.denseSpeed : 0, u ? s.surgeHeight : 0,
                    u ? s.surgeDensity : 0));
        }
        return new PdcState(DenseLayer.BLOCKS_PER_CELL, cells, rising);
    }

    /** The least squared distance (blocks²) from (x, z) to a tile's blocks. */
    private static double tileD2(int tx, int tz, double x, double z) {
        double x0 = (double) tx * TILE, z0 = (double) tz * TILE;
        double dx = x < x0 ? x0 - x : x > x0 + TILE - 1 ? x - (x0 + TILE - 1) : 0;
        double dz = z < z0 ? z0 - z : z > z0 + TILE - 1 ? z - (z0 + TILE - 1) : 0;
        return dx * dx + dz * dz;
    }

    /** Puffs standing now. */
    public int puffs() {
        return puffs;
    }

    /** Cells being drawn now, and the passages waiting for their time at the display's clock. */
    public int active() {
        return active.size();
    }

    public int waiting() {
        return byCell.size() - active.size();
    }

    /** Takes everything down: the world closes. */
    public void clear() {
        for (Shown s : active) unpuff(s);
        for (Event e : events) unpuff(e.shown());
        active.clear();
        events.clear();
        byCell.clear();
        tiles.clear();
        plumes.clear();
        smokes = 0;
    }

    /** The look of a puff: a grey box {@link #side} wide and as high as the surge, lit by the world. */
    static DisplayLook look(Shown s) {
        float w = side(), h = height(s);
        float range = (float) Math.max(1, Math.max(w, h) / BombDisplay.PIXEL_RAD);
        return DisplayLook.block(PUFF_BLOCK, w, h, w, 0, 0, 0, 1, -1, range);
    }

    /** A puff's side (blocks): the cells it stands for. */
    static int side() {
        return STRIDE * DenseLayer.BLOCKS_PER_CELL;
    }

    /** A puff's height (blocks): the surge's, whole, at least one. */
    static float height(Shown s) {
        return Math.max(1, Math.round(s.surgeHeight));
    }

    /** Whether a cell carries a puff: one in {@link #STRIDE} each way. */
    static boolean grid(int x, int z) {
        int b = DenseLayer.BLOCKS_PER_CELL;
        return Math.floorMod(Math.floorDiv(x, b), STRIDE) == 0 && Math.floorMod(Math.floorDiv(z, b), STRIDE) == 0;
    }

    /** A world time t of a phase that started at {@code startS}, at the display's clock slowed {@code k} times. */
    static double at(double startS, double t, double k) {
        return startS + k * (t - startS);
    }

    private void unpuff(Shown s) {
        if (s.puff < 0) return;
        displays.remove(s.puff);
        s.puff = -1;
        puffs--;
    }

    /** Takes a cell down: its puff, and its place among the cells being passed. */
    private void leave(Shown s) {
        s.dead = true;
        unpuff(s);
        int i = s.index;
        if (i < 0) return;
        Shown last = active.removeLast();
        if (last != s) {
            active.set(i, last);
            last.index = i;
        }
        s.index = -1;
        long key = tileKey(s.x, s.z);
        ArrayList<Shown> tile = tiles.get(key);
        if (tile != null && s.tileIndex >= 0) {
            Shown lastInTile = tile.removeLast();
            if (lastInTile != s) {
                tile.set(s.tileIndex, lastInTile);
                lastInTile.tileIndex = s.tileIndex;
            }
            if (tile.isEmpty()) tiles.remove(key);
        }
        s.tileIndex = -1;
    }

    private static long tileKey(int x, int z) {
        return Keys.column(Math.floorDiv(x, TILE), Math.floorDiv(z, TILE));
    }

    private static double nan(double v, double or) {
        return v == v ? v : or;
    }
}
