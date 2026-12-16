package me.alex4386.typhon.core.plumbing;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The acceptance of the coarse sprint: on the default site ({@link CoarseSprintTest#site}) it matches
 * the exact model within its tolerances.
 */
class CoarseSprintAcceptanceTest {
    /**
     * Years of the comparison: the body has grown through three cell layers by then, so the column's
     * melting of its roof is checked as well as its first body. {@link CoarseSprintEarlyAcceptanceTest}
     * checks 300 y, when the body still fills one layer.
     */
    static final double YEARS = 600;

    /** Molten volume, the depth of the highest roof under the surface, and the volume-weighted temperature of the bodies. */
    record Bodies(double volumeM3, double depthM, double temperatureC) {
        static Bodies of(PlumbingRig rig) {
            Plumbing p = rig.plumbing;
            double v = 0, top = Double.NEGATIVE_INFINITY, t = 0;
            for (Reservoir r : p.reservoirs()) {
                v += r.volumeM3;
                t += r.volumeM3 * r.magma.temperatureC();
                top = Math.max(top, r.topM);
            }
            return new Bodies(v, p.site().crust.surfaceM() - top, t / v);
        }
    }

    @Tag("long")
    @Test
    void matchesTheExactModelWithinItsTolerances() {
        check(YEARS);
    }

    /** Runs the exact and the coarse model on the default site for the years, and holds the coarse one to its tolerances. */
    static void check(double years) {
        PlumbingRig exact = CoarseSprintTest.site();
        exact.sprint(years);
        PlumbingRig coarse = CoarseSprintTest.site();
        coarse.coarse(years);
        coarse.run(200, 1); // the cells written back are labelled into bodies
        Bodies e = Bodies.of(exact), c = Bodies.of(coarse);
        System.out.printf("exact %s, %d eruptions%ncoarse %s, %d eruptions%n", e, exact.plumbing.agedEruptions().size(), c, coarse.plumbing.agedEruptions().size());
        System.out.printf("exact: %d footprint sections, %d heat sections in memory%n", exact.heat.coverAllocated(), exact.heat.sectionCount());
        assertTrue(e.volumeM3() > 0 && c.volumeM3() > 0, "both hold a body");
        double ratio = c.volumeM3() / e.volumeM3();
        assertTrue(ratio <= Plumbing.COARSE_VOLUME_FACTOR && ratio >= 1 / Plumbing.COARSE_VOLUME_FACTOR, "volume: " + ratio);
        double depth = c.depthM() / e.depthM();
        assertTrue(depth <= Plumbing.COARSE_VOLUME_FACTOR && depth >= 1 / Plumbing.COARSE_VOLUME_FACTOR, "depth: " + depth);
        assertEquals(e.temperatureC(), c.temperatureC(), Plumbing.COARSE_TEMPERATURE_K, "mean temperature");
        int ne = exact.plumbing.agedEruptions().size(), nc = coarse.plumbing.agedEruptions().size();
        assertTrue(Math.abs(nc - ne) <= Math.max(1, Plumbing.COARSE_ERUPTION_SHARE * ne), "eruptions: " + nc + " against " + ne);
        assertEquals(years, coarse.plumbing.ageS / Plumbing.YEAR_S, 0.01);
        assertEquals(0, coarse.volumeGap(), 1e-6 * coarse.plumbing.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), "the volume books close");
    }
}
