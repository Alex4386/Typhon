package me.alex4386.typhon.core.plumbing;

/** Tests outside this package: a dike from the deep source whose tip has reached the surface, as {@code FissureTest} makes one. */
public final class DikeArrival {
    private DikeArrival() {}

    /**
     * A blade from the top of the source to just under the ground at (x, z), of that breadth and
     * opening, striking along (cos, sin) of {@code strikeRad}, arriving now.
     *
     * @param tipM the elevation of its tip (m), just under the ground
     * @return false while nobody has seen the ground there yet: call again after a tick
     */
    public static boolean arrive(Plumbing p, double x, double z, double tipM, double breadthM, double openingM, double strikeRad) {
        MeltSource source = p.source();
        Dike d = new Dike(999, source.magma());
        d.feed = ConduitState.SOURCE;
        d.baseX = d.tipX = x;
        d.baseZ = d.tipZ = z;
        d.baseM = source.topM();
        d.tipM = tipM;
        d.breadthM = breadthM;
        d.openingM = openingM;
        d.strikeRad = d.tipStrikeRad = strikeRad;
        p.arrive(d, source, p.domain());
        return d.state != Dike.State.ARRIVING;
    }
}
