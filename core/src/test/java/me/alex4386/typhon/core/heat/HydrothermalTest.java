package me.alex4386.typhon.core.heat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.engine.StepBudget;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.field.WaterSaturation;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.water.Groundwater;
import me.alex4386.typhon.core.water.WaterBudget;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.function.LongConsumer;

/**
 * Heat carried by groundwater: convection below the boiling point, boiling, and the steam that
 * carries latent heat up through the ground. The heat field and the groundwater together, fed by hand.
 */
class HydrothermalTest {
    /** 40 m underground: cells of 4 × 1 × 4 blocks, 10 m high above the datum (y 63) and 40 m below. */
    static final GeoScale TALL = HeatFieldTest.TALL;
    static final double DAY = 86_400;
    static final int FLOOR = 66; // the ground surface, 40 m above the datum

    /** A column of permeable ground (scoria) in chunk 0, 0 under an observed surface, with or without groundwater. */
    static final class Rig {
        final SurfaceModel surface = new SurfaceModel(null);
        final Domains domains = new Domains();
        final ScaleDomain domain = domains.create(0, TALL);
        final SettingsLayer settings = HeatFieldTest.settings();
        final HeatField field = new HeatField(surface, domains, (x, z) -> domain, settings, null, null);
        final Groundwater water;
        double clock;

        Rig(boolean wet, int lowestSection) {
            this(wet, lowestSection, BlockKind.SCORIA);
        }

        Rig(boolean wet, int lowestSection, BlockKind ground) {
            field.maxLagS = Double.MAX_VALUE;
            field.halo = false;
            field.bottomY(() -> -64);
            settings.set(Settings.WATER_INITIAL_DEPTH, 0);
            water = wet ? new Groundwater(surface, domains, (x, z) -> domain, settings, field, null) : null;
            if (wet) {
                water.bottomY(() -> -64);
                water.claim(0, 0);
            }
            byte scoria = (byte) ground.ordinal();
            for (int z = 2; z < 256; z += 4) {
                for (int x = 2; x < 256; x += 4) {
                    surface.observe(x, z, FLOOR, false);
                    if (wet) water.observed(x, z, FLOOR, 0, scoria);
                }
            }
            byte[] kinds = new byte[4096];
            for (int sy = lowestSection; sy <= FLOOR >> 4; sy++) {
                assertNotNull(field.claim(Keys.section(0, sy, 0), domain));
                for (int y = 0; y < 16; y++)
                    Arrays.fill(kinds, y << 8, (y + 1) << 8, (byte) ((sy << 4) + y <= FLOOR ? scoria : BlockKind.AIR.ordinal()));
                field.sectionObserved(Keys.section(0, sy, 0), kinds);
            }
        }

        /** Both engines in the order the world runs them, a look every {@code tickS}. */
        void run(double toS, double tickS) {
            while (clock < toS) {
                clock = Math.min(toS, clock + tickS);
                field.step(clock, StepBudget.unlimited());
                if (water != null) water.step(clock, StepBudget.unlimited());
            }
        }

        double theta(int x, int y, int z) {
            return field.temperatureC(x, y, z) - field.backgroundC(x, y, z);
        }

        /** What the books do not explain, as a share of everything that flowed; and the float rounding they name. */
        double imbalance() {
            HeatBudget b = field.budget;
            double flows = Math.abs(b.sourceJ) + Math.abs(b.surfaceJ) + Math.abs(b.sourceConductedJ) + Math.abs(b.deepJ)
                    + Math.abs(b.lostToAirJ) + Math.abs(b.relaxedJ) + Math.abs(b.catchUpJ) + Math.abs(b.materialJ) + Math.abs(b.steamJ);
            double unexplained = Math.abs(field.energyJ() - b.expectedJ()) / flows;
            assertTrue(unexplained < 1e-9, "held " + field.energyJ() + " J against " + b.expectedJ() + " J booked");
            return unexplained + Math.abs(b.roundedJ) / flows;
        }
    }

    /** A steady supply of heat into one cell: an intrusion, as the heat field sees one. */
    static final class Intrusion implements HeatSource {
        final int x, y, z;
        final double watts;

        Intrusion(int x, int y, int z, double watts) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.watts = watts;
        }

        @Override
        public void deliver(double fromS, double toS, HeatSink sink) {
            sink.addJ(x, y, z, watts * (toS - fromS));
        }

        @Override
        public void sections(LongConsumer sectionKeys) {
            sectionKeys.accept(Keys.sectionOf(x, y, z));
        }
    }

    @Test
    void aHotSourceUnderTheWaterTableSteamsAtTheSurfaceWithinDaysAndConductionAloneDoesNot() {
        // 80 MW into a cell 100 m under the ground and 60 m under the water table
        Rig wet = new Rig(true, 3), dry = new Rig(false, 3);
        wet.field.addSource(new Intrusion(8, 61, 8, 8e7));
        dry.field.addSource(new Intrusion(8, 61, 8, 8e7));
        assertTrue(wet.water.tableDepthM(8, 8) > 30 && wet.water.saturation(8, 61, 8) == 1, "the source is under the table");
        double days = 0;
        while (days < 30 && !(wet.water.steamFluxKgPerM2S(8, 8) > 0)) wet.run(++days * DAY, 512);
        assertTrue(days < 15, "steam leaves the ground after " + days + " days");
        wet.run((days + 2) * DAY, 512);
        dry.run(wet.clock, 512);

        double steam = wet.water.steamFluxKgPerM2S(8, 8), air = wet.surface.climateC(8, 8);
        assertTrue(steam > 1e-4, "a steaming ground: " + steam + " kg/m²/s");
        assertTrue(wet.theta(8, FLOOR, 8) > 50, "the surface rock is hot: " + wet.field.temperatureC(8, FLOOR, 8) + " °C");
        assertTrue(wet.water.shallowC(8, 8) > air + 30, "and so is the ground a player stands on: " + wet.water.shallowC(8, 8) + " °C");
        assertEquals(0, wet.water.steamFluxKgPerM2S(100, 100), "nothing steams where nothing is hot");
        assertTrue(Double.isNaN(wet.water.shallowC(100, 100)));

        // conduction alone has not reached the next cell up, let alone the surface
        assertTrue(dry.theta(8, FLOOR, 8) < 1e-3 && dry.theta(8, 63, 8) < 1e-3, "dry rock above the source: " + dry.theta(8, 63, 8) + " K");
        assertEquals(0, dry.field.budget.steamJ);
        assertTrue(dry.theta(8, 61, 8) > wet.theta(8, 61, 8) + 100, "the dry source cell keeps what the wet one sends up");

        // boiling: every kilogram of steam took its latent heat, out of the rock and out of the groundwater
        Hydrothermal h = wet.water.hydrothermal;
        assertTrue(h.steamKg > 0 && h.condensedKg > 0 && h.passes > 0);
        assertEquals(h.steamKg * Hydrothermal.LATENT_J_PER_KG, wet.field.budget.steamJ, wet.field.budget.steamJ * 1e-9, "latent heat of what left");
        WaterBudget water = wet.water.totalBudget();
        assertEquals(h.steamKg, water.boiledKg, h.steamKg * 1e-9, "the steam is groundwater");
        double[] balance = wet.water.balanceKg();
        assertTrue(Math.abs(balance[0] - balance[1]) < 1e-9 * balance[2], "water: " + balance[0] + " against " + balance[1]);
        // no cell that boils stays above its boiling point by more than the resupply allows it to
        double boil = wet.water.boilingPointC(8, 61, 8);
        assertTrue(boil > 150 && boil < 180, "0.7 MPa: " + boil);
        assertTrue(wet.field.temperatureC(8, 61, 8) < boil + 60, "the source cell is held near its boiling point: " + wet.field.temperatureC(8, 61, 8));

        // the steam crossed sections that step at different rates, and every joule is booked
        HeatSection below = wet.field.section(Keys.section(0, 3, 0)), above = wet.field.section(Keys.section(0, 4, 0));
        assertTrue(below.rate != above.rate, "40 m cells and 10 m cells step at different rates");
        assertTrue(wet.imbalance() < 1e-5, "energy: " + wet.imbalance());
        assertTrue(dry.imbalance() < 1e-5);
    }

    /**
     * Steam from a source under tight rock (stone, 1e-8 m/s) hardly gets up; a pipe of conduit breccia
     * over it carries it up as a heat pipe. The structure of the ground is what the operator's conductivity reads.
     */
    @Test
    void aBrecciaPipeLetsTheSteamOutOfTightRock() {
        Rig plain = new Rig(true, 3, BlockKind.ROCK), piped = new Rig(true, 3, BlockKind.ROCK);
        piped.water.breccia(8, 8, 1, 1000, -1000);
        for (Rig rig : new Rig[] {plain, piped}) {
            rig.field.addSource(new Intrusion(8, 61, 8, 8e7));
            rig.run(10 * DAY, 512);
        }
        Hydrothermal a = piped.water.hydrothermal, b = plain.water.hydrothermal;
        double through = a.steamKg + a.condensedKg, tight = b.steamKg + b.condensedKg;
        assertTrue(through > 1000 * tight, "steam rose " + through + " kg through the pipe, " + tight + " kg through the stone");
        assertTrue(piped.field.temperatureC(8, 61, 8) < plain.field.temperatureC(8, 61, 8) - 200, "the pipe carries the source's heat away");
        assertTrue(piped.theta(8, 62, 8) > 100 * Math.max(1e-3, plain.theta(8, 62, 8)), "and warms the rock above it");
        assertTrue(piped.imbalance() < 1e-5);
    }

    @Test
    void theHeatPipeMovesEnergyUpward() {
        Rig wet = new Rig(true, 3), dry = new Rig(false, 3);
        for (Rig rig : new Rig[] {wet, dry}) {
            // a block of rock at 600 °C over the source level, as an intrusion leaves it
            for (int x = 0; x < 16; x += 4) for (int z = 0; z < 16; z += 4) rig.field.addJ(x, 60, z, 590 * 1500 * 900.0 * 40 * 40 * 40);
            rig.run(20 * DAY, 512);
        }
        double wetAbove = 0, dryAbove = 0;
        for (int y = 61; y <= FLOOR; y++) {
            wetAbove += wet.theta(8, y, 8) * wet.domain.grid.volumeM3(y);
            dryAbove += dry.theta(8, y, 8) * dry.domain.grid.volumeM3(y);
        }
        assertTrue(wet.water.hydrothermal.condensedKg > 0, "steam condensed in the cooler rock above");
        assertTrue(wetAbove > 20 * Math.max(dryAbove, 1), "heat above the hot block: " + wetAbove + " K·m³ wet against " + dryAbove + " dry");
        assertTrue(wet.theta(8, 60, 8) < dry.theta(8, 60, 8) - 50, "and the block itself has cooled for it");
        for (int y = 61; y <= FLOOR; y++) {
            double boil = wet.water.boilingPointC(8, y, 8);
            assertTrue(wet.field.temperatureC(8, y, 8) <= boil + 1, "condensing steam heats no cell past its boiling point: y " + y + " at "
                    + wet.field.temperatureC(8, y, 8) + " °C, boiling at " + boil);
        }
        assertTrue(wet.imbalance() < 1e-5, "energy: " + wet.imbalance());
    }

    @Test
    void nothingBoilsAboveTheCriticalPoint() {
        // y 4 is 2340 m under the water table: 23 MPa, past the critical pressure of water
        Rig deep = new Rig(true, 0);
        assertTrue(WaterSaturation.CRITICAL_PRESSURE_PA < 1e5 + 1000 * 9.81 * (deep.water.headM(8, 8) - TALL.elevationM(4.5)));
        for (int x = 0; x < 16; x += 4) for (int z = 0; z < 16; z += 4) deep.field.addJ(x, 4, z, 680 * 1500 * 900.0 * 40 * 40 * 40);
        assertTrue(deep.field.temperatureC(8, 4, 8) > 600);
        deep.run(200 * DAY, 4096);
        Hydrothermal h = deep.water.hydrothermal;
        assertTrue(h.passes > 0, "the operator ran");
        assertEquals(0, h.steamKg + h.condensedKg, "no steam was made");
        assertEquals(0, deep.water.totalBudget().boiledKg);
        assertTrue(deep.field.temperatureC(8, 4, 8) > 550, "the rock stays hot: supercritical water takes no latent heat");

        // the same heat 900 m under the table (9 MPa, boiling at about 300 °C) does boil
        Rig shallow = new Rig(true, 0);
        for (int x = 0; x < 16; x += 4) for (int z = 0; z < 16; z += 4) shallow.field.addJ(x, 40, z, 680 * 1500 * 900.0 * 40 * 40 * 40);
        shallow.run(200 * DAY, 4096);
        assertTrue(shallow.water.hydrothermal.condensedKg > 0, "steam rose out of the hot rock and condensed above it");
        double boil = shallow.water.boilingPointC(8, 40, 8);
        assertTrue(boil > 280 && boil < 320, "boiling point at depth: " + boil);
        // two hundred days of boiling and condensing: the float rounding of that many exchanges adds up, and is booked
        assertTrue(shallow.imbalance() < 1e-3, "energy: " + shallow.imbalance());
        assertTrue(deep.imbalance() < 1e-3, "energy: " + deep.imbalance());
    }

    @Test
    void waterBelowItsBoilingPointConvects() {
        Rig wet = new Rig(true, 3), dry = new Rig(false, 3);
        for (Rig rig : new Rig[] {wet, dry}) {
            // 60 K over the background, far below boiling: no steam, but the water turns over
            for (int x = 0; x < 16; x += 4) for (int z = 0; z < 16; z += 4) rig.field.addJ(x, 60, z, 60 * 1500 * 900.0 * 40 * 40 * 40);
            rig.run(1000 * DAY, 16384);
        }
        assertEquals(0, wet.water.hydrothermal.steamKg + wet.water.hydrothermal.condensedKg, "nothing boiled");
        assertTrue(wet.theta(8, 62, 8) > 5 * dry.theta(8, 62, 8) && wet.theta(8, 62, 8) > 0.3,
                "two cells up: " + wet.theta(8, 62, 8) + " K with convection, " + dry.theta(8, 62, 8) + " K by conduction");
        assertTrue(wet.imbalance() < 1e-5, "energy: " + wet.imbalance());
    }

    @Test
    void hydrothermalSpeedScalesTimeAndNotTheState() {
        Rig slow = new Rig(true, 3), fast = new Rig(true, 3);
        fast.domain.transportSpeeds(64, 1);
        fast.domain.conductionSpeed(64);
        for (Rig rig : new Rig[] {slow, fast})
            for (int x = 0; x < 16; x += 4) for (int z = 0; z < 16; z += 4) rig.field.addJ(x, 60, z, 590 * 1500 * 900.0 * 40 * 40 * 40);
        slow.run(64 * DAY, 4096);
        fast.run(DAY, 64);
        double moved = 0;
        for (int y = 58; y <= FLOOR; y++) {
            double a = slow.theta(8, y, 8), b = fast.theta(8, y, 8);
            assertEquals(a, b, 0.02 * Math.max(Math.abs(a), 10), "sixty-four times as fast is the same ground a sixty-fourth of the time later, y " + y);
            if (y > 60) moved = Math.max(moved, a);
        }
        assertTrue(moved > 20, "and something happened: " + moved + " K");
        double a = slow.water.hydrothermal.condensedKg, b = fast.water.hydrothermal.condensedKg;
        assertEquals(a, b, 0.05 * a, "as much steam");
        // speed 0: the groundwater carries nothing, the rock conducts as before
        Rig still = new Rig(true, 3), dry = new Rig(false, 3);
        still.domain.transportSpeeds(0, 1);
        for (Rig rig : new Rig[] {still, dry}) {
            for (int x = 0; x < 16; x += 4) for (int z = 0; z < 16; z += 4) rig.field.addJ(x, 60, z, 590 * 1500 * 900.0 * 40 * 40 * 40);
            rig.run(64 * DAY, 4096);
        }
        for (int y = 58; y <= FLOOR; y++) assertEquals(dry.theta(8, y, 8), still.theta(8, y, 8), 1e-6);
        assertEquals(0, still.water.hydrothermal.condensedKg);
    }
}
