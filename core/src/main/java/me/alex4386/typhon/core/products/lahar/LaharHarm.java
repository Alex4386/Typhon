package me.alex4386.typhon.core.products.lahar;

import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.products.pdc.PdcHarm;

/**
 * What a lahar does to a player or a mob (products plan P26f): the flow pushes it, and where the mud is over its breathing
 * height it drowns. Pure, like {@link PdcHarm}: the hosts keep one {@link Dose} per entity in a passage, look once a second
 * with the passage {@link FieldView.Mudflow} published at its column, and apply the {@link Result}. Always on (owner
 * decision 7 of P26): it is the flow's physics, not an effect.
 *
 * <ul>
 * <li>Depth at the body: the flow's peak thickness over the cell's ground, less the entity's feet over its column's
 * ground and a raised floor. A slab or stair floor keeps out the flow up to {@link #RAISED_FLOOR_M}: Rabaul's building
 * code raises floors "by 0.3 m or more to avoid tephra-related mudfill damage" (Blong 2000, as Spence et al. 2005, NHESS
 * 5:477, section 4, quote it; read). A slab or stair as that floor is a game choice (flag). Nothing reaches an entity the
 * mud does not reach; no knee-height threshold.
 * <li>Push: drag ½ ρ_m u² Cd A on the part of the body under the mud, A the body's frontal area times that part's
 * share of its height; ρ_m and u at the cell's peak dynamic pressure. The same body as {@link PdcHarm} (Cd, area, mass;
 * chosen, flag). The speed added in a look is the drag over the mass times Δt, at most the flow's speed. Buoyancy and the
 * feet's grip are left out (flag).
 * <li>Drowning: with the mud over {@link PdcHarm#BREATHING_SHARE} of the body's height the entity breathes none. It holds
 * its breath {@link #BREATH_S}, then loses {@link #DROWN_SHARE_PER_S} of its full health a second: vanilla's own air and
 * drowning, as a player meets them under water (flag: a game rule, not a physiology). Out of the mud its breath is back.
 * <li>Burial by the deposit is the ledger's: its blocks are written where the entity stands, and the host's own
 * suffocation applies.
 * <li>Δt is the world's physical clock between looks, capped at the clock of {@link PdcHarm#LOOK_TICKS} ticks, as for the
 * density currents.
 * </ul>
 */
public final class LaharHarm {
    private LaharHarm() {}

    /** A slab or stair floor keeps out the flow up to this depth (m): Rabaul's raised floor (Blong 2000 via Spence et al. 2005). */
    public static final double RAISED_FLOOR_M = 0.3;
    /** Breath held under the mud (s): vanilla's 300 ticks of air (flag: a game rule). */
    public static final double BREATH_S = 15;
    /** Share of full health lost a second once the breath is gone: vanilla's 2 of 20 a second under water (flag: a game rule). */
    public static final double DROWN_SHARE_PER_S = 0.1;

    /** One entity's running exposure, kept by the host while it is in a passage. */
    public static final class Dose {
        /** Breath left (s). */
        public double airS = BREATH_S;
        /** The host's own mark: the pass this entity was last looked at in. */
        public long mark;
        double lastClockS = Double.NaN;
        long lastTick;
    }

    /**
     * Where the entity is, in metres at the scale the host gives a body ({@code bombs.apparentHitArea}).
     *
     * @param feetM its feet over the ground of its column (0 standing on it)
     * @param heightM its body's height
     * @param raisedFloor it stands on a slab or stair floor
     */
    public record Body(double feetM, double heightM, boolean raisedFloor) {}

    /**
     * What one look did: {@code harm} the share of full health to take now (drowning); {@code pushX}, {@code pushZ} the
     * speed (m/s) the flow adds; {@code wetM} how deep the mud stands over the entity's feet; {@code submerged} whether it is
     * over its breathing height; {@code exposed} false once the mud does not reach it (the host may drop the dose).
     */
    public record Result(double harm, double pushX, double pushZ, double wetM, boolean submerged, boolean exposed) {
        static final Result OUT = new Result(0, 0, 0, 0, false, false);
    }

    /** The drag of the mud on the part of a body under it (N): ½ ρ u² Cd A (wet / height). */
    public static double dragN(double density, double speed, double wetM, double heightM) {
        if (!(wetM > 0) || !(heightM > 0)) return 0;
        double share = Math.min(1, wetM / heightM);
        return 0.5 * density * speed * speed * PdcHarm.BODY_DRAG * PdcHarm.BODY_AREA_M2 * share;
    }

    /** How deep the mud of {@code m} stands over a body's feet (m), its raised floor taken off; 0 where it does not reach. */
    public static double wetM(FieldView.Mudflow m, Body body) {
        if (m == null) return 0;
        return Math.max(0, m.depthM() - Math.max(0, body.feetM()) - (body.raisedFloor() ? RAISED_FLOOR_M : 0));
    }

    /** A look at {@code clockS} (the world's physical clock) and server {@code tick}, in the passage {@code m} (null: none). */
    public static Result expose(Dose dose, double clockS, long tick, FieldView.Mudflow m, Body body) {
        double dt = 0;
        if (dose.lastClockS == dose.lastClockS && tick > dose.lastTick && clockS > dose.lastClockS)
            dt = (clockS - dose.lastClockS) * Math.min(1, (double) PdcHarm.LOOK_TICKS / (tick - dose.lastTick));
        dose.lastClockS = clockS;
        dose.lastTick = tick;
        double wet = m != null && m.passing(clockS) ? wetM(m, body) : 0;
        if (!(wet > 0)) {
            dose.airS = BREATH_S;
            return Result.OUT;
        }
        double height = Math.max(0, body.heightM());
        boolean submerged = wet > PdcHarm.BREATHING_SHARE * height;
        double harm = 0;
        if (submerged) {
            double before = Math.max(0, -dose.airS);
            dose.airS -= dt;
            harm = (Math.max(0, -dose.airS) - before) * DROWN_SHARE_PER_S;
        } else {
            dose.airS = BREATH_S;
        }
        double px = 0, pz = 0, u = Math.hypot(m.x(), m.z());
        if (u > 0 && dt > 0) {
            double dv = Math.min(dragN(m.density(), u, wet, height) / PdcHarm.BODY_MASS_KG * dt, u);
            px = dv * m.x() / u;
            pz = dv * m.z() / u;
        }
        return new Result(Math.min(1, harm), px, pz, wet, submerged, true);
    }
}
