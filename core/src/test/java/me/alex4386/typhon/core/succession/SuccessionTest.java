package me.alex4386.typhon.core.succession;

import static me.alex4386.typhon.core.succession.SuccessionConstants.CRYPTOGAM;
import static me.alex4386.typhon.core.succession.SuccessionConstants.FORMS;
import static me.alex4386.typhon.core.succession.SuccessionConstants.HERB;
import static me.alex4386.typhon.core.succession.SuccessionConstants.SHRUB;
import static me.alex4386.typhon.core.succession.SuccessionConstants.TREE;
import static me.alex4386.typhon.core.succession.SuccessionConstants.YEAR_S;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.succession.Succession.Site;
import me.alex4386.typhon.core.succession.Succession.Substrate;
import org.junit.jupiter.api.Test;

class SuccessionTest {
    private static final double KAPPA = 1e-6;

    /** A column bare since time 0: every form killed then, on cold ground. */
    private static Site bare(Substrate substrate, double datumC, double elevationM, double downfall) {
        Site s = new Site();
        s.seed = 42;
        s.substrate = substrate;
        s.downfall = downfall;
        java.util.Arrays.fill(s.startS, 0);
        return s.climate(datumC, elevationM, 0);
    }

    private static double years(double y) {
        return y * YEAR_S;
    }

    @Test
    void manySmallStepsGiveTheStageOfOneJump() {
        Site s = bare(Substrate.LAVA, 17.5, 0, 0.8);
        double end = years(600);
        int differ = 0;
        for (int x = 0; x < 64; x++) {
            s.x = x;
            s.z = 3 * x;
            byte shown = SuccessionConstants.SHOWN_NONE;
            for (int i = 1; i <= 10_000; i++) shown = Succession.advance(shown, Succession.stage(s, end * i / 10_000, 1));
            byte jump = Succession.stage(s, end, 1);
            assertEquals(jump, shown, "column " + x);
            if (jump != SuccessionConstants.SHOWN_NONE) differ++;
        }
        assertTrue(differ > 0, "something grew");
    }

    @Test
    void theStageNeverGoesBackInTime() {
        Site s = bare(Substrate.FINE_ASH, 12, 200, 0.6);
        for (int x = 0; x < 200; x++) {
            s.x = x;
            byte last = SuccessionConstants.SHOWN_NONE;
            for (int y = 0; y <= 3000; y += 5) {
                byte now = Succession.stage(s, years(y), 1);
                assertTrue(now >= last, "column " + x + " at " + y + " years");
                last = now;
            }
        }
    }

    @Test
    void coverAgainstDistanceFollowsFullerAndDelMoralTable3() {
        // 18 years after the eruption, pumice far from refugia: 4.24 % (Fuller and del Moral 2003, Table 3)
        Site s = bare(Substrate.COARSE_TEPHRA, 5, 0, 0.8);
        double lo = 0, hi = years(1000);
        for (int i = 0; i < 100; i++) {
            double mid = 0.5 * (lo + hi);
            if (Succession.cover(HERB, s, mid, 1) < 0.0424) lo = mid;
            else hi = mid;
        }
        double t = lo;
        double[] metres = {3, 8, 13, 18};
        double[] observed = {0.2545, 0.138, 0.1029, 0.0824};
        for (int i = 0; i < metres.length; i++) {
            s.sourceM[HERB] = metres[i];
            double c = Succession.cover(HERB, s, t, 1);
            assertEquals(observed[i], c, 0.10 * observed[i], "cover " + metres[i] + " m from refugia");
        }
        s.sourceM[HERB] = 0;
        assertTrue(Succession.cover(HERB, s, t, 1) < 0.818, "next to survivors, below the refugia themselves");
    }

    @Test
    void shrubsSpreadOnlyBesideSurvivorsAndTreesFartherOut() {
        assertEquals(1, Succession.nearness(SHRUB, 10), 0.01, "one block of 10 m away: no shrubs from survivors");
        assertTrue(Succession.nearness(TREE, 30) > 6, "trees seed tens of metres");
        assertEquals(1, Succession.nearness(TREE, 1000), 0.01);
        assertEquals(1, Succession.nearness(CRYPTOGAM, 0), 0, "spores come from far");
        assertEquals(SuccessionConstants.NEAR_OVER_FAR, Succession.nearness(HERB, 0), 1e-9);
    }

    @Test
    void aHotSlabKeepsHerbsOffAndCryptogamsComeFirst() {
        DepositGround.Column g = new DepositGround.Column();
        g.frozenC = 900;
        g.slabM = 3;
        g.frozenAtS = 0;
        g.kill(SuccessionConstants.ALL, 0);
        double ambient = 15;
        double cryptogams = Succession.cooledAtS(g.frozenC, g.slabM, 0, KAPPA, ambient, SuccessionConstants.heatLimitC(CRYPTOGAM));
        double herbs = Succession.cooledAtS(g.frozenC, g.slabM, 0, KAPPA, ambient, SuccessionConstants.heatLimitC(HERB));
        assertTrue(cryptogams > 0 && cryptogams < herbs, "cryptogams settle first");
        assertEquals(43, DepositLedger.slabTemperatureC(900, 3, herbs, KAPPA, ambient), 0.01, "herbs start at 43 °C");
        assertEquals(15, Succession.cooledAtS(30, 3, 15, KAPPA, ambient, 43), 0, "never hotter: from the deposit on");
        assertEquals(Double.POSITIVE_INFINITY, Succession.cooledAtS(900, 3, 0, KAPPA, 50, 43), "air as warm as the limit");

        Site s = new Site().climate(15, 0, 0);
        s.seed = 7;
        // a layered column would give the deposit's substrate; this one is only killed, so take the slab by hand
        Succession.fromColumn(g, KAPPA, ambient, s);
        assertEquals(Substrate.SOIL, s.substrate);
        for (int f = 0; f < FORMS; f++) s.startS[f] = Math.max(0, Succession.cooledAtS(900, 3, 0, KAPPA, ambient, SuccessionConstants.heatLimitC(f)));
        double between = 0.5 * (cryptogams + herbs);
        assertTrue(DepositLedger.slabTemperatureC(900, 3, between, KAPPA, ambient) > 45);
        assertEquals(0, Succession.cover(HERB, s, between, 1000), "no herbs on ground hotter than 45 °C");
        assertTrue(Succession.cover(CRYPTOGAM, s, between, 1000) > 0, "cryptogams already there");
    }

    @Test
    void survivorsAreLeftToTheWorld() {
        DepositGround.Column g = new DepositGround.Column();
        g.kill(SuccessionConstants.bit(CRYPTOGAM) | SuccessionConstants.bit(HERB), years(1));
        Site s = new Site().climate(15, 0, 0);
        Succession.fromColumn(g, KAPPA, 15, s);
        assertEquals(years(1), s.startS[HERB]);
        assertEquals(Double.NEGATIVE_INFINITY, s.startS[TREE]);
        for (int x = 0; x < 100; x++) {
            s.x = x;
            byte stage = Succession.stage(s, years(500), 1);
            assertTrue(stage == HERB || stage == CRYPTOGAM || stage == SuccessionConstants.SHOWN_NONE, "only killed forms are shown");
        }
    }

    @Test
    void treesStopAtTheTreeLine() {
        // the height where the growing-season mean is 6.4 °C over a datum of 12 °C
        double lo = 0, hi = 6000;
        for (int i = 0; i < 80; i++) {
            double mid = 0.5 * (lo + hi);
            if (new Site().climate(12, mid, 0).seasonC > SuccessionConstants.TREELINE_C) lo = mid;
            else hi = mid;
        }
        double line = lo;
        for (int x = 0; x < 300; x++) {
            Site above = bare(Substrate.FINE_ASH, 12, line + 300, 0.8);
            above.x = x;
            assertTrue(Succession.treelineMarginK(above) < 0, "300 m above the line");
            assertEquals(0, Succession.cover(TREE, above, years(5000), 1));
            assertTrue(Succession.cover(HERB, above, years(5000), 1) > 0.5, "herbs and shrubs go on above it");
            Site below = bare(Substrate.FINE_ASH, 12, line - 300, 0.8);
            below.x = x;
            assertTrue(Succession.treelineMarginK(below) > 0, "300 m below the line");
            assertTrue(Succession.cover(TREE, below, years(5000), 1) > 0.5);
        }
        assertTrue(new Site().climate(12, line, 0).seasonDays > SuccessionConstants.TREE_SEASON_DAYS,
                "the season is long enough at the line: warmth sets it");
    }

    @Test
    void theSeasonOfVanillaBiomes() {
        Site taiga = new Site().climate(2.2, 0, 0);
        assertEquals(11.2, taiga.seasonC, 0.2, "taiga grows trees");
        assertTrue(Succession.treelineMarginK(taiga) > 0);
        Site grove = new Site().climate(-7.7, 0, 0);
        assertTrue(Succession.treelineMarginK(grove) < 0, "grove: no new trees on fresh ground");
        Site cold = new Site().climate(-25, 0, 0);
        assertEquals(0, cold.seasonDays, "no day above 0.9 °C");
        assertEquals(0, Succession.climateFactor(CRYPTOGAM, cold));
    }

    @Test
    void tenTimesTheSpeedGivesTheSameStateInATenthOfTheTime() {
        Site s = bare(Substrate.LAVA, 10, 100, 0.7);
        for (int x = 0; x < 100; x++) {
            s.x = x;
            for (int y = 10; y <= 2000; y += 70) {
                assertEquals(Succession.stage(s, years(y), 10), Succession.stage(s, years(y * 10), 1));
                for (int f = 0; f < FORMS; f++)
                    assertEquals(Succession.cover(f, s, years(y * 10), 1), Succession.cover(f, s, years(y), 10), 1e-12);
            }
        }
    }

    @Test
    void theCalibrationMeetsItsAnchors() {
        // del Moral and Grishin 1999. Sakurajima lava: herb-dominated at 47 years, late seral forest at 475
        Site sakurajima = bare(Substrate.LAVA, 17.5, 0, 0.8);
        assertTrue(Succession.cover(HERB, sakurajima, years(47), 1) > 0.5);
        assertTrue(Succession.cover(TREE, sakurajima, years(47), 1) < 0.1);
        assertTrue(Succession.cover(TREE, sakurajima, years(475), 1) > 0.9);
        // Kamchatka a'a: at least four times slower; woody plants rare at 50 years, dense shrubs at 1000
        Site kamchatka = bare(Substrate.LAVA, -2, 0, 0.8);
        double ratio = Succession.climateFactor(TREE, sakurajima) / Succession.climateFactor(TREE, kamchatka);
        assertTrue(ratio >= 4 && ratio < 5, "ratio " + ratio);
        assertTrue(Succession.cover(SHRUB, kamchatka, years(50), 1) < 0.05);
        assertTrue(Succession.cover(SHRUB, kamchatka, years(1000), 1) > 0.8);
        // Ksudach pumice: a lichen desert at 87 years
        Site ksudach = bare(Substrate.COARSE_TEPHRA, -2, 0, 0.8);
        assertTrue(Succession.cover(CRYPTOGAM, ksudach, years(87), 1) > 2 * Succession.cover(HERB, ksudach, years(87), 1));
        // Mount St. Helens summer-dry lavas: moss and lichen at 2000 years, few vascular plants
        Site dry = bare(Substrate.LAVA, 5, 0, 0.05);
        assertTrue(Succession.cover(CRYPTOGAM, dry, years(2000), 1) > 0.9);
        assertTrue(Succession.cover(HERB, dry, years(2000), 1) < 0.1);
        // no seedlings before the amelioration lag
        assertEquals(0, Succession.cover(HERB, sakurajima, years(2.9), 1));
    }
}
