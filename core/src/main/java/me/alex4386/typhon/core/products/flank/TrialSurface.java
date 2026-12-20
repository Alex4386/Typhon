package me.alex4386.typhon.core.products.flank;

/**
 * One spherical trial surface and what {@link Bishop3D} found for it (products plan P22a). Mutable and reused: set the
 * sphere and the options, solve, read the result.
 *
 * <p>The trial mass is the ground above the lower half of the sphere (Scoops3D, sec. 2.1). It rotates about a
 * horizontal axis through the centre, normal to the slip direction.
 */
public final class TrialSurface {
    /** F of a surface whose iteration did not converge (Scoops3D's marker, sec. 2.3.2). */
    public static final double NOT_CONVERGED = 111;
    /** The largest F reported; also F of a mass with no driving moment (Scoops3D sec. 2.5). */
    public static final double F_MAX = 100;

    // ---- input ----
    /** The sphere's centre (m). */
    public double cx, cy, cz;
    /** The sphere's radius (m). */
    public double radius;
    /** Pseudo-static horizontal quake coefficient k_eq (fraction of g), in the slip direction; 0 for none. */
    public double kEq;
    /** Extra slip directions on each side of the fall direction (Scoops3D's option, sec. 2.1); 0 for the fall direction alone. */
    public int sideDirections;
    /** Angle between those directions (radians). */
    public double sideStepRad = Math.toRadians(5);

    // ---- result ----
    /** Bishop's simplified F in the slip direction that gave the lowest one; NaN when the sphere holds no mass. */
    public double f;
    /** The Ordinary (Fellenius) F in that direction. */
    public double fOrdinary;
    /** Whether Bishop's iteration converged in that direction. */
    public boolean converged;
    /** Volume of the trial mass (m³). */
    public double volume;
    /** Area of the slip surface (m²). */
    public double area;
    /** Weight of the trial mass (N). */
    public double weight;
    /** Azimuth of slip (radians, counter-clockwise from +x) and the overall fall direction of the mass. */
    public double slipDirection, fallDirection;
    /** Active columns in the mass, and how many of them are partial. */
    public int columns, partialColumns;

    public TrialSurface sphere(double cx, double cy, double cz, double radius) {
        this.cx = cx;
        this.cy = cy;
        this.cz = cz;
        this.radius = radius;
        return this;
    }

    void clearResult() {
        f = fOrdinary = Double.NaN;
        converged = false;
        volume = area = weight = 0;
        slipDirection = fallDirection = Double.NaN;
        columns = partialColumns = 0;
    }
}
