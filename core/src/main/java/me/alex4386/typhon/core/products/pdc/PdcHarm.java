package me.alex4386.typhon.core.products.pdc;

import me.alex4386.typhon.core.field.FieldView;

/**
 * What a density current does to a player or a mob (products plan P13c): its heat and its ash as doses over the time the
 * entity spends in it, and the push of its flow. Pure, like {@code radiant.RadiantHarm}: the hosts keep one {@link Dose}
 * per entity in a passage, look once a second with the passage {@link FieldView} published there, and apply the
 * {@link Result}.
 *
 * <ul>
 * <li>Heat: dose D = Σ Δt / t_fatal(T), t_fatal = 1e8 T^−3.11 min, T in °C: the time at a constant air temperature that
 * kills half of those exposed (Spence et al. 2007, eq. 8, after Purser 2005). Fitted to indoor air up to about 350 °C
 * (their Fig. 5); hotter is an extrapolation (flag).
 * <li>Ash: dose A = Σ C Δt / (C_ref t_ref), C the volume concentration of ash breathed. Fine ash at about 0.001 for "a
 * couple of minutes" kills (Dellino et al. 2021, citing Baxter et al. 2017, not read): C_ref 0.001, t_ref 120 s,
 * <b>verify</b>. Their 0.001 is the current's mean over its height ("obtained by integrating the concentration profile
 * ... over flow height", Dellino et al. 2021, Results), so C is the surge's mean over its thickness too, not its Rouse
 * profile at the breathing height, which near the ground is many times the mean (flag: the dose is known only as a
 * depth mean). A respirator divides C by its particle factor ({@code products.Breathing}; flag: rated on fine dust,
 * not on hot ash). Concentration and time trade one for one (flag).
 * <li>Death share P = 0 below a dose of 0.5, D − 0.5 up to 1.5, 1 above (Spence et al. 2007, eqs. 9–11), applied
 * without rolls: the share of full health that has gone. The ash dose takes the same ramp (flag). The two act as
 * independent causes: 1 − (1 − P_heat)(1 − P_ash) (as Spence et al. 2007 combine failures, eq. 6; chosen).
 * <li>Where: a layer counts while it passes the cell (its arrival to its end) and reaches the entity's feet. Its
 * temperature is what the body is in; the hotter layer where both do. The ash is the surge's mean where its top is over
 * the breathing height, {@link #BREATHING_SHARE} of the body's height (chosen). In the dense layer the ash is its bulk:
 * clasts over the particle density, a buried entity breathes no air.
 * <li>Push: drag ½ ρ U² Cd A, the layer's mean load over the body's height ({@link Impact.Profile#loadPa}), on a body of
 * {@link #BODY_AREA_M2} and {@link #BODY_MASS_KG} (chosen, flag). The speed it adds in a look is a Δt, at most the
 * flow's speed at the body's middle: the larger of the two layers' pushes, along that layer's vector.
 * <li>A closed room (the host's enclosure check): its air follows the outside by single-zone mixing,
 * dT/dt = n (T_out − T), the same for the ash, n {@link #AIR_CHANGES_PER_HOUR} an hour, × {@link #ONSET_FACTOR} in the
 * first {@link #ONSET_S} s of the passage (Spence et al. 2007, sect. 4.2; their range is 4–10 an hour, flag). No push
 * inside. The room starts at {@link #AMBIENT_C} (flag) and is followed until its air is back near that. The dense
 * layer breaks into any room: in it a room is no refuge (flag; Spence et al. 2007 leave dense flows out as "highly
 * destructive").
 * <li>Δt is the world's physical clock between looks, capped at the clock of {@link #LOOK_TICKS} ticks, as for radiant
 * heat. Once nothing reaches the entity (and its room is clear), the doses go back to 0; the harm done stays.
 * </ul>
 */
public final class PdcHarm {
    private PdcHarm() {}

    /** t_fatal = A T^−B minutes, T in °C (Spence et al. 2007, eq. 8). */
    public static final double FATAL_A_MIN = 1e8, FATAL_B = 3.11;
    /** The death ramp's ends (Spence et al. 2007, eqs. 9–11). */
    public static final double RAMP_START = 0.5, RAMP_END = 1.5;
    /** The tolerance law was fitted up to about this temperature (°C; Spence et al. 2007, Fig. 5). Hotter: extrapolated. */
    public static final double FITTED_UP_TO_C = 350;
    /** Ash volume concentration and time that kill (Dellino et al. 2021 citing Baxter et al. 2017): <b>verify</b>. */
    public static final double ASPHYXIA_CONCENTRATION = 1e-3, ASPHYXIA_S = 120;
    /** Air changes an hour of a closed room, and the factor of the first two minutes (Spence et al. 2007, sect. 4.2). */
    public static final double AIR_CHANGES_PER_HOUR = 4, ONSET_FACTOR = 5, ONSET_S = 120;
    /** Air a room starts at, and the outside air once a current has passed (°C). Chosen. */
    public static final double AMBIENT_C = 20;
    /** A room counts as clear again within this much of {@link #AMBIENT_C} (°C) and under this ash. Chosen. */
    public static final double CLEAR_C = 1, CLEAR_CONCENTRATION = 1e-7;
    /** Breathing height as a share of the body's height. Chosen. */
    public static final double BREATHING_SHARE = 0.9;
    /** A standing adult: drag coefficient, frontal area (m²) and mass (kg). Chosen, flag. */
    public static final double BODY_DRAG = 1.2, BODY_AREA_M2 = 0.7, BODY_MASS_KG = 70;
    /** Server ticks of the hosts' look; the dose step is capped at the clock of this many ticks. As {@code RadiantHarm}. */
    public static final int LOOK_TICKS = 20;

    /** Minutes at a constant air temperature that kill half of those exposed (eq. 8); infinite at or below 0 °C. */
    public static double fatalMinutes(double tempC) {
        return tempC > 0 ? FATAL_A_MIN * Math.pow(tempC, -FATAL_B) : Double.POSITIVE_INFINITY;
    }

    /** The heat dose of {@code seconds} at {@code tempC}: Δt / t_fatal. */
    public static double heatDose(double tempC, double seconds) {
        return seconds > 0 ? seconds / 60 / fatalMinutes(tempC) : 0;
    }

    /** The ash dose of {@code seconds} at a volume concentration: C Δt / (C_ref t_ref). */
    public static double ashDose(double concentration, double seconds) {
        return seconds > 0 && concentration > 0 ? concentration * seconds / (ASPHYXIA_CONCENTRATION * ASPHYXIA_S) : 0;
    }

    /** The death share of a dose (eqs. 9–11). */
    public static double ramp(double dose) {
        return Math.clamp(dose - RAMP_START, 0, RAMP_END - RAMP_START);
    }

    /** The share of full health that heat and ash doses have taken: 1 − (1 − P_heat)(1 − P_ash). */
    public static double harm(double heat, double ash) {
        return 1 - (1 - ramp(heat)) * (1 - ramp(ash));
    }

    /** The drag of a layer on a body (N): ½ ρ U² Cd A with the layer's mean load over the body's height. */
    public static double dragN(Impact.Profile p, double feetM, double heightM) {
        return p.loadPa(feetM, feetM + Math.max(0, heightM)) * BODY_DRAG * BODY_AREA_M2;
    }

    /**
     * The room's air one step on: single-zone mixing toward the outside at n air changes a second over {@code dt}, × the
     * onset factor in the first {@link #ONSET_S} s after the current's arrival.
     */
    public static double mix(double inside, double outside, double dt, double sinceArrivalS) {
        double n = AIR_CHANGES_PER_HOUR / 3600 * (sinceArrivalS >= 0 && sinceArrivalS < ONSET_S ? ONSET_FACTOR : 1);
        return inside + (outside - inside) * (1 - Math.exp(-n * Math.max(0, dt)));
    }

    /**
     * The surge's ash by volume, its mean over its thickness: (ρs − ρg) / (ρp − ρg), the solver's depth average (the
     * mean of the Rouse profile where its C0 is below the lamina's cap, {@link Impact.Surge}). The quantity the ash dose's
     * reference is.
     */
    static double meanConcentration(FieldView.Current c) {
        double room = c.particleDensity() - c.gasDensity();
        return room > 0 ? Math.clamp((c.surgeDensity() - c.gasDensity()) / room, 0, 1) : 0;
    }

    /** One entity's running exposure. Kept by the host while the entity is in a passage or its room is not clear. */
    public static final class Dose {
        /** Heat and ash doses of this exposure. */
        public double heat, ash;
        /** The host's own mark: the pass this entity was last looked at in. */
        public long mark;
        /** The host's own: its last enclosure check's answer, and the pass it was made in (none yet: {@link Long#MIN_VALUE}). */
        public boolean enclosed;
        public long enclosedPass = Long.MIN_VALUE;
        /** The room's air (°C, volume concentration); NaN: not in a closed room. */
        double roomC = Double.NaN, roomAsh;
        double lastClockS = Double.NaN;
        long lastTick;
    }

    /**
     * Where the entity is. Heights in metres over the ground under it, at the scale the host gives a player's body
     * ({@code bombs.apparentHitArea}).
     *
     * @param feetM its feet over the ground (0 standing on it)
     * @param heightM its body's height
     * @param enclosed it is in a closed room (the host's enclosure check)
     * @param respiratorFactor the particle factor of what it wears on its face (1: none)
     * @param heatProof fire resistance or a fire-immune mob: no heat dose
     */
    public record Body(double feetM, double heightM, boolean enclosed, double respiratorFactor, boolean heatProof) {}

    /**
     * What one look did. {@code harm}: the share of the entity's full health to take now; {@code asphyxia}: the ash took
     * more of it than the heat; {@code pushX}, {@code pushZ}: speed (m/s) the flow adds; {@code bodyC} and
     * {@code ashConcentration}: what the body was in; {@code exposed}: false when the exposure ended (the host may drop the
     * dose).
     */
    public record Result(double harm, boolean asphyxia, double pushX, double pushZ, double bodyC, double ashConcentration, boolean exposed) {
        static final Result OUT = new Result(0, false, 0, 0, AMBIENT_C, 0, false);
    }

    /** Whether a layer that arrived at {@code arrivalS} and ended at {@code endS} passes at {@code clockS}. */
    static boolean passing(double arrivalS, double endS, double clockS) {
        return arrivalS == arrivalS && clockS >= arrivalS && clockS <= (endS == endS ? endS : arrivalS);
    }

    /**
     * A look at {@code clockS} (the world's physical clock) and server {@code tick}, in the passage {@code c} (null: none
     * published here).
     */
    public static Result expose(Dose dose, double clockS, long tick, FieldView.Current c, Body body) {
        double dt = 0;
        if (dose.lastClockS == dose.lastClockS && tick > dose.lastTick && clockS > dose.lastClockS) {
            // the clock of at most LOOK_TICKS ticks: what the clock ran per tick since the last look
            dt = (clockS - dose.lastClockS) * Math.min(1, (double) LOOK_TICKS / (tick - dose.lastTick));
        }
        dose.lastClockS = clockS;
        dose.lastTick = tick;
        double feet = Math.max(0, body.feetM()), top = feet + Math.max(0, body.heightM()), breath = feet + BREATHING_SHARE * Math.max(0, body.heightM());
        double outC = AMBIENT_C, outAsh = 0;
        boolean inDense = false, any = false;
        Impact.Profile push = null;
        double pushN = 0, pushVx = 0, pushVz = 0;
        if (c != null && passing(c.denseArrivalS(), c.denseEndS(), clockS) && feet < c.denseThicknessM()) {
            Impact.Profile p = TreeFall.dense(c);
            any = true;
            inDense = true;
            outC = Math.max(outC, c.denseC());
            if (breath < c.denseThicknessM())
                outAsh = Math.max(outAsh, c.particleDensity() > 0 ? Math.min(1, c.denseDensity() / c.particleDensity()) : 1);
            double n = dragN(p, feet, top - feet);
            if (n > pushN) {
                pushN = n;
                push = p;
                pushVx = c.denseX();
                pushVz = c.denseZ();
            }
        }
        if (c != null && passing(c.surgeArrivalS(), c.surgeEndS(), clockS) && feet < c.surgeThicknessM()) {
            Impact.Profile p = TreeFall.surge(c);
            if (p != null) {
                any = true;
                outC = Math.max(outC, c.surgeC());
                if (breath < c.surgeThicknessM()) outAsh = Math.max(outAsh, meanConcentration(c));
                double n = dragN(p, feet, top - feet);
                if (n > pushN) {
                    pushN = n;
                    push = p;
                    pushVx = c.surgeX();
                    pushVz = c.surgeZ();
                }
            }
        }
        double bodyC = outC, ash = outAsh;
        boolean room = body.enclosed() && !inDense;
        if (room) {
            if (!(dose.roomC == dose.roomC)) {
                dose.roomC = AMBIENT_C;
                dose.roomAsh = 0;
            }
            double since = c != null ? clockS - c.arrivalS() : Double.NaN;
            dose.roomC = mix(dose.roomC, outC, dt, since);
            dose.roomAsh = mix(dose.roomAsh, outAsh, dt, since);
            bodyC = dose.roomC;
            ash = dose.roomAsh;
        } else {
            dose.roomC = Double.NaN;
            dose.roomAsh = 0;
        }
        boolean roomClear = !room || Math.abs(dose.roomC - AMBIENT_C) < CLEAR_C && dose.roomAsh < CLEAR_CONCENTRATION;
        if (!any && roomClear) {
            dose.heat = 0;
            dose.ash = 0;
            dose.roomC = Double.NaN;
            dose.roomAsh = 0;
            return Result.OUT;
        }
        double heatBefore = ramp(dose.heat), ashBefore = ramp(dose.ash), before = harm(dose.heat, dose.ash);
        if (!body.heatProof()) dose.heat += heatDose(bodyC, dt);
        dose.ash += ashDose(ash / Math.max(1, body.respiratorFactor()), dt);
        double harm = Math.max(0, harm(dose.heat, dose.ash) - before);
        boolean asphyxia = ramp(dose.ash) - ashBefore > ramp(dose.heat) - heatBefore;
        double px = 0, pz = 0;
        double len = Math.hypot(pushVx, pushVz);
        if (!room && push != null && len > 0 && dt > 0) {
            double dv = Math.min(pushN / BODY_MASS_KG * dt, push.speedMPerS(0.5 * (feet + top)));
            px = dv * pushVx / len;
            pz = dv * pushVz / len;
        }
        return new Result(harm, asphyxia, px, pz, bodyC, ash, true);
    }

    /**
     * A speed (m/s) as blocks per tick at the world's scale (metres per block) and clock ({@code secondsPerTick}, the
     * world's {@code scale.time}), for a host's velocity. The push is harm: on the world clock, as the doses, not on the
     * drawing's ({@code display.pdcTimeScale}).
     */
    public static double blocksPerTick(double metresPerSecond, double metresPerBlock, double secondsPerTick) {
        return metresPerBlock > 0 && secondsPerTick > 0 ? metresPerSecond * secondsPerTick / metresPerBlock : 0;
    }
}
