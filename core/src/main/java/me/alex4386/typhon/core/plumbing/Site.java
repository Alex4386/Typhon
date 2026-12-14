package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.physics.Magma;

/**
 * Where a volcano's magma comes from: the column over its deep source, what that source is fed
 * with, and the direction of the regional stress there. The world-bottom lava layer is the top of
 * the deep melt everywhere, but it is a source only at a site. The supply rate is the volcano's
 * {@code plumbing.supply}.
 */
public final class Site {
    public final long uid;
    /** Block column of the source's centre. */
    public int x, z;
    /** The magma that arrives from depth: a boundary condition. */
    public Magma supply;
    /**
     * Strike of dikes on flat ground with no body to radiate from (rad, from +x towards +z): a
     * stand-in for the regional stress, derived once from the site's uid and never drawn per event.
     */
    public double stressAzimuthRad;
    /** The crust over the site, from block kinds; uniform generic crust until its column was read. */
    public CrustColumn crust;
    /** Whether {@link #crust} came from blocks. */
    public boolean crustObserved;
    /** The tectonic setting the world's terrain says the site is in, read once when the volcano was made; null if it told nothing. */
    public TectonicSetting inferred;
    /**
     * Cl and F of the supply set by {@code source.chlorine} and {@code source.fluorine} (wt%); NaN: what
     * the setting's mantle melt carries ({@link MantleMelting#supply}). F varies strongly by volcano
     * (Witham et al. 2005), so a site may carry its own.
     */
    public double chlorineWt = Double.NaN, fluorineWt = Double.NaN;

    public Site(long uid, int x, int z, Magma supply) {
        this.uid = uid;
        this.x = x;
        this.z = z;
        this.supply = supply;
        this.stressAzimuthRad = azimuth(uid);
    }

    /** A direction in [0, π) from a hash of the uid (SplitMix64 finaliser). */
    public static double azimuth(long uid) {
        long h = uid * 0x9E3779B97F4A7C15L;
        h = (h ^ h >>> 30) * 0xBF58476D1CE4E5B9L;
        h = (h ^ h >>> 27) * 0x94D049BB133111EBL;
        h ^= h >>> 31;
        return (h >>> 11) * 0x1.0p-53 * Math.PI;
    }
}
