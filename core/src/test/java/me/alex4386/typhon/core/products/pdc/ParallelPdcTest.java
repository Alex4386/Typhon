package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.security.MessageDigest;
import java.util.HexFormat;

import org.junit.jupiter.api.Test;

/**
 * The two-layer solve on several threads ({@link Lanes}) gives the same result bit for bit as on one, and two runs on
 * several threads give the same: a hash over every field of the result.
 */
class ParallelPdcTest {
    /** Three pool threads and the caller, sharing out every loop however small, so each part runs split. */
    static final Lanes FOUR = Lanes.of(3, 0);

    @Test
    void aSurgeOnAConeWithALakeIsTheSameOnFourThreadsAsOnOne() {
        DenseLayer.Input in = DiluteLayerTest.cone(2e6);
        DenseLayer.Result serial = DenseLayer.solve(in, Lanes.SERIAL), a = DenseLayer.solve(in, FOUR), b = DenseLayer.solve(in, FOUR);
        assertTrue(serial.books().loftedKg() > 0 && serial.books().underWaterKg() > 0 && serial.books().leftKg() > 0, "both layers, water and lofting run");
        String h = hash(serial);
        System.out.printf("cone and lake: %d steps, hash %s%n", serial.substeps(), h);
        assertEquals(h, hash(a), "serial and parallel");
        assertEquals(hash(a), hash(b), "two parallel runs");
    }

    @Test
    void aFlowIntoTheSeaMakesTheSameSteamOnFourThreads() {
        int nx = 24, nz = 24, n = nx * nz;
        double dx = 40;
        float[] ground = new float[n];
        boolean[] water = new boolean[n];
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                ground[i + k * nx] = (float) (i < 14 ? 120 - 8 * i : 10);
                water[i + k * nx] = i >= 14;
            }
        float[] pressure = new float[n];
        java.util.Arrays.fill(pressure, 101_325f);
        Littoral.Shore shore = new Littoral.Shore(0.05, 0.05 / 685, 15, 900, DiluteLayerTest.RHO, 0.5, DiluteLayerTest.RHO_P, pressure);
        DenseLayer.Input in = new DenseLayer.Input(nx, nz, dx, 0, 0, ground, water, 2e6, 300, 2.5 * dx, nz * dx / 2, dx, 30, DiluteLayerTest.RHO,
                700, DiluteLayerTest.RHO_P, 0.6, DiluteLayerTest.T0, DenseLayer.VELOCITY_COEFF, 3600,
                DiluteLayerTest.surge(n, 2e5, 5, 30, DiluteLayerTest.K), shore);
        DenseLayer.Result serial = DenseLayer.solve(in, Lanes.SERIAL), a = DenseLayer.solve(in, FOUR), b = DenseLayer.solve(in, FOUR);
        assertNotNull(serial.steam());
        String h = hash(serial);
        System.out.printf("shore: %d steps, under water %.3e kg, hash %s%n", serial.substeps(), serial.books().underWaterKg(), h);
        assertTrue(serial.books().underWaterKg() > 0, "the flow reached the sea");
        assertEquals(h, hash(a), "serial and parallel");
        assertEquals(hash(a), hash(b), "two parallel runs");
    }

    /** SHA-256 over every component of a result, nested records and arrays included, by their bits. */
    static String hash(Object result) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            write(result, out);
            out.flush();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));
        } catch (IOException | ReflectiveOperationException | java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void write(Object v, DataOutputStream out) throws IOException, ReflectiveOperationException {
        switch (v) {
            case null -> out.writeByte(0);
            case float[] f -> {
                out.writeInt(f.length);
                for (float x : f) out.writeInt(Float.floatToRawIntBits(x));
            }
            case double[] d -> {
                out.writeInt(d.length);
                for (double x : d) out.writeLong(Double.doubleToRawLongBits(x));
            }
            case Double d -> out.writeLong(Double.doubleToRawLongBits(d));
            case Long l -> out.writeLong(l);
            case Integer i -> out.writeInt(i);
            case Record r -> {
                for (RecordComponent c : r.getClass().getRecordComponents()) write(c.getAccessor().invoke(r), out);
            }
            default -> throw new IllegalArgumentException("cannot hash " + v.getClass());
        }
    }
}
