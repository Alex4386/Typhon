package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.display.DisplayLook;
import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.display.VirtualDisplay;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.geo.WorldEffect;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.visual.PdcState;
import me.alex4386.typhon.core.visual.VisualProtocol;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Density currents drawn for players without the mod and with it (products plan P13d). */
class PdcDisplayTest {
    static final UUID PLAIN = new UUID(0, 1), MOD = new UUID(0, 2);
    /** Metres per block of the world the passages run in. */
    static final double MPB = 10;

    final SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);
    final Displays displays = new Displays(settings);
    final PdcDisplay draw = new PdcDisplay(displays, settings);

    /** What a player was sent: spawns and removals by display id, and every record's bytes. */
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

    /**
     * A passage of both layers over a cell: the dense layer 3 m deep at 25 m/s, the surge ρs 5 kg/m³, 20 m/s and 100 m
     * deep, arriving at the given times (world clock, s) and passing for 20 s.
     */
    static FieldView.Current passage(double denseAt, double surgeAt) {
        float wt = (float) DiluteLayer.settlingSpeed(2200, 5, 1e-4, DiluteLayer.SETTLING_DRAG);
        return new FieldView.Current(denseAt, denseAt + 20, 25, 3, 1200, 25, 0, 500, surgeAt, surgeAt + 20, 5, 20, 100, 20, 0, wt, 0.6f, 2200,
                0.3f, 600, 1e-4f);
    }

    /** The surge alone, as at the fringe of the dense layer. */
    static FieldView.Current surge(double at, double end) {
        float wt = (float) DiluteLayer.settlingSpeed(2200, 5, 1e-4, DiluteLayer.SETTLING_DRAG);
        return new FieldView.Current(Double.NaN, Double.NaN, 0, 0, 0, 0, 0, 0, at, end, 5, 20, 100, 20, 0, wt, 0.6f, 2200, 0.3f, 600, 1e-4f);
    }

    /** One tick at the world clock: the display draws, the planner plans for the reported players, they are drained. */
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
    void aPuffSpawnsAtTheCellsArrivalAndIsRemovedAtItsEnd() {
        players();
        Log plain = new Log(), mod = new Log();
        long t = 0;
        for (; t < Displays.JOIN_GRACE_TICKS; t++) tick(0, t, plain, mod);
        // a cell on the puffs' grid, one beside it that is not, both reached by the surge at 10 s and passed at 30 s
        draw.passage(0, 0, 0, 64, MPB, passage(12, 10), 0);
        draw.passage(0, 4, 0, 64, MPB, passage(12, 10), 0);
        tick(9.9, t++, plain, mod);
        assertEquals(0, draw.puffs(), "not before the arrival");
        assertEquals(0, displays.size());
        tick(10, t++, plain, mod);
        assertEquals(1, draw.puffs(), "one puff at the arrival, for the cell on the grid");
        assertEquals(1, plain.spawned.size(), "the vanilla client is sent it");
        assertEquals(0, mod.spawned.size(), "the mod client is not");
        DisplayLook look = plain.looks.get(0);
        assertEquals(PdcDisplay.PUFF_BLOCK, look.id());
        assertEquals(10, look.sy(), 1e-6, "as high as the surge: 100 m at 10 m a block");
        assertEquals(PdcDisplay.STRIDE * DenseLayer.BLOCKS_PER_CELL, look.sx(), 1e-6);
        tick(29.9, t++, plain, mod);
        assertEquals(1, draw.puffs(), "while the surge passes");
        assertEquals(List.of(), plain.removed);
        tick(30, t++, plain, mod);
        assertEquals(0, draw.puffs(), "gone at the end of the passage");
        assertEquals(plain.spawned, plain.removed, "and taken away from the client");
        assertEquals(0, displays.size());
        // the dense layer passes until 32 s: the cells are drawn until then for the mod
        assertEquals(2, draw.active());
        tick(32, t++, plain, mod);
        assertEquals(0, draw.active());
        assertEquals(0, displays.find(MOD).bytes(), "a client with the mod is sent no entities at all");
    }

    @Test
    void puffsAreNeverMoreThanTheCap() {
        settings.set(Settings.DISPLAY_PDC_PUFFS, 5);
        players();
        Log plain = new Log(), mod = new Log();
        long t = 0;
        for (; t < Displays.JOIN_GRACE_TICKS; t++) tick(0, t, plain, mod);
        // fifty grid cells, the front reaching one more each second
        int b = PdcDisplay.STRIDE * DenseLayer.BLOCKS_PER_CELL;
        for (int i = 0; i < 50; i++) draw.passage(0, i * b, 0, 64, MPB, surge(1 + i, 31 + i), 0);
        int most = 0;
        for (double now = 0; now <= 90; now += 0.5) {
            tick(now, t++, plain, mod);
            assertTrue(draw.puffs() <= 5, draw.puffs() + " puffs at " + now + " s");
            assertTrue(displays.size() <= 5);
            most = Math.max(most, draw.puffs());
        }
        assertEquals(5, most, "the cap is filled");
        assertTrue(draw.puffsCapped > 0, "later ones were not drawn while it was full");
        assertEquals(0, draw.puffs(), "all gone once passed");
        assertEquals(plain.spawned.size(), plain.removed.size());
        settings.set(Settings.DISPLAY_PDC_PUFFS, 0);
        draw.passage(100, 0, 0, 64, MPB, surge(101, 120), 100);
        tick(101, t++, plain, mod);
        assertEquals(0, draw.puffs(), "0 draws none");
    }

    @Test
    void thePlannersBandwidthBudgetIsRespected() {
        int perTick = 1024;
        settings.set(Settings.VISUAL_BYTES_PER_TICK, perTick);
        settings.set(Settings.DISPLAY_PDC_PUFFS, 400);
        players();
        Log plain = new Log(), mod = new Log();
        long t = 0;
        for (; t < Displays.JOIN_GRACE_TICKS; t++) tick(0, t, plain, mod);
        // a surge over 20 × 20 grid cells at once: far more spawns than 1 KiB a tick carries
        int b = PdcDisplay.STRIDE * DenseLayer.BLOCKS_PER_CELL;
        for (int i = 0; i < 20; i++)
            for (int j = 0; j < 20; j++) draw.passage(0, (i - 10) * b, (j - 10) * b, 64, MPB, surge(1, 200), 0);
        DisplayViewer v = displays.find(PLAIN);
        long start = t, before = v.bytes();
        for (int k = 0; k < 30; k++, t++) tick(1 + k * 0.1, t, plain, mod);
        assertEquals(400, draw.puffs());
        double average = (double) (v.bytes() - before) / (t - start);
        VirtualDisplay.Costs c = displays.costs();
        // the planner's credit: a tick's bytes a tick, at most one tick saved up and one record over (DisplayViewer.drain)
        assertTrue(average <= perTick + (double) (perTick + c.spawn() + c.move()) / (t - start), "average " + average + " bytes a tick");
        assertTrue(plain.spawned.size() > 0 && plain.spawned.size() < 400, "the budget held some back: " + plain.spawned.size());
        assertEquals(0, displays.find(MOD).bytes(), "nothing for the mod client");
    }

    @Test
    void theTimeScaleSlowsOnlyTheDrawing() {
        // at 1 screen second per physical second and the default world clock, a second of the current takes 20 ticks
        settings.set(Settings.DISPLAY_PDC_TIME_SCALE, 1);
        double k = draw.slowdown();
        assertEquals(settings.get(Settings.SCALE_TIME) / 0.05, k, 1e-9);
        assertTrue(k > 1);
        draw.passage(100, 0, 0, 64, MPB, surge(110, 130), 110);
        draw.tick(110, 0);
        assertEquals(0, draw.puffs(), "booked at 110 s on the world clock, drawn later");
        draw.tick(100 + k * 10, 1);
        assertEquals(1, draw.puffs(), "the arrival 10 s into the phase is drawn k × 10 s into it");
        draw.tick(100 + k * 30 - 1e-6, 2);
        assertEquals(1, draw.puffs());
        draw.tick(100 + k * 30, 3);
        assertEquals(0, draw.puffs());
        settings.set(Settings.DISPLAY_PDC_TIME_SCALE, 0);
        assertEquals(1, draw.slowdown(), "0: the world clock");
    }

    @Test
    void smokeRisesWhereTheDenseLayerMovesNearAPlayer() {
        players();
        draw.passage(0, 0, 0, 64, MPB, passage(10, 12), 0);
        draw.passage(0, 4000, 0, 64, MPB, passage(10, 12), 0); // far from every player
        List<int[]> smoke = new ArrayList<>();
        WorldEffect.Sink sink = (kind, x, y, z, intensity) -> {
            assertEquals(WorldEffect.PDC_SMOKE, kind);
            assertEquals(DenseLayer.BLOCKS_PER_CELL, intensity);
            smoke.add(new int[] {x, y, z});
        };
        for (int i = 0; i < PdcDisplay.SMOKE_TICKS; i++) {
            draw.tick(5, i);
            draw.drainEffects(sink);
        }
        assertEquals(0, smoke.size(), "none before the dense layer comes");
        for (int i = 0; i < PdcDisplay.SMOKE_TICKS; i++) {
            draw.tick(15, i);
            draw.drainEffects(sink);
        }
        assertEquals(1, smoke.size(), "the near cell, once in a round of " + PdcDisplay.SMOKE_TICKS + " ticks");
        assertEquals(0, smoke.get(0)[0]);
        assertEquals(64, smoke.get(0)[1]);
    }

    @Test
    void aModClientIsSentTheCellsBeingPassed() throws java.io.IOException {
        draw.passage(0, 0, 0, 64, MPB, passage(10, 12), 0);
        draw.passage(0, 4, 0, 65, MPB, surge(12, 40), 0);
        draw.tick(5, 0);
        assertNull(draw.state(0, 0, 200, 5), "nothing before the arrival");
        draw.tick(13, 1);
        PdcState s = draw.state(0, 0, 200, 13);
        assertNotNull(s);
        assertEquals(2, s.cells().size());
        PdcState.Cell both = s.cells().get(0), surge = s.cells().get(1);
        assertEquals(0.3f, both.denseHeight(), 1e-6, "3 m at 10 m a block");
        assertEquals(25, both.denseSpeed(), 1e-6);
        assertEquals(10, both.surgeHeight(), 1e-6);
        assertEquals(5, both.surgeDensity(), 1e-6);
        assertEquals(0, surge.denseHeight());
        assertEquals(65, surge.y());
        assertEquals(s, VisualProtocol.decode(VisualProtocol.encode(s)));
        assertNull(draw.state(4000, 0, 200, 13), "only the cells within range");
        draw.tick(33, 2);
        assertEquals(1, draw.state(0, 0, 200, 33).cells().size(), "the first cell has been passed; the surge of the other still runs");
    }

    @Test
    void aModClientIsSentTheNearestCellsWhereMoreArePassed() {
        // a 160-cell square of surge cells around a player off its centre: more than a message carries
        int b = DenseLayer.BLOCKS_PER_CELL, n = 80;
        List<int[]> all = new ArrayList<>();
        for (int i = -n; i < n; i++)
            for (int k = -n; k < n; k++) {
                draw.passage(0, i * b, k * b, 64, MPB, surge(1, 100), 0);
                all.add(new int[] {i * b, k * b});
            }
        draw.tick(5, 0);
        double px = 37.5, pz = -101.25, range = 300;
        PdcState s = draw.state(px, pz, range, 5);
        assertNotNull(s);
        assertEquals(VisualProtocol.MAX_PDC_CELLS, s.cells().size());
        // the same cells, in the same order, as sorting every cell in range by distance
        all.removeIf(c -> (c[0] - px) * (c[0] - px) + (c[1] - pz) * (c[1] - pz) > range * range);
        all.sort(java.util.Comparator.<int[]>comparingDouble(c -> (c[0] - px) * (c[0] - px) + (c[1] - pz) * (c[1] - pz)).thenComparingInt(c -> c[0])
                .thenComparingInt(c -> c[1]));
        for (int i = 0; i < s.cells().size(); i++) {
            assertEquals(all.get(i)[0], s.cells().get(i).x(), "cell " + i);
            assertEquals(all.get(i)[1], s.cells().get(i).z(), "cell " + i);
        }
    }
}
