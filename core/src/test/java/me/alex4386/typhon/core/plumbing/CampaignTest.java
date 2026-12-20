package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

/**
 * Campaigns: a goal and a plan of phases at a vent, each phase run by physics. The rig has no
 * world, so the test's host stands for what the volcano reads of it (the summit, the lava).
 */
class CampaignTest {
    private static final double HOUR = 3600;

    /** The rig's vent, opened as the volcano would open it; the ground the test sets. */
    static final class RigHost implements Campaign.Host {
        final PlumbingRig rig;
        double summitY = PlumbingRig.VENT_Y;
        double lavaM;
        /** Reads of the world the campaign made: it reads on events, not on every step. */
        int summitReads, lavaReads;

        RigHost(PlumbingRig rig) {
            this.rig = rig;
        }

        @Override
        public Plumbing.GuidedPlan planGuided(String vent, Style style, double intensityKgPerS, double durationS) {
            return rig.plumbing.planGuided(vent, 0, PlumbingRig.VENT_Y, 0, style, null, intensityKgPerS, durationS, Plumbing.defaultSupply());
        }

        @Override
        public Plumbing.GuidedStart applyGuided(String vent, Plumbing.GuidedPlan plan, Plumbing.GuidedSolve solved) {
            return rig.plumbing.applyGuided(plan, solved);
        }

        @Override
        public ConduitState openManual(String vent, double fluxM3PerS) {
            rig.plumbing.manualFluxM3PerS = fluxM3PerS == fluxM3PerS ? fluxM3PerS : 0;
            return rig.plumbing.open(vent, 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        }

        @Override
        public String whyNotOpen(String vent) {
            return rig.plumbing.whyNotOpen(vent, 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        }

        @Override
        public int[] ventXZ(String vent) {
            return new int[] {0, 0};
        }

        @Override
        public double summitY(String vent, int radius) {
            summitReads++;
            return summitY;
        }

        @Override
        public double lavaLengthM(String vent) {
            lavaReads++;
            return lavaM;
        }

        @Override
        public boolean lavaAt(String vent, int x, int z) {
            return false;
        }

        @Override
        public int seaLevel() {
            return 63;
        }
    }

    private static PlumbingRig guided() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        rig.plumbing.mode(ControlMode.GUIDED);
        rig.plumbing.campaignHost = new RigHost(rig);
        return rig;
    }

    private static double erupted(Plumbing p) {
        return p.budget().get(MagmaBudget.ERUPTED, MagmaBudget.VOLUME);
    }

    private static boolean erupting(Plumbing p) {
        ConduitState c = p.conduit("main");
        return c != null && c.system.erupting;
    }

    /** Ticks until the condition holds; fails after {@code limit} ticks. Waits a little wall time for a worker's solve. */
    private static void until(PlumbingRig rig, double dtS, int limit, java.util.function.BooleanSupplier done, String what) {
        for (int i = 0; i < limit; i++) {
            if (done.getAsBoolean()) return;
            Campaign c = rig.plumbing.campaign();
            if (c != null && c.solving()) {
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            rig.tick(dtS);
        }
        fail("not within " + limit + " ticks: " + what + "; campaign " + (rig.plumbing.campaign() == null ? "none" : rig.plumbing.campaign().note()));
    }

    @Test
    void aOnePhaseCampaignStopsAtItsHeightByPhysics() {
        PlumbingRig rig = guided();
        Plumbing p = rig.plumbing;
        RigHost host = (RigHost) p.campaignHost;
        Campaign c = new Campaign("main", new Campaign.Goal(Campaign.GoalKind.HEIGHT, PlumbingRig.VENT_Y + 3, 0, 0),
                List.of(new Campaign.Phase(Campaign.PhaseKind.GUIDED, Style.HAWAIIAN, Double.NaN, Double.NaN, Double.POSITIVE_INFINITY)));
        p.campaign(c);
        until(rig, 60, 5000, () -> erupting(p), "the eruption opens");
        assertTrue(Double.isInfinite(p.conduit("main").guidedTargetS), "it runs until the goal");
        rig.run(60, 60);
        assertEquals(Campaign.Status.RUNNING, c.status(), "the summit is still low");
        // a deposit near the vent raises the ground to the goal; one far away does not count
        c.topMoved(500, 500, PlumbingRig.VENT_Y + 10, host.ventXZ("main"));
        rig.tick(60);
        assertEquals(Campaign.Status.RUNNING, c.status());
        c.topMoved(3, 4, PlumbingRig.VENT_Y + 3, host.ventXZ("main"));
        rig.tick(60);
        assertEquals(Campaign.Status.DONE, c.status(), c.note());
        ConduitState conduit = p.conduit("main");
        assertNotNull(conduit, "the eruption is not cut off");
        assertTrue(conduit.system.erupting, "it wanes; it does not stop at once");
        assertEquals(0, ((GuidedFeed) conduit.feed).rechargeM3PerS, "its held recharge is taken away");
        until(rig, 120, 20_000, () -> !erupting(p), "the eruption ends by physics");
        assertEquals(1, host.summitReads, "the summit is read once; the deposits near the vent keep it after that");
        assertTrue(erupted(p) > 0);
        assertEquals(0, rig.volumeGap(), 1e-6 * erupted(p), "the books close");
    }

    @Test
    void aTwoEruptionPlanWithAReposeRunsBoth() {
        PlumbingRig rig = guided();
        Plumbing p = rig.plumbing;
        Campaign c = new Campaign("main", Campaign.Goal.NONE, List.of(
                new Campaign.Phase(Campaign.PhaseKind.GUIDED, Style.HAWAIIAN, Double.NaN, Double.NaN, 2 * HOUR),
                new Campaign.Phase(Campaign.PhaseKind.REPOSE, null, Double.NaN, Double.NaN, 6 * HOUR),
                new Campaign.Phase(Campaign.PhaseKind.GUIDED, Style.HAWAIIAN, Double.NaN, Double.NaN, 2 * HOUR)));
        p.campaign(c);
        int starts = 0;
        boolean was = false;
        double firstEnd = Double.NaN, secondStart = Double.NaN;
        for (int i = 0; i < 20_000 && c.status() == Campaign.Status.RUNNING; i++) {
            if (c.solving()) sleep();
            rig.tick(30);
            boolean now = erupting(p);
            if (now && !was) {
                starts++;
                if (starts == 2) secondStart = p.ageS;
            }
            if (!now && was && starts == 1) firstEnd = p.ageS;
            was = now;
        }
        assertEquals(Campaign.Status.DONE, c.status(), c.note());
        assertEquals(2, starts, "both eruptions ran");
        assertTrue(secondStart - firstEnd >= 6 * HOUR - 60, "the repose lasted its 6 h: " + (secondStart - firstEnd) + " s");
        assertTrue(c.note().contains("plan ran to its end"), c.note());
        assertEquals(0, rig.volumeGap(), 1e-6 * erupted(p), "the books close");
    }

    @Test
    void aRetargetEndsTheCampaignWhereTheNewGoalIsReachedAndACancelLeavesTheEruption() {
        PlumbingRig rig = guided();
        Plumbing p = rig.plumbing;
        Campaign c = new Campaign("main", new Campaign.Goal(Campaign.GoalKind.VOLUME, 1e15, 0, 0),
                List.of(new Campaign.Phase(Campaign.PhaseKind.GUIDED, Style.HAWAIIAN, Double.NaN, Double.NaN, Double.POSITIVE_INFINITY)));
        p.campaign(c);
        until(rig, 60, 5000, () -> erupting(p) && c.eruptedM3(p) > 0, "the eruption opens and erupts");
        // a goal already passed: reached at the next step, and the eruption wanes
        c.retarget(p, new Campaign.Goal(Campaign.GoalKind.VOLUME, c.eruptedM3(p) / 2, 0, 0), null);
        rig.tick(60);
        assertEquals(Campaign.Status.DONE, c.status(), c.note());
        assertTrue(Double.isFinite(p.conduit("main").guidedTargetS), "the eruption is told to end");

        PlumbingRig rig2 = guided();
        Plumbing p2 = rig2.plumbing;
        Campaign c2 = new Campaign("main", new Campaign.Goal(Campaign.GoalKind.VOLUME, 1e15, 0, 0),
                List.of(new Campaign.Phase(Campaign.PhaseKind.GUIDED, Style.HAWAIIAN, Double.NaN, Double.NaN, Double.POSITIVE_INFINITY)));
        p2.campaign(c2);
        until(rig2, 60, 5000, () -> erupting(p2), "the eruption opens");
        // a new plan from now: the running eruption is no longer planned and wanes; the repose begins when it is over
        c2.retarget(p2, Campaign.Goal.NONE, List.of(new Campaign.Phase(Campaign.PhaseKind.REPOSE, null, Double.NaN, Double.NaN, HOUR)));
        assertTrue(Double.isFinite(p2.conduit("main").guidedTargetS), "the old plan's eruption wanes");
        assertFalse(c2.opened(), "the repose waits for it");
        c2.cancel(p2);
        assertEquals(Campaign.Status.CANCELLED, c2.status());
        rig2.run(10, 60);
        assertTrue(erupting(p2), "a cancel leaves the eruption to physics");
    }

    @Test
    void aPreviewLeavesTheVolcanoAsItWas() {
        PlumbingRig rig = guided().dynamics(3, 1e9);
        Plumbing p = rig.plumbing;
        p.mode(ControlMode.GUIDED);
        rig.run(5, 60);
        String before = p.toJson().toString();
        CampaignPreview job = new CampaignPreview(p, p.campaignHost, "main", new Campaign.Goal(Campaign.GoalKind.VOLUME, 1e6, 0, 0), List.of(
                new Campaign.Phase(Campaign.PhaseKind.GUIDED, Style.HAWAIIAN, Double.NaN, Double.NaN, 2 * HOUR),
                new Campaign.Phase(Campaign.PhaseKind.REPOSE, null, Double.NaN, Double.NaN, 10 * Plumbing.YEAR_S),
                new Campaign.Phase(Campaign.PhaseKind.GUIDED, Style.STROMBOLIAN, Double.NaN, Double.NaN, Double.NaN)));
        int steps = 0;
        while (!job.step(new StepBudget(2_000_000))) {
            if (!job.ready()) sleep();
            assertTrue(++steps < 200_000, "the preview ends");
        }
        assertTrue(steps > 1, "it ran over several budgeted steps");
        CampaignPreview.Result r = job.result();
        assertTrue(r.volumeM3() > 0, r.lines().toString());
        assertEquals(2 * HOUR + me.alex4386.typhon.core.physics.StyleSolver.typicalDurationS(Style.STROMBOLIAN), r.eruptionS(), 1e-6);
        assertNotNull(r.reached(), "a volume goal is judged");
        assertTrue(r.lines().stream().anyMatch(l -> l.startsWith("Reposes")), r.lines().toString());
        assertEquals(before, p.toJson().toString(), "nothing of the volcano changed");
        assertNull(p.campaign());

        // a shape of the ground is previewed as a volume only
        CampaignPreview shape = new CampaignPreview(p, p.campaignHost, "main", new Campaign.Goal(Campaign.GoalKind.HEIGHT, 90, 0, 0),
                List.of(new Campaign.Phase(Campaign.PhaseKind.GUIDED, Style.HAWAIIAN, Double.NaN, Double.NaN, HOUR)));
        while (!shape.step(StepBudget.unlimited())) sleep();
        assertNull(shape.result().reached());
        assertTrue(shape.result().lines().stream().anyMatch(l -> l.contains("volume only")));
    }

    @Test
    void aSaveMidCampaignResumes() throws IOException {
        PlumbingRig rig = guided();
        Plumbing p = rig.plumbing;
        Campaign c = new Campaign("main", new Campaign.Goal(Campaign.GoalKind.DURATION, 3 * HOUR, 0, 0), List.of(
                new Campaign.Phase(Campaign.PhaseKind.GUIDED, Style.HAWAIIAN, Double.NaN, Double.NaN, 2 * HOUR),
                new Campaign.Phase(Campaign.PhaseKind.REPOSE, null, Double.NaN, Double.NaN, 4 * HOUR),
                new Campaign.Phase(Campaign.PhaseKind.GUIDED, Style.HAWAIIAN, Double.NaN, Double.NaN, Double.POSITIVE_INFINITY)));
        p.campaign(c);
        // saved while its first start is being solved: the load plans and solves it again
        for (int i = 0; i < 5 && !c.solving(); i++) rig.tick(30);
        assertTrue(c.solving(), "the first start is solved on a worker: " + c.note());
        String saved = p.toJson().toString();
        p.load(JsonParser.parseString(saved).getAsJsonObject());
        assertEquals(saved, p.toJson().toString(), "loading what was saved changes nothing");
        Campaign loaded = p.campaign();
        assertNotSame(c, loaded);
        assertFalse(loaded.solving());
        until(rig, 30, 5000, () -> loaded.index() == 1 && loaded.opened(), "the first eruption ran and the repose began");
        // saved in the repose
        saved = p.toJson().toString();
        p.load(JsonParser.parseString(saved).getAsJsonObject());
        Campaign again = p.campaign();
        assertEquals(1, again.index());
        assertTrue(again.opened());
        until(rig, 30, 20_000, () -> again.status() != Campaign.Status.RUNNING, "the campaign ends");
        assertEquals(Campaign.Status.DONE, again.status(), again.note());
        assertEquals(2, again.index(), "it ended in the last phase");
        assertTrue(again.eruptionS(p.conduit("main")) >= 3 * HOUR, "at its goal");
        assertTrue(again.note().startsWith("goal reached"), again.note());
    }

    @Test
    void aShieldGoalReadsTheLavaOnlyWhenTheGroundMoves() {
        PlumbingRig rig = guided();
        Plumbing p = rig.plumbing;
        RigHost host = (RigHost) p.campaignHost;
        Campaign c = new Campaign("main", new Campaign.Goal(Campaign.GoalKind.SHIELD, 500, 0, 0),
                List.of(new Campaign.Phase(Campaign.PhaseKind.GUIDED, Style.HAWAIIAN, Double.NaN, Double.NaN, Double.POSITIVE_INFINITY)));
        p.campaign(c);
        until(rig, 60, 5000, () -> erupting(p), "the eruption opens");
        int reads = host.lavaReads;
        rig.run(200, 60);
        assertEquals(reads, host.lavaReads, "no read of the lava while nothing moved");
        host.lavaM = 600;
        rig.run(5, 60);
        assertEquals(Campaign.Status.RUNNING, c.status(), "the lava is read on an event");
        c.topMoved(80, 0, PlumbingRig.VENT_Y + 1, host.ventXZ("main"));
        rig.tick(60);
        assertEquals(reads + 1, host.lavaReads);
        assertEquals(Campaign.Status.DONE, c.status(), c.note());
    }

    @Test
    void theSamePlanGivesTheSameVolcano() {
        String[] runs = new String[2];
        for (int k = 0; k < 2; k++) {
            PlumbingRig rig = guided();
            Plumbing p = rig.plumbing;
            Campaign c = new Campaign("main", Campaign.Goal.NONE, List.of(
                    new Campaign.Phase(Campaign.PhaseKind.GUIDED, Style.HAWAIIAN, Double.NaN, Double.NaN, HOUR),
                    new Campaign.Phase(Campaign.PhaseKind.REPOSE, null, Double.NaN, Double.NaN, HOUR)));
            p.campaign(c);
            // the solve's wall time decides the tick a start opens in: wait for it, as a slow tick would
            for (int i = 0; i < 4000 && c.status() == Campaign.Status.RUNNING; i++) {
                while (c.solving() && !c.solveDone()) sleep();
                rig.tick(30);
            }
            assertEquals(Campaign.Status.DONE, c.status(), c.note());
            runs[k] = p.toJson().toString();
        }
        assertEquals(runs[0], runs[1]);
    }

    /**
     * A caldera goal counts the volume of the collapse events ({@link PlumbingEvent.CalderaSlip}) added
     * up, as Kīlauea's 2018 caldera came of 62 of them; without a volume, the first event reaches it.
     */
    @Test
    void aCalderaGoalAddsUpTheCollapseEvents() {
        Plumbing p = new PlumbingRig().plumbing;
        List<Campaign.Phase> phases = List.of(new Campaign.Phase(Campaign.PhaseKind.GUIDED, Style.HAWAIIAN, Double.NaN, Double.NaN, 2 * HOUR));
        Campaign volume = new Campaign("main", new Campaign.Goal(Campaign.GoalKind.CALDERA, 2.5e7, 0, 0), phases);
        Campaign any = new Campaign("main", Campaign.Goal.parse("caldera", 3.6), phases);
        assertTrue(!any.reached(p, null), "no event yet");
        for (int i = 0; i < 2; i++) {
            volume.collapsed(1e7);
            any.collapsed(1e7);
        }
        assertTrue(any.reached(p, null), "an event reaches a caldera goal without a volume");
        assertTrue(!volume.reached(p, null), "two events of 1e7 m3 are not 2.5e7 m3");
        volume.collapsed(1e7);
        assertTrue(volume.reached(p, null), "three are");
    }

    @Test
    void goalsAndPhasesParseAndPrint() {
        double tick = 3.6;
        assertEquals(Campaign.GoalKind.HEIGHT, Campaign.Goal.parse("height:120", tick).kind());
        assertEquals(120, Campaign.Goal.parse("height:120", tick).value());
        assertEquals(Campaign.GoalKind.ISLAND, Campaign.Goal.parse("island", tick).kind());
        assertEquals(2 * 86400, Campaign.Goal.parse("duration:2d", tick).value());
        Campaign.Goal reach = Campaign.Goal.parse("reach:10,-20", tick);
        assertEquals(10, reach.x());
        assertEquals(-20, reach.z());
        assertThrows(IllegalArgumentException.class, () -> Campaign.Goal.parse("vei:9", tick));
        assertThrows(IllegalArgumentException.class, () -> Campaign.Goal.parse("tall", tick));
        Campaign.Phase ph = Campaign.Phase.parse("strombolian:5000/6h", tick);
        assertEquals(Style.STROMBOLIAN, ph.style());
        assertEquals(5000, ph.intensityKgPerS());
        assertEquals(6 * HOUR, ph.durationS());
        assertTrue(Double.isInfinite(Campaign.Phase.parse("hawaiian/indefinite", tick).durationS()));
        assertEquals(Campaign.PhaseKind.MANUAL, Campaign.Phase.parse("manual:20", tick).kind());
        assertThrows(IllegalArgumentException.class, () -> Campaign.Phase.parse("repose", tick));
        assertThrows(IllegalArgumentException.class, () -> Campaign.Phase.parse("boom/1h", tick));
        assertEquals(Campaign.Phase.parse("vulcanian/2h", tick), Campaign.Phase.parse(Campaign.Phase.parse("vulcanian/2h", tick).text(), tick));
    }

    private static void sleep() {
        try {
            Thread.sleep(2);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
