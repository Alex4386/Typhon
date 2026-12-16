package me.alex4386.typhon.core.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pele's hair and tears (products plan P10): the fluid fragments finer than 300 µm the column carries (Duffield, Gibson
 * &amp; Heiken 1977), hair where their ligaments freeze before they break (Villermaux 2012, {@link Filament}), else tears.
 * A part of the ash, not added.
 */
class PelesHairTest {
    static final ConduitInput FOUNTAIN = new ConduitInput(3000, 10, 2900, new ConduitConfig());

    static VentOutput basalt(double temperatureC) {
        return Conduit.solve(FOUNTAIN, new Magma(50, temperatureC, 0.6, 0), 1e5, VentEnvironment.DRY);
    }

    /**
     * A basalt fountain's glass is hair, hot or cooler: at basaltic viscosities the ligaments freeze long before they break
     * (Villermaux 2012; Jones et al. 2019 find the same for basalt at 100 m/s). The old step at 100 Pa·s (Isard 1971 as
     * Duffield et al. cite it) called the hotter one tears.
     */
    @Test
    void aBasaltFountainsGlassIsDrawnOutAsHair() {
        VentOutput stiff = basalt(1150), runny = basalt(1250);
        for (VentOutput o : new VentOutput[] {stiff, runny}) {
            assertTrue(o.fountainKgPerS > 0, "a fountain");
            assertTrue(o.glassKgPerS > 0, "fluid fines go up as glass");
            assertTrue(o.glassKgPerS <= o.ashSolidsKgPerS() && o.ashSolidsKgPerS() <= o.ashKgPerS, "a part of the ash");
            assertEquals(o.glassKgPerS, o.hairKgPerS, "drawn out as hair at " + o.exitViscosityPaS + " Pa·s");
        }
        assertTrue(runny.exitViscosityPaS < stiff.exitViscosityPaS);
    }

    @Test
    void brittlePlinianAshHasAlmostNoGlass() {
        StyleSolver.Result r = StyleSolver.solve(EruptionClassifier.Style.PLINIAN, null, Double.NaN, VentEnvironment.DRY,
                new StyleSolver.Conditions(5000, 2700, new ConduitConfig(), 3e7, false), new Magma(70, 850, 5, 0.1, 0.05, 0.2));
        VentOutput plinian = assertInstanceOf(StyleSolver.StyleSolution.class, r).predicted();
        assertTrue(plinian.ashKgPerS > 0 && plinian.exitViscosityPaS > 1e6, "a brittle rhyolite column");
        double share = plinian.glassKgPerS / plinian.ashSolidsKgPerS();
        VentOutput fountain = basalt(1150);
        assertTrue(share < 1e-4, "next to no glass: " + share);
        double fountainShare = fountain.glassKgPerS / fountain.ashSolidsKgPerS();
        assertTrue(share < fountainShare / 10, share + " against the fountain's " + fountainShare);
        assertEquals(plinian.glassKgPerS, plinian.hairKgPerS, "what little there is is too stiff for tears");
    }

    @Test
    void glassIsPartOfTheAshAndFollowsItsRates() {
        VentOutput o = basalt(1150);
        // the books: erupted = lava + dome + bombs + ash + pdc, with no glass term
        assertEquals(o.massRateKgPerS, o.lavaKgPerS + o.domeKgPerS + o.bombKgPerS + o.ashKgPerS + o.pdcKgPerS, 1e-9 * o.massRateKgPerS);
        double glass = o.glassKgPerS;
        Conduit.column(o, Column.Air.STANDARD, FOUNTAIN.config());
        assertEquals(glass, o.glassKgPerS, "the column taken again");
        Conduit.column(o.scaleRates(3), Column.Air.STANDARD, FOUNTAIN.config());
        assertTrue(o.glassKgPerS > glass && o.glassKgPerS <= o.ashSolidsKgPerS(), "a bigger source carries more: " + o.glassKgPerS);
        // water fragments its share of the magma brittly: no glass of its own
        VentOutput wet = Conduit.solve(FOUNTAIN, new Magma(50, 1150, 0.6, 0), 1e5, new VentEnvironment(0, 2e5));
        assertTrue(wet.wetKgPerS > 0, "water reached the magma");
        assertTrue(wet.glassKgPerS / wet.ashSolidsKgPerS() < glass / basalt(1150).ashSolidsKgPerS(), "wet ash holds a smaller share of glass");
    }

    @Test
    void deterministic() {
        VentOutput a = basalt(1150), b = basalt(1150);
        assertEquals(Double.doubleToRawLongBits(a.glassKgPerS), Double.doubleToRawLongBits(b.glassKgPerS));
        assertEquals(Double.doubleToRawLongBits(a.hairKgPerS), Double.doubleToRawLongBits(b.hairKgPerS));
        assertEquals(Double.doubleToRawLongBits(a.columnGlassKgPerS), Double.doubleToRawLongBits(b.columnGlassKgPerS));
    }
}
