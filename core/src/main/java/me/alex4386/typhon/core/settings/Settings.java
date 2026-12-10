package me.alex4386.typhon.core.settings;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import me.alex4386.typhon.core.settings.Setting.Apply;
import me.alex4386.typhon.core.settings.Setting.Scope;
import me.alex4386.typhon.core.settings.Setting.Type;

/**
 * The registry of every {@link Setting}, and the built-in ones. Later stages add their own with
 * {@link #register} (or {@link #speed} for a speed multiplier) from a static initialiser.
 *
 * <p>The defaults and their rationale are published in {@code .github/docs/settings.md}; a test
 * keeps that table and this class in step.
 */
public final class Settings {
    /** "Follow the parent", at every layer. Never a valid explicit value. */
    public static final double INHERIT = -1;
    /**
     * Fewest blocks between the datum and the lava level (or the world's bottom) that
     * {@code scale.underground} is derived from. A thinner underground says nothing about a depth of
     * kilometres (a superflat world, the End), and lava this close to sea level is not the lava of the
     * world's bottom (the Nether's ocean): such a world gets no derived value, it needs an explicit one.
     */
    public static final int MIN_UNDERGROUND_BLOCKS = 8;

    private static final Map<String, Setting> BY_KEY = new ConcurrentHashMap<>();
    private static volatile Setting[] all = new Setting[0];

    // ---- scales -------------------------------------------------------------------------------

    /** Real metres per block: horizontally, and vertically at and above the datum. */
    public static final Setting SCALE_HORIZONTAL = register(Setting.number("scale.horizontal",
            Apply.PINNED, Scope.VOLCANO, 0.01, 10_000, 10, "m/block",
            "Real metres one block stands for above ground"));

    /** The Y where the vertical scale changes from the surface length to the underground length. */
    public static final Setting SCALE_DATUM_Y = register(Setting.derived("scale.datumY", Type.INTEGER,
            Apply.PINNED, Scope.VOLCANO, -8_000_000, 8_000_000,
            (world, at) -> world.seaLevelY() == WorldProfile.UNKNOWN ? Double.NaN : world.seaLevelY(),
            "auto: the world's sea level", "Y",
            "Height below which the underground scale applies"));

    /** Real depth from the datum down to the lava at the world's bottom. */
    public static final Setting SCALE_MELT_SOURCE_DEPTH = register(Setting.number("scale.meltSourceDepth",
            Apply.PINNED, Scope.WORLD, 1, 1_000_000, 5000, "m",
            "Real depth the lava level at the bottom of the world stands for"));

    /** Real metres per block of depth below the datum. */
    public static final Setting SCALE_UNDERGROUND = register(Setting.derived("scale.underground", Type.NUMBER,
            Apply.PINNED, Scope.VOLCANO, 0.01, 100_000, Settings::deriveUnderground,
            "auto: `scale.meltSourceDepth / (scale.datumY − lava level)`", "m/block",
            "Real metres one block of depth stands for below the datum"));

    /** Real lava thickness that is drawn as one full block. */
    public static final Setting SCALE_LAVA_DISPLAY_THICKNESS = register(Setting.number(
            "scale.lavaDisplayThickness", Apply.LIVE, Scope.VOLCANO, 0.01, 1000, 2.5, "m",
            "Real thickness of molten lava that is shown as one block"));

    /** Physical seconds per server tick. */
    public static final Setting SCALE_TIME = register(Setting.number("scale.time",
            Apply.LIVE, Scope.VOLCANO, 0.001, 1_000_000, 3.6, "s/tick",
            "Physical seconds simulated per server tick (0.05 is real time)"));

    /** Real m³ per m³ of block space. */
    public static final Setting SCALE_VOLUME = register(Setting.number("scale.volume",
            Apply.PINNED, Scope.VOLCANO, 1e-6, 1_000_000, 1, "×",
            "Real volume per volume of blocks; above 1 the same eruption builds a smaller edifice"));

    // ---- speed multipliers: each scales the coefficients of one process, never elapsed time ------

    public static final Setting SPEED_HEAT_CONDUCTION = speed("heatConduction", 1,
            "Speed of heat conduction through rock (alone, it changes how fast intrusions freeze against their supply)");
    /** Pace of the slow magmatic system: supply, the conduction of the volcano's domain and slow kinetics together. */
    public static final Setting SPEED_PLUMBING = speed("plumbing", 1000,
            "Pace of the slow magmatic system: magma supply, heat conduction around the volcano and slow kinetics together");
    public static final Setting SPEED_HYDROTHERMAL = speed("hydrothermal", 1,
            "Speed of hydrothermal circulation and alteration");
    public static final Setting SPEED_GAS_DIFFUSION = speed("gasDiffusion", 1,
            "Speed of gas moving through the ground");
    public static final Setting SPEED_SUCCESSION = speed("succession", 100,
            "Speed of vegetation returning to new ground");
    public static final Setting SPEED_WEATHERING = speed("weathering", 1000,
            "Speed of rock weathering to soil");

    // ---- world ----------------------------------------------------------------------------------

    public static final Setting WORLD_BIOME_CHANGES = register(Setting.toggle("world.biomeChanges",
            Scope.WORLD, false, "Whether volcanoes may change biomes in this world"));

    // ---- budgets --------------------------------------------------------------------------------

    /** Wall time per server tick that the subsurface engines of all worlds may use together. */
    public static final Setting BUDGET_TICK_MILLIS = register(Setting.number("budget.tickMillis",
            Apply.LIVE, Scope.GLOBAL, 0, 1000, 2, "ms",
            "Wall time per tick for the subsurface engines of all worlds together"));

    // ---- subsurface fields ----------------------------------------------------------------------

    /** The background geotherm. */
    public static final Setting HEAT_GEOTHERMAL_GRADIENT = register(Setting.number("heat.geothermalGradient",
            Apply.LIVE, Scope.WORLD, 0, 1000, 30, "K/km",
            "Background rise of rock temperature with depth"));

    /** SiO2 of the stone family: the generic crust that chambers assimilate. */
    public static final Setting ROCK_CRUST_SILICA = register(Setting.number("rock.crustSilica",
            Apply.LIVE, Scope.WORLD, 40, 80, 66, "wt%",
            "Silica content of ordinary stone"));

    /** SiO2 of the deepslate family. */
    public static final Setting ROCK_DEEP_CRUST_SILICA = register(Setting.number("rock.deepCrustSilica",
            Apply.LIVE, Scope.WORLD, 40, 80, 58, "wt%",
            "Silica content of deepslate"));

    // ---- groundwater, gas, shallow ground --------------------------------------------------------

    /** Depth of the water table under high ground before recharge has relaxed it. */
    public static final Setting WATER_INITIAL_DEPTH = register(Setting.number("water.initialDepth",
            Apply.LIVE, Scope.WORLD, 0, 10_000, 20, "m",
            "Depth of the water table under the ground where nothing has been simulated yet"));

    /** Precipitation where the biome's downfall is 1. */
    public static final Setting WATER_RAIN_MAX = register(Setting.number("water.rainMax",
            Apply.LIVE, Scope.WORLD, 0, 100, 2, "m/yr",
            "Precipitation of a biome with full downfall"));

    /** Depth to which the kind of the surface block sets the permeability of the ground. */
    public static final Setting WATER_WEATHERED_DEPTH = register(Setting.number("water.weatheredDepth",
            Apply.LIVE, Scope.WORLD, 0, 100_000, 50, "m",
            "Depth to which the surface material sets how permeable the ground is"));

    /** Upper bound of bulk section reads per tick. */
    public static final Setting WATER_SCAN_SECTIONS_PER_TICK = register(Setting.number("water.scanSectionsPerTick",
            Apply.LIVE, Scope.WORLD, 0, 4096, 4, "sections",
            "Most 16-block sections read from the world per tick (flooded caves, lava pockets, rock kinds)"));

    /** Smallest cluster of wet surface cells (4 x 4 blocks each) that is a water body with a fixed level. */
    public static final Setting WATER_MIN_BODY_CELLS = register(Setting.number("water.minBodyCells",
            Apply.LIVE, Scope.WORLD, 1, 4096, 4, "cells",
            "Smallest patch of surface water (in 4 x 4 block cells) that feeds the groundwater"));

    public static final Setting GAS_LAYER_HEIGHT = register(Setting.number("gas.layerHeight",
            Apply.LIVE, Scope.WORLD, 0.1, 1000, 10, "m",
            "Height of the layer of air next to the ground that volcanic gas is mixed into"));

    public static final Setting GAS_EDDY_DIFFUSIVITY = register(Setting.number("gas.eddyDiffusivity",
            Apply.LIVE, Scope.WORLD, 0, 10_000, 5, "m²/s",
            "How fast gas spreads sideways in still air"));

    public static final Setting GAS_ENTRAINMENT = register(Setting.number("gas.entrainment",
            Apply.LIVE, Scope.WORLD, 0, 100, 0.01, "m/s",
            "How fast the gas layer is diluted into the air above it"));

    public static final Setting GAS_SCRUB_LENGTH = register(Setting.number("gas.scrubLength",
            Apply.LIVE, Scope.WORLD, 0.01, 1_000_000, 100, "m",
            "Length of water-filled rock that removes all but 1/e of the sulfur dioxide passing through"));

    /** The shallow depth whose temperature and wetness the surface shows. */
    public static final Setting GEO_RESERVOIR_DEPTH = register(Setting.number("geo.reservoirDepth",
            Apply.LIVE, Scope.WORLD, 0.1, 1000, 10, "m",
            "Depth of the shallow ground that hot springs, fumaroles and the inspect tool read"));

    public static final Setting INSPECT_UPDATE_TICKS = register(Setting.number("inspect.updateTicks",
            Apply.LIVE, Scope.GLOBAL, 1, 1200, 5, "ticks",
            "Ticks between two updates of the inspect display"));

    private Settings() {}

    /**
     * Adds a setting. Call once per key, from a static initialiser, before layers are read on
     * other threads.
     *
     * @throws IllegalArgumentException on a duplicate key
     */
    public static synchronized Setting register(Setting s) {
        if (s.ordinal >= 0 || BY_KEY.containsKey(s.key))
            throw new IllegalArgumentException("setting registered twice: " + s.key);
        Setting[] grown = Arrays.copyOf(all, all.length + 1);
        s.ordinal = all.length;
        grown[s.ordinal] = s;
        BY_KEY.put(s.key, s);
        all = grown;
        return s;
    }

    /**
     * Registers the speed multiplier {@code speed.<name>}: LIVE, per volcano, scaling the transport
     * coefficients of one process. 0 stops the process.
     */
    public static Setting speed(String name, double builtIn, String description) {
        return register(Setting.number("speed." + name, Apply.LIVE, Scope.VOLCANO, 0, 1_000_000_000, builtIn,
                "×", description));
    }

    /** The setting of that key, or null. */
    public static Setting byKey(String key) {
        return BY_KEY.get(key);
    }

    /** Every setting, in registration order. */
    public static List<Setting> all() {
        return List.of(all);
    }

    static int count() {
        return all.length;
    }

    static Setting at(int ordinal) {
        return all[ordinal];
    }

    /**
     * The sea level (datum) down to the lava at the world's bottom stands for the depth of the melt
     * source. Without an observed lava level the world bottom is used; a world with neither a
     * bottom nor an observation has no default, and neither has one whose underground is thinner
     * than {@link #MIN_UNDERGROUND_BLOCKS} or whose result is outside the setting's range: a value that
     * could not be set by hand is not derived either.
     */
    private static double deriveUnderground(WorldProfile world, SettingsLayer at) {
        double datum = at.getOrNaN(SCALE_DATUM_Y);
        double depth = at.getOrNaN(SCALE_MELT_SOURCE_DEPTH);
        int lava = world.lavaLevelY();
        if (lava == WorldProfile.UNKNOWN) {
            if (!world.verticallyBounded()) return Double.NaN;
            lava = world.minY();
        }
        double blocks = datum - lava;
        if (!(blocks >= MIN_UNDERGROUND_BLOCKS)) return Double.NaN; // also when the datum is unresolved
        double value = depth / blocks;
        return SCALE_UNDERGROUND.check(value) == null ? value : Double.NaN;
    }

    /**
     * Why a setting has no value at a layer, for the message that asks for an explicit one; null when
     * there is nothing more to say than that.
     */
    static String whyUnresolved(Setting s, SettingsLayer at) {
        if (s != SCALE_UNDERGROUND) return null;
        WorldProfile world = at.profile();
        double datum = at.getOrNaN(SCALE_DATUM_Y), depth = at.getOrNaN(SCALE_MELT_SOURCE_DEPTH);
        if (datum != datum) return "scale.datumY has no value here either";
        int lava = world.lavaLevelY();
        if (lava == WorldProfile.UNKNOWN) {
            if (!world.verticallyBounded()) return "the world has no bottom and no lava level was observed";
            lava = world.minY();
        }
        double blocks = datum - lava;
        if (!(blocks >= MIN_UNDERGROUND_BLOCKS))
            return "only " + Setting.format(Math.max(0, blocks)) + " blocks lie between the datum (Y " + Setting.format(datum)
                    + ") and the " + (world.lavaLevelObserved() ? "lava level" : "bottom of the world") + " (Y " + lava
                    + "); at least " + MIN_UNDERGROUND_BLOCKS + " are needed to derive it";
        return "scale.meltSourceDepth " + Setting.format(depth) + " over " + Setting.format(blocks) + " blocks would be "
                + Setting.format(depth / blocks) + ", and it " + SCALE_UNDERGROUND.check(depth / blocks);
    }
}
