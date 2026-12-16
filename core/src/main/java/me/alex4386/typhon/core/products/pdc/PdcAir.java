package me.alex4386.typhon.core.products.pdc;

import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.products.AshAir;
import me.alex4386.typhon.core.products.Tephra;

/**
 * The ash a density current's surge leaves in the air near the ground (products plan P13d), for the ash fog and what
 * players breathe ({@link AshAir}, products plan P9). Pure.
 *
 * <ul>
 * <li>While the surge passes a cell: the particle concentration of its stratified profile ({@link Impact#surge}) at
 * {@link #EYE_HEIGHT_M}.</li>
 * <li>After it has passed: the suspension is left in still air and settles. Grains of one size all fall at w_t, so the
 * profile moves down unchanged, C(y, t) = C(y + w_t t, 0), and the air at a height is clear once the current's top has
 * fallen past it, (hs − y) / w_t after the end (a monodisperse suspension settling without turbulence: chosen, flag;
 * real ash is polydisperse and its finest part stays longer).</li>
 * <li>The suspension is taken at one size, its clast-mass-weighted diameter at the surge's peak, settling at its mean
 * terminal velocity there. Its extinction is that of grains much larger than the wavelength
 * ({@link AshAir#extinctionPerM}); it counts as PM10 only where its aerodynamic diameter is under 10 µm, and its
 * inhalable share is the convention's at that diameter ({@link AshAir#inhalable}).</li>
 * </ul>
 */
public final class PdcAir {
    /**
     * The height the fog is taken at (m): a standing player's eyes, vanilla's 1.62 blocks at 1 m a block (decision D6: a
     * player keeps their real body size). A presentation choice, flagged.
     */
    public static final double EYE_HEIGHT_M = 1.62;

    private PdcAir() {}

    /** Particles in the air (kg/m³) at a height (m) over a cell at a world time (s); 0 where the surge never came or has settled. */
    public static double ashKgPerM3(FieldView.Current c, double heightM, double atS) {
        Impact.Profile p = TreeFall.surge(c);
        if (p == null || !(atS >= c.surgeArrivalS())) return 0;
        double end = c.surgeEndS() == c.surgeEndS() ? c.surgeEndS() : c.surgeArrivalS();
        double y = heightM;
        if (atS > end) {
            if (!(c.settlingMPerS() > 0)) return 0;
            y += c.settlingMPerS() * (atS - end);
        }
        return y < p.topM() ? p.ashKgPerM3(y) : 0;
    }

    /** The world time (s) the air over a cell is clear of the surge's ash at a height: its top has settled past it. */
    public static double clearedS(FieldView.Current c, double heightM) {
        if (c == null || !(c.surgeSpeed() > 0)) return Double.NEGATIVE_INFINITY;
        double end = c.surgeEndS() == c.surgeEndS() ? c.surgeEndS() : c.surgeArrivalS();
        return c.settlingMPerS() > 0 ? end + Math.max(0, c.surgeThicknessM() - heightM) / c.settlingMPerS() : end;
    }

    /**
     * Adds the surge's ash at {@link #EYE_HEIGHT_M} over a cell at a time to an air sample laid out as {@link Tephra#air}
     * writes it: its mass, extinction, PM10 and inhalable parts. Nothing where there is none.
     */
    public static void add(FieldView.Current c, double atS, double[] sample) {
        if (c == null) return;
        double kg = ashKgPerM3(c, EYE_HEIGHT_M, atS);
        if (!(kg > 0)) return;
        double dp = c.surgeDiameterM(), rho = c.particleDensity();
        double aero = AshAir.aerodynamicM(dp, rho) * 1e6;
        sample[Tephra.AIR_KG] += kg;
        sample[Tephra.AIR_EXTINCTION] += AshAir.extinctionPerM(kg, dp, rho);
        if (aero < 10) sample[Tephra.AIR_PM10] += kg;
        sample[Tephra.AIR_INHALABLE] += kg * AshAir.inhalable(aero);
    }
}
