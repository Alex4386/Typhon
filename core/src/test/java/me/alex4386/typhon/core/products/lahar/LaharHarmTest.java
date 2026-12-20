package me.alex4386.typhon.core.products.lahar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.products.pdc.PdcHarm;
import org.junit.jupiter.api.Test;

/** What a lahar does to a body (products plan P26f): the push of the mud on what of it is under, drowning over its breath. */
class LaharHarmTest {
    /** A standing adult (m). */
    static final double HEIGHT = 1.8;

    /** A passage from 0 to 600 s, {@code depthM} deep, flowing east at {@code speed}, of a mixture at {@code density}. */
    static FieldView.Mudflow mud(double depthM, double speed, double density) {
        return new FieldView.Mudflow(0, 600, (float) depthM, (float) speed, (float) speed, 0, (float) density, 0.3f);
    }

    /** Looks once a second (20 ticks, 1 s of the world's clock each), {@code n} times; the last result. */
    static LaharHarm.Result looks(LaharHarm.Dose dose, FieldView.Mudflow m, LaharHarm.Body body, int from, int n, double[] harm) {
        LaharHarm.Result r = null;
        for (int i = from; i < from + n; i++) {
            r = LaharHarm.expose(dose, i, 20L * i, m, body);
            if (harm != null) harm[0] += r.harm();
        }
        return r;
    }

    @Test
    void nothingReachesABodyTheMudDoesNotReach() {
        LaharHarm.Dose dose = new LaharHarm.Dose();
        // the flow is 0.5 m deep; the feet stand 0.6 m over the cell's ground
        LaharHarm.Result r = looks(dose, mud(0.5, 3, 1600), new LaharHarm.Body(0.6, HEIGHT, false), 0, 5, null);
        assertFalse(r.exposed());
        assertEquals(0, r.pushX());
        // once the passage is over, nothing
        r = looks(new LaharHarm.Dose(), mud(0.5, 3, 1600), new LaharHarm.Body(0, HEIGHT, false), 700, 3, null);
        assertFalse(r.exposed());
        // none published here
        assertFalse(LaharHarm.expose(new LaharHarm.Dose(), 1, 20, null, new LaharHarm.Body(0, HEIGHT, false)).exposed());
    }

    @Test
    void aSlabOrStairFloorKeepsOutThirtyCentimetres() {
        FieldView.Mudflow m = mud(0.25, 3, 1600);
        LaharHarm.Result raised = looks(new LaharHarm.Dose(), m, new LaharHarm.Body(0, HEIGHT, true), 0, 3, null);
        assertFalse(raised.exposed(), "0.25 m stays under a raised floor");
        LaharHarm.Result ground = looks(new LaharHarm.Dose(), m, new LaharHarm.Body(0, HEIGHT, false), 0, 3, null);
        assertTrue(ground.exposed() && ground.pushX() > 0, "and pushes a body on the ground: " + ground);
        assertEquals(0.25, ground.wetM(), 1e-6);
        LaharHarm.Result deeper = looks(new LaharHarm.Dose(), mud(0.5, 3, 1600), new LaharHarm.Body(0, HEIGHT, true), 0, 3, null);
        assertEquals(0.2, deeper.wetM(), 1e-6, "0.5 m stands 0.2 m over it");
    }

    @Test
    void theDragIsOnThePartUnderTheMudAndNeverFasterThanTheFlow() {
        // ½ ρ u² Cd A (wet/height): 1600 kg/m³ at 3 m/s, 0.9 m of 1.8 m under
        double n = LaharHarm.dragN(1600, 3, 0.9, HEIGHT);
        assertEquals(0.5 * 1600 * 9 * PdcHarm.BODY_DRAG * PdcHarm.BODY_AREA_M2 * 0.5, n, 1e-9);
        assertEquals(2 * n, LaharHarm.dragN(1600, 3, 2, HEIGHT), 1e-9, "the whole body at most");
        // a slow shallow flow: 0.3 m at 0.5 m/s adds less than its speed in a second
        double slow = LaharHarm.dragN(1200, 0.5, 0.3, HEIGHT);
        LaharHarm.Dose dose = new LaharHarm.Dose();
        LaharHarm.Result first = LaharHarm.expose(dose, 0, 0, mud(0.3, 0.5, 1200), new LaharHarm.Body(0, HEIGHT, false));
        assertEquals(0, first.pushX(), "no time has passed at the first look");
        LaharHarm.Result r = LaharHarm.expose(dose, 1, 20, mud(0.3, 0.5, 1200), new LaharHarm.Body(0, HEIGHT, false));
        assertTrue(slow / PdcHarm.BODY_MASS_KG < 0.5);
        assertEquals(slow / PdcHarm.BODY_MASS_KG, r.pushX(), 1e-6, "the drag over the mass for a second (the passage is held in floats)");
        assertEquals(0, r.pushZ(), 1e-12, "along the flow");
        // a fast deep flow: capped at the flow's speed
        LaharHarm.Dose fast = new LaharHarm.Dose();
        LaharHarm.expose(fast, 0, 0, mud(2, 15, 2000), new LaharHarm.Body(0, HEIGHT, false));
        LaharHarm.Result f = LaharHarm.expose(fast, 1, 20, mud(2, 15, 2000), new LaharHarm.Body(0, HEIGHT, false));
        assertEquals(15, f.pushX(), 1e-6);
    }

    @Test
    void underTheMudTheBreathRunsOutAndTheBodyDrowns() {
        LaharHarm.Dose dose = new LaharHarm.Dose();
        FieldView.Mudflow deep = mud(2.5, 1, 1500);
        LaharHarm.Body body = new LaharHarm.Body(0, HEIGHT, false);
        double[] harm = {0};
        // the first look starts the clock; 15 more hold the breath
        LaharHarm.Result r = looks(dose, deep, body, 0, 16, harm);
        assertTrue(r.submerged());
        assertEquals(0, harm[0], 1e-12, "the breath is held for " + LaharHarm.BREATH_S + " s");
        looks(dose, deep, body, 16, 5, harm);
        assertEquals(5 * LaharHarm.DROWN_SHARE_PER_S, harm[0], 1e-9, "then a tenth of full health a second");
        // out of the mud the breath is back
        looks(dose, mud(1, 1, 1500), body, 21, 1, null);
        assertEquals(LaharHarm.BREATH_S, dose.airS, 1e-12);
        // the clock of more than 20 ticks counts as 20 ticks' worth
        LaharHarm.Dose late = new LaharHarm.Dose();
        LaharHarm.expose(late, 0, 0, deep, body);
        LaharHarm.expose(late, 10, 40, deep, body);
        assertEquals(LaharHarm.BREATH_S - 5, late.airS, 1e-12);
    }
}
