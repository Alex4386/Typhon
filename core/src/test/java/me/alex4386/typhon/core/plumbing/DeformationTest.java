package me.alex4386.typhon.core.plumbing;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeformationTest {
    private static final double NU = 0.25, DEPTH = 3000, DV = 1e7, SCALE = 10;

    /** Mogi (1958): uz = (1 − ν) ΔV d / (π (d² + r²)^(3/2)), ur = the same with r for d. */
    @Test
    void aPointSourceGivesTheMogiField() {
        Deformation d = new Deformation(null);
        d.mogi(8, 8, DEPTH, DV, NU, SCALE);
        double[] u = new double[3];
        d.vector(8, 8, u);
        double peak = (1 - NU) * DV / (Math.PI * DEPTH * DEPTH);
        assertEquals(peak, u[2], peak * 1e-5);
        assertEquals(0, u[0], peak * 1e-6);
        assertEquals(0, u[1], peak * 1e-6);
        assertEquals(peak, d.upM(3, 12), peak * 1e-5, "one value per column of 16 blocks");

        // 20 cells east: r = 3200 m
        d.vector(8 + 320, 8, u);
        double r = 3200, q = Math.pow(DEPTH * DEPTH + r * r, 1.5), c = (1 - NU) * DV / Math.PI;
        assertEquals(c * DEPTH / q, u[2], peak * 1e-5);
        assertEquals(c * r / q, u[0], peak * 1e-5);
        assertEquals(0, u[1], peak * 1e-6);
        // north is −z
        d.vector(8, 8 + 320, u);
        assertEquals(-c * r / q, u[1], peak * 1e-5);

        // the uplift at the source's depth away is 2^(-3/2) of the peak
        Deformation e = new Deformation(null);
        e.mogi(8, 8, 3200, DV, NU, SCALE);
        assertEquals(Math.pow(2, -1.5), e.upM(8 + 320, 8) / e.upM(8, 8), 1e-5);
    }

    @Test
    void sourcesAddAndAWithdrawalUndoesAnInflation() {
        Deformation d = new Deformation(null);
        d.mogi(8, 8, DEPTH, DV, NU, SCALE);
        d.mogi(8, 8, DEPTH, DV, NU, SCALE);
        double twice = d.upM(8, 8);
        assertEquals(2 * (1 - NU) * DV / (Math.PI * DEPTH * DEPTH), twice, twice * 1e-5);
        d.mogi(8, 8, DEPTH, -2 * DV, NU, SCALE);
        assertEquals(0, d.upM(8, 8), twice * 1e-6);
        assertEquals(0, d.upM(200, -90), twice * 1e-6);
    }

    /** An opening dike pushes its walls apart, lifts the ground beside it and drops it over its top. */
    @Test
    void aDikeSpreadsItsFlanksAndSinksItsCrest() {
        Deformation d = new Deformation(null);
        // strike along x, 4 km long, from 500 m to 4 km down, 2 m open
        d.dike(8, 8, 0, 4000, 500, 4000, 2, SCALE);
        double[] north = new double[3], south = new double[3], over = new double[3];
        d.vector(8, 8 - 160, north);
        d.vector(8, 8 + 160, south);
        d.vector(8, 8, over);
        assertTrue(north[1] > 0 && south[1] < 0, "the flanks move apart");
        assertEquals(north[1], -south[1], Math.abs(north[1]) * 1e-4);
        assertEquals(north[2], south[2], Math.abs(north[2]) * 1e-4);
        assertTrue(north[2] > over[2], "a trough over the dike between two flanks that rose");
        assertTrue(Math.abs(north[0]) < 1e-6 * Math.abs(north[1]), "no motion along the strike at its middle");
        // far beyond its ends there is nothing
        d.vector(8 + 16 * 400, 8 - 160, north);
        assertEquals(0, north[1], 1e-9);
    }
}
