package me.alex4386.typhon.core.physics;

/**
 * The slots of a fissure along its strike, for the conduit to solve each as a slot of its own (Wilson &amp; Head 1981:
 * a rectangular fissure of width 2r and length L, friction f = 24 / Re + K on the half width). A shape: its widths are
 * scaled together to the conductance of a pipe of the radius asked for ({@link #widthsAt}), so a search over a radius
 * searches over the same fissure opened wider or narrower.
 *
 * @param lengthsM each slot's length along the strike (m)
 * @param widthsM each slot's full width (m), as laid out
 * @param fluidity each slot's magma viscosity over the feed's, inverted (1 as hot as it came; the slot's own cooling)
 */
public record Fissure(double[] lengthsM, double[] widthsM, double[] fluidity) {
    public Fissure {
        if (lengthsM.length != widthsM.length || widthsM.length != fluidity.length) throw new IllegalArgumentException("one length, width and fluidity a slot");
    }

    public int size() {
        return lengthsM.length;
    }

    /** Active length along the strike (m): the sum of the slots. */
    public double lengthM() {
        double l = 0;
        for (double s : lengthsM) l += s;
        return l;
    }

    /** Σ l w³ (η / η_i) of the slots as laid out: their laminar conductance times 12 per unit viscosity. */
    public double conductance() {
        double sum = 0;
        for (int i = 0; i < lengthsM.length; i++) sum += lengthsM[i] * widthsM[i] * widthsM[i] * widthsM[i] * fluidity[i];
        return sum;
    }

    /**
     * The widths that give the slots the laminar conductance of a pipe of {@code radiusM}: all scaled by the cube root of
     * π r⁴ / 8 over Σ l w³ (η / η_i) / 12 (Poiseuille in a pipe and in a slot). The fissure a conduit carries is laid out
     * so, so its own widths come back.
     */
    public double[] widthsAt(double radiusM) {
        double sum = conductance(), k = sum > 0 && radiusM > 0 ? Math.cbrt(1.5 * Math.PI * Math.pow(radiusM, 4) / sum) : 0;
        double[] w = new double[widthsM.length];
        for (int i = 0; i < w.length; i++) w[i] = widthsM[i] * k;
        return w;
    }
}
