package me.alex4386.typhon.core.stress;

/** Failed cells made by hand, for tests outside this package. */
public final class StressCellsFixture {
    private StressCellsFixture() {}

    /** A cell with origin block x, y, z that failed once; {@code open}: its plane gapes. */
    public static StressCells.Cell failed(StressCells cells, int x, int y, int z, boolean open) {
        StressCells.Cell c = cells.make(x, y, z);
        c.damage = 1;
        c.open = open;
        c.openingM = 0.01f;
        cells.changed(x, y, z);
        return c;
    }
}
