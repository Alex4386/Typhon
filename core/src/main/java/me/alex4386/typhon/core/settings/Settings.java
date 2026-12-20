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

    /** The underground length where neither it nor a melt-source depth was set: 40 m per block of depth, in every world. */
    public static final double DEFAULT_UNDERGROUND = 40;

    /** Real depth from the datum down to the lava at the world's bottom: what the world has, at its underground scale. */
    public static final Setting SCALE_MELT_SOURCE_DEPTH = register(Setting.derived("scale.meltSourceDepth", Type.NUMBER,
            Apply.PINNED, Scope.WORLD, 1, 1_000_000, Settings::deriveMeltSourceDepth,
            "auto: `scale.underground × (scale.datumY − lava level)`", "m",
            "Real depth the lava level at the bottom of the world stands for"));

    /** Real metres per block of depth below the datum. */
    public static final Setting SCALE_UNDERGROUND = register(Setting.derived("scale.underground", Type.NUMBER,
            Apply.PINNED, Scope.VOLCANO, 0.01, 100_000, Settings::deriveUnderground,
            "auto: 40, or `scale.meltSourceDepth / (scale.datumY − lava level)` where that depth is set", "m/block",
            "Real metres one block of depth stands for below the datum"));

    /** Real lava thickness that is drawn as one full block. */
    public static final Setting SCALE_LAVA_DISPLAY_THICKNESS = register(Setting.number(
            "scale.lavaDisplayThickness", Apply.LIVE, Scope.VOLCANO, 0.01, 1000, 2.5, "m",
            "Real thickness of molten lava that is shown as one block"));

    /**
     * Real thickness of fallen tephra that is shown as one block (decision D5, products plan P7): a display
     * scale, like the lava's. Thinner ash is only drawn (the mod; the ash-fog biome, P9). An estimate of what reads
     * well: 0.1 m, about where weak roofs begin to fail under wet ash (Spence et al. 2005).
     */
    public static final Setting SCALE_ASH_DISPLAY_THICKNESS = register(Setting.number("scale.ashDisplayThickness",
            Apply.LIVE, Scope.WORLD, 1e-4, 1000, 0.1, "m",
            "Real thickness of fallen ash and lapilli that is shown as one block"));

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
    public static final Setting SPEED_PLUMBING = speed("plumbing", 1,
            "Pace of the slow magmatic system: magma supply, heat conduction around the volcano and slow kinetics together");
    public static final Setting SPEED_HYDROTHERMAL = speed("hydrothermal", 1,
            "Speed of hydrothermal circulation and alteration");
    public static final Setting SPEED_GAS_DIFFUSION = speed("gasDiffusion", 1,
            "Speed of gas moving through the ground");
    /**
     * Speed of vegetation succession (P25). World scope: the plants it moves belong to the world's deposit ledger, not
     * to a volcano (owner decision P25.2, pending review). 10 (decision D38): forest back on new lava in 100-300 years
     * takes 10-30 years of world time, a few months of uptime on the 72× clock.
     */
    public static final Setting SPEED_SUCCESSION = register(Setting.number("speed.succession", Apply.LIVE, Scope.WORLD,
            0, 1_000_000_000, 10, "×", "Speed of vegetation returning to new ground"));
    public static final Setting SPEED_WEATHERING = speed("weathering", 1000,
            "Speed of rock weathering to soil");

    // ---- world ----------------------------------------------------------------------------------

    public static final Setting WORLD_BIOME_CHANGES = register(Setting.toggle("world.biomeChanges",
            Scope.WORLD, false, "Whether volcanoes may change biomes in this world"));

    // ---- the deep source ----------------------------------------------------------------------

    /**
     * The tectonic setting the volcanoes' mantle source melts in, which sets the metals of their
     * supply. auto: inferred from the world's terrain at each site ({@code TectonicClassifier}); the
     * order of the names is {@code TectonicSetting}'s.
     */
    public static final Setting DEEP_PROVINCE = register(Setting.choice("deep.province", Apply.LIVE, Scope.VOLCANO,
            List.of("auto", "arc", "rift", "hotspot", "craton", "ocean"), "auto: inferred from the terrain at the site",
            "Tectonic setting the mantle source melts in: how much it melts and how oxidised it is"));

    /**
     * The reward layer of ore ({@code docs/ai/ore-genesis.md}). Not physics: ore blocks form either
     * way. On, every source melts as a fertile one ({@code MantleMelting.fertile}), so rich magma is
     * more common.
     */
    public static final Setting REWARD_ORES = register(Setting.toggle("reward.ores", Scope.WORLD, false,
            "Reward layer: the deep magma of every volcano is fertile (rich in copper, gold and sulfur), so more ore forms"));

    /**
     * Gameplay value, not physics: the v0 rock picks (products P27c). On, a few blocks of frozen lava and of
     * thrown bombs are written as amethyst, quartz, crying obsidian or nether quartz ore, by the shares of
     * {@code reward.RockPicks}. Off, nothing is picked and the world runs as without it.
     */
    public static final Setting REWARD_ROCK_PICKS = register(Setting.toggle("reward.rockPicks", Scope.WORLD, false,
            "Reward layer: a few blocks of lava rock and bombs come out as amethyst, quartz, crying obsidian or nether quartz ore"));

    /**
     * Gameplay value, not physics: amethyst geodes (products P27d). On, the upper part of thick basalt and andesite
     * flows gets small geodes once it has cooled below 60 °C ({@code reward.Geodes}); the millions of years real
     * geodes take to fill are skipped. Off, nothing is booked or written.
     */
    public static final Setting REWARD_GEODES = register(Setting.toggle("reward.geodes", Scope.WORLD, false,
            "Reward layer: thick basalt and andesite flows get small amethyst geodes once they have cooled"));

    /**
     * Gameplay value: the thinnest flow (m) a geode sits in (products P27d). Default 5 m, the thinnest
     * mineralised level of Arduin-Rode et al. 2025 (5-9 m in flows up to 60 m).
     */
    public static final Setting REWARD_GEODE_MIN_FLOW = register(Setting.number("reward.geodeMinFlowM",
            Apply.LIVE, Scope.WORLD, 1, 60, 5, "m",
            "Reward layer: the thinnest lava flow that gets geodes"));

    // ---- the punishing layer (products P27) ------------------------------------------------------

    /**
     * Gameplay value, not physics: the gate of the player tilts (products P27). Off, nothing of the layer
     * is read and the world runs as without it. Rewards have their own {@code reward.*} toggles.
     */
    public static final Setting PUNISHING_ENABLED = register(Setting.toggle("punishing.enabled", Scope.WORLD, false,
            "Punishing layer: hazards lean toward players in the open (gameplay, not physics)"));

    /**
     * Gameplay value, not physics: k of the sentient-bomb tilt (products P27b). An eligible player in the
     * open owes (1 + k) / (1 + k·P_S) times the natural hits. Inert while {@link #PUNISHING_ENABLED} is off.
     */
    public static final Setting PUNISHING_BOMBS_PLAYER_ODDS = register(Setting.number("punishing.bombs.playerOdds",
            Apply.LIVE, Scope.VOLCANO, 0, 3, 0.1, "×",
            "Punishing layer: how much more often bombs hit a player in the open than physics alone gives"));

    /**
     * Gameplay value, not physics: real seconds after a respawn in which the tilts pass a player by (products
     * P27a). The hosts read it when they report the players. Inert while {@link #PUNISHING_ENABLED} is off.
     */
    public static final Setting PUNISHING_RESPAWN_GRACE = register(Setting.number("punishing.targets.respawnGraceSeconds",
            Apply.LIVE, Scope.WORLD, 0, 600, 60, "s",
            "Punishing layer: real seconds after a respawn in which a player is not leaned toward"));

    /** Gameplay value: the inspect tool says the punishing layer is on and shows its odds (products P27). Inert while the gate is off. */
    public static final Setting PUNISHING_DISCLOSE = register(Setting.toggle("punishing.disclose", Scope.WORLD, true,
            "Punishing layer: the inspect tool shows that the layer is on and its odds"));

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

    /**
     * Rain in a thunderstorm where the biome's downfall is 1 (products P26b): the 2-year 1-hour intensity at Mount St.
     * Helens, 16 mm/h with 2.3 m of rain a year (Collins &amp; Dunne 2019, Table I).
     */
    public static final Setting WATER_STORM_RAIN = register(Setting.number("water.stormRain",
            Apply.LIVE, Scope.WORLD, 0, 500, 16, "mm/h",
            "Rain in a thunderstorm over a biome with full downfall"));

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

    // ---- atmosphere --------------------------------------------------------------------------------

    /** Height of the tropopause above the datum: the ICAO standard atmosphere's 11 km. */
    public static final Setting ATMOSPHERE_TROPOPAUSE = register(Setting.number("atmosphere.tropopause",
            Apply.LIVE, Scope.WORLD, 1000, 50_000, 11_000, "m",
            "Height above the datum where the air stops getting colder and the wind is strongest"));

    /** Wind at the tropopause, where the profile peaks (estimate, flagged). */
    public static final Setting ATMOSPHERE_WIND_SPEED = register(Setting.number("atmosphere.windSpeed",
            Apply.LIVE, Scope.WORLD, 0, 200, 20, "m/s",
            "Wind speed at the tropopause, the strongest wind of the profile"));

    /** Where the wind comes from, clockwise from north: the westerlies of the middle latitudes. */
    public static final Setting ATMOSPHERE_WIND_DIRECTION = register(Setting.number("atmosphere.windDirection",
            Apply.LIVE, Scope.WORLD, 0, 360, 270, "deg",
            "Direction the wind blows from, clockwise from north (270: from the west)"));

    /** The shallow depth whose temperature and wetness the surface shows. */
    public static final Setting GEO_RESERVOIR_DEPTH = register(Setting.number("geo.reservoirDepth",
            Apply.LIVE, Scope.WORLD, 0.1, 1000, 10, "m",
            "Depth of the shallow ground that hot springs, fumaroles and the inspect tool read"));

    // ---- magma plumbing ----------------------------------------------------------------------------

    /** Deep supply of a site: a boundary condition, like its composition. 0 = no source. */
    public static final Setting PLUMBING_SUPPLY = register(Setting.number("plumbing.supply",
            Apply.LIVE, Scope.VOLCANO, 0, 1e6, 0.05, "m³/s",
            "Magma entering the deep source of a volcano in dynamics mode (0 = none)"));

    /** Elastic volume of the deep source: unobservable; with the supply it sets the size and the repose of the pulses. */
    public static final Setting PLUMBING_SOURCE_VOLUME = register(Setting.number("plumbing.sourceVolume",
            Apply.LIVE, Scope.VOLCANO, 1e3, 1e15, 1e10, "m³",
            "Elastic volume of the deep source; sets how much magma one pulse carries"));

    public static final Setting PLUMBING_FRACTURE_TOUGHNESS = register(Setting.number("plumbing.fractureToughness",
            Apply.LIVE, Scope.VOLCANO, 1, 1e12, 1e7, "Pa·m^0.5",
            "Fracture toughness of the crust: what a dike or sill tip has to overcome"));

    /**
     * What a manual eruption holds on its body ({@code ManualHold}): the overpressure that gives its flux
     * (index 0), or the supply that comes in from below (index 1), the pressure then following physics.
     */
    public static final Setting MANUAL_HOLD = register(Setting.choice("manual.hold", Apply.LIVE, Scope.VOLCANO,
            List.of("pressure", "supply"), "pressure",
            "What a manual eruption holds: the body's pressure that gives the flux, or the supply that comes in from below"));

    /**
     * Whether a guided start chooses the magma's water itself (index 0, {@code free}) or keeps the vent's
     * {@code magma.water} (index 1, {@code magma}) and chooses only the rest ({@code StyleSolver.Conditions.fixedWater}).
     */
    public static final Setting GUIDED_WATER = register(Setting.choice("guided.water", Apply.LIVE, Scope.VOLCANO,
            List.of("free", "magma"), "free",
            "Whether a guided start chooses the magma's water, or keeps the vent's magma.water"));

    /** Performance cap; when it is hit the coldest dike that waits is handed to the cells as it is, and the hits are reported. */
    public static final Setting PLUMBING_MAX_MOLTEN_DIKES = register(Setting.number("plumbing.maxMoltenDikes",
            Apply.LIVE, Scope.VOLCANO, 0, 1024, 8, "dikes",
            "Most molten dikes a volcano simulates at once (a performance cap)"));

    public static final Setting PLUMBING_LOCK_UP = register(Setting.number("plumbing.lockUp",
            Apply.LIVE, Scope.VOLCANO, 0.1, 0.9, 0.5, "fraction",
            "Crystal fraction at which a magma mush stops flowing"));

    public static final Setting PLUMBING_CRYSTAL_SIZE = register(Setting.number("plumbing.crystalSize",
            Apply.LIVE, Scope.VOLCANO, 1e-5, 1, 0.002, "m",
            "Size of the crystals that settle out of a reservoir"));

    public static final Setting PLUMBING_MELT_COMPRESSIBILITY = register(Setting.number("plumbing.meltCompressibility",
            Apply.LIVE, Scope.VOLCANO, 1e-13, 1e-6, 1e-10, "1/Pa",
            "Compressibility of bubble-free magma"));

    public static final Setting PLUMBING_CRYSTAL_SILICA_DEFICIT = register(Setting.number("plumbing.crystalSilicaDeficit",
            Apply.LIVE, Scope.VOLCANO, 0, 30, 6, "wt%",
            "How much poorer in silica the settling crystals are than the melt"));

    public static final Setting ROCK_SHEAR_MODULUS = register(Setting.number("rock.shearModulus",
            Apply.LIVE, Scope.VOLCANO, 1e6, 1e12, 3e9, "Pa",
            "Shear modulus of the crust"));

    public static final Setting ROCK_POISSON_RATIO = register(Setting.number("rock.poissonRatio",
            Apply.LIVE, Scope.VOLCANO, 0, 0.49, 0.25, "ratio",
            "Poisson ratio of the crust"));

    /** Friction coefficient of the Mohr–Coulomb test (Byerlee 1978: 0.6 for most rocks above 200 MPa normal stress). */
    public static final Setting STRESS_FRICTION = register(Setting.number("stress.friction",
            Apply.LIVE, Scope.VOLCANO, 0, 2, 0.6, "ratio",
            "Friction coefficient of the crust: how much the normal stress on a plane holds it against slipping"));

    /** A boundary condition: regional tectonics are not modelled. */
    public static final Setting STRESS_REGIONAL_DIFFERENTIAL = register(Setting.number("stress.regionalDifferential",
            Apply.LIVE, Scope.VOLCANO, 0, 1e9, 1e6, "Pa",
            "How much more compressive the regional horizontal stress is along the site's stress azimuth"));

    /**
     * Friction left on a plane while it slips: a failure drops the shear stress to this times the
     * effective normal stress. A calibration, flagged: with 0.6 static it gives the 1–10 MPa stress
     * drops Kanamori &amp; Anderson (1975) report at a few km; laboratory friction at seismic slip rates
     * is lower still (Di Toro et al. 2011; verify).
     */
    public static final Setting STRESS_RESIDUAL_FRICTION = register(Setting.number("stress.residualFriction",
            Apply.LIVE, Scope.VOLCANO, 0, 2, 0.5, "ratio",
            "Friction of a plane while it slips: a quake drops the shear stress on it to this times the normal stress"));

    /**
     * Rate-and-state friction of a caldera's ring fault (Segall &amp; Anderson 2021): the direct effect a.
     * A calibration, flagged: their inversion leaves it unresolved; 0.008 is Beeler et al. (1994) on
     * granite as Marone (1998, fig. 3) gives it.
     */
    public static final Setting CALDERA_RATE_STATE_A = register(Setting.number("caldera.rateStateA",
            Apply.LIVE, Scope.VOLCANO, 1e-4, 0.1, 0.008, "ratio",
            "Direct effect a of the ring fault's rate-and-state friction"));

    /**
     * b − a of the ring fault: above 0 it weakens as it speeds up and can stick and slip. A calibration,
     * flagged: inside Segall &amp; Anderson's (2021) Kīlauea posterior, 0.9e-3 to 6e-3; 2.5e-3 gives their
     * 3 MPa pressure steps in the Kīlauea rig ({@code CalderaPistonTest}), 3e-3 gives 3.8 MPa.
     */
    public static final Setting CALDERA_RATE_STATE_B_MINUS_A = register(Setting.number("caldera.rateStateBMinusA",
            Apply.LIVE, Scope.VOLCANO, -0.05, 0.05, 2.5e-3, "ratio",
            "b minus a of the ring fault's rate-and-state friction: above 0 the caldera floor drops in steps"));

    /**
     * State evolution distance dc of the ring fault. A calibration, flagged: Segall &amp; Anderson (2021)
     * bound it at 10 mm or less at Kīlauea.
     */
    public static final Setting CALDERA_SLIP_WEAKENING = register(Setting.number("caldera.slipWeakeningM",
            Apply.LIVE, Scope.VOLCANO, 1e-6, 1, 1e-3, "m",
            "Slip over which the ring fault's friction evolves (dc)"));

    public static final Setting UNREST_SEISMIC_EFFICIENCY = register(Setting.number("unrest.seismicEfficiency",
            Apply.LIVE, Scope.VOLCANO, 0, 1, 1e-3, "fraction",
            "Share of the conduit flow's mechanical power radiated as tremor"));

    // ---- conduit and clasts (the coefficients of the conduit model, per volcano) ------------------

    public static final Setting CONDUIT_FRICTION = conduit("friction", 1e-4, 1, 0.02, "ratio",
            "Darcy friction factor of turbulent flow in the conduit");
    public static final Setting CONDUIT_FRAGMENTATION_POROSITY = conduit("fragmentationPorosity", 0.3, 0.95, 0.75, "fraction",
            "Gas volume fraction at which the magma foam breaks into fragments");
    public static final Setting CONDUIT_PERMEABILITY = conduit("permeability", 1e-18, 1e-6, 1e-11, "m²",
            "Permeability of the bubble network gas escapes through");
    public static final Setting CONDUIT_GAS_VISCOSITY = conduit("gasViscosity", 1e-6, 1e-3, 3e-5, "Pa·s",
            "Viscosity of the magmatic gas");
    public static final Setting CONDUIT_BUBBLE_DIAMETER = conduit("bubbleDiameter", 1e-5, 10, 0.03, "m",
            "Size of a bubble that rises through the melt on its own");
    public static final Setting CONDUIT_COALESCENCE_VISCOSITY = conduit("coalescenceViscosity", 1, 1e12, 1e3, "Pa·s",
            "Melt viscosity above which bubbles no longer merge into slugs");
    public static final Setting CONDUIT_SLUG_LENGTH = conduit("slugLength", 0.1, 1000, 4, "radii",
            "Length of a gas slug in conduit radii");
    public static final Setting CONDUIT_SLUG_EJECTA_RATIO = conduit("slugEjectaRatio", 0, 1e6, 50, "kg/kg",
            "Magma a bursting slug throws out per kilogram of its gas");
    public static final Setting CONDUIT_THERMAL_DIFFUSIVITY = conduit("thermalDiffusivity", 1e-9, 1e-3, 1e-6, "m²/s",
            "Thermal diffusivity of the rising magma, for its freezing in the conduit");
    public static final Setting CONDUIT_CRITICAL_GRAETZ = conduit("criticalGraetz", 0.01, 1e6, 10, "ratio",
            "Graetz number below which rising magma freezes in the conduit");
    public static final Setting CONDUIT_BRITTLE_STRESS = conduit("brittleStress", 1e3, 1e12, 1e8, "Pa",
            "Stress at which melt breaks like glass instead of flowing");
    public static final Setting CONDUIT_DOME_VISCOSITY = conduit("domeViscosity", 1, 1e20, 1e9, "Pa·s",
            "Lava viscosity that weighs the share of a stiff exit lost to dome collapses (a shortcut until dome stability)");

    public static final Setting CLAST_ASH_MEDIAN = clast("ashMedian", 1e-7, 1, 5e-4, "m",
            "Median size of brittle ash fragments before the gas correction");
    public static final Setting CLAST_FLUID_MEDIAN = clast("fluidMedian", 1e-4, 10, 0.05, "m",
            "Median size of fluid spatter");
    public static final Setting CLAST_SIGMA_PHI = clast("sigmaPhi", 0.1, 10, 2, "phi",
            "Spread of the log-normal fragment sizes");
    public static final Setting CLAST_BOMB_SIZE = clast("bombSize", 1e-3, 10, 0.064, "m",
            "Size above which a fragment is a bomb");
    public static final Setting CLAST_DENSITY = clast("density", 100, 4000, 1500, "kg/m³",
            "Density of the fragments");
    public static final Setting CLAST_DRAG = clast("drag", 0.01, 10, 1, "ratio",
            "Drag coefficient of a flying fragment");
    public static final Setting CLAST_HEAT_CAPACITY = clast("heatCapacity", 100, 5000, 1200, "J/kg/K",
            "Specific heat of the fragments");
    public static final Setting CLAST_HEAT_TRANSFER = clast("heatTransfer", 1, 1e5, 700, "W/m²/K",
            "Heat a flying fragment loses per area and kelvin");

    /** Cross-wind entrainment coefficient β (Bursik 2001; a calibration, 0.3 to 1 in the literature). */
    public static final Setting COLUMN_WIND_ENTRAINMENT = column("windEntrainment", 0, 2, 0.5, "ratio",
            "How fast the eruption column draws in air from a cross wind, as a share of the wind");
    /** Shape factor λ of the umbrella cloud's spreading (Suzuki &amp; Koyaguchi 2009; Costa et al. 2013, flagged verify). */
    public static final Setting COLUMN_UMBRELLA_SHAPE = column("umbrellaShape", 0.01, 2, 0.2, "ratio",
            "Shape factor of the umbrella cloud's spreading at its neutral height");

    /*
     * Volcanic lightning (products/Lightning). All of them are fits or estimates, flagged in the thresholds table.
     * The steady flash rate is F = flashes · (ash rate / 1e6 kg/s)^flashExponent a minute, plus the ice flashes of
     * the water the column carries above the −20 °C level (Deierling et al. 2008).
     */
    /** Vent discharges per kg of fragments leaving the vent: Augustine 2006, 10⁴/s at about 1.4e6 kg/s (Thomas et al. 2010). */
    public static final Setting LIGHTNING_VENT_SPARKS = lightning("ventSparks", 0, 1, 7e-3, "1/kg",
            "Small sparks at the vent per kg of fragments the vent throws out");
    /** Plume flashes a minute at a steady 1e6 kg/s of ash: Augustine 2006, about 408 flashes for 3 min at about 1.4e6 kg/s (Thomas et al. 2010). */
    public static final Setting LIGHTNING_FLASHES = lightning("flashes", 0, 1e5, 119, "1/min",
            "Lightning flashes a minute in the plume of a steady eruption of 1e6 kg/s of ash");
    /** How the flash rate grows with the ash rate: through Augustine 2006 and Hunga 2022, 2615 a minute at 5e9 kg/s with its ice flashes (Van Eaton et al. 2023). */
    public static final Setting LIGHTNING_FLASH_EXPONENT = lightning("flashExponent", 0, 2, 0.351, "ratio",
            "Power of the ash rate the flash rate grows with: under 1, large plumes flash less per kg of ash");
    /**
     * Share of the water a column carries into the ice that counts as Deierling et al. 2008's ice-crystal flux estimate:
     * their estimate is 1 to 2 orders below a model's updraft ice flux; the column's water is more than its crystal flux
     * (graupel, vapour left over), so the 2-order end (flagged).
     */
    public static final Setting LIGHTNING_ICE_SHARE = lightning("iceShare", 0, 1, 0.01, "ratio",
            "Share of the water a column carries above the -20 C level that charges the plume as ice crystals");
    /** Ground strikes per flash: Kelud 2014, under 2 strokes a minute at a steady 1e8 kg/s (Hargie et al. 2019); Redoubt's 12 in 40 min of 100-150 flashes a minute is a check (Behnke et al. 2012). */
    public static final Setting LIGHTNING_GROUND = lightning("ground", 0, 1, 3.3e-3, "ratio",
            "Share of the plume's flashes that strike the ground");
    /** How long ash takes to rise into the plume and charge it: Augustine's near-vent lightning began 25–300 s after each onset (Thomas et al. 2010). */
    public static final Setting LIGHTNING_RISE_TIME = lightning("riseTime", 1, 1e5, 87, "s",
            "How long the ash of an explosion takes to rise into the plume and charge it");
    /** How long charged ash stays over the vent: Augustine's plume lightning lasted 11.4 min after its explosion (Thomas et al. 2010). */
    public static final Setting LIGHTNING_CHARGE_LIFE = lightning("chargeLife", 1, 1e5, 228, "s",
            "How long the ash over a vent stays charged enough to flash once the vent stops feeding it");

    /*
     * Ballistic bombs (products/BombField). Flagged in the thresholds table.
     */
    /** Half-angle of the cone clasts leave the vent in, from the vertical: an estimate (no full text read for a measured spread). */
    public static final Setting BOMBS_SPREAD_ANGLE = bombs("spreadAngle", 0, 89, 30, "°",
            "Half-angle from the vertical of the cone bombs are thrown in");
    /** Angle of repose of loose scoria: cinder cones stand at about 30–33° (Wood 1980; flagged verify). */
    public static final Setting BOMBS_REPOSE_ANGLE = bombs("reposeAngle", 10, 60, 33, "°",
            "Steepest slope loose bombs and scoria rest on; steeper, they roll down");
    /** Solid share of a bomb deposit: random loose to close packing of spheres, 0.56–0.64 (Onoda &amp; Liniger 1990; estimate). */
    public static final Setting BOMBS_PACKING = bombs("packing", 0.1, 1, 0.6, "fraction",
            "Share of a bomb deposit's volume the clasts fill; the rest is the gaps between them");
    /**
     * Hit areas of the event tier (decision D6): on, a player's block is 1 m² and a player their real body;
     * off, both at the world's scale (a block's face is the block length squared).
     */
    public static final Setting BOMBS_APPARENT_HIT_AREA = register(Setting.toggle("bombs.apparentHitArea", Scope.WORLD, true,
            "Whether bombs hit a player's block as 1 m² and players at their real size, instead of at the world's scale"));

    /**
     * Constant retarding stress T₀ of a pyroclastic density current's dense layer (products P12). 5 kPa is the value
     * Kelfoun et al. 2009 fitted to Tungurahua 2006 (cited by Kelfoun et al. 2017, read; Kelfoun 2009 and 2011 not
     * read: flagged verify). It cannot be estimated from volume; larger and thicker flows take higher values (Ogburn
     * &amp; Calder 2017, read). The range spans the published values for PDCs: 2.0 kPa, the VolcFlow best fit to
     * Soufri&egrave;re Hills 8 January 2010, to 53.8 kPa, derived from the 30 March 1997 deposit (Ogburn &amp; Calder 2017
     * Table 4, read). Kelfoun et al. 2017 (read) fit Merapi 5 November 2010 with 2.5 kPa and cite 3.5–7.5 kPa for 2006.
     * The value is the fitted one, for a flow of 1600 kg/m³ (their ρd); a flow of other clasts takes it at the same
     * T₀ / ρd ({@code DenseLayer.retardingStress}).
     */
    public static final Setting PDC_RETARDING_STRESS = register(Setting.number("pdc.retardingStress",
            Apply.LIVE, Scope.VOLCANO, 2_000, 54_000, 5_000, "Pa",
            "Stress that holds back the dense base of a pyroclastic density current: higher, it stops sooner and thicker"));

    /** History a Gaia site is run through before players meet it: a boundary condition. */
    public static final Setting GAIA_SITE_AGE = register(Setting.number("gaia.siteAge",
            Apply.LIVE, Scope.WORLD, 0, 1e9, 10_000, "yr",
            "Years of history simulated for a volcano that Gaia creates"));

    // ---- block expression -------------------------------------------------------------------------

    /** One block budget per world and tick, shared by lava, magma, features and alterations. */
    public static final Setting WORLD_BLOCK_WRITES = register(Setting.number("world.blockWrites",
            Apply.LIVE, Scope.WORLD, 0, 1_000_000, 800, "blocks/tick",
            "Most blocks all engines together write to a world per tick"));

    /** Real thickness from which a dike, sill or conduit is drawn as a sheet one block thick. */
    public static final Setting SCALE_SHEET_DISPLAY_THICKNESS = register(Setting.number("scale.sheetDisplayThickness",
            Apply.LIVE, Scope.VOLCANO, 0.001, 10_000, 1, "m",
            "Real thickness from which a dike, sill or conduit is shown as blocks"));

    public static final Setting EFFECTS_BREACH = register(Setting.toggle("effects.breach",
            Scope.WORLD, true, "Whether magma under pressure flows into caves and tunnels that reach it"));

    // ---- geothermal features and effects ---------------------------------------------------------

    /** Real thickness of a sulfur crust that is drawn as one block: a display scale, like the lava's. */
    public static final Setting SCALE_SULFUR_DISPLAY_THICKNESS = register(Setting.number("scale.sulfurDisplayThickness",
            Apply.LIVE, Scope.VOLCANO, 1e-4, 1000, 0.02, "m",
            "Real thickness of a sulfur crust that is shown as one block"));

    public static final Setting EFFECTS_EVAPORATION = register(Setting.toggle("effects.evaporation",
            Scope.WORLD, true, "Whether hot ground boils away water standing on it and refuses water buckets"));

    public static final Setting EFFECTS_BURN = register(Setting.toggle("effects.burn",
            Scope.WORLD, true, "Whether hot ground and fumaroles burn players and mobs"));

    public static final Setting EFFECTS_GAS_DAMAGE = register(Setting.toggle("effects.gasDamage",
            Scope.WORLD, true, "Whether volcanic gas sickens and hurts players and mobs"));

    /** Ash irritates above the WHO's daily PM10 guideline or the hourly mask level and does no damage (decision D30, products P9). */
    public static final Setting EFFECTS_ASH_IRRITATION = register(Setting.toggle("effects.ashIrritation",
            Scope.WORLD, true, "Whether players breathing ash above the WHO's 24-hour PM10 guideline or the 1-hour mask level (100 µg/m³) are irritated (weakness, no damage)"));

    /** Radiant heat burns players and mobs (products P29). A gameplay switch under P27. */
    public static final Setting EFFECTS_RADIANT_HARM = register(Setting.toggle("effects.radiantHarm",
            Scope.WORLD, true, "Whether heat radiated by lava, fountains and hot deposits burns players and mobs"));

    /** Radiant heat sets wood and plants alight (products P29). A gameplay switch under P27. */
    public static final Setting EFFECTS_RADIANT_IGNITION = register(Setting.toggle("effects.radiantIgnition",
            Scope.WORLD, true, "Whether heat radiated by lava, fountains and hot deposits sets wood and plants alight"));

    /**
     * How tall and thick a tree is when a density current asks whether it falls (decision D8, products P13b): its
     * species' real size, or its trunk in blocks at 1 m or at the world's scale. The order of the names is
     * {@code TreeFall.Mode}'s.
     */
    public static final Setting EFFECTS_TREE_SIZE = register(Setting.choice("effects.treeSize", Apply.LIVE, Scope.WORLD,
            List.of("real", "apparent", "world"), "real",
            "Size of a tree a pyroclastic density current pushes on: real (its species' size), apparent (its trunk at 1 m a block) or world (at the world's scale)"));

    /**
     * Density currents harm players and mobs (products P13c): the heat and the ash of a passage as doses, the push of its
     * flow ({@code products.pdc.PdcHarm}). A gameplay switch: it never touches the physics.
     */
    public static final Setting EFFECTS_PDC_HARM = register(Setting.toggle("effects.pdcHarm",
            Scope.WORLD, true, "Whether pyroclastic density currents burn, choke and push players and mobs"));

    /**
     * Air blasts of explosions harm players and mobs (products P17d): their overpressure and the push of their wind
     * ({@code products.BlastHarm}). A gameplay switch: it never touches the physics.
     */
    public static final Setting EFFECTS_BLAST_HARM = register(Setting.toggle("effects.blastHarm",
            Scope.WORLD, true, "Whether the air blasts of volcanic explosions hurt and throw players and mobs"));

    /** Air blasts of explosions break glass, doors and masonry players placed (products P17d). A gameplay switch. */
    public static final Setting EFFECTS_BLAST_GLASS = register(Setting.toggle("effects.blastGlass",
            Scope.WORLD, true, "Whether the air blasts of volcanic explosions break windows, doors and masonry players placed"));

    /** The ash-fog biomes (products P9): a display of the ash in the air, sent by packet only. */
    public static final Setting ASH_FOG = register(Setting.toggle("ash.fog",
            Scope.WORLD, true, "Whether players see the ash in the air as grey fog: ash-fog biomes sent by packet, never written into the world"));

    /** Decision D31: biomes of other datapacks and mods have no tinted variant of their own. */
    public static final Setting ASH_FOG_FOREIGN_BIOMES = register(Setting.toggle("ash.fogForeignBiomes",
            Scope.WORLD, true, "Whether biomes without an ash-fog variant of their own (from other datapacks and mods) are painted with the plain grey one"));

    public static final Setting EFFECTS_LIGHTNING_STRIKES = register(Setting.toggle("effects.lightningStrikes",
            Scope.WORLD, true, "Whether volcanic lightning strikes the ground for real: fires, lightning rods, charged creepers"));

    public static final Setting EFFECTS_SPAWN_SUPPRESSION = register(Setting.toggle("effects.spawnSuppression",
            Scope.WORLD, true, "Whether mobs stay away from hot or gassy ground when they spawn"));

    /** Gameplay value: no single physical dose weathers a block of copper. */
    public static final Setting EFFECTS_COPPER_DOSE = register(Setting.number("effects.copperDose",
            Apply.LIVE, Scope.WORLD, 1, 1e12, 3.6e5, "ppm·s",
            "Acid gas dose that weathers copper by one stage (100 ppm for an hour)"));

    /** Gameplay value: the heat a furnace gives an item in its 10 seconds. */
    public static final Setting EFFECTS_COOK_DOSE = register(Setting.number("effects.cookDose",
            Apply.LIVE, Scope.WORLD, 1, 1e9, 3000, "K·s",
            "Heat dose above 70 °C that cooks food dropped on hot ground"));

    /** Presentation: from where rock is warm enough to show and hear it. */
    public static final Setting EFFECTS_WARM_ROCK = register(Setting.number("effects.warmRock",
            Apply.LIVE, Scope.WORLD, 0, 2000, 60, "°C",
            "Rock temperature from which a player near it sees heat shimmer and hears a rumble"));

    /** Presentation: how far through rock a player notices magma. */
    public static final Setting EFFECTS_MAGMA_CUE_RANGE = register(Setting.number("effects.magmaCueRange",
            Apply.LIVE, Scope.WORLD, 0, 64, 12, "blocks",
            "Distance through rock at which a player hears and sees that magma is near"));

    public static final Setting INSPECT_UPDATE_TICKS = register(Setting.number("inspect.updateTicks",
            Apply.LIVE, Scope.GLOBAL, 1, 1200, 5, "ticks",
            "Ticks between two updates of the inspect display"));

    public static final Setting VISUAL_BYTES_PER_TICK = register(Setting.number("visual.bytesPerTick",
            Apply.LIVE, Scope.GLOBAL, 256, 1 << 20, 4096, "bytes",
            "Bytes of visual and inspect data, or of display entities for a player without the mod, a player is sent per tick at most, on average"));

    // ---- virtual displays ------------------------------------------------------------------------

    /**
     * Ticks between two keyframes of a moving display in full detail. A display moves in straight
     * chords between keyframes; on a ballistic path the chord misses the arc by g′·T²/8 at most, g′ the
     * gravity the display shows: about half a block at 4 ticks for a bomb at the default scale and time
     * scale (community-frameworks, "Flight animation").
     */
    public static final Setting DISPLAY_KEYFRAME_TICKS = register(Setting.number("display.keyframeTicks",
            Apply.LIVE, Scope.GLOBAL, 1, 59, 4, "ticks",
            "Ticks between two keyframes of a moving display shown in full detail"));

    /**
     * Within this distance a display is shown in full detail, whether the player looks at it or not
     * (a presentation choice, flagged: a one-block display there still spans about 1/32 rad, 1.8°).
     */
    public static final Setting DISPLAY_NEAR_BLOCKS = register(Setting.number("display.nearBlocks",
            Apply.LIVE, Scope.GLOBAL, 1, 1024, 32, "blocks",
            "Distance within which every display is shown in full detail"));

    /**
     * Display time dilation of bomb flights (decision D4): screen seconds per physical second of flight.
     * At the default world clock (3.6 s a tick) a 10 s flight lasts 0.14 s on screen; 0.1 shows it in
     * 1 s, and Strombolian to Vulcanian flights of 5 to 30 s in 0.5 to 3 s. A presentation setting: the
     * physics stays on the world clock. Never faster than the world clock; 0 shows the world clock.
     */
    public static final Setting DISPLAY_BOMB_TIME_SCALE = register(Setting.number("display.bombTimeScale",
            Apply.LIVE, Scope.GLOBAL, 0, 20, 0.1, "s/s",
            "Screen seconds a bomb's flight is drawn over per physical second of it (0: the world clock)"));

    /** Most bombs drawn per vent and tick: a presentation setting (the plan's "a few"), flagged. */
    public static final Setting DISPLAY_BOMBS_PER_TICK = register(Setting.number("display.bombsPerTick",
            Apply.LIVE, Scope.GLOBAL, 0, 64, 3, "bombs",
            "Most bombs a vent is drawn throwing per tick; past it, a representative few (0: none drawn)"));

    public static final Setting DISPLAY_BOMB_TRUE_SIZE = register(Setting.toggle("display.bombTrueSize",
            Scope.GLOBAL, false, "Whether bombs are drawn at the world's scale instead of one block per metre, like players"));

    public static final Setting DISPLAY_BOMB_LANDING_WAIT = register(Setting.toggle("display.bombLandingWait",
            Scope.GLOBAL, true, "Whether the deposit block where a drawn bomb lands waits until it is seen landing"));

    /**
     * Most display entities one lava fountain is drawn with for players without the mod (P10d): a
     * fissure's segments are merged, neighbours along the strike, into at most this many pieces. A
     * presentation setting, flagged: each piece is one block display. 0 draws none.
     */
    public static final Setting DISPLAY_FOUNTAIN_PIECES = register(Setting.number("display.fountainPieces",
            Apply.LIVE, Scope.GLOBAL, 0, 64, 16, "displays",
            "Most display entities a lava fountain is drawn with; a fissure's segments are merged to fit (0: none drawn)"));

    /**
     * Most puffs standing for the surges of density currents at once, for players without the mod (products P13d): one
     * grey block display per {@code PdcDisplay.STRIDE}² cells of a surge, from the cell's arrival to the end of its
     * passage, as high as the surge. A presentation setting, flagged. 0 draws none.
     */
    public static final Setting DISPLAY_PDC_PUFFS = register(Setting.number("display.pdcPuffs",
            Apply.LIVE, Scope.GLOBAL, 0, 1024, 128, "displays",
            "Most display entities the surges of density currents are drawn with at once (0: none drawn)"));

    /**
     * Most block displays a world's lahars are drawn with at once (products plan P26f): one mud block display per cell a flow
     * passes, from its arrival to the last time it was 10 cm thick there, as high as its peak thickness. A presentation
     * setting, flagged. 0 draws none.
     */
    public static final Setting DISPLAY_LAHAR_CELLS = register(Setting.number("display.laharCells",
            Apply.LIVE, Scope.GLOBAL, 0, 4096, 512, "displays",
            "Most display entities the lahars are drawn with at once (0: none drawn)"));

    /**
     * Display time dilation of density currents (decision D4): screen seconds per physical second of a current, as
     * {@code display.bombTimeScale}. Only the drawing is slowed: the deposits, the alterations and the harm stay on the
     * world clock. Never faster than the world clock; 0 (the default) shows the world clock.
     */
    public static final Setting DISPLAY_PDC_TIME_SCALE = register(Setting.number("display.pdcTimeScale",
            Apply.LIVE, Scope.GLOBAL, 0, 20, 0, "s/s",
            "Screen seconds a density current is drawn over per physical second of it (0: the world clock)"));

    /**
     * Whether players can stand on pumice rafts (products P15d): the host keeps an invisible solid entity (a shulker without
     * AI, not saved) in the blocks under a player over a raft, so that every client and the server see ground there.
     */
    public static final Setting DISPLAY_RAFT_FOOTING = register(Setting.toggle("display.raftFooting",
            Scope.GLOBAL, true, "Whether players can stand on pumice rafts: invisible solid entities under them where a raft floats"));

    /**
     * Whether a drained lava tube whose void is lower than a block is drawn as a one-block passage (products P18c,
     * decision D9). A presentation setting: the deposit ledger keeps the void in metres either way. A void of a block
     * or more is drawn at true scale whatever this says.
     */
    public static final Setting DISPLAY_TUBE_PASSAGES = register(Setting.toggle("display.tubePassages",
            Scope.VOLCANO, true, "Whether a drained lava tube lower than a block is drawn as a one-block passage"));

    /**
     * The least void a drained tube needs to be drawn as a passage under {@code display.tubePassages} (m, D9). A
     * presentation threshold, flagged: at 1 m most Hawaiian tubes (1-4 m tall, Keszthelyi 1994 Table 5-1) are drawn.
     */
    public static final Setting DISPLAY_TUBE_PASSAGE_MIN = register(Setting.number("display.tubePassageMin",
            Apply.LIVE, Scope.VOLCANO, 0, 1000, 1, "m",
            "Least height of a drained lava tube's void that is drawn as a one-block passage"));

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

    private static Setting conduit(String name, double min, double max, double builtIn, String unit, String description) {
        return register(Setting.number("conduit." + name, Apply.LIVE, Scope.VOLCANO, min, max, builtIn, unit, description));
    }

    private static Setting column(String name, double min, double max, double builtIn, String unit, String description) {
        return register(Setting.number("column." + name, Apply.LIVE, Scope.VOLCANO, min, max, builtIn, unit, description));
    }

    private static Setting lightning(String name, double min, double max, double builtIn, String unit, String description) {
        return register(Setting.number("lightning." + name, Apply.LIVE, Scope.VOLCANO, min, max, builtIn, unit, description));
    }

    private static Setting bombs(String name, double min, double max, double builtIn, String unit, String description) {
        return register(Setting.number("bombs." + name, Apply.LIVE, Scope.VOLCANO, min, max, builtIn, unit, description));
    }

    private static Setting clast(String name, double min, double max, double builtIn, String unit, String description) {
        return register(Setting.number("clast." + name, Apply.LIVE, Scope.VOLCANO, min, max, builtIn, unit, description));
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

    /** Blocks from the datum down to the lava level (or, unobserved, the world's bottom); NaN where the world has neither or too few. */
    private static double undergroundBlocks(WorldProfile world, SettingsLayer at) {
        double datum = at.getOrNaN(SCALE_DATUM_Y);
        int lava = world.lavaLevelY();
        if (lava == WorldProfile.UNKNOWN) {
            if (!world.verticallyBounded()) return Double.NaN;
            lava = world.minY();
        }
        double blocks = datum - lava;
        return blocks >= MIN_UNDERGROUND_BLOCKS ? blocks : Double.NaN; // also NaN when the datum is unresolved
    }

    /** The melt-source depth someone set at this layer or above it, or NaN: only an explicit depth derives the scale. */
    private static double explicitDepth(SettingsLayer at) {
        for (SettingsLayer l = at; l != null; l = l.parent()) if (l.overrides(SCALE_MELT_SOURCE_DEPTH)) return l.getOrNaN(SCALE_MELT_SOURCE_DEPTH);
        return Double.NaN;
    }

    /**
     * The underground scale is primary: 40 m per block of depth in every world, and the depth of the
     * melt source is then what the world has. Only where someone set {@code scale.meltSourceDepth} is
     * the scale derived from it (depth over the blocks from the datum to the lava level). A world
     * whose underground is thinner than {@link #MIN_UNDERGROUND_BLOCKS}, or that has neither a bottom
     * nor an observed lava level, has no default: a few blocks say nothing about kilometres.
     */
    private static double deriveUnderground(WorldProfile world, SettingsLayer at) {
        double blocks = undergroundBlocks(world, at);
        if (blocks != blocks) return Double.NaN;
        double depth = explicitDepth(at);
        if (depth != depth) return DEFAULT_UNDERGROUND;
        double value = depth / blocks;
        return SCALE_UNDERGROUND.check(value) == null ? value : Double.NaN;
    }

    /** What the world has: the underground scale times the blocks from the datum to the lava level. */
    private static double deriveMeltSourceDepth(WorldProfile world, SettingsLayer at) {
        double blocks = undergroundBlocks(world, at), scale = at.getOrNaN(SCALE_UNDERGROUND);
        double value = scale * blocks;
        return value == value && SCALE_MELT_SOURCE_DEPTH.check(value) == null ? value : Double.NaN;
    }

    /**
     * Why a setting has no value at a layer, for the message that asks for an explicit one; null when
     * there is nothing more to say than that.
     */
    static String whyUnresolved(Setting s, SettingsLayer at) {
        if (s != SCALE_UNDERGROUND) return null;
        WorldProfile world = at.profile();
        double datum = at.getOrNaN(SCALE_DATUM_Y), depth = explicitDepth(at);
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
