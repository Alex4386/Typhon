package me.alex4386.typhon.fabric.client;

import me.alex4386.typhon.core.visual.VentVisual;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/**
 * Packs one eruption column into the {@code TyphonColumn} uniform block of
 * {@code assets/typhon/shaders/include/eruption_column.glsl} (std140). No game classes, so it is
 * tested without a GPU.
 *
 * The extinction comes from the server's column model: β = k C (m per block), with k the ash's
 * extinction per kg and C the top-hat ash concentration at each centreline point. The umbrella keeps
 * the concentration the plume has where it spreads (an intrusion entrains little air). The light is a
 * presentation aid: the ash and steam colours and the share of direct sun are chosen, not solved
 * (flagged in the thresholds table).
 */
public final class ColumnBlock {
    /** Centreline points the block holds; the server sends {@code Column.CENTRELINE} (16). */
    public static final int POINTS = 16;
    public static final int SIZE = 64 + 8 * 16 + POINTS * 16 + POINTS * 4;
    static final int VENT = 64, BOX_MIN = 80, BOX_MAX = 96, UMBRELLA = 112, UMBRELLA_SHAPE = 128, ALBEDO = 144, SUN = 160,
            AMBIENT = 176, POINT = 192, BETA = POINT + POINTS * 16;
    /** Colour of lit ash and of condensed steam (presentation, flagged). */
    static final float[] ASH = {0.42f, 0.40f, 0.38f}, STEAM = {0.92f, 0.92f, 0.92f};
    /** The Gaussian plume the shader draws reaches twice the top-hat radius (e^-8 of its centre value there). */
    static final float REACH = 2;

    /** The light on the column: towards the sun, its strength (0..1), and the sky's light on clouds. */
    public record Light(float sunX, float sunY, float sunZ, float sunStrength, float ambientR, float ambientG, float ambientB) {}

    private ColumnBlock() {}

    /**
     * Writes the block at the buffer's position. False (and nothing written) where the plume has no
     * axis to draw.
     *
     * @param viewToWorld the inverse of the camera's view rotation, column-major
     */
    public static boolean pack(VentVisual vent, VentVisual.Plume plume, double cameraX, double cameraY, double cameraZ,
            float[] viewToWorld, Light light, int steps, ByteBuffer out) {
        List<VentVisual.PlumePoint> line = plume.centreline();
        if (line.size() < 2) return false;
        ByteBuffer b = out.slice(out.position(), SIZE).order(ByteOrder.nativeOrder());
        for (int i = 0; i < 16; i++) b.putFloat(4 * i, viewToWorld[i]);

        int n = Math.min(POINTS, line.size());
        float perBlock = plume.extinctionM2PerKg() * plume.metresPerBlock();
        float[] min = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE}, max = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int i = 0; i < n; i++) {
            // more points than the block holds: spread the ones kept over the whole axis
            VentVisual.PlumePoint p = line.get(n == line.size() ? i : Math.round(i * (line.size() - 1f) / (n - 1)));
            vec4(b, POINT + 16 * i, p.dx(), p.dy(), p.dz(), p.radius());
            b.putFloat(BETA + 4 * i, Math.max(0, perBlock * p.ashKgPerM3()));
            float reach = REACH * p.radius();
            grow(min, max, p.dx() - reach, p.dy() - reach, p.dz() - reach);
            grow(min, max, p.dx() + reach, p.dy() + reach, p.dz() + reach);
        }
        vec4(b, VENT, (float) (vent.x() - cameraX), (float) (vent.y() - cameraY), (float) (vent.z() - cameraZ), n);

        float radius = plume.neutralHeight() > 0 ? plume.umbrellaRadius() : 0;
        if (radius > 0) {
            // the umbrella spreads from where the axis crosses H_b, between H_t − thickness and H_t
            float[] at = crossing(line, plume.neutralHeight());
            float half = plume.umbrellaThickness() / 2, mid = plume.height() - half;
            vec4(b, UMBRELLA, at[0], mid, at[1], radius);
            vec4(b, UMBRELLA_SHAPE, half, Math.max(0, perBlock * at[2]), 0, 0);
            grow(min, max, at[0] - radius, mid - half, at[1] - radius);
            grow(min, max, at[0] + radius, mid + half, at[1] + radius);
        } else {
            vec4(b, UMBRELLA, 0, 0, 0, 0);
            vec4(b, UMBRELLA_SHAPE, 0, 0, 0, 0);
        }
        vec4(b, BOX_MIN, min[0], min[1], min[2], Math.max(1, steps));
        vec4(b, BOX_MAX, max[0], max[1], max[2], 0);

        float steam = Math.clamp(plume.steamShare(), 0, 1);
        vec4(b, ALBEDO, ASH[0] + steam * (STEAM[0] - ASH[0]), ASH[1] + steam * (STEAM[1] - ASH[1]), ASH[2] + steam * (STEAM[2] - ASH[2]), 0);
        vec4(b, SUN, light.sunX(), light.sunY(), light.sunZ(), light.sunStrength());
        vec4(b, AMBIENT, light.ambientR(), light.ambientG(), light.ambientB(), 0);
        return true;
    }

    /** Where the axis reaches height h: x, z and the ash concentration there (kg/m³). */
    static float[] crossing(List<VentVisual.PlumePoint> line, float h) {
        for (int j = 0; j + 1 < line.size(); j++) {
            VentVisual.PlumePoint a = line.get(j), c = line.get(j + 1);
            if (c.dy() >= h) {
                float w = c.dy() > a.dy() ? Math.clamp((h - a.dy()) / (c.dy() - a.dy()), 0, 1) : 0;
                return new float[] {a.dx() + w * (c.dx() - a.dx()), a.dz() + w * (c.dz() - a.dz()),
                        a.ashKgPerM3() + w * (c.ashKgPerM3() - a.ashKgPerM3())};
            }
        }
        VentVisual.PlumePoint top = line.getLast();
        return new float[] {top.dx(), top.dz(), top.ashKgPerM3()};
    }

    private static void grow(float[] min, float[] max, float x, float y, float z) {
        min[0] = Math.min(min[0], x);
        min[1] = Math.min(min[1], y);
        min[2] = Math.min(min[2], z);
        max[0] = Math.max(max[0], x);
        max[1] = Math.max(max[1], y);
        max[2] = Math.max(max[2], z);
    }

    private static void vec4(ByteBuffer b, int at, float x, float y, float z, float w) {
        b.putFloat(at, x).putFloat(at + 4, y).putFloat(at + 8, z).putFloat(at + 12, w);
    }
}
