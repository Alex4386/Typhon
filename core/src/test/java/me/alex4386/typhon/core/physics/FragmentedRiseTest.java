package me.alex4386.typhon.core.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The mixture's rise from the fragmentation level ({@link FragmentedRise}), against Wilson &amp; Head 1981 (fig. 7b) and
 * Wilson, Parfitt &amp; Head 1995 (Table 3, no pond): water gas at 1400 K, ρ_l 2800 kg/m³, P_a 0.1 MPa, the gas filling 75 % at
 * the fragmentation level and the pressure lithostatic over it (crust 2900 kg/m³), as their main-phase solutions take it.
 */
class FragmentedRiseTest {
    static final double RT = 8.3145 * 1400 / 0.018, RHO = 2800, PA = 1e5, GAS_VISCOSITY = 3e-5;

    /** Fountain height (m) of a slot 1 m long carrying {@code perMetre}, or a pipe carrying {@code kgPerS} where not a slot. */
    static double fountain(double kgPerS, double gasWt, boolean slot) {
        double n = gasWt / 100;
        double frag = n * RT * RHO / (3 * (1 - n));
        double u = FragmentedRise.ventSpeedMPerS(0.3, kgPerS, n, RT, RHO, frag, PA, 2900, slot ? 1 : 0, GAS_VISCOSITY);
        return u * u / (2 * Magma.GRAVITY);
    }

    @Test
    void aWideFlowGetsTheEnergyEquationsSpeed() {
        // at a rate no wall can slow, eq. 1 integrates to u² = u₀² + 2 [n R T ln(P_f / P_a) + (1 − n)(P_f − P_a) / ρ_l − g h]
        double n = 0.003, frag = n * RT * RHO / (3 * (1 - n)), depth = (frag - PA) / (2900 * Magma.GRAVITY), u0 = 2;
        double u = FragmentedRise.ventSpeedMPerS(u0, 1e12, n, RT, RHO, frag, PA, 2900, 0, GAS_VISCOSITY);
        double expected = Math.sqrt(u0 * u0 + 2 * (n * RT * Math.log(frag / PA) + (1 - n) * (frag - PA) / RHO - Magma.GRAVITY * depth));
        assertEquals(expected, u, 1e-3 * expected);
    }

    @Test
    void aFissuresFountainIsLowerAtALowerRatePerMetreAsTheirTable3() {
        // WPH Table 3, no pond: 0.3 wt% 129.9, 220.4, 363.7 m at 1e2, 1e3, 1e4 kg/s/m; 0.1 wt% 39.3 m at 1e2; 0.03 wt% 6.9 m
        double low = fountain(1e2, 0.3, true), mid = fountain(1e3, 0.3, true), high = fountain(1e4, 0.3, true);
        System.out.printf("fissure, 0.3 wt%%: %.1f, %.1f, %.1f m at 1e2, 1e3, 1e4 kg/s/m; 0.1 wt%%: %.1f m; 0.03 wt%%: %.1f m at 1e2%n", low, mid,
                high, fountain(1e2, 0.1, true), fountain(1e2, 0.03, true));
        assertTrue(low < mid && mid < high, "lower at a lower rate per metre");
        // where the wall takes most, the table's low end, within a quarter (flag: their gas exsolves on the way up, ours is
        // all out from the fragmentation level)
        assertEquals(129.9, low, 0.25 * 129.9);
        assertEquals(39.3, fountain(1e2, 0.1, true), 0.25 * 39.3);
        assertEquals(6.9, fountain(1e2, 0.03, true), 0.25 * 6.9);
    }

    @Test
    void aPipeLosesLittleToItsWall() {
        // a pipe of the same rate is wider than a fissure's metre: its fountain is near the frictionless one
        double wide = fountain(1e12, 0.3, false), pipe = fountain(1e4, 0.3, false);
        assertTrue(pipe > 0.8 * wide && pipe < wide, pipe + " against " + wide);
    }
}
