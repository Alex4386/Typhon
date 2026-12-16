package me.alex4386.typhon.core.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Pele's hair against tears by Villermaux 2012: a ligament freezes before it breaks, or not ({@link Filament}). */
class FilamentTest {
    /**
     * Villermaux's own case, blown clinker (sect. 2): 1450 °C, solid at 700 °C, 2.5 Pa·s, 0.5 N/m, 2300 kg/m³,
     * κ 3e-6 m²/s, air at 100 m/s, 1 kg/m³ and 40 °C. He gives Oh ≈ 10, tₛ / t_cap ≈ 4 and tₛ / t_vis ≈ 0.4 (eqs. 28, 30),
     * orders of magnitude: a thread.
     */
    @Test
    void villermauxsClinkerFreezesIntoThreads() {
        double viscous = Filament.freezeOverBreak(100, 1, 2300, 2.5, 3e-6, 0.5, 1450, 700, 40);
        double capillary = Filament.freezeOverBreak(100, 1, 2300, 0, 3e-6, 0.5, 1450, 700, 40);
        assertTrue(viscous > 0.25 && viscous < 0.5, "tₛ / t_vis about 0.4: " + viscous);
        assertTrue(capillary > 3 && capillary < 5, "tₛ / t_cap about 4: " + capillary);
    }

    /**
     * Jones, Reynolds &amp; Boothroyd 2019: basalt (best estimate 100 Pa·s, 0.16 N/m, 2600 kg/m³) is drawn into Pele's hair
     * in a fountain at a slip of about 100 m/s; a runny melt breaks up instead.
     */
    @Test
    void basaltMakesHairAndARunnyMeltTears() {
        double basalt = Filament.freezeOverBreak(100, 1.2, 2600, 100, 1e-6, 0.16, 1150, 670, 15);
        assertTrue(basalt < 1, "basalt freezes first: " + basalt);
        double runny = Filament.freezeOverBreak(100, 1.2, 2600, 0.01, 1e-6, 0.16, 1150, 670, 15);
        assertTrue(runny > 1, "a runny melt breaks first: " + runny);
        // the stiffer the melt, the longer its threads hold
        assertTrue(Filament.freezeOverBreak(100, 1.2, 2600, 1000, 1e-6, 0.16, 1150, 670, 15) < basalt);
    }

    @Test
    void edges() {
        assertEquals(0, Filament.freezeOverBreak(100, 1.2, 2600, 100, 1e-6, 0.16, 600, 670, 15), "solid already");
        assertEquals(Double.POSITIVE_INFINITY, Filament.freezeOverBreak(0, 1.2, 2600, 100, 1e-6, 0.16, 1150, 670, 15), "no air stream");
    }
}
