package me.alex4386.typhon.core.deposit;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.store.ByteSink;
import me.alex4386.typhon.core.store.RegionLayer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A deposit region's snapshot taken a column at a time writes what the whole one writes. */
class DepositGroundSnapshotTest {
    @Test
    void piecesWriteWhatTheWholeWrites() throws Exception {
        DepositGround layer = new DepositGround();
        DepositGround.Region region = layer.empty(0);
        for (int i = 0; i < 5000; i++) {
            DepositGround.Column g = new DepositGround.Column();
            g.topY = 60 + i % 7;
            g.baseY = 59;
            g.residualM = i * 1e-3f;
            g.lastAtS = i * 0.5;
            g.owed = i % 3;
            region.columns.put(i * 13 % 65536, g);
        }
        ByteSink whole = new ByteSink(1 << 12);
        layer.write(region, whole);

        RegionLayer.SnapshotPieces pieces = layer.snapshotInPieces(region);
        int steps = 0;
        while (!pieces.step(StepBudget.ofUnits(97))) steps++;
        assertTrue(steps > 10, "taken in pieces: " + steps);
        ByteSink out = new ByteSink(1 << 12);
        RegionLayer.Payload payload = pieces.payload();
        payload.write(out);
        assertEquals(out.size(), payload.size());
        assertArrayEquals(whole.toByteArray(), out.toByteArray(), "the same bytes, in the same order");

        DepositGround.Region back = layer.read(0, new DataInputStream(new ByteArrayInputStream(out.toByteArray())));
        assertEquals(region.columns.size(), back.columns.size());
        assertEquals(region.columns.get(13).lastAtS, back.columns.get(13).lastAtS);
    }
}
