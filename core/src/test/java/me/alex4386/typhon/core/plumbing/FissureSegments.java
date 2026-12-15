package me.alex4386.typhon.core.plumbing;

/** For tests outside the plumbing: lays a conduit out as a fissure of segments along a strike. */
public final class FissureSegments {
    private FissureSegments() {}

    /**
     * Replaces the conduit's segments with {@code widths.length} segments of {@code lengthM} (one of
     * {@code lengthBlocks} blocks each), centred on its vent along the strike (cos, sin) in (x, z).
     */
    public static void lay(ConduitState c, double strikeRad, double lengthM, double lengthBlocks, double... widths) {
        c.segments.clear();
        c.strikeRad = strikeRad;
        double cos = Math.cos(strikeRad), sin = Math.sin(strikeRad);
        for (int i = 0; i < widths.length; i++) {
            double along = (i - (widths.length - 1) / 2.0) * lengthBlocks;
            c.segments.add(new Segment(c.ventX + 0.5 + along * cos, c.ventZ + 0.5 + along * sin, lengthM, 300, widths[i]));
        }
    }
}
