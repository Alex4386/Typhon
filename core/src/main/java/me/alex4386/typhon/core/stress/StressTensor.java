package me.alex4386.typhon.core.stress;

/**
 * A stress tensor in Pa, on east, north and up axes (east is +x, north is −z, up is +y in blocks),
 * <b>tension positive</b>, as in Okada (1992): a lithostatic load is negative. Symmetric, so six
 * components.
 */
public final class StressTensor {
    public double ee, nn, uu, en, eu, nu;

    public StressTensor() {}

    public StressTensor(double ee, double nn, double uu, double en, double eu, double nu) {
        this.ee = ee;
        this.nn = nn;
        this.uu = uu;
        this.en = en;
        this.eu = eu;
        this.nu = nu;
    }

    public StressTensor set(StressTensor o) {
        ee = o.ee;
        nn = o.nn;
        uu = o.uu;
        en = o.en;
        eu = o.eu;
        nu = o.nu;
        return this;
    }

    public StressTensor clear() {
        ee = nn = uu = en = eu = nu = 0;
        return this;
    }

    public StressTensor add(StressTensor o) {
        ee += o.ee;
        nn += o.nn;
        uu += o.uu;
        en += o.en;
        eu += o.eu;
        nu += o.nu;
        return this;
    }

    /** Adds {@code s} to the three normal components. */
    public StressTensor addIsotropic(double s) {
        ee += s;
        nn += s;
        uu += s;
        return this;
    }

    /** Component i, j (0 east, 1 north, 2 up). */
    public double get(int i, int j) {
        if (i == j) return i == 0 ? ee : i == 1 ? nn : uu;
        int k = i + j;
        return k == 1 ? en : k == 2 ? eu : nu;
    }

    /** The traction on a plane of unit normal n into {@code out}: σ · n. */
    public void traction(double[] n, double[] out) {
        double a = ee * n[0] + en * n[1] + eu * n[2];
        double b = en * n[0] + nn * n[1] + nu * n[2];
        double c = eu * n[0] + nu * n[1] + uu * n[2];
        out[0] = a;
        out[1] = b;
        out[2] = c;
    }

    /** Size of the deviatoric part (Pa): the Frobenius norm of σ − tr(σ)/3 I. */
    public double deviatoricNorm() {
        double m = (ee + nn + uu) / 3, a = ee - m, b = nn - m, c = uu - m;
        return Math.sqrt(a * a + b * b + c * c + 2 * (en * en + eu * eu + nu * nu));
    }

    /**
     * Principal stresses, most compressive first, into {@code values}; the unit vector of each into
     * {@code vectors} (vector k is {@code vectors[3k .. 3k + 2]}, east, north, up). Jacobi rotations to
     * a relative off-diagonal of 1e-15: deterministic, no tolerance a caller has to know.
     */
    public void principal(double[] values, double[] vectors) {
        double[][] a = {{ee, en, eu}, {en, nn, nu}, {eu, nu, uu}};
        double[][] v = {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}};
        for (int sweep = 0; sweep < 50; sweep++) {
            double off = a[0][1] * a[0][1] + a[0][2] * a[0][2] + a[1][2] * a[1][2];
            double scale = a[0][0] * a[0][0] + a[1][1] * a[1][1] + a[2][2] * a[2][2] + off;
            if (off <= 1e-30 * scale || off == 0) break;
            for (int p = 0; p < 2; p++) {
                for (int q = p + 1; q < 3; q++) {
                    if (a[p][q] == 0) continue;
                    double theta = (a[q][q] - a[p][p]) / (2 * a[p][q]);
                    double t = Math.signum(theta) / (Math.abs(theta) + Math.sqrt(theta * theta + 1));
                    if (theta == 0) t = 1;
                    double c = 1 / Math.sqrt(t * t + 1), s = t * c;
                    for (int k = 0; k < 3; k++) {
                        double akp = a[k][p], akq = a[k][q];
                        a[k][p] = c * akp - s * akq;
                        a[k][q] = s * akp + c * akq;
                    }
                    for (int k = 0; k < 3; k++) {
                        double apk = a[p][k], aqk = a[q][k];
                        a[p][k] = c * apk - s * aqk;
                        a[q][k] = s * apk + c * aqk;
                    }
                    for (int k = 0; k < 3; k++) {
                        double vkp = v[k][p], vkq = v[k][q];
                        v[k][p] = c * vkp - s * vkq;
                        v[k][q] = s * vkp + c * vkq;
                    }
                }
            }
        }
        int[] order = {0, 1, 2};
        for (int i = 0; i < 2; i++)
            for (int j = i + 1; j < 3; j++)
                if (a[order[j]][order[j]] < a[order[i]][order[i]]) {
                    int t = order[i];
                    order[i] = order[j];
                    order[j] = t;
                }
        for (int k = 0; k < 3; k++) {
            int c = order[k];
            values[k] = a[c][c];
            for (int i = 0; i < 3; i++) vectors[3 * k + i] = v[i][c];
        }
    }

    @Override
    public String toString() {
        return String.format(java.util.Locale.ROOT, "[ee %.4g, nn %.4g, uu %.4g, en %.4g, eu %.4g, nu %.4g] Pa", ee, nn, uu, en, eu, nu);
    }
}
