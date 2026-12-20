package me.alex4386.typhon.core.visual;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.visual.VentVisual.*;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

class VisualProtocolTest {
    static VolcanoVisual sample() {
        VentVisual erupting = new VentVisual("main", 1234567.5, 181, -7654321.25, 12.5f, true,
                EruptionClassifier.Style.PLINIAN, new UnrestVisual(3, 420.5f, 0.31f, 1.5e4f),
                new Plume(2310.5f, 1650, 12.5f, 3.2e7f, 0.25f, 950, 4200, 1320, 1.5f, -0.75f, 0.1f, 62.5f, 2,
                        List.of(new PlumePoint(0, 0, 0, 12.5f, 4.5f), new PlumePoint(3.5f, 1100, -1.25f, 140, 0.03f),
                                new PlumePoint(80, 2310.5f, -40, 600, 1.5e-3f))),
                new Fountain(40, 1e5f, 1150),
                List.of(new LavaCell(-200, -31, 45, 2.5f, 1096, 0.4f), new LavaCell(32767, -32768, 0, 0, 0, 1)));
        VentVisual quiet = new VentVisual("fiss_1", 0, 64, 0, 3, false, null, new UnrestVisual(0, 1, 0, 0),
                null, null, List.of());
        // a fissure's curtain of fire, one piece per segment along the strike
        VentVisual curtain = new VentVisual("rift", -3.5, 70, 8.5, 1, true, EruptionClassifier.Style.HAWAIIAN, new UnrestVisual(2, 30, 0.1f, 2e3f),
                null, new Fountain(55.5f, 4.5e6f, 1160, List.of(new CurtainSegment(-16, -12, 0.2f, 10, 0.6435f),
                        new CurtainSegment(0, 0, 0.6f, 10, 0.6435f), new CurtainSegment(16, 12, 0.2f, 10, 0.6435f))),
                List.of());
        return new VolcanoVisual("Kīlauea", 123456789012L, List.of(erupting, quiet, curtain));
    }

    @Test
    void aFissureFountainCarriesItsSegments() throws IOException {
        VentVisual rift = sample().vents().get(2);
        VentVisual back = ((VolcanoVisual) VisualProtocol.decode(VisualProtocol.encode(new VolcanoVisual("v", 0, List.of(rift))))).vents().get(0);
        assertEquals(rift.fountain(), back.fountain());
        assertEquals(3, back.fountain().segments().size());
        assertEquals(0.6f, back.fountain().segments().get(1).share());
        // a pipe's fountain has none
        VentVisual pipe = sample().vents().get(0);
        assertTrue(((VolcanoVisual) VisualProtocol.decode(VisualProtocol.encode(new VolcanoVisual("v", 0, List.of(pipe))))).vents().get(0)
                .fountain().segments().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new Fountain(1, 1, 1,
                java.util.Collections.nCopies(256, new CurtainSegment(0, 0, 0, 1, 0))));
    }

    @Test
    void stateSurvivesTheWire() throws IOException {
        VolcanoVisual state = sample();
        byte[] bytes = VisualProtocol.encode(state);
        assertEquals(state, VisualProtocol.decode(bytes));
        assertArrayEquals(bytes, VisualProtocol.encode(VisualProtocol.decode(bytes)));
        assertEquals(new VolcanoVisual("x", 0, List.of()), VisualProtocol.decode(VisualProtocol.encode(new VolcanoVisual("x", 0, List.of()))));
    }

    static BombsState bombs() {
        BombsState.Air air = new BombsState.Air(10, new float[] {1.2f, 3, -1, 1.1f, 4, -1.5f, 1.0f, 5.5f, -2});
        BombsState.Air calm = new BombsState.Air(2.5f, new float[] {1.225f, 0, 0});
        return new BombsState(List.of(air, calm), List.of(
                new BombsState.Launch(1234567, 181, -7654321, 3, 0.25f, 1500, 1, 85, 0.3f, 4.1f, 12, -6.5f, 1100, 4.75f, 0.25f, 0.5f, 1, 0),
                new BombsState.Launch(-5, 64, 9, 65535, 2, 2600, 0.8f, 40, 0, 0, 3, 0, 1000, Float.POSITIVE_INFINITY, 0.2f, 3.6f, 2, 1)));
    }

    @Test
    void bombLaunchesSurviveTheWire() throws IOException {
        BombsState bombs = bombs();
        byte[] bytes = VisualProtocol.encode(bombs);
        assertEquals(bombs, VisualProtocol.decode(bytes));
        assertArrayEquals(bytes, VisualProtocol.encode(VisualProtocol.decode(bytes)));
        // a launch record is about the plan's 48 B estimate: 64 here
        byte[] one = VisualProtocol.encode(new BombsState(List.of(bombs.airs().get(1)), List.of(bombs.launches().get(1).withAir(0))));
        byte[] none = VisualProtocol.encode(new BombsState(List.of(bombs.airs().get(1)), List.of()));
        assertEquals(64, one.length - none.length);
        for (int length = 0; length < bytes.length; length++) {
            byte[] cut = Arrays.copyOf(bytes, length);
            assertThrows(IOException.class, () -> VisualProtocol.decode(cut));
        }
    }

    @Test
    void helloSurvivesTheWireAndStaysReadableWhenALaterVersionAppendsToIt() throws IOException {
        Hello hello = new Hello(VisualProtocol.VERSION, "typhon-fabric 1.0");
        byte[] bytes = VisualProtocol.encode(hello);
        assertEquals(hello, VisualProtocol.decode(bytes));
        assertEquals(hello, VisualProtocol.decode(Arrays.copyOf(bytes, bytes.length + 8)));
    }

    @Test
    void aPeerOfAnOlderVersionIsNotSpokenTo() {
        assertEquals(VisualProtocol.VERSION, VisualProtocol.agree(VisualProtocol.VERSION + 5));
        assertEquals(VisualProtocol.VERSION, VisualProtocol.agree(VisualProtocol.VERSION));
        assertEquals(0, VisualProtocol.agree(VisualProtocol.VERSION - 1), "no backward compatibility: a version-1 mod gets nothing");
        assertEquals(0, VisualProtocol.agree(0));
        assertEquals(0, VisualProtocol.agree(-3));
    }

    @Test
    void lavaCellsAreSnappedToWhatTheWireCarries() {
        LavaCell cell = new LavaCell(1, 2, 3, 1.03f, 1101, 0.5f);
        assertEquals(1.0f, cell.thickness());
        assertEquals(1104f, cell.temperatureC());
        assertEquals(0.5f, cell.crust(), 1 / 255f);
        assertEquals(15.9375f, new LavaCell(0, 0, 0, 99, 5000, 7).thickness());
        assertThrows(IllegalArgumentException.class, () -> new LavaCell(40000, 0, 0, 1, 1, 1));
    }

    @Test
    void aStateOverTheMessageLimitIsRefused() {
        List<LavaCell> cells = java.util.Collections.nCopies(VisualProtocol.MAX_MESSAGE / 9 + 1, new LavaCell(0, 0, 0, 1, 1000, 0));
        VentVisual vent = new VentVisual("main", 0, 64, 0, 3, true, null, new UnrestVisual(0, 0, 0, 0), null, null, cells);
        assertThrows(IllegalArgumentException.class, () -> VisualProtocol.encode(new VolcanoVisual("v", 0, List.of(vent))));
    }

    @Test
    void garbageIsRejectedNotAllocated() {
        byte[] good = VisualProtocol.encode(sample());
        assertThrows(IOException.class, () -> VisualProtocol.decode(new byte[0]));
        assertThrows(IOException.class, () -> VisualProtocol.decode(new byte[] {9}));
        assertThrows(IOException.class, () -> VisualProtocol.decode(Arrays.copyOf(good, good.length + 1)));
        // every truncation fails cleanly, including those that cut a list short of its announced length
        for (int length = 0; length < good.length; length++) {
            byte[] cut = Arrays.copyOf(good, length);
            assertThrows(IOException.class, () -> VisualProtocol.decode(cut));
        }
        // a quiet vent whose lava list claims two billion cells
        byte[] quiet = VisualProtocol.encode(new VolcanoVisual("v", 0, List.of(sample().vents().get(1))));
        quiet[quiet.length - 4] = 0x7f;
        assertThrows(IOException.class, () -> VisualProtocol.decode(quiet));
    }

    /** One message of every type, filled so that every field and list is used. */
    static List<VisualMessage> everyMessage() {
        byte[] cells = new byte[VisualProtocol.cells(2)];
        byte[] state = new byte[cells.length];
        for (int i = 0; i < cells.length; i++) {
            cells[i] = (byte) (i * 7);
            state[i] = (byte) (i % 4);
        }
        byte[] four = {1, 2, (byte) 200, 4}, overlay = new byte[9];
        overlay[4] = (byte) 255;
        return List.of(
                new Hello(VisualProtocol.VERSION, "typhon-test"),
                sample(),
                new Part(77, 1, 3, new byte[] {9, 8, 7}),
                new InspectState(2, true, true, -1234567, -40, 7654321, 13, 58, new float[] {312.5f, Float.NaN, -1e-7f}, "Etna", 3,
                        List.of(new InspectState.Pin(1, 2, 3, "vent", 640, new float[] {1, 2, Float.NaN}),
                                new InspectState.Pin(-4, -5, -6, "", Float.NaN, new float[0]))),
                new InspectState(0, false, false, 0, 0, 0, -1, 0, new float[0], "", 0, List.of()),
                new InspectControl(InspectControl.DEPTH, 32),
                new PlumbingState(0x1234_5678_9abcL, "Etna", 1, 0.05f,
                        List.of(new PlumbingState.Reservoir(4, -10, -60, -10, 10, -40, 10, 0.5f, -50, 0.5f, 1e9f, 1.2e7f, 3e7f, 1080, 52, 0.31f, 0.02f)),
                        List.of(new PlumbingState.Dike(9, 3, 1, -63, 2, new short[] {5, 80, -3, 6, 90, -4}, 1.4f, 900)),
                        List.of(new PlumbingState.Sill(3, -30, 4, 610, 0.9f)),
                        List.of(new PlumbingState.Conduit("main", 2400, 12, 0.8f))),
                new MagmaCellsState(-5L, 2, cells.clone(), cells.clone(), cells.clone()),
                new HeatSlice(1L << 40, 2, cells.clone(), state),
                new GasState(42L, 4, 3, 5, 2, 2, four.clone(), four.clone(), four.clone(), four.clone()),
                new FeaturesState(List.of(new FeaturesState.Feature(5, 3, 1, 70, -2), new FeaturesState.Feature(1, 0, -9, 64, 9))),
                new EffectsState(List.of(new EffectsState.Effect(1, 4, 66, 4, 0.003f))),
                new InspectCells(-16, 20, 42, 5, 3, overlay),
                pdc());
    }

    /** Density currents near a player: a cell with both layers, one with only the surge, one plume (products P13d). */
    static PdcState pdc() {
        Plume plume = sample().vents().get(0).plume();
        return new PdcState(4, List.of(new PdcState.Cell(1234564, -7654324, 181, 2.5f, 31.5f, 12, 4.75f),
                new PdcState.Cell(-8, 12, -64, 0, 0, 6.5f, 0.9f)), List.of(new PdcState.CoPlume(1234600.5, 190, -7654300.25, plume)));
    }

    @Test
    void theFlankLayerAndItsSlotsSurviveTheWireAtVersion13() throws IOException {
        assertEquals(13, VisualProtocol.VERSION);
        me.alex4386.typhon.core.inspect.InspectSample sent = new me.alex4386.typhon.core.inspect.InspectSample();
        sent.flankF = 1.08;
        sent.flankVolumeM3 = 3e8;
        InspectState state = new InspectState(me.alex4386.typhon.core.inspect.InspectLayer.FLANK.ordinal(), true, false, 10, 64, -20, 3, 0,
                sent.slots(), "Bandai", 0, List.of());
        InspectState back = (InspectState) VisualProtocol.decode(VisualProtocol.encode(state));
        assertEquals(me.alex4386.typhon.core.inspect.InspectLayer.FLANK, me.alex4386.typhon.core.inspect.InspectLayer.of(back.layer()));
        me.alex4386.typhon.core.inspect.InspectSample got = new me.alex4386.typhon.core.inspect.InspectSample().slots(back.values(), back.x(),
                back.y(), back.z(), back.kind(), back.probeDepth(), back.volcano(), back.reservoirId());
        assertEquals(me.alex4386.typhon.core.inspect.InspectSample.SLOTS, back.values().length);
        assertEquals(1.08, got.flankF, 1e-6);
        assertEquals(3e8, got.flankVolumeM3, 1);
        assertEquals(me.alex4386.typhon.core.inspect.InspectLayer.FLANK.value(sent), me.alex4386.typhon.core.inspect.InspectLayer.FLANK.value(got), 1e-6);
        assertEquals(me.alex4386.typhon.core.inspect.InspectSample.SLOTS, me.alex4386.typhon.core.inspect.InspectSample.SLOT_NAMES.length);
    }

    @Test
    void theLaharAndIceLayersAndTheirSlotsSurviveTheWire() throws IOException {
        me.alex4386.typhon.core.inspect.InspectSample sent = new me.alex4386.typhon.core.inspect.InspectSample();
        sent.laharDepthM = 2.25;
        sent.laharSpeed = 6.5;
        sent.laharCv = 0.45;
        sent.laharFlowing = 1;
        sent.iceM = 410;
        sent.iceHeadM = 1712.5;
        sent.vaultWaterM3 = 3.5e7;
        sent.sealPa = 1.25e5;
        sent.floodM3PerS = 4200;
        for (me.alex4386.typhon.core.inspect.InspectLayer layer : List.of(me.alex4386.typhon.core.inspect.InspectLayer.LAHAR,
                me.alex4386.typhon.core.inspect.InspectLayer.ICE)) {
            InspectState state = new InspectState(layer.ordinal(), true, false, 10, 64, -20, 3, 0, sent.slots(), "Katla", 0, List.of());
            InspectState back = (InspectState) VisualProtocol.decode(VisualProtocol.encode(state));
            assertEquals(layer, me.alex4386.typhon.core.inspect.InspectLayer.of(back.layer()));
            me.alex4386.typhon.core.inspect.InspectSample got = new me.alex4386.typhon.core.inspect.InspectSample().slots(back.values(), back.x(),
                    back.y(), back.z(), back.kind(), back.probeDepth(), back.volcano(), back.reservoirId());
            assertEquals(me.alex4386.typhon.core.inspect.InspectSample.SLOTS, back.values().length);
            assertEquals(2.25, got.laharDepthM, 1e-6);
            assertEquals(6.5, got.laharSpeed, 1e-6);
            assertEquals(0.45, got.laharCv, 1e-6);
            assertEquals(1, got.laharFlowing);
            assertEquals(410, got.iceM, 1e-6);
            assertEquals(1712.5, got.iceHeadM, 1e-3);
            assertEquals(3.5e7, got.vaultWaterM3, 1);
            assertEquals(1.25e5, got.sealPa, 1e-2);
            assertEquals(4200, got.floodM3PerS, 1e-3);
            assertEquals(layer.value(sent), layer.value(got), 1e-3);
        }
        assertEquals(me.alex4386.typhon.core.inspect.InspectSample.SLOTS, me.alex4386.typhon.core.inspect.InspectSample.SLOT_NAMES.length);
    }

    @Test
    void densityCurrentsSurviveTheWire() throws IOException {
        PdcState pdc = pdc();
        byte[] bytes = VisualProtocol.encode(pdc);
        assertEquals(VisualProtocol.PDC, bytes[0]);
        assertEquals(pdc, VisualProtocol.decode(bytes));
        assertArrayEquals(bytes, VisualProtocol.encode(VisualProtocol.decode(bytes)));
        assertEquals(new PdcState(4, List.of(), List.of()), VisualProtocol.decode(VisualProtocol.encode(new PdcState(4, List.of(), List.of()))));
        // a cell is 26 bytes on the wire
        byte[] one = VisualProtocol.encode(new PdcState(4, List.of(pdc.cells().get(0)), List.of()));
        byte[] none = VisualProtocol.encode(new PdcState(4, List.of(), List.of()));
        assertEquals(26, one.length - none.length);
        for (int length = 0; length < bytes.length; length++) {
            byte[] cut = Arrays.copyOf(bytes, length);
            assertThrows(IOException.class, () -> VisualProtocol.decode(cut));
        }
        assertThrows(IllegalArgumentException.class, () -> new PdcState(4, java.util.Collections.nCopies(VisualProtocol.MAX_PDC_CELLS + 1,
                pdc.cells().get(1)), List.of()));
    }

    @Test
    void everyMessageOfVersionTwoSurvivesTheWire() throws IOException {
        for (VisualMessage message : everyMessage()) {
            byte[] bytes = VisualProtocol.encode(message);
            VisualMessage back = VisualProtocol.decode(bytes);
            assertEquals(message.getClass(), back.getClass());
            assertArrayEquals(bytes, VisualProtocol.encode(back), message.getClass().getSimpleName() + " re-encodes to the same bytes");
            assertEquals(VisualProtocol.type(message), bytes[0]);
        }
        HeatSlice heat = (HeatSlice) VisualProtocol.decode(VisualProtocol.encode(everyMessage().get(8)));
        for (int i = 0; i < heat.state().length; i++) assertEquals(i % 4, heat.state()[i], "states are packed two bits a cell");
        InspectState inspect = (InspectState) VisualProtocol.decode(VisualProtocol.encode(everyMessage().get(3)));
        assertEquals(-1234567, inspect.x());
        assertEquals("vent", inspect.pins().get(0).label());
        assertTrue(Float.isNaN(inspect.values()[1]));
    }

    @Test
    void quantisationRoundTripsWithinItsStep() {
        for (double c : new double[] {0, 15, 100, 312, 640, 1200})
            assertEquals(c, VisualProtocol.temperatureOf(VisualProtocol.temperatureByte(c)), Math.max(0.5, c * 0.03));
        for (double ppm : new double[] {0, 3, 400, 40_000})
            assertEquals(ppm, VisualProtocol.ppmOf(VisualProtocol.ppmByte(ppm)), Math.max(0.5, ppm * 0.06));
        assertEquals(0, VisualProtocol.fluxOf(VisualProtocol.fluxByte(0)));
        assertEquals(1e-3, VisualProtocol.fluxOf(VisualProtocol.fluxByte(1e-3)), 1e-4);
        assertEquals(52, VisualProtocol.silicaOf(VisualProtocol.silicaByte(52)), 0.2);
        assertTrue(Double.isNaN(VisualProtocol.silicaOf(VisualProtocol.silicaByte(Double.NaN))));
    }

    /** A state of about 3 MiB: one vent with lava cells. */
    private static VolcanoVisual big() {
        List<LavaCell> cells = new java.util.ArrayList<>();
        for (int i = 0; i < 3 * 1024 * 1024 / 9; i++) cells.add(new LavaCell(i % 1000 - 500, i % 61 - 30, i / 1000 % 1000 - 500, 1, 1000, 0.5f));
        VentVisual vent = new VentVisual("main", 0, 64, 0, 3, true, null, new UnrestVisual(0, 0, 0, 0), null, null, cells);
        return new VolcanoVisual("big", 7, List.of(vent));
    }

    @Test
    void aStateOfThreeMebibytesArrivesInParts() throws IOException {
        VolcanoVisual state = big();
        byte[] whole = VisualProtocol.encode(state);
        assertTrue(whole.length > 3_000_000, whole.length + " bytes");
        List<byte[]> parts = new Chunker().split(whole);
        assertTrue(parts.size() > 90, parts.size() + " parts");
        for (byte[] part : parts) assertTrue(part.length <= VisualProtocol.PART_BYTES, "each part fits one plugin message");
        // they may arrive in any order
        List<byte[]> shuffled = new java.util.ArrayList<>(parts);
        java.util.Collections.reverse(shuffled);
        java.util.Collections.swap(shuffled, 0, shuffled.size() / 2);
        Reassembler r = new Reassembler();
        VisualMessage done = null;
        for (int i = 0; i < shuffled.size(); i++) {
            done = r.accept(shuffled.get(i), i);
            if (i < shuffled.size() - 1) assertNull(done, "nothing before the last piece");
        }
        assertEquals(state, done);
        assertEquals(0, r.open());
        assertEquals(List.of(VisualProtocol.encode(new Hello(2, "x"))).get(0).length, new Chunker().split(VisualProtocol.encode(new Hello(2, "x"))).get(0).length,
                "a short message goes whole");
        assertInstanceOf(Hello.class, r.accept(VisualProtocol.encode(new Hello(2, "x")), 0), "whole messages pass straight through");
    }

    @Test
    void hostilePartsAreRefusedAndBounded() throws IOException {
        Reassembler r = new Reassembler();
        // a stream announcing more pieces than a message may have
        assertThrows(IOException.class, () -> r.accept(VisualProtocol.encode(new Part(1, 0, 60_000, new byte[10])), 0));
        // index past the end is not even a part
        byte[] bad = VisualProtocol.encode(new Part(1, 0, 2, new byte[1]));
        bad[5] = 0;
        bad[6] = 5; // index 5 of 2
        assertThrows(IOException.class, () -> r.accept(bad, 0));
        // a second copy of a piece, or another count, drops the stream
        assertNull(r.accept(VisualProtocol.encode(new Part(2, 0, 3, new byte[5])), 0));
        assertThrows(IOException.class, () -> r.accept(VisualProtocol.encode(new Part(2, 0, 3, new byte[5])), 1));
        assertEquals(0, r.open());
        assertNull(r.accept(VisualProtocol.encode(new Part(3, 0, 3, new byte[5])), 0));
        assertThrows(IOException.class, () -> r.accept(VisualProtocol.encode(new Part(3, 1, 4, new byte[5])), 1));
        assertEquals(0, r.open());
        // a flood of streams holds at most MAX_STREAMS of them
        for (int i = 0; i < 1000; i++) assertNull(r.accept(VisualProtocol.encode(new Part(100 + i, 0, 2, new byte[1000])), i));
        assertEquals(Reassembler.MAX_STREAMS, r.open());
        assertTrue(r.heldBytes() <= Reassembler.MAX_STREAMS * 1000L);
        // a stream that goes quiet is dropped
        r.accept(VisualProtocol.encode(new Part(5000, 0, 2, new byte[1])), 2000 + Reassembler.IDLE_MILLIS);
        assertEquals(1, r.open(), "everything idle for ten seconds went: " + r.open());
        // more bytes than a message may hold, sent in pieces of the right count
        Reassembler big = new Reassembler();
        byte[] piece = new byte[VisualProtocol.PART_BYTES - Chunker.HEADER];
        IOException over = null;
        for (int i = 0; i < Reassembler.MAX_PIECES && over == null; i++) {
            try {
                big.accept(VisualProtocol.encode(new Part(9, i, Reassembler.MAX_PIECES, i == Reassembler.MAX_PIECES - 1 ? piece : piece)), 0);
            } catch (IOException e) {
                over = e;
            }
        }
        assertTrue((long) Reassembler.MAX_PIECES * piece.length <= VisualProtocol.MAX_MESSAGE || over != null,
                "a stream longer than a message is dropped");
        assertTrue(big.heldBytes() <= VisualProtocol.MAX_MESSAGE, "never holds more than a message");
        // a part that carries a part
        byte[] inner = VisualProtocol.encode(new Part(1, 0, 1, new byte[3]));
        assertThrows(IOException.class, () -> new Reassembler().accept(VisualProtocol.encode(new Part(8, 0, 1, inner)), 0));
        // and every truncation of every message type fails cleanly
        for (VisualMessage message : everyMessage()) {
            if (message instanceof Hello || message instanceof Part) continue;
            byte[] good = VisualProtocol.encode(message);
            for (int length = 0; length < good.length; length++) {
                byte[] cut = Arrays.copyOf(good, length);
                assertThrows(IOException.class, () -> VisualProtocol.decode(cut), message.getClass().getSimpleName() + " cut at " + length);
            }
        }
    }
}
