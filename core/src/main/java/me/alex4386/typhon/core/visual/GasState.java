package me.alex4386.typhon.core.visual;

/**
 * Gas at the ground of a rectangle of one gas patch (a 256-block region, cells 2^shift blocks wide):
 * per cell, row by row along x then z from cell ({@code x0}, {@code z0}), CO2, SO2 and H2S
 * ({@code VisualProtocol.ppmByte}) and the steam leaving the ground ({@code VisualProtocol.fluxByte}).
 */
public record GasState(long patchKey, int shift, int x0, int z0, int w, int h, byte[] co2, byte[] so2, byte[] h2s,
        byte[] steam) implements VisualMessage {}
