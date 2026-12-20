package me.alex4386.typhon.core.atmos;

import java.util.function.Supplier;

import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.platform.Weather;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.water.Groundwater;

/**
 * The air of one world, as the eruption products read it: wind, temperature, pressure, density,
 * humidity, rain and thunder at a column, a height and a time. Products read only this.
 *
 * <p>Typhon's own profile is closed form, O(1) per sample:
 * <ul>
 * <li>temperature: the column's climate at the datum ({@link SurfaceModel#climateC}), falling
 * 6.5 K/km up to {@code atmosphere.tropopause}, constant above (ICAO standard atmosphere, ICAO Doc
 * 7488, 1993);
 * <li>pressure and density: the hydrostatic barometric law on that profile, 101 325 Pa at the datum,
 * ideal gas with R = 287.053 J/kg/K (ICAO);
 * <li>wind: from {@code atmosphere.windDirection}, rising linearly from the datum to
 * {@code atmosphere.windSpeed} at the tropopause and falling above it (Carey &amp; Sparks 1986;
 * Bonadonna &amp; Phillips 2003; the linear fall as Bonadonna et al. 2005 describe their model); the
 * slope of the fall, back to calm at twice the tropopause's height, is flagged <b>verify</b>;
 * <li>stronger wind while it rains and thunders (flagged estimate, owner decision D1);
 * <li>rain: the column's yearly precipitation (biome downfall × {@code water.rainMax}, the same
 * statistics groundwater recharge uses) falls in the share of time vanilla rains (flagged, D27);
 * <li>humidity: the biome downfall as relative humidity, saturated at full rain, dry above the
 * tropopause (flagged).
 * </ul>
 * A registered {@link AtmosphereInput} then overwrites what it knows.
 *
 * <p>{@link #column} reads the surface model and the settings, so it is taken under the world lock;
 * the {@link Column} it gives is immutable and is sampled on any thread.
 */
public final class Atmosphere {
    /** Standard gravity (m/s²) and the gas constant of dry air (J/kg/K) of the ICAO standard atmosphere. */
    public static final double G = 9.80665, R_AIR = 287.053;
    /** Pressure at the datum (Pa): ICAO sea level. */
    public static final double DATUM_PA = 101_325;
    /** °C to K. */
    public static final double KELVIN = 273.15;
    /**
     * The share of time it rains in vanilla: rain lasts 12 000 to 24 000 ticks and comes after 12 000
     * to 180 000 clear ticks (uniform, {@code ServerLevel.RAIN_DURATION} and {@code RAIN_DELAY}), so
     * 18 000 / (18 000 + 96 000) on average. A world's yearly rain falls in this share of its time.
     */
    public static final double RAINING_SHARE = 18_000.0 / (18_000 + 96_000);
    /**
     * How much stronger the wind is at full rain, and on top of that in a thunderstorm: estimates
     * (flagged, D1). Gusts in convective storms run 1.3 to 1.5 times the mean wind.
     */
    public static final double RAIN_WIND = 0.25, THUNDER_WIND = 0.25;
    private static final double YEAR_S = 365.25 * 86_400;

    /** What the atmosphere is at one place and time. Mutable and reused; SI units. */
    public static final class Sample {
        /** Where and when: block column, height above the datum (m), the world's clock (s). */
        public int x, z;
        public double heightM, timeS;
        /** Wind towards +x (east) and towards +z (south), m/s. */
        public double windXMPerS, windZMPerS;
        public double temperatureK, pressurePa, densityKgPerM3;
        /** Relative humidity, 0 to 1. */
        public double humidity;
        /** Rain (water equivalent) reaching the ground, m/s. */
        public double rainMPerS;
        public boolean thundering;
        /** Height of the tropopause above the datum (m): where the column's air stops cooling. */
        public double tropopauseM;

        public double windSpeed() {
            return Math.hypot(windXMPerS, windZMPerS);
        }

        /** Where the wind comes from, clockwise from north (rad, 0 to 2π); NaN in calm air. */
        public double windFromRad() {
            if (windXMPerS == 0 && windZMPerS == 0) return Double.NaN;
            double from = Math.atan2(-windXMPerS, windZMPerS); // the inverse of Column.sample's components
            return from < 0 ? from + 2 * Math.PI : from;
        }
    }

    /**
     * Typhon's profile over one column, with everything it needs from the world: immutable, sampled
     * on any thread.
     *
     * @param datumK air temperature at the datum (K)
     * @param downfall the biome's downfall, 0 to 1
     * @param tropopauseM height of the tropopause above the datum (m)
     * @param jetMPerS wind at the tropopause, the weather's strengthening included (m/s)
     * @param windFromRad where the wind comes from, clockwise from north (rad)
     * @param rainMPerS rain at the ground now (m/s)
     * @param thundering whether a thunderstorm is on
     * @param rainLevel the weather's rain level, 0 to 1
     */
    public record Column(double datumK, double downfall, double tropopauseM, double jetMPerS, double windFromRad, double rainMPerS,
            boolean thundering, double rainLevel) {

        /** Typhon's values at a height above the datum (m) into {@code out}; the position fields are left. */
        public Sample sample(double heightM, Sample out) {
            out.heightM = heightM;
            out.tropopauseM = tropopauseM;
            double below = Math.min(heightM, tropopauseM);
            double tropopauseK = datumK - SurfaceModel.LAPSE_K_PER_M * tropopauseM;
            out.temperatureK = datumK - SurfaceModel.LAPSE_K_PER_M * below;
            // hydrostatic: a power law under a constant lapse rate, exponential in the isothermal layer
            double exponent = G / (R_AIR * SurfaceModel.LAPSE_K_PER_M);
            double p = DATUM_PA * Math.pow(out.temperatureK / datumK, exponent);
            if (heightM > tropopauseM) p = DATUM_PA * Math.pow(tropopauseK / datumK, exponent) * Math.exp(-G * (heightM - tropopauseM) / (R_AIR * tropopauseK));
            out.pressurePa = p;
            out.densityKgPerM3 = p / (R_AIR * out.temperatureK);
            double speed = jetMPerS * windShape(heightM, tropopauseM);
            // the wind blows towards the opposite of where it comes from: east is +x, south is +z
            out.windXMPerS = -Math.sin(windFromRad) * speed;
            out.windZMPerS = Math.cos(windFromRad) * speed;
            boolean troposphere = heightM <= tropopauseM;
            out.humidity = troposphere ? downfall + (1 - downfall) * rainLevel : 0;
            out.rainMPerS = troposphere ? rainMPerS : 0;
            out.thundering = thundering;
            return out;
        }
    }

    /**
     * The wind profile's shape, 0 to 1 of the jet: linear from calm at the datum to the jet at the
     * tropopause (Carey &amp; Sparks 1986; Bonadonna &amp; Phillips 2003), then linearly back to calm at
     * twice the tropopause's height. The linear fall is Bonadonna &amp; Phillips's wind model as Bonadonna et al.
     * 2005 (read, Table 2 note) describe it; its slope is flagged <b>verify</b> (the source papers not read).
     */
    public static double windShape(double heightM, double tropopauseM) {
        if (!(heightM > 0) || !(tropopauseM > 0)) return 0;
        if (heightM <= tropopauseM) return heightM / tropopauseM;
        return Math.max(0, 2 - heightM / tropopauseM);
    }

    private final SurfaceModel surface;
    private final SettingsLayer settings;
    private final Supplier<Weather> weather;
    private volatile AtmosphereInput input;

    public Atmosphere(SurfaceModel surface, SettingsLayer settings, Supplier<Weather> weather) {
        this.surface = surface;
        this.settings = settings;
        this.weather = weather;
    }

    /** Sets the world's input (null: none); a later one replaces it. */
    public void input(AtmosphereInput input) {
        this.input = input;
    }

    public AtmosphereInput input() {
        return input;
    }

    /** Typhon's profile over a column now. Under the world lock. */
    public Column column(int x, int z) {
        Weather w = weather.get();
        double downfall = surface.downfall(x, z);
        if (!(downfall == downfall)) downfall = Groundwater.UNKNOWN_DOWNFALL;
        double level = w.level();
        double windFactor = 1 + RAIN_WIND * level + (w.thundering() ? THUNDER_WIND : 0);
        return new Column(surface.climateC(x, z) + KELVIN, downfall, settings.get(Settings.ATMOSPHERE_TROPOPAUSE),
                settings.get(Settings.ATMOSPHERE_WIND_SPEED) * windFactor, Math.toRadians(settings.get(Settings.ATMOSPHERE_WIND_DIRECTION)),
                downfall * rainPerDownfall(w), w.thundering(), level);
    }

    /**
     * Rain at the ground now per unit of the biome's downfall (m/s): a column's rain is this times its downfall. Under the
     * world lock.
     */
    public double rainPerDownfall() {
        return rainPerDownfall(weather.get());
    }

    /**
     * Rain per unit of downfall in this weather (products P26b): the yearly precipitation spread over the share of time it
     * rains, faded in with the rain level. A thunderstorm, once the rain is full, rains at {@code water.stormRain} instead
     * (a 1-hour storm intensity), never less than the mean (flag: every vanilla thunderstorm is taken as that storm).
     */
    private double rainPerDownfall(Weather w) {
        double level = w.level();
        double mean = settings.get(Settings.WATER_RAIN_MAX) / YEAR_S / RAINING_SHARE;
        if (w.thundering() && level >= 1) return Math.max(mean, settings.get(Settings.WATER_STORM_RAIN) / 3.6e6);
        return mean * level;
    }

    /** The atmosphere at a column, a height above the datum (m) and a time (s): Typhon's profile, then the input. Under the world lock. */
    public Sample sample(int x, int z, double heightM, double timeS, Sample out) {
        return sample(column(x, z), input, x, z, heightM, timeS, out);
    }

    /** {@link #sample} from a column taken before, on any thread: the input, if any, is applied here. */
    public static Sample sample(Column column, AtmosphereInput input, int x, int z, double heightM, double timeS, Sample out) {
        out.x = x;
        out.z = z;
        out.timeS = timeS;
        column.sample(heightM, out);
        if (input != null) {
            input.apply(out);
            out.x = x;
            out.z = z;
            out.heightM = heightM;
            out.timeS = timeS;
        }
        return out;
    }
}
