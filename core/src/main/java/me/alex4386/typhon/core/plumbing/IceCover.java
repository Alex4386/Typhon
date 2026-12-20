package me.alex4386.typhon.core.plumbing;

/**
 * The snow and ice over the ground (products P26d): what a vent under a glacier erupts under, and the blocks its ice
 * cauldron sinks by. The products' glacier ({@code products.lahar.Glacier}) gives it; none until one is set. Used on the
 * world's thread.
 */
public interface IceCover {
    /**
     * The snow and ice at the top of a column: its SNOW and ICE blocks from its floor down, as {@code ice << 16 | snow}.
     * 0 where its floor is neither, or the column is not read yet (it is asked for; never a synchronous read).
     */
    int frozen(int x, int z);

    /**
     * The density of the top block of a column's snow and ice (kg/m³): {@link #FIRN} or {@link #ICE}; 0 where its floor is
     * neither, negative where the column is not read now.
     */
    double top(int x, int z);

    /** Sinks the top block of a column's snow and ice (it goes; the alteration class writes it); false where it cannot now. */
    boolean sink(int x, int z);

    /** The ice's temperature at a column (°C): the air's over it, at most 0. */
    double iceC(int x, int z);

    /**
     * A vent's vault, told at each step of its conduit (products P26e): its water drains under the ice along Shreve's
     * potential, in floods when the seal floats, also after the eruption ends. None by default: the vault keeps its water.
     */
    default void vault(int ventX, int ventZ, SubglacialVault vault, me.alex4386.typhon.core.settings.GeoScale scale) {}

    /** Density of an ICE block (kg/m³): glacier ice (owner decision 11 of P26). */
    double ICE = 917;
    /** Density of a SNOW block (kg/m³): firn (owner decision 11 of P26, flag). */
    double FIRN = 550;

    /** Blocks of a {@link #frozen} count, snow and ice together. */
    static int blocks(int frozen) {
        return (frozen & 0xFFFF) + (frozen >>> 16);
    }

    /** The frozen water a {@link #frozen} count holds (kg per m² of ground) at {@code metresPerBlock}. */
    static double kgPerM2(int frozen, double metresPerBlock) {
        return ((frozen & 0xFFFF) * FIRN + (frozen >>> 16) * ICE) * metresPerBlock;
    }

    IceCover NONE = new IceCover() {
        @Override
        public int frozen(int x, int z) {
            return 0;
        }

        @Override
        public double top(int x, int z) {
            return 0;
        }

        @Override
        public boolean sink(int x, int z) {
            return false;
        }

        @Override
        public double iceC(int x, int z) {
            return 0;
        }
    };
}
