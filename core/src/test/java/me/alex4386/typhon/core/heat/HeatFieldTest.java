package me.alex4386.typhon.core.heat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

/** The heat field alone, fed by hand: conduction against its analytic solutions, and where every joule goes. */
class HeatFieldTest {
    /** 10 m cubes: one cell per block. */
    static final GeoScale CUBES = new GeoScale(10, 10, 63, 1);
    /** 40 m underground: cells of 4 × 1 × 4 blocks, 40 m cubes below the datum. */
    static final GeoScale TALL = new GeoScale(10, 40, 63, 1);
    static final double ROCK_RHO_C = 2650 * 800.0, ROCK_KAPPA = 2.5 / ROCK_RHO_C;

    static final class Rig {
        final SurfaceModel surface = new SurfaceModel(null);
        final Domains domains = new Domains();
        final ScaleDomain cubes = domains.create(0, CUBES), tall = domains.create(0, TALL);
        HeatField.DomainAt at = (x, z) -> cubes;
        final HeatField field = new HeatField(surface, domains, (x, z) -> at.at(x, z), settings(), null, null);

        Rig() {
            field.maxLagS = Double.MAX_VALUE;
        }

        void run(double toS) {
            field.step(toS, StepBudget.unlimited());
        }

        double theta(int x, int y, int z) {
            return field.temperatureC(x, y, z) - field.backgroundC(x, y, z);
        }

        /** Heats the cell of a block by {@code kelvin}, taking it for rock below its solidus. */
        void warm(int x, int y, int z, double kelvin) {
            ScaleDomain d = at.at(x, z);
            field.addJ(x, y, z, kelvin * ROCK_RHO_C * d.grid.volumeM3(y));
        }

        /**
         * What the books do not explain, as a share of everything that ever flowed: |held − booked|,
         * which must close to the precision of double, and the float rounding the books name, which
         * the caller holds under 1e-5.
         */
        double imbalance() {
            HeatBudget b = field.budget;
            double flows = Math.abs(b.sourceJ) + Math.abs(b.surfaceJ) + Math.abs(b.sourceConductedJ) + Math.abs(b.deepJ)
                    + Math.abs(b.lostToAirJ) + Math.abs(b.relaxedJ) + Math.abs(b.catchUpJ) + Math.abs(b.materialJ);
            double unexplained = Math.abs(field.energyJ() - b.expectedJ()) / flows;
            assertTrue(unexplained < 1e-9, "held " + field.energyJ() + " J against " + b.expectedJ() + " J booked");
            return unexplained + Math.abs(b.roundedJ) / flows;
        }
    }

    static SettingsLayer settings() {
        return new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);
    }

    /** erfc, Abramowitz and Stegun 7.1.26 (absolute error below 1.5e-7). */
    static double erfc(double x) {
        double a = Math.abs(x), t = 1 / (1 + 0.3275911 * a);
        double y = ((((1.061405429 * t - 1.453152027) * t + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * Math.exp(-a * a);
        return x >= 0 ? y : 2 - y;
    }

    /** A row of four sections along x, the half x < 32 warmed by 100 K, closed to everything else. */
    private static Rig stepAlongX(double speed) {
        Rig rig = new Rig();
        rig.field.halo = false;
        rig.cubes.conductionSpeed(speed);
        for (int sx = 0; sx < 4; sx++) assertNotNull(rig.field.claim(Keys.section(sx, 0, 0), rig.cubes));
        for (int x = 0; x < 32; x++) for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) rig.warm(x, y, z, 100);
        return rig;
    }

    @Test
    void aStepInTemperatureSpreadsAsTheErrorFunctionAlongX() {
        Rig rig = stepAlongX(1);
        double t = 2e9;
        rig.run(t);
        double worst = 0;
        for (int x = 0; x < 64; x++) {
            double exact = 50 * erfc((x + 0.5 - 32) * 10 / (2 * Math.sqrt(ROCK_KAPPA * t)));
            worst = Math.max(worst, Math.abs(rig.theta(x, 7, 9) - exact));
            assertEquals(rig.theta(x, 7, 9), rig.theta(x, 0, 15), 1e-3, "one-dimensional");
        }
        assertTrue(worst < 0.5, "worst departure from 50 erfc(x / 2 sqrt(kappa t)): " + worst + " K");
        assertTrue(rig.imbalance() < 1e-5, "energy: " + rig.imbalance());
        assertEquals(0, rig.field.budget.lostToAirJ + rig.field.budget.deepJ, "nothing leaves a closed box");
    }

    /**
     * A change of a sprint's pace steps nothing at once: each section ends the step it was scheduled
     * with at the old pace, no further than the change, and goes on at the new one. Over a run that
     * changes pace the result is that of the same physics in pieces: a pace of 1000 for half the time
     * after a pace of 1 is the error function at the summed κ t, and the energy closes.
     */
    @Test
    void aChangeOfPaceStepsNothingAtOnceAndKeepsThePhysics() {
        Rig rig = stepAlongX(1);
        double t1 = 1e9;
        rig.run(t1);
        long before = rig.field.steps();
        rig.field.changeSpeed(rig.cubes, () -> rig.cubes.sprint(1000));
        assertEquals(before, rig.field.steps(), "the change itself steps no section");
        double t2 = 1e6;
        rig.run(t1 + t2);
        double kt = ROCK_KAPPA * (t1 + 1000 * t2), worst = 0;
        for (int x = 0; x < 64; x++) worst = Math.max(worst, Math.abs(rig.theta(x, 7, 9) - 50 * erfc((x + 0.5 - 32) * 10 / (2 * Math.sqrt(kt)))));
        assertTrue(worst < 0.5, "worst departure across the change of pace: " + worst + " K");
        assertTrue(rig.imbalance() < 1e-5, "energy: " + rig.imbalance());
        // and back, within a budget that is spent at once: nothing is stepped in that call either
        before = rig.field.steps();
        rig.field.changeSpeed(rig.cubes, () -> rig.cubes.sprint(1));
        rig.field.step(t1 + t2 + 1, new StepBudget(0));
        assertEquals(before, rig.field.steps(), "a spent budget steps nothing");
    }

    @Test
    void conductionSpeedScalesTime() {
        // sigma = 1000 for a thousandth of the time is the same problem
        Rig fast = stepAlongX(1000);
        double t = 2e6;
        fast.run(t);
        double worst = 0;
        for (int x = 0; x < 64; x++)
            worst = Math.max(worst, Math.abs(fast.theta(x, 3, 3) - 50 * erfc((x + 0.5 - 32) * 10 / (2 * Math.sqrt(1000 * ROCK_KAPPA * t)))));
        assertTrue(worst < 0.5, "worst departure at speed 1000: " + worst + " K");
        Rig stopped = stepAlongX(0);
        stopped.run(2e9);
        assertEquals(100, stopped.theta(31, 3, 3), 1e-3, "speed 0 stops conduction");
        assertEquals(0, stopped.theta(32, 3, 3), 1e-3);
    }

    @Test
    void aStepInTemperatureSpreadsAsTheErrorFunctionAlongYInCoarseCells() {
        Rig rig = new Rig();
        rig.at = (x, z) -> rig.tall;
        rig.field.halo = false;
        for (int sy = -2; sy < 2; sy++) assertNotNull(rig.field.claim(Keys.section(0, sy, 0), rig.tall));
        assertEquals(256, rig.field.section(Keys.section(0, 0, 0)).cells(), "4 × 1 × 4 blocks to the cell");
        for (int y = -32; y < 0; y++) for (int z = 0; z < 16; z += 4) for (int x = 0; x < 16; x += 4) rig.warm(x, y, z, 100);
        double t = 3.4e10;
        rig.run(t);
        double worst = 0;
        for (int y = -32; y < 32; y++) {
            double exact = 50 * erfc((y + 0.5) * 40 / (2 * Math.sqrt(ROCK_KAPPA * t)));
            worst = Math.max(worst, Math.abs(rig.theta(6, y, 9) - exact));
            assertEquals(rig.theta(1, y, 2), rig.theta(15, y, 12), 1e-3, "one-dimensional");
        }
        assertTrue(worst < 0.5, "worst departure along y: " + worst + " K");
        // the geotherm under it is untouched: the field conducts the departure from it
        assertTrue(rig.field.backgroundC(0, -32, 0) > rig.field.backgroundC(0, 31, 0) + 60, "a geotherm of 30 K/km over 2.5 km");
        assertTrue(rig.imbalance() < 1e-5, "energy: " + rig.imbalance());
    }

    @Test
    void theGeothermIsSteadyAndCostsNothing() {
        Rig rig = new Rig();
        assertNotNull(rig.field.claim(Keys.section(0, 0, 0), rig.cubes));
        assertNotNull(rig.field.claim(Keys.section(0, 3, 0), rig.cubes));
        double deep = rig.field.temperatureC(3, 0, 3), shallow = rig.field.temperatureC(3, 62, 3);
        // the top of the ground is 10 m over the datum: 6.5 K/km colder than there
        assertEquals(15 - 0.0065 * 10 + 0.03 * 635, deep, 1e-3, "15 °C at the datum and 30 K/km under the surface");
        assertEquals(15 - 0.0065 * 10 + 0.03 * 15, shallow, 1e-3);
        rig.run(1e12);
        assertEquals(0, rig.field.sectionCount(), "sections at their background are freed");
        assertEquals(0, rig.field.budget.relaxedJ + rig.field.budget.lostToAirJ, "and held nothing");
        assertEquals(deep, rig.field.temperatureC(3, 0, 3), 1e-3, "the background is what the field reads where it holds nothing");
        assertEquals(0, rig.cubes.sections());
    }

    @Test
    void everyJouleIsBookedAcrossRatesDomainsTheDatumAndTheSurface() {
        Rig rig = new Rig();
        rig.at = (x, z) -> x < 0 ? rig.tall : rig.cubes;
        rig.cubes.conductionSpeed(1000);
        rig.tall.conductionSpeed(1000);
        // ground up to Y 80, above the datum, where a block is 10 m high in both domains
        for (int x = -62; x < 64; x += 4) for (int z = -62; z < 64; z += 4) rig.surface.observe(x, z, 80, false);
        rig.warm(2, 70, 5, 600);
        rig.warm(2, 60, 5, 600);
        rig.warm(-3, 61, 5, 400);
        rig.warm(-3, 78, 5, 400);
        double before = rig.field.energyJ();
        assertEquals(rig.field.budget.sourceJ, before, before * 1e-6);
        int rates = 0;
        for (int i = 1; i <= 50; i++) {
            rig.run(i * 2e5);
            byte low = Byte.MAX_VALUE, high = Byte.MIN_VALUE;
            for (int sx = -3; sx < 3; sx++) for (int sy = 2; sy < 6; sy++) for (int sz = -2; sz < 3; sz++) {
                HeatSection sec = rig.field.section(Keys.section(sx, sy, sz));
                if (sec == null) continue;
                low = (byte) Math.min(low, sec.rate);
                high = (byte) Math.max(high, sec.rate);
            }
            rates = Math.max(rates, high - low);
            assertTrue(rig.imbalance() < 1e-5, "energy after " + i * 2e5 + " s: " + rig.imbalance());
        }
        assertTrue(rates >= 2, "sections step at different rates: " + rates);
        assertTrue(rig.field.sectionCount() > 8, "the heat reached other sections: " + rig.field.sectionCount());
        assertTrue(rig.theta(-1, 61, 5) > 0.5 && rig.theta(0, 61, 5) > 0.5, "and crossed the seam between the domains");
        assertTrue(rig.field.budget.lostToAirJ > 0.01 * rig.field.budget.sourceJ, "the surface lost heat to the air");
        assertTrue(rig.field.energyJ() < before);
        // 2:1 grading: neighbours never differ by more than one rate class
        for (int sx = -3; sx < 3; sx++) for (int sy = 2; sy < 6; sy++) for (int sz = -2; sz < 3; sz++) {
            HeatSection sec = rig.field.section(Keys.section(sx, sy, sz));
            if (sec == null) continue;
            for (HeatSection nb : sec.link) if (nb != null) assertTrue(Math.abs(nb.rate - sec.rate) <= 1, "graded");
        }
    }

    @Test
    void aHaloGrowsWhereItIsHotAndRelaxedSectionsAreFreed() {
        Rig rig = new Rig();
        rig.cubes.conductionSpeed(1000);
        rig.warm(15, 8, 8, 250); // at the +x face of its section; spread over a thousand cells it is under the freeing limit
        assertEquals(1, rig.field.sectionCount(), "only the touched section");
        rig.run(1e4);
        assertNotNull(rig.field.section(Keys.section(1, 0, 0)), "the section behind the hot face exists");
        assertNull(rig.field.section(Keys.section(-1, 0, 0)), "the one behind a cold face does not");
        int most = 0;
        for (int i = 1; i <= 2000 && rig.field.sectionCount() > 0; i++) {
            rig.run(1e4 + i * 1e5);
            most = Math.max(most, rig.field.sectionCount());
        }
        assertEquals(0, rig.field.sectionCount(), "all relaxed and freed (most at once: " + most + ")");
        assertEquals(rig.field.allocated(), rig.field.freed());
        assertEquals(0, rig.cubes.sections(), "no domain reference is left");
        assertEquals(rig.field.budget.sourceJ, rig.field.budget.relaxedJ, rig.field.budget.sourceJ * 1e-5, "what they held is booked");
        assertEquals(Double.POSITIVE_INFINITY, rig.field.nextDueS(), "and nothing is due");
    }

    @Test
    void anAureoleKeepsItsPeakAfterItCooled() {
        Rig rig = new Rig();
        rig.cubes.conductionSpeed(1000);
        rig.warm(8, 8, 8, 700);
        double peak = rig.field.temperatureC(8, 8, 8);
        assertTrue(peak > HeatField.AUREOLE_C);
        for (int i = 1; i <= 3000 && rig.field.sectionCount() > 1; i++) rig.run(i * 1e5);
        assertEquals(1, rig.field.sectionCount(), "the section with the aureole stays, its halo is freed");
        rig.run(4e8);
        assertEquals(peak, rig.field.peakC(8, 8, 8), 1e-3);
        assertEquals(rig.field.backgroundC(8, 8, 8), rig.field.temperatureC(8, 8, 8), 1e-3, "cold again");
        assertEquals(0, rig.field.energyJ(), "and nothing left to conduct");
        assertEquals(rig.field.budget.sourceJ, rig.field.budget.relaxedJ, rig.field.budget.sourceJ * 1e-5);
    }

    @Test
    void aSectionLeftBehindIsCaughtUpInClosedFormAndAFedOneSkipsAloud() {
        Rig rig = new Rig();
        rig.field.halo = false;
        rig.field.maxLagS = 600;
        HeatSection sec = rig.field.claim(Keys.section(0, 0, 0), rig.cubes);
        for (int x = 4; x < 12; x++) for (int y = 4; y < 12; y++) for (int z = 4; z < 12; z++) rig.warm(x, y, z, 200);
        // stepped as the clock runs: nothing is behind
        double t = 0;
        for (int i = 0; i < 4000; i++) rig.run(t += 1e5);
        assertEquals(0, rig.field.caughtUp());
        assertEquals(0, rig.field.stats().skippedS());
        double held = rig.field.energyJ(), jump = 3e9;
        rig.run(t + jump);
        assertTrue(rig.field.caughtUp() > 0, "not stepped through 3e9 s");
        // the slowest mode of the 160 m box the lone section is
        double gap = rig.field.steppedToS(sec) - t;
        double factor = Math.exp(-ROCK_KAPPA * Math.PI * Math.PI * gap * 3 / (160.0 * 160.0));
        assertTrue(Math.abs(gap - jump) < 16 * sec.stepS(), "caught up to the clock");
        assertEquals(held * factor, rig.field.energyJ(), held * 2e-3);
        assertEquals(held - rig.field.energyJ(), rig.field.budget.catchUpJ, held * 1e-6, "booked as gone");
        assertTrue(rig.imbalance() < 1e-5);
        assertEquals(0, rig.field.stats().skippedS(), "time caught up is not time skipped");
        // a section something feeds is not decayed: the time is given up and counted
        rig.warm(8, 8, 8, 50);
        double before = rig.field.energyJ();
        rig.run(t + 2 * jump);
        assertTrue(rig.field.stats().skippedS() > 0.9 * jump, "skipped: " + rig.field.stats().skippedS());
        assertEquals(before, rig.field.energyJ(), before * 1e-5, "nothing was taken from it");
    }

    @Test
    void theBottomIsHeldHotInsideAFootprintAndAtItsBackgroundOutside() {
        Rig rig = new Rig();
        rig.field.halo = false;
        rig.cubes.conductionSpeed(1000);
        rig.field.bottomY(() -> 0);
        rig.field.bottom((x, z) -> x < 8 ? 600 : Double.NaN);
        assertNull(rig.field.claim(Keys.section(0, -1, 0), rig.cubes), "no section under the melt-source level");
        HeatSection sec = rig.field.claim(Keys.section(0, 0, 0), rig.cubes);
        sec.touched = true; // as a plumbing engine keeps the sections of its source awake
        double background = rig.field.backgroundC(2, 0, 2);
        for (int i = 1; i <= 200; i++) {
            rig.run(i * 1e6);
            sec.touched = true;
        }
        double inside = rig.field.temperatureC(2, 0, 2), outside = rig.field.temperatureC(14, 0, 14);
        assertTrue(inside > 500 && inside < 600, "held near 600 °C inside the footprint: " + inside);
        assertTrue(outside < background + 0.5 * (inside - background), "and near its background outside: " + outside + " against " + background);
        assertTrue(rig.field.temperatureC(2, 6, 2) > rig.field.backgroundC(2, 6, 2) + 50, "the heat rises into the crust");
        assertTrue(rig.field.temperatureC(2, 6, 2) < inside);
        assertTrue(rig.field.budget.sourceConductedJ > 0 && rig.field.budget.deepJ > 0, "in through the footprint, out beside it");
        // near the steady state a step changes a cell by less than float resolves: the books say how much that was
        assertTrue(rig.imbalance() < 1e-4, "energy: " + rig.imbalance());
        assertTrue(rig.field.peakC(2, 0, 2) >= inside - 1e-3, "the aureole remembers its peak");
    }

    @Test
    void theWholeFootprintConductsFromTheStartAndItsSectionsAreMadeWithinTheBudget() {
        Rig rig = new Rig();
        rig.at = (x, z) -> rig.tall; // 40 m cells of 4 × 1 × 4 blocks under the datum
        rig.field.halo = false;
        rig.tall.conductionSpeed(1000);
        rig.field.bottomY(() -> 0);
        double cx = 8, cz = 8, r = 40;
        rig.field.bottom(new HeatField.Bottom() {
            @Override
            public double temperatureC(int x, int z) {
                double dx = x - cx, dz = z - cz;
                return dx * dx + dz * dz <= r * r ? 900 : Double.NaN;
            }

            @Override
            public void footprints(HeatField.Footprints out) {
                out.disc(cx, cz, r);
            }
        });
        // a small budget of units: the pass takes several steps
        int passSteps = 0;
        double t = 0;
        do {
            rig.field.step(t += 1e5, StepBudget.ofUnits(40));
            passSteps++;
        } while (rig.field.covering() && passSteps < 1000);
        assertFalse(rig.field.covering(), "the pass ended");
        assertTrue(passSteps > 2, "and took several steps: " + passSteps);
        // every section column with a cell centre in the disc, and no other
        int expected = 0;
        for (int sx = -4; sx <= 4; sx++) for (int sz = -4; sz <= 4; sz++) {
            boolean in = false;
            for (int x = 2; x < 16 && !in; x += 4) for (int z = 2; z < 16 && !in; z += 4) {
                double dx = (sx << 4) + x - cx, dz = (sz << 4) + z - cz;
                in = dx * dx + dz * dz <= r * r;
            }
            if (in) expected++;
            assertEquals(in, rig.field.heldSection(Keys.section(sx, 0, sz)) != null, "section " + sx + ", " + sz);
        }
        assertEquals(expected, rig.field.coverAllocated());
        assertEquals(expected, rig.field.sectionCount(), "nothing else");
        // they are fed, not freed: the base heats across the whole disc
        for (int i = 1; i <= 20; i++) rig.run(t + i * 1e6);
        for (int sx = -2; sx <= 2; sx++) for (int sz = -2; sz <= 2; sz++)
            assertTrue(rig.theta((sx << 4) + 8, 0, (sz << 4) + 8) > 50, "warmed at " + sx + ", " + sz);
        assertEquals(0, rig.field.freed());
        assertTrue(rig.field.budget.sourceConductedJ > 0);
        assertTrue(rig.imbalance() < 1e-5, "energy: " + rig.imbalance());
        // an unchanged footprint starts no new pass
        rig.run(t + 3e7);
        assertFalse(rig.field.covering());
        assertEquals(expected, rig.field.coverAllocated());
    }

    @Test
    void aSurfaceThatWasAssumedWronglyIsCorrectedAndItsEnergyBooked() {
        Rig rig = new Rig();
        rig.cubes.conductionSpeed(1000);
        // nothing observed: the ground is taken to reach the datum
        rig.warm(6, 60, 6, 300);
        rig.warm(6, 30, 6, 300);
        rig.run(2e4);
        assertEquals(BlockKind.ROCK, rig.field.material(6, 60, 6));
        assertTrue(rig.theta(6, 60, 6) > 20);
        double lostBefore = rig.field.budget.lostToAirJ;
        // the columns are seen: the ground ends at Y 40
        for (int x = 2; x < 16; x += 4) for (int z = 2; z < 16; z += 4) rig.surface.observe(x, z, 40, false);
        rig.run(2.5e4);
        assertEquals(BlockKind.AIR, rig.field.material(6, 60, 6), "what was taken for rock is air");
        assertEquals(0, rig.theta(6, 60, 6), 1e-6);
        assertTrue(rig.field.budget.lostToAirJ > lostBefore + 0.3 * rig.field.budget.sourceJ, "what it held went to the air, on the books");
        assertTrue(rig.theta(6, 30, 6) > 5, "the rock that is there keeps its heat");
        assertEquals(15 + 0.03 * 105, rig.field.backgroundC(6, 30, 6), 1e-3, "the geotherm starts at the surface that is there");
        assertTrue(rig.imbalance() < 1e-5, "energy: " + rig.imbalance());
    }

    @Test
    void anObservedSectionTakesItsRocksAndKeepsItsTemperatures() {
        Rig rig = new Rig();
        rig.at = (x, z) -> rig.tall;
        rig.field.halo = false;
        HeatSection sec = rig.field.claim(Keys.section(0, 0, 0), rig.tall);
        rig.warm(4, 5, 8, 250);
        rig.warm(12, 5, 8, 250);
        double before = rig.field.temperatureC(4, 5, 8), held = rig.field.energyJ();
        byte[] kinds = new byte[4096];
        Arrays.fill(kinds, (byte) BlockKind.BASALT.ordinal());
        // the cell of (12..15, 5, 8..11): nine of sixteen blocks are air, so it is a cave
        for (int i = 0; i < 9; i++) kinds[Keys.local(12 + (i & 3), 5, 8 + (i >> 2))] = (byte) BlockKind.AIR.ordinal();
        // the cell of (8..11, 5, 8..11): seven of sixteen are air, the rest sand and basalt: the commoner rock
        for (int i = 0; i < 16; i++)
            kinds[Keys.local(8 + (i & 3), 5, 8 + (i >> 2))] = (byte) (i < 7 ? BlockKind.AIR : i < 12 ? BlockKind.SAND : BlockKind.BASALT).ordinal();
        assertTrue(!sec.materialVerified());
        rig.field.sectionObserved(sec.key, kinds);
        assertTrue(sec.materialVerified());
        assertEquals(BlockKind.BASALT, rig.field.material(4, 5, 8));
        assertEquals(BlockKind.AIR, rig.field.material(12, 5, 8));
        assertEquals(BlockKind.SAND, rig.field.material(8, 5, 8));
        assertEquals(before, rig.field.temperatureC(4, 5, 8), 1e-3, "the same temperature in another rock");
        assertTrue(rig.field.budget.materialJ != 0 && rig.field.energyJ() != held, "another heat capacity: the difference is booked");
        assertTrue(rig.field.budget.lostToAirJ > 0, "what the cave was thought to hold went to the air");
        assertTrue(rig.imbalance() < 1e-5, "energy: " + rig.imbalance());
        // a block changes: one flag, and the section waits for a new read
        rig.field.blockChanged(4, 5, 8);
        assertTrue(!sec.materialVerified());
    }

    @Test
    void theResultDoesNotDependOnHowOftenTheFieldIsStepped() {
        double[][] results = new double[2][];
        for (int run = 0; run < 2; run++) {
            Rig rig = new Rig();
            rig.cubes.conductionSpeed(1000);
            rig.warm(8, 8, 8, 500);
            rig.warm(15, 8, 3, 300);
            int calls = run == 0 ? 1 : 100;
            for (int i = 1; i <= calls; i++) rig.run(2e6 * i / calls);
            double[] out = new double[65];
            for (int x = -16; x < 48; x++) out[x + 16] = rig.field.temperatureC(x, 8, 8);
            out[64] = rig.field.energyJ();
            results[run] = out;
        }
        for (int i = 0; i < 64; i++) assertEquals(results[0][i], results[1][i], 1e-9, "cell " + i);
        assertEquals(results[0][64], results[1][64], results[0][64] * 1e-12);
    }

    @Test
    void heatOfMeltingIsHeldAsEnthalpy() {
        Rig rig = new Rig();
        rig.field.halo = false;
        rig.field.claim(Keys.section(0, 0, 0), rig.cubes);
        double background = rig.field.backgroundC(8, 8, 8);
        // enough to bring cold rock to 2000 °C if nothing melted
        rig.warm(8, 8, 8, 2000 - background);
        double t = rig.field.temperatureC(8, 8, 8);
        assertTrue(t > 900 && t < 1700, "part of it is latent heat: " + t + " °C");
        assertEquals(t, rig.field.peakC(8, 8, 8), 1e-3);
        assertTrue(rig.imbalance() < 1e-6);
    }

    @Test
    void heatOnTheSurfaceGoesToTheTopRockCellAndHeatWithoutGeometryIsRejected() {
        Rig rig = new Rig();
        rig.field.addSurfaceHeat(5, 5, 1e9);
        assertTrue(rig.theta(5, 63, 5) > 0, "the top cell of the column took it");
        assertEquals(1e9, rig.field.budget.surfaceJ);
        rig.field.addJ(5, 200, 5, 1e9); // far above the ground: the same cell
        assertEquals(2e9, rig.field.energyJ(), 2e3);
        rig.at = (x, z) -> null;
        rig.field.addJ(500, 10, 500, 1e9);
        rig.field.addSurfaceHeat(500, 500, 1e9);
        assertEquals(2e9, rig.field.budget.rejectedJ, "no geometry, no place: said, not lost silently");
        assertNull(rig.field.section(Keys.sectionOf(500, 10, 500)));
        assertTrue(rig.imbalance() < 1e-6);
    }

    /** A deposit's heat (P11, the first caller) goes into the enthalpy of the column's top rock cell, joule for joule. */
    @Test
    void surfaceHeatRaisesTheTopCellsEnthalpyByTheJoulesGiven() {
        Rig rig = new Rig();
        rig.field.addSurfaceHeat(5, 5, 1e9); // the section is made
        HeatSection sec = rig.field.section(Keys.sectionOf(5, 63, 5));
        assertNotNull(sec, "the top cell's section");
        int i = sec.domain.grid.cell(5, 63, 5);
        double vol = sec.vol[i / sec.domain.grid.layer], h0 = sec.h[i], e0 = rig.field.energyJ(sec), r0 = rig.field.budget.roundedJ;
        double joules = 3.7e10;
        rig.field.addSurfaceHeat(5, 5, joules);
        double rounded = rig.field.budget.roundedJ - r0;
        assertEquals(joules, (sec.h[i] - h0) * vol + rounded, 1e-9 * joules, "the top cell took the joules, less the float rounding the books name");
        assertTrue(Math.abs(rounded) < 1e-6 * joules, "rounding " + rounded);
        assertEquals(joules, rig.field.energyJ(sec) - e0, 1e-6 * joules, "and no other cell");
    }
}
