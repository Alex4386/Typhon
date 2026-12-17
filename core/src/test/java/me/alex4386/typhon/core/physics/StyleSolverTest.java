package me.alex4386.typhon.core.physics;

import me.alex4386.typhon.core.physics.EruptionClassifier.Cause;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A style is solved for: the conduit calculation, run on what the solver returns, gives that style. */
class StyleSolverTest {
    static final Magma BASALT = new Magma(50, 1180, 0.5, 0.1, 0.1, 0);
    static final StyleSolver.Conditions OPEN = conditions(false);

    static StyleSolver.Conditions conditions(boolean fixedMagma) {
        return new StyleSolver.Conditions(5000, 2700, new ConduitConfig(), 3e7, fixedMagma);
    }

    @Test
    void everyStyleThatIsFoundIsWhatTheConduitThenDoes() {
        EnumSet<Style> found = EnumSet.noneOf(Style.class);
        for (Style target : Style.values()) {
            StyleSolver.Result result = StyleSolver.solve(target, null, Double.NaN, VentEnvironment.DRY, OPEN, BASALT);
            if (result instanceof StyleSolver.Infeasible no) {
                assertFalse(no.reason().isBlank());
                assertFalse(no.needed().isBlank());
                continue;
            }
            StyleSolver.StyleSolution s = (StyleSolver.StyleSolution) result;
            found.add(target);
            assertEquals(target, EruptionClassifier.style(s.predicted()), "predicted");
            assertTrue(s.margin() >= 0, "inside the style, not on its edge");
            assertTrue(s.overpressurePa() > 0 && s.overpressurePa() <= OPEN.maxOverpressurePa(), "within what the wall holds");
            assertTrue(s.radiusM() > 0 && s.fluxM3PerS() > 0);
            // nothing is forced: the same calculation the vent runs gives the style back
            VentOutput again = Conduit.solve(new ConduitInput(OPEN.lengthM(), s.radiusM(), OPEN.crustDensityKgPerM3(), OPEN.config()),
                    s.magma(), s.overpressurePa(), VentEnvironment.DRY);
            assertEquals(target, EruptionClassifier.style(again), "run again");
            assertEquals(s.predicted().massRateKgPerS, again.massRateKgPerS, s.predicted().massRateKgPerS * 1e-9);
        }
        assertTrue(found.containsAll(EnumSet.of(Style.HAWAIIAN, Style.PLINIAN)), "found only " + found);
        assertTrue(found.size() >= 4, "found only " + found);
    }

    @Test
    void effusiveStylesComeFromFluidMagmaAndExplosiveOnesFromWetViscousMagma() {
        StyleSolver.StyleSolution hawaiian = (StyleSolver.StyleSolution) StyleSolver.solve(Style.HAWAIIAN, null, Double.NaN, VentEnvironment.DRY, OPEN, BASALT);
        StyleSolver.StyleSolution plinian = (StyleSolver.StyleSolution) StyleSolver.solve(Style.PLINIAN, null, Double.NaN, VentEnvironment.DRY, OPEN, BASALT);
        assertTrue(plinian.magma().waterWt() > hawaiian.magma().waterWt());
        assertTrue(plinian.predicted().exitViscosityPaS > hawaiian.predicted().exitViscosityPaS);
        assertTrue(plinian.predicted().plumeHeightM >= EruptionClassifier.PLINIAN_COLUMN_HEIGHT_M);
        assertTrue(hawaiian.predicted().lavaKgPerS + hawaiian.predicted().hotFallKgPerS() > 0, "lava as named: effused or fountain clots landing hot");
    }

    @Test
    void aStyleWithNoWaterToMakeItIsRefusedWithWhatItWouldNeed() {
        StyleSolver.Infeasible no = assertInstanceOf(StyleSolver.Infeasible.class,
                StyleSolver.solve(Style.VULCANIAN, Cause.PHREATOMAGMATIC, Double.NaN, VentEnvironment.DRY, OPEN, BASALT));
        assertTrue(no.needed().contains("water"));
    }

    @Test
    void aFixedMagmaIsLeftAsItIs() {
        StyleSolver.Result result = StyleSolver.solve(Style.HAWAIIAN, null, Double.NaN, VentEnvironment.DRY, conditions(true), BASALT);
        StyleSolver.StyleSolution s = assertInstanceOf(StyleSolver.StyleSolution.class, result);
        assertEquals(BASALT.silicaWt(), s.magma().silicaWt());
        assertEquals(BASALT.waterWt(), s.magma().waterWt());
        assertEquals(BASALT.crystalFraction(), s.magma().crystalFraction(), 1e-9);
        // a degassed basalt cannot be made Plinian by pressure and radius alone
        assertInstanceOf(StyleSolver.Infeasible.class,
                StyleSolver.solve(Style.PLINIAN, null, Double.NaN, VentEnvironment.DRY, conditions(true), new Magma(50, 1180, 0.1, 0, 0, 0)));
    }

    @Test
    void anIntensityIsMetWhereTheStyleAllowsIt() {
        StyleSolver.StyleSolution any = (StyleSolver.StyleSolution) StyleSolver.solve(Style.HAWAIIAN, null, Double.NaN, VentEnvironment.DRY, OPEN, BASALT);
        double wanted = any.predicted().massRateKgPerS / 10;
        StyleSolver.Result result = StyleSolver.solve(Style.HAWAIIAN, null, wanted, VentEnvironment.DRY, OPEN, BASALT);
        StyleSolver.StyleSolution s = assertInstanceOf(StyleSolver.StyleSolution.class, result);
        assertEquals(Style.HAWAIIAN, EruptionClassifier.style(s.predicted()));
        assertTrue(Math.abs(Math.log10(s.predicted().massRateKgPerS / wanted)) < Math.abs(Math.log10(any.predicted().massRateKgPerS / wanted)),
                "closer to the intensity asked for: " + s.predicted().massRateKgPerS + " for " + wanted);
    }

    @Test
    void solvingIsRepeatable() {
        StyleSolver.StyleSolution a = (StyleSolver.StyleSolution) StyleSolver.solve(Style.STROMBOLIAN, null, Double.NaN, VentEnvironment.DRY, OPEN, BASALT);
        StyleSolver.StyleSolution b = (StyleSolver.StyleSolution) StyleSolver.solve(Style.STROMBOLIAN, null, Double.NaN, VentEnvironment.DRY, OPEN, BASALT);
        assertEquals(a.overpressurePa(), b.overpressurePa());
        assertEquals(a.radiusM(), b.radiusM());
        assertEquals(a.magma().silicaWt(), b.magma().silicaWt());
    }

    /** Without an intensity the solver aims at the middle of the style's observed range: it lands nearer it than any other point it scans. */
    @Test
    void withoutAnIntensityItAimsAtTheStylesTypicalRate() {
        for (Style target : EnumSet.of(Style.HAWAIIAN, Style.PLINIAN)) {
            StyleSolver.StyleSolution s = (StyleSolver.StyleSolution) StyleSolver.solve(target, null, Double.NaN, VentEnvironment.DRY, OPEN, BASALT);
            double[] range = StyleSolver.observedMassRateKgPerS(target);
            assertEquals(Math.sqrt(range[0] * range[1]), StyleSolver.defaultIntensityKgPerS(target), 1e-9 * range[1]);
            double rate = s.predicted().massRateKgPerS;
            assertTrue(rate >= range[0] && rate <= range[1], target + " at " + rate + " kg/s, observed " + range[0] + " to " + range[1]);
        }
    }
    /**
     * The aquifer inflows a solved configuration keeps its style over: it holds where it was solved, and just past a finite edge
     * (by more than the column's resolution) it no longer does.
     */
    @Test
    void aSolutionKeepsItsStyleOverTheInflowsItsRangeSays() {
        StyleSolver.StyleSolution s = (StyleSolver.StyleSolution) StyleSolver.solve(Style.PLINIAN, null, Double.NaN, VentEnvironment.DRY, OPEN, BASALT);
        ConduitInput in = new ConduitInput(OPEN.lengthM(), s.radiusM(), OPEN.crustDensityKgPerM3(), OPEN.config());
        StyleSolver.Holds holds = StyleSolver.holds(Style.PLINIAN, null, in, s.magma(), s.overpressurePa(), VentEnvironment.DRY);
        assertTrue(holds.covers(VentEnvironment.DRY), holds.toString());
        assertEquals(0, holds.minAquiferKgPerS());
        double max = holds.maxAquiferKgPerS();
        assertTrue(max > 0 && Double.isFinite(max), "enough groundwater drowns a Plinian column: " + holds);
        // the edge in x = ln(inflow + scale), to the column's bucket: inside it the style holds, two buckets past it it does not
        double scale = s.predicted().massRateKgPerS * Conduit.optimalWaterRatio(in, s.magma(), s.overpressurePa(), VentEnvironment.DRY);
        for (double q : new double[] {max / 2, max}) {
            VentEnvironment env = new VentEnvironment(0, q);
            assertTrue(holds.covers(env));
            assertEquals(Style.PLINIAN, EruptionClassifier.style(Conduit.solve(in, s.magma(), s.overpressurePa(), env)), "at " + q);
        }
        double past = (max + scale) * Math.exp(2 * Column.BUCKET) - scale;
        VentEnvironment beyond = new VentEnvironment(0, past);
        assertFalse(holds.covers(beyond));
        assertTrue(Style.PLINIAN != EruptionClassifier.style(Conduit.solve(in, s.magma(), s.overpressurePa(), beyond)), "past the edge, at " + past);
        assertFalse(holds.covers(new VentEnvironment(1, 0)), "standing water over the vent is not a drift: compared exactly");
    }
}
