package me.alex4386.typhon.core.visual;

import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.visual.VentVisual.Fountain;
import me.alex4386.typhon.core.visual.VentVisual.LavaCell;
import me.alex4386.typhon.core.visual.VentVisual.Plume;
import me.alex4386.typhon.core.visual.VentVisual.PlumePoint;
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
 * and same content. Big-endian, as {@link java.io.DataOutput} writes. Version 11.
 *
 * <pre>
 * message          = u8 type, body
 * HELLO(1)         = u16 version, utf software                                      both ways
 * STATE(2)         = utf volcano, i64 tick, u16 vents, vent*                         to the client
 * PART(3)          = i32 stream, u16 index, u16 count, bytes (the rest)              both ways
 * INSPECT(4)       = u8 layer, u8 flags (1 target, 2 overlay), i32 x y z, i8 kind, i16 probeDepth,
 *                    u8 n, f32[n] values, utf volcano, i32 reservoir,
 *                    u8 pins, pin* = i32 x y z, utf label, f32 last, u8 n, f32[n] history
 * INSPECT_CONTROL(5) = u8 op, i32 arg                                                to the server
 * PLUMBING(6)      = i64 uid, utf volcano, u8 mode, f32 supply,
 *                    u16 n, reservoir* = i32 id, i32 minX minY minZ maxX maxY maxZ, f32 cx cy cz
 *                                        volume overpressure failure temperature silica crystals gas,
 *                    u16 n, dike* = i32 id, u8 state, i32 x y z, u8 n, i16[3n] dx dy dz, f32 opening breadth,
 *                    u16 n, sill* = f32 x y z radius thickness,
 *                    u16 n, conduit* = utf vent, f32 length radius openness
 * MAGMA_CELLS(7)   = i64 section, u8 shift, u8[cells] m, u8[cells] crystals, u8[cells] silica
 * HEAT_SLICE(8)    = i64 section, u8 shift, u8[cells] temperature, u8[(cells + 3) / 4] state (2 bits a cell, low first)
 * GAS(9)           = i64 patch, u8 shift, u16 x0 z0 w h, u8[w h] co2, so2, h2s, steam
 * FEATURES(10)     = u16 n, feature* = u8 kind, u8 stage, i32 x y z
 * EFFECTS(11)      = u16 n, effect* = u8 kind, i32 x y z, f32 intensity
 * INSPECT_CELLS(12) = i32 x0 z0 y, u8 layer, u8 side, u8[side side]
 * PALETTE(13)      = i64 section, u8 n, entry* = utf vanillaId, utf modId,
 *                    i64[words] indices (PaletteSection: bits(n) a block, low first; none for n 0)   to the client
 * BOMBS(14)        = u8 n, air* = f32 metresPerBlock, u8 levels, f32[3 levels] density windX windZ,
 *                    u16 n, launch* = i32 x y z, u16 age, f32 diameter density drag speed polar azimuth reducedDrag
 *                                     landY temperature glowSeconds sizeBlocks secondsPerTick, u8 silicaClass, u8 air
 * PDC(15)          = u8 cellBlocks, u16 n, cell* = i32 x z, i16 y, f32 denseHeight denseSpeed surgeHeight surgeDensity,
 *                    u8 n, coPlume* = f64 x y z, plume                                to the client
 * vent             = utf name, f64 x y z, f32 craterRadius, u8 flags, i8 style (-1 none),
 *                    u8 alertLevel, f32 quakesPerDay upliftM gasFluxKgPerS,
 *                    [plume]                                                        if flags & 2
 *                    [fountain: f32 height massRate temperature,
 *                               u8 n, segment* = f32 dx dz share halfLength strike] if flags & 4
 *                    i32 n, cell*   = i16 dx dy dz, u8 thickness*16, u8 temperature/8, u8 crust*255
 * plume            = f32 height neutralHeight baseRadius massRate collapseShare temperature
 *                        umbrellaRadius umbrellaThickness windX windZ steamShare extinctionM2PerKg metresPerBlock,
 *                    u8 n, point* = f32 dx dy dz radius ashKgPerM3
 * flags            = 1 erupting | 2 plume | 4 fountain
 * cells            = (16 >> shift)² × 16
 * </pre>
 *
 * Only HELLO is fixed across versions; a change to anything else raises {@link #VERSION}, and a
 * peer of another version is not spoken to ({@link #agree}). A message longer than
 * {@link #PART_BYTES} is sent as PARTs ({@link Chunker}); one message is at most {@link #MAX_MESSAGE}
 * bytes. Every count is checked against the bytes left before anything is allocated for it. Styles
 * travel as the ordinal of {@link EruptionClassifier.Style}: new styles go at the end.
 */
public final class VisualProtocol {
    /** Plugin-message channel / custom-payload id. */
    public static final String CHANNEL = "typhon:visual";
    /**
     * 12: the inspect tool's {@code LAHAR} and {@code ICE} layers and their slots (products P26f). 13: its {@code FLANK}
     * layer and slots (products P22e).
     */
    public static final int VERSION = 13;
    /** The longest piece sent in one plugin message or payload; anything longer is split into PARTs. */
    public static final int PART_BYTES = 32 * 1024;
    /** The longest message a {@link Reassembler} puts together. */
    public static final int MAX_MESSAGE = 4 * 1024 * 1024;
    /** Most lava cells one vent of a state carries: those nearest the player it is built for. */
    public static final int MAX_LAVA_CELLS = 2048;
    /** Most density-current cells one {@code PDC} message carries: those nearest the player it is built for. */
    public static final int MAX_PDC_CELLS = 1024;

    public static final int HELLO = 1, STATE = 2, PART = 3, INSPECT = 4, INSPECT_CONTROL = 5, PLUMBING = 6, MAGMA_CELLS = 7,
            HEAT_SLICE = 8, GAS = 9, FEATURES = 10, EFFECTS = 11, INSPECT_CELLS = 12, PALETTE = 13, BOMBS = 14, PDC = 15;
    /** Highest message type. */
    public static final int TYPES = 15;
    private static final int ERUPTING = 1, PLUME = 2, FOUNTAIN = 4;
    private static final int POINT_BYTES = 20, SEGMENT_BYTES = 20, PDC_CELL_BYTES = 4 + 4 + 2 + 16, PLUME_BYTES = 13 * 4 + 1,
            CO_PLUME_BYTES = 24 + PLUME_BYTES, LAUNCH_BYTES = 12 + 2 + 12 * 4 + 2, CELL_BYTES = 6 + 3;
    private static final EruptionClassifier.Style[] STYLES = EruptionClassifier.Style.values();

    private VisualProtocol() {}

    /** The version to speak with a peer that announced {@code theirs}: this one if the peer speaks it, else 0 (none). */
    public static int agree(int theirs) {
        return theirs >= VERSION ? VERSION : 0;
    }

    /** The type byte of a message. */
    public static int type(VisualMessage message) {
        return switch (message) {
            case Hello h -> HELLO;
            case VolcanoVisual v -> STATE;
            case Part p -> PART;
            case InspectState i -> INSPECT;
            case InspectControl c -> INSPECT_CONTROL;
            case PlumbingState p -> PLUMBING;
            case MagmaCellsState m -> MAGMA_CELLS;
            case HeatSlice h -> HEAT_SLICE;
            case GasState g -> GAS;
            case FeaturesState f -> FEATURES;
            case EffectsState e -> EFFECTS;
            case InspectCells c -> INSPECT_CELLS;
            case PaletteSection p -> PALETTE;
            case BombsState b -> BOMBS;
            case PdcState p -> PDC;
        };
    }

    // ---- quantisation shared by both sides ----

    /** A temperature (°C) as a byte: 24 steps per doubling of 1 + T, 0 °C to about 1450 °C. */
    public static int temperatureByte(double c) {
        return c > 0 ? (int) Math.min(255, Math.round(Math.log1p(c) / Math.log(2) * 24)) : 0;
    }

    public static double temperatureOf(int b) {
        return Math.pow(2, (b & 0xff) / 24.0) - 1;
    }

    /** A concentration (ppm) as a byte: 12 steps per doubling of 1 + ppm, up to about 1e6 ppm. */
    public static int ppmByte(double ppm) {
        return ppm > 0 ? (int) Math.min(255, Math.round(Math.log1p(ppm) / Math.log(2) * 12)) : 0;
    }

    public static double ppmOf(int b) {
        return Math.pow(2, (b & 0xff) / 12.0) - 1;
    }

    /** A flux (kg/m²/s) as a byte: 0 is none, then 25 steps a decade from 1e-8. */
    public static int fluxByte(double flux) {
        return flux > 1e-8 ? (int) Math.clamp(Math.round((Math.log10(flux) + 8) * 25), 1, 255) : 0;
    }

    public static double fluxOf(int b) {
        return (b & 0xff) == 0 ? 0 : Math.pow(10, (b & 0xff) / 25.0 - 8);
    }

    /** A fraction 0..1 as a byte; NaN as 0. */
    public static int fractionByte(double f) {
        return f > 0 ? (int) Math.min(255, Math.round(f * 255)) : 0;
    }

    /** Silica (wt%) as a byte: 35 to 80 wt% over 1 to 255; 0 is none (NaN). */
    public static int silicaByte(double wt) {
        return wt == wt ? (int) Math.clamp(Math.round((wt - 35) / 45 * 254) + 1, 1, 255) : 0;
    }

    public static double silicaOf(int b) {
        return (b & 0xff) == 0 ? Double.NaN : 35 + ((b & 0xff) - 1) * 45 / 254.0;
    }

    /** Cells of a section at a cell shift. */
    public static int cells(int shift) {
        int side = 16 >> shift;
        return side * side * 16;
    }

    // ---- encoding ----

    /** @throws IllegalArgumentException if the message does not fit the wire: over {@link #MAX_MESSAGE}, or a list over its count field */
    public static byte[] encode(VisualMessage message) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(type(message));
            switch (message) {
                case Hello hello -> {
                    out.writeShort(hello.version());
                    out.writeUTF(hello.software());
                }
                case VolcanoVisual state -> {
                    out.writeUTF(state.volcano());
                    out.writeLong(state.tick());
                    out.writeShort(count(state.vents()));
                    for (VentVisual vent : state.vents()) write(out, vent);
                }
                case Part p -> {
                    if (p.count() < 1 || p.count() > 0xFFFF || p.index() < 0 || p.index() >= p.count())
                        throw new IllegalArgumentException("part " + p.index() + " of " + p.count());
                    out.writeInt(p.stream());
                    out.writeShort(p.index());
                    out.writeShort(p.count());
                    out.write(p.bytes());
                }
                case InspectState i -> {
                    out.writeByte(i.layer());
                    out.writeByte((i.hasTarget() ? 1 : 0) | (i.overlay() ? 2 : 0));
                    out.writeInt(i.x());
                    out.writeInt(i.y());
                    out.writeInt(i.z());
                    out.writeByte(i.kind());
                    out.writeShort(i.probeDepth());
                    byteCount(out, i.values().length);
                    for (float v : i.values()) out.writeFloat(v);
                    out.writeUTF(i.volcano());
                    out.writeInt(i.reservoirId());
                    byteCount(out, i.pins().size());
                    for (InspectState.Pin pin : i.pins()) {
                        out.writeInt(pin.x());
                        out.writeInt(pin.y());
                        out.writeInt(pin.z());
                        out.writeUTF(pin.label());
                        out.writeFloat(pin.last());
                        byteCount(out, pin.history().length);
                        for (float v : pin.history()) out.writeFloat(v);
                    }
                }
                case InspectControl c -> {
                    out.writeByte(c.op());
                    out.writeInt(c.arg());
                }
                case PlumbingState p -> {
                    out.writeLong(p.volcanoUid());
                    out.writeUTF(p.volcano());
                    out.writeByte(p.mode());
                    out.writeFloat(p.supplyM3PerS());
                    out.writeShort(count(p.reservoirs()));
                    for (PlumbingState.Reservoir r : p.reservoirs()) {
                        out.writeInt(r.id());
                        ints(out, r.minX(), r.minY(), r.minZ(), r.maxX(), r.maxY(), r.maxZ());
                        floats(out, r.centreX(), r.centreY(), r.centreZ(), r.volumeM3(), r.overpressurePa(), r.failurePa(),
                                r.temperatureC(), r.silicaWt(), r.crystals(), r.gasFraction());
                    }
                    out.writeShort(count(p.dikes()));
                    for (PlumbingState.Dike d : p.dikes()) {
                        out.writeInt(d.id());
                        out.writeByte(d.state());
                        ints(out, d.x(), d.y(), d.z());
                        if (d.points().length % 3 != 0) throw new IllegalArgumentException("dike points are dx, dy, dz triples");
                        byteCount(out, d.points().length / 3);
                        for (short v : d.points()) out.writeShort(v);
                        floats(out, d.openingM(), d.breadthM());
                    }
                    out.writeShort(count(p.sills()));
                    for (PlumbingState.Sill s : p.sills()) floats(out, s.x(), s.y(), s.z(), s.radiusM(), s.thicknessM());
                    out.writeShort(count(p.conduits()));
                    for (PlumbingState.Conduit c : p.conduits()) {
                        out.writeUTF(c.vent());
                        floats(out, c.lengthM(), c.radiusM(), c.openness());
                    }
                }
                case MagmaCellsState m -> {
                    out.writeLong(m.sectionKey());
                    out.writeByte(m.shift());
                    int n = cells(m.shift());
                    exact(m.m(), n);
                    exact(m.crystals(), n);
                    exact(m.silica(), n);
                    out.write(m.m());
                    out.write(m.crystals());
                    out.write(m.silica());
                }
                case HeatSlice h -> {
                    out.writeLong(h.sectionKey());
                    out.writeByte(h.shift());
                    int n = cells(h.shift());
                    exact(h.temperature(), n);
                    exact(h.state(), n);
                    out.write(h.temperature());
                    byte[] packed = new byte[(n + 3) / 4];
                    for (int i = 0; i < n; i++) packed[i >> 2] |= (byte) ((h.state()[i] & 3) << ((i & 3) << 1));
                    out.write(packed);
                }
                case GasState g -> {
                    out.writeLong(g.patchKey());
                    out.writeByte(g.shift());
                    out.writeShort(g.x0());
                    out.writeShort(g.z0());
                    out.writeShort(g.w());
                    out.writeShort(g.h());
                    int n = g.w() * g.h();
                    exact(g.co2(), n);
                    exact(g.so2(), n);
                    exact(g.h2s(), n);
                    exact(g.steam(), n);
                    out.write(g.co2());
                    out.write(g.so2());
                    out.write(g.h2s());
                    out.write(g.steam());
                }
                case FeaturesState f -> {
                    out.writeShort(count(f.features()));
                    for (FeaturesState.Feature x : f.features()) {
                        out.writeByte(x.kind());
                        out.writeByte(Math.clamp(x.stage(), 0, 255));
                        ints(out, x.x(), x.y(), x.z());
                    }
                }
                case EffectsState e -> {
                    out.writeShort(count(e.effects()));
                    for (EffectsState.Effect x : e.effects()) {
                        out.writeByte(x.kind());
                        ints(out, x.x(), x.y(), x.z());
                        out.writeFloat(x.intensity());
                    }
                }
                case InspectCells c -> {
                    ints(out, c.x0(), c.z0(), c.y());
                    out.writeByte(c.layer());
                    if (c.side() < 1 || c.side() > 255) throw new IllegalArgumentException("side " + c.side());
                    out.writeByte(c.side());
                    exact(c.cells(), c.side() * c.side());
                    out.write(c.cells());
                }
                case BombsState b -> {
                    byteCount(out, b.airs().size());
                    for (BombsState.Air a : b.airs()) {
                        out.writeFloat(a.metresPerBlock());
                        out.writeByte(a.count());
                        floats(out, a.levels());
                    }
                    out.writeShort(count(b.launches()));
                    for (BombsState.Launch l : b.launches()) {
                        ints(out, l.x(), l.y(), l.z());
                        out.writeShort(l.ageTicks());
                        floats(out, l.diameterM(), l.densityKgPerM3(), l.drag(), l.speedMPerS(), l.polarRad(), l.azimuthRad(), l.reducedDragM(),
                                l.landYM(), l.temperatureC(), l.glowSeconds(), l.sizeBlocks(), l.secondsPerTick());
                        out.writeByte(l.silicaClass());
                        out.writeByte(l.air());
                    }
                }
                case PdcState p -> {
                    out.writeByte(p.cellBlocks());
                    out.writeShort(count(p.cells()));
                    for (PdcState.Cell c : p.cells()) {
                        ints(out, c.x(), c.z());
                        out.writeShort(c.y());
                        floats(out, c.denseHeight(), c.denseSpeed(), c.surgeHeight(), c.surgeDensity());
                    }
                    byteCount(out, p.plumes().size());
                    for (PdcState.CoPlume c : p.plumes()) {
                        out.writeDouble(c.x());
                        out.writeDouble(c.y());
                        out.writeDouble(c.z());
                        write(out, c.plume());
                    }
                }
                case PaletteSection p -> {
                    out.writeLong(p.sectionKey());
                    out.writeByte(p.entries().size());
                    for (PaletteSection.Entry e : p.entries()) {
                        out.writeUTF(e.vanillaId());
                        out.writeUTF(e.modId());
                    }
                    for (long word : p.packed()) out.writeLong(word);
                }
            }
        } catch (IOException e) {
            throw new IllegalArgumentException(e); // a name over 64 kB; the stream itself cannot fail
        }
        if (bytes.size() > MAX_MESSAGE) throw new IllegalArgumentException(bytes.size() + " bytes, over the limit of " + MAX_MESSAGE);
        return bytes.toByteArray();
    }

    /** @throws IOException if the bytes are not a message of this protocol version */
    public static VisualMessage decode(byte[] bytes) throws IOException {
        ByteArrayInputStream buffer = new ByteArrayInputStream(bytes);
        DataInputStream in = new DataInputStream(buffer);
        int type = in.readUnsignedByte();
        VisualMessage message = switch (type) {
            case HELLO -> new Hello(in.readUnsignedShort(), in.readUTF());
            case STATE -> {
                String volcano = in.readUTF();
                long tick = in.readLong();
                int n = in.readUnsignedShort();
                List<VentVisual> vents = new ArrayList<>();
                for (int i = 0; i < n; i++) vents.add(readVent(in, buffer));
                yield new VolcanoVisual(volcano, tick, vents);
            }
            case PART -> {
                int stream = in.readInt(), index = in.readUnsignedShort(), count = in.readUnsignedShort();
                if (count < 1 || index >= count) throw new IOException("part " + index + " of " + count);
                yield new Part(stream, index, count, in.readAllBytes());
            }
            case INSPECT -> {
                int layer = in.readUnsignedByte(), flags = in.readUnsignedByte();
                int x = in.readInt(), y = in.readInt(), z = in.readInt();
                int kind = in.readByte();
                int depth = in.readShort();
                float[] values = new float[length(in.readUnsignedByte(), 4, buffer)];
                for (int i = 0; i < values.length; i++) values[i] = in.readFloat();
                String volcano = in.readUTF();
                int reservoir = in.readInt();
                int pins = length(in.readUnsignedByte(), 19, buffer);
                List<InspectState.Pin> list = new ArrayList<>(pins);
                for (int i = 0; i < pins; i++) {
                    int px = in.readInt(), py = in.readInt(), pz = in.readInt();
                    String label = in.readUTF();
                    float last = in.readFloat();
                    float[] history = new float[length(in.readUnsignedByte(), 4, buffer)];
                    for (int j = 0; j < history.length; j++) history[j] = in.readFloat();
                    list.add(new InspectState.Pin(px, py, pz, label, last, history));
                }
                yield new InspectState(layer, (flags & 1) != 0, (flags & 2) != 0, x, y, z, kind, depth, values, volcano, reservoir, list);
            }
            case INSPECT_CONTROL -> {
                int op = in.readUnsignedByte();
                if (op > InspectControl.LAST) throw new IOException("unknown inspect control " + op);
                yield new InspectControl(op, in.readInt());
            }
            case PLUMBING -> {
                long uid = in.readLong();
                String volcano = in.readUTF();
                int mode = in.readUnsignedByte();
                float supply = in.readFloat();
                int n = length(in.readUnsignedShort(), 4 + 24 + 40, buffer);
                List<PlumbingState.Reservoir> reservoirs = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    reservoirs.add(new PlumbingState.Reservoir(in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(),
                            in.readInt(), in.readInt(), in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(),
                            in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat()));
                }
                n = length(in.readUnsignedShort(), 4 + 1 + 12 + 1 + 8, buffer);
                List<PlumbingState.Dike> dikes = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    int id = in.readInt(), state = in.readUnsignedByte(), x = in.readInt(), y = in.readInt(), z = in.readInt();
                    short[] points = new short[length(in.readUnsignedByte(), 6, buffer) * 3];
                    for (int j = 0; j < points.length; j++) points[j] = in.readShort();
                    dikes.add(new PlumbingState.Dike(id, state, x, y, z, points, in.readFloat(), in.readFloat()));
                }
                n = length(in.readUnsignedShort(), 20, buffer);
                List<PlumbingState.Sill> sills = new ArrayList<>(n);
                for (int i = 0; i < n; i++) sills.add(new PlumbingState.Sill(in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat()));
                n = length(in.readUnsignedShort(), 2 + 12, buffer);
                List<PlumbingState.Conduit> conduits = new ArrayList<>(n);
                for (int i = 0; i < n; i++) conduits.add(new PlumbingState.Conduit(in.readUTF(), in.readFloat(), in.readFloat(), in.readFloat()));
                yield new PlumbingState(uid, volcano, mode, supply, reservoirs, dikes, sills, conduits);
            }
            case MAGMA_CELLS -> {
                long key = in.readLong();
                int shift = shift(in.readUnsignedByte());
                int n = length(cells(shift), 3, buffer);
                yield new MagmaCellsState(key, shift, in.readNBytes(n), in.readNBytes(n), in.readNBytes(n));
            }
            case HEAT_SLICE -> {
                long key = in.readLong();
                int shift = shift(in.readUnsignedByte());
                int n = cells(shift);
                length(n + (n + 3) / 4, 1, buffer);
                byte[] temperature = in.readNBytes(n), packed = in.readNBytes((n + 3) / 4), state = new byte[n];
                for (int i = 0; i < n; i++) state[i] = (byte) (packed[i >> 2] >> ((i & 3) << 1) & 3);
                yield new HeatSlice(key, shift, temperature, state);
            }
            case GAS -> {
                long key = in.readLong();
                int shift = shift(in.readUnsignedByte());
                int x0 = in.readUnsignedShort(), z0 = in.readUnsignedShort(), w = in.readUnsignedShort(), h = in.readUnsignedShort();
                int side = 256 >> shift;
                if (x0 + w > side || z0 + h > side) throw new IOException("gas rectangle outside its patch");
                int n = length(w * h, 4, buffer);
                yield new GasState(key, shift, x0, z0, w, h, in.readNBytes(n), in.readNBytes(n), in.readNBytes(n), in.readNBytes(n));
            }
            case FEATURES -> {
                int n = length(in.readUnsignedShort(), 14, buffer);
                List<FeaturesState.Feature> list = new ArrayList<>(n);
                for (int i = 0; i < n; i++)
                    list.add(new FeaturesState.Feature(in.readUnsignedByte(), in.readUnsignedByte(), in.readInt(), in.readInt(), in.readInt()));
                yield new FeaturesState(list);
            }
            case EFFECTS -> {
                int n = length(in.readUnsignedShort(), 17, buffer);
                List<EffectsState.Effect> list = new ArrayList<>(n);
                for (int i = 0; i < n; i++)
                    list.add(new EffectsState.Effect(in.readUnsignedByte(), in.readInt(), in.readInt(), in.readInt(), in.readFloat()));
                yield new EffectsState(list);
            }
            case INSPECT_CELLS -> {
                int x0 = in.readInt(), z0 = in.readInt(), y = in.readInt(), layer = in.readUnsignedByte(), side = in.readUnsignedByte();
                if (side < 1) throw new IOException("empty overlay");
                yield new InspectCells(x0, z0, y, layer, side, in.readNBytes(length(side * side, 1, buffer)));
            }
            case PALETTE -> {
                long key = in.readLong();
                int n = length(in.readUnsignedByte(), 4, buffer);
                List<PaletteSection.Entry> entries = new ArrayList<>(n);
                for (int i = 0; i < n; i++) entries.add(new PaletteSection.Entry(in.readUTF(), in.readUTF()));
                long[] packed = new long[length(PaletteSection.words(n), 8, buffer)];
                for (int i = 0; i < packed.length; i++) packed[i] = in.readLong();
                PaletteSection section = new PaletteSection(key, entries, packed);
                for (int i = 0; i < 4096 && n > 0; i++) if (section.index(i) > n) throw new IOException("index " + section.index(i) + " of " + n + " entries");
                yield section;
            }
            case BOMBS -> {
                int na = length(in.readUnsignedByte(), 5, buffer);
                List<BombsState.Air> airs = new ArrayList<>(na);
                for (int i = 0; i < na; i++) {
                    float mpb = in.readFloat();
                    int levels = in.readUnsignedByte();
                    if (levels < 1) throw new IOException("air without levels");
                    float[] f = new float[3 * length(levels, 12, buffer)];
                    for (int j = 0; j < f.length; j++) f[j] = in.readFloat();
                    airs.add(new BombsState.Air(mpb, f));
                }
                int n = length(in.readUnsignedShort(), LAUNCH_BYTES, buffer);
                List<BombsState.Launch> launches = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    int x = in.readInt(), y = in.readInt(), z = in.readInt(), age = in.readUnsignedShort();
                    float[] f = new float[12];
                    for (int j = 0; j < f.length; j++) f[j] = in.readFloat();
                    int silica = in.readUnsignedByte(), air = in.readUnsignedByte();
                    if (air >= airs.size()) throw new IOException("air " + air + " of " + airs.size());
                    launches.add(new BombsState.Launch(x, y, z, age, f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], f[9], f[10], f[11],
                            silica, air));
                }
                yield new BombsState(airs, launches);
            }
            case PDC -> {
                int side = in.readUnsignedByte();
                if (side < 1) throw new IOException("cell side 0");
                int n = length(in.readUnsignedShort(), PDC_CELL_BYTES, buffer);
                if (n > MAX_PDC_CELLS) throw new IOException(n + " cells");
                List<PdcState.Cell> cells = new ArrayList<>(n);
                for (int i = 0; i < n; i++)
                    cells.add(new PdcState.Cell(in.readInt(), in.readInt(), in.readShort(), in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat()));
                n = length(in.readUnsignedByte(), CO_PLUME_BYTES, buffer);
                List<PdcState.CoPlume> plumes = new ArrayList<>(n);
                for (int i = 0; i < n; i++) plumes.add(new PdcState.CoPlume(in.readDouble(), in.readDouble(), in.readDouble(), readPlume(in, buffer)));
                yield new PdcState(side, cells, plumes);
            }
            default -> throw new IOException("unknown message type " + type);
        };
        if (type != HELLO && buffer.available() > 0) throw new IOException("trailing bytes"); // a later HELLO may carry more
        return message;
    }

    private static int shift(int shift) throws IOException {
        if (shift > 4) throw new IOException("cell shift " + shift);
        return shift;
    }

    private static void exact(byte[] array, int n) {
        if (array.length != n) throw new IllegalArgumentException(array.length + " values where " + n + " are wanted");
    }

    private static void byteCount(DataOutputStream out, int n) throws IOException {
        if (n > 0xFF) throw new IllegalArgumentException("more than 255 entries");
        out.writeByte(n);
    }

    private static void ints(DataOutputStream out, int... values) throws IOException {
        for (int value : values) out.writeInt(value);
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
        if (v.plume() != null) write(out, v.plume());
        if (v.fountain() != null) {
            floats(out, v.fountain().height(), v.fountain().massRateKgPerS(), v.fountain().temperatureC());
            out.writeByte(v.fountain().segments().size());
            for (VentVisual.CurtainSegment c : v.fountain().segments()) floats(out, c.dx(), c.dz(), c.share(), c.halfLength(), c.strike());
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

    private static void write(DataOutputStream out, Plume pl) throws IOException {
        floats(out, pl.height(), pl.neutralHeight(), pl.baseRadius(), pl.massRateKgPerS(), pl.collapseShare(), pl.temperatureC(),
                pl.umbrellaRadius(), pl.umbrellaThickness(), pl.windX(), pl.windZ(), pl.steamShare(), pl.extinctionM2PerKg(),
                pl.metresPerBlock());
        out.writeByte(pl.centreline().size());
        for (PlumePoint p : pl.centreline()) floats(out, p.dx(), p.dy(), p.dz(), p.radius(), p.ashKgPerM3());
    }

    private static Plume readPlume(DataInputStream in, ByteArrayInputStream buffer) throws IOException {
        float[] f = new float[13];
        for (int i = 0; i < f.length; i++) f[i] = in.readFloat();
        int points = length(in.readUnsignedByte(), POINT_BYTES, buffer);
        List<PlumePoint> line = new ArrayList<>(points);
        for (int i = 0; i < points; i++) line.add(new PlumePoint(in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat()));
        return new Plume(f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], f[9], f[10], f[11], f[12], line);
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
        Plume plume = (flags & PLUME) != 0 ? readPlume(in, buffer) : null;
        Fountain fountain = null;
        if ((flags & FOUNTAIN) != 0) {
            float height = in.readFloat(), rate = in.readFloat(), temperature = in.readFloat();
            int segments = length(in.readUnsignedByte(), SEGMENT_BYTES, buffer);
            List<VentVisual.CurtainSegment> curtain = new ArrayList<>(segments);
            for (int i = 0; i < segments; i++)
                curtain.add(new VentVisual.CurtainSegment(in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat()));
            fountain = new Fountain(height, rate, temperature, curtain);
        }

        // a count is checked against the bytes left before anything is allocated for it
        int n = length(in.readInt(), CELL_BYTES, buffer);
        List<LavaCell> lava = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            lava.add(new LavaCell(in.readShort(), in.readShort(), in.readShort(), in.readUnsignedByte() / 16f,
                    in.readUnsignedByte() * 8f, in.readUnsignedByte() / 255f));
        }
        return new VentVisual(name, x, y, z, craterRadius, (flags & ERUPTING) != 0, style < 0 ? null : STYLES[style],
                unrest, plume, fountain, lava);
    }

    private static int length(int count, int bytesEach, ByteArrayInputStream buffer) throws IOException {
        if (count < 0 || (long) count * bytesEach > buffer.available()) throw new IOException("list longer than the message");
        return count;
    }
}
