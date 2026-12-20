package me.alex4386.typhon.core.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import me.alex4386.typhon.core.settings.SettingsLayer.Level;
import org.junit.jupiter.api.Test;

class SettingsLayerTest {
    /** Vanilla overworld: Y -64..320, sea level 63, lava lakes filled up to Y -54 (observed, not assumed). */
    static final WorldProfile VANILLA = new WorldProfile(-64, 320, 63, -54);

    final SettingsLayer global = new SettingsLayer(Level.GLOBAL, "config", null, null);
    final SettingsLayer world = new SettingsLayer(Level.WORLD, "overworld", global, VANILLA);
    final SettingsLayer volcano = new SettingsLayer(Level.VOLCANO, "etna", world, null);

    @Test
    void retardingStressTakesThePublishedFits() {
        // Ogburn & Calder 2017 Table 4: 2.0 kPa best fit (SHV 8 January 2010) to 53.8 kPa from a deposit (30 March 1997);
        // Kelfoun et al. 2017 Table 1: 2.5 kPa for Merapi 5 November 2010
        for (double pa : new double[] {2_000, 2_500, 53_800}) assertNull(Settings.PDC_RETARDING_STRESS.check(pa), pa + " Pa");
    }

    @Test
    void builtInDefaults() {
        assertEquals(10, volcano.get(Settings.SCALE_HORIZONTAL));
        assertEquals(63, volcano.get(Settings.SCALE_DATUM_Y));
        assertEquals(40, volcano.get(Settings.SCALE_UNDERGROUND));
        // what the world has: 40 m for each of the 117 blocks from sea level (63) down to the lava level (-54)
        assertEquals(40 * 117, volcano.get(Settings.SCALE_MELT_SOURCE_DEPTH));
        assertEquals(1, volcano.get(Settings.SPEED_PLUMBING), "no built-in speed-up: a sprint makes time pass");
        assertEquals(2.5, volcano.get(Settings.SCALE_LAVA_DISPLAY_THICKNESS));
        assertEquals(3.6, volcano.get(Settings.SCALE_TIME));
        assertEquals(1, volcano.get(Settings.SCALE_VOLUME));
        assertEquals(1, volcano.get(Settings.SPEED_HEAT_CONDUCTION));
        assertEquals(1, volcano.get(Settings.SPEED_HYDROTHERMAL));
        assertEquals(1, volcano.get(Settings.SPEED_GAS_DIFFUSION));
        assertEquals(10, volcano.get(Settings.SPEED_SUCCESSION));
        assertEquals(1000, volcano.get(Settings.SPEED_WEATHERING));
        assertFalse(volcano.enabled(Settings.WORLD_BIOME_CHANGES));
        for (Setting s : Settings.all()) assertFalse(s.check(Settings.INHERIT) == null && s != Settings.SCALE_DATUM_Y,
                s.key + " must not accept -1 as a value");
    }

    @Test
    void inheritanceIsLiveThroughThreeLayers() {
        assertEquals(3.6, volcano.get(Settings.SCALE_TIME));
        assertTrue(global.set(Settings.SCALE_TIME, 0.05).applied());
        assertEquals(0.05, world.get(Settings.SCALE_TIME));
        assertEquals(0.05, volcano.get(Settings.SCALE_TIME), "a volcano follows the global value without a copy");
        world.set(Settings.SCALE_TIME, 7.2);
        assertEquals(7.2, volcano.get(Settings.SCALE_TIME));
        assertEquals(0.05, global.get(Settings.SCALE_TIME));
        volcano.set(Settings.SCALE_TIME, 1);
        assertEquals(1, volcano.get(Settings.SCALE_TIME));
        global.set(Settings.SCALE_TIME, 0.5);
        assertEquals(1, volcano.get(Settings.SCALE_TIME));
        assertEquals(7.2, world.get(Settings.SCALE_TIME));
    }

    @Test
    void minusOneClearsAndFollowsTheParentAgain() {
        global.set(Settings.SPEED_HYDROTHERMAL, 50);
        volcano.set(Settings.SPEED_HYDROTHERMAL, 20);
        assertEquals(20, volcano.get(Settings.SPEED_HYDROTHERMAL));
        assertTrue(volcano.set(Settings.SPEED_HYDROTHERMAL, -1).applied());
        assertEquals(50, volcano.get(Settings.SPEED_HYDROTHERMAL));
        global.set(Settings.SPEED_HYDROTHERMAL, 75);
        assertEquals(75, volcano.get(Settings.SPEED_HYDROTHERMAL), "live again after the override is cleared");
        global.set(Settings.SPEED_HYDROTHERMAL, Settings.INHERIT);
        assertEquals(1, volcano.get(Settings.SPEED_HYDROTHERMAL));
        assertTrue(global.overrides().isEmpty());
    }

    @Test
    void onlyOverridesArePersisted() {
        assertEquals(Map.of(), global.overrides());
        assertEquals(Map.of(), world.overrides());
        assertEquals(Map.of(), volcano.overrides());
        world.set(Settings.SCALE_TIME, 7.2);
        world.set(Settings.WORLD_BIOME_CHANGES, 1);
        assertEquals(Map.of("scale.time", 7.2, "world.biomeChanges", 1.0), world.overrides());
        assertEquals(Map.of(), volcano.overrides(), "inherited values are not written into the child");

        SettingsLayer reloaded = new SettingsLayer(Level.WORLD, "overworld", global, VANILLA);
        reloaded.load(world.overrides());
        assertEquals(7.2, reloaded.get(Settings.SCALE_TIME));
        assertTrue(reloaded.enabled(Settings.WORLD_BIOME_CHANGES));
        assertEquals(world.overrides(), reloaded.overrides());
        reloaded.load(Map.of());
        assertEquals(3.6, reloaded.get(Settings.SCALE_TIME), "load replaces, it does not merge");
    }

    @Test
    void resolveReportsWhereTheValueComesFrom() {
        Resolved r = volcano.resolve(Settings.SCALE_TIME);
        assertEquals(Level.BUILT_IN, r.source());
        assertTrue(r.inherited());
        assertFalse(r.pinned());
        assertEquals(3.6, r.value());

        global.set(Settings.SCALE_TIME, 0.05);
        r = volcano.resolve(Settings.SCALE_TIME);
        assertEquals(Level.GLOBAL, r.source());
        assertEquals("config", r.sourceName());
        assertTrue(r.inherited());
        assertTrue(r.describe().contains("inherited from global"), r.describe());
        assertFalse(global.resolve(Settings.SCALE_TIME).inherited());
        assertEquals(3.6, global.resolve(Settings.SCALE_TIME).parentValue(), "the built-in is the global layer's parent");

        world.set(Settings.SPEED_HYDROTHERMAL, 100);
        volcano.set(Settings.SPEED_HYDROTHERMAL, 20);
        r = volcano.resolve(Settings.SPEED_HYDROTHERMAL);
        assertEquals(Level.VOLCANO, r.source());
        assertEquals("etna", r.sourceName());
        assertFalse(r.inherited());
        assertEquals(100, r.parentValue());
        assertEquals("speed.hydrothermal = 20 × (set on this volcano; parent says 100)", r.describe());
        assertEquals(Settings.all().size(), volcano.resolveAll().size());
    }

    @Test
    void scopeAndRangeAreRefused() {
        SetResult r = volcano.set(Settings.WORLD_BIOME_CHANGES, 1);
        assertFalse(r.applied());
        assertEquals(1, r.warnings().size());
        assertFalse(volcano.enabled(Settings.WORLD_BIOME_CHANGES));
        assertFalse(volcano.set(Settings.SCALE_MELT_SOURCE_DEPTH, 3000).applied());
        assertTrue(world.set(Settings.WORLD_BIOME_CHANGES, 1).applied());
        assertTrue(volcano.enabled(Settings.WORLD_BIOME_CHANGES), "a volcano still reads its world's toggle");

        assertFalse(global.set(Settings.SCALE_TIME, 0).applied());
        assertFalse(global.set(Settings.SCALE_TIME, Double.NaN).applied());
        assertFalse(global.set(Settings.SCALE_HORIZONTAL, -5).applied());
        assertFalse(world.set(Settings.WORLD_BIOME_CHANGES, 0.5).applied());
        assertFalse(world.set(Settings.SCALE_DATUM_Y, 62.5).applied());
        assertEquals(3.6, global.get(Settings.SCALE_TIME));
        assertTrue(global.set(Settings.SPEED_WEATHERING, 0).applied(), "0 stops a process");
    }

    @Test
    void layersMustBeChainedInOrder() {
        assertThrows(IllegalArgumentException.class, () -> new SettingsLayer(Level.BUILT_IN, "x", null, null));
        assertThrows(IllegalArgumentException.class, () -> new SettingsLayer(Level.GLOBAL, "x", global, null));
        assertThrows(IllegalArgumentException.class, () -> new SettingsLayer(Level.WORLD, "x", null, VANILLA));
        assertThrows(IllegalArgumentException.class, () -> new SettingsLayer(Level.WORLD, "x", volcano, VANILLA));
        assertThrows(IllegalArgumentException.class, () -> new SettingsLayer(Level.VOLCANO, "x", volcano, null));
    }

    @Test
    void pinAtCreationKeepsTheVolcanoWhenTheParentChanges() {
        SettingsLayer other = new SettingsLayer(Level.VOLCANO, "fuji", world, null);
        SettingsLayer notCreatedYet = new SettingsLayer(Level.VOLCANO, "draft", world, null);
        volcano.pinAll();
        other.pinAll();
        assertEquals(Map.of(), volcano.overrides(), "a pin is not an override");
        assertEquals(4, volcano.pins().size());
        assertEquals(10.0, volcano.pins().get("scale.horizontal"));
        assertEquals(63.0, volcano.pins().get("scale.datumY"));
        assertEquals(40.0, volcano.pins().get("scale.underground"), 1e-12);
        assertEquals(1.0, volcano.pins().get("scale.volume"));

        SetResult r = world.set(Settings.SCALE_HORIZONTAL, 20);
        assertTrue(r.applied());
        assertEquals(List.of("2 existing volcanoes keep their value (etna, fuji); new volcanoes use the new one"),
                r.warnings());
        assertEquals(10, volcano.get(Settings.SCALE_HORIZONTAL));
        assertEquals(20, world.get(Settings.SCALE_HORIZONTAL));
        assertEquals(20, notCreatedYet.get(Settings.SCALE_HORIZONTAL), "a new volcano uses the new value");

        Resolved pinned = volcano.resolve(Settings.SCALE_HORIZONTAL);
        assertTrue(pinned.pinned());
        assertFalse(pinned.inherited());
        assertEquals(Level.VOLCANO, pinned.source());
        assertEquals(20, pinned.parentValue());
        assertTrue(pinned.differsFromParent());
        assertEquals("scale.horizontal = 10 m/block (pinned on this volcano; parent says 20)", pinned.describe());

        // A world that overrides the value shields its volcanoes from a global change: no warning for them.
        r = global.set(Settings.SCALE_HORIZONTAL, 5);
        assertTrue(r.applied());
        assertEquals(List.of(), r.warnings());
        world.set(Settings.SCALE_HORIZONTAL, -1);
        r = global.set(Settings.SCALE_HORIZONTAL, 8);
        assertEquals(1, r.warnings().size());
        assertTrue(r.warnings().get(0).startsWith("2 existing volcanoes"));

        // Live settings never warn and reach a pinned volcano at once.
        r = global.set(Settings.SCALE_TIME, 0.05);
        assertEquals(List.of(), r.warnings());
        assertEquals(0.05, volcano.get(Settings.SCALE_TIME));

        other.detach();
        r = global.set(Settings.SCALE_VOLUME, 2);
        assertEquals(List.of("1 existing volcano keeps its value (etna); new volcanoes use the new one"), r.warnings());
        assertEquals(new GeoScale(10, 40, 63, 1), GeoScale.resolve(volcano));
    }

    @Test
    void meltSourceDepthReachesNewVolcanoesOnly() {
        volcano.pinAll();
        double before = volcano.get(Settings.SCALE_UNDERGROUND);
        SetResult r = world.set(Settings.SCALE_MELT_SOURCE_DEPTH, 10_000);
        assertTrue(r.applied());
        assertEquals(1, r.warnings().size());
        assertEquals(before, volcano.get(Settings.SCALE_UNDERGROUND));
        SettingsLayer fresh = new SettingsLayer(Level.VOLCANO, "new", world, null);
        assertEquals(10_000.0 / 117, fresh.get(Settings.SCALE_UNDERGROUND), 1e-12);
        assertEquals(10_000.0 / 117, volcano.resolve(Settings.SCALE_UNDERGROUND).parentValue(), 1e-12);
    }

    @Test
    void settingAPinnedValueOnAVolcanoIsARescale() {
        volcano.pinAll();
        SetResult r = volcano.set(Settings.SCALE_HORIZONTAL, 25);
        assertTrue(r.applied());
        assertEquals(1, r.warnings().size());
        assertTrue(r.warnings().get(0).contains("re-scaled"), r.warnings().get(0));
        assertEquals(25, volcano.get(Settings.SCALE_HORIZONTAL));
        assertEquals(25.0, volcano.pins().get("scale.horizontal"));
        assertEquals(Map.of(), volcano.overrides());

        world.set(Settings.SCALE_HORIZONTAL, 12);
        assertEquals(25, volcano.get(Settings.SCALE_HORIZONTAL));
        r = volcano.set(Settings.SCALE_HORIZONTAL, -1);
        assertTrue(r.applied());
        assertEquals(1, r.warnings().size());
        assertEquals(12, volcano.get(Settings.SCALE_HORIZONTAL), "-1 re-pins to what the parent says now");
        world.set(Settings.SCALE_HORIZONTAL, 14);
        assertEquals(12, volcano.get(Settings.SCALE_HORIZONTAL), "and stays pinned there");
        assertEquals(List.of(), volcano.set(Settings.SCALE_HORIZONTAL, 12).warnings(), "no change, no re-scale");
    }

    @Test
    void persistedPinsComeBack() {
        volcano.pinAll();
        volcano.set(Settings.SCALE_TIME, 1.8);
        world.set(Settings.SCALE_HORIZONTAL, 20);
        SettingsLayer reloaded = new SettingsLayer(Level.VOLCANO, "etna", world, null);
        reloaded.load(volcano.overrides());
        reloaded.loadPins(volcano.pins());
        assertEquals(10, reloaded.get(Settings.SCALE_HORIZONTAL));
        assertEquals(1.8, reloaded.get(Settings.SCALE_TIME));
        assertTrue(reloaded.resolve(Settings.SCALE_UNDERGROUND).pinned());
        assertEquals(GeoScale.resolve(volcano), GeoScale.resolve(reloaded));
    }

    @Test
    void aFileWithAnUnknownOrInvalidEntryFailsAndChangesNothing() {
        world.set(Settings.SCALE_TIME, 7.2);
        assertThrows(IllegalArgumentException.class, () -> world.load(Map.of("scale.time", 1.0, "scale.metresPerBlock", 10.0)));
        assertThrows(IllegalArgumentException.class, () -> world.load(Map.of("scale.time", -1.0)));
        assertThrows(IllegalArgumentException.class, () -> world.load(Map.of("scale.time", 0.0)));
        assertThrows(IllegalArgumentException.class, () -> volcano.load(Map.of("world.biomeChanges", 1.0)));
        assertThrows(IllegalArgumentException.class, () -> volcano.load(Map.of("scale.horizontal", 10.0)));
        assertThrows(IllegalArgumentException.class, () -> volcano.loadPins(Map.of("scale.time", 1.0)));
        assertThrows(IllegalArgumentException.class, () -> volcano.loadPins(Map.of("scale.nope", 1.0)));
        assertThrows(IllegalStateException.class, () -> world.loadPins(Map.of()));
        assertThrows(IllegalStateException.class, world::pinAll);
        assertEquals(Map.of("scale.time", 7.2), world.overrides());
        assertEquals(Map.of(), volcano.pins());
    }

    @Test
    void theUndergroundScaleIsPrimaryAndTheMeltSourceDepthFollowsTheWorld() {
        // 40 m per block; the depth is then what the 117 blocks from sea level (63) down to the observed lava level (-54) stand for
        assertEquals(40, world.get(Settings.SCALE_UNDERGROUND), 1e-12);
        assertEquals(40, volcano.get(Settings.SCALE_UNDERGROUND), 1e-12);
        assertEquals(4680, volcano.get(Settings.SCALE_MELT_SOURCE_DEPTH), 1e-9);
        Resolved r = volcano.resolve(Settings.SCALE_UNDERGROUND);
        assertEquals(Level.BUILT_IN, r.source());
        assertFalse(r.unresolved());
        // an explicit scale moves the depth with it
        world.set(Settings.SCALE_UNDERGROUND, 20);
        assertEquals(2340, volcano.get(Settings.SCALE_MELT_SOURCE_DEPTH), 1e-9);
        world.set(Settings.SCALE_UNDERGROUND, Settings.INHERIT);
        assertEquals(40, volcano.get(Settings.SCALE_UNDERGROUND), 1e-12);

        // Only an explicit depth derives the scale; it and the datum are read where the question is asked.

        // The depth and the datum it is derived from are settings too, read where the question is asked.
        world.set(Settings.SCALE_MELT_SOURCE_DEPTH, 2340);
        assertEquals(20, volcano.get(Settings.SCALE_UNDERGROUND), 1e-12);
        world.set(Settings.SCALE_DATUM_Y, 46);
        assertEquals(23.4, volcano.get(Settings.SCALE_UNDERGROUND), 1e-12);
        global.set(Settings.SCALE_UNDERGROUND, 30);
        assertEquals(30, volcano.get(Settings.SCALE_UNDERGROUND), "an explicit value wins over the derivation");
    }

    @Test
    void whatIsPinnedCanAlwaysBeReadBack() {
        // a sea level of -1 is a datum like any other, although -1 says "follow the parent" when it is set by hand
        SettingsLayer w = new SettingsLayer(Level.WORLD, "low sea", global, new WorldProfile(-64, 320, -1, WorldProfile.UNKNOWN));
        SettingsLayer v = new SettingsLayer(Level.VOLCANO, "v", w, null);
        v.pinAll();
        assertEquals(-1, v.pins().get("scale.datumY"));
        SettingsLayer read = new SettingsLayer(Level.VOLCANO, "read", w, null);
        read.loadPins(v.pins());
        assertEquals(-1, read.get(Settings.SCALE_DATUM_Y));
        assertEquals(v.pins(), read.pins());
        assertThrows(IllegalArgumentException.class, () -> w.load(Map.of("scale.datumY", -1.0)), "an override is still never -1");

        // a derived value the setting would refuse is not derived: no volcano is made with it, and the message says why
        world.set(Settings.SCALE_MELT_SOURCE_DEPTH, 1);
        assertTrue(Double.isNaN(world.getOrNaN(Settings.SCALE_UNDERGROUND)), "1 m over 117 blocks is under the 0.01 minimum");
        SettingsLayer fresh = new SettingsLayer(Level.VOLCANO, "fresh", world, null);
        UnresolvedSettingException refused = assertThrows(UnresolvedSettingException.class, fresh::pinAll);
        assertTrue(refused.getMessage().contains("scale.meltSourceDepth 1 over 117 blocks"), refused.getMessage());
        assertEquals(Map.of(), fresh.pins(), "nothing is pinned");
    }

    @Test
    void anUndergroundOfAFewBlocksHasNoDerivedScale() {
        // the End (sea level at the world's bottom) and a superflat world (one block under the sea level)
        for (WorldProfile thin : List.of(new WorldProfile(0, 256, 0, WorldProfile.UNKNOWN), new WorldProfile(-64, 320, -63, WorldProfile.UNKNOWN),
                new WorldProfile(0, 256, 32, 31))) {
            SettingsLayer w = new SettingsLayer(Level.WORLD, "thin", global, thin);
            assertTrue(w.resolve(Settings.SCALE_UNDERGROUND).unresolved(), thin.toString());
            UnresolvedSettingException e = assertThrows(UnresolvedSettingException.class, () -> w.get(Settings.SCALE_UNDERGROUND));
            assertTrue(e.getMessage().contains("at least 8 are needed"), e.getMessage());
            assertTrue(w.set(Settings.SCALE_UNDERGROUND, 50).applied());
            assertEquals(50, w.get(Settings.SCALE_UNDERGROUND), "an explicit value is all it takes");
        }
        // eight blocks are enough
        SettingsLayer shallow = new SettingsLayer(Level.WORLD, "shallow", global, new WorldProfile(0, 256, 8, WorldProfile.UNKNOWN));
        assertEquals(40, shallow.get(Settings.SCALE_UNDERGROUND));
        assertEquals(320, shallow.get(Settings.SCALE_MELT_SOURCE_DEPTH));
        shallow.set(Settings.SCALE_MELT_SOURCE_DEPTH, 5000);
        assertEquals(625, shallow.get(Settings.SCALE_UNDERGROUND), "an explicit depth derives the scale");
    }

    @Test
    void anUnobservedLavaLevelFallsBackToTheWorldBottom() {
        SettingsLayer w = new SettingsLayer(Level.WORLD, "fresh", global, new WorldProfile(-64, 320, 63, WorldProfile.UNKNOWN));
        assertFalse(w.profile().lavaLevelObserved());
        assertEquals(40, w.get(Settings.SCALE_UNDERGROUND), 1e-12);
        assertEquals(40 * 127, w.get(Settings.SCALE_MELT_SOURCE_DEPTH), 1e-9);

        List<Setting> changed = new ArrayList<>();
        SettingsLayer v = new SettingsLayer(Level.VOLCANO, "v", w, null);
        v.onChange(changed::add);
        w.profile(w.profile().withLavaLevel(-54));
        assertEquals(40 * 117, v.get(Settings.SCALE_MELT_SOURCE_DEPTH), 1e-9, "the observation is used as soon as it exists");
        assertEquals(40, v.get(Settings.SCALE_UNDERGROUND), 1e-12);
        assertFalse(changed.contains(Settings.SCALE_TIME));

        // A tall world: the same scale, a deeper source; not the surface scale and not the build height.
        SettingsLayer tall = new SettingsLayer(Level.WORLD, "tall", global, new WorldProfile(-2032, 2032, 63, -2022));
        assertEquals(40, tall.get(Settings.SCALE_UNDERGROUND), 1e-12);
        assertEquals(40.0 * 2085, tall.get(Settings.SCALE_MELT_SOURCE_DEPTH), 1e-9);
        assertEquals(10, tall.get(Settings.SCALE_HORIZONTAL));
    }

    @Test
    void aWorldWithoutAVerticalRangeNeedsExplicitValues() {
        int u = WorldProfile.UNKNOWN;
        SettingsLayer cubic = new SettingsLayer(Level.WORLD, "cubic", global, new WorldProfile(u, u, u, u));
        SettingsLayer v = new SettingsLayer(Level.VOLCANO, "v", cubic, null);
        assertFalse(cubic.profile().verticallyBounded());
        UnresolvedSettingException e = assertThrows(UnresolvedSettingException.class, () -> v.get(Settings.SCALE_UNDERGROUND));
        assertSame(Settings.SCALE_UNDERGROUND, e.setting());
        assertTrue(e.getMessage().startsWith("scale.underground needs an explicit value in"), e.getMessage());
        assertThrows(UnresolvedSettingException.class, () -> v.get(Settings.SCALE_DATUM_Y));
        assertTrue(v.resolve(Settings.SCALE_UNDERGROUND).unresolved());
        assertTrue(v.resolve(Settings.SCALE_UNDERGROUND).describe().contains("needs an explicit value"));
        assertThrows(UnresolvedSettingException.class, () -> GeoScale.resolve(v));
        assertThrows(UnresolvedSettingException.class, v::pinAll, "no volcano is created until an admin sets them");
        assertEquals(Map.of(), v.pins(), "a failed pin leaves nothing half pinned");
        assertEquals(10, v.get(Settings.SCALE_HORIZONTAL), "settings that need no world still resolve");

        // Sea level known, no bottom and no observation: the datum resolves, the depth scale does not.
        SettingsLayer open = new SettingsLayer(Level.WORLD, "open", global, new WorldProfile(u, u, 63, u));
        assertEquals(63, open.get(Settings.SCALE_DATUM_Y));
        assertTrue(open.resolve(Settings.SCALE_UNDERGROUND).unresolved());
        // An observation is enough, even without a bottom.
        open.profile(open.profile().withLavaLevel(-437));
        assertEquals(40, open.get(Settings.SCALE_UNDERGROUND), 1e-12);
        assertEquals(20_000, open.get(Settings.SCALE_MELT_SOURCE_DEPTH), 1e-9);

        cubic.set(Settings.SCALE_DATUM_Y, 0);
        assertThrows(UnresolvedSettingException.class, v::pinAll);
        cubic.set(Settings.SCALE_UNDERGROUND, 40);
        v.pinAll();
        assertEquals(new GeoScale(10, 40, 0, 1), GeoScale.resolve(v));
        assertTrue(global.resolve(Settings.SCALE_UNDERGROUND).unresolved(), "the global layer has no world");
        assertFalse(v.set(Settings.SCALE_DATUM_Y, 5).warnings().isEmpty());
        cubic.set(Settings.SCALE_DATUM_Y, -1);
        assertFalse(v.set(Settings.SCALE_DATUM_Y, -1).applied(), "nothing to re-pin to");
        assertEquals(5, v.get(Settings.SCALE_DATUM_Y));
    }

    @Test
    void listenersHearChangesTheyFollow() {
        List<String> heard = new ArrayList<>();
        global.onChange(s -> heard.add("global:" + s.key));
        world.onChange(s -> heard.add("world:" + s.key));
        volcano.onChange(s -> heard.add("volcano:" + s.key));
        global.set(Settings.SCALE_TIME, 1);
        assertEquals(List.of("global:scale.time", "world:scale.time", "volcano:scale.time"), heard);
        heard.clear();
        world.set(Settings.SCALE_TIME, 2);
        assertEquals(List.of("world:scale.time", "volcano:scale.time"), heard);
        heard.clear();
        global.set(Settings.SCALE_TIME, 3);
        assertEquals(List.of("global:scale.time"), heard, "layers under an override do not change");
        heard.clear();
        global.set(Settings.SCALE_TIME, 3);
        world.set(Settings.SPEED_SUCCESSION, -1);
        assertEquals(List.of(), heard, "no change, no event");
        volcano.pinAll();
        global.set(Settings.SCALE_HORIZONTAL, 30);
        assertEquals(List.of("global:scale.horizontal", "world:scale.horizontal"), heard, "a pinned volcano does not move");
    }

    @Test
    void theRegistryIsExtensible() {
        Setting extra = Settings.speed("testOnlyProcess", 4, "registered by a later stage");
        assertSame(extra, Settings.byKey("speed.testOnlyProcess"));
        assertTrue(Settings.all().contains(extra));
        // Layers created before the registration grow on demand.
        assertEquals(4, volcano.get(extra));
        world.set(extra, 9);
        assertEquals(9, volcano.get(extra));
        assertEquals(Map.of("speed.testOnlyProcess", 9.0), world.overrides());
        assertThrows(IllegalArgumentException.class, () -> Settings.speed("testOnlyProcess", 1, "twice"));
        assertThrows(IllegalArgumentException.class, () -> Settings.register(Settings.SCALE_TIME));
        assertNull(Settings.byKey("scale.metresPerBlock"));
        assertNotNull(Settings.byKey("world.biomeChanges"));
        Setting loose = Setting.number("test.unregistered", Setting.Apply.LIVE, Setting.Scope.GLOBAL, 0, 1, 0, "", "");
        assertThrows(IllegalArgumentException.class, () -> global.get(loose));
        assertThrows(IllegalArgumentException.class,
                () -> Setting.number("Bad Key", Setting.Apply.LIVE, Setting.Scope.GLOBAL, 0, 1, 0, "", ""));
        assertThrows(IllegalArgumentException.class,
                () -> Setting.number("test.badDefault", Setting.Apply.LIVE, Setting.Scope.GLOBAL, 0, 1, 2, "", ""));
    }

    @Test
    void clockReadsTheTimeScaleLive() {
        assertEquals(72, Clock.seconds(volcano, 20), 1e-12);
        global.set(Settings.SCALE_TIME, Clock.REAL_TIME_SECONDS_PER_TICK);
        assertEquals(1, Clock.seconds(volcano, 20), 1e-12);
        assertEquals(20, Clock.ticks(volcano, 1), 1e-9);
    }
}
