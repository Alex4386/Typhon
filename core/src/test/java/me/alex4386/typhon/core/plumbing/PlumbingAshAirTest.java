package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.physics.TephraFall;
import me.alex4386.typhon.core.products.AshAir;
import me.alex4386.typhon.core.products.Tephra;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The ash in the air of a Plinian eruption, where a player stands (products plan P9): the fog level follows the
 * concentration, sampling reads and never books, and two runs publish the same air.
 */
class PlumbingAshAirTest {
    static final double METRES_PER_BLOCK = 10;
    /** Chunks each way from the vent the player sees: 160 blocks. */
    static final int VIEW_CHUNKS = 10;
    /** The player stands 13 km downwind (the wind blows towards +x), where the fall is densest in this run. */
    static final int PLAYER_X = 1344, PLAYER_CHUNK_X = PLAYER_X >> 4;

    /** A tephra run with one player at the vent and the air sampled after every step. */
    static final class Sampled {
        final PlumbingTephraTest.Run run = new PlumbingTephraTest.Run(Runnable::run, 15);
        final FieldView view = new FieldView();
        final AshAir air;
        final List<FieldView.Air> trace = new ArrayList<>();
        int maxLevel;
        double maxAsh, minVisibility;
        long checked;

        Sampled() {
            Displays displays = new Displays(run.rig.settings);
            DisplayViewer player = displays.viewer(new UUID(0, 1));
            player.at(PLAYER_X, 70, 8, 0, 0, VIEW_CHUNKS * 16);
            air = new AshAir(run.tephra, view, new AshAir.World() {
                @Override
                public Collection<DisplayViewer> viewers() {
                    return displays.viewers();
                }

                @Override
                public double metresPerBlock(int x, int z) {
                    return METRES_PER_BLOCK;
                }
            });
        }

        /** One full round of sampling, published, then every chunk checked against the tephra and logged. */
        void sample() {
            air.step(StepBudget.unlimited());
            air.step(StepBudget.unlimited());
            view.publish();
            double[] out = new double[Tephra.AIR_SLOTS];
            for (int cz = -VIEW_CHUNKS; cz <= VIEW_CHUNKS; cz++) {
                for (int cx = PLAYER_CHUNK_X - VIEW_CHUNKS; cx <= PLAYER_CHUNK_X + VIEW_CHUNKS; cx++) {
                    FieldView.Air a = view.air(cx, cz);
                    run.tephra.air((cx << 4) + 8, (cz << 4) + 8, out);
                    double visibility = AshAir.visibilityM(out[Tephra.AIR_EXTINCTION]);
                    int level = out[Tephra.AIR_KG] > 0 ? AshAir.fogLevel(visibility, METRES_PER_BLOCK) : 0;
                    assertEquals(level, a.fogLevel(), "the fog level follows the concentration at chunk " + cx + ", " + cz);
                    assertEquals((float) out[Tephra.AIR_KG], a.ashKgPerM3(), "the published concentration");
                    assertTrue(a.pm10KgPerM3() <= a.ashKgPerM3(), "PM10 is a part of the ash");
                    maxLevel = Math.max(maxLevel, a.fogLevel());
                    if (a.ashKgPerM3() > maxAsh) {
                        maxAsh = a.ashKgPerM3();
                        minVisibility = a.visibilityM();
                    }
                    trace.add(a);
                    checked++;
                }
            }
        }
    }

    @Test
    void theFogLevelFollowsTheAshInTheAirAndClearsWhenItHasFallen() {
        Sampled s = new Sampled();
        int[] tick = {0};
        s.run.erupt(Style.PLINIAN, 1, () -> {
            if (tick[0]++ % 20 == 0) s.sample();
        });
        assertTrue(s.maxLevel > 0, "a Plinian eruption's ash fogs the air downwind");
        s.run.settle(() -> {});
        s.sample();
        assertEquals(0, s.view.airChunks(), "no ash in the air once all has fallen");
        s.run.assertBooksClose();
        System.out.printf("highest fog level %d; densest %.3g kg/m3 seeing %.3g m; %d chunk samples%n", s.maxLevel, s.maxAsh, s.minVisibility, s.air.sampled);
    }

    @Test
    void samplingTheAirBooksNothingAndRepeats() {
        Sampled a = new Sampled(), b = new Sampled();
        PlumbingTephraTest.Run plain = new PlumbingTephraTest.Run(Runnable::run, 15);
        int[] tick = {0};
        a.run.erupt(Style.PLINIAN, 1, () -> {
            if (tick[0]++ % 20 == 0) a.sample();
        });
        tick[0] = 0;
        b.run.erupt(Style.PLINIAN, 1, () -> {
            if (tick[0]++ % 20 == 0) b.sample();
        });
        plain.erupt(Style.PLINIAN, 1, () -> {});
        assertEquals(a.trace, b.trace, "two runs publish the same air");
        assertTrue(a.maxLevel > 0, "there was fog to publish");
        // erupted = landed + into water + lofted + airborne, and the sampled runs book what the unsampled one does
        a.run.assertBooksClose();
        Tephra ta = a.run.tephra, tp = plain.tephra;
        assertEquals(tp.eruptedKg, ta.eruptedKg, 0, "erupted");
        assertEquals(tp.landedKg, ta.landedKg, 0, "landed");
        assertEquals(tp.intoWaterKg, ta.intoWaterKg, 0, "into water");
        assertEquals(tp.loftedKg, ta.loftedKg, 0, "lofted");
        assertEquals(tp.airborneKg(), ta.airborneKg(), 0, "airborne");
        for (int k = 0; k < TephraFall.CLASSES; k++) assertEquals(plain.ground.total(k), a.run.ground.total(k), 0, "raster class " + k);
    }
}
