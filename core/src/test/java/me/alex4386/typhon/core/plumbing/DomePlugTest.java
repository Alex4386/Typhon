package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/**
 * The dome plug against Iverson (2008, USGS PP 1750 ch. 21): his baseline drumbeat cycle (figs. 13–14, D = −2), his
 * stick duration (eq. 54) and free period (eq. 25), mass kept, a save that changes nothing, whole cycles that equal
 * stepped ones; and the plug forms over a degassing dacite and not over a basalt.
 */
class DomePlugTest {
    /** Iverson's baseline: A, Q, m₀, λ, ρ = ρ_r (R₀ = 0), T = 10 s and X = 5e-6, which fix (α₁ + α₂) V and α₁/V. */
    static final double A = 30_000, Q = 2, M0 = 3.6e10, LAMBDA = 0.2, RHO = 2000, T = 10, X = 5e-6, ALPHA2 = 1e-9;

    static DomePlug baseline() {
        double t0 = T / (2 * Math.PI), product = t0 * t0 * A * A / M0; // (α₁ + α₂) V
        double alpha1 = X * product / (Q * t0); // X = α₁/(α₁ + α₂) Q t₀ / V
        DomePlug p = new DomePlug();
        p.areaM2 = A;
        p.rockDensityKgPerM3 = p.magmaDensityKgPerM3 = p.columnDensityKgPerM3 = RHO;
        p.baseDepthM = M0 / (RHO * A);
        p.lambda = LAMBDA;
        p.alpha1PerPa = alpha1;
        p.alpha2PerPa = ALPHA2;
        p.shearModulusPa = 1e10;
        p.massKg = M0;
        p.volumeM3 = product / (alpha1 + ALPHA2);
        p.pressurePa = p.staticLimitPa(); // at rest at its static limit, as Iverson's fig. 13 starts
        return p;
    }

    /** Runs a plug in steps of {@code stepS} and gives the times of the ends of its first {@code count} slips (s). */
    static double[] slipTimes(DomePlug p, int count, double stepS) {
        double[] times = new double[count];
        int n = 0;
        long seen = p.slips;
        for (double t = 0; n < count && t < 1e6; t += stepS) {
            p.step(stepS, Q, Q);
            while (p.slips > seen && n < count) {
                seen++;
                times[n++] = t + stepS;
            }
        }
        assertEquals(count, n, "slips");
        return times;
    }

    @Test
    void iversonsBaselineDrumbeats() {
        DomePlug p = baseline();
        p.batching = false;
        double[] at = slipTimes(p, 12, 0.05);
        double period = (at[11] - at[3]) / 8;
        double drop = p.lastDropN / A;
        // Iverson: about 80 s between drumbeats, 5 mm of slip, 2.4 kPa (7e7 N over A)
        assertEquals(80, period, 16, "period (s)");
        assertEquals(5e-3, p.lastSlipM, 1e-3, "slip (m)");
        assertEquals(2.4e3, drop, 480, "pressure drop (Pa)");
        // the margin's moment, G A s over the rigid plug's whole margin: an upper bound, near Mw 2.8 here
        double mw = me.alex4386.typhon.core.plumbing.SeismicEvent.magnitude(p.lastMomentNm());
        assertTrue(mw > 2 && mw < 3.5, "Mw " + mw);
    }

    @Test
    void aStickLastsAsEquation54Says() {
        // no accretion, so the plug's mass and its limit hold over the stick, as eq. 54 takes them
        DomePlug p = baseline();
        double pi = p.staticLimitPa() - 2400, vi = p.volumeM3, a = p.alpha1PerPa + p.alpha2PerPa;
        p.pressurePa = pi;
        p.step(0, Q, 0); // sets the feed
        double w = p.alpha1PerPa / a * (0 - Q) + Q - 0; // eq. 53, R = 0, B = 0
        double expected = vi / w * Math.expm1((p.staticLimitPa() - pi) * a * w / Q);
        double took = p.stickUntilSlip(1e6);
        assertEquals(expected, took, 1e-6 * expected, "stick (s)");
        assertEquals(p.staticLimitPa(), p.pressurePa, 1e-6, "at the static limit");
    }

    @Test
    void freePeriodIsEquation25WithoutRateDependence() {
        // c = 0: friction is the constant λ μ₀ m g while it slides, so it oscillates freely about the steady rise Q/A
        DomePlug p = baseline();
        p.rateDependence = 0;
        p.batching = false;
        double steady = Q / A;
        p.speedMPerS = 1.5 * steady; // never stops: the swing is half the steady speed
        p.pressurePa = p.staticLimitPa();
        double step = 0.01, previous = p.speedMPerS - steady;
        double first = Double.NaN, last = Double.NaN;
        int crossings = 0;
        for (double t = 0; t < 100; t += step) {
            p.step(step, Q, Q);
            double now = p.speedMPerS - steady;
            if (previous > 0 && now <= 0) {
                double at = t + step * previous / (previous - now);
                if (crossings == 0) first = at;
                last = at;
                crossings++;
            }
            previous = now;
        }
        assertEquals(0, p.slips, "it never stuck");
        double period = (last - first) / (crossings - 1);
        // eq. 25 holds the plug's mass; here its top leaves past the vent as it rises, so its weight falls as it speeds up:
        // m u'' = −(A u − Q) [A/(V (α₁ + α₂)) − g (1 + λ μ₀) ρ_r], a spring 4.6 % softer than eq. 25's
        double stiffness = A * (A / (p.volumeM3 * (p.alpha1PerPa + p.alpha2PerPa)) - Magma.GRAVITY * (1 + LAMBDA * DomePlug.STATIC_FRICTION) * RHO);
        assertEquals(2 * Math.PI / Math.sqrt(stiffness / p.massKg), period, 1e-3 * period, "eq. 25 with the top's loss");
        assertEquals(2 * Math.PI * p.naturalTimeS(), period, 0.03 * period, "eq. 25");
        assertEquals(T, period, 0.03 * T);
    }

    @Test
    void massIsKept() {
        // B = Q: all that comes in solidifies onto the base (the conduit's magma gains what eq. 13 gives it, Q − B = 0),
        // and the plug's gain is what came in less what rose past the vent
        DomePlug p = baseline();
        double m0 = p.massKg;
        for (int i = 0; i < 400; i++) p.step(5, Q, Q);
        assertTrue(p.slips > 15, "slips " + p.slips);
        assertEquals(RHO * Q * 2000, p.inflowKg, 1e-9 * p.inflowKg);
        assertEquals(p.inflowKg, p.extrudedKg + (p.massKg - m0), 1e-9 * p.inflowKg);
        assertEquals(RHO * A * p.displacementM, p.extrudedKg, 1e-9 * p.extrudedKg);
    }

    @Test
    void aSaveChangesNothing() throws IOException {
        DomePlug a = baseline();
        for (int i = 0; i < 37; i++) a.step(7.3, Q, Q);
        DomePlug b = DomePlug.fromJson(JsonParser.parseString(a.toJson().toString()).getAsJsonObject());
        for (int i = 0; i < 300; i++) {
            a.step(11.1, Q, Q);
            b.step(11.1, Q, Q);
        }
        assertEquals(a.toJson().toString(), b.toJson().toString());
        assertTrue(a.slips > 20);
    }

    @Test
    void wholeCyclesEqualSteppedOnes() {
        DomePlug batched = baseline(), stepped = baseline();
        stepped.batching = false;
        for (int i = 0; i < 90; i++) {
            batched.step(1000, Q, Q);
            stepped.step(1000, Q, Q);
        }
        assertTrue(stepped.slips >= 1000, "slips " + stepped.slips);
        assertEquals(stepped.slips, batched.slips, 1, "slips");
        assertEquals(stepped.displacementM, batched.displacementM, 1e-4 * stepped.displacementM, "rise");
        assertEquals(stepped.pressurePa, batched.pressurePa, 1e-6 * stepped.pressurePa, "pressure");
        assertEquals(stepped.lastSlipM, batched.lastSlipM, 1e-3 * stepped.lastSlipM, "slip");
    }

    @Test
    void aDegassingDaciteFormsAPlugWhileItFlowsAndABasaltDoesNot() {
        ConduitConfig c = new ConduitConfig();
        Magma dacite = new Magma(64, 870, 1.0, 0.05, 0.05, 0.3), basalt = new Magma(50, 1150, 0.5, 0.05);
        VentOutput d = Conduit.solve(new ConduitInput(5000, 8, 2700, c), dacite, 5e6, VentEnvironment.DRY);
        VentOutput b = Conduit.solve(new ConduitInput(5000, 8, 2700, c), basalt, 5e6, VentEnvironment.DRY);
        assertTrue(d.massRateKgPerS > 0 && d.fragmentationDepthM == 0, "the dacite oozes out unfragmented");
        DomePlug plug = DomePlug.form(dacite, d, 8, 5000, 2700, 1e10, 1e-10);
        assertNotNull(plug, "it jams");
        assertTrue(DomePlug.degassedCrystals(dacite, d.residualWaterWt) >= Magma.MAX_PACKING);
        // its base at the depth where the melt has degassed to jamming: a few hundred metres (Voight et al. 1999: about 400 m)
        assertTrue(plug.baseDepthM > 50 && plug.baseDepthM < 1000, "base " + plug.baseDepthM);
        assertEquals(plug.staticLimitPa(), plug.pressurePa, 1e-9 * plug.pressurePa, "it forms at its static limit");
        assertEquals(2700 * Magma.GRAVITY * plug.baseDepthM, plug.staticLimitPa(), 1e-9 * plug.staticLimitPa(), "at the rock's pressure");
        assertTrue(plug.lambda > 0 && plug.lambda < 2);
        assertTrue(b.massRateKgPerS > 0);
        assertNull(DomePlug.form(basalt, b, 8, 5000, 2700, 1e10, 1e-10), "basalt does not jam");
        assertFalse(DomePlug.jams(basalt, 0));
        // a flow that fragments forms none
        Magma wet = new Magma(64, 870, 3, 0.05, 0.05, 0.3);
        VentOutput f = Conduit.solve(new ConduitInput(5000, 8, 2700, c), wet, 5e6, VentEnvironment.DRY);
        assertTrue(f.fragmentationDepthM > 0);
        assertNull(DomePlug.form(wet, f, 8, 5000, 2700, 1e10, 1e-10));
    }

    @Test
    void aConduitKeepsItsPlugThroughASave() throws IOException {
        ConduitState c = new ConduitState("main", 1, 2, 3, ConduitState.SOURCE, null, new ConduitConfig());
        c.lengthM = 5000;
        c.radiusM = 8;
        c.crustDensityKgPerM3 = 2700;
        c.plug = baseline();
        c.plug.step(123, Q, Q);
        JsonObject saved = c.toJson();
        ConduitState back = new ConduitState("main", 1, 2, 3, ConduitState.SOURCE, null, new ConduitConfig());
        back.read(JsonParser.parseString(saved.toString()).getAsJsonObject());
        assertNotNull(back.plug);
        assertEquals(c.plug.toJson().toString(), back.plug.toJson().toString());
        assertEquals(c.plugPa(), back.plugPa());
        ConduitState none = new ConduitState("main", 1, 2, 3, ConduitState.SOURCE, null, new ConduitConfig());
        none.read(JsonParser.parseString(new ConduitState("main", 1, 2, 3, ConduitState.SOURCE, null, new ConduitConfig()).toJson().toString())
                .getAsJsonObject());
        assertNull(none.plug);
    }

    /**
     * The lava standing over the vent weighs on the plug's top (products P17c): it raises the static and failure limits by
     * its weight per area and leaves the cycle as it was; a dome's collapse that unloads a plug held near its failure
     * limit lets the gas break it.
     */
    @Test
    void aDomeOnThePlugRaisesItsLimitsAndItsCollapseLetsTheGasBreakIt() {
        DomePlug free = baseline(), loaded = baseline();
        double load = 2e6, limit = free.staticLimitPa();
        loaded.loadPa = load;
        loaded.pressurePa = loaded.staticLimitPa();
        assertEquals(limit + load, loaded.staticLimitPa(), 1e-9 * limit);
        double[] a = slipTimes(free, 5, 1), b = slipTimes(loaded, 5, 1);
        for (int i = 0; i < a.length; i++) assertEquals(a[i], b[i], 1e-6 * a[i], "the same drumbeats under a dome");
        assertEquals(free.lastSlipM, loaded.lastSlipM, 1e-9 * free.lastSlipM);
        assertTrue(free.lastPeakAccelMPerS2 > 0, "a slip shakes");
        assertEquals(free.lastPeakAccelMPerS2, loaded.lastPeakAccelMPerS2, 1e-6 * free.lastPeakAccelMPerS2);

        // a weak plug, held by its dome just under where its gas breaks it, fails once the dome goes
        DomePlug weak = baseline();
        weak.tensileStrengthPa = 1e5;
        weak.loadPa = load;
        weak.pressurePa = weak.failureLimitPa() - 1e3;
        assertTrue(weak.pressurePa < weak.staticLimitPa(), "stuck");
        weak.step(1, 0, 0);
        assertFalse(weak.failed, "held by the dome");
        weak.loadPa = 0;
        weak.step(1, 0, 0);
        assertTrue(weak.failed, "the collapse unloads it and the gas breaks it");
    }
}
