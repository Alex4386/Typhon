package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.store.ByteSink;
import me.alex4386.typhon.core.store.RegionLayer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An ash region's snapshot taken a tile at a time writes what the whole one writes, as the region was when it was taken. */
class AshGroundSnapshotTest {
    @Test
    void piecesWriteWhatTheWholeWrites() throws Exception {
        AshGround layer = new AshGround(null);
        AshGround.Region region = layer.empty(0);
        for (int i = 0; i < 300; i++) {
            AshRaster.Tile t = new AshRaster.Tile(AshGround.CHANNELS);
            t.coarse[i % AshGround.CHANNELS] = i * 1.5;
            if (i % 3 == 0) t.cells(AshGround.CHANNELS)[i] = i * 0.25;
            region.tiles[i * 7 % AshGround.TILES] = t;
        }
        ByteSink whole = new ByteSink(1 << 12);
        layer.write(region, whole);

        RegionLayer.SnapshotPieces pieces = layer.snapshotInPieces(region);
        int steps = 0;
        while (!pieces.step(StepBudget.ofUnits(5))) steps++;
        assertTrue(steps > 10, "taken in pieces: " + steps);
        // what changes after a tile was taken is not in this save
        for (AshRaster.Tile t : region.tiles) if (t != null) t.coarse[0] += 1;
        ByteSink out = new ByteSink(1 << 12);
        pieces.payload().write(out);
        assertArrayEquals(whole.toByteArray(), out.toByteArray(), "the same bytes, in the same order");
    }
}
