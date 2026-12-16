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
 * <p>Charge comes with the ash: fracture and collision of silicate particles charge them (Cimarelli et
 * al. 2022; Smith et al. 2021: Sakurajima's plumes under 3 km, too warm for ice, flashed as their volume
 * flux grew). So the plume is charged at a rate set by the ash rate Ṁ the buoyant column carries, the
 * clasts under 2 mm of it ({@link #ASH_SIZE_M}; a fountain's lapilli do not count):
 * F(Ṁ) = F₀ (Ṁ / 1e6 kg/s)^b flashes a minute once steady, F₀ {@code lightning.flashes} and b
 * {@code lightning.flashExponent}. Both are fitted (flagged): F₀ to Augustine 2006 (about 408 flashes
 * for a 3-min explosion at about 1.4e6 kg/s, Thomas et al. 2010), b through Hunga 2022 (2615 flashes a
 * minute at 5e9 kg/s or more, Van Eaton et al. 2023, less the ice flashes below). b is under 1 because large
 * plumes make fewer, larger flashes per kg (Behnke &amp; Bruning 2014 at Redoubt; Hargie et al. 2019 at Kelud).
 * This is the plume phase of Behnke et al. 2012: charge carried up with the ash and sorted by size as it falls.
 *
 * <p>Ice charging adds to it where the column carries water into the mixed-phase cloud: collisions of graupel and
 * ice crystals in supercooled water, as in thunderstorms. Deierling et al. 2008 found total flashes linear in the
 * upward flux of ice crystals out of the charging zone, f = 1.18e-4 F_i − 14.8 a minute (F_i in kg/s, their
 * divergence estimate, which their own model check puts 1 to 2 orders below the true flux). Here F_i is
 * {@code lightning.iceShare} (0.01, the 2-order end: the column's water is more than its crystal flux) of the
 * water the buoyant column carries (its vapour and external water, all taken to freeze), counted only where
 * the column's top is colder than −20 °C (the top of Deierling's charging zone lies at
 * −15 to −30 °C; Woodhouse &amp; Behnke 2014 saw substantial ice and more lightning at Eyjafjallajökull with the top
 * below −20 °C). The intercept is left out: the flux hypothesis has none, and a negative one would be a threshold
 * no plume data sets. Both mechanisms charge the same stores.
 *
 * <p>Two stores per vent, counted in the flashes they will give:
 * <ul>
 * <li>A, charge rising with the ash: dA/dt = F(Ṁ) − A/t_r, t_r {@code lightning.riseTime};
 * <li>B, the charged plume: dB/dt = A/t_r − B/t_c, cleared by flashes over t_c {@code lightning.chargeLife}.
 * </ul>
 * Flashes are owed at B/t_c, strikes at {@code lightning.ground} of that. At a steady rate that is F(Ṁ);
 * after the vent stops it goes on (Augustine 2006: near-vent lightning 25–300 s after the onset, plume
 * lightning for 11 min after the explosion, Thomas et al. 2010; Redoubt 2009: flashes peaked about 5 min
 * after a 3-min explosion ended, Behnke &amp; Bruning 2014). Nothing is lost: A + B is what a stopped
 * vent still owes. Both stores are integrated exactly over each step for a constant Ṁ, so a tick of any
 * length owes the same. Thunder and flashes come before strikes because strikes are some 300 times
 * rarer, not by a rule.
 *
 * <p>Vent discharges are the near-vent mechanism, the explosive phase of Behnke et al. 2012: fragments charged
 * as they break leave the vent and spark at once, from the explosion's onset (Thomas et al. 2010; Smith et al.
 * 2021). They follow the
 * fragments thrown out, without the stores. A tick's discharges are one effect whose intensity is their number.
 *
 * <p>Whole flashes and strikes fire when owed reaches 1. Where: a point of the column's axis by
 * {@link StateHash#unit}, spread over the plume's radius there, or over the umbrella at and above its
 * base. Strikes take that point's column; the host's own rules (highest block, lightning rods) choose
 * within it. No dice.
 *
 * <p>Budget: O(1) per vent per tick, plus one hash per event. The effects of a tick are at most
 * {@link #MAX_EVENTS} per kind for the whole world, shared among the vents that owe whole events in
 * turn; what a vent owes beyond its share is merged into its effects, so nothing owed is dropped. A
 * stopped vent is let go once it cannot make a whole event of any kind any more: what its stores would
 * still owe is owed at once and, with its fractions, goes to the world's carry, which the next vent to
 * fire takes up. The state is not saved: a world that reopens starts with uncharged plumes, as the
 * umbrella's age does.
 */
public final class Lightning implements ColumnListener, ProductsEngine.Phase {
    /** Effects of one kind per world and tick at most; more are merged into these (presentation, not physics). */
    public static final int MAX_EVENTS = 16;
    /** The ash rate {@code lightning.flashes} is given at (kg/s): a unit, not a threshold. */
    public static final double REFERENCE_ASH_KG_PER_S = 1e6;
    /** Volcanic ash is tephra under 2 mm (the grain-size class; Fisher 1961; White &amp; Houghton 2006): only it charges the plume (flagged). */
    public static final double ASH_SIZE_M = 2e-3;
    /** Flashes a minute per kg/s of ice crystals leaving the charging zone, their estimate (Deierling et al. 2008, linear fit, r 0.93). */
    public static final double ICE_FLASHES_PER_MIN_PER_KG_S = 1.18e-4;
    /** Air at the column's top at or below −20 °C: the mixed-phase charging zone lies within the column (flagged). */
    public static final double ICE_TOP_K = 253.15;

    /** Hash streams of a position. */
    private static final int ALONG = 0, RADIUS = 1, ANGLE = 2;

    private static final class Vent {
        final long seed;
        int x, topY, z;
        /** Charge rising with the ash (A) and in the plume (B), counted in the flashes they will give. */
        double rising, charged;
        /** Owed flashes, strikes and vent discharges. */
        double flashes, strikes, sparks;
        /** The calibrations as the vent's volcano had them at its last step. */
        double flashRate, exponent, groundShare, riseS, lifeS, iceShare;
        /** The column the ice test was last made for, and whether its top is in the ice. */
        Column.Result iceColumn;
        boolean iceTop;
        /** The column last solved over the vent, its scale and umbrella: where events go after it stops too. */
        float[] centreline;
        double umbrellaRadiusM, umbrellaBaseM, metresPerBlock;
        /** Stepped by the plumbing this tick; given charge or discharges this tick; given neither in the tick last stepped. */
        boolean fed, charging, idle;
        int events;

        Vent(long seed) {
            this.seed = seed;
        }
    }

    private final Map<String, Vent> vents = new LinkedHashMap<>();
    private double lastClockS = Double.NaN;
    /** Fractions of flashes, strikes and vent discharges owed by vents let go; the next vent to fire takes them up. */
    private double carryFlashes, carryStrikes, carrySparks;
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
        v.flashRate = settings.get(Settings.LIGHTNING_FLASHES) / 60;
        v.exponent = settings.get(Settings.LIGHTNING_FLASH_EXPONENT);
        v.groundShare = settings.get(Settings.LIGHTNING_GROUND);
        v.riseS = settings.get(Settings.LIGHTNING_RISE_TIME);
        v.lifeS = settings.get(Settings.LIGHTNING_CHARGE_LIFE);
        v.iceShare = settings.get(Settings.LIGHTNING_ICE_SHARE);
        Column.Result col = out.column;
        if (col != null && col.topM() > 0 && out.ashKgPerS > 0) {
            v.centreline = col.centreline();
            v.umbrellaRadiusM = umbrellaRadiusM;
            v.umbrellaBaseM = col.buoyant() ? col.umbrellaBaseM() : Double.POSITIVE_INFINITY;
            v.metresPerBlock = scale.blocksToMetres(1);
        }
        // the ash the buoyant column carries: the clasts under 2 mm of what went up, less the share that collapsed
        double ash = 0;
        if (v.centreline != null && col != null && out.ashKgPerS > 0) {
            double solids = Math.max(0, out.columnKgPerS) * (1 - Math.clamp(out.exitGasFraction, 0, 1));
            ash = Math.min(out.ashKgPerS, solids * (1 - col.collapseShare()) * col.source().finerShare(ASH_SIZE_M));
        }
        double perS = ash > 0 ? v.flashRate * Math.pow(ash / REFERENCE_ASH_KG_PER_S, v.exponent) : 0;
        // ice charging: the water the buoyant column carries up, frozen where its top is above the −20 °C level
        if (col != null && col.topM() > 0) {
            if (col != v.iceColumn) {
                v.iceColumn = col;
                v.iceTop = col.air().temperatureK(col.topM()) <= ICE_TOP_K;
            }
            if (v.iceTop) {
                double water = (Math.max(0, out.columnGasKgPerS) + Math.max(0, out.columnSteamKgPerS) + Math.max(0, out.columnWaterKgPerS)) * (1 - col.collapseShare());
                perS += ICE_FLASHES_PER_MIN_PER_KG_S / 60 * v.iceShare * water;
            }
        }
        charge(v, perS, dtS);
        // the fragments the jet throws out: what the column carries up and what collapses from it
        double fragments = Math.max(0, out.columnKgPerS - out.columnFallKgPerS);
        double sparks = settings.get(Settings.LIGHTNING_VENT_SPARKS) * fragments * dtS;
        v.sparks += sparks;
        sparksTotal += sparks;
        v.fed = true;
        v.charging |= perS > 0 || sparks > 0;
    }

    /** Both stores of a vent charged at {@code perS} flashes a second for {@code dtS}, exactly; flashes and strikes owed for it. */
    private void charge(Vent v, double perS, double dtS) {
        double tr = v.riseS, tc = v.lifeS;
        if (Math.abs(tc - tr) < 1e-6 * tc) tc = tr * (1 + 1e-6); // the closed form below needs two different times
        double er = Math.exp(-dtS / tr), ec = Math.exp(-dtS / tc);
        double m = perS, a0 = v.rising, b0 = v.charged;
        // what A hands to B: A/t_r = m + k e^{-t/t_r}
        double k = a0 / tr - m;
        double fed = m * dtS + k * tr * (1 - er); // ∫A/t_r dt
        double beta = k / (1 / tc - 1 / tr);
        double b1 = m * tc + (b0 - m * tc - beta) * ec + beta * er;
        v.rising = m * tr + (a0 - m * tr) * er;
        v.charged = b1;
        double cleared = Math.max(0, fed - (b1 - b0)); // ∫B/t_c dt; the max only catches round-off
        double s = v.groundShare * cleared;
        v.flashes += cleared;
        v.strikes += s;
        flashesOwedTotal += cleared;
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
            v.idle = !v.charging;
            v.fed = v.charging = false;
            if (carrySparks > 0) {
                v.sparks += carrySparks;
                carrySparks = 0;
            }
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
            double restFlashes = v.rising + v.charged, restStrikes = v.groundShare * restFlashes;
            if (v.idle && v.flashes + restFlashes < 1 && v.strikes + restStrikes < 1 && v.sparks < 1) {
                // a stopped vent that cannot make a whole event any more: what its plume will still owe is owed now,
                // and with its fractions goes to the world's carry; where that makes a whole event, the vent stays to fire it
                flashesOwedTotal += restFlashes;
                strikesOwedTotal += restStrikes;
                v.rising = v.charged = 0;
                double f = v.flashes + restFlashes + carryFlashes, st = v.strikes + restStrikes + carryStrikes;
                double sp = v.sparks + carrySparks;
                if (sp >= 1 || v.centreline != null && (f >= 1 || st >= 1)) {
                    v.flashes = f;
                    v.strikes = st;
                    v.sparks = sp;
                    carryFlashes = carryStrikes = carrySparks = 0;
                } else {
                    carryFlashes = f;
                    carryStrikes = st;
                    carrySparks = sp;
                    it.remove();
                }
            }
        }
    }

    /** Flashes and strikes owed by vents let go, not fired yet. */
    public double carried() {
        return carryFlashes + carryStrikes;
    }

    /** Vent discharges owed by vents let go, not fired yet. */
    public double carriedSparks() {
        return carrySparks;
    }

    /** Flashes owed so far and those the charged plumes still hold: the same for any tick length and any time a vent is let go. */
    public double flashesOwed() {
        double sum = flashesOwedTotal;
        for (Vent v : vents.values()) sum += v.rising + v.charged;
        return sum;
    }

    /** Strikes owed so far and those the charged plumes still hold. */
    public double strikesOwed() {
        double sum = strikesOwedTotal;
        for (Vent v : vents.values()) sum += v.groundShare * (v.rising + v.charged);
        return sum;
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

    /** Flashes the charge over a vent will still give, 0 for none. */
    public double chargedFlashes(long uid, String vent) {
        Vent v = vents.get(uid + "/" + vent);
        return v == null ? 0 : v.rising + v.charged;
    }
}
