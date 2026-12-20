package me.alex4386.typhon.core.inspect;

import me.alex4386.typhon.core.field.FieldSample;
import me.alex4386.typhon.core.geo.FeatureKind;
import me.alex4386.typhon.core.platform.BlockKind;

/**
 * Everything the inspect tool shows of one block: what the fields say ({@link #f}, filled by
 * {@code Fields.sample}) and what the plumbing says of the volcano whose ground it is. Mutable and
 * reused. The same values travel to a client with the mod as {@link #slots}, by fixed slot id.
 */
public final class InspectSample {
    public final FieldSample f = new FieldSample();
    /** The volcano whose domain or site the point belongs to (uid 0 and "" if none). */
    public long volcanoUid;
    public String volcano = "";
    /** The reservoir the point is in, else the one the volcano's vent draws on, else the shallowest (0: none). */
    public int reservoirId;
    /** Overpressure of that reservoir and the overpressure that ruptures its wall (Pa); NaN without one. */
    public double chamberOverpressurePa = Double.NaN, chamberFailurePa = Double.NaN;
    /** Temperature and crystal fraction of the reservoir's magma; NaN without one. */
    public double chamberC = Double.NaN, chamberCrystals = Double.NaN;
    /** The crystal fraction at which the volcano's magma locks up; NaN without a volcano. */
    public double lockUp = Double.NaN;
    /** {@code EruptionDriver.Alert} ordinal of the volcano, −1 without one. */
    public int alert = -1;
    /**
     * The rock of the volcano's stress field at the point: load over strength (1 at failure), the
     * plane it would break or broke on (rad), the slip and opening it had (m), how often it failed;
     * NaN (damage 0) in the air, in magma or without a volcano.
     */
    public double stressRatio = Double.NaN, stressStrikeRad = Double.NaN, stressDipRad = Double.NaN, stressSlipM = Double.NaN,
            stressOpeningM = Double.NaN;
    public int stressDamage;
    /** {@link #FORECAST_NONE} and the other forecast states, and the window it gives from now (s); NaN without one. */
    public int forecast;
    public double forecastLowS = Double.NaN, forecastHighS = Double.NaN;
    /** How far the forecast's density currents run from the vent (m, the ends of its range); NaN where no collapse is forecast. */
    public double forecastPdcLowM = Double.NaN, forecastPdcHighM = Double.NaN;
    /**
     * The molten pile over the vent whose lava is at the point ({@code LavaField.Pile}, products P16e): the lava's
     * thickness at the vent (m), how far the pile reaches from it (m) and its volume (m³). NaN where the point has no
     * lava of a vent.
     */
    public double pileHeightM = Double.NaN, pileRadiusM = Double.NaN, pileVolumeM3 = Double.NaN;
    /**
     * The lava tube at the column (products P18c), molten or drained: the height of its void (m) and the thickness of the
     * roof over it (m). NaN where there is none.
     */
    public double tubeVoidM = Double.NaN, tubeRoofM = Double.NaN;
    /**
     * The caldera whose ring holds the column (products P21.3): the drop of its block (m), the drop booked at the column
     * (m), and the sectors of its ring linked and in all. NaN and 0 where the column is on no caldera's floor.
     */
    public double calderaDropM = Double.NaN, calderaFloorM = Double.NaN;
    public int calderaLinked, calderaSectors;
    /**
     * The last lahar over the column (products P26f): its peak thickness (m) and speed (m/s), its sediment concentration by
     * volume at its peak pressure, and 1 while it passes, 0 once it has passed. NaN where none passed.
     */
    public double laharDepthM = Double.NaN, laharSpeed = Double.NaN, laharCv = Double.NaN, laharFlowing = Double.NaN;
    /**
     * The snow and ice of the column (products P26f): its thickness from the floor down (m), Shreve's head at its bed (m
     * above the datum: the bed plus the snow and ice as a depth of water); of the vault nearest it, its water (m³), the
     * effective pressure at its seal (Pa) and its flood's discharge (m³/s). NaN where not known or no vault is near.
     */
    public double iceM = Double.NaN, iceHeadM = Double.NaN, vaultWaterM3 = Double.NaN, sealPa = Double.NaN, floodM3PerS = Double.NaN;
    /**
     * The flank's stability at the column (products P22e): the lowest factor of safety of the trial surfaces through it
     * and the volume of the mass above that surface (m³). NaN where no flank search covers the column.
     */
    public double flankF = Double.NaN, flankVolumeM3 = Double.NaN;
    /** Forecast states on the wire. */
    public static final int FORECAST_NONE = 0, FORECAST_NEXT = 1, FORECAST_ERUPTING = 2, FORECAST_NO_SUPPLY = 3, FORECAST_FALLING = 4,
            FORECAST_LOCKED = 5, FORECAST_HELD = 6, FORECAST_BEYOND = 7, FORECAST_SPRINTING = 8, FORECAST_COMPUTING = 9;
    /**
     * The air at the point ({@code atmos.Atmosphere}): wind speed (m/s) and where it comes from (rad,
     * clockwise from north), the wind at the tropopause and its height above the datum (m), the
     * point's height above the datum (m), temperature (°C), pressure (Pa), relative humidity, rain
     * (m/s) and thunder (1 or 0). NaN where the world has no scale.
     */
    public double windMPerS = Double.NaN, windFromRad = Double.NaN, jetMPerS = Double.NaN, tropopauseM = Double.NaN, heightM = Double.NaN,
            airC = Double.NaN, airPa = Double.NaN, humidity = Double.NaN, rainMPerS = Double.NaN, thunder = Double.NaN;
    /**
     * Fallen tephra at the column (products P7): its thickness on the ground (m), its dry load (Pa), the share that
     * fell wet, its soluble fluoride (kg/m²), the load on a roof there (Pa, tephra and rain; NaN without one), and the
     * ash in the air near the ground (kg/m³). NaN where nothing is known.
     */
    public double ashM = Double.NaN, ashLoadPa = Double.NaN, ashWetShare = Double.NaN, ashFluorideKgPerM2 = Double.NaN, roofLoadPa = Double.NaN,
            airborneAshKgPerM3 = Double.NaN;
    /**
     * The plants of the column (vegetation succession, products P25): the stage shown and the one the model gives now
     * (−1 bare, 0 moss, 1 herbs, 2 shrubs, 3 trees; NaN where nothing was killed), the cover of each life form (0..1),
     * the effective age (years), the distance to surviving vascular plants (m, +∞ for none near), how far the growing
     * season is above the tree line's (K), and what holds the stage ({@code SuccessionWorld.Hold} ordinal).
     */
    public double plantShown = Double.NaN, plantComputed = Double.NaN, plantCryptogam = Double.NaN, plantHerb = Double.NaN, plantShrub = Double.NaN,
            plantTree = Double.NaN, plantAgeYears = Double.NaN, plantSourceM = Double.NaN, plantTreelineK = Double.NaN;
    public int plantHold;
    /**
     * The punishing layer at the volcano (products P27b), shown only where {@code punishing.enabled} and {@code punishing.disclose}
     * are on: k of the bomb tilt ({@code punishing.bombs.playerOdds}) and how far the bombs its vents throw now land (m, 0 for none).
     * NaN where nothing is disclosed.
     */
    public double punishingOdds = Double.NaN, bombReachM = Double.NaN;
    /** Blocks the sample lies below the looked-at block, and the same in metres. */
    public int probeDepth;
    public double probeM;

    // fixed slot ids of the wire: new slots go at the end
    public static final int TEMPERATURE = 0, PEAK = 1, CLIMATE = 2, BACKGROUND = 3, CO2 = 4, SO2 = 5, H2S = 6, SULFUR = 7, TABLE = 8,
            SATURATION = 9, STEAM = 10, BOILING = 11, LAVA_THICKNESS = 12, LAVA_TEMPERATURE = 13, LAVA_CRUST = 14, MAGMA = 15,
            CRYSTALS = 16, SILICA = 17, OVERPRESSURE = 18, FAILURE = 19, CHAMBER_C = 20, CHAMBER_CRYSTALS = 21, LOCK_UP = 22,
            ALERT = 23, FEATURE = 24, EAST = 25, NORTH = 26, UP = 27, PROBE_M = 28, MAGMA_FLAGS = 29, STRESS = 30, STRIKE = 31, DIP = 32,
            SLIP = 33, OPENING = 34, DAMAGE = 35, FORECAST = 36, FORECAST_LOW = 37, FORECAST_HIGH = 38, WIND = 39, WIND_FROM = 40,
            JET = 41, TROPOPAUSE = 42, HEIGHT = 43, AIR_C = 44, AIR_PA = 45, HUMIDITY = 46, RAIN = 47, THUNDER = 48, ASH = 49,
            ASH_LOAD = 50, ASH_WET = 51, ASH_FLUORIDE = 52, ROOF_LOAD = 53, AIRBORNE_ASH = 54, FORECAST_PDC_LOW = 55,
            FORECAST_PDC_HIGH = 56, WRITTEN_UP = 57, WRITTEN_EAST = 58, WRITTEN_NORTH = 59, OWED_UP = 60, STEP_UP = 61, STEP_SIDE = 62,
            CRACK_DEPTH = 63, RIDGE = 64, PLANT_SHOWN = 65, PLANT_COMPUTED = 66, PLANT_CRYPTOGAM = 67, PLANT_HERB = 68, PLANT_SHRUB = 69,
            PLANT_TREE = 70, PLANT_AGE = 71, PLANT_SOURCE = 72, PLANT_TREELINE = 73, PLANT_HOLD = 74, PUNISHING_ODDS = 75, BOMB_REACH = 76,
            PILE_HEIGHT = 77, PILE_RADIUS = 78, PILE_VOLUME = 79, TUBE_VOID = 80, TUBE_ROOF = 81,
            CALDERA_DROP = 82, CALDERA_FLOOR = 83, CALDERA_LINKED = 84, CALDERA_SECTORS = 85,
            LAHAR_DEPTH = 86, LAHAR_SPEED = 87, LAHAR_CV = 88, LAHAR_FLOWING = 89, ICE_M = 90, ICE_HEAD = 91, VAULT_WATER = 92, SEAL_PA = 93,
            FLOOD = 94, FLANK_F = 95, FLANK_VOLUME = 96,
            SLOTS = 97;

    /** Names of the slots, by id: the keys of the inspect object in a reply's data. */
    public static final String[] SLOT_NAMES = {"temperatureC", "peakC", "climateC", "backgroundC", "co2Ppm", "so2Ppm", "h2sPpm", "sulfurKgPerM2",
            "tableDepthM", "saturation", "steamKgPerM2S", "boilingC", "lavaThicknessM", "lavaTemperatureC", "lavaCrustM", "magmaFraction",
            "crystalFraction", "silicaWt", "chamberOverpressurePa", "chamberFailurePa", "chamberC", "chamberCrystals", "lockUp", "alert",
            "feature", "eastM", "northM", "upM", "probeM", "magmaFlags", "stressRatio", "stressStrikeRad", "stressDipRad", "stressSlipM", "stressOpeningM",
            "stressDamage", "forecast", "forecastLowS", "forecastHighS", "windMPerS", "windFromRad", "jetMPerS", "tropopauseM", "heightM", "airC",
            "airPa", "humidity", "rainMPerS", "thunder", "ashM", "ashLoadPa", "ashWetShare", "ashFluorideKgPerM2", "roofLoadPa", "airborneAshKgPerM3",
            "forecastPdcLowM", "forecastPdcHighM", "writtenUp", "writtenEast", "writtenNorth", "owedUp", "stepUpM", "stepSideM", "crackDepth",
            "ridge", "plantShown", "plantComputed", "plantCryptogam", "plantHerb", "plantShrub", "plantTree", "plantAgeYears", "plantSourceM",
            "plantTreelineK", "plantHold", "punishingOdds", "bombReachM",
            "pileHeightM", "pileRadiusM", "pileVolumeM3", "tubeVoidM", "tubeRoofM",
            "calderaDropM", "calderaFloorM", "calderaLinked", "calderaSectors",
            "laharDepthM", "laharSpeed", "laharCv", "laharFlowing", "iceM", "iceHeadM", "vaultWaterM3", "sealPa", "floodM3PerS",
            "flankF", "flankVolumeM3"};

    /** The values by slot id. */
    public float[] slots() {
        float[] v = new float[SLOTS];
        v[TEMPERATURE] = (float) f.temperatureC;
        v[PEAK] = (float) f.peakC;
        v[CLIMATE] = (float) f.climateC;
        v[BACKGROUND] = (float) f.backgroundC;
        v[CO2] = (float) f.co2Ppm;
        v[SO2] = (float) f.so2Ppm;
        v[H2S] = (float) f.h2sPpm;
        v[SULFUR] = (float) f.sulfurKgPerM2;
        v[TABLE] = (float) f.tableDepthM;
        v[SATURATION] = (float) f.saturation;
        v[STEAM] = (float) f.steamFluxKgPerM2S;
        v[BOILING] = (float) f.boilingC;
        v[LAVA_THICKNESS] = (float) f.lavaThicknessM;
        v[LAVA_TEMPERATURE] = (float) f.lavaTemperatureC;
        v[LAVA_CRUST] = (float) f.lavaCrustM;
        v[MAGMA] = (float) f.magmaFraction;
        v[CRYSTALS] = (float) f.crystalFraction;
        v[SILICA] = (float) f.silicaWt;
        v[OVERPRESSURE] = (float) chamberOverpressurePa;
        v[FAILURE] = (float) chamberFailurePa;
        v[CHAMBER_C] = (float) chamberC;
        v[CHAMBER_CRYSTALS] = (float) chamberCrystals;
        v[LOCK_UP] = (float) lockUp;
        v[ALERT] = alert;
        v[FEATURE] = f.feature == null ? 0 : f.feature.ordinal();
        v[EAST] = (float) f.eastM;
        v[NORTH] = (float) f.northM;
        v[UP] = (float) f.upM;
        v[PROBE_M] = (float) probeM;
        v[MAGMA_FLAGS] = f.magmaFlags;
        v[STRESS] = (float) stressRatio;
        v[STRIKE] = (float) stressStrikeRad;
        v[DIP] = (float) stressDipRad;
        v[SLIP] = (float) stressSlipM;
        v[OPENING] = (float) stressOpeningM;
        v[DAMAGE] = stressDamage;
        v[FORECAST] = forecast;
        v[FORECAST_LOW] = (float) forecastLowS;
        v[FORECAST_HIGH] = (float) forecastHighS;
        v[WIND] = (float) windMPerS;
        v[WIND_FROM] = (float) windFromRad;
        v[JET] = (float) jetMPerS;
        v[TROPOPAUSE] = (float) tropopauseM;
        v[HEIGHT] = (float) heightM;
        v[AIR_C] = (float) airC;
        v[AIR_PA] = (float) airPa;
        v[HUMIDITY] = (float) humidity;
        v[RAIN] = (float) rainMPerS;
        v[THUNDER] = (float) thunder;
        v[ASH] = (float) ashM;
        v[ASH_LOAD] = (float) ashLoadPa;
        v[ASH_WET] = (float) ashWetShare;
        v[ASH_FLUORIDE] = (float) ashFluorideKgPerM2;
        v[ROOF_LOAD] = (float) roofLoadPa;
        v[AIRBORNE_ASH] = (float) airborneAshKgPerM3;
        v[FORECAST_PDC_LOW] = (float) forecastPdcLowM;
        v[FORECAST_PDC_HIGH] = (float) forecastPdcHighM;
        v[WRITTEN_UP] = f.writtenUp;
        v[WRITTEN_EAST] = f.writtenEast;
        v[WRITTEN_NORTH] = f.writtenNorth;
        v[OWED_UP] = f.owedUp;
        v[STEP_UP] = (float) f.stepUpM;
        v[STEP_SIDE] = (float) f.stepSideM;
        v[CRACK_DEPTH] = f.crackDepth;
        v[RIDGE] = f.ridge;
        v[PLANT_SHOWN] = (float) plantShown;
        v[PLANT_COMPUTED] = (float) plantComputed;
        v[PLANT_CRYPTOGAM] = (float) plantCryptogam;
        v[PLANT_HERB] = (float) plantHerb;
        v[PLANT_SHRUB] = (float) plantShrub;
        v[PLANT_TREE] = (float) plantTree;
        v[PLANT_AGE] = (float) plantAgeYears;
        v[PLANT_SOURCE] = (float) plantSourceM;
        v[PLANT_TREELINE] = (float) plantTreelineK;
        v[PLANT_HOLD] = plantHold;
        v[PUNISHING_ODDS] = (float) punishingOdds;
        v[BOMB_REACH] = (float) bombReachM;
        v[PILE_HEIGHT] = (float) pileHeightM;
        v[PILE_RADIUS] = (float) pileRadiusM;
        v[PILE_VOLUME] = (float) pileVolumeM3;
        v[TUBE_VOID] = (float) tubeVoidM;
        v[TUBE_ROOF] = (float) tubeRoofM;
        v[CALDERA_DROP] = (float) calderaDropM;
        v[CALDERA_FLOOR] = (float) calderaFloorM;
        v[CALDERA_LINKED] = calderaLinked;
        v[CALDERA_SECTORS] = calderaSectors;
        v[LAHAR_DEPTH] = (float) laharDepthM;
        v[LAHAR_SPEED] = (float) laharSpeed;
        v[LAHAR_CV] = (float) laharCv;
        v[LAHAR_FLOWING] = (float) laharFlowing;
        v[ICE_M] = (float) iceM;
        v[ICE_HEAD] = (float) iceHeadM;
        v[VAULT_WATER] = (float) vaultWaterM3;
        v[SEAL_PA] = (float) sealPa;
        v[FLOOD] = (float) floodM3PerS;
        v[FLANK_F] = (float) flankF;
        v[FLANK_VOLUME] = (float) flankVolumeM3;
        return v;
    }

    /** Takes the values of a message (a client): slots it does not know stay as they were, missing ones NaN. */
    public InspectSample slots(float[] v, int x, int y, int z, int kind, int probeDepth, String volcano, int reservoirId) {
        f.x = x;
        f.y = y;
        f.z = z;
        f.material = kind >= 0 && kind < BlockKind.values().length ? BlockKind.values()[kind] : null;
        f.temperatureC = at(v, TEMPERATURE);
        f.peakC = at(v, PEAK);
        f.climateC = at(v, CLIMATE);
        f.backgroundC = at(v, BACKGROUND);
        f.co2Ppm = at(v, CO2);
        f.so2Ppm = at(v, SO2);
        f.h2sPpm = at(v, H2S);
        f.sulfurKgPerM2 = at(v, SULFUR);
        f.tableDepthM = at(v, TABLE);
        f.saturation = at(v, SATURATION);
        f.steamFluxKgPerM2S = at(v, STEAM);
        f.boilingC = at(v, BOILING);
        f.lavaThicknessM = at(v, LAVA_THICKNESS);
        f.lavaTemperatureC = at(v, LAVA_TEMPERATURE);
        f.lavaCrustM = at(v, LAVA_CRUST);
        f.magmaFraction = at(v, MAGMA);
        f.crystalFraction = at(v, CRYSTALS);
        f.silicaWt = at(v, SILICA);
        chamberOverpressurePa = at(v, OVERPRESSURE);
        chamberFailurePa = at(v, FAILURE);
        chamberC = at(v, CHAMBER_C);
        chamberCrystals = at(v, CHAMBER_CRYSTALS);
        lockUp = at(v, LOCK_UP);
        double a = at(v, ALERT);
        alert = a == a ? (int) a : -1;
        double feature = at(v, FEATURE);
        f.feature = feature >= 0 && feature < FeatureKind.values().length ? FeatureKind.of((int) feature) : FeatureKind.NONE;
        f.eastM = at(v, EAST);
        f.northM = at(v, NORTH);
        f.upM = at(v, UP);
        probeM = at(v, PROBE_M);
        double flags = at(v, MAGMA_FLAGS);
        f.magmaFlags = flags == flags ? (int) flags : 0;
        stressRatio = at(v, STRESS);
        stressStrikeRad = at(v, STRIKE);
        stressDipRad = at(v, DIP);
        stressSlipM = at(v, SLIP);
        stressOpeningM = at(v, OPENING);
        double damage = at(v, DAMAGE);
        stressDamage = damage == damage ? (int) damage : 0;
        double state = at(v, FORECAST);
        forecast = state == state ? (int) state : FORECAST_NONE;
        forecastLowS = at(v, FORECAST_LOW);
        forecastHighS = at(v, FORECAST_HIGH);
        windMPerS = at(v, WIND);
        windFromRad = at(v, WIND_FROM);
        jetMPerS = at(v, JET);
        tropopauseM = at(v, TROPOPAUSE);
        heightM = at(v, HEIGHT);
        airC = at(v, AIR_C);
        airPa = at(v, AIR_PA);
        humidity = at(v, HUMIDITY);
        rainMPerS = at(v, RAIN);
        thunder = at(v, THUNDER);
        ashM = at(v, ASH);
        ashLoadPa = at(v, ASH_LOAD);
        ashWetShare = at(v, ASH_WET);
        ashFluorideKgPerM2 = at(v, ASH_FLUORIDE);
        roofLoadPa = at(v, ROOF_LOAD);
        airborneAshKgPerM3 = at(v, AIRBORNE_ASH);
        forecastPdcLowM = at(v, FORECAST_PDC_LOW);
        forecastPdcHighM = at(v, FORECAST_PDC_HIGH);
        f.writtenUp = whole(v, WRITTEN_UP);
        f.writtenEast = whole(v, WRITTEN_EAST);
        f.writtenNorth = whole(v, WRITTEN_NORTH);
        f.owedUp = whole(v, OWED_UP);
        f.stepUpM = at(v, STEP_UP);
        f.stepSideM = at(v, STEP_SIDE);
        f.crackDepth = whole(v, CRACK_DEPTH);
        f.ridge = whole(v, RIDGE);
        plantShown = at(v, PLANT_SHOWN);
        plantComputed = at(v, PLANT_COMPUTED);
        plantCryptogam = at(v, PLANT_CRYPTOGAM);
        plantHerb = at(v, PLANT_HERB);
        plantShrub = at(v, PLANT_SHRUB);
        plantTree = at(v, PLANT_TREE);
        plantAgeYears = at(v, PLANT_AGE);
        plantSourceM = at(v, PLANT_SOURCE);
        plantTreelineK = at(v, PLANT_TREELINE);
        plantHold = whole(v, PLANT_HOLD);
        punishingOdds = at(v, PUNISHING_ODDS);
        bombReachM = at(v, BOMB_REACH);
        pileHeightM = at(v, PILE_HEIGHT);
        pileRadiusM = at(v, PILE_RADIUS);
        pileVolumeM3 = at(v, PILE_VOLUME);
        tubeVoidM = at(v, TUBE_VOID);
        tubeRoofM = at(v, TUBE_ROOF);
        calderaDropM = at(v, CALDERA_DROP);
        calderaFloorM = at(v, CALDERA_FLOOR);
        calderaLinked = whole(v, CALDERA_LINKED);
        calderaSectors = whole(v, CALDERA_SECTORS);
        laharDepthM = at(v, LAHAR_DEPTH);
        laharSpeed = at(v, LAHAR_SPEED);
        laharCv = at(v, LAHAR_CV);
        laharFlowing = at(v, LAHAR_FLOWING);
        iceM = at(v, ICE_M);
        iceHeadM = at(v, ICE_HEAD);
        vaultWaterM3 = at(v, VAULT_WATER);
        sealPa = at(v, SEAL_PA);
        floodM3PerS = at(v, FLOOD);
        flankF = at(v, FLANK_F);
        flankVolumeM3 = at(v, FLANK_VOLUME);
        this.probeDepth = probeDepth;
        this.volcano = volcano;
        this.reservoirId = reservoirId;
        return this;
    }

    private static double at(float[] v, int slot) {
        return slot < v.length ? v[slot] : Double.NaN;
    }

    /** A slot that holds a whole number; 0 where it is missing. */
    private static int whole(float[] v, int slot) {
        double value = at(v, slot);
        return value == value ? (int) value : 0;
    }
}
