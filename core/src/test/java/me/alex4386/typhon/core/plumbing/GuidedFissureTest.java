package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.StyleSolver;
import me.alex4386.typhon.core.products.BombField;
import org.junit.jupiter.api.Tag;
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
    void aYoungFissureEruptsTheRateAskedEvenBelowTheSteadyFreezingSpeed() {
        // 900 m of fissure at Mauna Ulu's 1.08e5 kg/s: its slots rise below the steady freezing speed, which a new fissure
        // meets only once its magma has cooled (about a² / (κ Gz_c)), as the runtime stops it. Held to the steady speed the
        // solver could only reach 2.3e5 kg/s, and the feed sat at its pressure for the hour
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        rig.plumbing.ventLine = vent -> Plumbing.Line.of("fissure", 90, 0);
        Plumbing p = rig.plumbing;
        p.mode(ControlMode.GUIDED);
        Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.HAWAIIAN, null, MAUNA_ULU_KG_PER_S, 3600,
                Plumbing.defaultSupply());
        StyleSolver.StyleSolution solution = assertInstanceOf(StyleSolver.StyleSolution.class, start.solution());
        assertEquals(MAUNA_ULU_KG_PER_S, solution.predicted().massRateKgPerS, 0.01 * MAUNA_ULU_KG_PER_S, "solved for the rate asked");
        ConduitState c = start.conduit();
        double first = Double.NaN, pressure = solution.overpressurePa();
        for (int i = 0; i < 120; i++) {
            rig.tick(30);
            if (first != first && c.lastOutput.massRateKgPerS > 0) first = c.lastOutput.massRateKgPerS;
        }
        assertTrue(first <= MAUNA_ULU_KG_PER_S, "it starts at the rate asked, not above it: " + first);
        assertTrue(c.system.erupting && c.lastOutput.massRateKgPerS > 0, "it still erupts after the hour");
        assertTrue(c.feed.overpressurePa() < pressure, "its feed's pressure declines");
        assertTrue(start.durationS() >= 3600, "expected to run at least the hour: " + start.durationS());
    }

    @Test
    void aFissuresAgeRunsOnTheWorldsClockWhateverTheConductionSpeed() {
        // its transit L / u is on the flow's clock: the hot start must end at the same world time under a faster conduction
        double[] ages = new double[2];
        for (int run = 0; run < 2; run++) {
            PlumbingRig rig = rig();
            if (run == 1) rig.settings.set(me.alex4386.typhon.core.settings.Settings.SPEED_HEAT_CONDUCTION, 10);
            Plumbing p = rig.plumbing;
            p.mode(ControlMode.GUIDED);
            Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, Style.HAWAIIAN, null, Double.NaN, 3600,
                    Plumbing.defaultSupply());
            assertNotNull(start.conduit(), "feasible: " + start.solution());
            rig.run(30, 60);
            ages[run] = start.conduit().ageS();
        }
        assertTrue(ages[0] >= 29 * 60 && ages[0] <= 30 * 60, "the world's time since it opened: " + ages[0]);
        assertEquals(ages[0], ages[1], 1e-6, "not scaled by speed.heatConduction");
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

    /** As {@link #fissureRun}, the guided start keeping the water of the magma it is given ({@code guided.water magma}). */
    private static PlumbingBombsTest.Run fissureRunKeepingWater(int lengthBlocks) {
        return new PlumbingBombsTest.Run(rig -> {
            rig.plumbing.ventLine = vent -> Plumbing.Line.of("fissure", lengthBlocks, 0);
            rig.settings.set(me.alex4386.typhon.core.settings.Settings.GUIDED_WATER,
                    me.alex4386.typhon.core.settings.Settings.GUIDED_WATER.choiceIndex("magma"));
        });
    }

    /**
     * Observed along a fissure (Witt et al. 2018, Holuhraun 2014): on the first day a near-continuous line of 57 fountains
     * on about 2 km built spatter ramparts along the active vents, lower and sparser towards the dike's tip. Baugur, the
     * rampart that grew over about 500 m of the line, is 471 m along the fissure and 195 m across (145-235 m) at its base
     * (their Table 6): 2.4 to 1. Wilson &amp; Head 1981 build the rampart parallel to the fissure, at the clots' range.
     */
    static final double BAUGUR_ALONG_M = 471, BAUGUR_ACROSS_M = 195.3;

    /**
     * Holuhraun's magma for the Baugur case, its water measured: 0.55 wt% H2O in the undegassed carrier melt (Hartley et al.
     * 2018, CMP 173:10, read: H2O/Ce = 253 ± 64 times the tephra glass's 21.7 ppm Ce; the most hydrous melt inclusion has
     * 0.6 wt%, the degassed tephra glass 0.07-0.08 wt%). The case locks it ({@code guided.water magma}); the solver chooses
     * the rest. 1170 °C: the carrier melt's liquidus at one atmosphere, as they give it (after Gudmundsson et al. 2016); the
     * solver sets the temperature from the crystals it chooses. SiO2, CO2 and S are the default supply's (flag: Bali et al.
     * 2018 give CO2 and S for Holuhraun, not read: REQUESTS.md).
     */
    static final Magma HOLUHRAUN_MAGMA = new Magma(50, 1170, 0.55, 0.1, 0.1, 0);

    /**
     * Mauna Ulu 1969, episode 1, western zone (Parcheta 2013 PhD thesis ch. 2, read; Parcheta et al. 2012): discontinuous
     * spatter ramparts in a region 900 m long and 30 m wide along the fissure (sect. 2.2.1), 30 to 1. Low fountains, 13-32
     * m (at most 50 m). Swanson et al. 1979 (as the thesis cites them) give 40 m³/s for the eastern and western zones
     * together; the western zone's own rate is not given (flag: the test gives the 900 m line all of it).
     */
    static final double MAUNA_ULU_ALONG_M = 900, MAUNA_ULU_ACROSS_M = 30, MAUNA_ULU_KG_PER_S = 40 * 2700;

    /**
     * Kilauea's east-rift magma of that era, erupted as it is (the solver finds the pressure and the conduit only):
     * <ul>
     * <li>H2O 0.42, S 0.11, CO2 0.02 wt%: Greenland 1988 (USGS PP 1463 ch. 4, read), the east-rift magma of 1983-84 from
     * its eruptive gases plus what the lava kept. Kilauea's only measured set from the gas; Mauna Ulu 1969 has none.
     * Swanson &amp; Fabbi 1973 (J. Res. USGS 1:649, read), on Mauna Ulu itself: at least 0.5 wt% H2O and 0.08 wt% S if
     * saturated in the 1-3 km reservoir, about 0.4 wt% H2O lost on the rise; episode 1's pumice (40 m fountain) kept
     * 0.07 wt% H2O, 0.02 wt% S and 0.01 wt% CO2.</li>
     * <li>1150 °C: Swanson &amp; Fabbi 1973, "most of their degassing was at high temperatures (1,150 °C or more)".</li>
     * <li>2 % crystals: their 1971 Mauna Ulu flow glass, "most carry less than 2 percent phenocrysts, all olivine".</li>
     * <li>50 wt% SiO2: Kilauea tholeiite (flag: no Mauna Ulu 1969 analysis read; Pu'u O'o 1983 lava is about 51, PP 1463
     * table 3.3).</li>
     * </ul>
     */
    static final Magma MAUNA_ULU_MAGMA = new Magma(50, 1150, 0.42, 0.02, 0.11, 0.02);

    /** The deposit's RMS spreads along the strike (z) and across it (x), in blocks, and the mass behind them, printed. */
    private static double[] spreads(PlumbingBombsTest.Run run, ConduitState c, int length, String name) {
        BombField b = run.bombs;
        assertEquals(b.launchedKg, b.depositedKg + b.splashedKg + b.airborneKg(), 1e-9 * b.launchedKg, "erupted = deposited + splashed + airborne");
        double[][] h = run.heights();
        int r = PlumbingBombsTest.R, tenths = 10;
        double mass = 0, alongSq = 0, acrossSq = 0;
        // the deposit in each tenth of the line along the strike (z), from one end to the other: printed, not checked
        double[] byTenth = new double[tenths];
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                double t = h[x + r][z + r];
                mass += t;
                alongSq += t * z * z;
                acrossSq += t * x * x;
                int tenth = (int) Math.floor((z + 0.5 + length / 2.0) / length * tenths);
                if (tenth >= 0 && tenth < tenths) byTenth[tenth] += t;
            }
        }
        assertTrue(mass > 0, "spatter was deposited");
        double along = Math.sqrt(alongSq / mass), across = Math.sqrt(acrossSq / mass);
        // the profile across the middle of the fissure, both sides folded together, from the line out
        double[] profile = new double[r + 1];
        for (int x = -r; x <= r; x++) for (int z = -5; z <= 5; z++) profile[Math.abs(x)] += h[x + r][z + r];
        int crest = 0, farthest = 0;
        for (int i = 0; i <= r; i++) {
            if (profile[i] > profile[crest]) crest = i;
            if (profile[i] > 1e-3 * profile[0]) farthest = i;
        }
        // the flow's own shares by tenth, l w^3 (eta / eta_i), for comparison with where the spatter landed
        double[] flowByTenth = new double[tenths];
        double flow = 0;
        for (Segment s : c.segments()) {
            double w = s.lengthM * s.widthM * s.widthM * s.widthM * s.fluidity;
            int tenth = (int) Math.floor((s.z - 0.5 + length / 2.0) / length * tenths);
            flowByTenth[Math.max(0, Math.min(tenths - 1, tenth))] += w;
            flow += w;
        }
        StringBuilder tenthsText = new StringBuilder();
        for (int i = 0; i < tenths; i++) tenthsText.append(String.format(" %.2e/%.2e", byTenth[i] / mass, flowByTenth[i] / flow));
        StringBuilder segmentsText = new StringBuilder();
        for (Segment s : c.segments()) segmentsText.append(String.format(" %.0f:%.2fm,%.2e", (s.z - 0.5) * 10, s.widthM, s.fluidity));
        System.out.printf("%s rampart segments (along m: width, fluidity):%s%n", name, segmentsText);
        System.out.printf("%s rampart: rms along %.1f, across %.1f blocks; crest %d of %d blocks across; reach %.0f m; fountain %.0f m;"
                + " deposit/flow by tenth:%s%n", name, along, across, crest, farthest, run.maxReachM, c.lastOutput.fountainHeightM, tenthsText);
        return new double[] {along, across};
    }

    @Tag("long")
    @Test
    void aFissureFountainBuildsARampartAlongItsStrike() {
        // 2 km of fissure, longer than its clots fly: Wilson & Head 1981 treat a fissure whose ejecta range is much more than its
        // active length as a central vent, so the rampart needs the line to be the longer. On Holuhraun's first day fountains
        // played along the whole 2 km line, lower and sparser towards the dike's tip, but the paper gives no amounts to check
        int length = 200;
        PlumbingBombsTest.Run run = fissureRunKeepingWater(length);
        Plumbing.GuidedStart start = run.erupt(Style.HAWAIIAN, 3e5, 1, HOLUHRAUN_MAGMA, false);
        ConduitState c = start.conduit();
        StyleSolver.StyleSolution solved = assertInstanceOf(StyleSolver.StyleSolution.class, start.solution());
        System.out.printf("Baugur magma: %s; fountain %.0f m at the start%n", solved.notes(), solved.predicted().fountainHeightM);
        assertEquals(HOLUHRAUN_MAGMA.waterWt(), solved.magma().waterWt(), 1e-12, "Holuhraun's measured water, kept");
        double[] spread = spreads(run, c, length, "Baugur");
        // longer along the strike than across, at least as Baugur is: the test's line is four times Baugur's and its clots'
        // spread across it is set by their range, as Baugur's is, so a 2 km line can only be the more elongate. RMS spreads
        // compare as the basal diameters do for deposits of the same profile (flag: the profiles are not the same)
        double baugur = BAUGUR_ALONG_M / BAUGUR_ACROSS_M;
        assertTrue(spread[0] > baugur * spread[1], "elongate along the strike, at least Baugur's " + baugur + ": " + spread[0] + " against " + spread[1]);
    }

    /**
     * Mauna Ulu's episode 1 ramparts, 900 m along and 30 m across: the line as long as the region, the rate of both zones
     * for an hour, from Kilauea's magma of the era ({@link #MAUNA_ULU_MAGMA}). Compared as Baugur, by RMS spreads (flag:
     * the profiles are not the same). The vent feeds a lava field, so the lava it makes stands over its slots and the jet
     * goes through it (Wilson, Parfitt &amp; Head 1995; Greenland, Okamura &amp; Stokes 1988 put Pu'u 'O'o's fountain
     * heights down to the pond's drainback).
     */
    @Tag("long")
    @Test
    void aLowFissureFountainBuildsANarrowRampartAsMaunaUlusEpisodeOne() {
        int length = (int) Math.round(MAUNA_ULU_ALONG_M / 10);
        PlumbingBombsTest.Run run = fissureRun(length).withLava();
        ConduitState c = run.erupt(Style.HAWAIIAN, MAUNA_ULU_KG_PER_S, 1, MAUNA_ULU_MAGMA, true).conduit();
        double[] spread = spreads(run, c, length, "Mauna Ulu");
        double[] pond = run.rig.plumbing.environment(c, run.rig.domain).slotPondDepthM();
        System.out.printf("Mauna Ulu pond over the slots (m): %s; %.3g kg/s of pond lava taken in; lava field %.3g m3 erupted, %d cells;"
                + " %.3g kg thrown, %.3g deposited, %.3g coalesced, %.3g of it drained back; %.3g kg/s thrown again at the end; fountain %.0f m%n",
                java.util.Arrays.toString(pond), c.lastOutput.pondKgPerS, run.lava.stats().eruptedM3(), run.lava.stats().cells(),
                run.bombs.launchedKg, run.bombs.depositedKg, run.bombs.splashedKg, run.bombs.drainedBackKg, c.lastOutput.recycledKgPerS,
                c.lastOutput.fountainHeightM);
        double ratio = MAUNA_ULU_ALONG_M / MAUNA_ULU_ACROSS_M;
        assertTrue(spread[0] > ratio * spread[1], "elongate along the strike, at least Mauna Ulu's " + ratio + ": " + spread[0] + " against " + spread[1]);
    }

    /**
     * Where Mauna Ulu's low fountains' clots became lava (owner decision 4 of 2026-12-19, as a check): Jones et al. 2018
     * (Mauna Ulu 1969, episode 1): spatter landing within about 20 m downslope and downwind of the vent was taken into
     * rheomorphic flows, and beyond 20 m was rafted away on them; upwind the ramparts stood about 10 m back (Parcheta 2013,
     * setback mostly 3-30 m). The test has no wind and no slope, so the reach across the line is held between the two.
     */
    @Tag("long")
    @Test
    void aLowFissureFountainsClotsCoalesceWithinTwentyMetresAsAtMaunaUlu() {
        int length = (int) Math.round(MAUNA_ULU_ALONG_M / 10);
        PlumbingBombsTest.Run run = fissureRun(length).withLava();
        run.trackReach = true;
        ConduitState c = run.erupt(Style.HAWAIIAN, MAUNA_ULU_KG_PER_S, 1, MAUNA_ULU_MAGMA, true).conduit();
        System.out.printf("Mauna Ulu: clots coalesce out to %.1f m from the line; fountain %.0f m, reach %.0f m; %.3g kg thrown, %.3g coalesced%n",
                run.coalescingReachM, c.lastOutput.fountainHeightM, run.maxReachM, run.bombs.launchedKg, run.bombs.splashedKg);
        assertTrue(run.coalescingReachM >= 10 && run.coalescingReachM <= 20,
                "coalescing out to 10 m upwind to 20 m downwind of the line: " + run.coalescingReachM + " m");
    }

    @Tag("long")
    @Test
    void aFissureCoalescesMoreOfItsFountainAtAHigherRatePerLength() {
        PlumbingBombsTest.Run sparse = fissureRun(LENGTH_BLOCKS), dense = fissureRun(LENGTH_BLOCKS);
        Plumbing.GuidedStart start = sparse.erupt(Style.HAWAIIAN, 6e4, 1);
        ConduitState c = start.conduit();
        dense.erupt(Style.HAWAIIAN, 3e5, 1);
        // the sparse fissure stays molten for the hour it is asked to run, on the criterion the fissure itself is frozen by at
        // runtime (owner decision 6 of 2026-12-19): its solved rise speed at least the freezing speed of a fissure that
        // has held magma that long (ConduitInput.freezingSpeedMPerS(ageS)). So it fountains, and the lower pile-up rate
        // is what makes its share smaller. Wilson & Head's steady limit is printed for comparison: a young fissure's magma
        // has not yet had the time to cool, and the steady limit does not hold for it
        StyleSolver.StyleSolution solved = assertInstanceOf(StyleSolver.StyleSolution.class, start.solution());
        Magma m = solved.magma();
        double ageS = 3600, ascent = solved.predicted().ascentSpeedMPerS, freezing = sparse.opened.freezingSpeedMPerS(ageS);
        double drive = drivingPressurePa(solved.overpressurePa(), m.density(), c.crustDensityKgPerM3, c.lengthM);
        double limit = coolingLimitPerMetre(m.density(), drive, m.viscosity(m.waterWt()), c.lengthM), perMetre = 6e4 / (LENGTH_BLOCKS * 10);
        System.out.printf("rise %.3g m/s against the freezing speed %.3g m/s after %.0f s (steady %.3g m/s from %.0f s); Wilson & Head's steady"
                + " limit %.0f kg/s/m against the case's %.0f (magma %.0f kg/m3 under %.0f kg/m3 crust, %.3g Pa s; overpressure %.3g MPa,"
                + " driving %.3g MPa)%n", ascent, freezing, ageS, sparse.opened.freezingSpeedMPerS(), sparse.opened.freezingAgeS(), limit, perMetre,
                m.density(), c.crustDensityKgPerM3, m.viscosity(m.waterWt()), solved.overpressurePa() / 1e6, drive / 1e6);
        assertTrue(ascent >= freezing, "rise " + ascent + " m/s against the freezing speed " + freezing + " m/s after " + ageS + " s");
        double s = sparse.bombs.splashedKg / (sparse.bombs.splashedKg + sparse.bombs.depositedKg);
        double d = dense.bombs.splashedKg / (dense.bombs.splashedKg + dense.bombs.depositedKg);
        System.out.printf("fissure coalesced: %.0f kg/s/m %.3f, %.0f kg/s/m %.3f%n", 6e4 / (LENGTH_BLOCKS * 10), s, 3e5 / (LENGTH_BLOCKS * 10), d);
        assertTrue(d > s, "dense " + d + " against sparse " + s);
    }

    /**
     * Wall time the bombs get per server tick in {@link #aFissuresRampartsTakeWhatItThrowsWithinTheRun}, and the ticks per
     * 30 s step of the rig: about the quarter of a millisecond a server tick leaves the bombs phase, over the eight 3.6 s
     * ticks of a step (estimate, of the test). Time, as the runtime gives it, so a faster booking takes more in it.
     */
    static final long RAMPART_NANOS_PER_TICK = 250_000;
    static final int RAMPART_TICKS_PER_STEP = 8;

    /**
     * A fissure's passes book each target column once, with the landings of all its columns there (products P10): under a
     * server's slice its ramparts take what its fountain throws while it plays. Kilauea's magma ({@link #MAUNA_ULU_MAGMA}) at
     * the Baugur case's 3e5 kg/s on 600 m. Before (a pass laid at every source column in turn, and booked after the plan
     * and the table had their parts), 11 % of the mass was still in the air at the end; now 0.4 %.
     */
    @Test
    void aFissuresRampartsTakeWhatItThrowsWithinTheRun() {
        PlumbingBombsTest.Run run = fissureRun(LENGTH_BLOCKS);
        run.bombNanosPerTick = RAMPART_NANOS_PER_TICK;
        run.bombTicksPerStep = RAMPART_TICKS_PER_STEP;
        run.erupt(Style.HAWAIIAN, 3e5, 1, MAUNA_ULU_MAGMA, true);
        BombField b = run.bombs;
        assertEquals(b.launchedKg, b.accountedKg(), 1e-9 * b.launchedKg, "erupted = deposited + splashed + airborne");
        System.out.printf("fissure under a slice: %.3g kg thrown, %.3g deposited, %.3g splashed, %.3g airborne; %d patterns, %d tables, %d passes, "
                + "%d columns booked%n", b.launchedKg, b.depositedKg, b.splashedKg, b.airborneKg(), b.patterns, b.tables, b.passes, b.columnsBooked);
        // what the last steps threw may still wait for its pass: an hour at 30 s a step throws under 1 % a step
        assertTrue(b.airborneKg() < 0.05 * b.launchedKg, "the ramparts took it within the run: " + b.airborneKg() + " kg of " + b.launchedKg
                + " still in the air, " + b.depositedKg + " deposited, " + b.splashedKg + " splashed");
    }

    /**
     * The least rate per metre of fissure at which magma rising from depth {@code h} does not freeze, Wilson &amp; Head
     * 1981's eqs. 21–27 with the driving pressure in place of buoyancy alone: 2 ρ (8 G Z³ H³ / (A η))^¼, G = ΔP_drive / H
     * the pressure gradient over the magma's own weight, Z = 4κβ² = 1.25e-6 m²/s, A = 24 for a fissure (eq. 3).
     * <p>Eq. 27 as printed puts G = g Δρ: they take the gradient lithostatic (eq. 11), and say that is not essential
     * (sec. II.C.2) and that chamber overpressures act as effective density contrasts of 200–400 kg/m³ (sec. II.C.1, after
     * Wadge 1980). Eq. 1 with a gradient P_feed − P_vent over H gives the laminar rise speed 8 r² G / (A η) (eq. 13 with
     * g Δρ → G), and eqs. 23 and 6 the rest. Infinite where nothing drives the magma up: no width lets it rise.
     * Their 160 kg/s/m is basalt of 300 Pa s from 5 km with no overpressure.
     */
    static double coolingLimitPerMetre(double rho, double drivingPa, double eta, double h) {
        if (!(drivingPa > 0)) return Double.POSITIVE_INFINITY;
        double z = 1.25e-6, gradient = drivingPa / h;
        return 2 * rho * Math.pow(8 * gradient * z * z * z * h * h * h / (24 * eta), 0.25);
    }

    /**
     * The pressure that drives bubble-free magma up a conduit {@code h} deep (Pa): the feed's overpressure plus the
     * buoyancy of the column, ΔP + (ρ_crust − ρ) g H, as {@code Conduit} drives its coherent flow.
     */
    static double drivingPressurePa(double overpressurePa, double rho, double crustDensity, double h) {
        return overpressurePa + (crustDensity - rho) * Magma.GRAVITY * h;
    }

    @Test
    void theCoolingLimitIsWilsonAndHeads() {
        // their basalt (Table 3: 2800 kg/m³ through 3000 kg/m³, 300 Pa s) from 5 km: "160 kg/s per meter length of fissure"
        assertEquals(160, coolingLimitPerMetre(2800, drivingPressurePa(0, 2800, 3000, 5000), 300, 5000), 0.1 * 160);
    }

    @Test
    void anOverpressureCountsAsTheDensityContrastItMatches() {
        // Wilson & Head (after Wadge 1980): an excess pressure acts as an effective density contrast. 4.9 MPa over 5 km is
        // 100 kg/m³ more contrast; and magma 100 kg/m³ denser than the crust still rises on 9.8 MPa
        double h = 5000, g = Magma.GRAVITY;
        assertEquals(coolingLimitPerMetre(2800, drivingPressurePa(0, 2800, 3100, h), 300, h),
                coolingLimitPerMetre(2800, drivingPressurePa(100 * g * h, 2800, 3000, h), 300, h), 1e-9);
        assertEquals(coolingLimitPerMetre(2900, drivingPressurePa(0, 2900, 3000, h), 300, h),
                coolingLimitPerMetre(2900, drivingPressurePa(200 * g * h, 2900, 2800, h), 300, h), 1e-9);
        assertEquals(Double.POSITIVE_INFINITY, coolingLimitPerMetre(2900, drivingPressurePa(0, 2900, 2800, h), 300, h));
    }
}
