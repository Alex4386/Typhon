package me.alex4386.typhon.core.store;

import me.alex4386.typhon.core.platform.Keys;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * The container of one region of one layer:
 * {@code "TYRG"}, u16 container version, utf layer id, u16 layer version, i32 rx, ry, rz,
 * u8 region shift, i64 save sequence, i32 raw length, i32 CRC32 of the raw payload, then the
 * deflated payload. The payload is the layer's business.
 */
final class RegionFile {
    private RegionFile() {}

    static final int MAGIC = 'T' << 24 | 'Y' << 16 | 'R' << 8 | 'G';
    static final int CONTAINER_VERSION = 1;
    /** Refuses absurd lengths from a damaged header before allocating. */
    static final int MAX_RAW_LENGTH = 1 << 30;

    static String name(long regionKey) {
        return "r." + Keys.regionX(regionKey) + "." + Keys.regionY(regionKey) + "." + Keys.regionZ(regionKey) + ".bin";
    }

    /** What {@link #key} answers for a file name that is not a region's. */
    static final long NO_KEY = Long.MIN_VALUE;

    /** The region a file name stands for, or {@link #NO_KEY} (a .tmp, an .unreadable, anything else). */
    static long key(String name) {
        String[] parts = name.split("\\.");
        if (parts.length != 5 || !parts[0].equals("r") || !parts[4].equals("bin")) return NO_KEY;
        try {
            int rx = Integer.parseInt(parts[1]), ry = Integer.parseInt(parts[2]), rz = Integer.parseInt(parts[3]);
            long key = Keys.region(rx, ry, rz);
            return name(key).equals(name) ? key : NO_KEY;
        } catch (NumberFormatException e) {
            return NO_KEY;
        }
    }

    static byte[] encode(String layerId, int layerVersion, long regionKey, long sequence, byte[] raw, int length)
            throws IOException {
        CRC32 crc = new CRC32();
        crc.update(raw, 0, length);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(64 + length / 4);
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(MAGIC);
        out.writeShort(CONTAINER_VERSION);
        out.writeUTF(layerId);
        out.writeShort(layerVersion);
        out.writeInt(Keys.regionX(regionKey));
        out.writeInt(Keys.regionY(regionKey));
        out.writeInt(Keys.regionZ(regionKey));
        out.writeByte(Keys.REGION_SHIFT);
        out.writeLong(sequence);
        out.writeInt(length);
        out.writeInt((int) crc.getValue());
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            deflater.setInput(raw, 0, length);
            deflater.finish();
            byte[] buffer = new byte[8192];
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer));
        } finally {
            deflater.end();
        }
        return bytes.toByteArray();
    }

    /** The raw payload. Throws with the reason if the file is not exactly what was asked for. */
    static byte[] decode(byte[] file, String layerId, int layerVersion, long regionKey) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(file));
        if (in.readInt() != MAGIC) throw new IOException("not a Typhon region file");
        int container = in.readUnsignedShort();
        if (container != CONTAINER_VERSION) throw new IOException("container version " + container + " is not " + CONTAINER_VERSION);
        String id = in.readUTF();
        if (!id.equals(layerId)) throw new IOException("layer \"" + id + "\" is not \"" + layerId + "\"");
        int version = in.readUnsignedShort();
        if (version != layerVersion) throw new IOException("layer version " + version + " is not " + layerVersion);
        int rx = in.readInt(), ry = in.readInt(), rz = in.readInt();
        if (rx != Keys.regionX(regionKey) || ry != Keys.regionY(regionKey) || rz != Keys.regionZ(regionKey))
            throw new IOException("region " + rx + "," + ry + "," + rz + " in a file named for another region");
        int shift = in.readUnsignedByte();
        if (shift != Keys.REGION_SHIFT) throw new IOException("region shift " + shift + " is not " + Keys.REGION_SHIFT);
        in.readLong(); // save sequence: for people comparing files
        int length = in.readInt(), crc = in.readInt();
        if (length < 0 || length > MAX_RAW_LENGTH) throw new IOException("payload length " + length);
        byte[] raw = new byte[length];
        Inflater inflater = new Inflater();
        try {
            int offset = file.length - in.available();
            inflater.setInput(file, offset, file.length - offset);
            int done = 0;
            while (done < length) {
                int n = inflater.inflate(raw, done, length - done);
                if (n == 0) {
                    if (inflater.finished() || inflater.needsInput() || inflater.needsDictionary())
                        throw new IOException("truncated");
                }
                done += n;
            }
        } catch (DataFormatException e) {
            throw new IOException("damaged: " + e.getMessage());
        } finally {
            inflater.end();
        }
        CRC32 check = new CRC32();
        check.update(raw, 0, length);
        if ((int) check.getValue() != crc) throw new IOException("checksum mismatch");
        return raw;
    }
}
