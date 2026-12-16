package me.alex4386.typhon.core.products.pdc;

/**
 * What a density current breaks of a building, besides its glass (products plan P13). Pure: no world, no settings, no
 * randomness.
 *
 * <p>Spence et al. 2005 (NHESS 5, 1003; read) Table 7 gives the typical resistance of building elements to a flow's
 * dynamic pressure, after Spence et al. 2004b (not read). The classes a block of the game matches:
 * <ul>
 *   <li>old wooden door: 3.5 kPa (a wooden door);</li>
 *   <li>terracotta tile in-fill panel without a window: 5.5 kPa (terracotta);</li>
 *   <li>tuff masonry wall, 600 mm: 10–13 kPa (tuff);</li>
 *   <li>volcanic masonry wall, 600 mm: 20–26 kPa (basalt).</li>
 * </ul>
 * A range is taken at its middle; no dice (flag). Which block is which class is a judgement (flag), and a block is taken as
 * one such panel whatever its length (flag: Table 7's walls are 600 mm thick). Every other block a player placed
 * (stone, brick, wood, concrete) stands: Table 7 has no class for it, and its reinforced-concrete rows are whole buildings
 * (**verify**: Spence et al. 2004b, Zuccaro et al. 2008). Roofs have no class against a flow's pressure in either paper.
 *
 * <p>The papers give no effect of heat on doors and walls: only glass is weakened by the flow's temperature
 * ({@link Glass#breakPa}). The vulnerability curves behind Table 7 (Spence et al. 2005 Figs. 4 and 5) are printed as figures
 * only.
 */
public final class Walls {
    private Walls() {}

    /** Classes of a {@link Windows} entry. */
    public static final int GLASS = 0, PANE = 1, DOOR = 2, INFILL = 3, TUFF = 4, VOLCANIC = 5;

    /** Spence et al. 2005 Table 7 (Pa): an old wooden door. */
    public static final double DOOR_PA = 3500;
    /** Spence et al. 2005 Table 7 (Pa): a terracotta tile in-fill panel without a window. */
    public static final double INFILL_PA = 5500;
    /** Spence et al. 2005 Table 7 (Pa): a tuff masonry wall, 600 mm. */
    public static final double TUFF_LOW_PA = 10_000, TUFF_HIGH_PA = 13_000;
    /** Spence et al. 2005 Table 7 (Pa): a volcanic masonry wall, 600 mm. */
    public static final double VOLCANIC_LOW_PA = 20_000, VOLCANIC_HIGH_PA = 26_000;
    /** Where in a range of Table 7 the breaking pressure is taken: its middle. Flag. */
    public static final double RANGE_POINT = 0.5;

    /** The pressure (Pa) at which a block of the class breaks in a current at {@code tempC}. */
    public static double breakPa(int kind, double tempC) {
        return switch (kind) {
            case GLASS, PANE -> Glass.breakPa(tempC);
            case DOOR -> DOOR_PA;
            case INFILL -> INFILL_PA;
            case TUFF -> TUFF_LOW_PA + RANGE_POINT * (TUFF_HIGH_PA - TUFF_LOW_PA);
            case VOLCANIC -> VOLCANIC_LOW_PA + RANGE_POINT * (VOLCANIC_HIGH_PA - VOLCANIC_LOW_PA);
            default -> Double.POSITIVE_INFINITY;
        };
    }

    /** Whether a load (Pa) on a block's face in a current at {@code tempC} breaks it. */
    public static boolean breaks(int kind, double loadPa, double tempC) {
        return loadPa > 0 && loadPa >= breakPa(kind, tempC);
    }

    /** Whether the class's block is glass (its debris is glass, {@link Glass#SILICA_WT}). */
    public static boolean glass(int kind) {
        return kind == GLASS || kind == PANE;
    }

    /**
     * Share of a block's volume that joins the deposit when it breaks: glass by {@link Glass}; a masonry block whole; a
     * wooden door nothing (flag: its wood is not tephra and the deposit has no wood).
     */
    public static double share(int kind) {
        return switch (kind) {
            case GLASS -> Glass.BLOCK_SHARE;
            case PANE -> Glass.PANE_SHARE;
            case INFILL, TUFF, VOLCANIC -> 1;
            default -> 0;
        };
    }

    /** Density of the broken block's solid (kg/m³): glass {@link Glass#DENSITY}; masonry as a lithic clast (flag). */
    public static double density(int kind) {
        return glass(kind) ? Glass.DENSITY : me.alex4386.typhon.core.products.BombField.LITHIC_DENSITY;
    }

    /**
     * The class of a block by the path of its id (no namespace), or −1 where nothing breaks it. Full blocks only for
     * masonry: slabs, stairs and walls are left (flag).
     */
    public static int kind(String id) {
        if (id.contains("glass")) return id.endsWith("_pane") ? PANE : GLASS;
        if (id.endsWith("_door")) return id.contains("iron") || id.contains("copper") ? -1 : DOOR;
        if (id.endsWith("_slab") || id.endsWith("_stairs") || id.endsWith("_wall")) return -1;
        if (id.equals("terracotta") || id.endsWith("_terracotta")) return INFILL;
        if (id.equals("tuff") || id.equals("polished_tuff") || id.equals("chiseled_tuff") || id.equals("tuff_bricks") || id.equals("chiseled_tuff_bricks"))
            return TUFF;
        if (id.equals("basalt") || id.equals("polished_basalt") || id.equals("smooth_basalt")) return VOLCANIC;
        return -1;
    }

    /**
     * The faces a door shows to a flow: its broad sides. A closed door facing along x lies across x and shows its x sides;
     * an open one swings a quarter turn and shows its z sides. Taken when the door is reported (flag: a door opened later
     * keeps the faces it had).
     */
    public static int doorFaces(boolean facingAlongX, boolean open) {
        return facingAlongX != open ? Windows.EAST | Windows.WEST : Windows.SOUTH | Windows.NORTH;
    }
}
