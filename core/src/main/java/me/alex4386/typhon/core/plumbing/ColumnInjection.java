package me.alex4386.typhon.core.plumbing;

/**
 * Where an eruption column leaves what it carries above the tropopause: the hook of the upper gas layer
 * (products plan P24, owner decision D25). The plumbing books it here once per step of an erupting
 * vent; nothing in the surface fields gets that share.
 */
@FunctionalInterface
public interface ColumnInjection {
    /**
     * Mass a column put into the stratosphere over one step.
     *
     * @param vent the vent's name; x, z its block column
     * @param baseM,topM the layer it went into, metres above the datum (the umbrella above the tropopause)
     * The gases in kg. The ash is not here: all of it falls as tephra (products P6), and what the fall
     * carries past the tephra raster's domain is booked there.
     */
    record Lofted(String vent, int x, int z, double baseM, double topM, double h2oKg, double co2Kg, double so2Kg,
                  double h2sKg, double hclKg, double hfKg) {}

    void inject(Lofted lofted);

    ColumnInjection NONE = l -> {};
}
