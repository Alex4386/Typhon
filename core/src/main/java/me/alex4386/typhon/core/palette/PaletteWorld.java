package me.alex4386.typhon.core.palette;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;

import java.nio.file.Path;

/**
 * The host's world as the engines of a runtime see it: block reads come back exact where Typhon
 * placed a stand-in ({@link PaletteCells}), and what core places is booked there. Everything else
 * is the host's.
 */
public final class PaletteWorld implements HostWorld {
    private final HostWorld host;
    private final PaletteCells cells;

    public PaletteWorld(HostWorld host, PaletteCells cells) {
        this.host = host;
        this.cells = cells;
    }

    /** The world of the host, without the store. */
    public HostWorld host() {
        return host;
    }

    @Override
    public BlockKind kind(int x, int y, int z) {
        BlockKind placed = cells.read(x, y, z, host);
        return placed != null ? placed : host.kind(x, y, z);
    }

    @Override
    public boolean readSection(int sectionX, int sectionY, int sectionZ, byte[] kinds) {
        if (!host.readSection(sectionX, sectionY, sectionZ, kinds)) return false;
        cells.overlay(sectionX, sectionY, sectionZ, kinds, host);
        return true;
    }

    /** Places through the host, then books each block: what is placed is a receipt of what the writer wrote. */
    @Override
    public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes) {
        host.place(n, xs, ys, zs, kinds, modes);
        cells.placed(n, xs, ys, zs, kinds);
    }

    // ---- the host's ----

    @Override
    public int minY() {
        return host.minY();
    }

    @Override
    public int maxY() {
        return host.maxY();
    }

    @Override
    public int seaLevel() {
        return host.seaLevel();
    }

    @Override
    public Path saveDirectory() {
        return host.saveDirectory();
    }

    @Override
    public boolean loaded(int sectionX, int sectionY, int sectionZ) {
        return host.loaded(sectionX, sectionY, sectionZ);
    }

    @Override
    public int aquiferLevel(int x, int y, int z) {
        return host.aquiferLevel(x, y, z);
    }

    @Override
    public boolean open(int x, int y, int z) {
        return host.open(x, y, z);
    }

    @Override
    public void probe(int n, int[] xs, int[] zs, int[] hintY, int reach, int[] floorY, int[] water, byte[] state) {
        host.probe(n, xs, zs, hintY, reach, floorY, water, state);
    }

    @Override
    public boolean convertible(int x, int y, int z) {
        return host.convertible(x, y, z);
    }

    @Override
    public void alter(int n, int[] xs, int[] ys, int[] zs, byte[] ops) {
        // an altered block keeps its entry until a read finds its id changed
        host.alter(n, xs, ys, zs, ops);
    }

    @Override
    public void setBiome(int x, int y, int z, String biomeId) {
        host.setBiome(x, y, z, biomeId);
    }

    @Override
    public int paletteId(int x, int y, int z) {
        return host.paletteId(x, y, z);
    }

    @Override
    public boolean readPaletteIds(int sectionX, int sectionY, int sectionZ, byte[] ids) {
        return host.readPaletteIds(sectionX, sectionY, sectionZ, ids);
    }

    @Override
    public boolean climate(int x, int z, float[] out) {
        return host.climate(x, z, out);
    }
}
