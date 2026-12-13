package me.alex4386.typhon.core.field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.settings.GeoScale;
import org.junit.jupiter.api.Test;

/** The phase diagram, the saturation line of water, the cylinder flux, the rock table and the cell grid: pure functions. */
class PhaseModelTest {
    @Test
    void enthalpyAndTemperatureAreInversesAndMonotone() {
        for (double silica : new double[] {45, 50, 58, 66, 72, 77}) {
            for (double water : new double[] {0, 0.5, 2, 5}) {
                double rho = 2650, rhoC = rho * 800, last = Double.NEGATIVE_INFINITY;
                for (double t = -50; t <= 1500; t += 7.3) {
                    double h = PhaseModel.enthalpyJPerM3(t, rhoC, rho, silica, water);
                    assertTrue(h > last, "enthalpy rises with temperature at " + t + " °C, " + silica + " wt%");
                    last = h;
                    assertEquals(t, PhaseModel.temperatureC(h, rhoC, rho, silica, water), 1e-6, "round trip at " + silica + "/" + water);
                }
                // the inverse is monotone between the points too
                double before = Double.NEGATIVE_INFINITY;
                for (double h = 0; h < 5e9; h += 1.3e7) {
                    double t = PhaseModel.temperatureC(h, rhoC, rho, silica, water);
                    assertTrue(t >= before, "temperature never falls as enthalpy rises");
                    before = t;
                }
            }
        }
    }

    @Test
    void theMeltFractionRunsFromSolidusToLiquidus() {
        for (double silica : new double[] {48, 60, 75}) {
            double solidus = PhaseModel.solidusC(silica, 1), liquidus = PhaseModel.liquidusC(silica, 1);
            assertTrue(liquidus > solidus + 100, "a melting interval at " + silica);
            assertEquals(0, PhaseModel.meltFraction(solidus, silica, 1));
            assertEquals(0, PhaseModel.meltFraction(solidus - 300, silica, 1));
            assertEquals(1, PhaseModel.meltFraction(liquidus, silica, 1));
            assertEquals(1, PhaseModel.meltFraction(liquidus + 300, silica, 1));
            double mid = PhaseModel.meltFraction((solidus + liquidus) / 2, silica, 1);
            // felsic melt appears close to the solidus: more than half is molten half way up
            assertTrue(silica < 49 ? Math.abs(mid - 0.5) < 1e-9 : mid > 0.5, "half way at " + silica + ": " + mid);
        }
        // there is no cap on crystals: a body freezes through
        assertEquals(0, PhaseModel.meltFraction(600, 50, 0));
    }

    @Test
    void waterLowersTheLiquidusAndHalfAsMuchTheSolidus() {
        assertEquals(1250 - 11.1 * 2, PhaseModel.liquidusC(50, 0), 1e-9, "dry basalt");
        assertEquals(1000 - 11.1 * 2, PhaseModel.solidusC(50, 0), 1e-9);
        assertEquals(700, PhaseModel.solidusC(77, 0), 1e-9, "the solidus does not fall below 700 °C dry");
        double last = 0;
        for (double w = 0.25; w <= 12; w += 0.25) {
            double depression = PhaseModel.waterDepressionK(w);
            assertTrue(depression > last, "more water, lower liquidus");
            last = depression;
            assertEquals(depression, PhaseModel.liquidusC(60, 0) - PhaseModel.liquidusC(60, w), 1e-9);
            assertEquals(depression / 2, PhaseModel.solidusC(60, 0) - PhaseModel.solidusC(60, w), 1e-9);
        }
        assertEquals(40.4 - 2.97 + 0.0761, PhaseModel.waterDepressionK(1), 1e-9);
        assertEquals(PhaseModel.waterDepressionK(12), PhaseModel.waterDepressionK(40), "not extrapolated");
    }

    @Test
    void plutonicRockFollowsTheSilicaLimits() {
        assertEquals(PhaseModel.PlutonicRock.GABBRO, PhaseModel.plutonic(45));
        assertEquals(PhaseModel.PlutonicRock.GABBRO, PhaseModel.plutonic(51.99));
        assertEquals(PhaseModel.PlutonicRock.DIORITE, PhaseModel.plutonic(52));
        assertEquals(PhaseModel.PlutonicRock.DIORITE, PhaseModel.plutonic(62.99));
        assertEquals(PhaseModel.PlutonicRock.GRANITE, PhaseModel.plutonic(63));
        assertEquals(BlockKind.BASALT, PhaseModel.plutonic(50).volcanic);
    }

    @Test
    void waterBoilsWhereTheSteamTablesSay() {
        // IAPWS-IF97 saturation temperatures
        double[][] table = {{101_325, 99.974}, {1e6, 179.89}, {5e6, 263.94}, {1e7, 311.00}, {2e7, 365.75}, {10_000, 45.81}};
        for (double[] row : table)
            assertEquals(row[1], WaterSaturation.saturationTemperatureC(row[0]), 0.05, "boiling point at " + row[0] + " Pa");
        assertEquals(WaterSaturation.CRITICAL_TEMPERATURE_C, WaterSaturation.saturationTemperatureC(3e7), "no boiling above the critical point");
        assertEquals(101_325, WaterSaturation.atmosphericPressurePa(0), 1e-6);
        assertEquals(70_100, WaterSaturation.atmosphericPressurePa(3000), 150, "standard atmosphere at 3 km");
        assertTrue(WaterSaturation.boilingPointC(100, 0) > 175 && WaterSaturation.boilingPointC(100, 0) < 185, "boiling point 100 m under a table");
        assertTrue(WaterSaturation.boilingPointC(0, 3000) < 91, "water boils colder on a mountain");
    }

    @Test
    void theCylinderFluxJoinsItsLimits() {
        // early: a planar wall and its curvature; late: the logarithmic decay; monotone in between
        assertEquals(1 / Math.sqrt(Math.PI * 1e-4) + 0.5, CylinderConduction.flux(1e-4), 1e-9);
        double last = Double.POSITIVE_INFINITY;
        for (double lg = -5; lg <= 7; lg += 0.1) {
            double flux = CylinderConduction.flux(Math.pow(10, lg));
            assertTrue(flux < last && flux > 0, "the flux falls with time at 10^" + lg);
            last = flux;
        }
        assertEquals(0.9843, CylinderConduction.flux(1), 1e-4);
    }

    @Test
    void everyBlockKindIsClassified() {
        for (BlockKind kind : BlockKind.values()) {
            boolean ground = HostWorld.ground(kind); // exhaustive switch: a new kind fails to compile, not at run time
            if (RockTable.isVoid(kind)) {
                assertEquals(0, RockTable.conductivity(kind), kind + " insulates");
                assertEquals(0, RockTable.porosity(kind));
                continue;
            }
            // cinnabar is dense and has a low specific heat: what is compared is the heat a volume holds. A pumice bed is
            // 85 % pores (products G3), lighter than water: for it the bound is on its solid, the glass between the pores.
            double solid = kind == BlockKind.PUMICE ? 1 - RockTable.porosity(kind) : 1;
            assertTrue(RockTable.density(kind) / solid > 500 && RockTable.conductivity(kind) > 0
                    && RockTable.density(kind) / solid * RockTable.specificHeat(kind) > 5e5, kind + " has a row");
            double silica = RockTable.silicaWt(kind, 66, 58);
            assertTrue(silica >= 45 && silica <= 80, kind + " has a silica content: " + silica);
            assertTrue(ground || kind == BlockKind.LAVA || kind == BlockKind.MOLTEN_CRUST, kind + " conducts, so it is ground or lava");
        }
        assertEquals(66, RockTable.silicaWt(BlockKind.ROCK, 66, 58), "stone takes the world's crust silica");
        assertEquals(58, RockTable.silicaWt(BlockKind.DENSE_ROCK, 66, 58));
        assertEquals(60, RockTable.silicaWt(BlockKind.ROCK, 60, 58));
        assertTrue(RockTable.density(BlockKind.DENSE_ROCK) > RockTable.density(BlockKind.ROCK), "the density step that gives a level of neutral buoyancy");
        assertTrue(HostWorld.ground(BlockKind.ICE) && RockTable.isVoid(BlockKind.ICE), "ice holds lava up and insulates the field");
    }

    @Test
    void cellsAreNearCubesUndergroundAndKeepEveryBlockOfHeight() {
        GeoScale vanilla = new GeoScale(10, 5000.0 / 117, 63, 1);
        assertEquals(2, CellGrid.shiftFor(vanilla), "vanilla: 4 × 1 × 4 blocks");
        assertEquals(0, CellGrid.shiftFor(new GeoScale(10, 10, 63, 1)));
        assertEquals(4, CellGrid.shiftFor(new GeoScale(1, 1000, 63, 1)), "never coarser than a section");
        assertEquals(0, CellGrid.shiftFor(new GeoScale(10, 1, 63, 1)));
        CellGrid grid = new CellGrid(vanilla, 2);
        assertEquals(256, grid.cellsPerSection());
        assertEquals(16, grid.blocksPerCell());
        assertEquals(40, grid.dxM());
        assertEquals(5000.0 / 117, grid.dyM(0), 1e-9, "underground length below the datum");
        assertEquals(10, grid.dyM(63), 1e-9, "surface length at and above it");
        assertEquals(40 * 40 * 5000.0 / 117, grid.volumeM3(-10), 1e-6);
        assertEquals(grid.volumeM3(5) / 16, grid.blockVolumeM3(5), 1e-9);
        assertEquals(1600, grid.areaTopM2());
        assertEquals(400, grid.areaSideM2(70));
        boolean[] seen = new boolean[256];
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int cell = grid.cell(x - 32, y + 48, z + 16);
            assertEquals(grid.cell(x & ~3, y, z & ~3), cell, "a cell is 4 × 1 × 4 blocks");
            assertEquals(cell % 16, grid.column(x, z));
            seen[cell] = true;
        }
        for (boolean s : seen) assertTrue(s);
        CellGrid scaled = new CellGrid(new GeoScale(10, 40, 63, 3), 2);
        assertEquals(3 * 1600 * 40, scaled.volumeM3(0), 1e-9, "the volume scale is in volumes and areas alike");
        assertEquals(3 * 1600, scaled.areaTopM2(), 1e-9);
    }
}
