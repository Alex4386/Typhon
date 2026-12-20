package me.alex4386.typhon.core.water;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.platform.BlockKind;

/**
 * How fast the surface of a column takes in rain (products plan P26b, owner decision 2): the infiltration capacity that
 * rain must beat to run off, read by the lahars for runoff and by the groundwater for recharge, so both books use the same
 * number.
 *
 * <p>Fresh fine tephra is sealed by its own fine, laminated surface layer: 2–5 mm/h on the 1980 tephra of Mount St.
 * Helens, 4–7 mm/h a year later, 9–25 mm/h after twenty years (Collins &amp; Dunne 2019, read, after Leavesley et al. 1989
 * and Major &amp; Yamakoshi 2005). Its bulk hydraulic conductivity ({@link RockTable}, about 360 mm/h) stays the
 * groundwater's for the deposit as a whole. The capacity rises from {@link #FRESH_M_PER_S} toward
 * {@link #RECOVERED_M_PER_S} as {@code 1 − e^(−t/τ)}, τ {@link #RECOVERY_S} fitted to the one-year value (flag: the form is
 * chosen, the three points are measured).
 *
 * <p>Any other listed deposit takes in at its kind's conductivity; ground with no deposit at its surface kind's.
 */
public final class SurfaceInfiltration {
    private SurfaceInfiltration() {}

    /** Fresh fine tephra: 3.5 mm/h, the middle of the 2–5 mm/h measured in 1980 (flag). */
    public static final double FRESH_M_PER_S = 3.5e-3 / 3600;
    /** Recovered fine tephra: 17 mm/h, the middle of the 9–25 mm/h measured twenty years on (flag). */
    public static final double RECOVERED_M_PER_S = 17e-3 / 3600;
    /**
     * Time constant of the recovery (s): 6.2 years puts the capacity at 5.5 mm/h a year on, the middle of the 4–7 mm/h
     * measured in 1981, and at 16.4 mm/h after twenty years (flag).
     */
    public static final double RECOVERY_S = 6.2 * 365.25 * 86_400;

    /** Whether a deposit of this kind seals its surface while fresh: fine tephra. */
    public static boolean fine(BlockKind kind) {
        return kind == BlockKind.ASH;
    }

    /** Capacity (m/s) of fresh fine tephra {@code ageS} old. */
    public static double fineTephra(double ageS) {
        double t = Math.max(0, ageS);
        return RECOVERED_M_PER_S - (RECOVERED_M_PER_S - FRESH_M_PER_S) * Math.exp(-t / RECOVERY_S);
    }

    /**
     * Capacity (m/s) of a column whose ledger entry is {@code g} (null: none) at {@code nowS}; {@code groundMPerS} where no
     * layer is listed: the conductivity of the surface's own kind (NaN where not known).
     */
    public static double capacity(DepositGround.Column g, double nowS, double groundMPerS) {
        if (g == null || g.layers() == 0) return groundMPerS;
        BlockKind top = g.kind(0);
        if (fine(top)) return fineTephra(nowS - g.depositedAtS(0));
        double k = RockTable.hydraulicConductivity(top);
        return k > 0 ? k : groundMPerS;
    }

    /**
     * Capacity (m/s) of ground with no deposit listed, by its surface kind: its conductivity; NaN where the kind is no
     * rock to the fields (plants, snow, anything unknown), whose capacity is not known.
     */
    public static double ground(BlockKind kind) {
        double k = kind == null ? 0 : RockTable.hydraulicConductivity(kind);
        return k > 0 ? k : Double.NaN;
    }
}
