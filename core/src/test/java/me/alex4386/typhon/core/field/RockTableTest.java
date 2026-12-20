package me.alex4386.typhon.core.field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.platform.BlockKind;
import org.junit.jupiter.api.Test;

/** The rock mass strength rows (products plan P22a). */
class RockTableTest {
    /**
     * Hoek, Carranza-Torres &amp; Corkum 2002, sec. 7: σ_ci 50 MPa, m_i 10, GSI 45, a disturbed (D 1) slope 100 m high
     * gives φ' 27.61° and c' 0.35 MPa. The paper does not state γ; 27 kN/m³ reproduces both.
     */
    @Test
    void hoekBrownSlopeMatchesThePapersExample() {
        double[] cphi = RockTable.hoekBrownSlope(50e6, 10, 45, 1, 27e3, 100);
        assertEquals(27.61, Math.toDegrees(cphi[1]), 0.05, "φ'");
        assertEquals(0.35e6, cphi[0], 0.005e6, "c'");
    }

    /** A higher slope fits the envelope at higher stress: lower φ', higher c'. */
    @Test
    void aHigherSlopeHasLessFrictionAndMoreCohesion() {
        double[] low = RockTable.slopeStrength(BlockKind.BASALT, 100), high = RockTable.slopeStrength(BlockKind.BASALT, 1000);
        assertTrue(high[1] < low[1]);
        assertTrue(high[0] > low[0]);
        // fresh lava rock over a 1 km flank: about 49° and 9 MPa (stronger than Reid et al. 2001's 40°, 500 kPa)
        assertEquals(49, Math.toDegrees(high[1]), 2);
        assertEquals(9e6, high[0], 1.5e6);
    }

    @Test
    void looseKindsHaveNoHoekBrownStrength() {
        double[] cphi = RockTable.slopeStrength(BlockKind.SAND, 100);
        assertTrue(Double.isNaN(cphi[0]) && Double.isNaN(cphi[1]));
    }
}
