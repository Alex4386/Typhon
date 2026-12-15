package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.gas.GasHazard;
import me.alex4386.typhon.core.products.Breathing.Respirator;
import org.junit.jupiter.api.Test;

/** Ash irritates above the WHO guideline or Montserrat's hourly mask level; masks cut the dose and wear with it (products plan P9, D30). */
class BreathingTest {
    static final float[] NO_GAS = {0, 0, 0};

    /** Breathes in the air for the hours given, a minute at a time; the last result. */
    private static Breathing.Result breathe(Breathing.Dose dose, double[] clock, double hours, FieldView.Air air, float[] ppm,
                                            Respirator r, double[] wear) {
        Breathing.Result last = null;
        for (int i = 0; i < hours * 60; i++) {
            clock[0] += 60;
            last = Breathing.breathe(dose, clock[0], air, ppm, r, wear[1] >= 1);
            wear[0] += last.dustWear();
            wear[1] += last.filterWear();
        }
        return last;
    }

    @Test
    void ashAboveTheWhoGuidelineIrritatesAndAMaskKeepsItBelow() {
        FieldView.Air ash = new FieldView.Air(2, 2e-6f, 8e-8f, 2e-6f, 500); // 2 mg/m³, all inhalable, of it 80 µg/m³ PM10
        Breathing.Dose bare = new Breathing.Dose(), masked = new Breathing.Dose();
        double[] c1 = {0}, c2 = {0}, w1 = {0, 0}, w2 = {0, 0};
        Breathing.breathe(bare, 0, ash, NO_GAS, Respirator.NONE, false);
        Breathing.breathe(masked, 0, ash, NO_GAS, Respirator.DUST_MASK, false);
        assertFalse(breathe(bare, c1, 1, ash, NO_GAS, Respirator.NONE, w1).irritated(), "80 µg/m³ is a 'raised' hour, and a day's mean is still low");
        assertTrue(breathe(bare, c1, 23, ash, NO_GAS, Respirator.NONE, w1).irritated(), "a day of 80 µg/m³ PM10 passes the WHO's 45");
        assertFalse(breathe(masked, c2, 24, ash, NO_GAS, Respirator.DUST_MASK, w2).irritated(), "a dust mask's factor of 10 keeps it under 45");
        assertEquals(bare.pm10Mean / 10, masked.pm10Mean, 1e-3 * bare.pm10Mean, "the mask cuts the dose tenfold");
        // 2 mg/m³ at 30 L/min, 95 % held, over 200 mg: 24 h use 0.41 of the mask
        assertEquals(2e-6 * 5e-4 * 86_400 * 0.95 / 2e-4, w2[0], 1e-6);
    }

    @Test
    void anHourAboveTheMaskLevelIrritatesUnlessAMaskIsWorn() {
        // Mt Spurr 1992: hourly PM10 reached 3000 µg/m³ in Anchorage (Horwell & Baxter 2006)
        FieldView.Air spurr = new FieldView.Air(3, 3e-6f, 3e-6f, 3e-6f, 300);
        Breathing.Dose bare = new Breathing.Dose(), masked = new Breathing.Dose();
        double[] c1 = {0}, c2 = {0}, w1 = {0, 0}, w2 = {0, 0};
        Breathing.breathe(bare, 0, spurr, NO_GAS, Respirator.NONE, false);
        Breathing.breathe(masked, 0, spurr, NO_GAS, Respirator.GAS_MASK, false);
        // an hour's mean passes 100 µg/m³ after −ln(1 − 0.1/3) h, about 2 min
        assertFalse(breathe(bare, c1, 1 / 60.0, spurr, NO_GAS, Respirator.NONE, w1).irritated(), "not in the first minute");
        assertTrue(breathe(bare, c1, 2 / 60.0, spurr, NO_GAS, Respirator.NONE, w1).irritated(), "within three minutes");
        assertTrue(bare.pm10Mean < Breathing.WHO_PM10_24H * 3, "long before the day's mean would say so");
        // a full face mask cuts it fiftyfold, to 60 µg/m³: under the hourly level; the day's mean passes 45 after 33 h
        assertFalse(breathe(masked, c2, 30, spurr, NO_GAS, Respirator.GAS_MASK, w2).irritated(), "the mask keeps 30 hours clear");
        assertTrue(breathe(masked, c2, 6, spurr, NO_GAS, Respirator.GAS_MASK, w2).irritated(), "a day and a half of it does not stay clear");
        // under the level an hour is clear
        Breathing.Dose low = new Breathing.Dose();
        FieldView.Air raised = new FieldView.Air(1, 9e-8f, 9e-8f, 9e-8f, 5000);
        Breathing.breathe(low, 0, raised, NO_GAS, Respirator.NONE, false);
        assertFalse(breathe(low, new double[] {0}, 1, raised, NO_GAS, Respirator.NONE, new double[] {0, 0}).irritated(), "90 µg/m³ for an hour");
    }

    @Test
    void aGasMaskFiltersSulfurUntilItsCartridgeIsSpentButNeverCarbonDioxide() {
        float[] so2 = {0, 200, 0};
        Breathing.Dose d = new Breathing.Dose();
        double[] clock = {0}, wear = {0, 0};
        Breathing.breathe(d, 0, FieldView.Air.NONE, so2, Respirator.GAS_MASK, false);
        assertEquals(GasHazard.NONE, breathe(d, clock, 0.1, FieldView.Air.NONE, so2, Respirator.GAS_MASK, wear).gasLevel(),
                "200 ppm SO2 through a factor of 50 is 4 ppm, under the 5 ppm that sickens");
        // 200 ppm uses 1000 ppm × 20 min in 100 min
        Breathing.Result r = breathe(d, clock, 100 / 60.0, FieldView.Air.NONE, so2, Respirator.GAS_MASK, wear);
        assertTrue(wear[1] >= 1, "the cartridge is spent after its test dose: " + wear[1]);
        assertEquals(GasHazard.DAMAGE, r.gasLevel(), "a spent cartridge lets the gas through");
        assertEquals(GasHazard.DAMAGE, Breathing.breathe(new Breathing.Dose(), 0, FieldView.Air.NONE, new float[] {50_000, 0, 0},
                Respirator.GAS_MASK, false).gasLevel(), "CO2 is not filtered");
        assertEquals(0, Breathing.breathe(new Breathing.Dose(), 0, FieldView.Air.NONE, so2, Respirator.DUST_MASK, false).filterWear(),
                "a dust mask has no gas cartridge");
    }

    @Test
    void filterWearIsEachGasDoseOverItsClassOneTest() {
        assertEquals(1, Breathing.filterWear(1000, 0, 0, 0, 20 * 60), 1e-12, "SO2: 1000 ppm for 20 min");
        assertEquals(1, Breathing.filterWear(0, 1000, 0, 0, 40 * 60), 1e-12, "H2S: 1000 ppm for 40 min");
        assertEquals(1, Breathing.filterWear(0, 0, 500, 500, 20 * 60), 1e-12, "HCl and HF as SO2");
    }
}
