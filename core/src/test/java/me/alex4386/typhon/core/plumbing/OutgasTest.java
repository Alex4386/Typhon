package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Outgassing of a reservoir takes what {@link Magma#exsolved} says is gas, in wt%, and no more. */
class OutgasTest {
    @Test
    void theOutgassedMassIsTheExsolvedWtPercentOfTheMass() {
        Magma m = new Magma(50, 1150, 5, 0.3, 0.2, 0.1);
        double pressure = 100e6, mass = 1e9, share = 0.1;
        double[] wt = new double[3], kg = new double[3];
        m.exsolved(pressure, wt);
        assertEquals(0.89, wt[0], 0.01, "5 wt% H2O over 4.11 wt% solubility at 100 MPa");
        Magma left = Plumbing.outgas(m, pressure, mass, share, kg);
        for (int i = 0; i < 3; i++) assertEquals(mass * wt[i] / 100 * share, kg[i], 1e-6 * mass);
        assertEquals(m.waterWt() - wt[0] * share, left.waterWt(), 1e-12);
        assertEquals(m.co2Wt() - wt[1] * share, left.co2Wt(), 1e-12);
        assertEquals(m.sulfurWt() - wt[2] * share, left.sulfurWt(), 1e-12);
        // mass is conserved between the melt and the gas
        assertEquals(m.waterWt() / 100 * mass, left.waterWt() / 100 * mass + kg[0], 1e-6 * mass);
    }

    @Test
    void allTheGasLeavingNeverDrivesTheVolatilesNegative() {
        Magma m = new Magma(70, 900, 6, 1, 0.1, 0.3);
        double[] kg = new double[3];
        Magma left = Plumbing.outgas(m, 1e5, 1e6, 1, kg);
        assertTrue(left.waterWt() >= 0 && left.co2Wt() >= 0 && left.sulfurWt() >= 0);
    }
}
