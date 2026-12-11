package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Heat that arrives with magma reaches the cells, and mixing a pool moves heat without making any. */
class ReservoirHeatTest {
    private static PlumbingRig body() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40).dynamics(0, 1e10);
        rig.plumbing.intrude(Plumbing.Intrusion.SILL, 1.5e7, 300);
        for (int i = 0; i < 400 && rig.plumbing.reservoirs().isEmpty(); i++) rig.tick(60);
        assertEquals(1, rig.plumbing.reservoirs().size());
        return rig;
    }

    @Test
    void hotRechargeHeatsTheReservoir() {
        PlumbingRig quiet = body(), fed = body();
        Reservoir r = fed.plumbing.reservoirs().get(0);
        double before = r.magma.temperatureC();
        Magma hot = new Magma(r.magma.silicaWt(), before + 150, r.magma.waterWt(), r.magma.co2Wt(), r.magma.sulfurWt(), 0);
        double source = fed.heat.budget.sourceJ;
        fed.world.finder.recharge(r, 0.2 * r.volumeM3, hot);
        double pending = r.pendingJ;
        assertTrue(pending > 0, "the recharge is hotter than the pool");
        quiet.tick(60);
        fed.tick(60);
        // the refresh put it into the cells; what waits now is the heat the excess (at the pool's enthalpy) took up as the pool warmed
        assertTrue(r.pendingJ <= 0 && -r.pendingJ < pending, "the refresh put it into the cells: " + r.pendingJ);
        assertTrue(fed.heat.budget.sourceJ - source >= pending * 0.999, "the heat field received it");
        double warmer = fed.plumbing.reservoirs().get(0).magma.temperatureC(), cooler = quiet.plumbing.reservoirs().get(0).magma.temperatureC();
        assertTrue(warmer > cooler + 1, "recharge rejuvenates: " + warmer + " against " + cooler);
    }

    @Test
    void mixingThePoolMakesNoHeat() {
        PlumbingRig rig = body();
        rig.run(5, 60);
        Reservoir r = rig.plumbing.reservoirs().get(0);
        assertTrue(r.convecting, "the pool convects");
        double before = rig.heat.energyJ() - rig.heat.budget.materialJ;
        rig.world.finder.refresh(r, 0.5);
        double after = rig.heat.energyJ() - rig.heat.budget.materialJ;
        assertEquals(before, after, 1e-6 * Math.abs(before), "a refresh moves heat between the cells and makes none");
    }
}
