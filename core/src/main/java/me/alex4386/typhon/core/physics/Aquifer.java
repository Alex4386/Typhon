package me.alex4386.typhon.core.physics;

import java.util.Arrays;

/**
 * The saturated ground a conduit crosses, sampled by depth below the vent: what flows into the conduit and where.
 *
 * <p>Hvorslev's inflow into a cylinder of radius r over a length L is F K Δh, F = 2πL / asinh(L / 2r). The head
 * difference Δh is the aquifer's against the conduit's: (Pw − Pm) / ρw g, the water's pressure at that depth against the
 * magma's ({@link ConduitPressure}). In mass, ρw F K Δh = F K (Pw − Pm) / g. Where the magma's pressure is the higher,
 * nothing flows in; the water pushed out into the ground is left out (flag). Δh and K vary down the conduit: the inflow is
 * F(L) / L times the sum of K Δh dz over the samples that take water, L their summed length (flag: the shape factor of one
 * cylinder over samples that need not be next to each other).
 *
 * <p>Over the magma's level ({@link ConduitPressure#levelM}) the water flows in against what stands in the hole: the water there
 * at the table's head ({@link ConduitHole#porePa}), or the vent's pressure in an open, dry hole. It meets the magma at its
 * level.
 *
 * <p>An open conduit, its pressure the air's all the way down, takes what {@link #openInflowKgPerS} gives.
 *
 * @param depthM depth below the vent of each sample's middle (m)
 * @param lengthM each sample's length along the conduit (m)
 * @param conductivityMPerS the ground's hydraulic conductivity at each sample (m/s)
 * @param headM the water's head over each sample's middle (m): the table's height over it
 */
public record Aquifer(double[] depthM, double[] lengthM, double[] conductivityMPerS, double[] headM) {
    /** What flows into the conduit (kg/s) and the depth under the vent where it meets the magma (m; NaN where none flows). */
    public record Inflow(double kgPerS, double depthM) {
        public static final Inflow NONE = new Inflow(0, Double.NaN);
    }

    public int size() {
        return depthM.length;
    }

    /**
     * The water flowing into a conduit of radius {@code radiusM} whose magma stands at {@code magma}, and the depth where it
     * meets the magma: the mean by what each sample lets in of where its water meets it ({@link ConduitPressure#meetsAtM}: at
     * the sample, or at the magma's level where the sample lies over it). The air over the vent is at {@code airPa}.
     */
    public Inflow inflow(ConduitPressure magma, double radiusM, double airPa, double waterDensity) {
        if (!(radiusM > 0)) return Inflow.NONE;
        double sum = 0, length = 0, depth = 0;
        for (int i = 0; i < depthM.length; i++) {
            double w = weight(i, magma, airPa, waterDensity);
            if (!(w > 0)) continue;
            sum += w;
            length += lengthM[i];
            depth += w * (magma == null ? depthM[i] : magma.meetsAtM(depthM[i]));
        }
        if (!(sum > 0)) return Inflow.NONE;
        return new Inflow(shapePerLength(length, radiusM) * sum / Magma.GRAVITY, depth / sum);
    }

    /**
     * K (Pw − Pm) dz of sample {@code i} (Pa m²/s): its part of the inflow; 0 where the magma's pressure holds the water out.
     * With {@code magma} null the conduit is open at the air's pressure.
     */
    public double weight(int i, ConduitPressure magma, double airPa, double waterDensity) {
        double water = airPa + waterDensity * Magma.GRAVITY * headM[i];
        double held = magma == null ? airPa : magma.pressurePa(depthM[i]);
        double dp = water - held;
        return dp > 0 && conductivityMPerS[i] > 0 ? conductivityMPerS[i] * dp * lengthM[i] : 0;
    }

    /** The inflow into an open conduit (kg/s), its pressure the air's: what the ground would give with no magma holding it. */
    public double openInflowKgPerS(double radiusM, double waterDensity) {
        return inflow(null, radiusM, 0, waterDensity).kgPerS();
    }

    /** Hvorslev's shape factor over the length it acts on, F / L = 2π / asinh(L / 2r). */
    static double shapePerLength(double lengthM, double radiusM) {
        return 2 * Math.PI / asinhOf(lengthM / (2 * radiusM));
    }

    private static double asinhOf(double a) {
        return Math.log(a + Math.sqrt(1 + a * a));
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Aquifer a && Arrays.equals(depthM, a.depthM) && Arrays.equals(lengthM, a.lengthM)
                && Arrays.equals(conductivityMPerS, a.conductivityMPerS) && Arrays.equals(headM, a.headM);
    }

    @Override
    public int hashCode() {
        return ((Arrays.hashCode(depthM) * 31 + Arrays.hashCode(lengthM)) * 31 + Arrays.hashCode(conductivityMPerS)) * 31 + Arrays.hashCode(headM);
    }

    @Override
    public String toString() {
        return "Aquifer[" + depthM.length + " samples" + (depthM.length > 0 ? ", " + depthM[0] + "-" + depthM[depthM.length - 1] + " m" : "") + "]";
    }
}
