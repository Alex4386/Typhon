package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.plumbing.SeismicEvent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The crust breaks with the strength of a rock mass, not of a laboratory sample (owner decision of 2026-12-12). */
class RockMassTest {
    @Test
    void hardRockMassesHaveTheTensileStrengthsMeasuredInSitu() {
        for (BlockKind kind : new BlockKind[] {BlockKind.ROCK, BlockKind.BASALT, BlockKind.ANDESITE, BlockKind.DACITE, BlockKind.RHYOLITE,
                BlockKind.GRANITE, BlockKind.GABBRO, BlockKind.DOLERITE, BlockKind.DENSE_ROCK}) {
            double t = RockTable.tensileStrengthPa(kind), c = RockTable.cohesionPa(kind);
            System.out.printf("%-12s GSI %3.0f  T %.2f MPa  c %.2f MPa%n", kind, RockTable.gsi(kind), t / 1e6, c / 1e6);
            // hydraulic fracturing in situ: 0.5–6 MPa (Gudmundsson 2011; verify); Hoek–Brown sits at its low end
            assertTrue(t > 0.4e6 && t < 6e6, kind + " T " + t);
            assertTrue(t < RockTable.intactTensileStrengthPa(kind) / 5, kind + ": far below a laboratory sample");
            assertTrue(c > 1e6 && c < 6e6, kind + " c " + c);
        }
        assertEquals(0, RockTable.tensileStrengthPa(BlockKind.CLAY));
    }

    /**
     * At GSI 100 the generalised criterion is the original one (a = 1/2, s = 1, m_b = m_i), whose Mohr
     * envelope is closed-form (Hoek 1983; Hoek &amp; Brown 1997 eq. 6–9): τ = (cot φ_i − cos φ_i) m σ_ci / 8,
     * φ_i = arctan(1 / √(4 h cos² θ − 1)), h = 1 + 16 (m σ_n + s σ_ci) / (3 m² σ_ci),
     * θ = (90° + arctan(1 / √(h³ − 1))) / 3. At σ_n = 0 that is the cohesion.
     */
    @Test
    void theCohesionIsTheEnvelopeAtNoNormalStress() {
        double sci = 150e6, m = 25;
        double[] tc = RockTable.hoekBrown(sci, m, 100);
        assertEquals(sci / m, tc[0], 1e-9 * tc[0], "T = s σ_ci / m_b");
        double h = 1 + 16 * sci / (3 * m * m * sci);
        double theta = (Math.PI / 2 + Math.atan(1 / Math.sqrt(h * h * h - 1))) / 3;
        double phi = Math.atan(1 / Math.sqrt(4 * h * Math.cos(theta) * Math.cos(theta) - 1));
        double tau = (1 / Math.tan(phi) - Math.cos(phi)) * m * sci / 8;
        assertEquals(tau, tc[1], 1e-6 * tau);
        // a weaker mass keeps less of both
        double[] weak = RockTable.hoekBrown(sci, m, 50);
        assertTrue(weak[0] < tc[0] / 10 && weak[1] < tc[1] / 5);
    }

    /** The generic crust, with water in the pores hydrostatic from the ground. */
    private static Seismicity wetCrust(StressCells cells) {
        Seismicity s = SeismicityTest.seismicity(cells, SeismicityTest.GRID, CrustColumn.uniform(0, BlockKind.ROCK));
        s.field.pore((x, elevation, z) -> Math.max(0, -elevation) * 1000 * 9.81);
        return s;
    }

    /**
     * Kanamori &amp; Anderson (1975), Allmann &amp; Shearer (2009): earthquakes drop 1–10 MPa, whatever their
     * size. A body 1 km down whose overpressure rises to 20 MPa breaks its roof; the first failure of each
     * cell sheds its cohesion and the friction above the residual, c + (μ − μ_r) σ_n'.
     */
    @Test
    void aFirstShearFailureDropsOneToTenMegapascals() {
        StressCells cells = new StressCells(null);
        Seismicity s = wetCrust(cells);
        List<Seismicity.Rupture> all = new ArrayList<>();
        for (double p = 1e6; p <= 20e6; p += 1e6)
            all.addAll(SeismicityTest.update(s, List.of(new Seismicity.Sphere(3, 0, -1000, 0, 300, p))));
        Set<Long> seen = new HashSet<>();
        int first = 0;
        double low = Double.POSITIVE_INFINITY, high = 0;
        for (Seismicity.Rupture r : all) {
            long key = ((long) r.x() << 40) ^ ((long) r.y() << 20) ^ (r.z() & 0xFFFFF);
            if (!seen.add(key) || r.mode() != Failure.Mode.SHEAR) continue;
            first++;
            low = Math.min(low, r.dropPa());
            high = Math.max(high, r.dropPa());
        }
        System.out.printf("first shear failures %d, drops %.2f–%.2f MPa%n", first, low / 1e6, high / 1e6);
        assertTrue(first >= 10, "an inflating body breaks its roof in shear: " + first);
        assertTrue(low >= 1e6 && high <= 10e6, "drops " + low + " to " + high);
    }

    /**
     * Dikes rising through the crust: every failure's magnitude is that of a volcano-tectonic swarm. One
     * 40 m cell slipping 1–10 MPa is M 0.8–1.4; swarms around dikes are M −1 to 3 with a mean near 1
     * (Roman &amp; Cashman 2006; White &amp; McCausland 2016; verify). Laboratory strengths gave about 35 MPa,
     * M 1.8 for every cell.
     */
    @Test
    void aDikeSwarmHasTheMagnitudesOfVolcanoTectonicCatalogues() {
        Seismicity s = wetCrust(new StressCells(null));
        List<Seismicity.Rupture> all = new ArrayList<>();
        for (int d = 0; d < 3; d++)
            for (double tip = -3000; tip <= -600; tip += 200)
                all.addAll(SeismicityTest.update(s, List.of(Seismicity.Sheet.dike(10 + d, 30 * d, -20 * d, 0.4 + 0.2 * d, 800, -3500, tip, 1.0))));
        assertTrue(all.size() >= 20, "a swarm: " + all.size());
        double[] mw = new double[all.size()];
        for (int i = 0; i < mw.length; i++) mw[i] = SeismicEvent.magnitude(all.get(i).momentNm());
        java.util.Arrays.sort(mw);
        double median = mw[mw.length / 2];

        System.out.printf("%d events, M %.2f to %.2f, median %.2f%n", mw.length, mw[0], mw[mw.length - 1], median);
        assertTrue(mw[0] >= -1 && mw[mw.length - 1] <= 3, "range " + mw[0] + " to " + mw[mw.length - 1]);
        assertTrue(median > 0.3 && median < 1.6, "median " + median);
    }
}
