package me.alex4386.typhon.core.stress;

/**
 * A value with its first derivatives along the three coordinates of the point it was computed at
 * (forward-mode differentiation). The elastic solutions here are written as displacements, from the
 * papers' displacement tables; carrying the derivatives through the same expressions gives the exact
 * strain without writing out the papers' derivative tables a second time.
 */
final class Dual {
    final double v, x, y, z;

    Dual(double v, double x, double y, double z) {
        this.v = v;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    static Dual constant(double v) {
        return new Dual(v, 0, 0, 0);
    }

    /** The coordinate {@code axis} (0, 1, 2) at {@code v}. */
    static Dual variable(double v, int axis) {
        return new Dual(v, axis == 0 ? 1 : 0, axis == 1 ? 1 : 0, axis == 2 ? 1 : 0);
    }

    Dual plus(Dual o) {
        return new Dual(v + o.v, x + o.x, y + o.y, z + o.z);
    }

    Dual plus(double c) {
        return new Dual(v + c, x, y, z);
    }

    Dual minus(Dual o) {
        return new Dual(v - o.v, x - o.x, y - o.y, z - o.z);
    }

    Dual minus(double c) {
        return new Dual(v - c, x, y, z);
    }

    Dual times(Dual o) {
        return new Dual(v * o.v, x * o.v + v * o.x, y * o.v + v * o.y, z * o.v + v * o.z);
    }

    Dual times(double c) {
        return new Dual(v * c, x * c, y * c, z * c);
    }

    Dual over(Dual o) {
        double q = v / o.v, i = 1 / o.v;
        return new Dual(q, (x - q * o.x) * i, (y - q * o.y) * i, (z - q * o.z) * i);
    }

    Dual negate() {
        return new Dual(-v, -x, -y, -z);
    }

    Dual inverse() {
        double i = 1 / v, d = -i * i;
        return new Dual(i, x * d, y * d, z * d);
    }

    Dual square() {
        return times(this);
    }

    Dual sqrt() {
        double s = Math.sqrt(v), d = 0.5 / s;
        return new Dual(s, x * d, y * d, z * d);
    }

    Dual log() {
        double d = 1 / v;
        return new Dual(Math.log(v), x * d, y * d, z * d);
    }

    /**
     * atan(n / d), 0 where d is 0 (the value the dislocation tables take on the plane, where the four
     * corner terms cancel), with the derivative of the ratio form, which stays finite there.
     */
    static Dual atanRatio(Dual n, Dual d) {
        double value = d.v == 0 ? 0 : Math.atan(n.v / d.v), s = n.v * n.v + d.v * d.v;
        if (s == 0) return constant(value);
        return new Dual(value, (d.v * n.x - n.v * d.x) / s, (d.v * n.y - n.v * d.y) / s, (d.v * n.z - n.v * d.z) / s);
    }
}
