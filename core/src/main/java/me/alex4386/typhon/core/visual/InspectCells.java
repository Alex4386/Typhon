package me.alex4386.typhon.core.visual;

/**
 * A square of the displayed layer around the looked-at block, for a client overlay: {@code side} ×
 * {@code side} blocks at level {@code y}, row by row along x then z from ({@code x0}, {@code z0}),
 * each quantised to a byte by {@code InspectLayer.quantise}.
 */
public record InspectCells(int x0, int z0, int y, int layer, int side, byte[] cells) implements VisualMessage {}
