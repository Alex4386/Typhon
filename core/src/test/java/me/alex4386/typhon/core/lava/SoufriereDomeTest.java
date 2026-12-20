package me.alex4386.typhon.core.lava;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.testing.TerrainWorld;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Domes that emerge from the lava field on flat ground, against Huppert et al. 1982 (the Soufrière 1979
 * dome, Table II) and Fink & Griffiths 1998 (interior strength; regime order by Ψ_B).
 */
class SoufriereDomeTest {
    static final int GROUND = 100;
    static final double DAY = 86400;
    /** Huppert et al. 1982 Table II up to day 90 (t = 0 on 6 May 1979): day, radius (m), height (m), volume (m³). */
    static final double[][] TABLE_II = {
            {0, 0, 0, 0}, {1, 30, 30, 8.5e4}, {8, 150, 69, 2.3e6}, {19, 275, 82, 11.9e6}, {43, 363, 100, 26.2e6},
            {57, 378, 117, 31.2e6}, {65, 394, 117, 35.0e6}, {69, 394, 120, 35.4e6}, {90, 410, 123, 39.5e6}};
    /**
     * Model against Table II, as a share of the observed radius and height (flagged): the volumes are
     * within about 10 % (flat top and 35° margins taken) and the outline was lobate, not round.
     */
    static final double TOLERANCE = 0.2;
    /**
     * The Soufrière lava: 55 wt% SiO2, 45 % phenocrysts (Huppert et al. 1982 Table III and text). 1045 °C
     * lies in their 1000 ± 50 °C and is where the phase model holds those 45 % in equilibrium, so the lava
     * neither melts nor grows crystals as it leaves the vent.
     */
    static final Magma SOUFRIERE = new Magma(55, 1045, 0.1, 0.45);

    /** Height of the ground or the lava standing on it over the original ground (m). */
    static double surfaceM(LavaField field, TerrainWorld world, int x, int z) {
        LavaField.Cell cell = field.lava.columns.get(Keys.column(x, z));
        double block = field.scale.metresPerBlock();
        if (cell != null && cell.field == field && cell.rock < 0) return (cell.base - GROUND) * block + cell.above();
        return (world.surfaceY(x, z) - GROUND) * block;
    }

    /** Mean of the four radii along the axes (Huppert's survey lines averaged), to the middle of the last column. */
    static double radiusM(LavaField field, TerrainWorld world) {
        double sum = 0;
        int[][] axes = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] d : axes) {
            int r = 0;
            for (int i = 1; i < 400; i++) if (surfaceM(field, world, d[0] * i, d[1] * i) > 0.01) r = i;
            sum += (r + 0.5) * field.scale.metresPerBlock();
        }
        return sum / 4;
    }

    /** Runs a vent at the origin at {@code m3PerS} from {@code fromS} to {@code toS} on the field's clock. */
    static void erupt(LavaField field, TerrainWorld world, double m3PerS, double fromS, double toS) {
        field.source(0, 0, m3PerS, SOUFRIERE, 0);
        for (double t = fromS; t < toS; ) {
            double dt = Math.min(600, toS - t);
            field.lava.advance(world, dt);
            field.step(world, dt);
            t += dt;
        }
    }

    /**
     * The 1979 dome replayed with the volumes of Table II, the rate constant between two surveys (their fit
     * V = 0.0248 t^1.36, eq. 5.1, misses the table by 40 % at day 19 as printed, so the table is used).
     * 20 m columns (the default 1 s internal step becomes 2 s): 90 days of a 400 m dome at 10 m columns
     * take hours. The simulated time is the whole 90 days.
     */
    @Test
    @Tag("long")
    void theSoufriereDomeGrowsAsSurveyedIn1979() {
        GeoScale scale = new GeoScale(20, 40, 63, 1);
        TerrainWorld world = new TerrainWorld((x, z) -> GROUND);
        LavaField field = LavaFieldTest.field(world, LavaFieldTest.unbounded(), scale);
        double[] heights = new double[TABLE_II.length], radii = new double[TABLE_II.length];
        StringBuilder report = new StringBuilder();
        for (int i = 1; i < TABLE_II.length; i++) {
            double from = TABLE_II[i - 1][0] * DAY, to = TABLE_II[i][0] * DAY;
            erupt(field, world, (TABLE_II[i][3] - TABLE_II[i - 1][3]) / (to - from), from, to);
            heights[i] = surfaceM(field, world, 0, 0);
            radii[i] = radiusM(field, world);
            report.append(String.format("day %2.0f: height %.1f m (%.0f), radius %.0f m (%.0f)%n",
                    TABLE_II[i][0], heights[i], TABLE_II[i][2], radii[i], TABLE_II[i][1]));
        }
        System.out.print(report);
        assertEquals(TABLE_II[TABLE_II.length - 1][3], field.stats().eruptedM3(), 1e-6 * TABLE_II[TABLE_II.length - 1][3]);
        for (int i : new int[] {3, 4, 8}) {
            assertEquals(TABLE_II[i][2], heights[i], TOLERANCE * TABLE_II[i][2], "height on day " + TABLE_II[i][0] + "\n" + report);
            assertEquals(TABLE_II[i][1], radii[i], TOLERANCE * TABLE_II[i][1], "radius on day " + TABLE_II[i][0] + "\n" + report);
        }
        // Fink & Griffiths: the weight of the pile over its spread, ρ g H² / (2R), is the strength that holds it
        int last = TABLE_II.length - 1;
        double held = field.config.densityKgPerM3 * Magma.GRAVITY * heights[last] * heights[last] / (2 * radii[last]);
        double yield = LavaRheology.yieldStrengthPa(SOUFRIERE.temperatureC(), SOUFRIERE.silicaWt(), SOUFRIERE.crystalFraction());
        assertTrue(held > yield / 3 && held < 3 * yield, held + " Pa held, " + yield + " Pa yield");
        // how the height grows from day 19 to 90: Table II t^0.26 (the strong carapace, t^1/4);
        // isothermal Bingham t^0.20; a viscous dome would fall
        System.out.printf("height from day 19 to 90 grows as t^%.3f (Table II t^%.3f)%n",
                Math.log(heights[last] / heights[3]) / Math.log(90.0 / 19),
                Math.log(TABLE_II[last][2] / TABLE_II[3][2]) / Math.log(90.0 / 19));
    }

    /**
     * Fink & Griffiths 1998: the faster the same lava erupts against its cooling (the higher Ψ_B = (g Δρ/σ)³
     * Q t_s), the lower and flatter the dome. The same volume at 1 and at 10 m³/s: Ψ_B about 0.1 and 1
     * (σ 2e5 Pa, t_s about 70 s), lobate against platy.
     */
    @Test
    void aFasterDomeOfTheSameVolumeIsFlatter() {
        GeoScale scale = new GeoScale(10, 40, 63, 1);
        double volume = 1e5;
        double[] aspect = new double[2];
        double[] rates = {1, 10};
        for (int i = 0; i < 2; i++) {
            TerrainWorld world = new TerrainWorld((x, z) -> GROUND);
            LavaField field = LavaFieldTest.field(world, LavaFieldTest.unbounded(), scale);
            erupt(field, world, rates[i], 0, volume / rates[i]);
            aspect[i] = surfaceM(field, world, 0, 0) / radiusM(field, world);
        }
        assertTrue(aspect[1] < aspect[0], "height over radius " + aspect[0] + " at 1 m³/s, " + aspect[1] + " at 10 m³/s");
    }
}
