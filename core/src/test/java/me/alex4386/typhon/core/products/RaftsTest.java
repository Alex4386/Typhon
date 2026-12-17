package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Floatation;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import me.alex4386.typhon.core.world.WorldRuntime;
import org.junit.jupiter.api.Test;

/**
 * Pumice rafts (products plan P15c): clasts float on trapped gas and sink as it diffuses out (Fauria et al. 2017), drift with
 * the wind's share, and strand ashore as pumice; the books close and runs repeat bit for bit.
 */
class RaftsTest {
    static final double MPB = 10, GLASS = 2400;
    /** Floors: the sea floor at y 40, land at y 64 from {@link Sea#shoreX} on. */
    static final int SEA_FLOOR = 40, LAND_FLOOR = 64;

    static final class Sea implements Rafts.World, DepositLedger.Context {
        double clock, windX = 10, windZ, waterC = 15;
        int shoreX = Integer.MAX_VALUE;
        final DepositLedger ledger = new DepositLedger(new WorldReads(new TestWorld()), null, this);
        final Rafts rafts = new Rafts(ledger, this);

        @Override
        public double clockS() {
            return clock;
        }

        @Override
        public double ambientC(int x, int z) {
            return 15;
        }

        @Override
        public double diffusivity() {
            return 1e-6;
        }

        @Override
        public boolean water(int x, int z) {
            return x < shoreX;
        }

        @Override
        public int floorY(int x, int z) {
            return water(x, z) ? SEA_FLOOR : LAND_FLOOR;
        }

        @Override
        public double waterC(int x, int z) {
            return waterC;
        }

        @Override
        public void wind(int x, int z, double[] out) {
            out[0] = windX;
            out[1] = windZ;
        }

        void run(double seconds, double dt) {
            for (double t = 0; t < seconds; t += dt) {
                clock += dt;
                rafts.step(clock, StepBudget.unlimited());
            }
        }

        DepositGround.Column entry(int x, int floor, int z) {
            DepositGround.Column g = ledger.stored(x, floor, z);
            return g != null && g.topY == floor ? g : null;
        }

        void assertBooksClose() {
            Rafts r = rafts;
            assertEquals(r.floatedKg, r.afloatKg() + r.sunkKg + r.strandedKg, 1e-9 * r.floatedKg, "floated = afloat + sunk + stranded");
        }
    }

    /** A clast of porosity {@code porosity} of glass {@link #GLASS} (its bulk density). */
    static double clast(double porosity) {
        return (1 - porosity) * GLASS;
    }

    @Test
    void aColdClassFloatsAndAHotOneOfTheSamePorositySinksAtOnce() {
        Sea s = new Sea();
        // porosity 0.7: neutral at ξ* = 0.6 (eq. 15); cold pumice keeps 0.665 of its pores, from 1000 °C into 15 °C water 0.15 (eq. 13)
        assertEquals(0.6, Floatation.neutralSaturation(0.7, GLASS, 1000), 1e-12);
        assertEquals(Floatation.COLD_GAS_SATURATION * 288.15 / 1273.15, Floatation.initialSaturation(1000, 15), 1e-12);
        double cold = s.rafts.offer(1, "v", 0.5, 0.5, 0.032, 1000, clast(0.7), GLASS, Double.NaN, 70, MPB);
        double hot = s.rafts.offer(1, "v", 100.5, 0.5, 0.032, 1000, clast(0.7), GLASS, 1000, 70, MPB);
        assertEquals(1000, cold, "the cold class floats");
        assertEquals(0, hot, "the hot class sinks at once: left to its source");
        assertEquals(1, s.rafts.size());
        // a clast denser than water when full of gas never floats
        assertEquals(0, s.rafts.offer(1, "v", 200.5, 0.5, 0.032, 1000, 1500, GLASS, Double.NaN, 70, MPB));
    }

    @Test
    void floatationTimeGrowsAsTheSquareOfTheSize() {
        double t1 = Floatation.floatSeconds(0.01, 0.8, GLASS, 0.665, 1000), t2 = Floatation.floatSeconds(0.02, 0.8, GLASS, 0.665, 1000);
        double t8 = Floatation.floatSeconds(0.08, 0.8, GLASS, 0.665, 1000);
        assertTrue(t1 > 0);
        assertEquals(4, t2 / t1, 1e-9, "eq. 6: τ ∝ L²");
        assertEquals(64, t8 / t1, 1e-9);
        // more gas (less water) floats longer: eq. 6's θ²
        assertTrue(Floatation.floatSeconds(0.01, 0.8, GLASS, 0.75, 1000) > t1);
        // a clast that does not float at its ξ_i (eq. 15) sinks at once; one lighter than water with no gas never sinks
        assertEquals(0, Floatation.floatSeconds(0.01, 0.8, GLASS, 0.3, 1000));
        assertEquals(Double.POSITIVE_INFINITY, Floatation.floatSeconds(0.01, 0.8, 900, 0.665, 1000));
    }

    static final double DAY = 86_400;

    @Test
    void aCentimetreClastFloatsOneToNinetyFiveDaysAcrossFauriasSaturations() {
        // Fauria et al. 2017 Fig. 6: eq. 6 for water saturations θ of 8–80 %, the band that holds the measured times. Porosity
        // 0.95 floats at both ends (eq. 15: ξ* 0.07); eq. 6 itself has no porosity in it
        double wet = Floatation.floatSeconds(0.01, 0.95, GLASS, 1 - 0.8, 1000) / DAY;
        double dry = Floatation.floatSeconds(0.01, 0.95, GLASS, 1 - 0.08, 1000) / DAY;
        assertTrue(wet > 0.9 && wet < 1.0, "θ 80 %: about a day, " + wet);
        assertTrue(dry > 90 && dry < 100, "θ 8 %: about 95 days, " + dry);
    }

    /** Fauria et al. 2017 Table 2, Santa Maria 1902 pumice on artificial sea water: estimated volume (cm³), days afloat. */
    static final double[][] TABLE_2 = {
            {0.63, 17.3}, {0.53, 22.7}, {0.95, 20.2}, {1.42, 17.0}, {1.28, 195.5}, {0.13, 2.6}, {1.15, 28.2}, {1.12, 2.5}, {0.24, 20.1}};
    /** Row SM_F09, the one above eq. 6's band. */
    static final int SM_F09 = 4;

    /** A clast's size from its volume, L = V^(1/3), as their Fig. 6 compares eq. 6 with volumes (m). */
    static double sizeM(double volumeCm3) {
        return Math.cbrt(volumeCm3) / 100;
    }

    @Test
    void tableTwoRowsLieInEquationSixsBand() {
        for (int i = 0; i < TABLE_2.length; i++) {
            double l = sizeM(TABLE_2[i][0]), days = TABLE_2[i][1];
            double low = Floatation.floatSeconds(l, 0.95, GLASS, 1 - 0.8, 1000) / DAY, high = Floatation.floatSeconds(l, 0.95, GLASS, 1 - 0.08, 1000) / DAY;
            assertTrue(days > low, "row " + i + ": " + days + " days, band from " + low);
            if (i == SM_F09) assertTrue(days > high && days < 2 * high, "SM_F09 lies over the band, as in their Fig. 6: " + days + " against " + high);
            else assertTrue(days < high, "row " + i + ": " + days + " days, band to " + high);
        }
    }

    @Test
    void coldPumiceOfTableTwoFloatsAsLongAsTheMeasuredClasts() {
        // Table 2's own assumptions: porosity 0.8, glass 2.4 g/cm³; dropped cold on the water. Per unit L² the measured
        // times spread from SM_F21 (2.3 days/cm²) to SM_F09 (166): the model's cold clast lies inside
        double lo = Double.POSITIVE_INFINITY, hi = 0;
        for (double[] row : TABLE_2) {
            double perCm2 = row[1] / Math.pow(row[0], 2.0 / 3);
            lo = Math.min(lo, perCm2);
            hi = Math.max(hi, perCm2);
        }
        for (double[] row : TABLE_2) {
            double l = sizeM(row[0]);
            assertTrue(Floatation.floats(0.8, GLASS, Floatation.COLD_GAS_SATURATION, 1000), "it floats at first");
            double perCm2 = Floatation.floatSeconds(l, 0.8, GLASS, Floatation.COLD_GAS_SATURATION, 1000) / DAY / Math.pow(row[0], 2.0 / 3);
            assertTrue(perCm2 > lo && perCm2 < hi, "within the measured " + lo + "–" + hi + " days/cm²: " + perCm2);
            double days = perCm2 * Math.pow(row[0], 2.0 / 3);
            assertTrue(days > 1 && days < 10, "days, not minutes: " + days);
        }
    }

    @Test
    void aClassSinksOverItsSizeBinAndBooksPumiceUnderTheParcel() {
        Sea s = new Sea();
        s.windX = 0;
        double d = 0.016, kg = 1e6;
        s.rafts.offer(1, "v", 10.5, 10.5, d, kg, clast(0.8), GLASS, Double.NaN, 72, MPB);
        double t = Floatation.floatSeconds(Rafts.diameterM(Rafts.classOf(d)), 0.8, GLASS, Floatation.COLD_GAS_SATURATION, 1000);
        s.run(0.45 * t, 0.05 * t);
        assertEquals(kg, s.rafts.afloatKg(), 1e-6 * kg, "nothing of the bin sinks before half its middle's time");
        s.run(0.55 * t, 0.05 * t);
        double half = s.rafts.afloatKg();
        assertTrue(half > 0.3 * kg && half < 0.7 * kg, "about half afloat at its middle's time: " + half / kg);
        s.run(1.05 * t, 0.05 * t);
        assertEquals(0, s.rafts.afloatKg(), 0, "all sunk by twice its middle's time");
        assertEquals(0, s.rafts.size());
        DepositGround.Column g = s.entry(10, SEA_FLOOR, 10);
        assertEquals(BlockKind.PUMICE, g.kind(0));
        assertTrue(g.belowWater, "booked under water");
        assertEquals(kg, s.rafts.sunkKg, 1e-9 * kg);
        s.assertBooksClose();
    }

    @Test
    void aParcelDriftsDownwindAtTheWindsShareAndStrandsAsPumice() {
        Sea s = new Sea();
        s.shoreX = 40;
        // a metre clast of porosity 0.85 floats for years: it does not sink here
        s.rafts.offer(1, "v", 0.5, 0.5, 1.0, 5000, clast(0.85), GLASS, Double.NaN, 72, MPB);
        s.run(1000, 100);
        Rafts.Parcel p = s.rafts.parcels().get(0);
        double speed = Rafts.WIND_SHARE * s.windX;
        assertEquals(0.5 + speed * 1000 / MPB, p.x(), 1e-9, "downwind at the wind's share");
        assertEquals(0.5, p.z(), 0);
        assertTrue(speed >= 0.02 && speed <= 0.28, "within the drift Jutzeler et al. 2014 saw");
        s.run(3000, 100);
        assertEquals(0, s.rafts.size(), "stranded");
        assertEquals(5000, s.rafts.strandedKg, 1e-9);
        DepositGround.Column g = s.entry(40, LAND_FLOOR, 0);
        assertEquals(BlockKind.PUMICE, g.kind(0), "pumice on the shore's first column");
        assertFalse(g.belowWater, "dry");
        s.assertBooksClose();
    }

    @Test
    void booksCloseAndTwoRunsRepeatBitForBit() {
        String a = scenario(), b = scenario();
        assertEquals(a, b);
    }

    private static String scenario() {
        Sea s = new Sea();
        s.shoreX = 60;
        s.windZ = 3;
        for (int i = 0; i < 40; i++) {
            double d = 0.004 * (1 + i % 7), porosity = 0.75 + 0.005 * (i % 9);
            s.rafts.offer(1 + i % 2, "v", 0.5 + 3 * i, 0.5 + 2 * (i % 5), d * 10, 100 + i, clast(porosity), GLASS, i % 3 == 0 ? 30 : Double.NaN,
                    70, MPB);
        }
        for (int k = 0; k < 50; k++) {
            s.run(3600, 3600);
            s.assertBooksClose();
        }
        return s.rafts.toJson().toString() + "/" + Double.doubleToRawLongBits(s.rafts.sunkKg) + "/" + Double.doubleToRawLongBits(s.rafts.strandedKg);
    }

    @Test
    void parcelsOfAVentInOneCellMergeKeepingMassAndTheCountIsBounded() {
        Sea s = new Sea();
        s.windX = 0;
        s.rafts.offer(1, "v", 0.5, 0.5, 0.1, 100, clast(0.8), GLASS, Double.NaN, 70, MPB);
        s.rafts.offer(1, "v", 2.5, 3.5, 0.1, 300, clast(0.8), GLASS, Double.NaN, 70, MPB);
        s.rafts.offer(2, "v", 2.5, 3.5, 0.1, 50, clast(0.8), GLASS, Double.NaN, 70, MPB);
        assertEquals(2, s.rafts.size(), "one vent's two in a cell merged, the other vent's kept apart");
        Rafts.Parcel p = s.rafts.parcels().get(0);
        assertEquals(400, p.totalKg(), 1e-12);
        assertEquals(0.25 * 0.5 + 0.75 * 2.5, p.x(), 1e-12, "by mass");
        for (int i = 0; i < 3 * Rafts.MAX_PARCELS; i++) s.rafts.offer(3, "w", 0.5 + Rafts.CELL * i, 100.5, 0.1, 1, clast(0.8), GLASS, Double.NaN, 70, MPB);
        int count = 0;
        double kg = 0;
        for (Rafts.Parcel q : s.rafts.parcels()) {
            if (q.uid != 3) continue;
            count++;
            kg += q.totalKg();
        }
        assertEquals(Rafts.MAX_PARCELS, count, "bounded");
        assertEquals(3 * Rafts.MAX_PARCELS, kg, 1e-9, "merged, never dropped");
        s.assertBooksClose();
    }

    @Test
    void theWorldsParcelsAreBoundedToo() {
        // rafts float for months: vents gone or quiet keep theirs, so the world holds a bound of its own
        Sea s = new Sea();
        s.windX = 0;
        int vents = 2 * Rafts.MAX_WORLD_PARCELS;
        for (int i = 0; i < vents; i++) s.rafts.offer(10 + i, "v", 0.5 + Rafts.CELL * i, 0.5, 0.1, 1, clast(0.8), GLASS, Double.NaN, 70, MPB);
        assertEquals(Rafts.MAX_WORLD_PARCELS, s.rafts.size(), "bounded");
        assertEquals(vents, s.rafts.afloatKg(), 1e-9, "merged, never dropped");
        // a vent with parcels merges into its own nearest
        long first = s.rafts.parcels().get(0).uid;
        s.rafts.offer(first, "v", 0.5, 400.5, 0.1, 5, clast(0.8), GLASS, Double.NaN, 70, MPB);
        assertEquals(Rafts.MAX_WORLD_PARCELS, s.rafts.size());
        assertEquals(1 + 5, s.rafts.parcels().get(0).totalKg(), 1e-9);
        s.assertBooksClose();
    }

    @Test
    void aNewVentInAFullWorldKeepsItsPlaceAndAnotherVentMergesTwoOfItsOwn() {
        // volcano A's rafts fill the world's bound; volcano B's first parcel, far off and at another scale, stays its own
        Sea s = new Sea();
        s.windX = 0;
        int vents = Rafts.MAX_WORLD_PARCELS / Rafts.MAX_PARCELS;
        for (int v = 0; v < vents; v++)
            for (int i = 0; i < Rafts.MAX_PARCELS; i++)
                s.rafts.offer(1, "a" + v, 0.5 + Rafts.CELL * i, 0.5 + Rafts.CELL * 2 * v, 0.1, 1, clast(0.8), GLASS, Double.NaN, 70, MPB);
        assertEquals(Rafts.MAX_WORLD_PARCELS, s.rafts.size());
        s.rafts.offer(2, "b", 5000.5, 0.5, 0.1, 7, clast(0.8), GLASS, Double.NaN, 70, 1);
        assertEquals(Rafts.MAX_WORLD_PARCELS, s.rafts.size(), "bounded");
        double aKg = 0;
        Rafts.Parcel b = null;
        for (Rafts.Parcel q : s.rafts.parcels()) {
            if (q.uid == 2) b = q;
            else aKg += q.totalKg();
            assertEquals(q.uid == 2 ? 1 : MPB, q.metresPerBlock, "no scale blended");
        }
        assertNotNull(b, "B keeps a parcel of its own");
        assertEquals(5000.5, b.x(), 1e-12, "where it entered the water");
        assertEquals(7, b.totalKg(), 1e-12);
        assertEquals(Rafts.MAX_WORLD_PARCELS, aKg, 1e-9, "A's pumice stays A's, merged, never dropped");
        s.assertBooksClose();
    }

    @Test
    void aParcelFedEveryStepStillDriftsItsWholeTime() {
        // clasts land in a parcel's cell before it steps: merging them must not throw away its time still to be stepped
        Sea s = new Sea();
        s.rafts.offer(1, "v", 0.5, 0.5, 1.0, 10_000, clast(0.85), GLASS, Double.NaN, 72, MPB);
        Rafts.Parcel p = s.rafts.parcels().get(0);
        double dt = 100;
        for (int i = 0; i < 10; i++) {
            s.clock += dt;
            s.rafts.offer(1, "v", p.x(), p.z(), 1.0, 1, clast(0.85), GLASS, Double.NaN, 72, MPB);
            s.rafts.step(s.clock, StepBudget.unlimited());
        }
        assertEquals(1, s.rafts.size(), "fed, not split");
        double full = Rafts.WIND_SHARE * s.windX * 10 * dt / MPB;
        assertEquals(0.5 + full, p.x(), 0.01 * full, "downwind for nearly all its time: only the fresh clasts' share is younger");
        assertTrue(p.ageS() > 0.99 * 10 * dt, "aged too: " + p.ageS());
        s.assertBooksClose();
    }

    @Test
    void aLongDriftIsWalkedWithinTheBudgetOverSeveralSteps() {
        // half a day of waiting (its region being read, say) gives one step 864 blocks of drift: it must not walk them in one go
        Sea s = new Sea();
        s.rafts.offer(1, "v", 0.5, 0.5, 1.0, 1000, clast(0.85), GLASS, Double.NaN, 72, MPB);
        Rafts.Parcel p = s.rafts.parcels().get(0);
        s.clock = 43_200;
        double full = Rafts.WIND_SHARE * s.windX * s.clock / MPB;
        int calls = 0;
        double before = p.x();
        while (p.x() < 0.5 + full - 1e-6 && calls < 1000) {
            s.rafts.step(s.clock, StepBudget.ofUnits(50));
            assertTrue(p.x() - before <= 50, "at most the budget's blocks in one step: " + (p.x() - before));
            before = p.x();
            calls++;
        }
        assertTrue(calls > 10, "over several steps: " + calls);
        assertEquals(0.5 + full, p.x(), 1e-6, "and the whole drift is walked");
        assertEquals(s.clock, p.ageS(), 0, "aged once");
        s.assertBooksClose();
    }

    @Test
    void parcelsAreSavedAndLoadedBack() throws Exception {
        Sea s = new Sea();
        s.shoreX = 200;
        for (int i = 0; i < 6; i++) s.rafts.offer(1, "v" + i % 2, 0.5 + 7 * i, 0.5, 0.004 * (1 << i), 10 + i, clast(0.8), GLASS, Double.NaN, 70, MPB);
        s.run(7200, 600);
        var saved = s.rafts.toJson();
        Sea t = new Sea();
        t.shoreX = 200;
        t.clock = s.clock;
        t.rafts.load(com.google.gson.JsonParser.parseString(saved.toString()).getAsJsonArray());
        assertEquals(saved.toString(), t.rafts.toJson().toString(), "the same parcels");
        s.run(36_000, 600);
        t.run(36_000, 600);
        assertEquals(s.rafts.toJson().toString(), t.rafts.toJson().toString(), "and they go on the same");
        t.assertBooksClose();
    }

    @Test
    void aVolcanosRandom64BitUidIsSavedAndLoadedBackWhole() throws Exception {
        // volcano uids are random longs: most lie past 2^53, where a JSON number loses its low bits
        long uid = 0x9c3f_1234_5678_9abdL;
        Sea s = new Sea();
        s.rafts.offer(uid, "v", 0.5, 0.5, 0.1, 100, clast(0.8), GLASS, Double.NaN, 70, MPB);
        Sea t = new Sea();
        t.rafts.load(com.google.gson.JsonParser.parseString(s.rafts.toJson().toString()).getAsJsonArray());
        assertEquals(uid, t.rafts.parcels().get(0).uid);
    }

    @Test
    void aRaftOverUnloadedColumnsUsesTheTerrainAndTheSeaLevel() throws Exception {
        // nothing is loaded: the generator's floor is the sea floor at y 40 west of x 100 and land at y 70 from there
        TestWorld world = new TestWorld() {
            @Override
            public int generatorHeight(int x, int z) {
                return x < 100 ? 40 : 70;
            }
        };
        SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global, StoreIo.inline((level, message) -> {}))) {
            runtime.atmosphere.input(sample -> {
                sample.windXMPerS = 20;
                sample.windZMPerS = 0;
            });
            runtime.terrain.require(0, 0, 160, 16);
            for (int i = 0; i < 200 && !runtime.terrain.settled(); i++) runtime.tick(1, Long.MAX_VALUE);
            Rafts rafts = runtime.products.rafts();
            assertEquals(1000, rafts.offer(1, "v", 50.5, 0.5, 1.0, 1000, clast(0.85), GLASS, Double.NaN, 72, MPB), "it floats at sea");
            for (int i = 0; i < 20_000 && rafts.size() > 0; i++) runtime.tick(1, Long.MAX_VALUE);
            assertEquals(0, rafts.size(), "it drifted ashore");
            assertEquals(1000, rafts.strandedKg, 1e-9);
            // the shore is where the terrain's height (between its cells' centres) first stands at the sea level
            int shore = 50;
            while (runtime.terrain.surfaceY(shore, 0) < world.seaLevel) shore++;
            assertTrue(shore > 90 && shore <= 104, "the shore near the generator's coast: " + shore);
            int floor = (int) Math.floor(runtime.terrain.surfaceY(shore, 0)) - 1;
            DepositGround.Column g = runtime.products.ledger.stored(shore, floor, 0);
            assertTrue(g != null && g.topY == floor && g.kind(0) == BlockKind.PUMICE && !g.belowWater,
                    "dry pumice on the first column of land, on the terrain's floor");
        }
    }
}
