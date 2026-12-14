package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.geo.WorldEffect;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleUnaryOperator;

/**
 * Volcanic lightning against the eruptions its fits come from (Augustine 2006, Thomas et al. 2010; Hunga
 * 2022, Van Eaton et al. 2023; Kelud 2014, Hargie et al. 2019), checks it was not fitted to (Kelud's
 * whole eruption, Calbuco 2015 phase 1, Eyjafjallajökull 2010, Price &amp; Rind 1992), and its rules: no column, no lightning; flashes before strikes; the same answer for any tick length; events
 * under the plume; merging instead of dropping.
 */
class LightningTest {
    static final GeoScale SCALE = new GeoScale(10, 40, 63, 1);
    static final double TICK_S = 3.6;
    private final SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);

    /** A real Plinian column of 1e8 kg/s, 4 % gas, in calm standard air. */
    static final Column.Result PLINIAN = Column.solve(new Column.Source(0.96e8, 0.04e8, 0, 150, 1273.15, 1200, 1500, 0.1, 0.5, 5e-4, 2,
            Double.POSITIVE_INFINITY, 1), Column.Air.STANDARD);

    /** The same column with fine ash (median 50 µm): its tephra is all ash, as the fits take the observed eruptions' to be. */
    static final Column.Result FINE = Column.solve(new Column.Source(0.96e8, 0.04e8, 0, 150, 1273.15, 1200, 1500, 0.1, 0.5, 5e-5, 2,
            Double.POSITIVE_INFINITY, 1), Column.Air.STANDARD);

    /** Each lightning's clock, carried from one run to the next. */
    private final java.util.Map<Lightning, double[]> clocks = new java.util.IdentityHashMap<>();

    record Event(WorldEffect kind, int x, int y, int z, float intensity, int tick) {}

    /** Runs a vent with ash rate {@code ashAt(t)} for {@code seconds}, in ticks of {@code tickS}; returns the effects. */
    List<Event> run(Lightning l, DoubleUnaryOperator ashAt, double seconds, double tickS, Column.Result col) {
        List<Event> events = new ArrayList<>();
        int ticks = (int) Math.round(seconds / tickS);
        double[] clock = clocks.computeIfAbsent(l, k -> new double[1]);
        for (int i = 0; i < ticks; i++) {
            double t = i * tickS, ash = ashAt.applyAsDouble(t);
            if (ash > 0) l.step(1, "main", 0, 100, 0, out(ash, col), col == null ? 0 : 20_000, tickS, SCALE, settings);
            clock[0] += tickS;
            l.step(clock[0], StepBudget.unlimited());
            int tick = i;
            l.drainEffects((kind, x, y, z, intensity) -> events.add(new Event(kind, x, y, z, intensity, tick)));
        }
        return events;
    }

    static VentOutput out(double ashKgPerS, Column.Result col) {
        VentOutput o = new VentOutput();
        o.ashKgPerS = ashKgPerS;
        o.columnKgPerS = ashKgPerS;
        o.massRateKgPerS = ashKgPerS;
        o.column = col;
        o.plumeHeightM = col == null ? 0 : col.topM();
        return o;
    }

    /** Strikes a minute in each {@code window}-second window of a run of {@code ashAt}, in order. */
    private double[] strikesPerMinute(Lightning l, DoubleUnaryOperator ashAt, double seconds, double window, Column.Result col) {
        int n = (int) Math.round(seconds / window);
        double[] perMin = new double[n];
        double before = l.strikesOwedTotal;
        for (int w = 0; w < n; w++) {
            double from = w * window;
            run(l, s -> ashAt.applyAsDouble(from + s), window, TICK_S, col);
            perMin[w] = (l.strikesOwedTotal - before) / (window / 60);
            before = l.strikesOwedTotal;
        }
        return perMin;
    }

    @Test
    void keludStrikesBelowTwoAMinuteAtItsSteadyRate() {
        Lightning l = new Lightning();
        // Hargie et al. 2019: about an hour at about 1e8 kg/s, strokes under 2 a minute once the rate held
        double[] perMin = strikesPerMinute(l, t -> 1e8, 3 * 3600, 300, PLINIAN);
        double last = perMin[perMin.length - 1];
        assertTrue(last > 1 && last < 2, "steady " + last + " strikes/min");
    }

    @Test
    void keludsWholeEruptionStrikesWithinAFactorThreeOfWwlln() {
        Lightning l = new Lightning();
        // Hargie et al. 2019: intensification 16:09-17:10, about 1e8 kg/s to 17:50, waning to 19:00 (umbrella growth)
        double up = 61 * 60, held = 40 * 60, down = 70 * 60, peak = 1e8;
        DoubleUnaryOperator ash = t -> t < up ? peak * (t + TICK_S / 2) / up
                : t < up + held ? peak : t < up + held + down ? peak * (1 - (t - up - held + TICK_S / 2) / down) : 0;
        run(l, ash, up + held + down + 3600, TICK_S, FINE);
        // WWLLN located about 491 strokes, about two thirds of them to the ground; its efficiency for weak strokes is 10-30 %
        double strikes = l.strikesOwedTotal;
        assertTrue(strikes > 491 / 3.0 && strikes < 491 * 3.0, strikes + " strikes against 491 WWLLN strokes");
        // the source's peak of the first 30-40 min is not made: without a sourced law for the rise, strikes only follow the rate
        double[] perMin = strikesPerMinute(new Lightning(), ash, up + held, 300, FINE);
        for (int w = 1; w < perMin.length; w++) assertTrue(perMin[w] >= perMin[w - 1] - 1e-9, "window " + w + ": " + perMin[w]);
    }

    @Test
    void calbucoFirstPhaseStrikesWithinAFactorThreeOfWwlln() {
        Lightning l = new Lightning();
        // Van Eaton et al. 2016: phase 1 of 22 April 2015, 1 h 31 min at 6e6 kg/s (umbrella), 93 WWLLN strokes
        run(l, t -> t < 91 * 60 ? 6e6 : 0, 91 * 60 + 3600, TICK_S, FINE);
        assertTrue(l.strikesOwedTotal > 93 / 3.0 && l.strikesOwedTotal < 93 * 3.0, l.strikesOwedTotal + " strikes against 93");
    }

    @Test
    void hungasPeakFlashRate() {
        Lightning l = new Lightning();
        // Van Eaton et al. 2023: 2615 flashes a minute at 5e9 kg/s or more (the exponent's fit point)
        run(l, t -> 5e9, 3600, TICK_S, FINE);
        double before = l.flashesOwedTotal;
        run(l, t -> 5e9, 600, TICK_S, FINE);
        assertEquals(2615, (l.flashesOwedTotal - before) / 10, 2615 * 0.02);
    }

    @Test
    void eyjafjallajokullStrikesWithinAFactorThreeOfAtdnet() {
        // Gudmundsson et al. 2012: 2.5e5 to 9e5 kg/s in the active spells of 5-17 May 2010; ATDnet's peak was 22 strikes
        // an hour (Arason et al. 2011, in Woodhouse & Behnke 2014)
        for (double rate : new double[] {2.5e5, 9e5}) {
            Lightning l = new Lightning();
            run(l, t -> rate, 3 * 3600, TICK_S, FINE);
            double before = l.strikesOwedTotal;
            run(l, t -> rate, 3600, TICK_S, FINE);
            double perHour = l.strikesOwedTotal - before;
            assertTrue(perHour > 22 / 3.0 && perHour < 22 * 3.0, perHour + " strikes an hour at " + rate + " kg/s");
        }
    }

    @Test
    void augustineExplosionGivesItsFlashesItsStrikesAndItsVentDischarges() {
        Lightning l = new Lightning();
        double rate = 1.43e6, burst = 180; // 10.5 km asl plume (Mastin 2009 inverted), vent discharges for 3 min
        List<Event> events = run(l, t -> t < burst ? rate : 0, burst, TICK_S, PLINIAN);
        double sparks = 0;
        for (Event e : events) if (e.kind == WorldEffect.VENT_SPARKS) sparks += e.intensity;
        // Thomas et al. 2010: vent discharges at up to 10⁴ per second
        assertEquals(1e4, sparks / burst, 200);
        double duringBurst = l.flashesOwedTotal;
        run(l, t -> 0, 3600, TICK_S, PLINIAN);
        // 108 near-vent and 300+ plume flashes; plume lightning went on for 11 min after the explosion
        assertTrue(l.flashesOwedTotal > 204 && l.flashesOwedTotal < 816, "flashes " + l.flashesOwedTotal);
        assertTrue(l.flashesOwedTotal - duringBurst > 0.2 * l.flashesOwedTotal, "after the explosion " + (l.flashesOwedTotal - duringBurst));
        // the BLM network saw one or two ground strikes per explosion of this size (January 13 and 14)
        assertTrue(l.strikesOwedTotal > 0.5 && l.strikesOwedTotal < 6, "strikes " + l.strikesOwedTotal);
        assertEquals(0, l.vents(), "nothing charged is left after an hour");
    }

    @Test
    void steadyKeludFlashRateAgreesWithPriceAndRindWithinAFactorOfThree() {
        Lightning l = new Lightning();
        run(l, t -> 1e8, 3 * 3600, TICK_S, PLINIAN);
        double before = l.flashesOwedTotal;
        run(l, t -> 1e8, 600, TICK_S, PLINIAN);
        double perMin = (l.flashesOwedTotal - before) / 10;
        double h = PLINIAN.topM() / 1000;
        double priceRind = 3.44e-5 * Math.pow(h, 4.9);
        assertTrue(perMin > priceRind / 3 && perMin < priceRind * 3, perMin + " flashes/min against " + priceRind + " at " + h + " km");
    }

    @Test
    void noColumnNoLightning() {
        Lightning l = new Lightning();
        // lava only: no ash, no column
        assertTrue(run(l, t -> 0, 600, TICK_S, null).isEmpty());
        // a fountain's column with no ash carried up
        Lightning m = new Lightning();
        for (int i = 0; i < 100; i++) {
            VentOutput o = out(0, PLINIAN);
            m.step(1, "main", 0, 100, 0, o, 0, TICK_S, SCALE, settings);
            m.step((i + 1) * TICK_S, StepBudget.unlimited());
        }
        assertEquals(0, m.flashesOwedTotal);
        assertEquals(0, m.strikesOwedTotal);
    }

    @Test
    void flashesComeBeforeStrikes() {
        Lightning l = new Lightning();
        List<Event> events = run(l, t -> Math.min(1e8, 1e8 * t / 2100), 3600, TICK_S, PLINIAN);
        int flash = Integer.MAX_VALUE, strike = Integer.MAX_VALUE;
        for (Event e : events) {
            if (e.kind == WorldEffect.FLASH) flash = Math.min(flash, e.tick);
            if (e.kind == WorldEffect.STRIKE) strike = Math.min(strike, e.tick);
        }
        assertTrue(strike < Integer.MAX_VALUE, "no strike");
        assertTrue(flash < strike, "first flash at tick " + flash + ", first strike at " + strike);
    }

    @Test
    void theSameEventsEveryRunAndTheSameChargeForAnyTick() {
        DoubleUnaryOperator ash = t -> t < 1800 ? 5e7 : 0;
        List<Event> a = run(new Lightning(), ash, 3600, TICK_S, PLINIAN);
        List<Event> b = run(new Lightning(), ash, 3600, TICK_S, PLINIAN);
        assertEquals(a, b);
        Lightning coarse = new Lightning(), fine = new Lightning();
        run(coarse, ash, 3600, TICK_S, PLINIAN);
        run(fine, ash, 3600, TICK_S / 4, PLINIAN);
        assertEquals(coarse.flashesOwed(), fine.flashesOwed(), 1e-9 * coarse.flashesOwed());
        assertEquals(coarse.strikesOwed(), fine.strikesOwed(), 1e-9 * coarse.strikesOwed());
    }

    @Test
    void eventsFallUnderThePlume() {
        Lightning l = new Lightning();
        List<Event> events = run(l, t -> 1e8, 3600, TICK_S, PLINIAN);
        float[] line = PLINIAN.centreline();
        double reach = 0, top = 0;
        for (int i = 0; i < line.length; i += 4) {
            reach = Math.max(reach, Math.hypot(line[i], line[i + 1]) + Math.max(line[i + 3], 20_000));
            top = Math.max(top, line[i + 2]);
        }
        int strikes = 0;
        for (Event e : events) {
            double d = Math.hypot(e.x + 0.5, e.z + 0.5) * SCALE.horizontalMetresPerBlock();
            assertTrue(d <= reach + 20, e + " is " + d + " m from the vent");
            if (e.kind == WorldEffect.STRIKE) {
                strikes++;
                assertEquals(100, e.y);
            }
            if (e.kind == WorldEffect.FLASH) assertTrue(e.y >= 100 && e.y <= 100 + top / 10 + 1, e.toString());
        }
        assertTrue(strikes > 50, strikes + " strikes");
    }

    @Test
    void aBigTickIsMergedNotDropped() {
        Lightning l = new Lightning();
        // a day's charge at a huge rate in one step
        l.step(1, "main", 0, 100, 0, out(1e10, PLINIAN), 20_000, 3600, SCALE, settings);
        l.step(3600, StepBudget.unlimited());
        double[] flashes = {0};
        int[] count = {0};
        l.drainEffects((kind, x, y, z, intensity) -> {
            if (kind != WorldEffect.FLASH) return;
            flashes[0] += intensity;
            count[0]++;
        });
        assertTrue(count[0] <= Lightning.MAX_EVENTS, count[0] + " flash effects");
        assertEquals(Math.floor(l.flashesOwedTotal), flashes[0], 1e-3 * flashes[0]);
    }

    @Test
    void manyVentsShareTheWorldsEffectsAndKeepWhatTheyOwe() {
        Lightning l = new Lightning();
        int vents = 40;
        double[] fired = {0}, sparks = {0};
        int most = 0;
        for (int tick = 0; tick < 2000; tick++) {
            for (int v = 0; v < vents && tick < 300; v++)
                l.step(1, "v" + v, 1000 * v, 100, 0, out(1e8, PLINIAN), 20_000, TICK_S, SCALE, settings);
            l.step((tick + 1) * TICK_S, StepBudget.unlimited());
            int[] count = {0};
            l.drainEffects((kind, x, y, z, intensity) -> {
                if (kind == WorldEffect.VENT_SPARKS) {
                    sparks[0] += intensity;
                    return;
                }
                fired[0] += intensity;
                if (kind == WorldEffect.FLASH) count[0]++;
            });
            most = Math.max(most, count[0]);
        }
        assertTrue(most <= Lightning.MAX_EVENTS, most + " flash effects in a tick, for the world");
        // nothing owed is lost: what was not fired is still owed by a vent or carried
        double owed = l.flashesOwedTotal + l.strikesOwedTotal;
        assertTrue(fired[0] > 0.99 * owed, fired[0] + " fired of " + owed);
        assertEquals(0, l.vents(), "the vents are let go once cleared");
        assertTrue(l.carried() < 2, "under one flash and one strike carried: " + l.carried());
        assertEquals(owed, fired[0] + l.carried(), 1e-6 * owed, "fired + carried = owed");
        assertEquals(l.sparksTotal, sparks[0] + l.carriedSparks(), 1e-9 * l.sparksTotal, "vent discharges fired + carried = owed");
    }
}
