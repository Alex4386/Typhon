package me.alex4386.typhon.core.stress;

/**
 * The plane a dike's tip opens in (design, "Fracture comes from stress"; S8 step 3).
 *
 * <ul>
 *   <li><b>A new crack</b> opens normal to the least compressive stress σ3 and the dike rises in that
 *   plane (Anderson 1951; Maccaferri, Bonafede &amp; Rivalta 2011). It needs the magma at σ3 + T; that
 *   is the dike's own fracture criterion (K_I ≥ K_c at its tip), so it is not tested again here.</li>
 *   <li><b>A failed plane</b> in the way is taken instead when the magma pressure exceeds the normal
 *   stress on it (Delaney et al. 1986): it has no tensile strength left. So a dike follows a fault where
 *   one lies.</li>
 *   <li><b>Where σ3 is not resolved</b> the crack keeps its plane: nothing turns it. Two principal
 *   stresses that differ by less than the 0.01 MPa trigger floor of {@link Seismicity} count as
 *   equal (flagged, the same cited floor). Where σ2 and σ3 are equal, any plane that holds σ1 is
 *   normal to a least stress, and the one nearest the dike's own is taken.</li>
 * </ul>
 *
 * <p>Angles as {@link Failure} gives them: strike from +x towards +z, dip down to the right of the
 * strike, 0 to π/2.
 */
public final class DikePlane {
    private DikePlane() {}

    /** Stresses closer than this are not told apart (Pa): {@link Seismicity#TRIGGER_FLOOR_PA}. */
    static final double RESOLVED_PA = Seismicity.TRIGGER_FLOOR_PA;

    /**
     * @param stress total stress at the point the tip enters, without the dike's own term (tension positive)
     * @param magmaPa absolute pressure of the magma at the tip (Pa, compression positive)
     * @param failed the failed cell there, or null
     * @param strikeRad the dike's plane so far, kept where the stress does not decide
     * @return strike and dip (rad), and 1 in the third place when a failed plane was taken
     */
    public static double[] choose(StressTensor stress, double magmaPa, StressCells.Cell failed, double strikeRad, double dipRad) {
        double[] n = new double[3];
        if (failed != null && failed.damage > 0) {
            if (openingMarginPa(stress, magmaPa, failed) > 0) return new double[] {failed.strikeRad(), failed.dipRad(), 1};
        }
        double[] values = new double[3], vectors = new double[9];
        stress.principal(values, vectors);
        if (!(values[2] - values[0] >= RESOLVED_PA)) return new double[] {strikeRad, dipRad, 0};
        if (values[2] - values[1] >= RESOLVED_PA) {
            for (int i = 0; i < 3; i++) n[i] = vectors[6 + i];
        } else {
            // σ2 = σ3: the plane holds σ1; of those, the one nearest the dike's own (its normal less the part along σ1)
            double[] own = new double[3];
            Seismicity.normal(strikeRad, dipRad, own);
            double along = own[0] * vectors[0] + own[1] * vectors[1] + own[2] * vectors[2];
            for (int i = 0; i < 3; i++) n[i] = own[i] - along * vectors[i];
            double size = Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
            if (size < 1e-6) {
                // its own normal is σ1: the plane through σ1 and the vertical, the one most like a dike
                n[0] = vectors[1];
                n[1] = -vectors[0];
                n[2] = 0;
                size = Math.hypot(n[0], n[1]);
                if (size < 1e-6) {
                    for (int i = 0; i < 3; i++) n[i] = vectors[6 + i];
                    size = 1;
                }
            }
            for (int i = 0; i < 3; i++) n[i] /= size;
        }
        double[] sd = Failure.strikeDip(n);
        return new double[] {sd[0], sd[1], 0};
    }

    /**
     * How far the magma's pressure is over the normal stress on a failed plane (Pa): above 0 the magma
     * opens it (Delaney et al. 1986). NaN where the cell has not failed.
     *
     * @param stress total stress at the plane, tension positive; {@code magmaPa} compression positive
     */
    public static double openingMarginPa(StressTensor stress, double magmaPa, StressCells.Cell failed) {
        if (failed == null || failed.damage <= 0) return Double.NaN;
        double[] n = new double[3], t = new double[3];
        Seismicity.normal(failed.strikeRad(), failed.dipRad(), n);
        stress.traction(n, t);
        return magmaPa + (t[0] * n[0] + t[1] * n[1] + t[2] * n[2]);
    }

    /**
     * Horizontal move (blocks, x then z) of a tip that rises {@code riseM} up the dip of its plane:
     * against the dip direction, by the rise over tan(dip).
     */
    public static void upDip(double strikeRad, double dipRad, double riseM, double metresPerBlock, double[] out) {
        double run = riseM / Math.tan(dipRad) / metresPerBlock;
        if (!Double.isFinite(run)) run = 0;
        // the dip direction is (−sin s, −cos s) east, north: in blocks (−sin s, +cos s); up dip is the opposite
        out[0] = run * Math.sin(strikeRad);
        out[1] = -run * Math.cos(strikeRad);
    }
}
