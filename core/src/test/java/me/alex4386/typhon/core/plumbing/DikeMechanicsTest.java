package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The closed forms the dike and sill code is built from, each against its own limiting case. */
class DikeMechanicsTest {
    /** No volatiles: its bulk density is its density at every pressure. */
    private static final Magma DRY = new Magma(50, 1200, 0, 0, 0, 0);
    private static final double G = CrustColumn.GRAVITY, KC = 1e8;

    @Test
    void buoyancyOfADryColumnInUniformRockIsTheDensityContrastTimesHeight() {
        CrustColumn crust = CrustColumn.uniform(0, BlockKind.DENSE_ROCK);
        double contrast = crust.densityAt(-1000) - DRY.density();
        assertTrue(contrast > 0);
        assertEquals(contrast * G * 1500, DikeMechanics.buoyancyPa(crust, DRY, -3000, -1500), contrast * G * 1500 * 1e-9);
        // and it is additive over the column
        assertEquals(DikeMechanics.buoyancyPa(crust, DRY, -3000, -500),
                DikeMechanics.buoyancyPa(crust, DRY, -3000, -1700) + DikeMechanics.buoyancyPa(crust, DRY, -1700, -500), 1e-3);
    }

    @Test
    void crustColumnPressureIsTheWeightAboveAndInvertsExactly() {
        CrustColumn crust = new CrustColumn(new double[] {100, -1000}, new BlockKind[] {BlockKind.ROCK, BlockKind.DENSE_ROCK});
        double upper = crust.densityAt(0), lower = crust.densityAt(-2000);
        assertTrue(lower > upper);
        assertEquals(100, crust.surfaceM());
        assertEquals(upper * G * 1100, crust.pressurePa(-1000) - crust.pressurePa(100), 1);
        assertEquals(upper * G * 1100 + lower * G * 500, crust.pressurePa(-1500) - crust.pressurePa(100), 1);
        assertEquals(-1500, crust.elevationAtPressure(crust.pressurePa(-1500)), 1e-6);
        assertEquals((upper * 1100 + lower * 500) / 1600, crust.meanDensity(-1500, 100), 1e-9);
    }

    @Test
    void headLengthIsTheBuoyancyLengthBetweenItsBounds() {
        CrustColumn crust = CrustColumn.uniform(0, BlockKind.DENSE_ROCK);
        double contrast = crust.densityAt(-3000) - DRY.density();
        double expected = Math.pow(KC / (contrast * G), 2.0 / 3);
        assertTrue(expected > DikeMechanics.MIN_HEAD_M);
        assertEquals(expected, DikeMechanics.headLengthM(crust, DRY, -3000, 1e5, 1e5, KC), 1e-6);
        // never longer than the dike is tall or broad, never shorter than the floor
        assertEquals(300, DikeMechanics.headLengthM(crust, DRY, -3000, 300, 1e5, KC), 1e-9);
        assertEquals(250, DikeMechanics.headLengthM(crust, DRY, -3000, 1e5, 250, KC), 1e-9);
        assertEquals(DikeMechanics.MIN_HEAD_M, DikeMechanics.headLengthM(crust, DRY, -3000, 1e5, 1e5, 1), 1e-9);
    }

    @Test
    void anOpenDikeFeelsItsFeedAndItsWholeColumnAClosedOneOnlyItsHead() {
        CrustColumn crust = CrustColumn.uniform(0, BlockKind.DENSE_ROCK);
        double whole = DikeMechanics.buoyancyPa(crust, DRY, -5000, -2000);
        assertEquals(5e6 + whole, DikeMechanics.tipOverpressurePa(crust, DRY, -5000, -2000, 1000, 5e6, true, KC), 1e-3);
        double head = DikeMechanics.headLengthM(crust, DRY, -2000, 3000, 1000, KC);
        assertEquals(DikeMechanics.buoyancyPa(crust, DRY, -2000 - head, -2000),
                DikeMechanics.tipOverpressurePa(crust, DRY, -5000, -2000, 1000, 5e6, false, KC), 1e-3);
    }

    /**
     * The level of neutral buoyancy, swept: light rock over dense rock, with the boundary at four
     * depths. A closed dike's tip pressure is positive below the boundary, falls once its head is in
     * the light rock, and changes sign within one head length above the boundary, every time.
     */
    @Test
    void neutralBuoyancyFollowsTheDensityStep() {
        double last = Double.NEGATIVE_INFINITY;
        for (double boundary : new double[] {-4000, -3000, -2000, -1000}) {
            CrustColumn crust = new CrustColumn(new double[] {0, boundary}, new BlockKind[] {BlockKind.SEDIMENT, BlockKind.DENSE_ROCK});
            assertTrue(crust.densityAt(boundary + 10) < DRY.density() && DRY.density() < crust.densityAt(boundary - 10));
            double head = DikeMechanics.headLengthM(crust, DRY, boundary - 1, 3000, 3000, KC);
            assertTrue(DikeMechanics.tipOverpressurePa(crust, DRY, -5000, boundary, 3000, 0, false, KC) > 0, "buoyant under the step");
            double neutral = Double.NaN, before = Double.POSITIVE_INFINITY;
            for (double tip = boundary; tip <= boundary + 2 * head; tip += 5) {
                double p = DikeMechanics.tipOverpressurePa(crust, DRY, -5000, tip, 3000, 0, false, KC);
                if (tip <= boundary + head) assertTrue(p <= before + 1e-6, "falls as the head enters the light rock");
                before = p;
                if (p <= 0) {
                    neutral = tip;
                    break;
                }
            }
            assertTrue(neutral > boundary && neutral <= boundary + head + 5, "neutral at " + neutral + " for a step at " + boundary);
            assertTrue(neutral > last);
            last = neutral;
        }
    }

    @Test
    void crackOpeningStressIntensityAndSillFormsAreTheLefmOnes() {
        assertEquals(0.75 * 1e7 * 1000 / 1e10, DikeMechanics.openingM(1e7, 1000, 1e10, 0.25), 1e-12);
        assertEquals(0, DikeMechanics.openingM(-1e7, 1000, 1e10, 0.25));
        assertEquals(1e6 * Math.sqrt(Math.PI * 500), DikeMechanics.stressIntensity(1e6, 1000), 1e-3);
        assertEquals(8 * 0.75 * 1e9 / (3 * 1e10), DikeMechanics.sillCompliance(1000, 1e10, 0.25), 1e-12);
        assertEquals(2 * 1e6 * Math.sqrt(1000 / Math.PI), DikeMechanics.sillStressIntensity(1e6, 1000), 1e-3);
        assertEquals(4 * 0.75 * 1e6 * 1000 / (Math.PI * 1e10), DikeMechanics.sillOpeningM(1e6, 1000, 1e10, 0.25), 1e-12);
        // the mean opening of a penny crack is two thirds of its central opening: V = compliance × ΔP = π R² × (2/3) w0
        assertEquals(DikeMechanics.sillCompliance(1000, 1e10, 0.25) * 1e6,
                Math.PI * 1e6 * 2 / 3 * DikeMechanics.sillOpeningM(1e6, 1000, 1e10, 0.25), 1e-6);
        // a roof as thick as the sill is wide bends far less than the crack opens; a thin roof far more
        assertTrue(DikeMechanics.roofCompliance(1000, 5000, 1e10, 0.25) < 0.01 * DikeMechanics.sillCompliance(1000, 1e10, 0.25));
        assertTrue(DikeMechanics.roofCompliance(5000, 500, 1e10, 0.25) > 10 * DikeMechanics.sillCompliance(5000, 1e10, 0.25));
    }

    @Test
    void flowIsLaminarInAThinCrackAndTurbulentInAWideOne() {
        assertEquals(0, DikeMechanics.speedMPerS(1, 0, 100, 2600));
        assertEquals(0, DikeMechanics.speedMPerS(0, 1000, 100, 2600));
        double thin = DikeMechanics.speedMPerS(0.1, 1000, 1e4, 2600);
        assertEquals(Math.pow(Math.PI * 0.1 / 4, 2) * 1000 / (12 * 1e4), thin, thin * 1e-12);
        assertEquals(4 * thin, DikeMechanics.speedMPerS(0.2, 1000, 1e4, 2600), thin * 1e-9);
        double wide = DikeMechanics.speedMPerS(5, 1000, 10, 2600);
        assertEquals(Math.sqrt(2 * 1000 * 5 / (DikeMechanics.TURBULENT_FRICTION * 2600)), wide, wide * 1e-12);
    }

    @Test
    void stefanSolutionSatisfiesItsEquationAndScalesWithTheSquareOfTheWidth() {
        assertEquals(0.5204998778, DikeMechanics.erf(0.5), 2e-7);
        assertEquals(-DikeMechanics.erf(1.3), DikeMechanics.erf(-1.3));
        for (double undercooling : new double[] {50, 300, 900}) {
            double lambda = DikeMechanics.stefanLambda(1200, undercooling);
            double left = Math.exp(-lambda * lambda) / (lambda * (1 + DikeMechanics.erf(lambda)));
            double right = PhaseModel.LATENT_HEAT_J_PER_KG * Math.sqrt(Math.PI) / (1200 * undercooling);
            assertEquals(right, left, right * 1e-6);
        }
        // colder walls freeze it faster
        assertTrue(DikeMechanics.stefanLambda(1200, 900) > DikeMechanics.stefanLambda(1200, 300));
        double one = DikeMechanics.solidificationS(1, 1e-6, 1200, 1000, 200);
        assertEquals(4 * one, DikeMechanics.solidificationS(2, 1e-6, 1200, 1000, 200), one * 1e-9);
        double lambda = DikeMechanics.stefanLambda(1200, 800);
        assertEquals(0.25 / (4 * 1e-6 * lambda * lambda), one, one * 1e-9);
        // a one-metre dike in cold rock is solid within weeks, not hours and not years
        assertTrue(one > 86400 && one < 90 * 86400, "one metre freezes in " + one / 86400 + " d");
        assertEquals(Double.POSITIVE_INFINITY, DikeMechanics.solidificationS(1, 1e-6, 1200, 1000, 1000));
    }

    @Test
    void transferRelaxesTheTwoBodiesTowardsOnePressureAndNeverPastIt() {
        // two capacities joined by a conductance: what moves in a long time is what equalises them
        double from = 2, to = 3, p = 1e6;
        double all = p * from * to / (from + to);
        assertEquals(all, MagmaTransfer.moved(p, 1e-3, from, to, 1e12), all * 1e-9);
        double some = MagmaTransfer.moved(p, 1e-9, from, to, 10);
        assertEquals(p * 1e-9 * 10, some, some * 1e-6);
        assertTrue(MagmaTransfer.moved(p, 1e-3, from, to, 100) <= all);
        assertEquals(0, MagmaTransfer.moved(0, 1e-3, from, to, 100));
    }
}
