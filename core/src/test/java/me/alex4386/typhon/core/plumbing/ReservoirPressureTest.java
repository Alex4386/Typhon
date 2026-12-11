package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A reservoir's pressure against what its cavity stores, with exsolved gas in it. */
class ReservoirPressureTest {
    private static Reservoir gassy(double depthM) {
        Reservoir r = new Reservoir(1);
        r.volumeM3 = 1e9;
        r.magma = new Magma(70, 850, 5, 0);
        r.lithostaticPa = 2700 * Magma.GRAVITY * depthM;
        r.settleAt(5e6);
        return r;
    }

    /** The capacity is d(excess)/dP of the state equation, so what the conduit integrator books is what the cavity lost. */
    @Test
    void theCapacityIsWhatLeavesPerPascal() {
        for (double depth : new double[] {1000, 3000, 6000}) {
            Reservoir r = gassy(depth);
            double start = r.excessM3, booked = 0;
            for (int i = 0; i < 100; i++) {
                double p = r.overpressurePa(), change = -1e4;
                booked += r.capacityM3PerPa() * change;
                r.overpressurePa(p + change);
            }
            assertEquals(booked, r.excessM3 - start, 1e-9 * Math.abs(booked), "the books close at " + depth + " m");
            assertEquals(5e6 - 1e6, r.overpressurePa(), 1e3, "and the pressure lands where it was put at " + depth + " m");

            // the derivative of the exact state
            Reservoir a = gassy(depth), b = gassy(depth);
            a.settleAt(5e6 + 1e3);
            b.settleAt(5e6 - 1e3);
            double exact = (a.excessM3 - b.excessM3) / 2e3, capacity = gassy(depth).capacityM3PerPa();
            assertEquals(exact, capacity, 1e-3 * exact, "at " + depth + " m");
            assertTrue(capacity >= r.volumeM3 * r.compressibilityPerPa);
        }
    }
}
