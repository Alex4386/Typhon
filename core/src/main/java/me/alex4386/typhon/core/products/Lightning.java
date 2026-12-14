package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.StateHash;
import me.alex4386.typhon.core.geo.WorldEffect;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.plumbing.ColumnListener;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;

import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Volcanic lightning (products plan P2, owner decision D24): vent discharges, flashes in the plume and
 * strikes to the ground, from the ash the eruption column carries up.
 *
 * <p>Charge comes with the fragments (fracture and collision, Thomas et al. 2010; Cimarelli et al. 2022),
 * so every rate is tied to the ash. Two stores per vent, in kg of ash:
 * <ul>
 * <li>A, the ash rising in the column: dA/dt = Ṁ − A/t_r, with Ṁ the ash the buoyant column takes up
 * and t_r {@code lightning.riseTime};
 * <li>B, the charged plume: dB/dt = S − B/t_c, fed at S = (A + τ · max(0, dA/dt)) / t_r and cleared
 * over t_c {@code lightning.chargeLife}.
 * </ul>
 * Flashes and strikes are owed at yield · B / t_c. That is yield · Ṁ at a steady eruption, more while the
 * plume grows (Kelud 2014: the rate rose in the first 30–40 min and fell below 2 strokes a minute once
 * the rate was steady; Hargie et al. 2019), and it goes on after the vent stops (Augustine 2006: near-vent
 * lightning 25–300 s after the onset, plume lightning for 11 min after the explosion; Thomas et al.
 * 2010). Both stores are integrated exactly over each step for a constant Ṁ, so a tick of any length owes
 * the same. Thunder and flashes come before strikes because strikes are some 200 times rarer, not by a rule.
 *
 * <p>Vent discharges follow the fragments leaving the vent without delay: they start with the explosion
 * (Thomas et al. 2010). A tick's discharges are one effect whose intensity is their number.
 *
 * <p>Whole flashes and strikes fire when owed reaches 1. Where: a point of the column's axis by
 * {@link StateHash#unit}, spread over the plume's radius there, or over the umbrella at and above its
 * base. Strikes take that point's column; the host's own rules (highest block, lightning rods) choose
 * within it. No dice.
 *
 * <p>Budget: O(1) per vent per tick, plus one hash per event. A tick's events beyond {@link #MAX_EVENTS}
 * per vent and kind are merged into that many effects that stand for several each: nothing owed is dropped.
 * The state is not saved: a world that reopens starts with uncharged plumes, as the umbrella's age does.
 */
public final class Lightning implements ColumnListener, ProductsEngine.Phase {
    /** Effects of one kind per vent per tick at most; more are merged into these (presentation, not physics). */
    public static final int MAX_EVENTS = 16;

    /** Hash streams of a position. */
    private static final int ALONG = 0, RADIUS = 1, ANGLE = 2;

    private static final class Vent {
        final long seed;
        int x, topY, z;
        /** Ash rising in the column (A) and in the charged plume (B), kg. */
        double risingKg, chargedKg;
        /** Owed flashes and strikes, and the vent discharges of this tick. */
        double flashes, strikes, sparks;
        /** The calibrations as the vent's volcano had them at its last step. */
        double flashYield, groundYield, growthS, riseS, lifeS;
        /** The column last solved over the vent, its scale and umbrella: where events go after it stops too. */
        float[] centreline;
        double umbrellaRadiusM, umbrellaBaseM, metresPerBlock;
        boolean fed;
        int events;

        Vent(long seed) {
            this.seed = seed;
        }
    }

    private final Map<String, Vent> vents = new LinkedHashMap<>();
    private double lastClockS = Double.NaN;

    /** Totals since this was made: flashes, strikes and vent discharges owed (whole or not), for tests and books. */
    public double flashesOwedTotal, strikesOwedTotal, sparksTotal;
    /** Effects made since this was made, by kind. */
    public long flashEffects, strikeEffects, sparkEffects;

    /** Effects kept for a host that does not drain them (a test, a world without one); more are counted in {@link #dropped}. */
    public static final int MAX_PENDING = 4096;
    public long dropped;
    // effects made, waiting for the host
    private int effects;
    private byte[] effectKind = new byte[64];
    private int[] effectX = new int[64], effectY = new int[64], effectZ = new int[64];
    private float[] effectIntensity = new float[64];

    @Override
    public void step(long uid, String vent, int x, int topY, int z, VentOutput out, double umbrellaRadiusM, double dtS, GeoScale scale,
                     SettingsLayer settings) {
        if (!(dtS > 0)) return;
        String key = uid + "/" + vent;
        Vent v = vents.get(key);
        if (v == null) vents.put(key, v = new Vent(uid * 31 + vent.hashCode()));
        v.x = x;
        v.topY = topY;
        v.z = z;
        v.flashYield = settings.get(Settings.LIGHTNING_FLASHES);
        v.groundYield = settings.get(Settings.LIGHTNING_GROUND);
        v.growthS = settings.get(Settings.LIGHTNING_GROWTH);
        v.riseS = settings.get(Settings.LIGHTNING_RISE_TIME);
        v.lifeS = settings.get(Settings.LIGHTNING_CHARGE_LIFE);
        Column.Result col = out.column;
        if (col != null && col.topM() > 0 && out.ashKgPerS > 0) {
            v.centreline = col.centreline();
            v.umbrellaRadiusM = umbrellaRadiusM;
            v.umbrellaBaseM = col.buoyant() ? col.umbrellaBaseM() : Double.POSITIVE_INFINITY;
            v.metresPerBlock = scale.blocksToMetres(1);
        }
        double ash = v.centreline == null ? 0 : Math.max(0, out.ashKgPerS);
        charge(v, ash, dtS);
        // the fragments the jet throws out: what the column carries up and what collapses from it
        double fragments = Math.max(0, out.columnKgPerS - out.columnFallKgPerS);
        double sparks = settings.get(Settings.LIGHTNING_VENT_SPARKS) * fragments * dtS;
        v.sparks += sparks;
        sparksTotal += sparks;
        v.fed = true;
    }

    /** Both stores of a vent fed at {@code ashKgPerS} for {@code dtS}, exactly; flashes and strikes owed for it. */
    private void charge(Vent v, double ashKgPerS, double dtS) {
        double tr = v.riseS, tc = v.lifeS;
        if (Math.abs(tc - tr) < 1e-6 * tc) tc = tr * (1 + 1e-6); // the closed form below needs two different times
        double er = Math.exp(-dtS / tr), ec = Math.exp(-dtS / tc);
        double m = ashKgPerS, a0 = v.risingKg, b0 = v.chargedKg;
        // S(t) = Ṁ + k e^{-t/t_r}: dA/dt keeps its sign over the step
        double d = m - a0 / tr;
        double k = -d + v.growthS / tr * Math.max(0, d);
        double fed = m * dtS + k * tr * (1 - er); // ∫S dt
        double beta = k / (1 / tc - 1 / tr);
        double b1 = m * tc + (b0 - m * tc - beta) * ec + beta * er;
        v.risingKg = m * tr + (a0 - m * tr) * er;
        v.chargedKg = b1;
        double source = Math.max(0, fed - (b1 - b0)); // ∫B/t_c dt: kg of ash, as at a steady rate
        double f = v.flashYield * source, s = v.groundYield * source;
        v.flashes += f;
        v.strikes += s;
        flashesOwedTotal += f;
        strikesOwedTotal += s;
    }

    @Override
    public void step(double clockS, StepBudget budget) {
        double dt = Double.isNaN(lastClockS) ? 0 : Math.max(0, clockS - lastClockS);
        lastClockS = clockS;
        for (Iterator<Vent> it = vents.values().iterator(); it.hasNext(); ) {
            Vent v = it.next();
            budget.work(1);
            // a vent that did not erupt this tick: its charged ash only clears
            if (!v.fed && dt > 0) charge(v, 0, dt);
            v.fed = false;
            if (v.sparks >= 1) {
                double n = Math.floor(v.sparks);
                v.sparks -= n;
                emit(WorldEffect.VENT_SPARKS, v.x, v.topY, v.z, (float) n);
                sparkEffects++;
            }
            if (v.centreline != null && !budget.spent()) {
                v.flashes = fire(v, WorldEffect.FLASH, v.flashes, budget);
                v.strikes = fire(v, WorldEffect.STRIKE, v.strikes, budget);
            }
            if ((v.risingKg * (1 + v.growthS / v.riseS) + v.chargedKg) * Math.max(v.flashYield, v.groundYield) < 1e-3 && v.flashes < 1 && v.strikes < 1 && v.sparks < 1)
                it.remove(); // what is left would owe under a thousandth of an event: it goes, with the fractions owed
        }
    }

    /** Fires the whole events owed of a kind, merged into at most {@link #MAX_EVENTS} effects; returns what stays owed. */
    private double fire(Vent v, WorldEffect kind, double owed, StepBudget budget) {
        double whole = Math.floor(owed);
        if (whole < 1) return owed;
        int n = (int) Math.min(whole, MAX_EVENTS);
        double each = whole / n;
        float[] line = v.centreline;
        int points = line.length / 4;
        for (int i = 0; i < n; i++) {
            int seq = v.events++;
            double u = StateHash.unit(v.seed, v.x, seq, v.z, ALONG);
            int p = Math.min(points - 1, (int) (u * points));
            double dx = line[4 * p], dz = line[4 * p + 1], h = line[4 * p + 2], r = line[4 * p + 3];
            if (h >= v.umbrellaBaseM) r = Math.max(r, v.umbrellaRadiusM);
            double rho = r * Math.sqrt(StateHash.unit(v.seed, v.x, seq, v.z, RADIUS));
            double angle = 2 * Math.PI * StateHash.unit(v.seed, v.x, seq, v.z, ANGLE);
            double mpb = v.metresPerBlock;
            int x = (int) Math.floor(v.x + 0.5 + (dx + rho * Math.cos(angle)) / mpb);
            int z = (int) Math.floor(v.z + 0.5 + (dz + rho * Math.sin(angle)) / mpb);
            int y = kind == WorldEffect.STRIKE ? v.topY : v.topY + (int) Math.round(h / mpb);
            emit(kind, x, y, z, (float) each);
            if (kind == WorldEffect.STRIKE) strikeEffects++;
            else flashEffects++;
            budget.work(1);
        }
        return owed - whole;
    }

    private void emit(WorldEffect kind, int x, int y, int z, float intensity) {
        if (effects == MAX_PENDING) {
            dropped++;
            return;
        }
        int i = effects;
        if (i == effectX.length) {
            effectKind = Arrays.copyOf(effectKind, i * 2);
            effectX = Arrays.copyOf(effectX, i * 2);
            effectY = Arrays.copyOf(effectY, i * 2);
            effectZ = Arrays.copyOf(effectZ, i * 2);
            effectIntensity = Arrays.copyOf(effectIntensity, i * 2);
        }
        effectKind[i] = (byte) kind.ordinal();
        effectX[i] = x;
        effectY[i] = y;
        effectZ[i] = z;
        effectIntensity[i] = intensity;
        effects++;
    }

    /** Hands the effects made since the last call to a host, in the order they were made. */
    public void drainEffects(WorldEffect.Sink sink) {
        WorldEffect[] kinds = WorldEffect.values();
        for (int i = 0; i < effects; i++) sink.effect(kinds[effectKind[i]], effectX[i], effectY[i], effectZ[i], effectIntensity[i]);
        effects = 0;
    }

    /** Effects waiting for the host. */
    public int pendingEffects() {
        return effects;
    }

    /** Vents with charge or events owed. */
    public int vents() {
        return vents.size();
    }

    /** Ash rising and charged over a vent (kg), 0 for none. */
    public double chargedAshKg(long uid, String vent) {
        Vent v = vents.get(uid + "/" + vent);
        return v == null ? 0 : v.risingKg + v.chargedKg;
    }
}
