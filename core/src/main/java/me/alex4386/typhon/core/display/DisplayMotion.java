package me.alex4386.typhon.core.display;

/**
 * Where a virtual display is: its position at a tick, with a velocity and a constant acceleration
 * (blocks, blocks per tick, blocks per tick²). The planner sends each player keyframes taken from it
 * ({@link #x(long)}), so a producer that can say where a display goes (a ballistic bomb) sets it once,
 * and one that cannot gives the position each time it changes, with no velocity.
 *
 * <p>A path ({@link #path}) is a flight worked out ahead: offsets from (x, y, z) at every tick from
 * {@code atTick}, x y z interleaved. After its last point the display stays there. A bomb with air drag
 * flies one: its acceleration is not constant.
 */
public record DisplayMotion(double x, double y, double z, double vx, double vy, double vz,
                            double ax, double ay, double az, long atTick, float[] path) {
    public DisplayMotion {
        if (path != null && (path.length < 3 || path.length % 3 != 0)) throw new IllegalArgumentException("a path is whole points");
    }

    public DisplayMotion(double x, double y, double z, double vx, double vy, double vz, double ax, double ay, double az, long atTick) {
        this(x, y, z, vx, vy, vz, ax, ay, az, atTick, null);
    }

    /** Standing still at (x, y, z). */
    public static DisplayMotion at(double x, double y, double z, long tick) {
        return new DisplayMotion(x, y, z, 0, 0, 0, 0, 0, 0, tick);
    }

    /** Along a path of offsets from (x, y, z), one point a tick from {@code tick}. */
    public static DisplayMotion path(double x, double y, double z, float[] path, long tick) {
        return new DisplayMotion(x, y, z, 0, 0, 0, 0, 0, 0, tick, path);
    }

    public boolean moving() {
        return path != null || vx != 0 || vy != 0 || vz != 0 || ax != 0 || ay != 0 || az != 0;
    }

    /** The point of the path at a tick, clamped to its ends. */
    private int point(long tick) {
        long k = Math.clamp(tick - atTick, 0, path.length / 3 - 1);
        return 3 * (int) k;
    }

    public double x(long tick) {
        if (path != null) return x + path[point(tick)];
        double t = tick - atTick;
        return x + vx * t + 0.5 * ax * t * t;
    }

    public double y(long tick) {
        if (path != null) return y + path[point(tick) + 1];
        double t = tick - atTick;
        return y + vy * t + 0.5 * ay * t * t;
    }

    public double z(long tick) {
        if (path != null) return z + path[point(tick) + 2];
        double t = tick - atTick;
        return z + vz * t + 0.5 * az * t * t;
    }
}
