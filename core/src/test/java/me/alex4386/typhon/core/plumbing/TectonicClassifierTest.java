package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The tectonic setting from synthetic generator noise, and which value wins. */
class TectonicClassifierTest {
    private static TectonicClassifier.Sample s(double c, double e, double w) {
        return new TectonicClassifier.Sample(c, e, w);
    }

    private static TectonicClassifier.Sample[] ring(TectonicClassifier.Sample... first) {
        TectonicClassifier.Sample[] r = new TectonicClassifier.Sample[TectonicClassifier.PROBE_POINTS];
        for (int i = 0; i < r.length; i++) r[i] = first[i % first.length];
        return r;
    }

    private static final TectonicClassifier.Sample DEEP_SEA = s(-0.7, 0.1, 0.3), INLAND_HILLS = s(0.1, -0.1, 0.3),
            INLAND_MOUNTAINS = s(0.1, -0.85, 0.6), FAR_FLAT = s(0.6, 0.6, 0.3);

    @Test
    void aMountainousCoastIsAnArc() {
        assertEquals(TectonicSetting.ARC, TectonicClassifier.classify(s(-0.05, -0.8, 0.6), ring(DEEP_SEA, INLAND_MOUNTAINS)));
    }

    @Test
    void aLowCoastIsAPassiveMarginRift() {
        assertEquals(TectonicSetting.RIFT, TectonicClassifier.classify(s(-0.05, 0.2, 0.3), ring(DEEP_SEA, INLAND_HILLS)));
    }

    @Test
    void anIslandWithOnlySeaAroundIsAHotspot() {
        assertEquals(TectonicSetting.HOTSPOT, TectonicClassifier.classify(s(-0.15, -0.5, 0.6), ring(DEEP_SEA)));
    }

    @Test
    void openSeaIsARidge() {
        assertEquals(TectonicSetting.OCEAN, TectonicClassifier.classify(DEEP_SEA, ring(DEEP_SEA)));
    }

    @Test
    void aValleyBetweenMountainsIsARift() {
        // weirdness 0: peaks-and-valleys −1, a valley
        assertEquals(TectonicSetting.RIFT, TectonicClassifier.classify(s(0.2, -0.1, 0.0), ring(INLAND_MOUNTAINS, INLAND_HILLS)));
    }

    @Test
    void aFlatInteriorFarFromTheSeaIsACraton() {
        assertEquals(TectonicSetting.CRATON, TectonicClassifier.classify(FAR_FLAT, ring(FAR_FLAT)));
        // the same interior with mountains around is not a shield
        assertNotEquals(TectonicSetting.CRATON, TectonicClassifier.classify(FAR_FLAT, ring(FAR_FLAT, INLAND_MOUNTAINS)));
    }

    @Test
    void inlandMountainsAwayFromMarginsAreAHotspotSwell() {
        assertEquals(TectonicSetting.HOTSPOT, TectonicClassifier.classify(INLAND_MOUNTAINS, ring(INLAND_HILLS)));
    }

    @Test
    void nothingKnownInfersNothing() {
        assertNull(TectonicClassifier.classify(null, ring(DEEP_SEA)));
        assertNull(TectonicClassifier.classify(s(Double.NaN, 0, 0), ring(DEEP_SEA)));
        // a world that only says "land" (a flat world's plains)
        TectonicClassifier.Sample plains = TectonicClassifier.Sample.ofBiomeTags(Set.of("minecraft:is_overworld"));
        assertNull(TectonicClassifier.classify(plains, ring(plains)));
        assertNull(TectonicClassifier.Sample.ofBiomeTags(Set.of("minecraft:is_nether")));
    }

    @Test
    void biomeTagsStandInForTheNoise() {
        TectonicClassifier.Sample ocean = TectonicClassifier.Sample.ofBiomeTags(Set.of("minecraft:is_ocean", "minecraft:is_overworld"));
        TectonicClassifier.Sample peaks = TectonicClassifier.Sample.ofBiomeTags(Set.of("minecraft:is_mountain", "minecraft:is_overworld"));
        assertEquals(TectonicSetting.ARC, TectonicClassifier.classify(peaks, ring(ocean, peaks)));
        assertEquals(TectonicSetting.OCEAN, TectonicClassifier.classify(ocean, ring(ocean)));
    }

    /** The reader is asked at the vent and on the probe circle, so a margin there is seen. */
    @Test
    void theProbeCircleSeesAMargin() {
        // sea west of x = -300, mountains east of it
        TectonicSetting t = TectonicClassifier.infer((x, z) -> x < -300 ? DEEP_SEA : INLAND_MOUNTAINS, 0, 0);
        assertEquals(TectonicSetting.ARC, t);
        assertEquals(TectonicSetting.HOTSPOT, TectonicClassifier.infer((x, z) -> INLAND_MOUNTAINS, 0, 0));
    }

    @Test
    void theChoicesFollowTheSettingsOrder() {
        assertEquals("auto", Settings.DEEP_PROVINCE.choices.get(0));
        for (TectonicSetting t : TectonicSetting.values()) {
            int i = Settings.DEEP_PROVINCE.choiceIndex(t.key());
            assertTrue(i > 0, t.key());
            assertEquals(t, TectonicSetting.ofChoice(i));
        }
        assertNull(TectonicSetting.ofChoice(0));
        assertEquals(TectonicSetting.values().length + 1, Settings.DEEP_PROVINCE.choices.size());
    }

    /** The volcano's value over its world's, over the global layer's, over the inference, over the fallback. */
    @Test
    void overridesWinInOrder() {
        SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "g", null, WorldProfile.NONE);
        SettingsLayer world = new SettingsLayer(SettingsLayer.Level.WORLD, "w", global, null);
        SettingsLayer volcano = new SettingsLayer(SettingsLayer.Level.VOLCANO, "v", world, null);
        double auto = 0;
        assertEquals(auto, volcano.get(Settings.DEEP_PROVINCE));
        assertEquals(TectonicSetting.FALLBACK, TectonicClassifier.resolve(volcano.get(Settings.DEEP_PROVINCE), null));
        assertEquals(TectonicSetting.ARC, TectonicClassifier.resolve(volcano.get(Settings.DEEP_PROVINCE), TectonicSetting.ARC));
        assertTrue(world.set(Settings.DEEP_PROVINCE, Settings.DEEP_PROVINCE.choiceIndex("craton")).applied());
        assertEquals(TectonicSetting.CRATON, TectonicClassifier.resolve(volcano.get(Settings.DEEP_PROVINCE), TectonicSetting.ARC), "the world's value over the inference");
        assertTrue(volcano.set(Settings.DEEP_PROVINCE, Settings.DEEP_PROVINCE.choiceIndex("hotspot")).applied());
        assertEquals(TectonicSetting.HOTSPOT, TectonicClassifier.resolve(volcano.get(Settings.DEEP_PROVINCE), TectonicSetting.ARC), "the volcano's over the world's");
        assertTrue(volcano.set(Settings.DEEP_PROVINCE, Settings.INHERIT).applied());
        assertEquals(TectonicSetting.CRATON, TectonicClassifier.resolve(volcano.get(Settings.DEEP_PROVINCE), TectonicSetting.ARC));
        assertTrue(volcano.set(Settings.DEEP_PROVINCE, auto).applied());
        assertEquals(TectonicSetting.ARC, TectonicClassifier.resolve(volcano.get(Settings.DEEP_PROVINCE), TectonicSetting.ARC), "auto on the volcano: its inference again");
        assertTrue(Settings.DEEP_PROVINCE.check(6) != null && Settings.DEEP_PROVINCE.check(1.5) != null, "only the listed values");
        assertEquals("hotspot", Settings.DEEP_PROVINCE.text(3));
    }

    /** A plumbing's supply follows its setting: a change of deep.province changes what the supply carries, and only that. */
    @Test
    void theSupplyFollowsTheSetting() {
        PlumbingRig rig = new PlumbingRig();
        rig.plumbing.site().inferred = TectonicSetting.ARC;
        rig.plumbing.sourceMetals();
        double silica = rig.plumbing.site().supply.silicaWt(), water = rig.plumbing.site().supply.waterWt();
        assertEquals(MantleMelting.supply(TectonicSetting.ARC, silica, water), rig.plumbing.site().supply.metals());
        assertEquals(rig.plumbing.site().supply.metals(), rig.plumbing.manualMagma.metals(), "the vent's magma follows");
        rig.settings.set(Settings.DEEP_PROVINCE, Settings.DEEP_PROVINCE.choiceIndex("hotspot"));
        rig.plumbing.sourceMetals();
        assertEquals(MantleMelting.supply(TectonicSetting.HOTSPOT, silica, water), rig.plumbing.site().supply.metals());
        assertEquals(silica, rig.plumbing.site().supply.silicaWt(), "nothing but the metals changes");
        assertTrue(Arrays.asList(Settings.DEEP_PROVINCE.choices.toArray()).contains("ocean"));
    }

    /**
     * reward.ores is a reward layer on the source, not a gate on ore: on, the supply is that of a
     * fertile source, richer in Cu, Au and Pt + Pd than its setting gives; off again, it is its setting's.
     */
    @Test
    void theRewardLayerMakesTheSupplyFertile() {
        PlumbingRig rig = new PlumbingRig();
        rig.plumbing.site().inferred = TectonicSetting.ARC;
        rig.plumbing.sourceMetals();
        double silica = rig.plumbing.site().supply.silicaWt(), water = rig.plumbing.site().supply.waterWt();
        Magma.Metals plain = rig.plumbing.site().supply.metals();
        assertFalse(rig.settings.enabled(Settings.REWARD_ORES), "off by default");
        rig.settings.set(Settings.REWARD_ORES, 1);
        rig.plumbing.sourceMetals();
        Magma.Metals rich = rig.plumbing.site().supply.metals();
        assertEquals(MantleMelting.supply(TectonicSetting.ARC, silica, water, true), rich);
        assertTrue(rich.cuPpm() > plain.cuPpm() && rich.auPpb() > 2 * plain.auPpb() && rich.pgePpb() > 2 * plain.pgePpb(), "fertile: " + rich + " against " + plain);
        assertTrue(rich.fo2Dfmq() >= MantleMelting.FERTILE_FO2_DFMQ);
        rig.settings.set(Settings.REWARD_ORES, 0);
        rig.plumbing.sourceMetals();
        assertEquals(plain, rig.plumbing.site().supply.metals());
    }
}
