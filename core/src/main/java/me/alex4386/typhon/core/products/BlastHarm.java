package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.products.pdc.PdcHarm;
import me.alex4386.typhon.core.products.pdc.Walls;

/**
 * What an air blast ({@link BlastWave}) does to a player, a mob or a window (products plan P17d). Pure: no world, no
 * settings, no randomness. Glasstone &amp; Dolan 1977 (read, chapters 3, 5 and 12).
 *
 * <ul>
 * <li>Direct harm (Table 12.38): by the effective peak overpressure, in the open the incident overpressure plus the dynamic
 * pressure (§ 12.32: a body broadside to the wave; flag: one standing against a wall takes the reflected pressure, which is
 * not looked at). Lethality: threshold 40 psi, 50 % at 62, near 100 % at 92. The share of full health taken is read on
 * straight lines between them, without rolls (flag, as {@link PdcHarm}'s ramp). Eardrums (5 psi) and lungs (12 psi) below
 * the lethal range are not harm here (flag). These criteria are for fast-rising pulses of 0.1 s or more; shorter pulses
 * need more peak for the same harm (§ 12.37: 200–400 psi under a millisecond), so a small volcanic blast is taken as
 * harmful as a long one (flag: conservative).</li>
 * <li>The push (§§ 12.41–12.44): the blast wind drags the body. Its acceleration coefficient is drag × area / mass
 * ({@link PdcHarm#BODY_DRAG}, {@link PdcHarm#BODY_AREA_M2}, {@link PdcHarm#BODY_MASS_KG}), so it gains Cd A / m × ∫q dt.
 * The dynamic pressure's impulse is taken as the incident impulse × q/p (flag: the same pulse shape; Glasstone notes the
 * wind's positive phase is somewhat longer). A body never outruns the wind (§ 12.41): at most the peak wind.</li>
 * <li>Thrown against something hard (Table 12.49, total-body impact): lethality threshold 21 ft/s, 50 % at 54, near
 * 100 % at 138; mostly safe at 10. Read on straight lines as above. Tumbling over open ground (§ 12.50) is left to the
 * game.</li>
 * <li>The two act as independent causes: 1 − (1 − P_direct)(1 − P_impact) (as {@link PdcHarm#harm}).</li>
 * <li>Windows, doors and masonry ({@link Walls}): a face the front meets head on takes the reflected overpressure, any
 * other face the side-on (Glasstone Table 5.145: panels that do not face the burst need twice the side-on). Against the
 * same thresholds as the density currents' load ({@link Walls#breakPa}; glass 2.5 kPa, Spence et al. 2007) at the air's
 * temperature. Glasstone's 0.5–1 psi side-on for windows is 3.4–6.9 kPa reflected, about the same (flag: their long
 * nuclear pulses break glass at lower peaks than short ones).</li>
 * </ul>
 */
public final class BlastHarm {
    private BlastHarm() {}

    /** Pascals in a pound per square inch. */
    public static final double PSI = 6894.757;
    /** Metres a second in a foot a second. */
    public static final double FT_PER_S = 0.3048;
    /** Table 12.38, lethality from the effective peak overpressure (psi): threshold, 50 %, near 100 %. */
    public static final double LETHAL_PSI = 40, HALF_PSI = 62, ALL_PSI = 92;
    /** Table 12.38: eardrum rupture threshold and lung damage threshold (psi). Not harm here; for the record. */
    public static final double EARDRUM_PSI = 5, LUNG_PSI = 12;
    /** Table 12.49, total-body impact (ft/s): mostly safe, lethality threshold, 50 %, near 100 %. */
    public static final double SAFE_FT_S = 10, IMPACT_LETHAL_FT_S = 21, IMPACT_HALF_FT_S = 54, IMPACT_ALL_FT_S = 138;
    /** Air a window stands in when the blast passes (°C): as {@link PdcHarm#AMBIENT_C}. */
    public static final double AIR_C = PdcHarm.AMBIENT_C;

    /** Straight lines through (lo, 0), (mid, 0.5), (hi, 1); 0 below lo, 1 above hi. */
    static double ramp(double x, double lo, double mid, double hi) {
        if (!(x > lo)) return 0;
        if (x >= hi) return 1;
        return x <= mid ? 0.5 * (x - lo) / (mid - lo) : 0.5 + 0.5 * (x - mid) / (hi - mid);
    }

    /** The effective peak overpressure on a body in the open (Pa): incident plus dynamic (§ 12.32). */
    public static double effectivePa(BlastWave.Wave w) {
        return w.incidentPa() + w.dynamicPa();
    }

    /** The share of full health the overpressure takes (Table 12.38). */
    public static double direct(double effectivePa) {
        return ramp(effectivePa / PSI, LETHAL_PSI, HALF_PSI, ALL_PSI);
    }

    /** The speed (m/s) the blast wind gives a standing body, at most the wind's. */
    public static double pushMPerS(BlastWave.Wave w) {
        if (!(w.incidentPa() > 0) || !(w.impulsePaS() > 0)) return 0;
        double windImpulse = w.impulsePaS() * w.dynamicPa() / w.incidentPa();
        return Math.min(w.windMPerS(), PdcHarm.BODY_DRAG * PdcHarm.BODY_AREA_M2 / PdcHarm.BODY_MASS_KG * windImpulse);
    }

    /** The share of full health a body thrown against something hard at {@code speedMPerS} loses (Table 12.49). */
    public static double impact(double speedMPerS) {
        return ramp(speedMPerS / FT_PER_S, IMPACT_LETHAL_FT_S, IMPACT_HALF_FT_S, IMPACT_ALL_FT_S);
    }

    /** Two independent causes: 1 − (1 − a)(1 − b). */
    public static double combined(double a, double b) {
        return 1 - (1 - a) * (1 - b);
    }

    /**
     * What a blast does to a body.
     *
     * @param harm the share of full health to take now
     * @param pushMPerS the speed the wind gives it, away from the blast (m/s)
     */
    public record Result(double harm, double pushMPerS) {}

    /** The blast on a body; {@code blocked}: something hard stands right where the push throws it. */
    public static Result body(BlastWave.Wave w, boolean blocked) {
        double push = pushMPerS(w);
        double harm = combined(direct(effectivePa(w)), blocked ? impact(push) : 0);
        return new Result(harm, push);
    }

    /** The load on a face (Pa): the reflected overpressure where the front meets it head on, the side-on elsewhere. */
    public static double faceLoadPa(BlastWave.Wave w, boolean facing) {
        return facing ? w.reflectedPa() : w.incidentPa();
    }

    /** Whether a block of class {@code kind} ({@link Walls}) breaks under the blast on that face. */
    public static boolean breaks(int kind, BlastWave.Wave w, boolean facing) {
        return Walls.breaks(kind, faceLoadPa(w, facing), AIR_C);
    }
}
