package me.alex4386.typhon.core.visual;

/**
 * Magma in the cells of one 16³ section: per cell the magma fraction (×255), the crystal fraction
 * (×255) and silica ({@code VisualProtocol.silicaByte}). Cells are 2^shift × 1 × 2^shift blocks,
 * in the order of {@code CellGrid.cell}.
 */
public record MagmaCellsState(long sectionKey, int shift, byte[] m, byte[] crystals, byte[] silica) implements VisualMessage {}
