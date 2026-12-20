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

/**
 * What a user does to a volcano: the two modes, a conduit opened by hand, a style asked for, holds,
 * the clock. Sprints are in {@link PlumbingSprintControlTest}.
 */
class PlumbingControlTest {
    static PlumbingRig rig() {
        return new PlumbingRig().crust(-1500).observe(40);
    }

    static double erupted(Plumbing p) {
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

    /**
     * Under a budget of time, the parts of a conduit's step around its sub-steps (its surroundings, the
     * solve of a manual eruption's pressure, its products) wait for the next call once the budget is
     * spent. A step cut after each part ends where a whole one does.
     */
    @Test
    void aConduitStepCutAfterEachPartEndsWhereAWholeOneDoes() {
        // a whole step; one whose sub-steps are cut by a spent budget of units; one cut by a spent budget of time
        PlumbingRig[] rigs = {rig(), rig(), rig()};
        ConduitState[] conduits = new ConduitState[3];
        int[] calls = new int[3];
        for (int k = 0; k < 3; k++) {
            Plumbing p = rigs[k].plumbing;
            p.manualFluxM3PerS = 30;
            conduits[k] = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
            rigs[k].run(60, 1);
            assertTrue(conduits[k].system.erupting);
            // the pressure is solved again in the step that follows
            conduits[k].manual.fluxM3PerS = 40;
            conduits[k].manual.solvedFor = null;
            java.util.function.Supplier<me.alex4386.typhon.core.job.StepBudget> budget = switch (k) {
                case 0 -> me.alex4386.typhon.core.job.StepBudget::unlimited;
                case 1 -> () -> me.alex4386.typhon.core.job.StepBudget.ofUnits(0);
                default -> () -> new me.alex4386.typhon.core.job.StepBudget(0);
            };
            p.step(1, budget.get());
            calls[k] = 1;
            while (!p.finishStep(budget.get())) assertTrue(++calls[k] < 10_000, "the step ends");
        }
        assertEquals(1, calls[0]);
        // the units count the sub-steps only; the clock cuts the other parts too, and the solve of the pressure drain by drain
        assertTrue(calls[2] - calls[1] > 60, "parts cut by the clock: " + (calls[2] - calls[1]));
        for (int k = 1; k < 3; k++) {
            assertEquals(conduits[0].manual.overpressurePa(), conduits[k].manual.overpressurePa());
            assertEquals(conduits[0].manual.fluxNowM3PerS(), conduits[k].manual.fluxNowM3PerS());
            assertEquals(erupted(rigs[0].plumbing), erupted(rigs[k].plumbing));
            assertEquals(conduits[0].lastOutput.massRateKgPerS, conduits[k].lastOutput.massRateKgPerS);
            assertEquals(conduits[0].quietS, conduits[k].quietS);
            assertEquals(rigs[0].plumbing.source().storedM3, rigs[k].plumbing.source().storedM3);
        }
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

    /**
     * manual.hold supply on the deep source: the asked flux comes in from below and the source is not held. A source
     * under the pressure that lifts its column to the vent erupts nothing at first: its magma stands under the vent, as
     * deep as the head it lacks. The supply fills it until the column reaches the vent, in the time V β ΔP / S; then the
     * flow relaxes to the supply, at the pressure a pressure hold would have held it at.
     */
    @Test
    void aSupplyHoldFillsTheSourceFromBelowAndItsMagmaLevelFollows() {
        PlumbingRig rig = new PlumbingRig().step(-2800).observe(40);
        Plumbing p = rig.plumbing;
        rig.settings.set(Settings.PLUMBING_SOURCE_VOLUME, 1e7);
        rig.settings.set(Settings.MANUAL_HOLD, Settings.MANUAL_HOLD.choiceIndex("supply"));
        double supply = 5;
        p.manualFluxM3PerS = supply;
        ConduitState c = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertNotNull(c);
        assertTrue(c.manual.holdsSupply());
        assertEquals(supply, c.manual.supplyM3PerS());
        assertFalse(p.source().held(), "the source is not held");
        assertTrue(p.holds().contains(String.format(java.util.Locale.ROOT, "manual main on the deep source, %.3g m3/s in from below, until stop", supply)),
                p.holds().toString());

        // the magma is denser than the sediment over it: at its own pressure the source cannot lift the column to the vent
        Magma m = p.source().magma();
        double g = Magma.GRAVITY, start = p.source().overpressurePa();
        double floor = (m.density() - c.crustDensityKgPerM3) * g * c.lengthM;
        assertTrue(start < floor && floor > 1e6, start + " Pa against " + floor + " Pa to reach the vent");
        me.alex4386.typhon.core.physics.ConduitInput in = new me.alex4386.typhon.core.physics.ConduitInput(c.lengthM, c.radiusM, c.crustDensityKgPerM3, rig.config);
        double level = me.alex4386.typhon.core.physics.Conduit.pressure(in, m, start, me.alex4386.typhon.core.physics.VentEnvironment.DRY).levelM();
        assertEquals((floor - start) / (m.density() * g), level, 0.02 * level, "the magma stands under the vent by the head it lacks");

        // the supply lifts it: the eruption starts once V β ΔP has come in from below
        double fillS = (floor - start) * p.source().capacityM3PerPa() / supply, firstInS = Double.NaN, startedS = Double.NaN;
        double manualBefore = p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME);
        for (int i = 0; i < 2000 && startedS != startedS; i++) {
            rig.tick(60);
            // the first steps read the stress field; the supply comes in from the first step the plumbing runs
            if (firstInS != firstInS && p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME) > manualBefore) firstInS = rig.clockS - 60;
            if (c.system.erupting) startedS = rig.clockS;
            else {
                // while it does not erupt its magma stands under the vent, and rises towards it (the step the column reaches the vent, it flows from the next)
                double now = me.alex4386.typhon.core.physics.Conduit.pressure(in, m, p.source().overpressurePa(), me.alex4386.typhon.core.physics.VentEnvironment.DRY).levelM();
                assertTrue(now <= level, now + " m under the vent after " + level + " m");
                assertTrue(now > 0 || p.source().overpressurePa() >= floor);
                level = now;
            }
        }
        // to a step: the column reaches the vent within one, the conduit flows from the next, and is seen flowing at its end
        assertEquals(fillS, startedS - firstInS, 0.01 * fillS + 120, "it erupts once the supply has lifted the column to the vent");
        assertEquals(0, rig.volumeGap(), 1e-6 * supply * fillS);

        // then the flow relaxes to the supply, at the pressure a pressure hold would have held the source at
        double windowBefore = p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME), eruptedBefore = erupted(p);
        for (int i = 0; i < 1000; i++) {
            rig.tick(60);
            assertTrue(c.system.erupting, "held open, it does not stop by itself");
        }
        assertEquals(supply, c.lastOutput.drainM3PerS, 1e-6 * supply, "the flow has relaxed to the supply");
        assertEquals(c.manual.overpressurePa(), p.source().overpressurePa(), 1e-6 * c.manual.overpressurePa(), "at the pressure a pressure hold holds");
        double came = p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME) - windowBefore;
        assertEquals(supply * 1000 * 60, came, 1e-9 * came, "the supply came in, booked as manual");
        assertEquals(came, erupted(p) - eruptedBefore, 1e-6 * came, "and as much erupted");
        assertEquals(0, p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), "the site supplies nothing in manual mode");
        assertEquals(0, rig.volumeGap(), 1e-6 * came);

        // stop: nothing more comes in or erupts
        p.close("main");
        double total = erupted(p), books = p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME);
        rig.run(20, 60);
        assertEquals(total, erupted(p));
        assertEquals(books, p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME));
        assertEquals(0, rig.volumeGap(), 1e-6 * came);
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

    /**
     * manual.hold is live, and the pressure hold is the default. Switched to supply, the reservoir is let go at the
     * pressure it was held at and the asked flux comes in from below as the site's magma: its pressure and the flow then
     * follow physics (this young sill's own changes drive it more than the supply does), and the books close. The mode is
     * saved with the eruption. Switched back, the reservoir is held again at the pressure that gives the flux.
     */
    @Test
    void theManualHoldFollowsItsSettingOnAReservoir() throws IOException {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        Reservoir r = reservoir(rig, WET);
        p.manualFluxM3PerS = 5;
        ConduitState c = p.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertFalse(c.manual.holdsSupply(), "the pressure hold is the default");
        double held = c.manual.overpressurePa();
        assertEquals(held, r.holdPressurePa);
        rig.run(10, 60);

        rig.settings.set(Settings.MANUAL_HOLD, Settings.MANUAL_HOLD.choiceIndex("supply"));
        double inBefore = p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME), eruptedBefore = erupted(p);
        rig.tick(60);
        int supplied = p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME) > inBefore ? 1 : 0;
        assertTrue(c.manual.holdsSupply());
        assertTrue(Double.isNaN(r.holdPressurePa), "the reservoir is let go");
        assertTrue(p.holds().contains(String.format(java.util.Locale.ROOT, "manual main on reservoir #%d, %.3g m3/s in from below, until stop", r.id, 5.0)),
                p.holds().toString());
        for (int i = 0; i < 19; i++) {
            double was = p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME);
            rig.tick(60);
            // a step the live model waits in (the cells being frozen or handed over) steps no conduit, and takes no supply
            double in = p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME) - was;
            if (in > 0) supplied++;
            assertTrue(in == 0 || Math.abs(in - 5 * 60) < 1e-6, in + " m³ in a step of 60 s");
        }
        double came = p.budget().get(MagmaBudget.MANUAL_IN, MagmaBudget.VOLUME) - inBefore;
        assertTrue(supplied > 10, supplied + " steps of 20 took the supply");
        assertEquals(5 * 60 * supplied, came, 1e-9 * came, "the supply came in, booked as manual");
        assertTrue(Double.isNaN(r.holdPressurePa) && erupted(p) > eruptedBefore, "it erupts on the reservoir's own pressure");
        assertEquals(0, rig.volumeGap(), 1e-5 * 1.5e7, "what came in and erupted is in the books");

        String saved = p.toJson().toString();
        p.load(JsonParser.parseString(saved).getAsJsonObject());
        assertEquals(saved, p.toJson().toString(), "loading what was saved changes nothing");
        c = p.conduit("main");
        assertTrue(c.manual.holdsSupply(), "the mode is saved with the eruption");
        r = rig.world.reservoir(r.id);
        assertTrue(Double.isNaN(r.holdPressurePa));

        rig.settings.set(Settings.MANUAL_HOLD, Settings.MANUAL_HOLD.choiceIndex("pressure"));
        rig.tick(60);
        assertFalse(c.manual.holdsSupply());
        assertEquals(c.manual.overpressurePa(), r.holdPressurePa, "held again at the pressure that gives the flux");
        rig.run(10, 60);
        assertEquals(5, c.lastOutput.drainM3PerS, 1e-6);
        assertEquals(0, rig.volumeGap(), 1e-5 * 1.5e7);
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

    /** Afterslip and creep relax by the clock the bodies grow by: the volcano's age, not the world's clock. */
    @Test
    void theStressFieldRelaxesOnTheVolcanosClock() {
        PlumbingRig fast = rig().dynamics(0.5, 1e9);
        fast.settings.set(Settings.SPEED_PLUMBING, 50.0);
        fast.run(200, 2);
        assertEquals(50 * 398, fast.plumbing.ageS, 1e-6);
        assertEquals(fast.plumbing.ageS, fast.plumbing.stressClockS(), 1e-6);
    }

    /** A sprint that is not asked to run through stops at the first eruption; one that is records them and places nothing. */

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
