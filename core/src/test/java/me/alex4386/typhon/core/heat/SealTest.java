package me.alex4386.typhon.core.heat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.field.GroundStructure;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.field.WaterSaturation;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.water.Groundwater;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * What the hydrothermal fluid leaves and what it lifts: silica dropped where water boils or cools,
 * the seal it makes, steam that a seal sends to the next open path, and the explosion of a sealed
 * cap over boiling water. The column rig of {@link HydrothermalTest}: scoria to y 66 (40 m above the
 * datum), the water table half a metre above the datum, cells 40 m wide, 10 m high above the datum and
 * 40 m below it.
 */
class SealTest {
    static final double DAY = HydrothermalTest.DAY;
    /** The cap: the four dry cells over the table and the wet one under it, from the ground at 40 m down to −40 m. */
    static final double CAP_TOP_M = 40, CAP_BOTTOM_M = -40, DRY_M = 40, WET_M = 40;

    @Test
    void quartzSolubilityIsFournierAndPottersCurve() {
        // Fournier & Potter (1982): about 48 mg/kg at 100 °C, 125 at 150, 260 at 200, 470 at 250, 670 at 300
        assertEquals(48e-6, QuartzSolubility.kgPerKg(100), 2e-6);
        assertEquals(125e-6, QuartzSolubility.kgPerKg(150), 3e-6);
        assertEquals(262e-6, QuartzSolubility.kgPerKg(200), 5e-6);
        assertEquals(466e-6, QuartzSolubility.kgPerKg(250), 8e-6);
        assertEquals(673e-6, QuartzSolubility.kgPerKg(300), 10e-6);
        for (int t = 1; t <= QuartzSolubility.MAX_C; t++) assertTrue(QuartzSolubility.kgPerKg(t) > QuartzSolubility.kgPerKg(t - 1), "rises with temperature at " + t);
        assertEquals(QuartzSolubility.kgPerKg(330), QuartzSolubility.kgPerKg(400), "held past the fit");
        assertEquals(0, QuartzSolubility.dropped(100, 200), "water that warms drops nothing");
        assertEquals(QuartzSolubility.kgPerKg(250) - QuartzSolubility.kgPerKg(100), QuartzSolubility.dropped(250, 100), 1e-12);
    }

    @Test
    void boilingWaterDropsSilicaThatStartsToSealItsPath() {
        HydrothermalTest.Rig rig = new HydrothermalTest.Rig(true, 3);
        rig.field.addSource(new HydrothermalTest.Intrusion(8, 61, 8, 8e7));
        rig.run(12 * DAY, 512);
        Hydrothermal h = rig.water.hydrothermal;
        assertTrue(h.silicaKg > 0, "silica dropped");
        assertEquals(h.silicaKg, rig.water.silicaDroppedKg, h.silicaKg * 1e-9, "and every kilogram of it is on a column's ledger");
        double column = rig.water.silicaKg(8, 8);
        assertTrue(column > 0, "over the source: " + column + " kg");
        GroundStructure s = rig.water.structureAt(8, 8);
        assertTrue(s.sealTopM > s.sealBottomM, "between " + s.sealBottomM + " and " + s.sealTopM + " m");
        double seal = rig.water.seal(8, 8);
        assertTrue(seal > 0 && seal < 1e-2, "a start: a seal of " + seal + " in twelve days");
        assertTrue(rig.imbalance() < 1e-5, "energy: " + rig.imbalance());
    }

    /** Fills every pore of the cap of a column: far more silica than its two cells hold. */
    static void seal(HydrothermalTest.Rig rig, int x, int z) {
        rig.water.deposit(x, z, 1e10, CAP_TOP_M, CAP_BOTTOM_M);
    }

    @Test
    void aSealSendsTheSteamToTheNextOpenPath() {
        HydrothermalTest.Rig rig = new HydrothermalTest.Rig(true, 3);
        rig.field.addSource(new HydrothermalTest.Intrusion(8, 61, 8, 8e7));
        double days = 0;
        while (days < 30 && !(rig.water.steamFluxKgPerM2S(8, 8) > 0)) rig.run(++days * DAY, 512);
        rig.run((days + 2) * DAY, 512);
        double vent = rig.water.steamFluxKgPerM2S(8, 8), beside = besideFlux(rig);
        assertTrue(vent > 1e-4 && vent > 10 * beside, "the steam leaves over the source: " + vent + " kg/m²/s, beside it " + beside);

        seal(rig, 8, 8);
        double sealed = days + 2, after = 0;
        while (after < 30 && !(besideFlux(rig) > 1e-4)) rig.run((sealed + ++after) * DAY, 512);
        assertTrue(after < 30, "the steam took " + after + " days to come up beside the seal");
        rig.run((sealed + after + 2) * DAY, 512);
        assertEquals(1, rig.water.seal(8, 8), "every pore of the cap is full");
        assertEquals(0, rig.water.steamFluxKgPerM2S(8, 8), "nothing leaves through the seal");
        double aside = besideFlux(rig);
        assertTrue(aside > 1e-4 && aside > 10 * beside, "the steam came up beside it: " + aside + " kg/m²/s, " + beside + " before");
        assertTrue(rig.imbalance() < 1e-5, "energy: " + rig.imbalance());
    }

    private static double besideFlux(HydrothermalTest.Rig rig) {
        return Math.max(Math.max(rig.water.steamFluxKgPerM2S(4, 8), rig.water.steamFluxKgPerM2S(12, 8)),
                Math.max(rig.water.steamFluxKgPerM2S(8, 4), rig.water.steamFluxKgPerM2S(8, 12)));
    }

    /**
     * The pressure a sealed cap of scoria holds over the cell under it, at −40 m: the air, the weight of
     * the dry rock over the table and of the wet rock with the water in its pores under it, and the
     * tensile strength of scoria.
     */
    static double capLoadPa() {
        double dry = RockTable.density(BlockKind.SCORIA), wet = dry + RockTable.porosity(BlockKind.SCORIA) * 1000;
        return WaterSaturation.atmosphericPressurePa(CAP_TOP_M) + (dry * DRY_M + wet * WET_M) * 9.81 + RockTable.tensileStrengthPa(BlockKind.SCORIA);
    }

    @Test
    void aSealedBoilingCellExplodesAtTheAnalyticPressureAndNotBelow() {
        double threshold = WaterSaturation.saturationTemperatureC(capLoadPa());
        assertTrue(threshold > 215 && threshold < 235, "saturation at the cap's load: " + threshold + " °C");
        List<Groundwater.Explosion> below = blast(threshold - 1), over = blast(threshold + 1);
        assertTrue(below.isEmpty(), "a degree under: the cap holds");
        assertEquals(1, over.size(), "a degree over: it goes");
        Groundwater.Explosion e = over.getFirst();
        assertEquals(CAP_TOP_M - CAP_BOTTOM_M, e.focusDepthM(), 1e-6, "from the top of the boiling cell");
        assertEquals(e.focusDepthM() / Math.tan(Groundwater.CRATER_WALL_RAD), e.craterRadiusM(), 1e-9);
        double table = TABLE_M[0];
        double hydrostatic = WaterSaturation.atmosphericPressurePa(table) + 1000 * 9.81 * (table - CAP_BOTTOM_M);
        double expected = WaterSaturation.saturationPressurePa(threshold + 1) - hydrostatic;
        assertEquals(expected, e.overpressurePa(), 0.02 * expected, "the fluid's pressure over hydrostatic");
    }

    /** The water table of the last {@link #blast} rig (m). */
    private static final double[] TABLE_M = {Double.NaN};

    /** A sealed cap over the cell at y 61 of column 8, 8, that cell brought to a temperature just before a pass; what exploded. */
    private static List<Groundwater.Explosion> blast(double temperatureC) {
        HydrothermalTest.Rig rig = new HydrothermalTest.Rig(true, 3);
        List<Groundwater.Explosion> out = new ArrayList<>();
        rig.water.explosions(out::add);
        seal(rig, 8, 8);
        // warm enough for the operator to run and measure the cap's pores, far from the threshold
        heat(rig, 8, 61, 8, 120);
        rig.run(2048, 512);
        assertEquals(1, rig.water.seal(8, 8), "the cap is sealed");
        assertTrue(out.isEmpty());
        heat(rig, 8, 61, 8, temperatureC);
        TABLE_M[0] = rig.water.headM(8, 8);
        // the water steps until its next pass over the chunk: the heat field is left as it is meanwhile
        long passes = rig.water.hydrothermal.passes;
        for (int i = 0; i < 256 && rig.water.hydrothermal.passes == passes; i++) {
            rig.clock += 64;
            rig.water.step(rig.clock, me.alex4386.typhon.core.engine.StepBudget.unlimited());
        }
        assertEquals(passes + 1, rig.water.hydrothermal.passes, "one pass");
        if (!out.isEmpty()) {
            GroundStructure s = rig.water.structureAt(8, 8);
            assertEquals(0, rig.water.seal(8, 8), "the cap is gone, and its seal with it");
            assertEquals(GroundStructure.BRECCIA_K, s.replaced(0, GroundStructure.UP), "breccia fills the crater's throat");
        }
        return out;
    }

    /** Brings one cell to a temperature. */
    private static void heat(HydrothermalTest.Rig rig, int x, int y, int z, double temperatureC) {
        BlockKind kind = rig.field.material(x, y, z);
        double now = rig.field.temperatureC(x, y, z);
        rig.field.addJ(x, y, z, (rig.field.enthalpyJPerM3(kind, temperatureC) - rig.field.enthalpyJPerM3(kind, now)) * rig.domain.grid.volumeM3(y));
        assertEquals(temperatureC, rig.field.temperatureC(x, y, z), 0.01);
    }
}
