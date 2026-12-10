package me.alex4386.typhon.core.field;

import me.alex4386.typhon.core.settings.GeoScale;

/**
 * The cells of one {@link ScaleDomain}: 2^s × 1 × 2^s blocks each, so that a cell is close to a cube
 * in real metres below the datum while keeping every block of height. Pure arithmetic.
 */
public final class CellGrid {
    public final GeoScale scale;
    public final int shift;
    /** Cells along one horizontal side of a section, and in one horizontal layer of it. */
    public final int side, layer;

    public CellGrid(GeoScale scale, int shift) {
        if (shift < 0 || shift > 4) throw new IllegalArgumentException("cell shift " + shift);
        this.scale = scale;
        this.shift = shift;
        this.side = 16 >> shift;
        this.layer = side * side;
    }

    /** The shift that makes cells nearest to cubes underground: round(log2(underground / horizontal)), 0 to 4. */
    public static int shiftFor(GeoScale scale) {
        double ratio = scale.undergroundMetresPerBlock() / scale.horizontalMetresPerBlock();
        return (int) Math.clamp(Math.round(Math.log(ratio) / Math.log(2)), 0, 4);
    }

    public int cellsPerSection() {
        return layer << 4;
    }

    /** Index of the cell holding a block in its section: y layer, then z, then x. */
    public int cell(int x, int y, int z) {
        return ((y & 15) * side + ((z & 15) >> shift)) * side + ((x & 15) >> shift);
    }

    /** Index of the column of cells holding a block column, 0..{@link #layer}. */
    public int column(int x, int z) {
        return ((z & 15) >> shift) * side + ((x & 15) >> shift);
    }

    /** Horizontal edge of a cell (m). */
    public double dxM() {
        return (1 << shift) * scale.horizontalMetresPerBlock();
    }

    /** Height of the cells of block layer y (m): the underground length below the datum. */
    public double dyM(int y) {
        return scale.elevationM(y + 1) - scale.elevationM(y);
    }

    /** Real volume of a cell of block layer y (m³). {@code GeoScale.cubicMetresPerBlock} is the surface value and is not used here. */
    public double volumeM3(int y) {
        double dx = dxM();
        return dx * dx * dyM(y) * scale.volumeScale();
    }

    /** Area of a cell's top or bottom face (m²). */
    public double areaTopM2() {
        double dx = dxM();
        return dx * dx * scale.volumeScale();
    }

    /** Area of one of a cell's four side faces (m²). */
    public double areaSideM2(int y) {
        return dxM() * dyM(y) * scale.volumeScale();
    }

    public int blocksPerCell() {
        return 1 << 2 * shift;
    }

    public double blockVolumeM3(int y) {
        return volumeM3(y) / blocksPerCell();
    }
}
