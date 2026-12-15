package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.field.FieldView;
import org.junit.jupiter.api.Test;

/** What a density current does to a body (products plan P13c): heat and ash doses, the death ramp, a closed room, a respirator, the push. */
class PdcHarmTest {
    /** A surge over the cell from 0 to {@code endS}: 50 m thick, at {@code tempC}, of density {@code density} over its gas, flowing toward +x. */
    static FieldView.Current surge(double tempC, double endS, double density, double speed) {
        return new FieldView.Current(Double.NaN, Double.NaN, 0, 0, 0, 0, 0, 0, 0, endS, (float) density, (float) speed, 50, 1, 0, 0.05f, 0.6f, 2200,
                0.05f, (float) tempC, 0);
    }

    /** A dense layer over the cell from 0 to {@code endS}: 5 m deep, of density {@code density}, at 20 °C, flowing along (vx, vz) at {@code speed}. */
    static FieldView.Current dense(double density, double speed, float vx, float vz, double endS) {
        return new FieldView.Current(0, endS, (float) speed, 5, (float) density, vx, vz, 20, Double.NaN, Double.NaN, 0, 0, 0, 0, 0, 0, 0, 2200, 0, 0, 0);
    }

    static final PdcHarm.Body STANDING = new PdcHarm.Body(0, 1.8, false, 1, false);

    /** Looks once a second (20 ticks) from 0 to {@code seconds}; the harm taken. */
    static double look(PdcHarm.Dose dose, FieldView.Current c, PdcHarm.Body body, int seconds) {
        double harm = 0;
        for (int s = 0; s <= seconds; s++) harm += PdcHarm.expose(dose, s, 20L * s, c, body).harm();
        return harm;
    }

    @Test
    void theHeatDoseAtAConstantTemperatureIsTheTimeOverTheFatalTime() {
        // eq. 8: t_fatal = 1e8 T^-3.11 min; at 200 °C about 6.8 min
        double tFatal = 1e8 * Math.pow(200, -3.11);
        assertEquals(tFatal, PdcHarm.fatalMinutes(200), 1e-12 * tFatal);
        assertEquals(10 / tFatal, PdcHarm.heatDose(200, 600), 1e-12);
        // a body in a gas-only surge at 200 °C for ten minutes
        PdcHarm.Dose dose = new PdcHarm.Dose();
        look(dose, surge(200, 10_000, 0.6, 1), STANDING, 600);
        assertEquals(10 / tFatal, dose.heat, 1e-9, "Σ Δt / t_fatal over 600 one-second looks");
        assertEquals(0, dose.ash, "no ash in a gas-only surge");
        System.out.printf("t_fatal: 100 °C %.1f min, 200 °C %.2f min, 300 °C %.2f min, 600 °C %.3f min%n", PdcHarm.fatalMinutes(100),
                PdcHarm.fatalMinutes(200), PdcHarm.fatalMinutes(300), PdcHarm.fatalMinutes(600));
    }

    @Test
    void theRampHarmsNothingBelowHalfADoseAndAllAboveOneAndAHalf() {
        assertEquals(0, PdcHarm.ramp(0));
        assertEquals(0, PdcHarm.ramp(0.5));
        assertEquals(0.25, PdcHarm.ramp(0.75), 1e-12);
        assertEquals(0.5, PdcHarm.ramp(1), 1e-12);
        assertEquals(1, PdcHarm.ramp(1.5));
        assertEquals(1, PdcHarm.ramp(10));
        assertEquals(0, PdcHarm.harm(0.49, 0.49));
        assertEquals(1, PdcHarm.harm(1.6, 0));
        assertEquals(1, PdcHarm.harm(0, 1.6));
        // as looks: nothing is taken until half the fatal time has passed, all of it by one and a half
        double tFatalS = 60 * PdcHarm.fatalMinutes(300);
        PdcHarm.Dose dose = new PdcHarm.Dose();
        FieldView.Current c = surge(300, 10_000, 0.6, 1);
        assertEquals(0, look(dose, c, STANDING, (int) Math.floor(0.5 * tFatalS) - 1), "below half the dose");
        double total = look(dose, c, STANDING, (int) Math.ceil(1.5 * tFatalS) + 2);
        assertEquals(1, total, 1e-9, "all of it past one and a half");
    }

    @Test
    void aClosedRoomGivesASmallerDoseThanTheOpen() {
        // a 300 °C surge for three minutes (Spence et al. 2007, pulse type 1), looked at for an hour
        FieldView.Current c = surge(300, 180, 0.6, 1);
        PdcHarm.Dose open = new PdcHarm.Dose(), room = new PdcHarm.Dose();
        look(open, c, STANDING, 3600);
        double openHeat = PdcHarm.heatDose(300, 180);
        // the open dose ends with the passage; the room's is followed while its air is warm
        PdcHarm.Body inside = new PdcHarm.Body(0, 1.8, true, 1, false);
        double roomHeat = 0;
        for (int s = 0; s <= 3600; s++) {
            PdcHarm.Result r = PdcHarm.expose(room, s, 20L * s, c, inside);
            if (r.exposed()) roomHeat = room.heat;
            assertEquals(0, r.pushX(), "no push in a room");
        }
        assertTrue(roomHeat > 0 && roomHeat < openHeat, "room " + roomHeat + " against open " + openHeat);
        // the room's air: up by the single-zone mixing, 4 air changes an hour, x5 for the first two minutes
        double t = PdcHarm.AMBIENT_C;
        for (int s = 1; s <= 180; s++) t = PdcHarm.mix(t, 300, 1, s - 1);
        double expect = 300 + (PdcHarm.AMBIENT_C - 300) * Math.exp(-4.0 / 3600 * (5 * 120 + 60));
        assertEquals(expect, t, 1e-6, "the room at the passage's end");
        System.out.printf("300 °C for 3 min: open dose %.3f, closed room %.4f (room air %.0f °C at the end)%n", openHeat, roomHeat, t);
    }

    @Test
    void aRespiratorCutsTheAshDoseByItsFactor() {
        // a surge with ash: 3 kg/m³ over 0.6 kg/m³ of gas, at 20 °C
        FieldView.Current c = surge(20, 10_000, 3, 10);
        PdcHarm.Dose bare = new PdcHarm.Dose(), masked = new PdcHarm.Dose();
        look(bare, c, STANDING, 60);
        look(masked, c, new PdcHarm.Body(0, 1.8, false, 10, false), 60);
        assertTrue(bare.ash > 0, "ash breathed");
        assertEquals(bare.ash / 10, masked.ash, 1e-12 * bare.ash, "a dust mask's factor of 10");
        System.out.printf("ash %.3g by volume (mean of the surge): %.3g of a lethal dose a minute bare%n", PdcHarm.meanConcentration(c), bare.ash);
    }

    @Test
    void theAshDoseTakesTheSurgesMeanAsItsReferenceDoes() {
        // a Pompeii-like surge: mean concentration 0.001 (Dellino et al. 2021 integrate it over the flow's height)
        double gas = 0.6, particle = 2200, mean = 0.001, density = gas + mean * (particle - gas);
        FieldView.Current c = surge(20, 10_000, density, 10);
        assertEquals(mean, PdcHarm.meanConcentration(c), 1e-9);
        Impact.Surge p = (Impact.Surge) TreeFall.surge(c);
        assertEquals(mean, p.c0 * p.meanFactor, 1e-6 * mean, "the profile's own mean");
        assertTrue(p.concentration(1.62) > mean, "near the ground the profile is denser than its mean: " + p.concentration(1.62));
        // the reference: 0.001 for 120 s is one lethal dose, whatever the profile does at the breathing height
        PdcHarm.Dose dose = new PdcHarm.Dose();
        PdcHarm.Result r = null;
        for (int s = 0; s <= 120; s++) r = PdcHarm.expose(dose, s, 20L * s, c, STANDING);
        assertEquals(PdcHarm.meanConcentration(c), r.ashConcentration(), 0);
        assertEquals(1, dose.ash, 1e-6);
        // above the surge's top nothing is breathed
        PdcHarm.Dose over = new PdcHarm.Dose();
        PdcHarm.expose(over, 0, 0, c, new PdcHarm.Body(49, 1.8, false, 1, false));
        assertEquals(0, PdcHarm.expose(over, 1, 20, c, new PdcHarm.Body(49, 1.8, false, 1, false)).ashConcentration());
    }

    @Test
    void thePushGrowsWithTheDynamicPressureAndPointsAlongTheFlow() {
        // a body inside a uniform layer: ½ ρ U² Cd A
        for (double u : new double[] {5, 10, 20}) {
            Impact.Profile p = Impact.dense(1.2, u, 5);
            assertEquals(0.5 * 1.2 * u * u * PdcHarm.BODY_DRAG * PdcHarm.BODY_AREA_M2, PdcHarm.dragN(p, 0, 1.8), 1e-9);
        }
        // one tick of a light layer flowing along (3, 4): the speed it adds is along the flow, four times as much at twice the speed
        double[] pushes = new double[2];
        for (int i = 0; i < 2; i++) {
            PdcHarm.Dose dose = new PdcHarm.Dose();
            FieldView.Current c = dense(1.2, 10 * (i + 1), 3, 4, 100);
            PdcHarm.expose(dose, 1, 20, c, STANDING);
            PdcHarm.Result r = PdcHarm.expose(dose, 1.05, 21, c, STANDING);
            assertEquals(0, 4 * r.pushX() - 3 * r.pushZ(), 1e-12, "along the flow");
            assertTrue(r.pushX() > 0 && r.pushZ() > 0, "downstream");
            pushes[i] = Math.hypot(r.pushX(), r.pushZ());
            assertEquals(PdcHarm.dragN(TreeFall.dense(c), 0, 1.8) / PdcHarm.BODY_MASS_KG * 0.05, pushes[i], 1e-9, "a = F / m over the tick");
        }
        assertEquals(4, pushes[1] / pushes[0], 1e-9);
        // never faster than the flow
        PdcHarm.Dose dose = new PdcHarm.Dose();
        FieldView.Current fast = dense(1000, 30, 1, 0, 100);
        PdcHarm.expose(dose, 1, 20, fast, STANDING);
        assertEquals(30, PdcHarm.expose(dose, 2, 40, fast, STANDING).pushX(), 1e-9);
        // a speed in blocks a tick at the world's scale and clock: 20 m/s at 10 m a block and 3.6 s a tick
        assertEquals(7.2, PdcHarm.blocksPerTick(20, 10, 3.6), 1e-12);
        assertEquals(0.15, PdcHarm.blocksPerTick(30, 10, 0.05), 1e-12);
    }

    @Test
    void outsideItsPassageNothingHappens() {
        PdcHarm.Dose dose = new PdcHarm.Dose();
        FieldView.Current c = surge(600, 100, 0.6, 1);
        PdcHarm.expose(dose, 200, 4000, c, STANDING);
        PdcHarm.Result r = PdcHarm.expose(dose, 201, 4020, c, STANDING);
        assertTrue(!r.exposed() && r.harm() == 0, "after the end");
        // above the surge's top
        PdcHarm.Dose high = new PdcHarm.Dose();
        assertEquals(0, look(high, c, new PdcHarm.Body(60, 1.8, false, 1, false), 50));
        assertEquals(0, high.heat);
        // fire resistance: no heat dose
        PdcHarm.Dose proof = new PdcHarm.Dose();
        look(proof, c, new PdcHarm.Body(0, 1.8, false, 1, true), 50);
        assertEquals(0, proof.heat);
    }
}
