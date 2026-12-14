package me.alex4386.typhon.core.display;

/**
 * Where a virtual display is: its position at a tick, with a velocity and a constant acceleration
 * (blocks, blocks per tick, blocks per tick²). The planner sends each player keyframes taken from it
 * ({@link #x(long)}), so a producer that can say where a display goes (a ballistic bomb) sets it once,
 * and one that cannot gives the position each time it changes, with no velocity.
 */
public record DisplayMotion(double x, double y, double z, double vx, double vy, double vz,
                            double ax, double ay, double az, long atTick) {
    /** Standing still at (x, y, z). */
    public static DisplayMotion at(double x, double y, double z, long tick) {
        return new DisplayMotion(x, y, z, 0, 0, 0, 0, 0, 0, tick);
    }

    public boolean moving() {
        return vx != 0 || vy != 0 || vz != 0 || ax != 0 || ay != 0 || az != 0;
    }

    public double x(long tick) {
        double t = tick - atTick;
        return x + vx * t + 0.5 * ax * t * t;
    }

    public double y(long tick) {
        double t = tick - atTick;
        return y + vy * t + 0.5 * ay * t * t;
    }

    public double z(long tick) {
        double t = tick - atTick;
        return z + vz * t + 0.5 * az * t * t;
    }
}
