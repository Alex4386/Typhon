package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The forecast against the live model on the cases of the coarse sprint: the next eruption comes
 * inside the window it gives, and an eruption ends inside the time and volume it gives. Making it
 * changes nothing.
 */
class ForecastTest {
    /** The eruption site of {@code PlumbingEnergyEruptionsTest}: dense rock all the way, 3 m³/s into a 1e10 m³ source. */
    static PlumbingRig eruptionSite() {
        return new PlumbingRig().uniform(BlockKind.DENSE_ROCK).observe(40).dynamics(3, 1e10);
    }

    /** Runs the exact model, not through, until a dike reaches the surface; returns the years it took. */
    static double exactToEruption(PlumbingRig rig, double years) {
        Plumbing p = rig.plumbing;
        double start = p.ageS;
        p.sprint(years, false, true);
        for (int i = 0; p.sprintStatus() != null; i++) {
            if (i > 2_000_000) throw new IllegalStateException("the sprint does not end");
            rig.tick(1);
        }
        List<PlumbingEvent> events = new ArrayList<>();
        p.drainEvents(events::add);
        assertTrue(events.stream().anyMatch(e -> e instanceof PlumbingEvent.SprintEnded s && s.atEruption()), "it stopped at an eruption");
        return (p.ageS - start) / Plumbing.YEAR_S;
    }

    @Test
    void theNextEruptionComesInsideItsWindow() {
        PlumbingRig rig = eruptionSite();
        rig.run(2, 1);
        Plumbing p = rig.plumbing;
        long t0 = System.nanoTime();
        Forecast f = Forecast.now(p, null);
        System.out.printf("forecast in %.0f ms%n", (System.nanoTime() - t0) / 1e6);
        assertNull(f.why(), "an eruption is expected");
        Forecast.Next n = f.next();
        assertNotNull(n);
        System.out.printf("next: %s y (rupture %.3g y), %s m3, %s, column %s, lava %s, %s%n", years(n.inS()), n.ruptureS() / Plumbing.YEAR_S,
                n.volumeM3(), n.style(), n.columnM(), n.lavaLengthM(), n.where());
        double years = exactToEruption(rig, 100);
        System.out.printf("exact: first eruption after %.3f y%n", years);
        assertTrue(years * Plumbing.YEAR_S >= n.inS().low() && years * Plumbing.YEAR_S <= n.inS().high(), "the live run erupts inside the window: " + years);
    }

    @Test
    void theNextEruptionOfTheDefaultSiteComesInsideItsWindow() {
        PlumbingRig rig = CoarseSprintTest.site();
        rig.run(2, 1);
        Forecast f = Forecast.now(rig.plumbing, null);
        Forecast.Next n = f.next();
        assertNotNull(n, "an eruption is expected: " + f.why());
        System.out.printf("default site next: %s y, %s%n", years(n.inS()), n.where());
        double years = exactToEruption(rig, 1000);
        System.out.printf("exact: first eruption after %.3f y%n", years);
        assertTrue(years * Plumbing.YEAR_S >= n.inS().low() && years * Plumbing.YEAR_S <= n.inS().high(), "the live run erupts inside the window: " + years);
    }

    @Test
    void anEruptionEndsInsideItsRange() {
        PlumbingRig rig = eruptionSite();
        rig.run(2, 1);
        exactToEruption(rig, 100);
        Plumbing p = rig.plumbing;
        ConduitState c = null;
        for (int i = 0; i < 100_000 && c == null; i++) {
            rig.tick(10);
            for (ConduitState x : p.conduits()) if (x.system.erupting) c = x;
        }
        assertNotNull(c, "the dike erupted live");
        Forecast f = Forecast.now(p, null);
        Forecast.Erupting e = f.erupting().getFirst();
        System.out.printf("erupting: %s left, %s m3, phases %s, column %s, lava %s, ends by %s%n", e.remainingS(), e.remainingM3(), e.phases(),
                e.columnM(), e.lavaLengthM(), e.ends());
        double start = rig.clockS, erupted = c.system.eruptedM3;
        ConduitState live = c;
        for (int i = 0; i < 5_000_000 && live.system.erupting; i++) rig.tick(10);
        double took = rig.clockS - start, volume = live.system.eruptedM3 - erupted;
        System.out.printf("live: %.3g s, %.3g m3%n", took, volume);
        assertTrue(took >= e.remainingS().low() && took <= e.remainingS().high(), "time: " + took);
        assertTrue(volume >= e.remainingM3().low() && volume <= e.remainingM3().high(), "volume: " + volume);
    }

    /**
     * The forecast's model runs over the plumbing's steps within their budget, not at once: until it is
     * done the forecast says it is being made, and then it gives what the model run at once gives.
     */
    @Test
    void theModelRunsOverStepsWithinTheirBudget() {
        PlumbingRig rig = CoarseSprintTest.site();
        rig.run(2, 1);
        Plumbing p = rig.plumbing;
        Forecast expected = Forecast.now(p, null);
        assertNotNull(expected.next(), "an eruption is expected: " + expected.why());
        Forecast f = p.forecast();
        assertEquals(Forecast.Why.COMPUTING, f.why(), "nothing is run in the call");
        p.step(1e-3, new StepBudget(0));
        assertEquals(Forecast.Why.COMPUTING, p.forecast().why(), "a step with its budget spent runs none of it");
        int steps = 0;
        for (; steps < 1_000_000 && p.forecast().why() == Forecast.Why.COMPUTING; steps++) p.step(1e-3, new StepBudget(1_000_000));
        f = p.forecast();
        System.out.printf("the forecast took %d steps of 1 ms: %s%n", steps, f.line(p.ageS));
        assertNotNull(f.next());
        assertEquals(expected.next().inS(), f.next().inS(), "the same as the model run at once");
        // the column is read over the steps too: the forecast is dated from when that read ended
        assertTrue(f.madeAtS() >= expected.madeAtS() && f.madeAtS() <= p.ageS, "dated from when the model had read the volcano: " + f.madeAtS());
    }

    @Test
    void makingItChangesNothing() {
        PlumbingRig rig = CoarseSprintTest.site();
        rig.coarse(300);
        rig.run(200, 1);
        Plumbing p = rig.plumbing;
        Reservoir body = p.reservoirs().getFirst();
        body.excessM3 += 1e5;
        body.changed();
        p.budget().add(MagmaBudget.MANUAL_IN, 1e5, body.magma);
        String before = p.toJson().toString();
        double held = p.heldM3(), excess = body.excessM3;
        Forecast f = Forecast.now(p, null);
        System.out.println("after 300 y: " + f.line(p.ageS) + "; zones " + f.zones());
        assertEquals(before, p.toJson().toString(), "the volcano's state");
        assertEquals(held, p.heldM3(), 0, "what it holds");
        assertEquals(excess, body.excessM3, 0, "the body's excess");
        assertTrue(f.zones().size() <= Forecast.ZONES && !f.zones().isEmpty(), "the dikes' traces are tracked: " + f.zones());
    }

    /**
     * The cooling-limited length of a channel flow (Pinkerton & Wilson 1994): a few m³/s of basalt on a 5°
     * slope out of a 20 m vent runs kilometres, as Etna's flank flows do; more flux runs further; flat ground
     * keeps it at the vent.
     */
    @Test
    void lavaRunsKilometresAndFurtherWithMoreFlux() {
        double sin = Math.sin(Math.toRadians(5));
        double three = Forecast.lavaLengthM(3, 1e3, 2600, sin, 20), thirty = Forecast.lavaLengthM(30, 1e3, 2600, sin, 20);
        assertTrue(three > 1e3 && three < 2e4, "3 m3/s: " + three + " m");
        assertTrue(thirty > three, "more flux runs further");
        assertEquals(0, Forecast.lavaLengthM(3, 1e3, 2600, 0, 20), "flat ground");
    }

    private static String years(Forecast.Range r) {
        return String.format(java.util.Locale.ROOT, "%.3g..%.3g..%.3g", r.low() / Plumbing.YEAR_S, r.mid() / Plumbing.YEAR_S, r.high() / Plumbing.YEAR_S);
    }
}
