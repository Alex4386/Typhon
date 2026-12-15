package me.alex4386.typhon.core.physics;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.atmos.Atmosphere;
import org.junit.jupiter.api.Test;

class ColumnTest {
    /** A dry Plinian-type source: q kg/s with gas mass fraction n, 150 m/s, 1000 °C, ash of 0.5 mm median (σφ 2). */
    static Column.Source source(double q, double n, double water) {
        return new Column.Source(q * (1 - n), q * n, water, 150, 1273.15, 1200, 1500, 0.5, 5e-4, 2, Double.POSITIVE_INFINITY, 1);
    }

    /**
     * The same, leaving at the speed of free decompression to one bar, U = 138 √n with n in wt% (Woods &amp; Bower 1995, as
     * Carazzo, Kaminski &amp; Tait 2008, JVGR eq. 4, read, use it): about 240 m/s at 3 wt%, 310 m/s at 5 wt%.
     */
    static Column.Source decompressed(double q, double n) {
        return new Column.Source(q * (1 - n), q * n, 0, 138 * Math.sqrt(100 * n), 1273.15, 1200, 1500, 0.5, 5e-4, 2,
                Double.POSITIVE_INFINITY, 1);
    }

    static Column.Air windy(double jetMPerS) {
        return Column.Air.of(new Atmosphere.Column(288.15, 0, 11_000, jetMPerS, 0, 0, false, 0), null, 0, 0, 0, 0);
    }

    @Test
    void topsFallInTheMastinBandInCalmAir() {
        // H = 2.00 V^0.241 km with V the dense-rock rate (Mastin et al. 2009, eq. 1; 2500 kg/m³). Their fit leaves about
        // half the observed heights within a factor of 1.3 or so; the model is held to a factor of 1.5. The sources leave at
        // free decompression: at 150 m/s, 1e8 kg/s with 3 wt% is past the collapse threshold.
        for (double n : new double[] {0.03, 0.05}) {
            for (double q = 1e4; q <= 1e8; q *= 10) {
                Column.Result r = Column.solve(decompressed(q, n), Column.Air.STANDARD);
                double mastin = 2000 * Math.pow(q / 2500, 0.241);
                assertEquals(0, r.collapseShare(), "q " + q);
                assertTrue(r.topM() > mastin / 1.5 && r.topM() < mastin * 1.5, "q " + q + ": " + r.topM() + " against " + mastin);
                assertTrue(r.neutralM() > 0.6 * r.topM() && r.neutralM() < r.topM(), "H_b about 0.7 H_t (Sparks 1986)");
            }
        }
    }

    @Test
    void windBendsAndLowersTheColumnAsDegruyterAndBonadonnaHaveIt() {
        // Degruyter & Bonadonna (2012), eq. 6: M = π ρa0/g' (2^{5/2} α² N̄³/z1⁴ H⁴ + β² N̄² v̄/6 H³), z1 = 2.8 (check only, flagged:
        // constants as the paper gives them, not read in full here), g' = g (c0 θ0 − ca θa0)/(ca θa0).
        Column.Air air = windy(20);
        for (double q = 1e5; q <= 1e8; q *= 10) {
            Column.Result calm = Column.solve(decompressed(q, 0.03), Column.Air.STANDARD);
            Column.Result r = Column.solve(decompressed(q, 0.03), air);
            float[] line = r.centreline();
            assertTrue(r.topM() < calm.topM(), "a cross wind entrains more air");
            assertTrue(line[line.length - 3] > 0 && Math.abs(line[line.length - 4]) < 1e-3, "bent downwind (south): wind from the north");
            double h = r.topM(), nBar = 0, vBar = 0;
            int samples = 100;
            for (int i = 0; i < samples; i++) {
                double z = (i + 0.5) / samples * h;
                nBar += air.buoyancyFrequency(z) / samples;
                vBar += 20 * Atmosphere.windShape(z, 11_000) / samples;
            }
            double g = 9.81 * (1200 * 1273.15 - 1004 * 288.15) / (1004 * 288.15), alpha = 0.1, beta = 0.5, z1 = 2.8;
            double m = Math.PI * 1.225 / g * (Math.pow(2, 2.5) * alpha * alpha * Math.pow(nBar, 3) / Math.pow(z1, 4) * Math.pow(h, 4)
                    + beta * beta * nBar * nBar * vBar / 6 * Math.pow(h, 3));
            assertTrue(m > q / 3 && m < q * 3, "q " + q + ": D&B give " + m + " for the model's " + h + " m");
        }
    }

    @Test
    void collapseRisesWithMassRateAtFixedGas() {
        double last = 0;
        for (double q = 1e6; q <= 1e10; q *= 3) {
            Column.Result r = Column.solve(source(q, 0.01, 0), Column.Air.STANDARD);
            assertTrue(r.collapseShare() >= last - 1e-9, "q " + q + ": " + r.collapseShare() + " after " + last);
            last = r.collapseShare();
        }
        assertTrue(last > 0.5, "a big gas-poor jet mostly collapses: " + last);
        assertEquals(0, Column.solve(source(1e6, 0.01, 0), Column.Air.STANDARD).collapseShare(), "a small one rises whole");
    }

    @Test
    void pastTheTopHatLimitTheMarginsRiseAndMostOfTheMagmaCollapses() {
        // Carazzo, Kaminski & Tait (2015, abstract): in the partial-collapse regime the collapsing share always exceeds 40 %.
        // Trolese et al. (2019): collapse lowers the plume, by up to about 45 % at 1e8 kg/s against partial collapse.
        Column.Result whole = null, partial = null;
        for (double q = 1e6; q <= 1e10 && partial == null; q *= 1.5) {
            Column.Result r = Column.solve(source(q, 0.01, 0), Column.Air.STANDARD);
            if (r.collapseShare() == 0) whole = r;
            else partial = r;
        }
        assertNotNull(whole);
        assertNotNull(partial);
        assertTrue(partial.collapseShare() > 0.4 && partial.collapseShare() < 1, "share " + partial.collapseShare());
        assertTrue(partial.buoyant() && partial.neutralM() < partial.topM(), "the margins spread an umbrella");
        assertTrue(partial.topM() < whole.topM(), partial.topM() + " against " + whole.topM());
    }

    /**
     * A vent of Neri, Di Muro &amp; Rosi (2002, JVGR 115, read), first set (Table 1): pressure-balanced, 600 m wide,
     * 4e8 kg/s, 1123 K, water mass fraction n; the speed from mass conservation at one bar, as theirs (A1 133 m/s at
     * 1.8 wt%). Clasts: 30 and 500 µm, half each, 2400 and 1000 kg/m³ (mean density by volume).
     */
    static Column.Source neriSet1(double n) {
        double rhoS = 1 / (0.5 / 2400 + 0.5 / 1000), rho = 1 / (n * 461.5 * 1123 / 101_325 + (1 - n) / rhoS);
        double u = 4e8 / (rho * Math.PI * 300 * 300);
        return new Column.Source(4e8 * (1 - n), 4e8 * n, 0, u, 1123, 1100, rhoS, 0.5, Math.sqrt(30e-6 * 500e-6), 2,
                Double.POSITIVE_INFINITY, 1);
    }

    /** Share of the source's mass in the plume above the fountain: neither collapsed nor fallen back. */
    static double plume(Column.Result r) {
        return 1 - r.collapseShare() - r.fallShare();
    }

    @Test
    void fountainsCollapseAsHighAsNeriEtAlAndDiMuroEtAlHaveThem() {
        // Neri et al. 2002: run A1 (1.8 wt%) collapses at about 1 km. Neri et al. 2003 (JGR 108, read): 3e8 kg/s, 500 m vent,
        // 1.8 wt%, 1100 K, 141 m/s; collapse at about 1.2 km. With the variable entrainment (Kaminski et al. 2005; Carazzo et al.
        // 2008) the jet at the vent is so dense (Ri about -1.3) that it entrains no air, and the whole column collapses: their
        // 2-10 wt% in the plume above the fountain (deviation, products.md P1) is not there. Their convective shares (10-35 wt%)
        // add the phoenix column and the thermals over the currents: those are lofted from the currents (products P11).
        Column.Result a1 = Column.solve(neriSet1(0.018), Column.Air.STANDARD);
        assertTrue(a1.collapseShare() > 0 && plume(a1) < 0.10, "A1 plume " + plume(a1));
        assertTrue(a1.collapseM() > 500 && a1.collapseM() < 2000, "A1 collapses at " + a1.collapseM());
        double rhoS = 1 / (0.5 / 2400 + 0.5 / 1000);
        Column.Source pf = new Column.Source(3e8 * 0.982, 3e8 * 0.018, 0, 141, 1100, 1100, rhoS, 0.5, 1e-4, 2, Double.POSITIVE_INFINITY, 1);
        Column.Result pf1 = Column.solve(pf, Column.Air.STANDARD);
        assertTrue(pf1.collapseShare() > 0 && plume(pf1) < 0.10, "PF plume " + plume(pf1));
        assertTrue(pf1.collapseM() > 600 && pf1.collapseM() < 2400, "PF collapses at " + pf1.collapseM());
        // C1 (2.8 wt%, transitional): part rises, the fountain collapses at about 3 km
        Column.Result c1 = Column.solve(neriSet1(0.028), Column.Air.STANDARD);
        assertTrue(c1.collapseShare() > 0 && plume(c1) > 0, "C1 plume " + plume(c1));
        assertTrue(c1.collapseM() > 2000 && c1.collapseM() < 4500, "C1 collapses at " + c1.collapseM());
        // D1 (3.0 wt%) is fully buoyant after a brief start-up collapse that a steady model has not; the model's band ends
        // a little higher, at about 3.1 wt%
        assertEquals(0, Column.solve(neriSet1(0.032), Column.Air.STANDARD).collapseShare());
    }

    @Test
    void theCollapsingMixtureIsDenserThanTheAirAtTheStallAndCoolerThanTheVent() {
        // products plan P12b: the collapse's mixture, where it stalls, feeds the surge. It falls because it is denser than
        // the air there; it took in air, so it is cooler than the vent and hotter than the air. A whole column's is 0.
        double[] amb = new double[5];
        Column.Result a1 = Column.solve(neriSet1(0.018), Column.Air.STANDARD), c1 = Column.solve(neriSet1(0.028), Column.Air.STANDARD);
        for (Column.Result r : new Column.Result[] {a1, c1}) {
            Column.Air.STANDARD.at(r.collapseM(), amb);
            assertTrue(r.collapseDensity() > amb[2], "denser than the air at " + r.collapseM() + ": " + r.collapseDensity());
            assertTrue(r.collapseTemperatureK() > amb[0] && r.collapseTemperatureK() < 1123, "temperature " + r.collapseTemperatureK());
            assertTrue(r.collapseSolidsShare() > 0 && r.collapseSolidsShare() < 1, "solids " + r.collapseSolidsShare());
            System.out.printf("collapse %.2f at %.0f m: %.3f kg/m³, %.0f K, solids %.3f%n", r.collapseShare(), r.collapseM(), r.collapseDensity(),
                    r.collapseTemperatureK(), r.collapseSolidsShare());
        }
        assertTrue(a1.collapseShare() < 1 || a1.collapseTemperatureK() > 0, "a total collapse keeps its top's mixture");
        assertTrue(c1.collapseShare() > 0 && c1.collapseShare() < 1, "C1 collapses in part");
        Column.Result whole = Column.solve(neriSet1(0.032), Column.Air.STANDARD);
        assertEquals(0, whole.collapseDensity());
        assertEquals(0, whole.collapseTemperatureK());
    }

    @Test
    void theAirBelowAVentGoesOnHydrostatically() {
        // the standard atmosphere's table starts at the vent; below it the lowest layer's lapse rate goes on down
        Column.Air high = Column.Air.standard(1000);
        double[] below = new double[5], datum = new double[5];
        high.extended(-1000, below);
        Column.Air.STANDARD.at(0, datum);
        assertEquals(datum[0], below[0], 0.1, "temperature at the datum");
        assertEquals(datum[1], below[1], 0.002 * datum[1], "pressure at the datum");
        assertEquals(datum[2], below[2], 0.002 * datum[2], "density at the datum");
    }

    @Test
    void theTransitionOfNeriEtAlSpansAboutHalfAPercentToAPercentAndAHalfOfWater() {
        // Neri et al. 2002: full collapse to fully convective over about 0.5 wt% of water (first set), 1.5 wt% (second set);
        // Di Muro et al. 2004: no sharp threshold. Transitional run C1 (2.8 wt%): about 30 % of the coarse clasts above the
        // fountain, collapse at about 3 km; Di Muro et al.: fountains of the transitional regime collapse from 2 to 5 km, at
        // about 5 km in the early transitional regime. The model's far side keeps about 14 % above the fountain (deviation:
        // about half of theirs, products.md P1).
        double last = 1, lastWhole = Double.NaN, lastPartial = Double.NaN, firstBuoyant = Double.NaN;
        Column.Result edge = null;
        for (double n = 0.010; n <= 0.040 + 1e-9; n += 0.0005) {
            Column.Result r = Column.solve(neriSet1(n), Column.Air.STANDARD);
            assertTrue(r.collapseShare() <= last + 1e-9, "more water, less collapse: " + n);
            last = r.collapseShare();
            if (r.collapseShare() >= 1) lastWhole = n;
            if (r.collapseShare() > 0) {
                lastPartial = n;
                edge = r;
            } else if (Double.isNaN(firstBuoyant)) {
                firstBuoyant = n;
            }
        }
        assertNotNull(edge);
        double width = firstBuoyant - lastWhole;
        assertTrue(width >= 0.004 && width <= 0.015, "transition " + lastWhole + " to " + firstBuoyant);
        assertTrue(firstBuoyant >= 0.028 && firstBuoyant <= 0.033, "fully buoyant from " + firstBuoyant + " (D1: 3.0 wt%)");
        assertTrue(plume(edge) > 0.10 && plume(edge) < 0.5, "at the edge " + plume(edge) + " at " + lastPartial);
        assertTrue(edge.collapseM() > 3000 && edge.collapseM() < 6000, "edge collapses at " + edge.collapseM());
    }

    @Test
    void theCollapseThresholdOfMountStHelensFallsInTheFieldBand() {
        // Carazzo, Kaminski & Tait 2008 (JVGR 178, read), 18 May 1980: 2.3 wt%, 1200 K, free decompression; the column
        // collapsed at 2.5-5e8 kg/s (run-out of the flows), their variable-entrainment model puts the threshold inside that
        // band; with a constant 0.1 the threshold is an order of magnitude too high. The model's collapse sets in at the
        // top-hat limit.
        double first = Double.NaN;
        for (double q = 1e7; q <= 1e10 && Double.isNaN(first); q *= 1.05) {
            Column.Result r = Column.solve(new Column.Source(q * 0.977, q * 0.023, 0, 138 * Math.sqrt(2.3), 1200, 1100, 1500, 0.5, 5e-4, 2,
                    Double.POSITIVE_INFINITY, 1), Column.Air.STANDARD);
            if (r.collapseShare() > 0) first = q;
        }
        assertTrue(first > 2e8 && first < 6e8, "collapse from " + first + " kg/s");
    }

    @Test
    void entrainmentFollowsTheRichardsonNumber() {
        // Kaminski et al. 2005 / Carazzo et al. 2008: a pure jet entrains at C/2 = 0.0675 (about 0.07 measured); negative
        // buoyancy cuts it, by 0.091 per unit of Ri at the vent (A = 1.1); a pure plume, Ri = 8α/5 in uniform air, at about
        // 0.13 with A = 1.42 (0.12-0.16 measured)
        assertEquals(0.0675, Column.entrainment(0, 100, 100, 0, 200), 1e-9);
        assertEquals(0.0675 - 0.0909 * 0.3, Column.entrainment(-0.3 * 100 * 100 / 100, 100, 100, 0, 200), 1e-4);
        assertEquals(0, Column.entrainment(-9.81 * 9, 300, 130, 0, 600), "a very dense jet entrains nothing (floor)");
        double alpha = 0.1;
        for (int i = 0; i < 50; i++) alpha = Column.entrainment(1.6 * alpha * 100 * 100 / 100, 100, 100, 100, 2);
        assertTrue(alpha > 0.12 && alpha < 0.16, "pure plume " + alpha);
        assertEquals(1.1, Column.jetShape(0), 1e-12);
        assertEquals(Column.jetShape(10 - 1e-9), Column.jetShape(10 + 1e-9), 1e-6);
        assertEquals(Column.jetShapeSlope(10 - 1e-9), Column.jetShapeSlope(10 + 1e-9), 1e-6);
    }

    @Test
    void theOldRichardsonClosureSaysTheSameDirection() {
        // conduit.collapseRichardson (0.03), kept only as a reference (D3): half collapse at Ri = 0.03 of the jet at the vent
        double lastRi = 0, lastShare = 0;
        for (double q = 1e7; q <= 1e10; q *= 3) {
            Column.Result r = Column.solve(source(q, 0.01, 0), Column.Air.STANDARD);
            double rho = 1 / (0.01 * 461.5 * 1273.15 / 101_325 + 0.99 / 1500), radius = r.sourceRadiusM();
            double ri = 9.81 * radius * (rho - 1.225) / (1.225 * 150 * 150);
            double lumped = ri * ri / (ri * ri + 0.03 * 0.03);
            assertTrue(lumped >= lastRi && r.collapseShare() >= lastShare - 1e-9);
            lastRi = lumped;
            lastShare = r.collapseShare();
        }
    }

    @Test
    void aWetColumnCollapsesPastAboutAThirdWater() {
        // Koyaguchi & Woods (1996): the water's heat of boiling makes the column dense; collapse past a water/magma ratio of about 0.3
        assertEquals(0, Column.solve(source(1e6, 0.03, 0.2e6), Column.Air.STANDARD).collapseShare());
        Column.Result wet = Column.solve(source(1e6, 0.03, 0.5e6), Column.Air.STANDARD);
        assertTrue(wet.collapseShare() > 0.9, "collapse " + wet.collapseShare());
        assertTrue(wet.sourceTemperatureK() <= Column.BOILING_K + 1e-9 && wet.liquidShare() > 0, "water left liquid at boiling");
        double last = -1;
        for (double ratio = 0; ratio <= 1; ratio += 0.05) {
            double top = Column.solve(source(1e6, 0.03, 1e6 * ratio), Column.Air.STANDARD).sourceTemperatureK();
            assertTrue(last < 0 || top <= last + 1e-9, "more water, cooler source");
            last = top;
        }
    }

    @Test
    void cobblesAJetCannotLiftFallBackAndAshRises() {
        Column.Result ash = Column.solve(source(1e6, 0.03, 0), Column.Air.STANDARD);
        assertTrue(ash.fallShare() < 0.01, "fine ash is held up but for its coarsest tail: " + ash.fallShare());
        Column.Source clots = new Column.Source(1e6 * 0.99, 1e6 * 0.01, 0, 100, 1473, 1200, 1500, 0.5, 0.05, 2, Double.POSITIVE_INFINITY, 1);
        Column.Result fountain = Column.solve(clots, Column.Air.STANDARD);
        assertTrue(fountain.fallShare() > 0.2, "a basaltic fountain's clots fall back: " + fountain.fallShare());
        assertTrue(fountain.fallShare() + fountain.collapseShare() <= 1 + 1e-12);
        // the jet's sieve: a column that only got clasts finer than it can hold keeps them all
        Column.Source sieved = new Column.Source(1e6 * 0.99, 1e6 * 0.01, 0, 100, 1473, 1200, 1500, 0.5, 0.05, 2, 1e-3, 1);
        assertEquals(0, Column.solve(sieved, Column.Air.STANDARD).fallShare(), 1e-12);
        Column.Source coarser = new Column.Source(1e6 * 0.99, 1e6 * 0.01, 0, 100, 1473, 1200, 1500, 0.5, 0.05, 2, 0.5, 1);
        double share = Column.solve(coarser, Column.Air.STANDARD).fallShare();
        assertTrue(share > 0 && share < fountain.fallShare(), "a truncated tail falls less: " + share);
    }

    @Test
    void aPlinianColumnReachesTheStratosphereAndASmallOneDoesNot() {
        Column.Result big = Column.solve(source(1e8, 0.04, 0), Column.Air.STANDARD);
        assertTrue(big.stratosphereShare() > 0.5 && big.tropopauseM() == 11_000, "share " + big.stratosphereShare());
        assertEquals(0, Column.solve(source(1e5, 0.04, 0), Column.Air.STANDARD).stratosphereShare());
    }

    @Test
    void theUmbrellaGrowsAsTimeToTwoThirdsAndStallsUpwindInWind() {
        Column.Result r = Column.solve(source(1e8, 0.04, 0), Column.Air.STANDARD);
        double r1 = r.umbrellaRadiusM(1000, 0.2), r8 = r.umbrellaRadiusM(8000, 0.2);
        assertEquals(4, r8 / r1, 1e-9);
        assertTrue(r.umbrellaThicknessM() > 0 && r1 > r.neutralRadiusM());
        assertEquals(Double.POSITIVE_INFINITY, r.upwindReachM(0.2));
        double reach = Column.solve(source(1e8, 0.04, 0), windy(30)).upwindReachM(0.2);
        assertTrue(reach > 1000 && reach < 1e6, "upwind reach " + reach);
    }

    @Test
    void theResultIsTheSameWithOrWithoutTheCache() {
        for (double q : new double[] {3e5, 2e9}) {
            Column.Source s = source(q, 0.02, 0);
            Column.Result a = Column.solve(s, windy(15)), b = Column.uncached(s, windy(15));
            assertEquals(a.collapseShare(), b.collapseShare());
            assertEquals(a.topM(), b.topM());
            assertEquals(a.neutralM(), b.neutralM());
            assertArrayEquals(a.centreline(), b.centreline());
        }
        assertNull(Column.solve(new Column.Source(0, 0, 0, 100, 1300, 1200, 1500, 0.5, 5e-4, 2, Double.POSITIVE_INFINITY, 1), Column.Air.STANDARD));
    }

    @Test
    void airTablesOfTheSameValuesAreEqualAndOneWithoutInputIsKept() {
        Atmosphere.Column c = new Atmosphere.Column(290, 0.5, 12_000, 10, 1, 0, false, 0);
        Column.Air a = Column.Air.of(c, null, 0, 0, 500, 0), b = Column.Air.of(c, null, 0, 0, 500, 0);
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertSame(a, Column.Air.of(a, c, null, 0, 0, 500, 7));
        assertNotEquals(a, Column.Air.of(c, null, 0, 0, 600, 0));
        assertEquals(101_325, Column.Air.STANDARD.pressurePa(), 1e-6);
        assertEquals(0.0107, Column.Air.STANDARD.buoyancyFrequency(1000), 3e-4, "standard troposphere: N about 0.0107 /s");
    }

    @Test
    void ashThinsOutUpTheColumnAndLeavesTheVentAtTheJetsSpeed() {
        Column.Result r = Column.solve(source(1e6, 0.03, 0), Column.Air.STANDARD);
        float[] speed = r.centrelineSpeed();
        assertEquals(150, speed[0], 1.5, "the jet leaves at its exit speed");
        double ash = 1e6 * 0.97, last = Double.POSITIVE_INFINITY;
        for (int i = 0; i < Column.CENTRELINE - 1; i++) {
            double c = r.ashKgPerM3(i, ash);
            assertTrue(c > 0 && c < last, "air entrained on the way up dilutes the ash, point " + i + ": " + c);
            last = c;
        }
        // flux conservation at the vent: the whole ash flux through π r0² u0
        assertEquals(ash / (Math.PI * r.sourceRadiusM() * r.sourceRadiusM() * speed[0]), r.ashKgPerM3(0, ash), 1e-3 * r.ashKgPerM3(0, ash));
    }

    @Test
    void extinctionPerKgFollowsTheSauterDiameterOfTheSizes() {
        // checked against a sum over the sizes: d32 = Σ mass / Σ (mass / d), the mass by size log-normal in φ
        for (double max : new double[] {Double.POSITIVE_INFINITY, 1e-3, 1e-4}) {
            Column.Source s = new Column.Source(1e6, 3e4, 0, 150, 1273.15, 1200, 1500, 0.5, 5e-4, 2, max, 1);
            Column.Result r = Column.solve(s, Column.Air.STANDARD);
            double median = r.source().grainMedianM(), cut = r.source().grainMaxM(); // as solved: bucketed to 1 %
            double mass = 0, perD = 0;
            for (double phi = -20; phi <= 30; phi += 1e-3) {
                double d = 1e-3 * Math.pow(2, -phi);
                if (d > cut) continue;
                double z = (phi + Math.log(median / 1e-3) / Math.log(2)) / 2;
                double f = Math.exp(-z * z / 2);
                mass += f;
                perD += f / d;
            }
            double d32 = mass / perD;
            assertEquals(1.5 * 2 / (1500 * d32), r.extinctionM2PerKg(), 1e-3 * r.extinctionM2PerKg(), "cut at " + max);
        }
    }
}
