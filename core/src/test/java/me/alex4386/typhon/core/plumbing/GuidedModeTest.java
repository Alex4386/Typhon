package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.MagmaSystem;
import me.alex4386.typhon.core.physics.StyleSolver;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.settings.Durations;
import me.alex4386.typhon.core.settings.Settings;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/**
 * The guided mode: the site is supplied but no body erupts by itself; a user starts an eruption by
 * naming a style, the solver sizes it, and physics ends it. The time asked counts while the vent shows the style (owner decision 11:
 * a Hawaiian's is its fountain's).
 */
class GuidedModeTest {
    private static PlumbingRig rig() {
        return new PlumbingRig().crust(-1500).observe(40);
    }

    private static double erupted(Plumbing p) {
        return p.budget().get(MagmaBudget.ERUPTED, MagmaBudget.VOLUME);
    }

    /**
     * Runs until the vent's eruption ended or {@code limitS} passed; returns how long the vent showed {@code style} (s): the
     * eruption's time at the last step its vent did.
     */
    private static double runShowing(PlumbingRig rig, String vent, Style style, double dtS, double limitS) {
        Plumbing p = rig.plumbing;
        double t = 0, erupting = 0, showing = 0;
        while (t < limitS) {
            rig.tick(dtS);
            t += dtS;
            ConduitState now = p.conduit(vent);
            if (now != null && now.system.erupting) {
                erupting = now.system.eruptionElapsedS;
                if (EruptionClassifier.style(now.lastOutput) == style) showing = erupting;
            }
            if (now == null || !now.system.erupting && erupting > 0) break;
        }
        return showing;
    }

    @Test
    void aGuidedVolcanoIsSuppliedButNeverErruptsByItself() {
        PlumbingRig rig = rig().dynamics(3, 1e9);
        Plumbing p = rig.plumbing;
        p.mode(ControlMode.GUIDED);
        assertTrue(p.siteSupplyM3PerS() > 0, "the site is supplied in guided mode");
        assertTrue(p.dikesHeld(), "no dike leaves a body by itself");
        rig.sprint(3);
        assertTrue(p.source().overpressurePa() >= p.sourceLimitPa(), "the source fills to its limit");
        assertTrue(p.sourceBlocked(), "and the back-pressure stops the supply");
        assertTrue(p.dikes().isEmpty() && p.conduits().isEmpty(), "nothing leaves it, nothing erupts");
        assertEquals(0, rig.volumeGap(), 1e-6 * p.source().storedM3, "the books close");
        // the same volcano in dynamics mode ruptures at once
        p.mode(ControlMode.DYNAMICS);
        rig.settings.set(Settings.SPEED_PLUMBING, 1000.0);
        rig.run(5, 1);
        assertFalse(p.dikes().isEmpty(), "dynamics: physics decides, and the source sends a dike");
    }

    @Tag("long")
    @Test
    void aDikeThatWasRisingStallsUnderTheSurfaceOnceTheModeIsGuided() {
        PlumbingRig rig = new PlumbingRig().uniform(me.alex4386.typhon.core.platform.BlockKind.DENSE_ROCK).observe(40).dynamics(3, 1e10);
        Plumbing p = rig.plumbing;
        rig.settings.set(Settings.SPEED_PLUMBING, 1000.0);
        for (int i = 0; i < 200_000 && p.dikes().isEmpty(); i++) rig.tick(1);
        assertFalse(p.dikes().isEmpty(), "a dike left the source");
        p.mode(ControlMode.GUIDED);
        for (int i = 0; i < 20_000; i++) rig.tick(1);
        assertTrue(p.conduits().isEmpty(), "no conduit opens unless a user asks");
        for (Dike d : p.dikes()) assertNotEquals(Dike.State.ERUPTING, d.state);
    }

    @Test
    void aStartWithAStyleEndsByPhysicsAfterAboutTheTimeAskedFor() {
        for (double hours : new double[] {2, 12}) {
            PlumbingRig rig = rig();
            Plumbing p = rig.plumbing;
            p.mode(ControlMode.GUIDED);
            Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.HAWAIIAN, null, Double.NaN, hours * 3600,
                    Plumbing.defaultSupply());
            assertNotNull(start.conduit(), "Hawaiian is feasible here: " + start.solution());
            assertInstanceOf(GuidedFeed.class, start.conduit().feed);
            double fountain = runShowing(rig, "main", Style.HAWAIIAN, 30, 10 * hours * 3600);
            assertEquals(hours * 3600, fountain, 0.15 * hours * 3600, "physics ends its fountain after about " + hours + " h, not at a timer");
            assertTrue(erupted(p) > 0);
            // what the solved feed erupted was imposed: it entered the books as held and left them as erupted
            assertEquals(erupted(p), p.budget().get(MagmaBudget.HELD_IN, MagmaBudget.VOLUME), 1e-9 * erupted(p));
            assertEquals(0, rig.volumeGap(), 1e-6 * erupted(p));
            double total = erupted(p);
            rig.run(1440, 60);
            assertEquals(total, erupted(p), "spent, it does not start again by itself (its conduit freezes shut over years)");
        }
    }

    @Test
    void theTypicalDurationIsUsedWhenNoneIsGiven() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        p.mode(ControlMode.GUIDED);
        Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.STROMBOLIAN, null, Double.NaN, Double.NaN,
                Plumbing.defaultSupply());
        assertNotNull(start.conduit(), String.valueOf(start.solution()));
        assertEquals(StyleSolver.typicalDurationS(Style.STROMBOLIAN), start.conduit().guidedTargetS);
        assertEquals(StyleSolver.typicalDurationS(Style.STROMBOLIAN), start.durationS(), 1e-6 * start.durationS());
    }

    @Test
    void anIndefiniteEruptionIsASteadyStateUntilStopped() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        p.mode(ControlMode.GUIDED);
        Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.HAWAIIAN, null, Double.NaN,
                Double.POSITIVE_INFINITY, Plumbing.defaultSupply());
        assertNotNull(start.conduit());
        assertFalse(start.repeats(), "Hawaiian has a steady state");
        assertTrue(start.rechargeM3PerS() > 0 && Double.isInfinite(start.durationS()));
        GuidedFeed feed = (GuidedFeed) start.conduit().feed;
        ConduitState c = start.conduit();
        rig.run(10, 60);
        double pressure = feed.overpressurePa, radius = c.radiusM;
        // The recharge is fixed at the start's flow, but the conduit's radius follows its wall heat balance (Bruce & Huppert
        // 1989): it narrows while the cold wall takes heat, then widens once the flow out-supplies it. The body's pressure
        // follows, dP/dt = (q - Q(P, r)) / C, with the lag of its elastic capacity: it rises while the conduit is narrow and
        // falls back as it widens. So the check is a bound over the whole run, not the start against the end.
        double lo = pressure, hi = pressure, rLo = radius, rHi = radius;
        for (int i = 0; i < 200; i++) {
            rig.run(10, 60);
            lo = Math.min(lo, feed.overpressurePa);
            hi = Math.max(hi, feed.overpressurePa);
            rLo = Math.min(rLo, c.radiusM);
            rHi = Math.max(rHi, c.radiusM);
        }
        System.out.printf("indefinite: P %.4e, over the run %.4e..%.4e; r %.4f, over the run %.4f..%.4f m%n", pressure, lo, hi, radius,
                rLo, rHi);
        assertTrue(c.system.erupting, "it still erupts after 33 hours");
        assertTrue(rLo < radius && rHi > radius, "the radius followed its heat balance both ways");
        // test tolerance (chosen): a tenth of the start; the run's widest swing was 7 % (2026-12-16)
        assertTrue(lo > 0.9 * pressure && hi < 1.1 * pressure, "the recharge holds it within a tenth of where it started");
        assertTrue(p.holds().stream().anyMatch(h -> h.startsWith("duration main hawaiian indefinite")), p.holds().toString());
        p.close("main");
        assertNull(p.conduit("main"), "stop ends it");
        assertEquals(0, rig.volumeGap(), 1e-6 * erupted(p));
    }

    /**
     * Groundwater floods a guided Plinian column, and its inflow then drifts a little every step, as an aquifer the
     * conduit draws down does. The style re-solved on a worker for the inflow at its start still holds for the inflow
     * when it is done: it takes effect, and the column is Plinian again.
     */
    @Test
    void aSlowlyDriftingInflowStillLetsTheGuidedStyleHold() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        p.mode(ControlMode.GUIDED);
        Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.PLINIAN, null, Double.NaN, 3600,
                Plumbing.defaultSupply());
        assertNotNull(start.conduit(), String.valueOf(start.solution()));
        ConduitState c = start.conduit();
        GuidedFeed feed = (GuidedFeed) c.feed;
        // enough water to drown the solved column (past the range its start keeps Plinian over), rising by 1e-4 of it a second
        double flood = 1.2 * c.holds.maxAquiferKgPerS();
        assertTrue(Double.isFinite(flood) && flood > 0, String.valueOf(c.holds));
        assertTrue(Style.PLINIAN != style(p, c, feed, new VentEnvironment(0, flood)), "the flood drowns the column as it was solved");
        double[] clock = {0};
        p.aquiferForTests = conduit -> flood * (1 + 1e-4 * clock[0]);
        int solves = 0;
        Magma before = feed.magma;
        for (int i = 0; i < 20 && feed.magma == before; i++) {
            rig.tick(1);
            clock[0] += 1;
            if (c.resolving != null) {
                solves++;
                c.resolving.join(); // done by the next step, when the inflow has moved on
            }
        }
        assertNotSame(before, feed.magma, "the re-solve took effect after " + solves + " solves");
        VentEnvironment now = p.environment(c, rig.domain);
        assertTrue(now.aquiferInflowKgPerS() != c.resolvingFor.aquiferInflowKgPerS(), "the inflow it met had drifted");
        assertTrue(c.holds.covers(now), c.holds + " for " + now);
        assertEquals(Style.PLINIAN, style(p, c, feed, now), "Plinian again");
        assertEquals(1, solves, "solved once, not over and over");
    }

    private static Style style(Plumbing p, ConduitState c, GuidedFeed feed, VentEnvironment env) {
        return me.alex4386.typhon.core.physics.EruptionClassifier.style(Conduit.solve(
                new ConduitInput(c.lengthM, c.radiusM, c.crustDensityKgPerM3, p.conduitConfig()), feed.magma, feed.overpressurePa, env));
    }

    @Test
    void anIndefiniteTransientStyleRepeats() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        p.mode(ControlMode.GUIDED);
        // a small Vulcanian (400 kg/s, below the observed range the solver aims at without one): at the range's
        // 1e5 kg/s the solved conduit here is buoyant enough that the held recharge keeps it flowing once its wall
        // narrows it (an open question in docs/ai/s8-design.md, step 7)
        Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.VULCANIAN, null, 400,
                Double.POSITIVE_INFINITY, new Magma(64, 950, 3, 0.1, 0.05, 0.3));
        assertNotNull(start.conduit(), "Vulcanian is feasible from this dacite: " + start.solution());
        assertTrue(start.repeats() && start.intervalS() > 0);
        int eruptions = 0;
        boolean was = false;
        double interval = start.intervalS(), dt = Math.max(1, interval / 2000);
        for (double t = 0; t < 4 * (interval + start.durationS()); t += dt) {
            rig.tick(dt);
            ConduitState c = p.conduit("main");
            assertNotNull(c, "a repeating conduit stays while it is quiet");
            if (c.system.erupting && !was) eruptions++;
            was = c.system.erupting;
        }
        assertTrue(eruptions >= 2, "it erupted again when the recharge broke the plug: " + eruptions);
    }

    /**
     * Under a dome standing over the vent (products P16d) the conduit's exit carries its weight: a lava-dome and a Pelean request
     * are still served there, the solver supplying the extra head.
     */
    @Test
    void aDomeOverTheVentStillLetsDomeStylesBeServed() {
        for (Style style : new Style[] {Style.LAVA_DOME, Style.PELEAN}) {
            PlumbingRig rig = rig();
            Plumbing p = rig.plumbing;
            p.mode(ControlMode.GUIDED);
            rig.world.standingLava(PlumbingDomeLoadTest.dome(60));
            Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, style, null, Double.NaN, 6 * 3600,
                    Plumbing.defaultSupply());
            assertNotNull(start.conduit(), style + " is feasible under a 60 m dome: " + start.solution());
            ConduitState c = start.conduit();
            VentEnvironment env = p.environment(c, rig.domain);
            assertEquals(60, env.pondDepthM(), 1e-9, "the dome stands over the vent");
            assertEquals(style, style(p, c, (GuidedFeed) c.feed, env), "the solved feed shows " + style + " under the dome");
            // it starts on the step after the request
            for (int i = 0; i < 3; i++) rig.tick(60);
            assertTrue(p.conduit("main").system.erupting);
            assertEquals(style, EruptionClassifier.style(p.conduit("main").lastOutput), "and the vent shows it");
        }
    }

    @Test
    void extendCountsFromNow() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        p.mode(ControlMode.GUIDED);
        p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.HAWAIIAN, null, Double.NaN, 24 * 3600, Plumbing.defaultSupply());
        rig.run(60, 60); // an hour
        Plumbing.Extension e = p.extend("main", 2 * 3600);
        assertTrue(e.ok());
        double fountain = runShowing(rig, "main", Style.HAWAIIAN, 30, 48 * 3600);
        assertEquals(3 * 3600, fountain, 0.2 * 3 * 3600, "an hour of fountain, then about two from the extend");
        assertFalse(p.extend("nowhere", 3600).ok(), "no guided eruption there");
    }

    @Test
    void aGuidedFeedSurvivesSavingAndLoading() throws IOException {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        p.mode(ControlMode.GUIDED);
        p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.HAWAIIAN, null, Double.NaN, 5 * 3600, Plumbing.defaultSupply());
        rig.run(20, 60);
        String saved = p.toJson().toString();
        p.load(JsonParser.parseString(saved).getAsJsonObject());
        assertEquals(saved, p.toJson().toString(), "loading what was saved changes nothing");
        ConduitState c = p.conduit("main");
        assertEquals(Style.HAWAIIAN, c.guidedStyle);
        assertInstanceOf(GuidedFeed.class, c.feed);
    }

    /**
     * The time asked for a Hawaiian is its fountain's (owner decision 11): the decline built for the style finds where the vent
     * stops showing it, above where the decline ends, and the capacity sized for the style's time gives that time down to there.
     */
    @Test
    void theTimeAskedCountsWhileTheVentShowsTheStyle() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        p.mode(ControlMode.GUIDED);
        Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.HAWAIIAN, null, Double.NaN, 2 * 3600,
                Plumbing.defaultSupply());
        assertInstanceOf(StyleSolver.StyleSolution.class, start.solution());
        StyleSolver.StyleSolution s = (StyleSolver.StyleSolution) start.solution();
        ConduitState c = start.conduit();
        ConduitInput in = new ConduitInput(c.lengthM, s.radiusM(), c.crustDensityKgPerM3, p.conduitConfig());
        Decline d = new Decline(in, s.magma(), VentEnvironment.DRY, s.overpressurePa(), 2 * 3600, Style.HAWAIIAN);
        assertTrue(d.styleEndPa() < d.startPa() && d.styleEndPa() > d.lowestPa(), "the fountain ends inside the decline: " + d.styleEndPa());
        assertEquals(Style.HAWAIIAN, EruptionClassifier.style(Conduit.solve(in, s.magma(), d.styleEndPa(), VentEnvironment.DRY)));
        assertNotEquals(Style.HAWAIIAN, EruptionClassifier.style(Conduit.solve(in, s.magma(), d.styleEndPa() - 1e-3 * (d.startPa() - d.styleEndPa()),
                VentEnvironment.DRY)), "below its end the vent is no longer Hawaiian");
        double capacity = d.capacityForStyle(2 * 3600, 0, 0);
        assertEquals(2 * 3600, d.styleDurationS(capacity, 0, 0), 1e-6 * 2 * 3600);
        assertTrue(d.durationS(capacity, 0, 0) > d.styleDurationS(capacity, 0, 0), "the vent wanes on after its fountain");
        // without a style the two are the same
        Decline whole = new Decline(in, s.magma(), VentEnvironment.DRY, s.overpressurePa(), 2 * 3600);
        assertTrue(Double.isNaN(whole.styleEndPa()));
        assertEquals(whole.durationS(capacity, 0, 0), whole.styleDurationS(capacity, 0, 0));
    }

    /** The decline integral against the closed form of a conduit whose flux is linear in pressure. */
    @Test
    void theDeclineTimeIsTheIntegralTheIntegratorRuns() {
        ConduitInput in = new ConduitInput(3000, 8, 2700, new ConduitConfig());
        Magma basalt = Plumbing.defaultSupply();
        Decline d = new Decline(in, basalt, VentEnvironment.DRY, 2e7);
        double capacity = d.capacityFor(6 * 3600, 0);
        assertEquals(6 * 3600, d.durationS(capacity, 0), 1e-9 * 6 * 3600);
        // the integrator itself, on an elastic feed of that capacity
        ElasticFeed feed = new ElasticFeed(basalt, capacity / 1e-10, 1e-10, 2700 * 9.81 * 3000);
        feed.overpressurePa = 2e7;
        feed.open = true;
        feed.conduitLengthM = 3000;
        feed.conduitRadiusM = 8;
        feed.crustDensityKgPerM3 = 2700;
        MagmaSystem system = new MagmaSystem(new ConduitConfig());
        double t = 0;
        for (; t < 10 * 6 * 3600; t += 10) {
            MagmaSystem.Step s = system.step(10, feed, VentEnvironment.DRY);
            if (s.ended()) break;
        }
        assertEquals(6 * 3600, system.eruptionElapsedS, 0.05 * 6 * 3600, "the closed-form sizing matches the stepped decline");
        // with a recharge at the end flux it never ends
        assertTrue(Double.isInfinite(d.durationS(capacity, d.endFlowM3PerS())));
        assertTrue(Conduit.solve(in, basalt, d.endPa(), VentEnvironment.DRY).drainM3PerS > 0);
    }

    /**
     * The capacity for a time left, under a crust, searched a walk of the decline at a time as a guided eruption's re-plan does
     * within the plumbing's budget: the same capacity as the search at once, over many steps.
     */
    @Test
    void theCapacitySearchSpreadOverStepsGivesTheSameCapacity() {
        ConduitInput in = new ConduitInput(3000, 8, 2700, new ConduitConfig());
        Decline d = new Decline(in, Plumbing.defaultSupply(), VentEnvironment.DRY, 2e7);
        double crust = 3600;
        double once = d.capacityFor(6 * 3600, 0, crust);
        Decline.CapacitySearch search = d.capacitySearch(6 * 3600, 0, crust);
        int steps = 1;
        while (!search.step(() -> true)) steps++;
        System.out.printf("capacity %.6g m3/Pa in %d steps%n", search.capacity(), steps);
        assertTrue(once > 0);
        assertEquals(once, search.capacity(), "the same numbers");
        assertTrue(steps > 10, "one walk a step: " + steps);
    }

    @Test
    void durationsAreParsedOnThePhysicalClock() {
        assertEquals(5400, Durations.parse("90m", 3.6));
        assertEquals(6 * 3600, Durations.parse("6h", 3.6));
        assertEquals(3 * 86400, Durations.parse("3d", 3.6));
        assertEquals(2 * Durations.YEAR_S, Durations.parse("2y", 3.6));
        assertEquals(12000 * 3.6, Durations.parse("12000t", 3.6), 1e-9, "ticks at the time scale");
        assertEquals(86400, Durations.parse("24000t", 3.6), 1e-9, "one game day is one physical day at 3.6 s per tick");
        for (String bad : new String[] {"", "h", "-3h", "3x", "0d", "abc"}) assertTrue(Double.isNaN(Durations.parse(bad, 3.6)), bad);
        assertEquals("6.0 h (0.25 game days, 6000 ticks)", Durations.describe(6 * 3600, 3.6));
    }

    /** {@code guided.water magma}: a guided start keeps the water of the magma it is given and chooses the rest; {@code free} chooses it. */
    @Test
    void aGuidedStartKeepsTheMagmasWaterWhenTheSettingSaysSo() {
        Magma given = new Magma(50, 1180, 0.3, 0.1, 0.1, 0);
        PlumbingRig rig = rig();
        rig.settings.set(Settings.GUIDED_WATER, Settings.GUIDED_WATER.choiceIndex("magma"));
        Plumbing p = rig.plumbing;
        p.mode(ControlMode.GUIDED);
        Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.HAWAIIAN, null, Double.NaN, 3600, given, false);
        StyleSolver.StyleSolution kept = assertInstanceOf(StyleSolver.StyleSolution.class, start.solution());
        assertEquals(given.waterWt(), kept.magma().waterWt(), 1e-12, kept.notes());
        // the default lets the solver choose it, as it chooses the silica and the crystals
        assertEquals(Settings.GUIDED_WATER.choiceIndex("free"), rig().settings.get(Settings.GUIDED_WATER));
    }
}
