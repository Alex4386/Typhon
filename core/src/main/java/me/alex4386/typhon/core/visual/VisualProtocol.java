package me.alex4386.typhon.core.visual;

import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.visual.VentVisual.AshPuff;
import me.alex4386.typhon.core.visual.VentVisual.Bomb;
import me.alex4386.typhon.core.visual.VentVisual.Fountain;
import me.alex4386.typhon.core.visual.VentVisual.LavaCell;
import me.alex4386.typhon.core.visual.VentVisual.PdcFront;
import me.alex4386.typhon.core.visual.VentVisual.Plume;
import me.alex4386.typhon.core.visual.VentVisual.UnrestVisual;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The bytes on the wire: a Bukkit plugin message on Paper, a custom payload on Fabric, same channel
 * and same content. Big-endian, as {@link java.io.DataOutput} writes.
 *
 * <pre>
 * message  = u8 type, body
 * HELLO(1) = u16 version, utf software
 * STATE(2) = utf volcano, i64 tick, u16 vents, vent*
 * vent     = utf name, f64 x y z, f32 craterRadius, u8 flags, i8 style (-1 none),
 *            u8 alertLevel, f32 quakesPerDay upliftM gasFluxKgPerS,
 *            [plume: f32 height baseRadius massRate temperature]      if flags & 2
 *            [fountain: f32 height massRate temperature]              if flags & 4
 *            u16 n, puff*   = f32 dx dy dz size temperature
 *            u16 n, pdc*    = f32 dx dy dz radius temperature
 *            u16 n, bomb*   = i32 id, f32 dx dy dz vx vy vz radius temperature
 *            i32 n, cell*   = i16 dx dy dz, u8 thickness*16, u8 temperature/8, u8 crust*255
 * flags    = 1 erupting | 2 plume | 4 fountain
 * </pre>
 *
 * Only HELLO is fixed across versions; a change to anything else raises {@link #VERSION}. Styles
 * travel as the ordinal of {@link EruptionClassifier.Style}: new styles go at the end.
 */
public final class VisualProtocol {
    /** Plugin-message channel / custom-payload id. */
    public static final String CHANNEL = "typhon:visual";
    public static final int VERSION = 1;
    /**
     * The longest message either host can send: the limit of a Bukkit plugin message and of a vanilla
     * clientbound custom payload alike.
     * shortcut: a state over it is refused whole, which about 116,000 lava cells reach; hosts send at
     * most {@link #MAX_LAVA_CELLS} a vent. Split or send changes only (a new {@link #VERSION}) when a
     * client needs the whole field.
     */
    public static final int MAX_BYTES = 1 << 20;
    /** Most lava cells a host puts in one vent: 37 kB, so a volcano with many vents stays far below {@link #MAX_BYTES}. */
    public static final int MAX_LAVA_CELLS = 4096;

    private static final int HELLO = 1, STATE = 2;
    private static final int ERUPTING = 1, PLUME = 2, FOUNTAIN = 4;
    private static final int PUFF_BYTES = 20, PDC_BYTES = 20, BOMB_BYTES = 36, CELL_BYTES = 6 + 3;
    private static final EruptionClassifier.Style[] STYLES = EruptionClassifier.Style.values();

    private VisualProtocol() {}

    /** The version to speak with a peer that announced {@code theirs}, or 0 if there is none in common. */
    public static int agree(int theirs) {
        return Math.max(0, Math.min(theirs, VERSION));
    }

    /** @throws IllegalArgumentException if the message does not fit the wire: over {@link #MAX_BYTES}, or a list over 65535 entries */
    public static byte[] encode(VisualMessage message) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            switch (message) {
                case Hello hello -> {
                    out.writeByte(HELLO);
                    out.writeShort(hello.version());
                    out.writeUTF(hello.software());
                }
                case VolcanoVisual state -> {
                    out.writeByte(STATE);
                    out.writeUTF(state.volcano());
                    out.writeLong(state.tick());
                    out.writeShort(count(state.vents()));
                    for (VentVisual vent : state.vents()) write(out, vent);
                }
            }
        } catch (IOException e) {
            throw new IllegalArgumentException(e); // a name over 64 kB; the stream itself cannot fail
        }
        if (bytes.size() > MAX_BYTES) throw new IllegalArgumentException(bytes.size() + " bytes, over the limit of " + MAX_BYTES);
        return bytes.toByteArray();
    }

    /** @throws IOException if the bytes are not a message of this protocol version */
    public static VisualMessage decode(byte[] bytes) throws IOException {
        ByteArrayInputStream buffer = new ByteArrayInputStream(bytes);
        DataInputStream in = new DataInputStream(buffer);
        int type = in.readUnsignedByte();
        VisualMessage message;
        if (type == HELLO) {
            message = new Hello(in.readUnsignedShort(), in.readUTF());
        } else if (type == STATE) {
            String volcano = in.readUTF();
            long tick = in.readLong();
            int n = in.readUnsignedShort();
            List<VentVisual> vents = new ArrayList<>();
            for (int i = 0; i < n; i++) vents.add(readVent(in, buffer));
            message = new VolcanoVisual(volcano, tick, vents);
        } else {
            throw new IOException("unknown message type " + type);
        }
        if (type == STATE && buffer.available() > 0) throw new IOException("trailing bytes"); // a later HELLO may carry more
        return message;
    }

    private static int count(List<?> list) {
        if (list.size() > 0xFFFF) throw new IllegalArgumentException("more than 65535 entries");
        return list.size();
    }

    private static void write(DataOutputStream out, VentVisual v) throws IOException {
        out.writeUTF(v.name());
        out.writeDouble(v.x());
        out.writeDouble(v.y());
        out.writeDouble(v.z());
        out.writeFloat(v.craterRadius());
        out.writeByte((v.erupting() ? ERUPTING : 0) | (v.plume() != null ? PLUME : 0) | (v.fountain() != null ? FOUNTAIN : 0));
        out.writeByte(v.style() == null ? -1 : v.style().ordinal());
        out.writeByte(v.unrest().alertLevel());
        out.writeFloat(v.unrest().quakesPerDay());
        out.writeFloat(v.unrest().upliftM());
        out.writeFloat(v.unrest().gasFluxKgPerS());
        if (v.plume() != null) floats(out, v.plume().height(), v.plume().baseRadius(), v.plume().massRateKgPerS(), v.plume().temperatureC());
        if (v.fountain() != null) floats(out, v.fountain().height(), v.fountain().massRateKgPerS(), v.fountain().temperatureC());
        out.writeShort(count(v.ash()));
        for (AshPuff p : v.ash()) floats(out, p.dx(), p.dy(), p.dz(), p.size(), p.temperatureC());
        out.writeShort(count(v.pdcs()));
        for (PdcFront p : v.pdcs()) floats(out, p.dx(), p.dy(), p.dz(), p.radius(), p.temperatureC());
        out.writeShort(count(v.bombs()));
        for (Bomb b : v.bombs()) {
            out.writeInt(b.id());
            floats(out, b.dx(), b.dy(), b.dz(), b.vx(), b.vy(), b.vz(), b.radius(), b.temperatureC());
        }
        out.writeInt(v.lava().size());
        for (LavaCell c : v.lava()) {
            out.writeShort(c.dx());
            out.writeShort(c.dy());
            out.writeShort(c.dz());
            out.writeByte(Math.round(c.thickness() * 16));
            out.writeByte(Math.round(c.temperatureC() / 8));
            out.writeByte(Math.round(c.crust() * 255));
        }
    }

    private static void floats(DataOutputStream out, float... values) throws IOException {
        for (float value : values) out.writeFloat(value);
    }

    private static VentVisual readVent(DataInputStream in, ByteArrayInputStream buffer) throws IOException {
        String name = in.readUTF();
        double x = in.readDouble(), y = in.readDouble(), z = in.readDouble();
        float craterRadius = in.readFloat();
        int flags = in.readUnsignedByte();
        int style = in.readByte();
        if (style < -1 || style >= STYLES.length) throw new IOException("unknown style " + style);
        UnrestVisual unrest = new UnrestVisual(in.readUnsignedByte(), in.readFloat(), in.readFloat(), in.readFloat());
        Plume plume = (flags & PLUME) == 0 ? null
                : new Plume(in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat());
        Fountain fountain = (flags & FOUNTAIN) == 0 ? null : new Fountain(in.readFloat(), in.readFloat(), in.readFloat());

        // a count is checked against the bytes left before anything is allocated for it
        int n = length(in.readUnsignedShort(), PUFF_BYTES, buffer);
        List<AshPuff> ash = new ArrayList<>(n);
        for (int i = 0; i < n; i++) ash.add(new AshPuff(in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat()));
        n = length(in.readUnsignedShort(), PDC_BYTES, buffer);
        List<PdcFront> pdcs = new ArrayList<>(n);
        for (int i = 0; i < n; i++) pdcs.add(new PdcFront(in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat()));
        n = length(in.readUnsignedShort(), BOMB_BYTES, buffer);
        List<Bomb> bombs = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            bombs.add(new Bomb(in.readInt(), in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(),
                    in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat()));
        }
        n = length(in.readInt(), CELL_BYTES, buffer);
        List<LavaCell> lava = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            lava.add(new LavaCell(in.readShort(), in.readShort(), in.readShort(), in.readUnsignedByte() / 16f,
                    in.readUnsignedByte() * 8f, in.readUnsignedByte() / 255f));
        }
        return new VentVisual(name, x, y, z, craterRadius, (flags & ERUPTING) != 0, style < 0 ? null : STYLES[style],
                unrest, plume, fountain, ash, pdcs, bombs, lava);
    }

    private static int length(int count, int bytesEach, ByteArrayInputStream buffer) throws IOException {
        if (count < 0 || (long) count * bytesEach > buffer.available()) throw new IOException("list longer than the message");
        return count;
    }
}
