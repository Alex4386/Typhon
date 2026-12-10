package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.StyleSolver;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.settings.Settings;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a user does to a volcano: the two modes, a conduit opened by hand, a style asked for, holds, the clock. */
class PlumbingControlTest {
    private static PlumbingRig rig() {
        return new PlumbingRig().crust(-1500).observe(40);
    }

    private static double erupted(Plumbing p) {
        return p.budget().get(MagmaBudget.ERUPTED, MagmaBudget.VOLUME);
    }

    @Test
    void aManualConduitEruptsWhileItIsOpenAndItsBooksClose() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        assertEquals(ControlMode.MANUAL, p.mode(), "a created volcano is driven by hand");
        rig.run(50, 1);
        assertTrue(p.conduits().isEmpty());
        assertEquals(0, p.poll("main").tick().vent().massRateKgPerS);

        ConduitState c = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertNotNull(c);
        assertInstanceOf(ManualFeed.class, c.feed);
        rig.run(100, 1);
        assertTrue(c.system.erupting);
        Plumbing.Poll poll = p.poll("main");
        assertTrue(poll.tick().started() && !poll.tick().ended());
        assertTrue(poll.seconds() > 90, "the poll covers the time since the last one: " + poll.seconds());
        VentOutput out = poll.tick().vent();
        assertTrue(out.massRateKgPerS > 0 && out.lavaKgPerS + out.ashKgPerS + out.bombKgPerS + out.domeKgPerS > 0);
        assertTrue(poll.tick().unrest().gasFluxKgPerS() > 0);
        List<PlumbingEvent> events = new ArrayList<>();
        p.drainEvents(events::add);
        assertTrue(events.stream().anyMatch(e -> e instanceof PlumbingEvent.EruptionStarted s && s.vent().equals("main")));
        // a second poll sees no new start
        rig.run(10, 1);
        assertFalse(p.poll("main").tick().started());

        // what erupted is what the user's feed put in, to the m³
        assertTrue(erupted(p) > 0);
        assertEquals(erupted(p), p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME), 1e-6 * erupted(p));
        assertEquals(0, rig.volumeGap(), 1e-6 * erupted(p));
        assertEquals(0, p.source().storedM3, "the deep source is not part of a manual eruption");

        p.close("main");
        double total = erupted(p);
        rig.run(20, 1);
        assertNull(p.conduit("main"));
        assertEquals(total, erupted(p));
        assertTrue(p.poll("main").tick().ended(), "the host is told once that it ended");
        assertFalse(p.poll("main").tick().ended());
    }

    /** A style is asked of the solver, and what then erupts is what the conduit calculation gives for the solver's answer. */
    @Test
    void aRequestedStyleIsSolvedForNotForced() {
        for (EruptionClassifier.Style target : new EruptionClassifier.Style[] {EruptionClassifier.Style.HAWAIIAN, EruptionClassifier.Style.PLINIAN}) {
            PlumbingRig rig = rig();
            Plumbing p = rig.plumbing;
            ConduitState c = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
            StyleSolver.Result result = p.requestStyle("main", target, null, Double.NaN, false);
            StyleSolver.StyleSolution s = assertInstanceOf(StyleSolver.StyleSolution.class, result);
            assertEquals(s.magma().silicaWt(), c.feed.magma().silicaWt(), "the feed erupts the magma the solver found");
            rig.run(300, 1);
            assertTrue(c.system.erupting, target + " erupts");
            VentOutput out = p.poll("main").tick().vent();
            assertEquals(target, EruptionClassifier.style(out), "what the conduit does");
        }
        // a style that cannot exist at this vent is refused, and nothing changes
        PlumbingRig rig = rig();
        ConduitState c = rig.plumbing.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        double silica = c.feed.magma().silicaWt();
        assertInstanceOf(StyleSolver.Infeasible.class,
                rig.plumbing.requestStyle("main", EruptionClassifier.Style.VULCANIAN, EruptionClassifier.Cause.PHREATOMAGMATIC, Double.NaN, false));
        assertEquals(silica, c.feed.magma().silicaWt());
    }

    @Test
    void theModeDecidesWhoFeedsTheVolcano() {
        PlumbingRig rig = rig().dynamics(3, 1e9);
        Plumbing p = rig.plumbing;
        assertEquals(ControlMode.DYNAMICS, p.mode());
        rig.settings.set(Settings.SPEED_PLUMBING, 1000.0);
        rig.run(100, 1);
        double stored = p.source().storedM3;
        assertEquals(3 * p.ageS, stored, 1e-6);
        assertEquals(99 * 1000, p.ageS, 1e-6, "the first tick only sets the clock");
        // back to manual: the supply stops, and the conduits dynamics opened are closed and named
        p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        List<String> closed = p.mode(ControlMode.MANUAL);
        assertEquals(ControlMode.MANUAL, p.mode());
        assertTrue(closed.isEmpty(), "a user's conduit is the user's: " + closed);
        rig.run(100, 1);
        assertEquals(stored, p.source().storedM3, 1e-6);
        // a disabled volcano does not step at all
        p.mode(ControlMode.DYNAMICS);
        p.enabled = false;
        double age = p.ageS;
        rig.run(100, 1);
        assertEquals(age, p.ageS);
        assertEquals(stored, p.source().storedM3, 1e-6);
    }

    /** {@code speed.plumbing} multiplies the slow system's clock and nothing else. */
    @Test
    void speedPlumbingScalesTheSlowClock() {
        PlumbingRig one = rig().dynamics(0.5, 1e9), fast = rig().dynamics(0.5, 1e9);
        fast.settings.set(Settings.SPEED_PLUMBING, 50.0);
        one.run(200, 2);
        fast.run(200, 2);
        assertEquals(398, one.plumbing.ageS, 1e-9);
        assertEquals(50 * 398, fast.plumbing.ageS, 1e-6);
        assertEquals(0.5 * 398, one.plumbing.source().storedM3, 1e-9);
        assertEquals(50 * one.plumbing.source().storedM3, fast.plumbing.source().storedM3, 1e-6);
        assertEquals(50, fast.domain.conductionSpeed() / one.domain.conductionSpeed(), 1e-9, "the rock conducts on the same clock");
    }

    @Test
    void aSprintRunsTheSlowSystemAheadAndGivesTheClockBack() {
        PlumbingRig rig = rig().dynamics(0.01, 1e9);
        Plumbing p = rig.plumbing;
        double conduction = rig.domain.conductionSpeed();
        p.sprint(200, false);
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
        p.sprint(1000, true);
        rig.run(50, 1);
        double done = p.sprintStatus().doneYears();
        assertTrue(done > 0 && done < 1000);
        p.cancelSprint();
        assertNull(p.sprintStatus());
        assertEquals(200 + done, p.ageS / Plumbing.YEAR_S, 0.01);
        assertEquals(conduction, rig.domain.conductionSpeed());
    }

    /** A sprint that is not asked to run through stops at the first eruption; one that is records them and places nothing. */
    @Test
    void aSprintStopsAtAnEruptionUnlessToldToRunThrough() {
        PlumbingRig rig = new PlumbingRig().uniform(me.alex4386.typhon.core.platform.BlockKind.DENSE_ROCK).observe(40).dynamics(3, 1e10);
        Plumbing p = rig.plumbing;
        p.sprint(50, false);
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

    @Test
    void holdsKeepWhatTheyNameAndAreBooked() {
        // dikes: the source fills to its limit, nothing leaves it, and the back-pressure stops the supply
        PlumbingRig rig = rig().dynamics(3, 1e9);
        Plumbing p = rig.plumbing;
        p.holdDikes = true;
        assertEquals(List.of("dikes"), p.holds());
        rig.sprint(3);
        double held = p.source().overpressurePa();
        assertTrue(held >= p.sourceLimitPa() && held < 1.5 * p.sourceLimitPa(), "held in at its limit: " + held);
        assertTrue(p.sourceBlocked(), "the supply cannot enter a source that may not rupture");
        double supplied = p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME);
        rig.sprint(1);
        assertEquals(supplied, p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), "nothing is booked while it is blocked");
        assertTrue(p.dikes().isEmpty());
        p.clearHolds();
        assertTrue(p.holds().isEmpty());
        rig.settings.set(Settings.SPEED_PLUMBING, 1000.0);
        rig.run(5, 1);
        assertFalse(p.dikes().isEmpty(), "let go, it ruptures");

        // conduit: a held conduit cannot close, and says so; no conduit, no hold
        PlumbingRig manual = rig();
        assertFalse(manual.plumbing.holdConduit("main", true));
        ConduitState c = manual.plumbing.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertTrue(manual.plumbing.holdConduit("main", true));
        assertTrue(c.heldOpen());
        assertEquals(List.of("conduit main"), manual.plumbing.holds());
        assertFalse(manual.plumbing.holdPressure(1, 1e6), "no such reservoir");
        assertFalse(manual.plumbing.holdState(1, true));
    }

    /** A body made by hand: a thick sill becomes molten cells, a reservoir whose pressure and state can be held. */
    @Test
    void aReservoirCanBeHeldAtAPressureAndInItsState() {
        // dynamics without supply: the body may rupture and drain once it is let go, as physics has it
        PlumbingRig rig = rig().dynamics(0, 1e10);
        Plumbing p = rig.plumbing;
        p.intrude(Plumbing.Intrusion.SILL, 1.5e7, 300);
        assertEquals(1.5e7, p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME));
        for (int i = 0; i < 400 && p.reservoirs().isEmpty(); i++) rig.tick(60);
        assertEquals(1, p.reservoirs().size(), "the sill became a body of cells");
        Reservoir r = p.reservoirs().get(0);
        assertEquals(0, rig.volumeGap(), 1.5e7 * 1e-5);
        assertTrue(r.volumeM3 > 5e6 && r.cells() > 50, r.volumeM3 + " m³ in " + r.cells() + " cells");

        assertTrue(p.holdPressure(r.id, 4e6));
        assertEquals(4e6, r.overpressurePa());
        assertTrue(p.holds().contains("pressure " + r.id + " 4.0"));
        double temperature = r.magma.temperatureC(), crystals = r.magma.crystalFraction();
        assertTrue(p.holdState(r.id, true));
        rig.settings.set(Settings.SPEED_PLUMBING, 1e5);
        rig.run(400, 60);
        Reservoir now = p.reservoirs().get(0);
        assertEquals(r.id, now.id);
        assertEquals(4e6, now.overpressurePa(), "the pressure stays where it was put");
        assertEquals(temperature, now.magma.temperatureC(), 1e-6, "76 years on, it has not cooled");
        assertEquals(crystals, now.magma.crystalFraction(), 1e-9);
        assertEquals(0, rig.volumeGap(), 1.5e7 * 1e-5, "what the holds put in and took out is in the books");

        // let go, it is the rock's again: it cools and crystallises
        p.clearHolds();
        assertTrue(p.holds().isEmpty());
        rig.run(400, 60);
        assertEquals(0, rig.volumeGap(), 1.5e7 * 1e-5);
        assertTrue(p.reservoirs().isEmpty() || p.reservoirs().get(0).magma.temperatureC() < temperature - 1, "it cools once it is let go");
    }

    @Test
    void theStateOfAVolcanoSurvivesSavingAndLoading() throws IOException {
        PlumbingRig rig = new PlumbingRig().step(-2500).observe(40).dynamics(3, 1e9);
        Plumbing p = rig.plumbing;
        rig.sprint(1.5);
        p.holdDikes = true;
        p.open("side", 30, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        p.sprint(40, true);
        rig.run(20, 1);
        String saved = p.toJson().toString();
        assertTrue(saved.contains("\"sprint\"") && saved.contains("\"budget\"") && saved.contains("\"holds\""));
        p.load(JsonParser.parseString(saved).getAsJsonObject());
        assertEquals(saved, p.toJson().toString(), "loading what was saved changes nothing");
        assertNotNull(p.sprintStatus(), "a sprint goes on after a restart");
        assertTrue(p.holdDikes);
        assertNotNull(p.conduit("side"));

        // an unknown key is an error, not something to skip
        JsonObject bad = JsonParser.parseString(saved).getAsJsonObject();
        bad.addProperty("lumpedChamber", 1);
        try {
            p.load(bad);
            throw new AssertionError("an unknown key was accepted");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("lumpedChamber"), expected.getMessage());
        }
    }
}
