package me.alex4386.typhon.core.gas;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.water.Groundwater;
import org.junit.jupiter.api.Test;

import java.util.function.IntBinaryOperator;

/** The gas field alone: where every kilogram goes, how dense gas finds hollows, and what groundwater keeps of it. */
class GasFieldTest {
    /** 40 m underground: columns of cells 4 blocks (40 m) wide. */
    static final GeoScale FINE = new GeoScale(10, 40, 63, 1);
    static final GasSpecies[] FOLLOWED = {GasSpecies.CO2, GasSpecies.SO2, GasSpecies.H2S};

    static final class Rig {
        final SurfaceModel surface = new SurfaceModel(null);
        final Domains domains = new Domains();
        final ScaleDomain domain = domains.create(0, FINE);
        final SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);
        final FieldView view = new FieldView();
        final Groundwater water;
        final HeatField heat;
        final GasField gas;
        double clock;

        Rig(boolean wet, boolean withHeat) {
            heat = withHeat ? new HeatField(surface, domains, (x, z) -> domain, settings, null, null) : null;
            water = wet ? new Groundwater(surface, domains, (x, z) -> domain, settings, null, null) : null;
            if (wet) water.bottomY(() -> -64);
            gas = new GasField(surface, domains, (x, z) -> domain, settings, water, heat, null);
            gas.view(view);
        }

        /** Observes the floor of the blocks 0..255 squared: its Y from the block column. */
        void terrain(IntBinaryOperator floorY) {
            for (int z = 2; z < 256; z += 4) for (int x = 2; x < 256; x += 4) surface.observe(x, z, floorY.applyAsInt(x, z), false);
        }

        void run(double seconds, double tickS) {
            for (double to = clock + seconds; clock < to; ) {
                clock = Math.min(to, clock + tickS);
                gas.step(clock, StepBudget.unlimited());
            }
            view.publish();
        }

        /** Held against booked, as a share of what was ever put in: the worst of the three species. */
        double imbalance() {
            GasBudget b = gas.totalBudget();
            double worst = 0;
            for (GasSpecies species : FOLLOWED) {
                int s = species.ordinal();
                double in = b.injectedSubsurfaceKg[s] + b.injectedSurfaceKg[s] + Math.abs(b.convertedKg[s]);
                if (in > 0) worst = Math.max(worst, Math.abs(gas.heldKg(species) - b.expectedHeldKg(species)) / in);
            }
            return worst;
        }
    }

    @Test
    void aPatchReadInPiecesReadsWhatTheWholeReads() throws Exception {
        Rig rig = new Rig(false, false);
        GasLayer layer = new GasLayer(rig.gas, rig.domains);
        GasPatch p = new GasPatch(me.alex4386.typhon.core.platform.Keys.region(0, 0, 0));
        p.allocate(rig.domain);
        double[][] air = p.layer(), rising = p.transit();
        float[] sulfur = p.sulfur(), acid = p.acid();
        for (int c = 0; c < p.cells; c += 7) {
            air[GasPatch.CO2][c] = 1e-3 * (c % 11);
            if (air[GasPatch.CO2][c] > 0) p.include(c % p.n, c / p.n);
            rising[GasPatch.SO2][c] = c % 5;
            p.transitDepth[c] = 10 + c % 3;
            p.transitUid[c] = c;
            if (rising[GasPatch.SO2][c] > 0) p.rising.add(c);
            sulfur[c] = c % 4;
            acid[c] = c % 9;
        }
        me.alex4386.typhon.core.store.ByteSink whole = new me.alex4386.typhon.core.store.ByteSink(1 << 12);
        layer.write(p, whole);
        byte[] bytes = whole.toByteArray();
        java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes));
        me.alex4386.typhon.core.store.RegionLayer.Pieces<GasPatch> pieces = layer.readInPieces(p.key, in);
        int steps = 0;
        while (!pieces.step(StepBudget.ofUnits(5))) steps++;
        assertTrue(steps > 10, "read in pieces: " + steps);
        assertEquals(0, in.available(), "the whole patch is read");
        GasPatch q = pieces.region();
        assertEquals(p.rising, q.rising, "the same columns with gas rising, in the same order");
        me.alex4386.typhon.core.store.ByteSink again = new me.alex4386.typhon.core.store.ByteSink(1 << 12);
        layer.write(q, again);
        assertArrayEquals(bytes, again.toByteArray(), "the same patch as the whole read");
    }

    @Test
    void everyKilogramIsBookedUntilTheAirHasItAll() {
        Rig rig = new Rig(false, false);
        rig.terrain((x, z) -> 70 + (x >> 5));
        long etna = 0x1234;
        rig.gas.injectSurface(130, 130, GasSpecies.CO2, 4000, etna);
        rig.gas.injectSurface(130, 130, GasSpecies.SO2, 40, etna);
        rig.gas.injectSurface(40, 200, GasSpecies.H2S, 15, 0);
        rig.gas.injectSurface(40, 200, GasSpecies.H2O, 500, etna);
        rig.gas.injectSubsurface(60, 50, 60, GasSpecies.CO2, 900, etna);
        assertEquals(900, rig.gas.inTransitKg(GasSpecies.CO2, 60, 60), 1e-9);
        assertEquals(4900, rig.gas.heldKg(GasSpecies.CO2), 1e-6);
        assertTrue(rig.gas.ppm(GasSpecies.CO2, 130, 75, 130) > GasHazard.CO2_DAMAGE_PPM, "four tonnes in one 40 m cell");
        for (int i = 0; i < 20; i++) {
            rig.run(60, 1);
            if (i == 3) rig.gas.injectSurface(250, 128, GasSpecies.CO2, 2500, etna); // next to the edge: it crosses into the next patch
            assertTrue(rig.imbalance() < 1e-9, "after " + rig.clock + " s: " + rig.imbalance());
        }
        assertTrue(rig.gas.patchCount() > 1, "the layer spread into the patch beside it");
        GasBudget b = rig.gas.totalBudget(), own = rig.gas.budget(etna), world = rig.gas.budget(0);
        assertEquals(6500, own.injectedSurfaceKg[GasSpecies.CO2.ordinal()], 1e-9);
        assertEquals(500, world.ventilatedKg[GasSpecies.H2O.ordinal()], 1e-9, "water vapour is only counted");
        assertEquals(0, own.ventilatedKg[GasSpecies.CO2.ordinal()], "what the air takes is the world's");
        assertTrue(b.ventilatedKg[GasSpecies.CO2.ordinal()] > 1000, "the wind took: " + b.ventilatedKg[GasSpecies.CO2.ordinal()] + " kg");
        assertTrue(rig.gas.heldKg(GasSpecies.CO2) > 0);

        // left alone the layer thins out, the rest goes to the air, and the patches go with it
        rig.settings.set(Settings.SPEED_GAS_DIFFUSION, 1e6); // the gas underground too
        rig.domain.follow(rig.settings);
        rig.run(8 * 3600, 30);
        for (GasSpecies species : FOLLOWED) {
            assertEquals(0, rig.gas.heldKg(species), 1e-9, species + " left in the field");
            int s = species.ordinal();
            assertEquals(b.injectedSurfaceKg[s] + b.injectedSubsurfaceKg[s], rig.gas.totalBudget().ventilatedKg[s], 1e-6, "all of the " + species);
        }
        assertEquals(0, rig.gas.ppm(GasSpecies.CO2, 130, 80, 130));
        assertEquals(0, rig.view.gasLevel(130, 80, 130));
        assertEquals(0, rig.gas.stats().activeCells());
    }

    @Test
    void carbonDioxidePoolsInABowl() {
        // a bowl 400 m across and 50 m deep, and beside it the same ground flat
        Rig bowl = new Rig(false, false), flat = new Rig(false, false);
        bowl.terrain((x, z) -> 70 + Math.min(5, Math.max(Math.abs(x - 128), Math.abs(z - 128)) / 4 / 1));
        flat.terrain((x, z) -> 75);
        // CO2 seeps out on the slope, three cells from the middle
        for (Rig rig : new Rig[] {bowl, flat}) {
            for (int i = 0; i < 600; i++) {
                rig.gas.injectSurface(128 + 12, 128, GasSpecies.CO2, 60, 0);
                rig.run(1, 1);
            }
        }
        double bottom = bowl.gas.ppm(GasSpecies.CO2, 128, 71, 128), source = bowl.gas.ppm(GasSpecies.CO2, 140, 74, 128);
        double uphill = bowl.gas.ppm(GasSpecies.CO2, 152, 77, 128);
        double flatMiddle = flat.gas.ppm(GasSpecies.CO2, 128, 76, 128), flatSource = flat.gas.ppm(GasSpecies.CO2, 140, 76, 128);
        double flatFar = flat.gas.ppm(GasSpecies.CO2, 152, 76, 128);
        assertEquals(flatMiddle, flatFar, 0.02 * flatFar, "on flat ground the gas spreads evenly to both sides");
        assertTrue(flatSource > flatMiddle, "and is densest where it comes out");
        assertTrue(bottom > source, "in the bowl it is densest at the bottom: " + bottom + " ppm against " + source + " at the seep");
        assertTrue(bottom > 3 * flatMiddle, "far denser than the same seep leaves on flat ground: " + bottom + " against " + flatMiddle);
        assertTrue(uphill < 0.5 * flatFar, "and hardly any climbs the slope: " + uphill + " against " + flatFar);
        assertTrue(bottom > GasHazard.CO2_DAMAGE_PPM, "a place to suffocate in: " + bottom + " ppm");
        assertEquals(GasHazard.DAMAGE, bowl.view.gasLevel(128, 71, 128), "which the lock-free view tells entity threads");
        assertEquals(GasHazard.level(source, 0, 0), bowl.view.gasLevel(140, 74, 128));
        assertEquals(GasHazard.NONE, bowl.view.gasLevel(20, 80, 20));
        // above the layer the gas thins out with height
        double over = bowl.gas.ppm(GasSpecies.CO2, 128, 73, 128);
        assertEquals(bottom * Math.exp(-1), over, bottom * 1e-9, "20 m over the floor: one layer height above the layer");
        assertTrue(bowl.imbalance() < 1e-9 && flat.imbalance() < 1e-9);
    }

    @Test
    void groundwaterScrubsSulfurDioxideAndKeepsTheSulfur() {
        Rig wet = new Rig(true, false), dry = new Rig(false, false);
        for (Rig rig : new Rig[] {wet, dry}) {
            rig.terrain((x, z) -> 70);
            rig.domain.transportSpeeds(1, 1e6);
            // 500 m under the ground: y 53 is 400 m under the datum, the surface 80 m over it
            rig.gas.injectSubsurface(100, 53, 100, GasSpecies.SO2, 1000, 7);
            rig.gas.injectSubsurface(100, 53, 100, GasSpecies.CO2, 5000, 7);
            rig.run(40_000, 20);
        }
        double depth = 80 + 9.5 * 40, wetPath = wet.water.scrubLengthM(100, 100, depth);
        assertTrue(wetPath > 300 && wetPath < depth, "most of the path is under the water table: " + wetPath + " of " + depth + " m");
        double share = 1 - Math.exp(-wetPath / 100);
        GasBudget b = wet.gas.budget(7);
        int so2 = GasSpecies.SO2.ordinal(), co2 = GasSpecies.CO2.ordinal();
        assertEquals(1000 * share, b.scrubbedKg[so2], 1e-6, "m (1 − exp(−L / gas.scrubLength))");
        assertEquals(1000 * (1 - share), b.releasedKg[so2], 1e-6);
        assertEquals(5000, b.releasedKg[co2], 1e-6, "water does not hold the CO2 back");
        double sulfur = b.scrubbedKg[so2] * GasSpecies.SULFUR_MOLAR_MASS / GasSpecies.SO2.molarMass;
        assertEquals(sulfur, b.depositedSulfurKg, 1e-9, "half of a kilogram of SO2 is sulfur");
        assertEquals(sulfur, wet.gas.sulfurKg(), sulfur * 1e-5, "and it lies in the ground of that column (kept in float)");
        assertEquals(sulfur / (40 * 40), wet.gas.sulfurKgPerM2(100, 100), sulfur / (40 * 40) * 1e-5);
        assertEquals(0, wet.gas.sulfurKgPerM2(60, 100));
        assertEquals(0, wet.gas.inTransitKg(GasSpecies.SO2, 100, 100), "all of it came up");

        GasBudget d = dry.gas.budget(7);
        assertEquals(0, d.scrubbedKg[so2] + d.depositedSulfurKg, "dry ground keeps nothing");
        assertEquals(1000, d.releasedKg[so2], 1e-6);
        assertTrue(wet.imbalance() < 1e-9 && dry.imbalance() < 1e-9, wet.imbalance() + " " + dry.imbalance());
        assertTrue(dry.gas.acidDosePpmS(100, 100) > wet.gas.acidDosePpmS(100, 100), "and the ground over it takes more acid");
        assertTrue(wet.gas.acidDosePpmS(100, 100) > 0);
    }

    /** A block's sulfur given back where the patch went with its gas (all its sulfur was in blocks): the ground holds it again. */
    @Test
    void sulfurGivenBackWhereNoPatchIsLeftIsKept() {
        Rig rig = new Rig(false, false);
        rig.terrain((x, z) -> 70);
        assertEquals(0, rig.gas.patchCount());
        assertEquals(20.7, rig.gas.returnSulfurKg(100, 100, 20.7), 1e-5, "all of it given back");
        assertEquals(20.7, rig.gas.sulfurKg(), 1e-5);
        assertEquals(20.7 / (40 * 40), rig.gas.sulfurKgPerM2(100, 100), 1e-8);
        assertEquals(20.7, rig.gas.takeSulfurKg(100, 100, 30), 1e-5, "and taken again");
    }

    @Test
    void coolGroundTurnsSulfurDioxideIntoHydrogenSulfide() {
        Rig rig = new Rig(false, true);
        rig.terrain((x, z) -> 70);
        rig.domain.transportSpeeds(1, 1e6);
        rig.gas.injectSubsurface(100, 53, 100, GasSpecies.SO2, 640.7, 0);
        rig.run(40_000, 20);
        GasBudget b = rig.gas.totalBudget();
        int so2 = GasSpecies.SO2.ordinal(), h2s = GasSpecies.H2S.ordinal();
        assertEquals(-640.7, b.convertedKg[so2], 1e-6, "a path below 100 °C lets no SO2 through");
        assertEquals(340.8, b.convertedKg[h2s], 1e-6, "mole for mole it comes out as H2S");
        assertEquals(340.8, b.releasedKg[h2s], 1e-6);
        assertTrue(rig.imbalance() < 1e-9, "gas: " + rig.imbalance());
    }

    @Test
    void gasDiffusionSpeedScalesTheRiseThroughTheGroundAndNothingInTheAir() {
        Rig slow = new Rig(false, false), fast = new Rig(false, false);
        fast.domain.transportSpeeds(1, 100);
        for (Rig rig : new Rig[] {slow, fast}) {
            rig.terrain((x, z) -> 70);
            rig.gas.injectSubsurface(100, 60, 100, GasSpecies.CO2, 1000, 0);
        }
        // rock of 1e-8 m/s lets gas rise at 0.55 µm/s: 200 m take a decade
        slow.run(3e8, 3e6);
        fast.run(3e6, 3e4);
        double left = slow.gas.inTransitKg(GasSpecies.CO2, 100, 100);
        assertTrue(left > 300 && left < 700, "about half way through its rise: " + left + " kg");
        assertEquals(left, fast.gas.inTransitKg(GasSpecies.CO2, 100, 100), left * 1e-9, "a hundred times as fast, a hundredth of the time");
        assertTrue(slow.imbalance() < 1e-9 && fast.imbalance() < 1e-9);

        // the layer of air runs on the world's clock whatever the speed is
        Rig a = new Rig(false, false), b = new Rig(false, false);
        b.domain.transportSpeeds(1, 100);
        for (Rig rig : new Rig[] {a, b}) {
            rig.terrain((x, z) -> 70);
            rig.gas.injectSurface(100, 100, GasSpecies.CO2, 3000, 0);
            rig.run(300, 1);
        }
        for (int x = 80; x <= 120; x += 4)
            assertEquals(a.gas.ppm(GasSpecies.CO2, x, 71, 100), b.gas.ppm(GasSpecies.CO2, x, 71, 100), 1e-9);
        assertTrue(a.gas.ppm(GasSpecies.CO2, 108, 71, 100) > 1, "and it spread");
    }

    @Test
    void theLimitsAreHealthLimits() {
        assertEquals(GasHazard.NONE, GasHazard.level(5000, 1, 10));
        assertEquals(GasHazard.NAUSEA, GasHazard.level(400, 5, 0));
        assertEquals(GasHazard.NAUSEA, GasHazard.level(400, 0, 100));
        assertEquals(GasHazard.DAMAGE, GasHazard.level(40_000, 0, 0));
        assertEquals(GasHazard.DAMAGE, GasHazard.level(0, 100, 0));
        assertEquals(GasHazard.DAMAGE, GasHazard.level(0, 0, 500));
        assertEquals(0.5, GasHazard.fraction(20_000, 10, 50), 1e-12);
        for (GasSpecies species : GasSpecies.values()) assertEquals(123.4, species.ppm(species.kgPerM3(123.4)), 1e-9);
        assertEquals(1.86, GasSpecies.CO2.kgPerM3(1e6), 0.01, "pure CO2 at 15 °C weighs 1.86 kg/m³");
        assertTrue(BlockKind.values().length > 0);
    }
}
