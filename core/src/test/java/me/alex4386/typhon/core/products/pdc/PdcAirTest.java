package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.products.AshAir;
import me.alex4386.typhon.core.products.AshGround;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.products.Tephra;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.UUID;

/** The ash a surge holds and leaves near the ground, in the ash fog (products plan P13d). */
class PdcAirTest {
    static final double MPB = 10;

    /** The air of one chunk where a surge passes, sampled as the world does, with no tephra in the air. */
    static final class Air implements Tephra.World {
        final double[] now = {0};
        final FieldView view = new FieldView();
        final Tephra tephra = new Tephra(new AshGround(null), new Solvers(Runnable::run), this);
        final AshAir air;

        Air() {
            Displays displays = new Displays(new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE));
            DisplayViewer player = displays.viewer(new UUID(0, 1));
            player.at(8, 70, 8, 0, 0, 32);
            air = new AshAir(tephra, view, new AshAir.World() {
                @Override
                public Collection<DisplayViewer> viewers() {
                    return displays.viewers();
                }

                @Override
                public double metresPerBlock(int x, int z) {
                    return MPB;
                }
            });
            air.passages(() -> now[0]);
        }

        /** The published air of chunk (0, 0) after a full round at {@code atS}. */
        FieldView.Air at(double atS) {
            now[0] = atS;
            air.step(StepBudget.unlimited());
            air.step(StepBudget.unlimited());
            view.publish();
            return view.air(0, 0);
        }

        @Override
        public double clockS() {
            return now[0];
        }

        @Override
        public double humidity(int x, int z) {
            return 0.5;
        }

        @Override
        public double rainMPerS(int x, int z) {
            return 0;
        }

        @Override
        public boolean known(int x, int z) {
            return true;
        }

        @Override
        public boolean wet(int x, int z) {
            return false;
        }

        @Override
        public boolean loaded(int x, int z) {
            return true;
        }
    }

    @Test
    void theFogHoldsTheSurgesAshDuringThePassageAndClearsAsItSettles() {
        Air a = new Air();
        FieldView.Current c = PdcDisplayTest.surge(100, 160);
        // the cell holding the chunk's centre, where the chunk is sampled
        a.view.passage(8, 8, c);
        a.view.publish();
        assertEquals(FieldView.Air.NONE, a.at(50), "nothing before the arrival");

        FieldView.Air during = a.at(130);
        double expected = PdcAir.ashKgPerM3(c, PdcAir.EYE_HEIGHT_M, 130);
        assertTrue(expected > 0);
        assertEquals((float) expected, during.ashKgPerM3(), "the surge's ash at eye height while it passes");
        double extinction = AshAir.extinctionPerM(expected, c.surgeDiameterM(), c.particleDensity());
        assertEquals((float) AshAir.visibilityM(extinction), during.visibilityM(), "its visibility");
        assertEquals(AshAir.fogLevel(AshAir.visibilityM(extinction), MPB), during.fogLevel());
        assertTrue(during.fogLevel() > 0, "a surge fogs the air: " + during.visibilityM() + " m");
        assertEquals(during, a.at(159), "the same over the whole passage, at its peak's state");

        // after the passage the ash settles: the profile moves down, less and less at eye height
        double cleared = PdcAir.clearedS(c, PdcAir.EYE_HEIGHT_M);
        assertTrue(cleared > 160);
        double last = during.ashKgPerM3();
        for (int i = 1; i <= 8; i++) {
            double t = 160 + (cleared - 160) * i / 9;
            FieldView.Air after = a.at(t);
            assertTrue(after.ashKgPerM3() > 0, "still ash at " + t + " s");
            assertTrue(after.ashKgPerM3() < last, "less at " + t + " s: " + after.ashKgPerM3() + " after " + last);
            last = after.ashKgPerM3();
        }
        assertEquals(FieldView.Air.NONE, a.at(cleared + 1), "clear once the top has settled past the eyes");
        assertEquals(0, a.view.airChunks());
        assertTrue(a.view.passageAshUntilS() >= cleared, "the view knows how long a surge may hold ash");
        System.out.printf("surge %.3g kg/m3 at eye height, visibility %.3g m (fog %d); clear %.0f s after the end%n", during.ashKgPerM3(),
                during.visibilityM(), during.fogLevel(), cleared - 160);
    }
}
