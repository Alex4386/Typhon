package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.RateStateFriction;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The block inside a caldera's ring fault, held by rate-and-state friction on the ring and by the
 * body's pressure under it (products plan P21.2; Segall &amp; Anderson 2021). The rig is theirs: a
 * vertical cylinder over a body whose outflow is k (p − pe − ρ g u), pe = ρ g (L − Δh); no recharge.
 * The friction is Typhon's defaults: f0 0.6, a 0.008, b − a 2.5e-3, dc 1 mm.
 */
class CalderaPistonTest {
    static final double G = 9.81, DAY = 86400;

    /**
     * Kīlauea 2018 (Segall &amp; Anderson 2021): ring radius 1 km; the block 1100 m tall over a body
     * centred about 2 km down (a sphere of 0.9 km radius, 3 km³: their 2.5-7.2 km³); V β̄ 3.5 m³/Pa
     * (posterior 1.4-4.1); crust 2500 kg/m³ and the water table 500 m down (their a priori normal stress); the vent
     * 800 m under the caldera; the body's pressure decays over 0.5 d (their observed decay time, which
     * sets k = V β̄ / t*). The magma is Typhon's for a tholeiite at 1150 °C.
     */
    static final class Rig {
        double radiusM = 1000, heightM = 1100, crustDensity = 2500, capacity = 3.5, dropHeadM = 800, decayS = 0.5 * DAY, tableDepthM = 500;
        double sigmaFactor = 1;
        /**
         * Whether the vent's head grows as the block drops (eq. 2's ρ g u). Segall &amp; Anderson leave it out
         * of their fit to the stick-slip cycles (it "does not significantly influence behavior on the
         * time scale of several stick–slip cycles"); with it, steady sliding decays instead of staying steady.
         */
        boolean headLoss = true;
        double magmaDensity = new Magma(50, 1150, 0.4, 0).density();
        RateStateFriction friction = new RateStateFriction(0.008, 0.0105, 0.6, 1e-3);
        long units = Long.MAX_VALUE;
        double pa, t, minPa;
        final Caldera c = new Caldera(1);
        /** Per event: time (s), slip (m), pressure (Pa), duration (s), lowest pressure before it (Pa). */
        final List<double[]> events = new ArrayList<>();
        /** Per day: drop (m) at its end. */
        final List<Double> daily = new ArrayList<>();

        /**
         * Effective normal stress on the ring, as Segall &amp; Anderson take it a priori: lithostatic less
         * hydrostatic below the water table, averaged over the ring's height, times their factor σf.
         */
        double sigmaPa() {
            int n = 200;
            double sum = 0;
            for (int i = 0; i < n; i++) {
                double z = heightM * (i + 0.5) / n;
                sum += crustDensity * G * z - 1000 * G * Math.max(0, z - tableDepthM);
            }
            return sigmaFactor * sum / n;
        }

        /** Steps of a minute: the body drains as eq. 2 has it (exactly over the step at a fixed drop), then the block moves. */
        Rig run(double days) {
            double dtS = 60, k = capacity / decayS, area = Math.PI * radiusM * radiusM;
            Caldera.Block b = new Caldera.Block(radiusM, heightM, 1, crustDensity, sigmaPa(), capacity, friction);
            double end = t + days * DAY;
            int steps = 0;
            while (t < end - 1e-6) {
                double drive = crustDensity * G * heightM + pa - magmaDensity * G * (heightM - dropHeadM + (headLoss ? c.dropM : 0));
                double next = pa - Math.max(0, drive) * -Math.expm1(-dtS * k / capacity);
                minPa = Math.min(minPa, next);
                double now = t;
                StepBudget budget = units == Long.MAX_VALUE ? StepBudget.unlimited() : StepBudget.ofUnits(units);
                double du = c.advance(dtS, next, b, budget, s -> {
                    events.add(new double[] {now, s.slipM(), s.pressurePa(), s.durationS(), minPa});
                    minPa = 0;
                });
                pa = next + area * du / capacity;
                t += dtS;
                if (++steps % 1440 == 0) daily.add(c.dropM);
            }
            return this;
        }

        /** Median of a column over the events after the first (Segall &amp; Anderson drop the first, which its start shapes). */
        double median(int column) {
            double[] v = events.stream().skip(1).mapToDouble(e -> e[column]).toArray();
            Arrays.sort(v);
            return v.length == 0 ? Double.NaN : v.length % 2 == 1 ? v[v.length / 2] : 0.5 * (v[v.length / 2 - 1] + v[v.length / 2]);
        }

        /** Median time between events after the first (s); infinite with fewer than three. */
        double recurrenceS() {
            if (events.size() < 3) return Double.POSITIVE_INFINITY;
            double[] gaps = new double[events.size() - 2];
            for (int i = 2; i < events.size(); i++) gaps[i - 2] = events.get(i)[0] - events.get(i - 1)[0];
            Arrays.sort(gaps);
            return gaps.length % 2 == 1 ? gaps[gaps.length / 2] : 0.5 * (gaps[gaps.length / 2 - 1] + gaps[gaps.length / 2]);
        }
    }

    /**
     * σf of the rig whose events repeat every 1.4 days, by bisection within Segall &amp; Anderson's prior
     * (0.33 to 1.5): a stronger ring is loaded nearer the magmastatic limit and waits longer. Their own
     * inversion fits σf with the rest; here it is the one value fitted, and only to the recurrence.
     */
    static double fitSigmaFactor() {
        double lo = 0.33, hi = 1.5;
        for (int i = 0; i < 14; i++) {
            double mid = 0.5 * (lo + hi);
            Rig r = new Rig();
            r.headLoss = false;
            r.sigmaFactor = mid;
            r.run(12);
            if (r.recurrenceS() < 1.4 * DAY) lo = mid;
            else hi = mid;
        }
        return 0.5 * (lo + hi);
    }

    private static Double fitted;

    static synchronized double sigmaFactor() {
        if (fitted == null) fitted = fitSigmaFactor();
        return fitted;
    }

    /**
     * Segall &amp; Anderson's Table 1 (the last 32 of the 62 events of 2018): with the recurrence fitted
     * through σf, each event takes 5-10 s, gives back 3 ± 0.5 MPa and drops the block 2.4-5 m. The
     * volume the drop presses into the body, πR² × slip, is what the pressure step stores, β̄V × Δp
     * (less what the vent let out meanwhile). The ring's effective strength, the most shear it held
     * (R/(2L) times the lowest pressure), is 5.0-9.3 MPa in their posterior; the events were M_W 4.7-5.4.
     */
    @Test
    void kilaueaRepeatsAsIn2018() {
        double f = sigmaFactor();
        Rig r = new Rig();
        r.headLoss = false;
        r.sigmaFactor = f;
        r.run(15);
        double recurrence = r.recurrenceS() / DAY, slip = r.median(1), dp = r.median(2), duration = r.median(3);
        double strength = r.radiusM / (2 * r.heightM) * -r.median(4);
        System.out.printf("Kilauea rig: sigma factor %.3f (sigma %.3g MPa), %d events in 15 d; recurrence %.2f d, slip %.2f m, dp %.2f MPa, "
                        + "duration %.2f s, strength %.2f MPa, moment %.3g N m%n", f, r.sigmaPa() / 1e6, r.events.size(), recurrence, slip, dp / 1e6,
                duration, strength / 1e6, 3e9 * 2 * Math.PI * r.radiusM * r.heightM * slip);
        assertTrue(f > 0.33 && f < 1.5, "sigma factor within the prior: " + f);
        assertTrue(r.events.size() >= 5, r.events.size() + " events");
        assertEquals(1.4, recurrence, 0.3, "recurrence (d)");
        assertTrue(duration >= 5 && duration <= 10, "duration " + duration + " s");
        assertEquals(3.0e6, dp, 0.5e6, "pressure step");
        assertTrue(slip >= 2.4 && slip <= 5.0, "slip " + slip + " m");
        assertEquals(r.capacity * dp, Math.PI * r.radiusM * r.radiusM * slip, 0.05 * r.capacity * dp, "step volume against the pressure step");
        assertTrue(strength >= 5.0e6 && strength <= 9.3e6, "strength " + strength + " Pa");
        // M_W 4.7 to 5.4 for the 2018 events (their abstract), with the moment the plumbing gives a ring's quake
        double mw = SeismicEvent.magnitude(3e9 * 2 * Math.PI * r.radiusM * r.heightM * slip);
        assertTrue(mw >= 4.7 && mw <= 5.4, "M_W " + mw);
    }

    /**
     * Their Fig. 5: with all else the same, the vent 25 m higher (Δh 775 m against 800 m) lets the body's
     * pressure decay to the magmastatic limit without ever loading the ring to its strength; at 800 m the
     * block drops again and again, every 1.4 days.
     */
    @Test
    void aVentTwentyFiveMetresHigherStopsTheCollapses() {
        double f = sigmaFactor();
        Rig at800 = new Rig(), at775 = new Rig();
        at800.sigmaFactor = at775.sigmaFactor = f;
        at800.headLoss = at775.headLoss = false;
        at775.dropHeadM = 775;
        at800.run(12);
        at775.run(12);
        System.out.printf("dh 800 m: %d events; 775 m: %d events, drop %.3g m%n", at800.events.size(), at775.events.size(), at775.c.dropM);
        assertTrue(at800.events.size() >= 6, "repeating at 800 m: " + at800.events.size());
        assertEquals(0, at775.events.size(), "none at 775 m");
        assertTrue(at775.c.dropM < 0.1, "the block hardly moved: " + at775.c.dropM + " m");
    }

    /**
     * Gradual collapse, as at Bárðarbunga (Gudmundsson et al. 2016): where the friction strengthens with
     * speed (b &lt; a), or where dc is far above the critical (eq. 5; 0.5 m here), the same equations give
     * no events: the block sinks steadily, and ever more slowly as it lowers the head the magma leaves at.
     */
    @Test
    void velocityStrengtheningOrALongDcSinksSteadily() {
        for (RateStateFriction friction : new RateStateFriction[] {new RateStateFriction(0.008, 0.006, 0.6, 1e-3),
                new RateStateFriction(0.008, 0.0105, 0.6, 0.5)}) {
            Rig r = new Rig();
            r.friction = friction;
            r.run(10);
            double[] rate = new double[9];
            for (int d = 1; d < 10; d++) rate[d - 1] = r.daily.get(d) - r.daily.get(d - 1);
            System.out.printf("b-a %.3g dc %.3g: %d events, drop %.1f m, per day %s%n", friction.b - friction.a, friction.dcM, r.events.size(), r.c.dropM,
                    Arrays.toString(Arrays.stream(rate).map(x -> Math.round(x * 100) / 100.0).toArray()));
            assertEquals(0, r.events.size(), "no events");
            assertTrue(r.c.dropM > 20, "it sinks: " + r.c.dropM + " m");
            for (int d = 1; d < rate.length; d++) assertTrue(rate[d] < rate[d - 1], "ever more slowly: day " + (d + 2));
            // roughly exponential once the start is past: the rate falls by about the same factor each day
            double first = rate[2] / rate[1], last = rate[8] / rate[7];
            assertEquals(first, last, 0.05, "the same factor each day");
        }
    }

    /**
     * Bit for bit the same run twice; and with a small budget per step (the block owes the rest to the
     * next) the same run again: it lags, by at most one event, and the events are the same size.
     */
    @Test
    void theSameRunIsTheSameAndABudgetOnlyDelaysIt() {
        double[] a = once(Long.MAX_VALUE), b = once(Long.MAX_VALUE), small = once(40), small2 = once(40);
        assertTrue(Arrays.equals(a, b), "unlimited twice");
        assertTrue(Arrays.equals(small, small2), "a budget of units twice");
        System.out.printf("unlimited: %d events, drop %.4f m, slip %.3f m; 40 units a step: %d events, drop %.4f m, slip %.3f m%n", (int) a[0], a[1],
                a[5], (int) small[0], small[1], small[5]);
        assertEquals(a[0], small[0], 1, "events");
        assertEquals(a[1], small[1], 1.1 * a[5], "drop: within one event");
        assertEquals(a[5], small[5], 0.05 * a[5], "slip per event");
    }

    private static double[] once(long units) {
        Rig r = new Rig();
        r.sigmaFactor = 0.9;
        r.units = units;
        r.run(4);
        return new double[] {r.events.size(), r.c.dropM, r.c.vMPerS, r.c.psi, r.pa, r.median(1)};
    }

    /** The piston's state reads back from its JSON as it was, mid-cycle. */
    @Test
    void thePistonReadsBack() throws Exception {
        Rig r = new Rig();
        r.sigmaFactor = 1.2;
        r.run(1.3);
        String json = r.c.toJson().toString();
        Caldera back = Caldera.fromJson(com.google.gson.JsonParser.parseString(json).getAsJsonObject());
        assertEquals(json, back.toJson().toString());
        assertEquals(r.c.dropM, back.dropM);
        assertEquals(r.c.psi, back.psi);
    }

    /**
     * In the plumbing: the body of {@code CalderaRingTest}'s plumbing case, drawn down while held until
     * the cascade linked a ring over it, then let go. Its block drops into it: each event comes with a
     * quake on the ring; what the block pressed out of the cells is stored elastically, so the magma the
     * volcano holds does not change.
     */
    @Test
    void thePlumbingDropsTheBlockAndKeepsItsBooks() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(80);
        Plumbing p = rig.plumbing;
        p.intrude(Plumbing.Intrusion.SILL, 1e8, 400);
        for (int i = 0; i < 400 && p.reservoirs().isEmpty(); i++) rig.tick(60);
        Reservoir r = p.reservoirs().get(0);
        assertTrue(p.holdPressure(r.id, -0.9 * r.lithostaticPa));
        for (int i = 0; i < 5; i++) rig.tick(60);
        Caldera c = p.caldera(r.id);
        assertNotNull(c);
        assertTrue(c.shape() != Caldera.Shape.NONE, "a ring or an arc links");
        assertTrue(c.sigmaPa() > 0, "the ring's normal stress: " + c.sigmaPa());
        p.drainEvents(e -> {});
        p.holdPressure(r.id, Double.NaN);
        // the hold drew it to where its gas fills it: let it be at a third of its lithostatic pressure under it
        r.settleAt(-r.lithostaticPa / 3);
        double held = p.heldM3(), excess = r.excessM3, before = r.overpressurePa();
        List<PlumbingEvent> drained = new ArrayList<>();
        for (int i = 0; i < 60; i++) p.stepCalderas(1, StepBudget.unlimited());
        p.drainEvents(drained::add);
        List<PlumbingEvent.CalderaSlip> slips = drained.stream().filter(PlumbingEvent.CalderaSlip.class::isInstance)
                .map(PlumbingEvent.CalderaSlip.class::cast).toList();
        System.out.printf("plumbing: %s of %d sectors, R %.0f m, L %.0f m, sigma %.3g MPa; drop %.2f m in %d events; excess %.3g -> %.3g m3, %.3g -> %.3g MPa%n", c.shape(),
                c.sectors(), c.roofRadiusM(), c.surfaceM() - c.roofM(), c.sigmaPa() / 1e6, c.dropM(), slips.size(), excess, r.excessM3, before / 1e6,
                r.overpressurePa() / 1e6);
        assertTrue(c.dropM() > 0, "the block dropped");
        assertTrue(!slips.isEmpty(), "in an event");
        PlumbingEvent.CalderaSlip s = slips.get(0);
        assertEquals(r.id, s.reservoirId());
        assertEquals(Math.PI * s.radiusM() * s.radiusM() * s.slipM(), s.volumeM3(), 1e-6 * s.volumeM3());
        assertTrue(drained.stream().anyMatch(e -> e instanceof PlumbingEvent.Quake q && q.event().momentNm() > 0
                && Math.abs(q.event().momentNm() - 3e9 * 2 * Math.PI * s.radiusM() * s.heightM() * s.arcShare() * s.slipM()) < 1e-6 * q.event().momentNm()),
                "a quake of the ring's moment");
        assertTrue(r.excessM3 > excess, "what the block pressed out is stored: the body's pressure rose");
        assertEquals(held, p.heldM3(), 1e-6 * held, "the magma held is the same");
    }
}
