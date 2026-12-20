package me.alex4386.typhon.core.geo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.express.AlterationTable;
import me.alex4386.typhon.core.gas.GasHazard;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;

import org.junit.jupiter.api.Test;

/**
 * The rows of the effects table (design 2.10) whose driver is a pure rule, one test per row, each
 * named after its driver. The rows the engines drive are tested where they run: steam puffs and
 * water evaporation in {@link GeothermalTest} ({@code aPlayerNearAFeatureSeesHearsAndFindsItsGroundChanged},
 * {@code seaWaterIsNeverBoiledAway}), rock metamorphism in {@code AlterationTableTest.theLegacyRulesAreKept},
 * lava seeping into caves in {@code BlockExpressionTest} (the breach), the vanilla sulfur states in
 * the Fabric game test {@code sulfurStatesAndSpikesAreTheGames}.
 */
class EffectRulesTest {
    private static final SettingsLayer DEFAULTS = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);

    @Test
    void bucketRefusalIsWaterBoilingAtTheAirPressureOfItsElevation() {
        assertTrue(EffectRules.boils(100.5, 0), "at the datum water boils at 100 °C");
        assertFalse(EffectRules.boils(99, 0));
        // 3000 m up the air pressure is about 70 kPa: water boils near 90 °C
        assertTrue(EffectRules.boils(92, 3000));
        assertFalse(EffectRules.boils(85, 3000));
        assertFalse(EffectRules.boils(Double.NaN, 0), "no field there: nothing is refused");
    }

    @Test
    void noSnowAndMeltingIsGroundAboveFreezing() {
        assertTrue(EffectRules.melts(0.5));
        assertFalse(EffectRules.melts(0));
        assertFalse(EffectRules.melts(-5));
        assertFalse(EffectRules.melts(Float.NaN));
        assertEquals("minecraft:air", AlterationTable.target(Alteration.MELT_SNOW, "minecraft:snow"), "snow on warm ground melts");
    }

    @Test
    void vegetationDieOffIsSoilAbove60CelsiusOrSulfurDioxideAtTheNauseaLevel() {
        assertTrue(EffectRules.plantsTolerate(59, GasHazard.NONE));
        assertFalse(EffectRules.plantsTolerate(61, GasHazard.NONE));
        assertFalse(EffectRules.plantsTolerate(20, GasHazard.NAUSEA));
        assertTrue(EffectRules.plantsTolerate(20, GasHazard.SO2_NAUSEA_PPM - 0.1));
        assertFalse(EffectRules.plantsTolerate(20, GasHazard.SO2_NAUSEA_PPM));
        assertTrue(AlterationTable.herbs(Alteration.SCORCH) == false && AlterationTable.herbs(Alteration.KILL_PLANT));
        assertEquals(AlterationTable.Plants.KILL, AlterationTable.plants(Alteration.KILL_TREE), "a killed tree keeps its wood");
    }

    @Test
    void burntTreesAreGroundAt300Celsius() {
        assertTrue(EffectRules.woodBurns(300));
        assertFalse(EffectRules.woodBurns(299));
        assertEquals(AlterationTable.Plants.REMOVE, AlterationTable.plants(Alteration.BURN_TREE), "a burnt tree goes, wood and all");
        assertTrue(AlterationTable.burnables(Alteration.BURN_TREE) && !AlterationTable.burnables(Alteration.KILL_TREE),
                "planks and wool burn where wood does, not where plants only die");
    }

    @Test
    void copperOxidationIsOneStagePerCopperDoseOfAcid() {
        double dose = DEFAULTS.get(Settings.EFFECTS_COPPER_DOSE);
        assertEquals(3.6e5, dose, "100 ppm for an hour");
        assertEquals(0, EffectRules.copperStages(0, dose - 1, dose));
        assertEquals(1, EffectRules.copperStages(dose - 1, dose + 1, dose));
        assertEquals(3, EffectRules.copperStages(0.5 * dose, 3.5 * dose, dose));
        assertEquals(0, EffectRules.copperStages(0, 1e9, 0), "no dose set: nothing weathers");
    }

    @Test
    void gasHazardIsGasHazardEffectOfTheGasLevel() {
        assertEquals(GasHazard.Effect.NONE, GasHazard.effect(GasHazard.NONE));
        GasHazard.Effect sick = GasHazard.effect(GasHazard.NAUSEA), hurt = GasHazard.effect(GasHazard.DAMAGE);
        assertTrue(sick.nausea() && sick.poisonLevel() == 0);
        assertTrue(hurt.nausea() && hurt.poisonLevel() > 0 && hurt.damagePerSecond() > 0);
        assertEquals(hurt, GasHazard.effect(0, GasHazard.SO2_DAMAGE_PPM, 0), "from the concentrations: the same levels");
        assertTrue(EffectRules.inGas(EffectRules.GAS_REACH_UP) && !EffectRules.inGas(EffectRules.GAS_REACH_UP + 1),
                "breathed within the gas layer only");
    }

    @Test
    void entityBurningIsGroundAbove120CelsiusInProportionToTheExcess() {
        assertEquals(0, EffectRules.fireTicks(120));
        assertEquals(2, EffectRules.fireTicks(121));
        assertEquals(40, EffectRules.fireTicks(140));
        assertEquals(EffectRules.MAX_FIRE_TICKS, EffectRules.fireTicks(1000));
        assertEquals(0, EffectRules.fireTicks(Double.NaN));
        assertTrue(EffectRules.onGround(0) && EffectRules.onGround(-1) && !EffectRules.onGround(-2) && !EffectRules.onGround(4),
                "only what stands on the ground or just above it");
    }

    @Test
    void droppedFoodCookingIsTheHeatDoseAbove70Celsius() {
        double furnace = DEFAULTS.get(Settings.EFFECTS_COOK_DOSE);
        assertEquals(0, EffectRules.cookDose(70, 100));
        assertEquals(furnace, EffectRules.cookDose(370, 10), 1e-9, "10 s at 370 °C is a furnace's dose");
        assertEquals(0, EffectRules.cookDose(Double.NaN, 10));
    }

    @Test
    void mobSpawnSuppressionIsGroundAbove50CelsiusOrGasAtTheNauseaLevel() {
        assertTrue(EffectRules.spawnAllowed(50, GasHazard.NONE));
        assertFalse(EffectRules.spawnAllowed(51, GasHazard.NONE));
        assertFalse(EffectRules.spawnAllowed(20, GasHazard.NAUSEA));
        assertTrue(EffectRules.spawnAllowed(Double.NaN, GasHazard.NONE), "no field: spawns as always");
    }

    @Test
    void tremorIsTheFeltAmplitudeOfASeismicEvent() {
        assertEquals(0, EffectRules.shake(EffectRules.FELT_AMPLITUDE - 0.1));
        assertEquals(1, EffectRules.shake(10), 1e-12);
        assertEquals(2, EffectRules.shake(100), 1e-12);
        assertEquals(3, EffectRules.shake(1e9), "at most 3");
    }

    @Test
    void successionGatingIsPlantsTolerateOfSoilAndSulfurDioxide() {
        // the succession engine (SuccessionWorld) asks exactly this rule with the published fields; no heat value, no scale factor
        assertTrue(EffectRules.plantsTolerate(Double.NaN, GasHazard.NONE), "no field: plants grow");
        assertFalse(EffectRules.plantsTolerate(EffectRules.PLANT_C + 1, GasHazard.NONE));
    }
}
