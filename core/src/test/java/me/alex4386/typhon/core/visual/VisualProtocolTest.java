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
                new Plume(310.5f, 12.5f, 3.2e7f, 950), new Fountain(40, 1e5f, 1150),
                List.of(new AshPuff(1, 50.5f, -2, 8, Float.NaN), new AshPuff(-30, 200, 14, 20, 300)),
                List.of(new PdcFront(60, -35, 10, 7, 600)),
                List.of(new Bomb(4711, 3, 20, -4, 0.5f, -0.8f, 0.1f, 2, 1000)),
                List.of(new LavaCell(-200, -31, 45, 2.5f, 1096, 0.4f), new LavaCell(32767, -32768, 0, 0, 0, 1)));
        VentVisual quiet = new VentVisual("fiss_1", 0, 64, 0, 3, false, null, new UnrestVisual(0, 1, 0, 0),
                null, null, List.of(), List.of(), List.of(), List.of());
        return new VolcanoVisual("Kīlauea", 123456789012L, List.of(erupting, quiet));
    }

    @Test
    void stateSurvivesTheWire() throws IOException {
        VolcanoVisual state = sample();
        byte[] bytes = VisualProtocol.encode(state);
        assertEquals(state, VisualProtocol.decode(bytes));
        assertArrayEquals(bytes, VisualProtocol.encode(VisualProtocol.decode(bytes)));
        assertEquals(new VolcanoVisual("x", 0, List.of()), VisualProtocol.decode(VisualProtocol.encode(new VolcanoVisual("x", 0, List.of()))));
    }

    @Test
    void helloSurvivesTheWireAndStaysReadableWhenALaterVersionAppendsToIt() throws IOException {
        Hello hello = new Hello(VisualProtocol.VERSION, "typhon-fabric 1.0");
        byte[] bytes = VisualProtocol.encode(hello);
        assertEquals(hello, VisualProtocol.decode(bytes));
        assertEquals(hello, VisualProtocol.decode(Arrays.copyOf(bytes, bytes.length + 8)));
    }

    @Test
    void bothSidesSpeakTheLowerVersion() {
        assertEquals(VisualProtocol.VERSION, VisualProtocol.agree(VisualProtocol.VERSION + 5));
        assertEquals(VisualProtocol.VERSION, VisualProtocol.agree(VisualProtocol.VERSION));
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
    void aStateTooLargeForOneMessageIsRefused() {
        List<LavaCell> cells = java.util.Collections.nCopies(VisualProtocol.MAX_BYTES / 9 + 1, new LavaCell(0, 0, 0, 1, 1000, 0));
        VentVisual vent = new VentVisual("main", 0, 64, 0, 3, true, null, new UnrestVisual(0, 0, 0, 0), null, null,
                List.of(), List.of(), List.of(), cells);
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
}
