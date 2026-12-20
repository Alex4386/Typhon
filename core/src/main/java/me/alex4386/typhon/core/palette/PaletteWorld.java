package me.alex4386.typhon.core.palette;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.express.AlterationTable;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Palette;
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

    /** Ground by ordinal: what a built mark turns into {@link BlockKind#BUILT}. */
    private static final boolean[] GROUND;
    private static final byte BUILT = (byte) BlockKind.BUILT.ordinal();

    static {
        BlockKind[] kinds = BlockKind.values();
        GROUND = new boolean[kinds.length];
        for (BlockKind k : kinds) GROUND[k.ordinal()] = HostWorld.ground(k);
    }

    /** One section's built marks. Writer thread only, as everything here. */
    private final long[] builtMask = new long[me.alex4386.typhon.core.platform.PlacedBlocks.WORDS];

    /** The block's kind; ground a player placed ({@link HostWorld#built}) reads as {@link BlockKind#BUILT}. */
    @Override
    public BlockKind kind(int x, int y, int z) {
        BlockKind placed = cells.read(x, y, z, host);
        BlockKind kind = placed != null ? placed : host.kind(x, y, z);
        return GROUND[kind.ordinal()] && host.built(x, y, z) ? BlockKind.BUILT : kind;
    }

    @Override
    public boolean readSection(int sectionX, int sectionY, int sectionZ, byte[] kinds) {
        if (!host.readSection(sectionX, sectionY, sectionZ, kinds)) return false;
        cells.overlay(sectionX, sectionY, sectionZ, kinds, host);
        if (host.readBuilt(sectionX, sectionY, sectionZ, builtMask)) {
            for (int w = 0; w < builtMask.length; w++) {
                for (long bits = builtMask[w]; bits != 0; bits &= bits - 1) {
                    int i = w << 6 | Long.numberOfTrailingZeros(bits);
                    if (GROUND[kinds[i]]) kinds[i] = BUILT;
                }
            }
        }
        return true;
    }

    @Override
    public boolean built(int x, int y, int z) {
        return host.built(x, y, z);
    }

    @Override
    public boolean readBuilt(int sectionX, int sectionY, int sectionZ, long[] mask) {
        return host.readBuilt(sectionX, sectionY, sectionZ, mask);
    }

    /**
     * Places through the host, then books each block the host wrote. A block it left (protected, or a
     * convert it skipped) keeps whatever entry it had: the block there is still the one that was.
     */
    @Override
    public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes, byte[] silica) {
        place(n, xs, ys, zs, kinds, modes, axes, silica, new boolean[n]);
    }

    @Override
    public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes, byte[] silica, boolean[] refused) {
        host.place(n, xs, ys, zs, kinds, modes, axes, silica, refused);
        cells.placed(n, xs, ys, zs, kinds, silica, refused, host.placesStandIns());
    }

    @Override
    public boolean placesStandIns() {
        return host.placesStandIns();
    }

    /** Moves the column through the host; the stand-ins' entries move with their blocks. */
    @Override
    public int shiftColumn(int x, int z, int fromY, int dy) {
        int top = host.shiftColumn(x, z, fromY, dy);
        if (top != UNKNOWN) cells.shift(x, z, fromY, top, dy);
        return top;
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
        return !host.built(x, y, z) && host.convertible(x, y, z);
    }

    @Override
    public boolean buriable(int x, int y, int z) {
        return host.buriable(x, y, z);
    }

    /**
     * Rock that an alteration turns into a palette kind ({@link AlterationTable#product}, keyed on the
     * exact kind) is placed here, as natural ground only, and booked; the rest goes to the host's id
     * rules and plant routines, in the arrays given, compacted. A block the host alters by id keeps its
     * entry until a read finds its id changed.
     */
    @Override
    public void alter(int n, int[] xs, int[] ys, int[] zs, byte[] ops) {
        int places = 0, rest = 0;
        for (int i = 0; i < n; i++) {
            Alteration op = Alteration.of(ops[i]);
            BlockKind to = null;
            if (op == Alteration.CONTACT_AUREOLE || op == Alteration.CONTACT_INNER || op == Alteration.ARGILLIZE) {
                int id = host.paletteId(xs[i], ys[i], zs[i]);
                to = AlterationTable.product(op, kind(xs[i], ys[i], zs[i]), id < 0 ? null : Palette.ids().get(id));
            }
            if (to != null) {
                if (px == null || px.length < n) grow(n);
                px[places] = xs[i];
                py[places] = ys[i];
                pz[places] = zs[i];
                pk[places] = to;
                pm[places++] = MODE_CONVERT;
                // the host still burns what grows on it
            } else {
                if (rest != i) {
                    xs[rest] = xs[i];
                    ys[rest] = ys[i];
                    zs[rest] = zs[i];
                    ops[rest] = ops[i];
                }
                rest++;
            }
        }
        if (places > 0) place(places, px, py, pz, pk, pm);
        if (rest > 0) host.alter(rest, xs, ys, zs, ops);
    }

    /** The places an alteration makes, kept for the next call. Writer thread only, as everything here. */
    private int[] px, py, pz;
    private BlockKind[] pk;
    private byte[] pm;

    private void grow(int n) {
        px = new int[n];
        py = new int[n];
        pz = new int[n];
        pk = new BlockKind[n];
        pm = new byte[n];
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

    @Override
    public me.alex4386.typhon.core.plumbing.TectonicClassifier.Sample terrain(int x, int z) {
        return host.terrain(x, z);
    }

    @Override
    public int generatorHeight(int x, int z) {
        return host.generatorHeight(x, z);
    }

    @Override
    public me.alex4386.typhon.core.platform.Weather weather() {
        return host.weather();
    }
}
