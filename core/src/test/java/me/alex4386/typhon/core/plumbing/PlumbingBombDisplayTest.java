package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.products.BombDisplay;
import me.alex4386.typhon.core.products.BombField;
import me.alex4386.typhon.core.products.BombFlight;
import me.alex4386.typhon.core.products.BombLaunch;
import me.alex4386.typhon.core.products.Launcher;
import me.alex4386.typhon.core.visual.BombsState;
import me.alex4386.typhon.core.visual.VisualProtocol;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** The bombs' display tier (products P4): a few drawn bombs, the same on every run, flown the same by the mod, and no change to the physics. */
class PlumbingBombDisplayTest {
    static final int PER_TICK = 3;
    static final double TIME_SCALE = 0.1;

    /** A display that keeps what it is handed; one tick a plumbing step. */
    static final class Drawn implements BombField.Display {
        final List<BombLaunch> launches = new ArrayList<>();
        long tick;

        @Override
        public boolean wanted() {
            return true;
        }

        @Override
        public long tick() {
            return tick;
        }

        @Override
        public int perTick() {
            return PER_TICK;
        }

        @Override
        public double secondsPerTick(double secondsPerTick) {
            return BombFlight.secondsPerTick(secondsPerTick, TIME_SCALE);
        }

        @Override
        public void launch(BombLaunch launch) {
            launches.add(launch);
        }
    }

    static PlumbingBombsTest.Run erupt(Drawn drawn, double hours) {
        PlumbingBombsTest.Run run = new PlumbingBombsTest.Run(rig -> {});
        if (drawn != null) run.bombs.display(drawn);
        Plumbing p = run.rig.plumbing;
        p.mode(ControlMode.GUIDED);
        Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.STROMBOLIAN, null, Double.NaN, hours * 3600,
                Plumbing.defaultSupply());
        assertNotNull(start.conduit(), "Strombolian is feasible: " + start.solution());
        double dt = 30;
        for (int i = 0; i < hours * 3600 / dt; i++) {
            run.rig.tick(dt);
            run.clock += dt;
            if (drawn != null) drawn.tick++;
            run.bombs.step(run.clock, StepBudget.unlimited());
        }
        return run;
    }

    @Test
    void aFewBombsAreDrawnAndTheirFlightsLastAboutASecondOrTwo() {
        Drawn drawn = new Drawn();
        PlumbingBombsTest.Run run = erupt(drawn, 1);
        List<BombLaunch> all = drawn.launches;
        assertTrue(!all.isEmpty(), "bombs were drawn");
        assertTrue(all.size() <= PER_TICK * drawn.tick, all.size() + " drawn over " + drawn.tick + " ticks");
        assertEquals(all.size(), run.bombs.drawn);
        double shortest = Double.MAX_VALUE, longest = 0;
        for (BombLaunch b : all) {
            float[] path = b.path();
            assertEquals(0, path[0]);
            assertEquals(0, path[1]);
            assertEquals(0, path[2]);
            // flat ground at the vent's top: every flight comes down there
            assertEquals(0, path[path.length - 2], 1e-3, "lands on the ground");
            double screen = b.ticks() * BombFlight.SCREEN_SECONDS_PER_TICK;
            shortest = Math.min(shortest, screen);
            longest = Math.max(longest, screen);
            assertTrue(b.secondsPerTick() <= run.rig.settings.get(me.alex4386.typhon.core.settings.Settings.SCALE_TIME), "never faster than the world clock");
        }
        System.out.printf("%d bombs drawn over %d ticks; flights %.2f to %.2f s on screen%n", all.size(), drawn.tick, shortest, longest);
        assertTrue(longest <= 6 && longest >= 0.3, "flights of about 1 to 3 s on screen (D4): " + shortest + " to " + longest);
    }

    @Test
    void drawingBombsChangesNothingInThePhysics() {
        PlumbingBombsTest.Run drawn = erupt(new Drawn(), 1), plain = erupt(null, 1);
        assertEquals(plain.bombs.depositedKg, drawn.bombs.depositedKg);
        assertEquals(plain.bombs.splashedKg, drawn.bombs.splashedKg);
        assertEquals(plain.bombs.launchedKg, drawn.bombs.launchedKg);
        double[][] a = plain.heights(), b = drawn.heights();
        for (int i = 0; i < a.length; i++) assertArrayEquals(a[i], b[i], "row " + i);
    }

    @Test
    void twoRunsDrawTheSameBombsBitForBit() {
        Drawn a = new Drawn(), b = new Drawn();
        erupt(a, 0.5);
        erupt(b, 0.5);
        assertEquals(a.launches.size(), b.launches.size());
        for (int i = 0; i < a.launches.size(); i++) {
            assertArrayEquals(a.launches.get(i).path(), b.launches.get(i).path(), "bomb " + i);
            assertEquals(a.launches.get(i).tick(), b.launches.get(i).tick());
        }
    }

    @Test
    void theModFliesTheSameFlightFromTheLaunchRecord() throws IOException {
        Drawn drawn = new Drawn();
        erupt(drawn, 0.5);
        int checked = 0;
        for (int i = 0; i < drawn.launches.size(); i += Math.max(1, drawn.launches.size() / 50)) {
            BombLaunch b = drawn.launches.get(i);
            BombsState sent = new BombsState(List.of(BombDisplay.air(b)), List.of(BombDisplay.record(b, 1)));
            BombsState got = (BombsState) VisualProtocol.decode(VisualProtocol.encode(sent));
            BombsState.Launch l = got.launches().get(0);
            Launcher.Flight f = new Launcher.Flight();
            float[] path = BombFlight.path(l.diameterM(), l.densityKgPerM3(), l.drag(), l.speedMPerS(), l.polarRad(), l.azimuthRad(),
                    got.airs().get(0).launcher(), l.reducedDragM(), l.ground(), l.secondsPerTick(), f);
            assertNotNull(path);
            float[] server = b.path();
            assertEquals(BombFlight.ticks(server), BombFlight.ticks(path), 1, "the same length of flight");
            int a = server.length - 3, c = path.length - 3;
            double miss = Math.hypot(server[a] - path[c], server[a + 2] - path[c + 2]);
            double range = Math.hypot(server[a], server[a + 2]);
            assertTrue(miss <= 0.01 * range + 0.5, "lands where the server's lands: " + miss + " m off over " + range + " m");
            checked++;
        }
        assertTrue(checked > 0);
    }

    @Test
    void drawnBombsLandWhereTheMassTierBooksDeposits() {
        Drawn drawn = new Drawn();
        PlumbingBombsTest.Run run = erupt(drawn, 1);
        for (int i = 0; i < 4 && run.bombs.busy(); i++) run.bombs.step(run.clock, StepBudget.unlimited());
        double[][] h = run.heights();
        int r = PlumbingBombsTest.R, in = 0, booked = 0;
        double mpb = PlumbingRig.SCALE.metresPerBlock();
        for (BombLaunch b : drawn.launches) {
            float[] p = b.path();
            int x = b.x() + (int) Math.floor(p[p.length - 3] / mpb + 0.5), z = b.z() + (int) Math.floor(p[p.length - 1] / mpb + 0.5);
            if (Math.abs(x) > r || Math.abs(z) > r) continue;
            in++;
            if (h[x + r][z + r] > 0) booked++;
        }
        assertTrue(in > 0);
        assertTrue(booked >= 0.95 * in, booked + " of " + in + " drawn bombs land on a column with a deposit");
    }
}
