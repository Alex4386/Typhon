package me.alex4386.typhon.fabric.client;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.visual.VentVisual;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

class ColumnBlockTest {
    static final ColumnBlock.Light LIGHT = new ColumnBlock.Light(0, 1, 0, 0.5f, 0.9f, 0.8f, 0.7f);

    static VentVisual vent(VentVisual.Plume plume) {
        return new VentVisual("main", 1000.5, 80, -2000.25, 10, true, null, new VentVisual.UnrestVisual(0, 0, 0, 0),
                plume, null, List.of(), List.of());
    }

    /** A column 1600 blocks high bent 200 blocks east, ash thinning upwards, umbrella at H_b 1200. */
    static VentVisual.Plume plume(int points) {
        List<VentVisual.PlumePoint> line = new ArrayList<>();
        for (int i = 0; i < points; i++) {
            float f = i / (points - 1f);
            line.add(new VentVisual.PlumePoint(200 * f * f, 1600 * f, 0, 10 + 150 * f, 2f * (float) Math.exp(-5 * f)));
        }
        return new VentVisual.Plume(1600, 1200, 10, 1e7f, 0, 900, 3000, 800, 3, 0, 0.25f, 40, 2, line);
    }

    static float f(ByteBuffer b, int at) {
        return b.getFloat(at);
    }

    @Test
    void packsTheColumnAtTheCameraAndItsExtinctionPerBlock() {
        float[] view = new float[16];
        for (int i = 0; i < 16; i++) view[i] = i;
        ByteBuffer b = ByteBuffer.allocateDirect(ColumnBlock.SIZE + 32).order(ByteOrder.nativeOrder());
        b.position(32);
        VentVisual.Plume plume = plume(16);
        assertTrue(ColumnBlock.pack(vent(plume), plume, 1000, 64, -2000, view, LIGHT, 48, b));
        ByteBuffer o = b.slice(32, ColumnBlock.SIZE).order(ByteOrder.nativeOrder());
        assertEquals(512, ColumnBlock.SIZE, "std140: a mat4, 8 vec4, 16 points, 16 floats as 4 vec4");
        for (int i = 0; i < 16; i++) assertEquals(i, f(o, 4 * i));
        assertEquals(0.5f, f(o, ColumnBlock.VENT));
        assertEquals(16, f(o, ColumnBlock.VENT + 4));
        assertEquals(-0.25f, f(o, ColumnBlock.VENT + 8));
        assertEquals(16, f(o, ColumnBlock.VENT + 12), "point count");
        assertEquals(48, f(o, ColumnBlock.BOX_MIN + 12), "steps");
        for (int i = 0; i < 16; i++) {
            VentVisual.PlumePoint p = plume.centreline().get(i);
            assertEquals(p.dy(), f(o, ColumnBlock.POINT + 16 * i + 4));
            assertEquals(p.radius(), f(o, ColumnBlock.POINT + 16 * i + 12));
            // β = k C (per m) times metres per block
            assertEquals(40 * p.ashKgPerM3() * 2, f(o, ColumnBlock.BETA + 4 * i), 1e-4);
            float reach = 2 * p.radius();
            assertTrue(f(o, ColumnBlock.BOX_MIN) <= p.dx() - reach && f(o, ColumnBlock.BOX_MAX) >= p.dx() + reach);
            assertTrue(f(o, ColumnBlock.BOX_MIN + 4) <= p.dy() - reach && f(o, ColumnBlock.BOX_MAX + 4) >= p.dy() + reach);
        }
    }

    @Test
    void theUmbrellaSpreadsWhereTheAxisCrossesTheNeutralHeight() {
        ByteBuffer b = ByteBuffer.allocateDirect(ColumnBlock.SIZE).order(ByteOrder.nativeOrder());
        VentVisual.Plume plume = plume(16);
        assertTrue(ColumnBlock.pack(vent(plume), plume, 0, 0, 0, new float[16], LIGHT, 48, b));
        float[] at = ColumnBlock.crossing(plume.centreline(), 1200);
        assertEquals(200 * 0.75f * 0.75f, at[0], 1.0, "the axis at H_b = 0.75 H_t");
        assertEquals(at[0], f(b, ColumnBlock.UMBRELLA));
        assertEquals(1600 - 400, f(b, ColumnBlock.UMBRELLA + 4), "between H_t − thickness and H_t");
        assertEquals(3000, f(b, ColumnBlock.UMBRELLA + 12));
        assertEquals(400, f(b, ColumnBlock.UMBRELLA_SHAPE));
        assertEquals(40 * 2 * at[2], f(b, ColumnBlock.UMBRELLA_SHAPE + 4), 1e-4, "the plume's concentration at H_b");
        assertTrue(f(b, ColumnBlock.BOX_MAX + 8) >= 3000 && f(b, ColumnBlock.BOX_MIN + 8) <= -3000);
        // a quarter steam: a quarter of the way from ash grey to steam white
        assertEquals(ColumnBlock.ASH[0] + 0.25f * (ColumnBlock.STEAM[0] - ColumnBlock.ASH[0]), f(b, ColumnBlock.ALBEDO), 1e-6);
        assertEquals(0.9f, f(b, ColumnBlock.AMBIENT));
    }

    @Test
    void longerAxesAreSpreadOverTheBlockAndShortOnesAreNotDrawn() {
        ByteBuffer b = ByteBuffer.allocateDirect(ColumnBlock.SIZE).order(ByteOrder.nativeOrder());
        VentVisual.Plume plume = plume(31);
        assertTrue(ColumnBlock.pack(vent(plume), plume, 0, 0, 0, new float[16], LIGHT, 24, b));
        assertEquals(0, f(b, ColumnBlock.POINT + 4));
        assertEquals(1600, f(b, ColumnBlock.POINT + 16 * 15 + 4), "the top is kept");
        assertEquals(800, f(b, ColumnBlock.POINT + 16 * 8 + 4), 60);
        VentVisual.Plume none = plume(1);
        assertFalse(ColumnBlock.pack(vent(none), none, 0, 0, 0, new float[16], LIGHT, 24, b));
    }
}
