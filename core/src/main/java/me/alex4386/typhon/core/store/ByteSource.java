package me.alex4386.typhon.core.store;

import java.io.DataInput;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

/**
 * A {@link DataInput} over an array, reading what a {@link DataOutputStream} or a {@link ByteSink}
 * wrote (big-endian) without a lock or a call per byte: the reading side of {@link ByteSink}, used
 * where a region is taken up on the world's thread. Not thread-safe.
 */
public final class ByteSource implements DataInput {
    private static final VarHandle SHORT = MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);

    private final byte[] buf;
    private int at;

    public ByteSource(byte[] buf) {
        this.buf = buf;
    }

    /** Bytes not read yet. */
    public int remaining() {
        return buf.length - at;
    }

    private int take(int n) throws EOFException {
        if (n > buf.length - at) throw new EOFException();
        int i = at;
        at += n;
        return i;
    }

    @Override
    public void readFully(byte[] b) throws IOException {
        readFully(b, 0, b.length);
    }

    @Override
    public void readFully(byte[] b, int off, int len) throws IOException {
        System.arraycopy(buf, take(len), b, off, len);
    }

    @Override
    public int skipBytes(int n) {
        int k = Math.max(0, Math.min(n, buf.length - at));
        at += k;
        return k;
    }

    @Override
    public boolean readBoolean() throws IOException {
        return buf[take(1)] != 0;
    }

    @Override
    public byte readByte() throws IOException {
        return buf[take(1)];
    }

    @Override
    public int readUnsignedByte() throws IOException {
        return buf[take(1)] & 0xFF;
    }

    @Override
    public short readShort() throws IOException {
        return (short) SHORT.get(buf, take(2));
    }

    @Override
    public int readUnsignedShort() throws IOException {
        return readShort() & 0xFFFF;
    }

    @Override
    public char readChar() throws IOException {
        return (char) readShort();
    }

    @Override
    public int readInt() throws IOException {
        return (int) INT.get(buf, take(4));
    }

    @Override
    public long readLong() throws IOException {
        return (long) LONG.get(buf, take(8));
    }

    @Override
    public float readFloat() throws IOException {
        return Float.intBitsToFloat(readInt());
    }

    @Override
    public double readDouble() throws IOException {
        return Double.longBitsToDouble(readLong());
    }

    /** Not supported: nothing in a region is written as a line. */
    @Override
    public String readLine() {
        throw new UnsupportedOperationException("readLine");
    }

    /** Modified UTF-8 with its length first, as {@link DataInputStream#readUTF}. */
    @Override
    public String readUTF() throws IOException {
        int length = readUnsignedShort();
        int start = take(length);
        return DataInputStream.readUTF(new DataInputStream(new java.io.ByteArrayInputStream(buf, start - 2, length + 2)));
    }
}
