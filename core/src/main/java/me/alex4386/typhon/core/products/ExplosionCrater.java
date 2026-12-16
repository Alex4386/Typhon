package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.water.Groundwater;

/**
 * The crater of a vent's discrete subsurface explosions (products plan P14b; P17 reuses it). One per
 * vent: it keeps the crater's radius at the original ground and the depth of its floor below it, and
 * works out what each explosion does to it.
 *
 * <p>Scaled depth: d̄ = d / E^(1/3), d the explosion's depth below the nearest surface, which is the
 * crater's floor (Sonder et al. 2022, read). Single-blast scaled radius r̄(d̄): Sonder, Graettinger &amp;
 * Valentine 2015's fit as Sonder et al. 2022 print it (eq. 11; Sonder 2015 itself **verify**), a
 * parabola from r̄0 at the surface to r̄max at d̄opt, then a decay. The PDF text lost the parabola's
 * sign; it is put back so that r̄(0) = r̄0. The fit is for chemical charges in unconsolidated
 * aggregate, metres wide; it is applied at volcanic scale (flag). Its largest crater, 2 r̄max E^(1/3) =
 * 0.015 E^(1/3) across, agrees with Goto et al. 2001's 0.014 E^(1/3) (quoted by Valentine et al. 2017,
 * read). Past d̄ = 8e-3 the explosion is contained: no ejecta (Graettinger et al. 2014, read).
 *
 * <p>Shape: a cone, its radius r̄(d̄) E^(1/3), its depth at the middle that of the explosion or the
 * walls' angle of repose ({@link Groundwater#CRATER_WALL_RAD}) from the rim, whichever is less. The
 * crater only grows: an explosion whose crater is no wider than the one there digs nothing (flag: the
 * many-blast limit r∞ of Sonder et al. 2015 is not read; Sonder 2022 eq. 24 gives it as about 1.49
 * times one blast's). A wider one is deeper at the middle too, so the old cone lies inside the new
 * one, and what it digs is the room between them.
 */
public final class ExplosionCrater {
    /** Sonder et al. 2015's fit (Sonder 2022 eq. 11): optimal scaled depth, largest and surface scaled radius (m J^-1/3), decay (m² J^-2/3). */
    public static final double D_OPT = 3.85e-3, R_MAX = 7.51e-3, R_ZERO = 2.38e-3, B = 1.72e-5;
    /** Scaled depth from which an explosion is contained: no crater, no ejecta (m J^-1/3; Graettinger et al. 2014). */
    public static final double CONTAINED = 8e-3;
    /** The crater's walls: the angle of repose ({@link Groundwater#CRATER_WALL_RAD}, 35°). */
    public static final double WALL_TAN = Math.tan(Groundwater.CRATER_WALL_RAD);

    /** Radius at the original ground (m) and depth of the floor below it (m) of the crater now; 0 for none. */
    public double radiusM, depthM;

    /** Single-blast scaled crater radius (m J^-1/3) at scaled depth {@code dBar} (m J^-1/3); r̄0 above the ground. */
    public static double scaledRadius(double dBar) {
        if (!(dBar > 0)) return R_ZERO;
        if (dBar <= D_OPT) {
            double s = dBar / D_OPT - 1;
            return R_MAX - (R_MAX - R_ZERO) * s * s;
        }
        double s = (dBar - D_OPT) * R_MAX / B;
        return R_MAX / Math.sqrt(1 + s * s);
    }

    /** Scaled depth d / E^(1/3) (m J^-1/3). */
    public static double scaledDepth(double depthM, double energyJ) {
        return depthM / Math.cbrt(energyJ);
    }

    /**
     * One explosion's energy (J): the work of the magma in one conduit diameter, ρ π r² 2r times the work
     * per kg of the magma the water meets (flag: the size of one explosion is not given by the papers
     * read; Valentine et al. 2014 find most 1e9–1e12 J, Graettinger &amp; Valentine 2017 read).
     *
     * @param workJPerKg the wet magma's work per kg, η(R*) C_m (T_m − T_w) ({@code wetWorkW / wetKgPerS})
     */
    public static double eventEnergyJ(double radiusM, double densityKgPerM3, double workJPerKg) {
        return densityKgPerM3 * Math.PI * radiusM * radiusM * 2 * radiusM * workJPerKg;
    }

    /**
     * What one explosion did.
     *
     * @param explosionDepthM depth of the explosion below the original ground (m)
     * @param depthM its depth below the crater's floor (m), the depth it is scaled by
     * @param scaledDepth d̄ (m J^-1/3)
     * @param energyJ its energy
     * @param radiusM its crater's radius at the original ground (m); 0 where it is contained
     * @param coneDepthM its cone's depth at the middle below the original ground (m); 0 where it is contained
     * @param oldRadiusM the crater's radius before it (m)
     * @param oldDepthM the crater's floor before it, below the original ground (m)
     * @param dugM3 the room it dug: its cone less the old one, 0 where it was no wider
     * @param contained whether it stayed underground: breccia from the floor down to it, nothing thrown
     */
    public record Blast(double explosionDepthM, double depthM, double scaledDepth, double energyJ, double radiusM, double coneDepthM,
                        double oldRadiusM, double oldDepthM, double dugM3, boolean contained) {
        /** Whether it dug: its crater is wider than the one before. */
        public boolean grew() {
            return dugM3 > 0;
        }

        /** Top of the breccia a contained explosion leaves, below the original ground (m): the crater's floor. */
        public double brecciaTopDepthM() {
            return contained ? oldDepthM : 0;
        }

        /** Bottom of that breccia (m below the original ground): the explosion. */
        public double brecciaBottomDepthM() {
            return contained ? explosionDepthM : 0;
        }
    }

    /**
     * An explosion of {@code energyJ} at {@code explosionDepthM} below the original ground: what it does,
     * and the crater after it. One above the crater's floor is at the floor (the open crater is air).
     */
    public Blast blast(double explosionDepthM, double energyJ) {
        double at = Math.max(Math.max(0, explosionDepthM), depthM);
        double d = at - depthM, dBar = scaledDepth(d, energyJ);
        double oldR = radiusM, oldH = depthM;
        if (dBar >= CONTAINED) return new Blast(at, d, dBar, energyJ, 0, 0, oldR, oldH, 0, true);
        double r = scaledRadius(dBar) * Math.cbrt(energyJ);
        double h = Math.min(at, r * WALL_TAN);
        if (!(r > oldR)) return new Blast(at, d, dBar, energyJ, r, h, oldR, oldH, 0, false);
        // the old cone, its walls no steeper than the repose, lies inside the new one: the room between is what is dug
        double dug = Math.max(0, Math.PI / 3 * (r * r * h - oldR * oldR * oldH));
        radiusM = r;
        depthM = Math.max(oldH, h);
        return new Blast(at, d, dBar, energyJ, r, h, oldR, oldH, dug, false);
    }

    /** How far below the ground a column at {@code r} (m) from the middle is dug by a cone of radius {@code radius} and depth {@code depth}. */
    public static double coneM(double r, double radius, double depth) {
        return radius > 0 && r < radius ? depth * (1 - r / radius) : 0;
    }
}
