package me.alex4386.typhon.core.radiant;

import me.alex4386.typhon.core.deposit.DepositLedger;

/**
 * What radiant heat does to a player or a mob (products P29, step R3): the thermal dose of the flux on
 * its skin, the burn stage it has reached and the share of its health that goes. Pure, like
 * {@code products.Breathing}: the hosts keep one {@link Dose} per exposed entity, ask the
 * {@link RadiantField} for the flux once a second and apply the {@link Result}.
 *
 * <ul>
 * <li>Dose V = Σ q_skin^(4/3) Δt in TDU ((kW/m²)^(4/3) s), counted only while q_skin is above
 * {@link #NO_HARM_KW} (LaChance et al. 2009, eq. 5.1 and p. 7). The first look at or under it ends the
 * exposure: V goes back to 0, the harm done stays (no skin-cooling model; chosen).
 * <li>Δt is the world's physical clock between looks, capped at the clock of {@link #LOOK_TICKS}
 * ticks (chosen): an entity back after an absence gets no dose for the time it was away. One flux
 * sample stands for the whole step (flagged).
 * <li>Clothing: q_skin = q Σ share / AF, AF = 1.82 + 0.875 t, t in mm (Raj 2007, eq. 2). Each armour
 * piece counts as clothing {@link #ARMOUR_MM} thick over its share of the body (chosen: no source
 * maps Minecraft armour).
 * <li>Stages at the mean infrared doses of LaChance 2009 Table 5-3 (HSE CRR 129/1997): first degree
 * 105, second 290, third 1000 TDU. What each stage does in the game is a chosen mapping.
 * <li>Damage: no rolls. h(V) = min(1, P(V) / 0.5) with Eisenberg's death probit
 * Y = −14.9 + 2.56 ln V (Eisenberg et al. 1975, eq. 6-12) and P = Φ(Y − 5): an entity at full health
 * dies at the 50 % dose. Each look takes maxHealth · (h(V after) − h(V before)). Chosen mapping.
 * <li>Cue at q_skin ≥ {@link #CUE_KW} (NFPA 502 tenability, NAP 14562): in the look that first sees
 * it, before that look's dose.
 * </ul>
 * Mobs use the human values (no animal data, Cardoso 2025; chosen). Fire Resistance, fire-immune mobs
 * and creative or spectating players are left out by the hosts.
 */
public final class RadiantHarm {
    private RadiantHarm() {}

    /** No harm at or under this skin flux, even for long exposures (kW/m²; LaChance 2009, p. 7). */
    public static final double NO_HARM_KW = 1.6;
    /** The cue: NFPA 502's tenability limit for radiant heat on skin (kW/m², NAP 14562 ch. 3). */
    public static final double CUE_KW = 2.5;
    /** Mean infrared doses of first, second and third-degree burns (TDU; LaChance 2009 Table 5-3). */
    public static final double FIRST_DEGREE = 105, SECOND_DEGREE = 290, THIRD_DEGREE = 1000;
    /** Eisenberg 1975 death probit Y = A + B ln V, V in TDU (eq. 6-12; LaChance 2009 Table 5-5). */
    public static final double PROBIT_A = -14.9, PROBIT_B = 2.56;
    /** The death share at which an entity at full health has lost all of it: the 50 % dose. Chosen mapping. */
    public static final double FULL_HARM_P = 0.5;
    /** Attenuation of clothing t mm thick: AF = AF_0 + AF_PER_MM t (Raj 2007, eq. 2, 0.29–1.35 mm). */
    public static final double AF_0 = 1.82, AF_PER_MM = 0.875;
    /** Thickness one armour piece counts as (mm): the thickest clothing Raj tested. Chosen. */
    public static final double ARMOUR_MM = 1.35;
    /** Share of the body each armour piece covers: helmet, chest, legs, boots. Chosen. */
    public static final double HEAD_SHARE = 0.1, CHEST_SHARE = 0.4, LEGS_SHARE = 0.35, FEET_SHARE = 0.15;
    /** Server ticks of the hosts' look; the dose step is capped at the clock of this many ticks. Chosen. */
    public static final int LOOK_TICKS = 20;

    /** Burn stages, as {@link Result#stage()}. */
    public static final int NONE = 0, FIRST = 1, SECOND = 2, THIRD = 3;

    /** The attenuation factor of clothing {@code mm} thick (Raj 2007, eq. 2). */
    public static double attenuation(double mm) {
        return AF_0 + AF_PER_MM * mm;
    }

    /**
     * The share of the outside flux that reaches the skin under this armour: Σ share / AF over the four
     * parts, AF 1 where a part is bare.
     */
    public static double transmitted(boolean head, boolean chest, boolean legs, boolean feet) {
        double af = attenuation(ARMOUR_MM);
        return (head ? HEAD_SHARE / af : HEAD_SHARE) + (chest ? CHEST_SHARE / af : CHEST_SHARE)
                + (legs ? LEGS_SHARE / af : LEGS_SHARE) + (feet ? FEET_SHARE / af : FEET_SHARE);
    }

    /** The death probit's share for a dose (TDU): Φ(Y − 5). */
    public static double deathShare(double tdu) {
        if (!(tdu > 0)) return 0;
        double z = PROBIT_A + PROBIT_B * Math.log(tdu) - 5;
        return 0.5 * (1 + DepositLedger.erf(z / Math.sqrt(2)));
    }

    /** The share of full health a dose (TDU) has taken: min(1, P / {@link #FULL_HARM_P}). */
    public static double harm(double tdu) {
        return Math.min(1, deathShare(tdu) / FULL_HARM_P);
    }

    /** The burn stage a dose (TDU) has reached. */
    public static int stage(double tdu) {
        return tdu >= THIRD_DEGREE ? THIRD : tdu >= SECOND_DEGREE ? SECOND : tdu >= FIRST_DEGREE ? FIRST : NONE;
    }

    /** One entity's running exposure. Kept by the host while the entity is exposed. */
    public static final class Dose {
        /** Dose of this exposure (TDU). */
        public double tdu;
        /** The host's own mark: the pass this entity was last looked at in. */
        public long mark;
        double lastClockS = Double.NaN;
        long lastTick;
        boolean cued;
    }

    /**
     * What one look did. {@code cue}: the skin flux first reached {@link #CUE_KW} in this look (show it
     * before the damage). {@code stage}: the burn stage of the dose after this look. {@code harm}: the
     * share of the entity's full health to take now. {@code exposed}: false when the exposure ended
     * (the host may drop the dose).
     */
    public record Result(boolean cue, int stage, double harm, boolean exposed) {
        static final Result OUT = new Result(false, NONE, 0, false);
    }

    /**
     * A look at {@code clockS} (the world's physical clock) and server {@code tick}, with
     * {@code fluxWPerM2} outside the entity's clothing ({@link RadiantField.Flux#skinWPerM2()}) and
     * {@code transmitted} of it reaching the skin ({@link #transmitted}).
     */
    public static Result expose(Dose dose, double clockS, long tick, double fluxWPerM2, double transmitted) {
        double q = Math.max(0, fluxWPerM2) * Math.max(0, transmitted) / 1000; // kW/m² on the skin
        double dt = 0;
        if (dose.lastClockS == dose.lastClockS && tick > dose.lastTick && clockS > dose.lastClockS) {
            // the clock of at most LOOK_TICKS ticks: what the clock ran per tick since the last look
            dt = (clockS - dose.lastClockS) * Math.min(1, (double) LOOK_TICKS / (tick - dose.lastTick));
        }
        dose.lastClockS = clockS;
        dose.lastTick = tick;
        if (!(q > NO_HARM_KW)) {
            dose.tdu = 0;
            dose.cued = false;
            return Result.OUT;
        }
        boolean cue = q >= CUE_KW && !dose.cued;
        if (q >= CUE_KW) dose.cued = true;
        double before = harm(dose.tdu);
        dose.tdu += Math.pow(q, 4.0 / 3) * dt;
        return new Result(cue, stage(dose.tdu), Math.max(0, harm(dose.tdu) - before), true);
    }
}
