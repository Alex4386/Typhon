package me.alex4386.typhon.core.visual;

import java.util.List;

/**
 * The density currents drawn now near a player (products plan P13d), for a client that draws them itself: the cells
 * a current is passing, at the display's clock ({@code display.pdcTimeScale}), and the co-PDC plumes rising from them.
 *
 * @param cellBlocks the side of a cell (blocks)
 * @param cells the cells nearest the player, at most {@link VisualProtocol#MAX_PDC_CELLS}
 * @param plumes the co-PDC plumes, at most 255
 */
public record PdcState(int cellBlocks, List<Cell> cells, List<CoPlume> plumes) implements VisualMessage {
    public PdcState {
        cells = List.copyOf(cells);
        plumes = List.copyOf(plumes);
        if (cellBlocks < 1 || cellBlocks > 255) throw new IllegalArgumentException("cell side " + cellBlocks);
        if (cells.size() > VisualProtocol.MAX_PDC_CELLS) throw new IllegalArgumentException(cells.size() + " cells");
        if (plumes.size() > 255) throw new IllegalArgumentException(plumes.size() + " plumes");
    }

    /**
     * One cell a current is passing.
     *
     * @param x,z its lowest corner (blocks)
     * @param y the floor under it (blocks)
     * @param denseHeight,denseSpeed the dense layer's thickness (blocks) and speed (m/s) at its peak; 0 where it is not passing
     * @param surgeHeight,surgeDensity the surge's thickness (blocks) and density (kg/m³) at its peak; 0 where it is not passing
     */
    public record Cell(int x, int z, int y, float denseHeight, float denseSpeed, float surgeHeight, float surgeDensity) {
        public Cell {
            if ((short) y != y) throw new IllegalArgumentException("floor " + y);
        }
    }

    /** A co-PDC plume: where it rises from (blocks) and its column, as a vent's ({@link VentVisual.Plume}). */
    public record CoPlume(double x, double y, double z, VentVisual.Plume plume) {}
}
