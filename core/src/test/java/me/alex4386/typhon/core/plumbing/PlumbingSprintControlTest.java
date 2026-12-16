package me.alex4386.typhon.core.plumbing;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static me.alex4386.typhon.core.plumbing.PlumbingControlTest.erupted;
import static me.alex4386.typhon.core.plumbing.PlumbingControlTest.rig;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A sprint asked for by a user: it runs the slow system ahead and stops at an eruption unless told to run through. */
class PlumbingSprintControlTest {
    @Test
    void aSprintRunsTheSlowSystemAheadAndGivesTheClockBack() {
        PlumbingRig rig = rig().dynamics(0.01, 1e9);
        Plumbing p = rig.plumbing;
        double conduction = rig.domain.conductionSpeed();
        p.sprint(200, false, true);
        Plumbing.SprintStatus status = p.sprintStatus();
        assertEquals(200, status.targetYears());
        int ticks = 0;
        double fastest = 0;
        for (; p.sprintStatus() != null && ticks < 100_000; ticks++) {
            rig.tick(1);
            if (p.sprintStatus() != null) fastest = Math.max(fastest, p.sprintStatus().pace());
        }
        assertNull(p.sprintStatus());
        assertEquals(200, p.ageS / Plumbing.YEAR_S, 0.01);
        assertEquals(0.01 * p.ageS, p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), 1);
        assertTrue(fastest >= 1024, "it ran ahead: at most " + fastest + " s a second");
        assertTrue(ticks < 20_000, ticks + " ticks for 200 years");
        assertEquals(conduction, rig.domain.conductionSpeed(), "the heat field is back on the world's clock");
        List<PlumbingEvent> events = new ArrayList<>();
        p.drainEvents(events::add);
        assertTrue(events.stream().anyMatch(e -> e instanceof PlumbingEvent.SprintEnded s && !s.atEruption() && Math.abs(s.yearsDone() - 200) < 0.01));
        assertTrue(events.stream().noneMatch(e -> e instanceof PlumbingEvent.Quake), "a sprint is silent");

        // cancelled part way, it keeps what it did
        p.sprint(1000, true, true);
        rig.run(50, 1);
        double done = p.sprintStatus().doneYears();
        assertTrue(done > 0 && done < 1000);
        p.cancelSprint();
        assertNull(p.sprintStatus());
        assertEquals(200 + done, p.ageS / Plumbing.YEAR_S, 0.01);
        assertEquals(conduction, rig.domain.conductionSpeed());
    }

    @Tag("long")
    @Test
    void aSprintStopsAtAnEruptionUnlessToldToRunThrough() {
        PlumbingRig rig = new PlumbingRig().uniform(me.alex4386.typhon.core.platform.BlockKind.DENSE_ROCK).observe(40).dynamics(3, 1e10);
        Plumbing p = rig.plumbing;
        p.sprint(50, false, true);
        for (int i = 0; i < 50_000 && p.sprintStatus() != null; i++) rig.tick(1);
        assertNull(p.sprintStatus());
        assertTrue(p.ageS / Plumbing.YEAR_S < 49, "it stopped early, at " + p.ageS / Plumbing.YEAR_S + " y");
        assertEquals(1, p.conduits().size());
        assertTrue(p.agedEruptions().isEmpty());
        List<PlumbingEvent> events = new ArrayList<>();
        p.drainEvents(events::add);
        assertTrue(events.stream().anyMatch(e -> e instanceof PlumbingEvent.SprintEnded s && s.atEruption()));
        // the eruption then runs on the world's clock, for the host to place
        rig.run(200, 1);
        assertTrue(p.poll("main").tick().vent().massRateKgPerS > 0);

        double before = erupted(p);
        rig.sprint(5);
        assertFalse(p.agedEruptions().isEmpty(), "eruptions inside a sprint are recorded");
        double recorded = 0;
        for (Plumbing.AgedEruption e : p.agedEruptions()) recorded += e.volumeM3();
        assertTrue(recorded > 0 && recorded <= erupted(p) + 1 && erupted(p) > before, recorded + " recorded of " + erupted(p));
        assertEquals(0, rig.volumeGap() / p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), 1e-6);
    }
}
