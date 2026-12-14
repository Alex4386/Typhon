package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Batch melting with sulfide exhaustion, and the hot-zone closure (step 9 of the palette note). */
class MantleMeltingTest {
    private static final double SCSS = MantleMelting.PRIMARY_SCSS_PPM;
    private static final double F_EXH = MantleMelting.exhaustionF(MantleMelting.SOURCE_S_PPM, SCSS);

    private static Magma.Metals melt(double f) {
        return MantleMelting.batch(f, 0, 17, 25, SCSS).metals();
    }

    @Test
    void sulfideRunsOutWhereTheSourceSulfurIsAllInTheMelt() {
        assertEquals(0.25, F_EXH, 1e-12, "250 ppm S over an SCSS of 1000 ppm: inside the 0.18–0.25 of Lee et al. 2012");
        assertTrue(MantleMelting.batch(F_EXH - 0.01, 0, 17, 25, SCSS).residueSulfide() > 0);
        assertEquals(0, MantleMelting.batch(F_EXH + 0.01, 0, 17, 25, SCSS).residueSulfide());
        assertEquals(SCSS, MantleMelting.batch(0.1, 0, 17, 25, SCSS).sulfurPpm(), 1e-9, "saturated while sulfide is left");
        assertEquals(MantleMelting.SOURCE_S_PPM / 0.3, MantleMelting.batch(0.3, 0, 17, 25, SCSS).sulfurPpm(), 1e-9, "only diluted after");
    }

    /** Mass balance of batch melting: C0 = F C_L + (1 − F) D C_L for each metal. */
    @Test
    void batchMeltingIsTheBatchEquation() {
        double f = 0.4;
        Magma.Metals m = melt(f);
        // above exhaustion Cu, Au and Pt + Pd see only the silicate residue
        assertEquals(MantleMelting.SOURCE_CU_PPM / (MantleMelting.D_SIL_CU + f * (1 - MantleMelting.D_SIL_CU)), m.cuPpm(), 1e-9);
        assertEquals(MantleMelting.SOURCE_AU_PPB / (MantleMelting.D_SIL_AU + f * (1 - MantleMelting.D_SIL_AU)), m.auPpb(), 1e-9);
        assertEquals(MantleMelting.SOURCE_CR_PPM / (MantleMelting.D_CR + f * (1 - MantleMelting.D_CR)), m.crPpm(), 1e-9);
        assertEquals(17 / f / 1e4, m.clWt(), 1e-12, "Cl is incompatible");
        assertEquals(25 / f / 1e4, m.fWt(), 1e-12, "F is incompatible");
    }

    @Test
    void nickelStaysWithOlivine() {
        for (double f : new double[] {0.02, 0.1, 0.2, F_EXH, 0.3}) {
            Magma.Metals m = melt(f);
            assertTrue(m.niPpm() < 0.35 * MantleMelting.SOURCE_NI_PPM, "Ni " + m.niPpm() + " at F " + f);
            assertTrue(m.niPpm() > 250 && m.niPpm() < 600, "primary melts carry a few hundred ppm Ni: " + m.niPpm() + " at F " + f);
        }
        double below = melt(F_EXH - 0.01).niPpm(), above = melt(F_EXH + 0.01).niPpm();
        assertTrue(Math.abs(above - below) < 0.1 * below, "Ni does not jump at exhaustion: " + below + " to " + above);
    }

    @Test
    void copperAndGoldJumpAtExhaustion() {
        Magma.Metals low = melt(F_EXH / 2), at = melt(F_EXH);
        assertTrue(at.cuPpm() > 1.3 * low.cuPpm(), "Cu " + low.cuPpm() + " at F_exh/2, " + at.cuPpm() + " at F_exh");
        assertTrue(at.auPpb() > 8 * low.auPpb(), "Au " + low.auPpb() + " at F_exh/2, " + at.auPpb() + " at F_exh");
        assertTrue(at.pgePpb() > 30 * low.pgePpb(), "Pt + Pd " + low.pgePpb() + " at F_exh/2, " + at.pgePpb() + " at F_exh");
        // the peak is at exhaustion: more melting only dilutes
        assertTrue(melt(F_EXH + 0.05).cuPpm() < at.cuPpm());
        assertTrue(melt(F_EXH + 0.05).auPpb() < at.auPpb());
        // a small-degree melt is poor in gold, a plume melt fertile
        Magma.Metals rift = MantleMelting.supply(TectonicSetting.RIFT, MantleMelting.PRIMARY_SILICA_WT, 0.5);
        Magma.Metals plume = MantleMelting.supply(TectonicSetting.HOTSPOT, MantleMelting.PRIMARY_SILICA_WT, 0.5);
        assertTrue(plume.auPpb() > 10 * rift.auPpb(), "plume " + plume.auPpb() + " ppb Au, rift " + rift.auPpb());
    }

    @Test
    void theHotZoneEnrichesIncompatiblesAndStripsCompatibles() {
        Magma.Metals primary = melt(0.1);
        assertEquals(primary, MantleMelting.fractionate(primary, MantleMelting.PRIMARY_SILICA_WT, MantleMelting.HOT_ZONE_DEFICIT_WT));
        Magma.Metals andesite = MantleMelting.fractionate(primary, 60, MantleMelting.HOT_ZONE_DEFICIT_WT);
        double f = MantleMelting.remainingMelt(MantleMelting.PRIMARY_SILICA_WT, 60, MantleMelting.HOT_ZONE_DEFICIT_WT);
        assertEquals(Math.exp(-12 / 15.0), f, 1e-12, "andesite at about half crystallised");
        assertEquals(primary.clWt() / f, andesite.clWt(), 1e-9, "Cl: D = 0");
        assertEquals(primary.fWt() / f, andesite.fWt(), 1e-9, "F: D = 0");
        assertEquals(primary.cuPpm() * Math.pow(f, MantleMelting.DC_CU - 1), andesite.cuPpm(), 1e-6, "Cu: Rayleigh with D = 0.15");
        assertEquals(primary.crPpm() * Math.pow(f, MantleMelting.DC_CR - 1), andesite.crPpm(), 1e-6);
        assertTrue(andesite.niPpm() < 0.4 * primary.niPpm(), "olivine takes Ni: " + andesite.niPpm());
        assertTrue(andesite.mgoWt() < primary.mgoWt());
        assertEquals(primary.fo2Dfmq(), andesite.fo2Dfmq(), "fO2 is carried (flagged)");
    }

    @Test
    void eachSettingsSupplyIsFinite() {
        for (TectonicSetting s : TectonicSetting.values())
            for (double silica = 44; silica <= 80; silica += 4) assertTrue(MantleMelting.supply(s, silica, 2).finite(), s + " at " + silica);
    }
}
