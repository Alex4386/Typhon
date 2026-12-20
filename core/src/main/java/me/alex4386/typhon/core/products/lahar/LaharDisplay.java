package me.alex4386.typhon.core.products.lahar;

import me.alex4386.typhon.core.display.DisplayLook;
import me.alex4386.typhon.core.display.DisplayMotion;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.products.BombDisplay;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;

import java.util.Comparator;
import java.util.HashMap;
import java.util.PriorityQueue;

/**
 * How flowing lahars are drawn (products plan P26f), from the passages {@link Lahars} tells as it books each cell.
 *
 * <ul>
 * <li>A mud block display ({@link #BLOCK}) over each cell of {@link LaharLayer#BLOCKS_PER_CELL}² columns the flow passes,
 * from its arrival to the last time it was at least {@link LaharLayer#INUNDATED_M} thick there, as high as its peak
 * thickness at the world's scale. No fluid block is placed for flowing mud: vanilla water would spread by its own rules
 * (owner decision 6 of P26), and Paper never places custom blocks.
 * <li>Sent to every player, with the mod or without: the mod does not draw lahars itself.
 * <li>At most {@code display.laharCells} at once; a cell that arrives while the cap is full is not drawn.
 * <li>On the world clock: the deposits, the harm and the drawing go together.
 * </ul>
 *
 * Under the world lock, on the world's thread: {@link #passage} as cells are booked, {@link #tick} once a tick.
 */
public final class LaharDisplay {
    /** The block a cell is drawn with: vanilla mud. A presentation choice, flagged. */
    public static final String BLOCK = "minecraft:mud";
    /** The thinnest a drawn flow is (blocks): a sixteenth, one pixel. Presentation. */
    static final float MIN_HEIGHT = 1f / 16;

    private static final int ARRIVE = 0, LEAVE = 1;

    /** A cell being drawn: its corner, floor, height (blocks) and its span on the world clock (s). */
    static final class Shown {
        final int x, z, floor;
        final float height;
        final double fromS, toS;
        int display = -1;
        boolean dead;

        Shown(int x, int z, int floor, float height, double fromS, double toS) {
            this.x = x;
            this.z = z;
            this.floor = floor;
            this.height = height;
            this.fromS = fromS;
            this.toS = toS;
        }
    }

    private record Event(double atS, long seq, int kind, Shown shown) {}

    private final Displays displays;
    private final SettingsLayer settings;
    private final PriorityQueue<Event> events = new PriorityQueue<>(Comparator.comparingDouble(Event::atS).thenComparingLong(Event::seq));
    private final HashMap<Long, Shown> byCell = new HashMap<>();
    private long seq;
    /** Displays standing now; passages taken, drawn, and not drawn for the cap. */
    private int shown;
    public long passages, drawn, capped;

    public LaharDisplay(Displays displays, SettingsLayer settings) {
        this.displays = displays;
        this.settings = settings;
    }

    /** Most displays at once now ({@code display.laharCells}). */
    public int cap() {
        return (int) settings.get(Settings.DISPLAY_LAHAR_CELLS);
    }

    /**
     * A cell's passage was booked (its arrival came on the world clock): drawn over its span.
     *
     * @param x,z the cell's corner (blocks)
     * @param floor the floor under the cell's middle (blocks)
     * @param metresPerBlock the scale of its ground
     * @param clockS the world clock now (s)
     */
    public void passage(int x, int z, int floor, double metresPerBlock, FieldView.Mudflow m, double clockS) {
        if (m == null || !(metresPerBlock > 0)) return;
        passages++;
        if (!(m.endS() > clockS)) return; // over before it could be drawn
        float height = Math.max(MIN_HEIGHT, (float) (m.depthM() / metresPerBlock));
        Shown s = new Shown(x, z, floor, height, m.arrivalS(), m.endS());
        Shown old = byCell.put(Keys.column(x, z), s);
        if (old != null) leave(old);
        events.add(new Event(s.fromS, seq++, ARRIVE, s));
        events.add(new Event(s.toS, seq++, LEAVE, s));
    }

    /** Draws what is due at the world clock {@code clockS}: cells come and go. */
    public void tick(double clockS, long tick) {
        while (!events.isEmpty() && events.peek().atS() <= clockS) {
            Event e = events.poll();
            Shown s = e.shown();
            if (s.dead) continue;
            if (e.kind() == ARRIVE) {
                if (!(s.toS > clockS)) continue; // past before it was drawn
                if (shown >= cap()) {
                    capped++;
                    continue;
                }
                float side = LaharLayer.BLOCKS_PER_CELL;
                s.display = displays.add(look(s), DisplayMotion.at(s.x + side / 2.0, s.floor + 1 + s.height / 2.0, s.z + side / 2.0, tick),
                        Long.MAX_VALUE, true);
                shown++;
                drawn++;
            } else {
                if (byCell.get(Keys.column(s.x, s.z)) == s) byCell.remove(Keys.column(s.x, s.z));
                leave(s);
            }
        }
    }

    /** Displays standing now. */
    public int shown() {
        return shown;
    }

    /** Cells waiting for their arrival or being drawn. */
    public int cells() {
        return byCell.size();
    }

    /** Takes everything down: the world closes. */
    public void clear() {
        for (Event e : events) leave(e.shown());
        events.clear();
        byCell.clear();
    }

    /** The look of a cell: a mud box over the cell, as high as the flow, lit by the world. */
    static DisplayLook look(Shown s) {
        float w = LaharLayer.BLOCKS_PER_CELL, h = s.height;
        float range = (float) Math.max(1, Math.max(w, h) / BombDisplay.PIXEL_RAD);
        return DisplayLook.block(BLOCK, w, h, w, 0, 0, 0, 1, -1, range);
    }

    private void leave(Shown s) {
        s.dead = true;
        if (s.display < 0) return;
        displays.remove(s.display);
        s.display = -1;
        shown--;
    }
}
