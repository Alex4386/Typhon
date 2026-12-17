package me.alex4386.typhon.core.physics;

/**
 * The magma's pressure down a flowing conduit (Pa), by depth below the vent: what the groundwater pushes against where it
 * flows in ({@link Aquifer}).
 *
 * <p>{@link Conduit}'s flow is one lumped balance. The profile is built from that balance, not solved on its own:
 * <ul>
 * <li>Above the fragmentation level the gas carries the clasts. The pressure rises linearly from the vent's to the
 * fragmentation pressure: the mixture's weight, (1 − φf) ρ g, where the level is not cut short by the conduit's base.</li>
 * <li>Below it the magma is coherent. dP/dz = ρb(P) g + f: its bulk weight with the bubbles the water it still carries
 * has exsolved at that pressure, plus the flow's wall friction f, the lumped balance's driving pressure over the coherent
 * length. At the fragmentation level ρb is the mixture's, so the two parts join.</li>
 * </ul>
 * The lumped balance takes the coherent magma bubble-free; with its bubbles the profile hung from the vent stays under the
 * feed's pressure at the base (flag). Below the last point it is the feed's pressure.
 *
 * <p>A conduit that does not flow holds a static, bubble-free column on its feed; over the top of that column the conduit
 * is open to the vent's pressure (flag).
 */
public final class ConduitPressure {
    /** Steps the coherent part is integrated in (numerical, flagged). */
    static final int STEPS = 32;

    private final double[] depthM, pressurePa;
    private final double feedPa;

    private ConduitPressure(double[] depthM, double[] pressurePa, double feedPa) {
        this.depthM = depthM;
        this.pressurePa = pressurePa;
        this.feedPa = feedPa;
    }

    /**
     * A flowing conduit's profile.
     *
     * @param ventPa the pressure at the vent (the air's, and the water's over it)
     * @param feedPa the feed's pressure at the conduit's base
     * @param lengthM the conduit's length
     * @param fragmentationDepthM depth of the fragmentation level, 0 where the magma does not fragment
     * @param fragmentationPa the pressure there (the vent's where it does not fragment)
     * @param frictionPaPerM the coherent flow's wall friction per metre
     * @param densityKgPerM3 the melt's density, bubble-free
     * @param waterWt the water the magma carries up (wt%), what it exsolves bubbles from
     * @param rtJPerKg the water vapour's R T
     * @param fragmentationPorosity the gas share at which it fragments
     */
    static ConduitPressure flowing(double ventPa, double feedPa, double lengthM, double fragmentationDepthM, double fragmentationPa,
                                   double frictionPaPerM, double densityKgPerM3, double waterWt, double rtJPerKg, double fragmentationPorosity) {
        double g = Magma.GRAVITY, top = Math.clamp(fragmentationDepthM, 0, lengthM);
        double[] d = new double[STEPS + 2], p = new double[STEPS + 2];
        d[0] = 0;
        p[0] = ventPa;
        d[1] = top;
        p[1] = top > 0 ? fragmentationPa : ventPa;
        double h = (lengthM - top) / STEPS;
        for (int i = 1; i <= STEPS; i++) {
            // the midpoint rule (second order) on dP/dz = ρb(P) g + f
            double at = p[i], half = at + 0.5 * h * gradient(at, frictionPaPerM, densityKgPerM3, waterWt, rtJPerKg, fragmentationPorosity, g);
            d[i + 1] = top + i * h;
            p[i + 1] = at + h * gradient(half, frictionPaPerM, densityKgPerM3, waterWt, rtJPerKg, fragmentationPorosity, g);
        }
        return new ConduitPressure(d, p, feedPa);
    }

    /** A conduit that does not flow: its feed holds a bubble-free column up from the base; over it the vent's pressure. */
    static ConduitPressure standing(double ventPa, double feedPa, double lengthM, double densityKgPerM3) {
        double column = Math.max(0, (feedPa - ventPa) / (densityKgPerM3 * Magma.GRAVITY)), level = Math.max(0, lengthM - column);
        if (level >= lengthM) return new ConduitPressure(new double[] {0, lengthM}, new double[] {ventPa, ventPa}, feedPa);
        return new ConduitPressure(new double[] {0, level, lengthM}, new double[] {ventPa, ventPa, feedPa}, feedPa);
    }

    private static double gradient(double pressurePa, double friction, double density, double waterWt, double rt, double maxPorosity, double g) {
        double gas = Math.max(0, waterWt - Magma.waterSolubilityWt(pressurePa)) / 100;
        double porosity = Math.min(maxPorosity, Conduit.porosity(gas, density, rt, Math.max(1, pressurePa)));
        return (1 - porosity) * density * g + friction;
    }

    /** The magma's pressure at a depth below the vent (Pa). */
    public double pressurePa(double depth) {
        if (!(depth > 0)) return pressurePa[0];
        int n = depthM.length;
        if (depth >= depthM[n - 1]) return depth > depthM[n - 1] ? feedPa : pressurePa[n - 1];
        int i = 1;
        while (depthM[i] < depth) i++;
        double span = depthM[i] - depthM[i - 1];
        if (!(span > 0)) return pressurePa[i];
        return pressurePa[i - 1] + (pressurePa[i] - pressurePa[i - 1]) * (depth - depthM[i - 1]) / span;
    }

    /** The pressure at the vent (Pa). */
    public double ventPa() {
        return pressurePa[0];
    }
}
