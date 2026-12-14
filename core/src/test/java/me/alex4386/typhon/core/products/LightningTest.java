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
 * Volcanic lightning against the two eruptions its calibrations come from (Kelud 2014, Hargie et al.
 * 2019; Augustine 2006, Thomas et al. 2010), Price &amp; Rind 1992 as an independent check, and its
 * rules: no column, no lightning; flashes before strikes; the same answer for any tick length; events
 * under the plume; merging instead of dropping.
 */
class LightningTest {
    static final GeoScale SCALE = new GeoScale(10, 40, 63, 1);
    static final double TICK_S = 3.6;
    private final SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);

    /** A real Plinian column of 1e8 kg/s, 4 % gas, in calm standard air. */
    static final Column.Result PLINIAN = Column.solve(new Column.Source(0.96e8, 0.04e8, 0, 150, 1273.15, 1200, 1500, 0.1, 0.5, 5e-4, 2,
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

    @Test
    void keludStrikesRiseWhileThePlumeGrowsAndFallBelowTwoAMinuteOnceSteady() {
        Lightning l = new Lightning();
        double ramp = 2100, steady = 3600, peak = 1e8; // 30–40 min of intensification, then about an hour at 8e7–1e8 kg/s
        DoubleUnaryOperator ash = t -> t < ramp ? peak * (t + TICK_S / 2) / ramp : peak;
        double best = 0, last = 0, before = 0;
        double window = 300;
        for (double t = 0; t < ramp + steady; t += window) {
            double from = t;
            run(l, s -> ash.applyAsDouble(from + s), window, TICK_S, PLINIAN);
            double perMin = (l.strikesOwedTotal - before) / (window / 60);
            before = l.strikesOwedTotal;
            best = Math.max(best, perMin);
            last = perMin;
        }
        // Hargie et al. 2019: about 6 strokes a minute at the peak, under 2 a minute at the steady rate
        assertTrue(best > 4 && best < 9, "peak " + best + " strikes/min");
        assertTrue(last > 1 && last < 2.1, "steady " + last + " strikes/min");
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
        assertEquals(coarse.flashesOwedTotal, fine.flashesOwedTotal, 1e-9 * coarse.flashesOwedTotal);
        assertEquals(coarse.strikesOwedTotal, fine.strikesOwedTotal, 1e-9 * coarse.strikesOwedTotal);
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
        double[] fired = {0};
        int most = 0;
        for (int tick = 0; tick < 2000; tick++) {
            for (int v = 0; v < vents && tick < 300; v++)
                l.step(1, "v" + v, 1000 * v, 100, 0, out(1e8, PLINIAN), 20_000, TICK_S, SCALE, settings);
            l.step((tick + 1) * TICK_S, StepBudget.unlimited());
            int[] count = {0};
            l.drainEffects((kind, x, y, z, intensity) -> {
                if (kind == WorldEffect.VENT_SPARKS) return;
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
    }
}
