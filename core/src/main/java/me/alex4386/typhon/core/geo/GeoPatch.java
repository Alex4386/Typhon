package me.alex4386.typhon.core.geo;

import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.platform.Keys;

import java.util.ArrayList;

/**
 * The features of one 256 × 256 block square (a region column), by column of cells of the square's
 * {@link ScaleDomain}: the same cells the groundwater and the gas of the square have.
 */
public final class GeoPatch {
    public final long key;
    final int px, pz;
    /** Null while the patch is not allocated. */
    ScaleDomain domain;
    int shift, n, cells;
    /** Block columns along one side of a cell and in a cell, and the longs a mask of them takes. */
    int side, columns, words;
    /** Plan area of a column of cells and of one block column (m², with the volume scale). */
    double areaM2, blockAreaM2;
    Feature[] features;
    final ArrayList<Feature> list = new ArrayList<>();
    /** Sulfur taken out of the ground of the square for blocks (kg of S). Saved. */
    double sulfurTakenKg;
    boolean dirty;

    GeoPatch(long key) {
        this.key = key;
        this.px = Keys.regionX(key);
        this.pz = Keys.regionZ(key);
    }

    void allocate(ScaleDomain domain) {
        this.domain = domain;
        shift = domain.shift;
        n = 256 >> shift;
        cells = n * n;
        side = 1 << shift;
        columns = side * side;
        words = (columns + 63) >> 6;
        areaM2 = domain.grid.areaTopM2();
        blockAreaM2 = areaM2 / columns;
        features = new Feature[cells];
        list.clear();
    }

    public boolean allocated() {
        return domain != null;
    }

    int cell(int x, int z) {
        return ((z & 255) >> shift) * n + ((x & 255) >> shift);
    }

    /** A block column in the middle of a cell, and the cell's lowest corner. */
    int x(int cell) {
        return x0(cell) + (side >> 1);
    }

    int z(int cell) {
        return z0(cell) + (side >> 1);
    }

    int x0(int cell) {
        return (px << 8) + ((cell % n) << shift);
    }

    int z0(int cell) {
        return (pz << 8) + ((cell / n) << shift);
    }

    /** Index of a block column in the masks of its cell. */
    int column(int x, int z) {
        return (z & side - 1) * side + (x & side - 1);
    }

    Feature at(int x, int z) {
        return features[cell(x, z)];
    }

    Feature make(int cell) {
        Feature f = features[cell];
        if (f == null) {
            f = features[cell] = new Feature(this, cell);
            list.add(f);
            dirty = true;
        }
        return f;
    }

    void drop(Feature f) {
        features[f.cell] = null;
        list.remove(f);
        dirty = true;
    }

    public int count() {
        return list.size();
    }
}
