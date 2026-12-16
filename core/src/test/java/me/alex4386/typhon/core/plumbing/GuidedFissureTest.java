package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.physics.StyleSolver;
import me.alex4386.typhon.core.products.BombField;
import org.junit.jupiter.api.Test;

/**
 * A fissure vent a user or guided mode opens erupts from segments along its line (products P10b): as many
 * as a dike's fissure of that length, opening as an elliptical crack, with the conductance of the pipe the
 * solver or the user gave. Its spatter builds a rampart along the strike.
 */
class GuidedFissureTest {
    /** 600 m of fissure at 10 m a block: fifteen segments of one 40 m heat cell, as {@code FissureTest}'s dike. */
    static final int LENGTH_BLOCKS = 60, SEGMENTS = 15;
    /** A vent record's angle: along (sin a, cos a) in (x, z). */
    static final double ANGLE = 0.3;

    private static PlumbingRig rig() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        rig.plumbing.ventLine = vent -> Plumbing.Line.of("fissure", LENGTH_BLOCKS, ANGLE);
        return rig;
    }

    /** Σ l w³ (η / η_i) / 12 of the segments, against π r⁴ / 8 of the pipe. */
    private static void assertConductanceOf(ConduitState c, double radiusM) {
        double sum = 0;
        for (Segment s : c.segments()) sum += s.lengthM * s.widthM * s.widthM * s.widthM * s.fluidity / 12;
        double pipe = Math.PI * Math.pow(radiusM, 4) / 8;
        assertEquals(pipe, sum, 1e-9 * pipe, "the segments carry what the pipe would");
        assertEquals(radiusM, c.radiusM, 1e-9 * radiusM);
    }

    /** The segments lie along the vent's line, centred on the vent, the middle one widest, as an elliptical crack opens. */
    private static void assertLaidAlongTheLine(ConduitState c) {
        assertEquals(SEGMENTS, c.segments().size());
        double ax = Math.sin(ANGLE), az = Math.cos(ANGLE), total = 0;
        Segment middle = c.segments().get(SEGMENTS / 2);
        for (int i = 0; i < SEGMENTS; i++) {
            Segment s = c.segments().get(i);
            double dx = s.x - 0.5, dz = s.z - 0.5;
            assertEquals(0, dx * az - dz * ax, 1e-9, "segment " + i + " is on the line");
            double along = (dx * ax + dz * az) * 10, f = along / (LENGTH_BLOCKS * 10 / 2.0);
            assertEquals(middle.widthM * Math.sqrt(1 - f * f), s.widthM, 1e-9 * middle.widthM, "segment " + i + " opens as an ellipse");
            total += s.lengthM;
        }
        assertEquals(LENGTH_BLOCKS * 10, total, 1e-9, "they cover the vent's length");
        assertEquals(Math.PI / 2 - ANGLE, c.strikeRad, 1e-12);
        // the hosts feed lava and launch clots at the segments' columns: all on the vent's line, within its length
        double share = 0;
        for (ConduitState.Source s : c.sources(10)) {
            double dx = s.x() + 0.5 - 0.5, dz = s.z() + 0.5 - 0.5;
            assertTrue(Math.abs(dx * az - dz * ax) <= 1, "column " + s.x() + "," + s.z() + " is on the line");
            assertTrue(Math.abs(dx * ax + dz * az) <= LENGTH_BLOCKS / 2.0 + 1, "column " + s.x() + "," + s.z() + " is within the vent's length");
            share += s.share();
        }
        assertEquals(1, share, 1e-12);
    }

    @Test
    void aGuidedHawaiianStartOnAFissureVentOpensSegmentsOfTheSolvedPipe() {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        p.mode(ControlMode.GUIDED);
        Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.HAWAIIAN, null, Double.NaN, 3600,
                Plumbing.defaultSupply());
        assertNotNull(start.conduit(), "feasible: " + start.solution());
        StyleSolver.StyleSolution solution = assertInstanceOf(StyleSolver.StyleSolution.class, start.solution());
        assertLaidAlongTheLine(start.conduit());
        assertConductanceOf(start.conduit(), solution.radiusM());
        // sized with the magma cooled as the solved flow cools it in the slots: it goes on erupting
        rig.run(30, 60);
        assertTrue(start.conduit().system.erupting, "it erupts");
    }

    @Test
    void aManualStartOnAFissureVentOpensSegmentsOfTheUsersPipe() {
        PlumbingRig rig = rig();
        ConduitState c = rig.plumbing.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertNotNull(c);
        assertLaidAlongTheLine(c);
        assertConductanceOf(c, Plumbing.USER_CONDUIT_RADIUS_M);
    }

    @Test
    void aCraterVentStaysAPipe() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        rig.plumbing.ventLine = vent -> Plumbing.Line.of("crater", 0, 0);
        ConduitState c = rig.plumbing.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertTrue(c.segments().isEmpty());
        assertEquals(Plumbing.USER_CONDUIT_RADIUS_M, c.radiusM);
        // a fissure of one block is a crater too
        assertEquals(null, Plumbing.Line.of("fissure", 1, 0));
    }

    @Test
    void aGuidedFissureSurvivesSavingAndLoading() throws Exception {
        PlumbingRig rig = rig();
        Plumbing p = rig.plumbing;
        p.mode(ControlMode.GUIDED);
        p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.HAWAIIAN, null, Double.NaN, 5 * 3600, Plumbing.defaultSupply());
        rig.run(20, 60);
        String saved = p.toJson().toString();
        p.load(JsonParser.parseString(saved).getAsJsonObject());
        assertEquals(saved, p.toJson().toString(), "loading what was saved changes nothing");
        assertEquals(SEGMENTS, p.conduit("main").segments().size());
    }

    // ---- what the fissure throws ----

    /** A fissure of that many blocks along (0, 1): the strike runs along z, across is x. */
    private static PlumbingBombsTest.Run fissureRun(int lengthBlocks) {
        return new PlumbingBombsTest.Run(rig -> rig.plumbing.ventLine = vent -> Plumbing.Line.of("fissure", lengthBlocks, 0));
    }

    @Test
    void aFissureFountainBuildsARampartAlongItsStrike() {
        // 2 km of fissure, longer than its clots fly: Wilson & Head 1981 treat a fissure whose ejecta range is much more than its
        // active length as a central vent, so the rampart needs the line to be the longer
        int length = 200;
        PlumbingBombsTest.Run run = fissureRun(length);
        run.erupt(Style.HAWAIIAN, 3e5, 1);
        BombField b = run.bombs;
        assertEquals(b.launchedKg, b.depositedKg + b.splashedKg + b.airborneKg(), 1e-9 * b.launchedKg, "erupted = deposited + splashed + airborne");
        double[][] h = run.heights();
        int r = PlumbingBombsTest.R;
        double mass = 0, alongSq = 0, acrossSq = 0;
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                double t = h[x + r][z + r];
                mass += t;
                alongSq += t * z * z;
                acrossSq += t * x * x;
            }
        }
        assertTrue(mass > 0, "spatter was deposited");
        double along = Math.sqrt(alongSq / mass), across = Math.sqrt(acrossSq / mass);
        // each segment lays the same pattern by its share of the flow, l w³ / η_i: for an elliptical opening the shares have a
        // variance of b² / 24 along the line (∫ s² (1 − s²)^(3/2) over ∫ (1 − s²)^(3/2) on (−1, 1) is 1/6, s = 2x / b), so
        // the deposit's spread along it is √(σ² + b² / 24), σ the spread of one segment's pattern: its spread across
        double expected = Math.sqrt(across * across + length * length / 24.0);
        // the profile across the middle of the fissure, both sides folded together, from the line out
        double[] profile = new double[r + 1];
        for (int x = -r; x <= r; x++) for (int z = -5; z <= 5; z++) profile[Math.abs(x)] += h[x + r][z + r];
        int crest = 0, farthest = 0;
        for (int i = 0; i <= r; i++) {
            if (profile[i] > profile[crest]) crest = i;
            if (profile[i] > 1e-3 * profile[0]) farthest = i;
        }
        System.out.printf("rampart: rms along %.1f (expected %.1f), across %.1f blocks; crest %d of %d blocks across; reach %.0f m%n",
                along, expected, across, crest, farthest, run.maxReachM);
        assertTrue(along > 2 * across, "elongate along the strike: " + along + " against " + across);
        assertEquals(expected, along, 0.15 * expected, "the segments lay their shares along the whole line");
    }

    @Test
    void aFissureCoalescesMoreOfItsFountainAtAHigherRatePerLength() {
        PlumbingBombsTest.Run sparse = fissureRun(LENGTH_BLOCKS), dense = fissureRun(LENGTH_BLOCKS);
        ConduitState c = sparse.erupt(Style.HAWAIIAN, 6e4, 1).conduit();
        dense.erupt(Style.HAWAIIAN, 3e5, 1);
        // the sparse fissure is above Wilson & Head's cooling limit from its own depth, so it fountains, and the lower
        // pile-up rate is what makes its share smaller
        double limit = coolingLimitPerMetre(c.magma(), c.crustDensityKgPerM3, c.lengthM), perMetre = 6e4 / (LENGTH_BLOCKS * 10);
        System.out.printf("cooling limit from %.0f m: %.0f kg/s/m%n", c.lengthM, limit);
        assertTrue(perMetre > limit, perMetre + " kg/s/m against the limit " + limit + " from " + c.lengthM + " m");
        double s = sparse.bombs.splashedKg / (sparse.bombs.splashedKg + sparse.bombs.depositedKg);
        double d = dense.bombs.splashedKg / (dense.bombs.splashedKg + dense.bombs.depositedKg);
        System.out.printf("fissure coalesced: %.0f kg/s/m %.3f, %.0f kg/s/m %.3f%n", 6e4 / (LENGTH_BLOCKS * 10), s, 3e5 / (LENGTH_BLOCKS * 10), d);
        assertTrue(d > s, "dense " + d + " against sparse " + s);
    }

    /**
     * Wilson &amp; Head 1981 eq. 27: the least rate per metre of fissure at which magma rising from depth {@code h} does
     * not freeze, 2 ρ (8 g Δρ Z³ H³ / (A η))^¼, Z = 4κβ² = 1.25e-6 m²/s, A = 24 for a fissure (eq. 3). Their 160 kg/s/m
     * is basalt of 300 Pa s from 5 km.
     */
    static double coolingLimitPerMetre(double rho, double deltaRho, double eta, double h) {
        double z = 1.25e-6;
        return 2 * rho * Math.pow(8 * 9.81 * deltaRho * z * z * z * h * h * h / (24 * eta), 0.25);
    }

    private static double coolingLimitPerMetre(me.alex4386.typhon.core.physics.Magma m, double crustDensity, double h) {
        return coolingLimitPerMetre(m.density(), crustDensity - m.density(), m.viscosity(m.waterWt()), h);
    }

    @Test
    void theCoolingLimitIsWilsonAndHeads() {
        // their basalt (Table 3: 2800 kg/m³ through 3000 kg/m³, 300 Pa s) from 5 km: "160 kg/s per meter length of fissure"
        assertEquals(160, coolingLimitPerMetre(2800, 200, 300, 5000), 0.1 * 160);
    }
}
