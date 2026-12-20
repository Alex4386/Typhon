package me.alex4386.typhon.core.atmos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.inspect.InspectLayer;
import me.alex4386.typhon.core.inspect.InspectSample;
import me.alex4386.typhon.core.inspect.Inspector;
import me.alex4386.typhon.core.platform.Weather;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.testing.RuntimeRig;

class AtmosphereTest {
    private final SurfaceModel surface = new SurfaceModel(null);
    private final SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);
    private final AtomicReference<Weather> weather = new AtomicReference<>(Weather.CLEAR);
    private final Atmosphere air = new Atmosphere(surface, settings, weather::get);

    private Atmosphere.Sample at(double heightM) {
        return air.sample(0, 0, heightM, 0, new Atmosphere.Sample());
    }

    @Test
    void anUnknownClimateIsTheIcaoStandardAtmosphere() {
        // ICAO Doc 7488: 288.15 K, 101 325 Pa, 1.2250 kg/m³ at sea level; 216.65 K, 22 632 Pa, 0.36392 kg/m³ at 11 km
        Atmosphere.Sample sea = at(0);
        assertEquals(288.15, sea.temperatureK, 1e-9);
        assertEquals(101_325, sea.pressurePa, 1e-6);
        assertEquals(1.2250, sea.densityKgPerM3, 1e-4);
        Atmosphere.Sample top = at(11_000);
        assertEquals(216.65, top.temperatureK, 1e-9);
        assertEquals(22_632, top.pressurePa, 2);
        assertEquals(0.36392, top.densityKgPerM3, 1e-4);
        // isothermal above: 5474.9 Pa at 20 km
        Atmosphere.Sample strat = at(20_000);
        assertEquals(216.65, strat.temperatureK, 1e-9);
        assertEquals(5474.9, strat.pressurePa, 3);
        assertEquals(11_000, strat.tropopauseM, 0);
    }

    @Test
    void theColumnsClimateSetsTheAirAtTheDatum() {
        surface.climate(0, 0, 30f, 0.9f);
        Atmosphere.Sample sea = at(0);
        assertEquals(303.15, sea.temperatureK, 1e-6);
        assertEquals(101_325, sea.pressurePa, 1e-6, "the datum is sea level");
        assertEquals(303.15 - 6.5, at(1000).temperatureK, 1e-6);
        assertEquals(0.9, sea.humidity, 1e-6, "the biome's downfall as humidity");
        assertEquals(0, at(12_000).humidity, 0, "dry above the tropopause");
    }

    @Test
    void theWindRisesToTheTropopauseAndFallsAbove() {
        assertEquals(0, at(0).windSpeed(), 0);
        assertEquals(0, at(-500).windSpeed(), 0, "no wind below the datum");
        assertEquals(10, at(5500).windSpeed(), 1e-9);
        assertEquals(20, at(11_000).windSpeed(), 1e-9, "the jet at the tropopause");
        assertEquals(10, at(16_500).windSpeed(), 1e-9);
        assertEquals(0, at(22_000).windSpeed(), 1e-9);
        assertEquals(0, at(30_000).windSpeed(), 0);
        for (int h = 0; h < 11_000; h += 500) assertTrue(at(h + 500).windSpeed() > at(h).windSpeed(), "rising at " + h);
        // 270: from the west, so towards +x (east)
        Atmosphere.Sample s = at(11_000);
        assertEquals(20, s.windXMPerS, 1e-9);
        assertEquals(0, s.windZMPerS, 1e-9);
        assertEquals(Math.toRadians(270), s.windFromRad(), 1e-9);
        settings.set(Settings.ATMOSPHERE_WIND_DIRECTION, 0);
        s = at(11_000);
        assertEquals(20, s.windZMPerS, 1e-9, "from the north: towards +z, the south");
        assertEquals(0, s.windFromRad(), 1e-9);
        settings.set(Settings.ATMOSPHERE_TROPOPAUSE, 16_000);
        assertEquals(20, at(16_000).windSpeed(), 1e-9, "the jet follows the tropopause");
        assertTrue(Double.isNaN(at(0).windFromRad()), "calm air comes from nowhere");
    }

    @Test
    void rainAndThunderStrengthenTheWindAndRainFallsByTheBiomesStatistics() {
        surface.climate(0, 0, 14f, 0.8f);
        assertEquals(0, at(0).rainMPerS, 0, "no rain in clear weather");
        weather.set(new Weather(true, false, Double.NaN));
        assertEquals(20 * (1 + Atmosphere.RAIN_WIND), at(11_000).windSpeed(), 1e-9);
        double yearly = surface.downfall(0, 0) * settings.get(Settings.WATER_RAIN_MAX) / (365.25 * 86_400);
        Atmosphere.Sample rain = at(0);
        assertEquals(yearly / Atmosphere.RAINING_SHARE, rain.rainMPerS, 1e-18);
        // a year of vanilla weather brings the biome's yearly precipitation
        assertEquals(yearly, rain.rainMPerS * Atmosphere.RAINING_SHARE, 1e-18);
        assertEquals(1, rain.humidity, 1e-12, "saturated in full rain");
        weather.set(new Weather(true, true, 0.5));
        Atmosphere.Sample storm = at(11_000);
        assertEquals(20 * (1 + 0.5 * Atmosphere.RAIN_WIND + Atmosphere.THUNDER_WIND), storm.windSpeed(), 1e-9);
        assertTrue(storm.thundering);
        assertEquals(0.5 * yearly / Atmosphere.RAINING_SHARE, at(0).rainMPerS, 1e-18, "rain fading in");
        assertEquals(0, at(12_000).rainMPerS, 0, "no rain above the tropopause");
    }

    /** A thunderstorm with its rain fully in rains at the storm intensity, by downfall (products P26b). */
    @Test
    void aThunderstormRainsAtTheStormIntensity() {
        surface.climate(0, 0, 14f, 0.8f);
        double downfall = surface.downfall(0, 0), mean = settings.get(Settings.WATER_RAIN_MAX) / (365.25 * 86_400) / Atmosphere.RAINING_SHARE;
        weather.set(new Weather(true, false, 1));
        assertEquals(downfall * mean, at(0).rainMPerS, 1e-18, "plain rain keeps the mean");
        weather.set(new Weather(true, true, 1));
        double storm = settings.get(Settings.WATER_STORM_RAIN) / 3.6e6;
        assertEquals(16 / 3.6e6, storm, 0, "16 mm/h: Mount St. Helens' 2-year 1-hour storm");
        assertEquals(downfall * storm, at(0).rainMPerS, 1e-18);
        assertEquals(storm, air.rainPerDownfall(), 0);
        assertTrue(storm > 5 / 3.6e6, "over what fresh ash takes in");
        // never less than the mean, and nothing above the tropopause
        settings.set(Settings.WATER_STORM_RAIN, 0);
        assertEquals(downfall * mean, at(0).rainMPerS, 1e-18);
        assertEquals(0, at(12_000).rainMPerS, 0);
    }

    @Test
    void aRegisteredInputOverridesWhatItKnowsAndLeavesTheRest() {
        Atmosphere.Sample before = at(5000);
        air.input(s -> {
            s.windXMPerS = -7;
            s.windZMPerS = 0;
            s.pressurePa = 90_000;
            s.x = 999; // a position it changes is put back
        });
        Atmosphere.Sample after = at(5000);
        assertEquals(7, after.windSpeed(), 0);
        assertEquals(Math.toRadians(90), after.windFromRad(), 1e-9, "towards the west: from the east");
        assertEquals(90_000, after.pressurePa, 0);
        assertEquals(before.temperatureK, after.temperatureK, 0, "fields it gives nothing for keep Typhon's value");
        assertEquals(0, after.x);
        air.input(null);
        assertNull(air.input());
        assertEquals(before.windSpeed(), at(5000).windSpeed(), 0);
    }

    @Test
    void aSampleIsTheSameBitForBit() {
        surface.climate(0, 0, 22f, 0.3f);
        weather.set(new Weather(true, true, 0.7));
        Atmosphere.Column column = air.column(0, 0);
        for (double h = -1000; h < 40_000; h += 777) {
            Atmosphere.Sample a = column.sample(h, new Atmosphere.Sample()), b = air.column(0, 0).sample(h, new Atmosphere.Sample());
            assertEquals(Double.doubleToRawLongBits(a.windXMPerS), Double.doubleToRawLongBits(b.windXMPerS));
            assertEquals(Double.doubleToRawLongBits(a.pressurePa), Double.doubleToRawLongBits(b.pressurePa));
            assertEquals(Double.doubleToRawLongBits(a.densityKgPerM3), Double.doubleToRawLongBits(b.densityKgPerM3));
            assertEquals(Double.doubleToRawLongBits(a.rainMPerS), Double.doubleToRawLongBits(b.rainMPerS));
            assertTrue(a.pressurePa > 0 && a.densityKgPerM3 > 0, "physical at " + h);
        }
    }

    @Test
    void theHostsWeatherReachesTheRuntimeOnceATickAndTheInspectToolShowsTheWind() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            rig.tick(1);
            assertFalse(rig.runtime.weather().raining());
            int calls = rig.world.weatherCalls;
            rig.world.weather = new Weather(true, true, Double.NaN);
            assertFalse(rig.runtime.weather().raining(), "read on the tick, not on demand");
            rig.tick(3);
            assertEquals(calls + 3, rig.world.weatherCalls, "once per tick");
            assertTrue(rig.runtime.weather().raining() && rig.runtime.weather().thundering());

            // 10 m per block above the datum Y 63: Y 263 is 2 km up
            InspectSample s = rig.runtime.inspect.sample(5, 263, 3);
            assertEquals(2000, s.heightM, 1e-9);
            double jet = 20 * (1 + Atmosphere.RAIN_WIND + Atmosphere.THUNDER_WIND);
            assertEquals(jet * 2000 / 11_000, s.windMPerS, 1e-9);
            assertEquals(jet, s.jetMPerS, 1e-9);
            assertEquals(s.windMPerS, InspectLayer.WIND.value(s), 0);
            assertEquals(1, s.thunder, 0);
            assertTrue(s.rainMPerS > 0);
            String line = Inspector.line(InspectLayer.WIND, s);
            assertTrue(line.startsWith("Wind ") && line.contains("from 270 deg") && line.contains("thunder"), line);
            InspectSample back = new InspectSample().slots(s.slots(), 5, 263, 3, -1, 0, s.volcano, s.reservoirId);
            assertEquals(line, Inspector.line(InspectLayer.WIND, back), "a client with the mod shows the same line");

            rig.runtime.atmosphere.input(a -> a.windXMPerS = a.windZMPerS = 0);
            assertEquals(0, rig.runtime.inspect.sample(5, 263, 3).windMPerS, 0, "the input reaches the inspect tool");
        }
    }

    @Test
    @Tag("benchmark")
    void aSampleIsClosedFormAndCheap() {
        Atmosphere.Column column = air.column(0, 0);
        Atmosphere.Sample s = new Atmosphere.Sample();
        double sink = 0;
        int n = 2_000_000;
        for (int i = 0; i < n; i++) sink += column.sample(i % 30_000, s).densityKgPerM3; // warm-up
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) sink += column.sample(i % 30_000, s).densityKgPerM3;
        double ns = (System.nanoTime() - t0) / (double) n;
        System.out.printf("Atmosphere.Column.sample: %.0f ns (%s)%n", ns, sink > 0);
        assertTrue(ns < 2000, ns + " ns per sample");
    }
}
