package me.alex4386.typhon.core.radiant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Radiant heat on players and mobs (products P29, step R3): dose, stages, damage, clothing, cue. */
class RadiantHarmTest {
    /** One look a real second after the last at the default time scale's 3.6 s a tick, or {@code dtS} of clock. */
    private static RadiantHarm.Result look(RadiantHarm.Dose dose, double[] clock, long[] tick, double kw, double dtS) {
        clock[0] += dtS;
        tick[0] += RadiantHarm.LOOK_TICKS;
        return RadiantHarm.expose(dose, clock[0], tick[0], kw * 1000, 1);
    }

    /** The clock time (s) for a bare entity at {@code kw} to reach {@code tdu}, looked at every {@code stepS} of clock. */
    private static double timeTo(double kw, double tdu, double stepS) {
        RadiantHarm.Dose dose = new RadiantHarm.Dose();
        double[] clock = {0};
        long[] tick = {0};
        look(dose, clock, tick, kw, 0);
        while (dose.tdu < tdu) look(dose, clock, tick, kw, stepS);
        // the step that crossed, by its share
        double rate = Math.pow(kw, 4.0 / 3);
        return clock[0] - (dose.tdu - tdu) / rate;
    }

    @Test
    void noDoseAtTheNoHarmLevel() {
        RadiantHarm.Dose dose = new RadiantHarm.Dose();
        double[] clock = {0};
        long[] tick = {0};
        for (int i = 0; i < 100; i++) {
            RadiantHarm.Result r = look(dose, clock, tick, 1.6, 72);
            assertFalse(r.exposed());
            assertEquals(0, r.harm());
        }
        assertEquals(0, dose.tdu);
    }

    @Test
    void atFourKilowattsFirstDegreeAt16point5SecondsAndSecondAt46() {
        double first = timeTo(4, RadiantHarm.FIRST_DEGREE, 0.1), second = timeTo(4, RadiantHarm.SECOND_DEGREE, 0.1);
        System.out.printf("4 kW/m2: first degree %.1f s, second %.1f s, third %.0f s, death %.0f s%n", first, second,
                timeTo(4, RadiantHarm.THIRD_DEGREE, 0.1), timeTo(4, 2380, 0.1));
        assertEquals(16.5, first, 0.1);
        assertEquals(45.7, second, 0.2);
        // pain within 15 s at 4 kW/m² (Hoschke 1981): first degree comes just after
        assertTrue(first > 15 && first < 20);
    }

    @Test
    void fullHealthGoesAtEisenbergsFiftyPercentDoseAndHalfAtAQuarter() {
        assertEquals(0.5, RadiantHarm.deathShare(2380), 0.002);
        assertEquals(1, RadiantHarm.harm(2380), 0.005);
        assertEquals(1, RadiantHarm.harm(2400));
        assertEquals(0.25, RadiantHarm.deathShare(1826), 0.002);
        assertEquals(0.5, RadiantHarm.harm(1830), 0.005);
        // the 1 % "dangerous dose" of Eisenberg (LaChance 2009 Table 5-4): 960 TDU
        assertEquals(0.01, RadiantHarm.deathShare(960), 0.0005);
        assertEquals(0, RadiantHarm.harm(0));
    }

    @Test
    void theHarmOfAnExposureAddsUpToItsDoseAndAFullHealthEntityDies() {
        RadiantHarm.Dose dose = new RadiantHarm.Dose();
        double[] clock = {0};
        long[] tick = {0};
        double taken = 0;
        look(dose, clock, tick, 9, 0);
        while (dose.tdu < 2380) taken += look(dose, clock, tick, 9, 72).harm();
        assertEquals(RadiantHarm.harm(dose.tdu), taken, 1e-12);
        assertEquals(1, taken, 1e-9);
    }

    @Test
    void stages() {
        assertEquals(RadiantHarm.NONE, RadiantHarm.stage(104));
        assertEquals(RadiantHarm.FIRST, RadiantHarm.stage(105));
        assertEquals(RadiantHarm.SECOND, RadiantHarm.stage(290));
        assertEquals(RadiantHarm.THIRD, RadiantHarm.stage(1000));
    }

    @Test
    void firstDegreeComesNoLaterThanNfpa502sTimeToBurn() {
        // NFPA 502 annex (NAP 14562 ch. 3): t = 4 q^-1.36 min, read as first degree (chosen)
        for (double q = 2.5; q <= 100; q *= 1.1) {
            double dose = RadiantHarm.FIRST_DEGREE / Math.pow(q, 4.0 / 3), nfpa = 240 * Math.pow(q, -1.36);
            assertTrue(dose <= nfpa, "q " + q + ": " + dose + " s against " + nfpa + " s");
        }
    }

    @Test
    void fullArmourIsClothingOfAttenuationThree() {
        assertEquals(3.0, RadiantHarm.attenuation(RadiantHarm.ARMOUR_MM), 0.01);
        assertEquals(1 / 3.0, RadiantHarm.transmitted(true, true, true, true), 0.002);
        assertEquals(1, RadiantHarm.transmitted(false, false, false, false), 1e-12);
        assertEquals(1, RadiantHarm.HEAD_SHARE + RadiantHarm.CHEST_SHARE + RadiantHarm.LEGS_SHARE + RadiantHarm.FEET_SHARE, 1e-12);
        // 4 kW/m² outside full armour is 1.35 on the skin: under the no-harm level
        RadiantHarm.Dose dose = new RadiantHarm.Dose();
        RadiantHarm.expose(dose, 0, 0, 4000, RadiantHarm.transmitted(true, true, true, true));
        assertFalse(RadiantHarm.expose(dose, 72, 20, 4000, RadiantHarm.transmitted(true, true, true, true)).exposed());
    }

    @Test
    void exposureEndsAndStartsAgainFromNothing() {
        RadiantHarm.Dose dose = new RadiantHarm.Dose();
        double[] clock = {0};
        long[] tick = {0};
        look(dose, clock, tick, 5, 0);
        look(dose, clock, tick, 5, 10);
        assertTrue(dose.tdu > 0);
        RadiantHarm.Result out = look(dose, clock, tick, 1, 10);
        assertFalse(out.exposed());
        assertEquals(0, dose.tdu);
        RadiantHarm.Result back = look(dose, clock, tick, 5, 10);
        assertTrue(back.exposed());
        assertEquals(Math.pow(5, 4.0 / 3) * 10, dose.tdu, 1e-9);
    }

    @Test
    void aLongAbsenceAddsNoDose() {
        RadiantHarm.Dose dose = new RadiantHarm.Dose();
        // 3.6 s a tick: a look interval is 72 s of clock
        RadiantHarm.expose(dose, 0, 0, 5000, 1);
        RadiantHarm.expose(dose, 72, 20, 5000, 1);
        double one = dose.tdu;
        assertEquals(Math.pow(5, 4.0 / 3) * 72, one, 1e-9);
        // gone for an hour of real time (72 000 ticks): still one look's dose
        RadiantHarm.expose(dose, 72 + 72_000 * 3.6, 20 + 72_000, 5000, 1);
        assertEquals(2 * one, dose.tdu, 1e-9);
        // a new dose's first look has no step
        RadiantHarm.Dose fresh = new RadiantHarm.Dose();
        RadiantHarm.expose(fresh, 1e6, 5000, 5000, 1);
        assertEquals(0, fresh.tdu);
        // a clock or tick that went back (another world) adds nothing
        RadiantHarm.expose(dose, 10, 30_000, 5000, 1);
        assertEquals(2 * one, dose.tdu, 1e-9);
    }

    @Test
    void theCueFiresInTheLookThatFirstSeesTheFluxBeforeItsDose() {
        RadiantHarm.Dose dose = new RadiantHarm.Dose();
        double[] clock = {0};
        long[] tick = {0};
        RadiantHarm.Result first = look(dose, clock, tick, 3, 0);
        assertTrue(first.cue());
        assertEquals(0, first.harm());
        assertEquals(RadiantHarm.NONE, first.stage());
        assertEquals(0, dose.tdu);
        // the next look doses and does not cue again; at the default scale it reaches first degree at once
        RadiantHarm.Result next = look(dose, clock, tick, 3, 72);
        assertFalse(next.cue());
        assertEquals(RadiantHarm.SECOND, next.stage());
        // under 2.5 but exposed: no cue; reaching 2.5 then cues in that look, before its dose is added
        RadiantHarm.Dose low = new RadiantHarm.Dose();
        look(low, clock, tick, 2, 0);
        assertFalse(look(low, clock, tick, 2, 72).cue());
        double before = low.tdu;
        RadiantHarm.Result up = look(low, clock, tick, 2.5, 72);
        assertTrue(up.cue());
        assertTrue(low.tdu > before);
    }
}
