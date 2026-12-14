package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.store.ByteSink;
import me.alex4386.typhon.core.store.ByteSource;
import org.junit.jupiter.api.Test;

/** The adaptive raster: Gaussians integrated exactly over tiles and cells, the domain's edge, the region layer's round trip. */
class AshRasterTest {
    @Test
    void aGaussianInsideTheDomainKeepsItsMass() {
        AshRaster r = new AshRaster(1);
        AshRaster.Scratch s = new AshRaster.Scratch();
        // narrow: per cell
        assertEquals(1e9, r.gaussian(0, 1e9, 10.3, -7.7, 20, -10, -10, 10, 10, s), 1e-3);
        // wide: per tile
        assertEquals(1e9, r.gaussian(0, 1e9, 10.3, -7.7, 300, -40, -40, 40, 40, s), 1e-3);
        assertEquals(2e9, r.total(0), 1e-3);
    }

    @Test
    void theDomainsEdgeLeavesTheRestOut() {
        AshRaster r = new AshRaster(1);
        // centred on the domain's west edge, the domain wide enough north and south: half falls outside
        double added = r.gaussian(0, 1e9, -10 * AshRaster.TILE, 0, 200, -10, -40, 10, 40, new AshRaster.Scratch());
        assertEquals(0.5e9, added, 1e9 * 1e-6);
        assertEquals(added, r.total(0), 1e-3);
    }

    @Test
    void cellsHoldTheLoadTheGaussianHasThere() {
        AshRaster r = new AshRaster(1);
        double m = 1e9, sigma = 40, cx = 3, cz = 5;
        r.gaussian(0, m, cx, cz, sigma, -10, -10, 10, 10, new AshRaster.Scratch());
        // the cell around (40, 24): its mean load is close to the point value at its centre for σ well over the cell
        int x = 40, z = 24;
        double centreX = (x >> AshRaster.CELL_SHIFT << AshRaster.CELL_SHIFT) + AshRaster.CELL / 2.0;
        double centreZ = (z >> AshRaster.CELL_SHIFT << AshRaster.CELL_SHIFT) + AshRaster.CELL / 2.0;
        double dx = centreX - cx, dz = centreZ - cz;
        double point = m / (2 * Math.PI * sigma * sigma) * Math.exp(-(dx * dx + dz * dz) / (2 * sigma * sigma)) * AshRaster.CELL * AshRaster.CELL;
        assertEquals(point, r.cell(0, x, z), 0.03 * point);
    }

    @Test
    void wideGaussiansStayCoarseAndNarrowOnesRefine() {
        AshRaster r = new AshRaster(1);
        AshRaster.Scratch s = new AshRaster.Scratch();
        r.gaussian(0, 1e9, 0, 0, 500, -10, -10, 10, 10, s);
        for (long k : r.keys()) assertNull(r.tile(k).cells, "tile " + k + " stayed coarse");
        r.gaussian(0, 1e6, 0, 0, 5, -10, -10, 10, 10, s);
        assertNotNull(r.tile(AshRaster.key(0, 0)).cells, "the vent's tile refined");
        assertTrue(r.bytes() > 0);
    }

    @Test
    void theAshLayerRoundTrips() throws Exception {
        AshGround g = new AshGround(null);
        AshRaster.Tile t = g.tileForWrite(3, -2);
        t.coarse[AshGround.VOLUME] = 1.5;
        t.cells(AshGround.CHANNELS)[AshGround.SILICA * AshRaster.CELLS + 7] = 70;
        AshGround.Region region = g.store().region(AshGround.regionOfTile(3, -2));
        ByteSink out = new ByteSink(1 << 12);
        g.write(region, out);
        AshGround.Region back = g.read(AshGround.regionOfTile(3, -2), new ByteSource(out.toByteArray()));
        AshRaster.Tile b = back.tiles[AshGround.index(3, -2)];
        assertEquals(1.5, b.coarse[AshGround.VOLUME]);
        assertEquals(70, b.cells[AshGround.SILICA * AshRaster.CELLS + 7]);
    }
}
