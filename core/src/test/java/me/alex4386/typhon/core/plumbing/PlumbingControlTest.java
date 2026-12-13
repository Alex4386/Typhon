package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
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

    /**
     * A new volcano reads its first stress field before its live model runs, within the step budget.
     * On a busy server the budget may be spent before the volcano's turn: it still reads a row of the
     * field each step, so a manual start erupts within a few dozen steps, not one step per load cell.
     */
    @Test
    void aManualStartEruptsSoonWhenItsStepsFindTheBudgetSpent() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        ConduitState c = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertNotNull(c);
        int steps = 0;
        while (!c.system.erupting) {
            rig.clockS += 1;
            me.alex4386.typhon.core.job.StepBudget spent = me.alex4386.typhon.core.job.StepBudget.ofUnits(1);
            spent.work(1);
            rig.world.step(rig.clockS, spent);
            assertTrue(++steps < 200, "no eruption after " + steps + " steps");
        }
        assertTrue(p.poll("main").tick().started(), "the start is told");
    }

    /** With no reservoir under the vent a manual start draws on the deep source: held there, refilled from below, until stop. */
    @Test
    void aManualStartWithoutAReservoirHoldsTheDeepSource() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        assertEquals(ControlMode.MANUAL, p.mode(), "a created volcano is driven by hand");
        rig.run(50, 1);
        assertTrue(p.conduits().isEmpty());
        assertEquals(0, p.poll("main").tick().vent().massRateKgPerS);

        ConduitState c = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertNotNull(c);
        assertNotNull(c.manual);
        assertEquals(ConduitState.SOURCE, c.feedId);
        assertEquals(p.source().elevationM, PlumbingRig.SCALE.elevationM(PlumbingRig.VENT_Y + 1) - c.lengthM, 1e-6, "the conduit reaches down to the source");
        double held = c.manual.overpressurePa(), stored = p.source().storedM3;
        assertEquals(held, p.source().overpressurePa(), "the source is held at the pressure that gives the flux");
        rig.run(100, 1);
        assertTrue(c.system.erupting);
        Plumbing.Poll poll = p.poll("main");
        assertTrue(poll.tick().started() && !poll.tick().ended());
        assertTrue(poll.seconds() > 90, "the poll covers the time since the last one: " + poll.seconds());
        VentOutput out = poll.tick().vent();
        assertTrue(out.massRateKgPerS > 0 && out.lavaKgPerS + out.ashKgPerS + out.bombKgPerS + out.domeKgPerS > 0);
        assertEquals(c.manual.fluxNowM3PerS(), out.drainM3PerS, 1e-9 * out.drainM3PerS);
        assertTrue(poll.tick().unrest().gasFluxKgPerS() > 0);
        List<PlumbingEvent> events = new ArrayList<>();
        p.drainEvents(events::add);
        assertTrue(events.stream().anyMatch(e -> e instanceof PlumbingEvent.EruptionStarted s && s.vent().equals("main")));
        rig.run(10, 1);
        assertFalse(p.poll("main").tick().started(), "a second poll sees no new start");

        // what erupted came in from below, to the m³, and the source is where it was put
        assertTrue(erupted(p) > 0);
        assertEquals(erupted(p), p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME), 1e-9 * erupted(p));
        assertEquals(0, rig.volumeGap(), 1e-6 * erupted(p));
        assertEquals(held, p.source().overpressurePa());
        assertEquals(stored, p.source().storedM3);
        assertTrue(p.dikes().isEmpty());

        // stop: the eruption ends in that step; the source is let go at the pressure it was held at
        p.close("main");
        assertFalse(c.system.erupting);
        assertNull(p.conduit("main"));
        assertFalse(p.source().held());
        assertEquals(held, p.source().overpressurePa(), 1e-9 * Math.abs(held), "the source keeps its state");
        assertEquals(0, rig.volumeGap(), 1e-6 * erupted(p));
        double total = erupted(p);
        rig.run(20, 1);
        assertEquals(total, erupted(p));
        assertTrue(p.poll("main").tick().ended(), "the host is told once that it ended");
        assertFalse(p.poll("main").tick().ended());
    }

    /** A sill a user intruded, grown into a reservoir of cells: of a wetter magma than the site's supply. */
    private static Reservoir reservoir(PlumbingRig rig, Magma magma) {
        Plumbing p = rig.plumbing;
        p.manualMagma = magma;
        p.intrude(Plumbing.Intrusion.SILL, 1.5e7, 300);
        for (int i = 0; i < 400 && p.reservoirs().isEmpty(); i++) rig.tick(60);
        assertEquals(1, p.reservoirs().size(), "the sill became a body of cells");
        return p.reservoirs().get(0);
    }

    private static final Magma WET = new Magma(52, me.alex4386.typhon.core.field.PhaseModel.liquidusC(52, 2), 2, 0.1, 0.1, 0);

    /** A manual start on a reservoir erupts the reservoir's own magma at the asked flux, and holds its pressure and volume. */
    @Test
    void aManualStartHoldsTheReservoirUnderTheVentUntilStop() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        Reservoir r = reservoir(rig, WET);
        MagmaBudget books = p.budget();
        double manualBefore = books.get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME), eruptedBefore = erupted(p);
        double[] waterBefore = {books.get(MagmaBudget.ERUPTED, MagmaBudget.H2O), books.get(MagmaBudget.ERUPTED, MagmaBudget.MASS),
                books.get(MagmaBudget.MANUAL_IN, MagmaBudget.H2O), books.get(MagmaBudget.MANUAL_IN, MagmaBudget.MASS)};
        p.manualFluxM3PerS = 5;
        ConduitState c = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertEquals(r.id, c.feedId, "it draws on the reservoir under the vent");
        assertTrue(c.manual.matched());
        double held = c.manual.overpressurePa(), excess = r.excessM3;
        assertEquals(held, r.overpressurePa());
        assertTrue(p.holds().stream().anyMatch(h -> h.startsWith("manual main on reservoir #" + r.id)), p.holds().toString());
        for (int i = 0; i < 200; i++) {
            rig.tick(60);
            assertTrue(c.system.erupting, "it cannot stop by itself");
            assertEquals(5, c.lastOutput.drainM3PerS, 1e-6, "the asked flux");
        }
        assertEquals(r, p.reservoirs().get(0));
        assertEquals(excess, r.excessM3, "the volume the cavity stores is where it was put");
        assertEquals(c.manual.overpressurePa(), r.overpressurePa(), "the pressure is held");
        assertEquals(held, r.overpressurePa(), 0.05 * Math.abs(held), "and stays near where it was put while the magma evolves");
        assertTrue(p.dikes().isEmpty() && p.sills().isEmpty());

        double out = erupted(p) - eruptedBefore, in = p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME) - manualBefore;
        assertEquals(5 * 200 * 60, out, 1e-6 * out);
        assertEquals(out, in, 1e-9 * out, "as much came in from below as erupted");
        assertEquals(0, rig.volumeGap(), 1e-5 * 1.5e7);
        // what erupted is the reservoir's wet magma; what came in is the site's drier supply
        double eruptedWater = (books.get(MagmaBudget.ERUPTED, MagmaBudget.H2O) - waterBefore[0]) / (books.get(MagmaBudget.ERUPTED, MagmaBudget.MASS) - waterBefore[1]);
        double inWater = (books.get(MagmaBudget.MANUAL_IN, MagmaBudget.H2O) - waterBefore[2]) / (books.get(MagmaBudget.MANUAL_IN, MagmaBudget.MASS) - waterBefore[3]);
        assertTrue(eruptedWater > inWater + 0.005, eruptedWater + " erupted against " + inWater + " supplied (mass fractions)");

        // stop ends it in that step; the reservoir stays, let go at the held pressure
        p.close("main");
        assertFalse(c.system.erupting);
        assertNull(p.conduit("main"));
        assertTrue(Double.isNaN(r.holdPressurePa));
        assertEquals(held, r.overpressurePa(), 0.05 * Math.abs(held));
        double total = erupted(p);
        rig.tick(60);
        assertEquals(total, erupted(p), "nothing erupts after stop");
        assertEquals(r.id, p.reservoirs().get(0).id, "the reservoir stays");
        assertTrue(p.poll("main").tick().ended());
    }

    /**
     * The body a manual start holds is that start's: no other start draws on it. A manual start does
     * not take over a pressure hold, and another volcano's body is not this volcano's to hold.
     */
    @Test
    void aHeldBodyIsNotSharedWithOtherStarts() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        Reservoir r = reservoir(rig, WET);
        p.manualFluxM3PerS = 5;
        ConduitState c = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertEquals(r.id, c.feedId);
        double held = r.holdPressurePa;
        assertNull(p.open("side", 1, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.RESERVOIR), "a reservoir start on the held body");
        assertNull(p.open("side", 1, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL), "a second manual start on it");
        assertTrue(p.whyNotOpen("side", 1, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.RESERVOIR).contains("manual eruption at vent main"));
        Plumbing.GuidedStart guided = p.startGuided("side", 1, PlumbingRig.VENT_Y, 0, EruptionClassifier.Style.HAWAIIAN, null, Double.NaN, 3600,
                Plumbing.defaultSupply());
        assertNull(guided.conduit(), "a guided start on it");
        assertInstanceOf(StyleSolver.Infeasible.class, guided.solution());
        assertNull(p.conduit("side"));
        assertEquals(held, r.holdPressurePa, "the manual eruption's hold is untouched");
        assertTrue(c.system.erupting || p.conduits().contains(c));

        // stopped, the body is free; a pressure hold on it is not taken over by a manual start
        p.close("main");
        assertTrue(p.holdPressure(r.id, 4e6));
        assertNull(p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL));
        assertTrue(p.whyNotOpen("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL).contains("hold pressure " + r.id + " off"));
        assertEquals(4e6, r.holdPressurePa);
        assertEquals(List.of("pressure " + r.id + " 4.0"), p.holds());

        // another volcano with a vent over the same body does not hold it: its manual start draws on its own source
        Plumbing other = new Plumbing(rig.world, PlumbingRig.UID + 1, rig.settings, () -> rig.domain, rig.config, 0, PlumbingRig.VENT_Y, 0,
                Plumbing.defaultSupply());
        assertNull(other.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.RESERVOIR), "no reservoir of its own");
        ConduitState foreign = other.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertEquals(ConduitState.SOURCE, foreign.feedId);
        assertEquals(4e6, r.holdPressurePa);
    }

    /** A manual eruption whose reservoir merges into a larger one follows the merged body, with its hold. */
    @Test
    void aManualEruptionFollowsItsReservoirIntoAMerger() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        Reservoir r = reservoir(rig, WET);
        p.manualFluxM3PerS = 5;
        ConduitState c = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertEquals(r.id, c.feedId);
        // a larger body beside it, out of the vent's column, then the cell between them
        int[] at = new int[3];
        int size = 1 << rig.domain.grid.shift, maxX = Integer.MIN_VALUE, y = 0, z = 0;
        for (int i = 0; i < r.cells(); i++) {
            ReservoirFinder.position(r, i, at);
            if (at[0] > maxX) {
                maxX = at[0];
                y = at[1];
                z = at[2];
            }
        }
        Magma hot = new Magma(52, me.alex4386.typhon.core.field.PhaseModel.liquidusC(52, 2), 2, 0.1, 0.1, 0);
        int far = maxX + 2 * size, n = (int) Math.ceil(Math.sqrt(r.cells() + 10));
        for (int dx = 0; dx < n; dx++)
            for (int dz = -n / 2; dz < n - n / 2; dz++) rig.world.cells.intrude(far + dx * size, y, z + dz * size, rig.domain.grid.volumeM3(y), hot, y);
        for (int i = 0; i < 20 && p.reservoirs().size() < 2; i++) rig.tick(60);
        assertEquals(2, p.reservoirs().size(), "two bodies");
        assertEquals(r.id, c.feedId);
        rig.world.cells.intrude(maxX + size, y, z, rig.domain.grid.volumeM3(y), hot, y);
        for (int i = 0; i < 20 && p.reservoirs().size() > 1; i++) rig.tick(60);
        assertEquals(1, p.reservoirs().size(), "they joined");
        Reservoir merged = p.reservoirs().get(0);
        assertTrue(merged.id != r.id, "the merged body kept the larger one's id");
        assertEquals(c, p.conduit("main"), "the eruption goes on");
        assertEquals(merged.id, c.feedId);
        assertEquals(c.manual.overpressurePa(), merged.overpressurePa(), "the merged body is held");
        rig.run(20, 60);
        assertTrue(c.system.erupting);
        assertEquals(5, c.lastOutput.drainM3PerS, 1e-6);
        p.close("main");
        assertTrue(Double.isNaN(merged.holdPressurePa), "stop lets it go");
    }

    /** A held pressure past the reservoir's rupture limit sends no dike, even in dynamics mode. */
    @Test
    void aManualHoldPastTheRuptureLimitLeaksNoDike() {
        PlumbingRig rig = rig().dynamics(0, 1e10);
        Plumbing p = rig.plumbing;
        Reservoir r = reservoir(rig, WET);
        ConduitState c = null;
        for (double flux = 10; flux < 1e9 && (c == null || c.manual.overpressurePa() <= r.ruptureLimitPa); flux *= 4) {
            p.manualFluxM3PerS = flux;
            c = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        }
        assertTrue(c.manual.overpressurePa() > r.ruptureLimitPa, c.manual.overpressurePa() + " Pa held, limit " + r.ruptureLimitPa);
        java.util.Set<Integer> before = new java.util.HashSet<>();
        p.dikes().forEach(d -> before.add(d.id));
        p.sills().forEach(sill -> before.add(sill.id));
        for (int i = 0; i < 200; i++) {
            rig.tick(60);
            assertTrue(c.system.erupting);
        }
        assertTrue(p.dikes().stream().allMatch(d -> before.contains(d.id)) && p.sills().stream().allMatch(sill -> before.contains(sill.id)),
                "the eruption is the held body's only way out");
    }

    /** A manual eruption saved part way goes on after loading where it was. */
    @Test
    void aManualHoldSurvivesSavingAndLoading() throws IOException {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        Reservoir r = reservoir(rig, WET);
        p.manualFluxM3PerS = 5;
        ConduitState c = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        rig.run(20, 60);
        double held = r.overpressurePa();
        String saved = p.toJson().toString();
        p.load(JsonParser.parseString(saved).getAsJsonObject());
        assertEquals(saved, p.toJson().toString(), "loading what was saved changes nothing");
        ConduitState loaded = p.conduit("main");
        assertNotNull(loaded.manual);
        assertEquals(r.id, loaded.feedId);
        assertEquals(5, loaded.manual.fluxM3PerS);
        assertEquals(held, rig.world.reservoir(r.id).overpressurePa(), "the reservoir is still held");
        double before = erupted(p);
        rig.run(20, 60);
        assertTrue(loaded.system.erupting);
        assertEquals(5 * 20 * 60, erupted(p) - before, 1e-6 * erupted(p));
        assertEquals(erupted(p), p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME) - 1.5e7, 1e-6 * erupted(p));

        // on the source as well
        PlumbingRig deep = rig();
        deep.plumbing.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        deep.run(10, 1);
        double pa = deep.plumbing.source().overpressurePa();
        String json = deep.plumbing.toJson().toString();
        deep.plumbing.load(JsonParser.parseString(json).getAsJsonObject());
        assertEquals(json, deep.plumbing.toJson().toString());
        assertTrue(deep.plumbing.source().held());
        assertEquals(pa, deep.plumbing.source().overpressurePa());
        deep.run(10, 1);
        assertTrue(deep.plumbing.conduit("main").system.erupting);
    }

    /** A style is asked of the solver on the body's own magma, and what then erupts is what the conduit calculation gives. */
    @Test
    void aRequestedStyleIsSolvedForNotForced() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        ConduitState c = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        Magma magma = c.feed.magma();
        StyleSolver.Result result = p.requestStyle("main", EruptionClassifier.Style.HAWAIIAN, null, Double.NaN);
        StyleSolver.StyleSolution s = assertInstanceOf(StyleSolver.StyleSolution.class, result);
        assertEquals(magma, c.feed.magma(), "the body's magma is not rewritten");
        assertEquals(s.fluxM3PerS(), c.manual.fluxNowM3PerS(), 1e-9 * s.fluxM3PerS());
        assertEquals(c.manual.overpressurePa(), p.source().overpressurePa());
        rig.run(300, 1);
        assertTrue(c.system.erupting);
        assertEquals(EruptionClassifier.Style.HAWAIIAN, EruptionClassifier.style(p.poll("main").tick().vent()), "what the conduit does");
        // a style that cannot exist at this vent is refused, and nothing changes
        double flux = c.manual.fluxM3PerS;
        assertInstanceOf(StyleSolver.Infeasible.class,
                p.requestStyle("main", EruptionClassifier.Style.VULCANIAN, EruptionClassifier.Cause.PHREATOMAGMATIC, Double.NaN));
        assertEquals(flux, c.manual.fluxM3PerS);
        assertInstanceOf(StyleSolver.Infeasible.class, p.requestStyle("side", EruptionClassifier.Style.HAWAIIAN, null, Double.NaN), "no manual eruption there");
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
        double held = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL).manual.overpressurePa();
        List<String> closed = p.mode(ControlMode.MANUAL);
        assertEquals(ControlMode.MANUAL, p.mode());
        assertTrue(closed.isEmpty(), "a user's conduit is the user's: " + closed);
        rig.run(100, 1);
        assertEquals(stored, p.source().storedM3, 1e-6, "a held source takes nothing in and loses nothing");
        // back to dynamics: physics runs every eruption, so the manual one ends; the source keeps the pressure it was held at
        assertEquals(List.of("main"), p.mode(ControlMode.DYNAMICS));
        assertEquals(held, p.source().overpressurePa(), 1e-9 * Math.abs(held));
        stored = p.source().storedM3;
        // a disabled volcano does not step at all
        p.enabled = false;
        double age = p.ageS;
        rig.run(100, 1);
        assertEquals(age, p.ageS);
        assertEquals(stored, p.source().storedM3, 1e-6);
        // a manual eruption runs only in manual mode: going to guided ends it too
        p.enabled = true;
        p.mode(ControlMode.MANUAL);
        p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertEquals(List.of("main"), p.mode(ControlMode.GUIDED));
        assertFalse(p.source().held());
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

    /** A sprint that is not asked to run through stops at the first eruption; one that is records them and places nothing. */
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
        assertEquals(List.of("conduit main", String.format(java.util.Locale.ROOT, "manual main on the deep source at %.3g MPa, %.3g m3/s in and out, until stop",
                c.manual.overpressurePa() / 1e6, c.manual.fluxNowM3PerS())), manual.plumbing.holds());
        manual.plumbing.clearHolds();
        assertTrue(manual.plumbing.source().held(), "a manual eruption keeps its hold until stop");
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
        p.sprint(40, true, true);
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
