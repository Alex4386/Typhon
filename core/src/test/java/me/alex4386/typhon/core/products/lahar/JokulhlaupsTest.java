package me.alex4386.typhon.core.products.lahar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.plumbing.SubglacialVault;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.settings.GeoScale;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/** A vault's meltwater in a world (products P26e): held in the closed low of Shreve's potential, flooded out when the seal floats. */
class JokulhlaupsTest {
    static final GeoScale SCALE = new GeoScale(10, 40, 63, 1);

    /** A gaussian basin in the bed under an ice dome 2.4 km across, at 10 m a block: the analytic dome of JokulhlaupTest in blocks. */
    static final class World implements Jokulhlaups.World {
        double clock;

        static double r(int x, int z) {
            return Math.hypot(x + 0.5, z + 0.5) * SCALE.metresPerBlock();
        }

        int bedTop(int x, int z) {
            double r = r(x, z);
            return 100 + (int) Math.round(-300 * Math.exp(-r * r / (1200.0 * 1200)) / 10);
        }

        @Override
        public double clockS() {
            return clock;
        }

        @Override
        public int floorY(int x, int z) {
            double r = r(x, z);
            if (r >= 2400) return bedTop(x, z);
            return Math.max(bedTop(x, z), 100 + (int) Math.round((500 - 0.02 * r * r / 4800) / 10));
        }

        @Override
        public int frozen(int x, int z) {
            return floorY(x, z) - bedTop(x, z) << 16;
        }
    }

    @Test
    void aVaultsWaterStaysTillTheSealFloatsThenFloodsToTheMargin() {
        World w = new World();
        Solvers solvers = new Solvers(Runnable::run);
        ApplyQueue queue = new ApplyQueue();
        Jokulhlaups j = new Jokulhlaups(solvers, w);
        List<Lahars.Melt> melts = new ArrayList<>();
        j.lahars(melts::add);
        List<Jokulhlaups.Flood> told = new ArrayList<>();
        j.events(told::add);
        SubglacialVault v = new SubglacialVault(1e6);
        double melt = 50, step = 600, added = 0, capacity = Double.NaN;
        boolean flooded = false;
        for (int i = 0; i < 6 * 24 * 40; i++) {
            w.clock += step;
            if (w.clock < 20 * 86400) {
                v.waterKg += melt * step * 1000;
                added += melt * step * 1000;
            }
            j.vault(0, 0, v, SCALE);
            j.step(w.clock, StepBudget.unlimited());
            solvers.step(StepBudget.unlimited(), queue);
            queue.drain(StepBudget.unlimited());
            Jokulhlaup.Lake lake = j.lake(0, 0);
            if (lake == null) continue;
            capacity = lake.capacityM3();
            if (!flooded && !lake.flooding) assertTrue(v.waterKg / 1000 <= capacity * 1.001 + melt * step, "held below flotation");
            flooded |= lake.flooding;
        }
        Jokulhlaup.Basin b = j.basin(0, 0);
        assertNotNull(b);
        assertTrue(b.holds(), "the vent lies in a closed low");
        assertTrue(flooded && j.floods >= 1, "it flooded");
        assertTrue(j.sealed + j.emptied >= 1, "and ended");
        // each flood's start is told once (products P26f), from the vent, with the lake as it floated, out at the margin
        assertEquals(j.floods, told.size());
        for (Jokulhlaups.Flood f : told) {
            assertTrue(f.x() == 0 && f.z() == 0 && f.lakeM3() > 0, f.toString());
            assertTrue(Math.abs(Math.hypot(f.marginX() + 2, f.marginZ() + 2) * SCALE.metresPerBlock() - 2400) < 120, f.toString());
        }
        Jokulhlaups.Seen seen = j.near(30, -20);
        assertNotNull(seen, "the vault is seen from near it");
        assertEquals(v.waterKg / 1000, seen.waterM3(), 1e-9);
        assertNull(j.near(4000, 0), "and not from far off");
        double handed = 0;
        for (Lahars.Melt m : melts) handed += m.totalM3();
        System.out.printf("capacity %.3g m3; %d floods (%d sealed, %d emptied), %.3g m3 drained, %.3g handed in %d melts; peak %.0f m3/s%n",
                capacity, j.floods, j.sealed, j.emptied, j.drainedM3, handed, melts.size(), j.lake(0, 0).peakM3PerS);
        assertEquals(added, v.waterKg + v.drainedKg, 1e-9 * added, "the vault's books");
        assertEquals(v.drainedKg / 1000, handed, 1e-9 * handed, "all of it handed to the lahars");
        int b4 = LaharLayer.BLOCKS_PER_CELL;
        for (Lahars.Melt m : melts)
            for (int k = 0; k < m.x().length; k++) {
                double r = Math.hypot(m.x()[k] + b4 / 2.0, m.z()[k] + b4 / 2.0) * SCALE.metresPerBlock();
                assertTrue(Math.abs(r - 2400) < 120, "at the ice's margin: " + r);
            }
    }
}
