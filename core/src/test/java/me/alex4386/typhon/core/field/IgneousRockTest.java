package me.alex4386.typhon.core.field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.field.IgneousRock.Grain;
import me.alex4386.typhon.core.platform.BlockKind;
import org.junit.jupiter.api.Test;

class IgneousRockTest {
    @Test
    void eachSilicaRangeHasARockInEachGrainClass() {
        double[] silica = {50, 58, 66, 74};
        BlockKind[][] names = {
                {BlockKind.BASALT, BlockKind.DOLERITE, BlockKind.GABBRO},
                {BlockKind.ANDESITE, BlockKind.MICRODIORITE, BlockKind.DIORITE},
                {BlockKind.DACITE, BlockKind.MICRODIORITE, BlockKind.GRANODIORITE},
                {BlockKind.RHYOLITE, BlockKind.MICROGRANITE, BlockKind.GRANITE}};
        for (int s = 0; s < silica.length; s++)
            for (Grain g : Grain.values()) assertEquals(names[s][g.ordinal()], IgneousRock.name(silica[s], g), silica[s] + " " + g);
        // the coarse rocks take the same line as the lavas
        double line = IgneousRock.DACITE_RHYOLITE_WT;
        assertEquals(BlockKind.GRANODIORITE, IgneousRock.name(line - 0.01, Grain.COARSE));
        assertEquals(BlockKind.GRANITE, IgneousRock.name(line + 0.01, Grain.COARSE));
    }

    @Test
    void theGrainClassFollowsTheSizeOfTheBody() {
        // a 10 m sill freezes fine or medium
        assertNotEquals(Grain.COARSE, IgneousRock.grain(5));
        // a 100 m body: 2.5 mm by G·L²/κ, medium (the spec's "coarse" is a calibration this G does not give; flagged)
        assertEquals(Grain.MEDIUM, IgneousRock.grain(50));
        // the Palisades sill, about 300 m: coarse in its interior
        assertEquals(Grain.COARSE, IgneousRock.grain(150));
        // a kilometre-sized pluton
        assertEquals(Grain.COARSE, IgneousRock.grain(500));
        // a metre-wide dike
        assertEquals(Grain.FINE, IgneousRock.grain(0.5));
        // monotone in size
        Grain last = Grain.FINE;
        for (double l = 0.1; l < 1000; l *= 1.1) {
            Grain g = IgneousRock.grain(l);
            assertTrue(g.ordinal() >= last.ordinal());
            last = g;
        }
    }

    @Test
    void glassFormsMoreEasilyAsSilicaRises() {
        assertEquals(9000.0 / 3600, IgneousRock.criticalCoolingRateKPerS(48.02), 1e-9);
        assertEquals(7.0 / 3600, IgneousRock.criticalCoolingRateKPerS(67.91), 1e-12);
        assertTrue(IgneousRock.criticalCoolingRateKPerS(73.97) < 1.0 / 3600, "under the measured bound for the rhyolite");
        double last = Double.POSITIVE_INFINITY;
        for (double s = 45; s <= 77; s += 0.5) {
            double rc = IgneousRock.criticalCoolingRateKPerS(s);
            assertTrue(rc > 0 && rc <= last, s + ": " + rc);
            last = rc;
        }
    }
}
