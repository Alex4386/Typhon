package me.alex4386.typhon.core.physics;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** A dry vent's output does not depend on the magma–water model: every field is what it was before P14a, bit for bit. */
class ConduitTest {
    static final ConduitConfig C = new ConduitConfig();

    /**
     * An unfragmented exit is all lava, less the share the kept collapse shortcut takes (products P16e): no dome product. A
     * dome is named by its stiff lava, by the classifier and by the style solver alike.
     */
    @Test
    void aStiffEffusiveExitIsAllLavaLessItsCollapseAndIsNamedADome() {
        VentOutput o = Conduit.solve(new ConduitInput(5000, 10, 2700, C), new Magma(72, 950, 0.1, 0), 5e6, VentEnvironment.DRY);
        assertTrue(o.massRateKgPerS > 0, "it erupts");
        assertEquals(0, o.bombKgPerS + o.ashKgPerS, "unfragmented");
        assertTrue(o.exitViscosityPaS >= EruptionClassifier.VISCOUS_MAGMA_PA_S, "stiff: " + o.exitViscosityPaS);
        double stiff = o.exitViscosityPaS / (o.exitViscosityPaS + C.domeViscosityPaS);
        assertEquals(o.massRateKgPerS * stiff * o.porosity / C.fragmentationPorosity, o.pdcKgPerS, 1e-9 * o.massRateKgPerS);
        assertEquals(o.massRateKgPerS, o.lavaKgPerS + o.pdcKgPerS, 1e-9 * o.massRateKgPerS);
        assertEquals(EruptionClassifier.Style.LAVA_DOME, EruptionClassifier.style(o));
        StyleSolver.StyleSolution s = (StyleSolver.StyleSolution) StyleSolver.solve(EruptionClassifier.Style.LAVA_DOME, null, Double.NaN,
                VentEnvironment.DRY, StyleSolverTest.OPEN, StyleSolverTest.BASALT);
        VentOutput d = s.predicted();
        assertEquals(EruptionClassifier.Style.LAVA_DOME, EruptionClassifier.style(d));
        assertEquals(d.massRateKgPerS, d.lavaKgPerS + d.pdcKgPerS, 1e-9 * d.massRateKgPerS);
    }

    static String[] dryCases() {
        VentOutput basalt = Conduit.solve(new ConduitInput(5000, 2, 2700, C), new Magma(50, 1200, 0.5, 0.05), 1e7, VentEnvironment.DRY);
        VentOutput rhyolite = Conduit.solve(new ConduitInput(5000, 15, 2700, C), new Magma(70, 850, 5, 0.1, 0.05, 0.2), 2e7, VentEnvironment.DRY);
        VentOutput fissure = Conduit.solve(new ConduitInput(3000, 3, 2900, C, new Fissure(new double[] {300, 300}, new double[] {1, 0.8},
                new double[] {1, 1})), new Magma(50, 1180, 0.6, 0), 2e6, VentEnvironment.DRY);
        return new String[] {fingerprint(basalt), fingerprint(rhyolite), fingerprint(fissure)};
    }

    /** Every field of an output, recursively through the column's result, each double as its exact bits. */
    static String fingerprint(Object o) {
        StringBuilder b = new StringBuilder();
        append(b, "", o);
        return b.toString();
    }

    private static void append(StringBuilder b, String path, Object o) {
        if (o == null) {
            b.append(path).append("=null;");
            return;
        }
        if (o instanceof Double d) {
            b.append(path).append('=').append(Long.toHexString(Double.doubleToRawLongBits(d))).append(';');
            return;
        }
        if (o instanceof Number || o instanceof Boolean || o instanceof Enum<?> || o instanceof String) {
            b.append(path).append('=').append(o).append(';');
            return;
        }
        if (o instanceof double[] a) {
            for (int i = 0; i < a.length; i++) append(b, path + "[" + i + "]", a[i]);
            return;
        }
        if (o instanceof float[] a) {
            for (int i = 0; i < a.length; i++) append(b, path + "[" + i + "]", (double) a[i]);
            return;
        }
        if (o instanceof Object[] a) {
            for (int i = 0; i < a.length; i++) append(b, path + "[" + i + "]", a[i]);
            return;
        }
        try {
            if (o.getClass().isRecord()) {
                for (RecordComponent rc : o.getClass().getRecordComponents()) {
                    rc.getAccessor().setAccessible(true);
                    append(b, path + "." + rc.getName(), rc.getAccessor().invoke(o));
                }
                return;
            }
            Field[] fields = o.getClass().getDeclaredFields();
            Arrays.sort(fields, Comparator.comparing(Field::getName));
            for (Field f : fields) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                append(b, path + "." + f.getName(), f.get(o));
            }
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * The three dry vents' fingerprints ({@code conduit-dry-before-p14a.txt}, one line each), first as the code before P14a gave
     * them, regenerated after the jet's wall friction, the bubbly balance and the gas slugs moved the dry physics on purpose.
     * Every field there is the same now; a field added since is zero.
     */
    @Test
    void aDryVentsOutputIsBitIdenticalToBefore() throws IOException {
        List<String> before;
        try (InputStream in = ConduitTest.class.getResourceAsStream("conduit-dry-before-p14a.txt")) {
            assertNotNull(in);
            before = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().filter(l -> !l.isBlank()).toList();
        }
        String[] now = dryCases();
        assertEquals(before.size(), now.length);
        for (int i = 0; i < now.length; i++) {
            Map<String, String> was = fields(before.get(i)), is = fields(now[i]);
            for (var e : was.entrySet()) assertEquals(e.getValue(), is.get(e.getKey()), "case " + i + " field " + e.getKey());
            for (var e : is.entrySet()) {
                if (!was.containsKey(e.getKey())) assertEquals("0", e.getValue(), "case " + i + " new field " + e.getKey());
            }
        }
    }

    /**
     * Water over a submerged rim: critical flow over a broad-crested weir, Q = L_b √g (2/3 H)^{3/2} (USBR Water Measurement
     * Manual 2001, eq. 2-38); in the manual's units the theoretical coefficient is 3.09 ft^{1/2}/s.
     */
    @Test
    void standingWaterRunsInOverABroadCrestedWeir() {
        for (double b : new double[] {1, 12.6, 300}) {
            for (double h : new double[] {0.5, 1, 8, 40}) {
                double textbook = 1000 * b * Math.sqrt(Magma.GRAVITY) * Math.pow(2.0 / 3.0 * h, 1.5);
                assertEquals(textbook, Conduit.weirKgPerS(C, b, h), 1e-12 * textbook);
            }
        }
        double ft = 0.3048;
        double usbr = 3.09 * (1 / ft) * Math.pow(1 / ft, 1.5) * ft * ft * ft * 1000; // 1 m of crest under 1 m, kg/s
        assertEquals(usbr, Conduit.weirKgPerS(C, 1, 1), 0.002 * usbr);
        assertEquals(0, Conduit.weirKgPerS(C, 10, 0));
    }

    /**
     * Under standing water the water's steam expands only to the vent's pressure where the jet mixes with the water (products
     * P15a): the work per kg of wet magma falls as the vent goes deeper, and none is done once the vent's pressure is past
     * region 3 (16.53 MPa, about 1.67 km of fresh water).
     */
    @Test
    void wetWorkPerKgFallsWithTheVentsWaterDepth() {
        ConduitInput in = new ConduitInput(5000, 2, 2700, C);
        Magma m = new Magma(50, 1200, 0.5, 0.05);
        double aquifer = 0.2 * Conduit.solve(in, m, 1e7, VentEnvironment.DRY).massRateKgPerS;
        double before = Double.POSITIVE_INFINITY;
        for (double d : new double[] {5, 30, 100, 300, 1000, 1500}) {
            VentOutput o = Conduit.solve(in, m, 1e7, new VentEnvironment(d, aquifer));
            double perKg = o.wetKgPerS > 0 ? o.wetWorkW / o.wetKgPerS : 0;
            if (d == 5) assertTrue(perKg > 0, "shallow water works");
            assertTrue(perKg < before || perKg == 0 && before == 0, d + " m: " + perKg + " J/kg after " + before);
            before = perKg;
        }
        for (double d : new double[] {1700, 2500}) {
            VentOutput o = Conduit.solve(in, m, 1e7, new VentEnvironment(d, aquifer));
            assertEquals(0, o.wetWorkW, d + " m: past region 3 the water does no work");
            assertEquals(0, o.wetKgPerS, d + " m");
        }
    }

    /**
     * A magmatic jet whose mixed rise falls short of the surface makes no column: it all falls back as the submarine fountain,
     * booked with the density currents, its gas into the water (Head &amp; Wilson 2003).
     */
    @Test
    void aJetShortOfTheSurfaceIsASubmarineFountain() {
        ConduitInput in = new ConduitInput(5000, 2, 2700, C);
        double d = 400;
        VentOutput o = Conduit.solve(in, new Magma(50, 1200, 4, 0.5, 0.1, 0.05), 1e7, new VentEnvironment(d));
        assertTrue(o.fragmentationDepthM > 0, "the magma fragments under " + d + " m of water");
        assertTrue(o.submarineRiseM > 0 && o.submarineRiseM < d, "rise " + o.submarineRiseM);
        assertNull(o.column);
        assertEquals(0, o.plumeHeightM);
        assertEquals(0, o.columnKgPerS);
        assertEquals(0, o.columnGasKgPerS);
        assertTrue(o.submarineFountainKgPerS > 0);
        assertEquals(2 * o.submarineRiseM, o.submarineRunoutM, 1e-9 * o.submarineRunoutM);
        assertTrue(o.submarineTemperatureK < 373.15, "the mix stays far below boiling: " + o.submarineTemperatureK);
        // the mass is all booked: the fountain with the density currents
        double booked = o.lavaKgPerS + o.bombKgPerS + o.ashKgPerS + o.pdcKgPerS;
        assertEquals(o.massRateKgPerS, booked, 1e-9 * o.massRateKgPerS);
        assertTrue(o.pdcKgPerS >= o.submarineFountainKgPerS);
        // the gas the column carried went into the water, not the air; the books still close
        assertTrue(o.dissolvedCo2KgPerS > 0 && o.dissolvedH2oKgPerS > 0);
        assertEquals(o.dissolvedH2oKgPerS + o.dissolvedCo2KgPerS + o.dissolvedSo2KgPerS + o.dissolvedH2sKgPerS + o.dissolvedHclKgPerS
                + o.dissolvedHfKgPerS, o.dissolvedKgPerS, 1e-12 * o.dissolvedKgPerS);
        assertEquals(o.h2oKgPerS + o.co2KgPerS + o.so2KgPerS + o.h2sKgPerS + o.hclKgPerS + o.hfKgPerS, o.gasKgPerS, 1e-12 * (o.gasKgPerS + 1));
        assertEquals(0, o.buoyantGasShare());
    }

    /** Water much shallower than the mixing height h_m = 6 W mixes into only d / h_m of the jet: most of the column goes on up. */
    @Test
    void aShallowVentKeepsMostOfItsColumn() {
        ConduitInput in = new ConduitInput(5000, 15, 2700, C);
        double d = 5, share = SubmarineJet.mixedShare(30, d);
        VentOutput o = Conduit.solve(in, new Magma(70, 850, 5, 0.1, 0.05, 0.2), 2e7, new VentEnvironment(d));
        assertTrue(share < 0.05, "d << 6W: " + share);
        assertTrue(o.submarineMixedKgPerS > 0);
        double before = o.submarineMixedKgPerS / share;
        assertTrue(o.columnKgPerS >= (1 - share) * before * (1 - 1e-12), o.columnKgPerS + " of " + before);
        assertNotNull(o.column);
        assertTrue(o.plumeHeightM > 0);
    }

    /** Stiff dome lava: Soufrière 1979's basaltic andesite (Huppert et al. 1982), degassed, 45 % crystals. */
    static final Magma DOME_LAVA = new Magma(55, 1000, 0.1, 0.45);

    /**
     * Lava standing over the vent loads its exit (Huppert et al. 1982 sec. 5d): the same conduit erupts less under a column of
     * h, linearly in h while its flow is laminar (their eq. 5.8, Q = K (h_f − h)), and nothing once ρ g h is all the driving
     * pressure.
     */
    @Test
    void aLavaColumnOverTheVentLoadsItsExit() {
        ConduitInput in = new ConduitInput(3000, 10, 2700, C);
        double rhoPond = 2500, g = Magma.GRAVITY;
        VentOutput dry = Conduit.solve(in, DOME_LAVA, 5e6, VentEnvironment.DRY);
        assertTrue(dry.massRateKgPerS > 0 && dry.fountainKgPerS == 0, "an effusive vent: " + dry.massRateKgPerS + " kg/s");
        double hf = dry.drivingPressurePa / (rhoPond * g);
        for (double share : new double[] {0.25, 0.5, 0.75}) {
            VentOutput o = Conduit.solve(in, DOME_LAVA, 5e6, VentEnvironment.DRY.withPond(share * hf, null).withPondDensity(rhoPond));
            assertEquals((1 - share) * dry.massRateKgPerS, o.massRateKgPerS, 0.02 * dry.massRateKgPerS, "at " + share + " h_f (h_f " + hf + " m)");
            assertEquals(dry.drivingPressurePa - rhoPond * g * share * hf, o.drivingPressurePa, 1e-6 * dry.drivingPressurePa);
        }
        assertTrue(Conduit.solve(in, DOME_LAVA, 5e6, VentEnvironment.DRY.withPond(0.995 * hf, null).withPondDensity(rhoPond)).massRateKgPerS > 0);
        assertEquals(0, Conduit.solve(in, DOME_LAVA, 5e6, VentEnvironment.DRY.withPond(1.005 * hf, null).withPondDensity(rhoPond)).massRateKgPerS,
                "the column stands at h_f: nothing erupts");
    }

    /** Where the standing lava's density is not known its weight is the magma's own, as Huppert et al.'s eq. 5.7 has it. */
    @Test
    void aColumnOfUnknownDensityWeighsAsTheMagma() {
        ConduitInput in = new ConduitInput(3000, 10, 2700, C);
        VentOutput dry = Conduit.solve(in, DOME_LAVA, 5e6, VentEnvironment.DRY);
        VentOutput o = Conduit.solve(in, DOME_LAVA, 5e6, VentEnvironment.DRY.withPond(20, null));
        assertEquals(dry.drivingPressurePa - DOME_LAVA.density() * Magma.GRAVITY * 20, o.drivingPressurePa, 1e-6 * dry.drivingPressurePa);
    }

    /** A fountain under a pond feels its weight once: the flow falls and the jet leaves the pond slower; a heavier pond more so. */
    @Test
    void aFountainUnderAPondFeelsItsWeightOnce() {
        ConduitInput in = new ConduitInput(3000, 10, 2900, C);
        Magma basalt = new Magma(50, 1150, 0.6, 0);
        VentOutput dry = Conduit.solve(in, basalt, 1e5, VentEnvironment.DRY);
        VentOutput light = Conduit.solve(in, basalt, 1e5, VentEnvironment.DRY.withPond(5, null).withPondDensity(1000));
        VentOutput heavy = Conduit.solve(in, basalt, 1e5, VentEnvironment.DRY.withPond(5, null).withPondDensity(2000));
        assertTrue(dry.fountainKgPerS > 0 && light.fountainKgPerS > 0, "it fountains");
        assertTrue(light.massRateKgPerS < dry.massRateKgPerS && heavy.massRateKgPerS < light.massRateKgPerS,
                dry.massRateKgPerS + ", " + light.massRateKgPerS + ", " + heavy.massRateKgPerS + " kg/s");
        assertTrue(light.fountainHeightM < dry.fountainHeightM && heavy.fountainHeightM < light.fountainHeightM,
                dry.fountainHeightM + ", " + light.fountainHeightM + ", " + heavy.fountainHeightM + " m");
        assertTrue(light.pondKgPerS > 0);
        // the fragmentation level stands nearer the pond's base by the load, so the dense column is longer: the drive falls by more
        assertTrue(light.drivingPressurePa <= dry.drivingPressurePa - 1000 * Magma.GRAVITY * 5, light.drivingPressurePa + " Pa");
    }

    private static Map<String, String> fields(String fingerprint) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String kv : fingerprint.split(";")) {
            int eq = kv.indexOf('=');
            if (eq > 0) m.put(kv.substring(0, eq), kv.substring(eq + 1));
        }
        return m;
    }
}
