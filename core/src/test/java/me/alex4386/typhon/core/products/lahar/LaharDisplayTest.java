package me.alex4386.typhon.core.products.lahar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.display.DisplayLook;
import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.display.VirtualDisplay;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Flowing lahars drawn as mud displays for every player (products plan P26f). */
class LaharDisplayTest {
    static final UUID PLAIN = new UUID(0, 1), MOD = new UUID(0, 2);
    static final double MPB = 10;

    final SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);
    final Displays displays = new Displays(settings);
    final LaharDisplay draw = new LaharDisplay(displays, settings);

    static final class Log implements VirtualDisplay.Out {
        final List<Integer> spawned = new ArrayList<>(), removed = new ArrayList<>();
        final List<DisplayLook> looks = new ArrayList<>();

        @Override
        public void spawn(int id, DisplayLook look, double x, double y, double z, int period) {
            spawned.add(id);
            looks.add(look);
        }

        @Override
        public void data(int id, DisplayLook look, int period) {}

        @Override
        public void move(int id, double x, double y, double z) {}

        @Override
        public void remove(int[] ids) {
            for (int id : ids) removed.add(id);
        }
    }

    static FieldView.Mudflow mud(double from, double to, double depthM) {
        return new FieldView.Mudflow(from, to, (float) depthM, 3, 3, 0, 1600, 0.3f);
    }

    void tick(double clockS, long tick, Log plain, Log mod) {
        draw.tick(clockS, tick);
        displays.seen(displays.viewer(PLAIN));
        displays.seen(displays.viewer(MOD));
        displays.tick(tick, StepBudget.unlimited());
        displays.drain(PLAIN, plain);
        displays.drain(MOD, mod);
    }

    void players() {
        DisplayViewer p = displays.viewer(PLAIN);
        p.at(0, 70, -40, 0, 0, 160);
        p.mod(false);
        DisplayViewer m = displays.viewer(MOD);
        m.at(0, 70, -40, 0, 0, 160);
        m.mod(true);
    }

    @Test
    void aCellIsDrawnFromItsArrivalToItsEndForEveryPlayer() {
        players();
        Log plain = new Log(), mod = new Log();
        long t = 0;
        for (; t < Displays.JOIN_GRACE_TICKS; t++) tick(0, t, plain, mod);
        draw.passage(0, 0, 64, MPB, mud(10, 30, 2.5), 0);
        tick(9.9, t++, plain, mod);
        assertEquals(0, draw.shown(), "not before the arrival");
        tick(10, t++, plain, mod);
        assertEquals(1, draw.shown());
        assertEquals(1, plain.spawned.size(), "a vanilla client is sent it");
        assertEquals(1, mod.spawned.size(), "and a mod client: the mod does not draw lahars");
        DisplayLook look = plain.looks.get(0);
        assertEquals(LaharDisplay.BLOCK, look.id());
        assertEquals(0.25, look.sy(), 1e-6, "as high as the flow: 2.5 m at 10 m a block");
        assertEquals(LaharLayer.BLOCKS_PER_CELL, look.sx(), 1e-6, "over the cell");
        tick(29.9, t++, plain, mod);
        assertEquals(1, draw.shown());
        tick(30, t++, plain, mod);
        assertEquals(0, draw.shown(), "gone once passed");
        assertEquals(plain.spawned, plain.removed);
        assertEquals(0, displays.size());
        // a thin flow is still a pixel high; a passage already over is not drawn
        draw.passage(4, 0, 64, MPB, mud(31, 40, 0.1), 30);
        draw.passage(8, 0, 64, MPB, mud(1, 20, 1), 30);
        tick(31, t++, plain, mod);
        assertEquals(1, draw.shown());
        assertEquals(LaharDisplay.MIN_HEIGHT, plain.looks.get(1).sy(), 1e-6);
        // a later passage over a cell replaces the earlier
        draw.passage(4, 0, 64, MPB, mud(32, 50, 3), 31);
        tick(32, t++, plain, mod);
        assertEquals(1, draw.shown());
        assertEquals(1, draw.cells());
        tick(50, t++, plain, mod);
        assertEquals(0, draw.shown());
        assertEquals(0, draw.cells());
    }

    @Test
    void cellsAreNeverMoreThanTheCap() {
        settings.set(Settings.DISPLAY_LAHAR_CELLS, 5);
        players();
        Log plain = new Log(), mod = new Log();
        long t = 0;
        for (; t < Displays.JOIN_GRACE_TICKS; t++) tick(0, t, plain, mod);
        int b = LaharLayer.BLOCKS_PER_CELL;
        for (int i = 0; i < 50; i++) draw.passage(i * b, 0, 64, MPB, mud(1 + i, 31 + i, 1), 0);
        int most = 0;
        for (double now = 0; now <= 90; now += 0.5) {
            tick(now, t++, plain, mod);
            assertTrue(draw.shown() <= 5);
            most = Math.max(most, draw.shown());
        }
        assertEquals(5, most);
        assertTrue(draw.capped > 0);
        assertEquals(0, draw.shown());
        assertEquals(plain.spawned.size(), plain.removed.size());
        settings.set(Settings.DISPLAY_LAHAR_CELLS, 0);
        draw.passage(400, 0, 64, MPB, mud(101, 120, 1), 100);
        tick(101, t++, plain, mod);
        assertEquals(0, draw.shown(), "0 draws none");
    }
}
