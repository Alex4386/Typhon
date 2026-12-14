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
 * so every rate is tied to the ash. Two stores per vent:
 * <ul>
 * <li>A, the ash rising in the column (kg): dA/dt = Ṁ − A/t_r, with Ṁ the ash the buoyant column takes
 * up and t_r {@code lightning.riseTime};
 * <li>B, the charge of the plume, counted in kg of ash at the steady yield: dB/dt = S − B/t_c, fed at
 * S = (A + τ · max(0, dA/dt)) / t_r and cleared over t_c {@code lightning.chargeLife}. B is not a mass:
 * the growth term τ · dA/dt adds charge while the column grows (flag: a fit, see below).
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
 * <p>The growth term is a fit, flagged: τ was fitted to Kelud's rise over its first 30–40 min with an
 * assumed linear ramp of Ṁ, and at Augustine most of the fitted flashes come from it. A faster onset
 * owes more at once (a step to 1e8 kg/s owes some 150 strikes in its first five minutes); the max(0, ·)
 * keeps a waning column from taking charge away. Both wait for a charging model with a source.
 *
 * <p>Budget: O(1) per vent per tick, plus one hash per event. The effects of a tick are at most
 * {@link #MAX_EVENTS} per kind for the whole world, shared among the vents that owe whole events in
 * turn; what a vent owes beyond its share is merged into its effects, so nothing owed is dropped. A
 * vent whose charge has cleared hands its last fractions to the world's carry, which the next vent to
 * fire takes up.
 * The state is not saved: a world that reopens starts with uncharged plumes, as the umbrella's age does.
 */
public final class Lightning implements ColumnListener, ProductsEngine.Phase {
    /** Effects of one kind per world and tick at most; more are merged into these (presentation, not physics). */
    public static final int MAX_EVENTS = 16;
    /**
     * A vent is let go once what its stores would still owe is under this share of an event: its last
     * fractions go to the world's carry (numerical: bounds the vents kept, drops nothing).
     */
    static final double SETTLE_EVENTS = 1e-3;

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
    /** Fractions of flashes and strikes owed by vents let go; the next vent to fire takes them up. */
    private double carryFlashes, carryStrikes;
    /** Turns of the per-tick share of effects among the vents. */
    private long turn;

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
        // the vents with whole events to fire share this tick's effects, in turn
        int firing = 0;
        for (Vent v : vents.values()) {
            if (!v.fed && dt > 0) charge(v, 0, dt); // a vent that did not erupt this tick: its charge only clears
            v.fed = false;
            if (v.centreline == null) continue;
            if (carryFlashes > 0 || carryStrikes > 0) {
                v.flashes += carryFlashes;
                v.strikes += carryStrikes;
                carryFlashes = carryStrikes = 0;
            }
            if (v.flashes >= 1 || v.strikes >= 1) firing++;
        }
        int slot = 0;
        long first = firing > 0 ? Math.floorMod(turn, firing) : 0;
        turn++;
        for (Iterator<Vent> it = vents.values().iterator(); it.hasNext(); ) {
            Vent v = it.next();
            budget.work(1);
            if (v.sparks >= 1) {
                double n = Math.floor(v.sparks);
                v.sparks -= n;
                emit(WorldEffect.VENT_SPARKS, v.x, v.topY, v.z, (float) n);
                sparkEffects++;
            }
            if (v.centreline != null && (v.flashes >= 1 || v.strikes >= 1)) {
                // MAX_EVENTS shared among the firing vents: every vent gets its share, the remainder goes round in turn
                long place = Math.floorMod(slot++ - first, firing);
                int share = (int) (MAX_EVENTS / firing + (place < MAX_EVENTS % firing ? 1 : 0));
                if (share > 0 && !budget.spent()) {
                    v.flashes = fire(v, WorldEffect.FLASH, v.flashes, share, budget);
                    v.strikes = fire(v, WorldEffect.STRIKE, v.strikes, share, budget);
                }
            }
            double left = (v.risingKg * (1 + v.growthS / v.riseS) + v.chargedKg) * Math.max(v.flashYield, v.groundYield);
            if (left < SETTLE_EVENTS && v.flashes < 1 && v.strikes < 1 && v.sparks < 1) {
                // what is left would owe under a thousandth of an event: the vent goes, its fractions stay owed to the world;
                // where they make a whole event with the carry, the vent stays to fire it
                double f = v.flashes + carryFlashes, st = v.strikes + carryStrikes;
                if (f >= 1 || st >= 1) {
                    v.flashes = f;
                    v.strikes = st;
                    carryFlashes = carryStrikes = 0;
                } else {
                    carryFlashes = f;
                    carryStrikes = st;
                    it.remove();
                }
            }
        }
    }

    /** Flashes and strikes owed by vents let go, not fired yet. */
    public double carried() {
        return carryFlashes + carryStrikes;
    }

    /** Fires the whole events owed of a kind, merged into at most {@code most} effects; returns what stays owed. */
    private double fire(Vent v, WorldEffect kind, double owed, int most, StepBudget budget) {
        double whole = Math.floor(owed);
        if (whole < 1) return owed;
        int n = (int) Math.min(whole, most);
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
