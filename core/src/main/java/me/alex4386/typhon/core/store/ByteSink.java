package me.alex4386.typhon.core.store;

import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * A {@link DataOutput} into a growing array, writing the same bytes as a {@link DataOutputStream}
 * (big-endian) without a lock or a call per byte. A save serialises regions with it on the world's
 * thread: a {@code ByteArrayOutputStream} under a {@code DataOutputStream} takes a lock for every value,
 * which made a large region cost milliseconds. Not thread-safe.
 */
public final class ByteSink implements DataOutput {
    private static final VarHandle SHORT = MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);

    private byte[] buf;
    private int size;

    public ByteSink(int capacity) {
        buf = new byte[Math.max(16, capacity)];
    }

    private void room(int n) {
        if (size + n > buf.length) buf = Arrays.copyOf(buf, Math.max(buf.length << 1, size + n));
    }

    /** The bytes written so far, as a new array. */
    public byte[] toByteArray() {
        return Arrays.copyOf(buf, size);
    }

    public int size() {
        return size;
    }

    @Override
    public void write(int b) {
        room(1);
        buf[size++] = (byte) b;
    }

    @Override
    public void write(byte[] b) {
        write(b, 0, b.length);
    }

    @Override
    public void write(byte[] b, int off, int len) {
        room(len);
        System.arraycopy(b, off, buf, size, len);
        size += len;
    }

    @Override
    public void writeBoolean(boolean v) {
        write(v ? 1 : 0);
    }

    @Override
    public void writeByte(int v) {
        write(v);
    }

    @Override
    public void writeShort(int v) {
        room(2);
        SHORT.set(buf, size, (short) v);
        size += 2;
    }

    @Override
    public void writeChar(int v) {
        writeShort(v);
    }

    @Override
    public void writeInt(int v) {
        room(4);
        INT.set(buf, size, v);
        size += 4;
    }

    @Override
    public void writeLong(long v) {
        room(8);
        LONG.set(buf, size, v);
        size += 8;
    }

    /** As {@link DataOutputStream#writeFloat}: the raw bits, NaN folded to the canonical NaN. */
    @Override
    public void writeFloat(float v) {
        writeInt(Float.floatToIntBits(v));
    }

    /** As {@link DataOutputStream#writeDouble}: the raw bits, NaN folded to the canonical NaN. */
    @Override
    public void writeDouble(double v) {
        writeLong(Double.doubleToLongBits(v));
    }

    @Override
    public void writeBytes(String s) {
        int n = s.length();
        room(n);
        for (int i = 0; i < n; i++) buf[size++] = (byte) s.charAt(i);
    }

    @Override
    public void writeChars(String s) {
        for (int i = 0; i < s.length(); i++) writeChar(s.charAt(i));
    }

    /** Modified UTF-8 with its length first, as {@link DataOutputStream#writeUTF}. */
    @Override
    public void writeUTF(String s) throws IOException {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream(s.length() + 2);
        new DataOutputStream(b).writeUTF(s);
        write(b.toByteArray());
    }
}
