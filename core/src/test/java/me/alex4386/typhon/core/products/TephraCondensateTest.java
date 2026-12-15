package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.TephraFall;
import me.alex4386.typhon.core.physics.VentOutput;
import org.junit.jupiter.api.Test;

/** The plume's liquid condensate, aggregation's water: only below the −20 °C isotherm (Van Eaton et al. 2015). */
class TephraCondensateTest {
    static final double HUMIDITY = 0.6;

    /** A column of 1e8 kg/s with 4 wt% magmatic water and no external water: the dry Plinian case. */
    static VentOutput plinian() {
        VentOutput o = LightningTest.out(0.96e8, LightningTest.PLINIAN);
        o.gasKgPerS = o.h2oKgPerS = o.columnGasKgPerS;
        return o;
    }

    @Test
    void aDryPlinianColumnWetsItsAshOnlyBelowTheMinusTwentyIsotherm() {
        Column.Result col = LightningTest.PLINIAN;
        double level = Tephra.wetLevelM(col);
        System.out.printf("H_b %.0f m, air %.1f °C there; -20 °C at %.0f m%n", col.neutralM(), col.air().temperatureK(col.neutralM()) - 273.15,
                level);
        assertTrue(col.air().temperatureK(col.neutralM()) < Tephra.WET_GROWTH_K, "the umbrella is above the isotherm");
        assertEquals(Tephra.WET_GROWTH_K, col.air().temperatureK(level), 1e-6);
        assertTrue(level < col.neutralM());
        VentOutput out = plinian();
        double ash = out.ashSolidsKgPerS(), liquid = Tephra.condensateKgPerS(col, out, HUMIDITY);
        // all the spare water at H_b, liquid and ice, as the umbrella's air and temperature give it
        double water = (out.columnGasKgPerS + out.columnWaterKgPerS) * (1 - col.collapseShare());
        double[] at = new double[5], vent = new double[5];
        col.air().at(col.neutralM(), at);
        col.air().at(0, vent);
        double air = at[2] * col.umbrellaM3PerS() - ash - water;
        double all = water + air * HUMIDITY * TephraFall.saturationSpecificHumidity(vent[0], vent[1])
                - TephraFall.saturationSpecificHumidity(at[0], at[1]) * (air + water);
        System.out.printf("liquid condensate %.4f kg per kg of ash; all the spare water at H_b %.4f; magmatic %.4f%n", liquid / ash,
                all / ash, water / ash);
        assertTrue(liquid > 0);
        assertTrue(liquid < 0.6 * all, "what condenses above the isotherm is ice and wets nothing");
        // the fine ash this wets: well under the three quarters the umbrella's water took
        double[] share = TephraFall.sizes(5e-4, 2, Double.POSITIVE_INFINITY, 1);
        double fine = 0;
        for (int b = 0; b < TephraFall.BINS; b++) if (TephraFall.diameterM(b) < 250e-6) fine += share[b];
        double[] wet = share.clone();
        TephraFall.aggregate(share, ash, all);
        TephraFall.aggregate(wet, ash, liquid);
        System.out.printf("aggregated %.3f of the release, %.3f with the ice counted (fine share %.3f)%n", wet[TephraFall.AGGREGATES],
                share[TephraFall.AGGREGATES], fine);
        assertTrue(wet[TephraFall.AGGREGATES] <= share[TephraFall.AGGREGATES]);
    }

    @Test
    void aColumnUnderTheIsothermKeepsItsUmbrellaLevel() {
        Column.Result low = Column.solve(new Column.Source(960, 40, 0, 50, 1273.15, 1200, 1500, 0.5, 5e-5, 2, Double.POSITIVE_INFINITY, 1),
                Column.Air.STANDARD);
        assertTrue(low.buoyant());
        assertTrue(low.air().temperatureK(low.neutralM()) > Tephra.WET_GROWTH_K);
        assertEquals(low.neutralM(), Tephra.wetLevelM(low));
    }

    @Test
    void theVolumeFluxAtTheIsothermIsUnderTheUmbrellas() {
        Column.Result col = LightningTest.PLINIAN;
        double q = Tephra.volumeFluxM3PerS(col, Tephra.wetLevelM(col));
        System.out.printf("volume flux %.3g m³/s at the isotherm, %.3g into the umbrella%n", q, col.umbrellaM3PerS());
        assertTrue(q > 0 && q < col.umbrellaM3PerS());
    }
}
