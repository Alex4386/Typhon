package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The lava shield's spread and shape on flat ground: Huppert 1982's constant-flux current (products plan P8). */
class EdificeTest {
    @Test
    void theShapesVolumeGivesHuppertsFrontConstant() {
        // R = ξ_N (g Q³/3ν)^{1/8} t^{1/2} with ξ_N = (2π ∫ zψ dz)^{−3/8}: Huppert's eq. 3.6 has 0.715
        assertEquals(Edifice.HUPPERT_FLUX, Math.pow(Edifice.FLUX_SHAPE.volume, -3.0 / 8), 1e-3);
    }

    @Test
    void theShapeIsTheConstantFluxCurrentThickestWhereItIsFed() {
        assertEquals(0, Edifice.profile(1, 1));
        assertEquals(0, Edifice.profile(2, 1));
        double last = Double.POSITIVE_INFINITY;
        for (double z = 1e-5; z < 1; z += 1e-3) {
            double psi = Edifice.profile(z, 1);
            assertTrue(psi > 0 && psi < last, "thins outwards at " + z);
            last = psi;
        }
        // near the front the first term of the expansion, (3(1 − z)/2)^{1/3} (Huppert's eq. 2.27)
        for (double z : new double[] {0.999, 0.995, 0.99}) {
            assertEquals(Math.cbrt(1.5 * (1 - z)), Edifice.profile(z, 1), 0.01 * Math.cbrt(1.5 * (1 - z)), "front at " + z);
        }
        // continuous where the grid hands over, at both ends
        double n = 1024;
        assertEquals(Edifice.profile(1 / n - 1e-9, 1), Edifice.profile(1 / n + 1e-9, 1), 1e-6);
        assertEquals(Edifice.profile(1 - 1 / n - 1e-9, 1), Edifice.profile(1 - 1 / n + 1e-9, 1), 1e-6);
        // fed at the centre it is thicker there than a fixed volume's (1 − z²)^{1/3}, which is flat-topped
        double fedRatio = Edifice.profile(0.1, 1) / Edifice.profile(0.9, 1);
        double fixedRatio = Math.cbrt(1 - 0.01) / Math.cbrt(1 - 0.81);
        assertTrue(fedRatio > 1.2 * fixedRatio, fedRatio + " against " + fixedRatio);
        // ψ⁴ grows as −ln z at the vent: finite but rising
        assertTrue(Edifice.profile(1e-4, 1) > Edifice.profile(1e-2, 1));
        assertTrue(Double.isFinite(Edifice.profile(0, 1)));
    }

    @Test
    void lavaSpreadsAsTheSquareRootOfTime() {
        double r1 = Edifice.spreadRadiusM(10, 100, 2600, 3600), r4 = Edifice.spreadRadiusM(10, 100, 2600, 4 * 3600);
        assertEquals(2 * r1, r4, 1e-9 * r4);
        // 10 m³/s of 100 Pa s basalt for an hour: 0.715 (9.81·1000 / (3·100/2600))^{1/8} · 60
        double nu = 100.0 / 2600;
        assertEquals(0.715 * Math.pow(9.81 * 1000 / (3 * nu), 0.125) * 60, r1, 0.01 * r1);
    }
}
