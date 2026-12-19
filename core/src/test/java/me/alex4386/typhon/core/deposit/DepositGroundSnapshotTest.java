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

/** A deposit region's snapshot and read taken a column at a time write and read what the whole ones do. */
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

    @Test
    void aReadInPiecesReadsWhatTheWholeReads() throws Exception {
        DepositGround layer = new DepositGround();
        DepositGround.Region region = layer.empty(0);
        for (int i = 0; i < 5000; i++) {
            DepositGround.Column g = new DepositGround.Column();
            g.topY = 60 + i % 7;
            g.baseY = 59;
            g.residualM = i * 1e-3f;
            g.lastAtS = i * 0.5;
            g.owed = i % 3;
            g.push(0.1f + i % 5 * 0.01f, me.alex4386.typhon.core.platform.BlockKind.ROCK, DepositGround.Source.LAVA, 50, 1100, i);
            region.put(i * 13 % 65536, g);
        }
        ByteSink whole = new ByteSink(1 << 12);
        layer.write(region, whole);
        byte[] bytes = whole.toByteArray();

        DepositGround.Region at = layer.read(0, new DataInputStream(new ByteArrayInputStream(bytes)));
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        RegionLayer.Pieces<DepositGround.Region> pieces = layer.readInPieces(0, in);
        int steps = 0;
        while (!pieces.step(StepBudget.ofUnits(97))) steps++;
        assertTrue(steps > 10, "read in pieces: " + steps);
        assertEquals(0, in.available(), "the whole region is read");
        DepositGround.Region back = pieces.region();
        assertEquals(at.columns.size(), back.columns.size());
        assertTrue(back.owesBlocks(), "the owed columns are counted");
        ByteSink fromWhole = new ByteSink(1 << 12), fromPieces = new ByteSink(1 << 12);
        layer.write(at, fromWhole);
        layer.write(back, fromPieces);
        assertArrayEquals(fromWhole.toByteArray(), fromPieces.toByteArray(), "the same columns as the whole read");
    }
}
