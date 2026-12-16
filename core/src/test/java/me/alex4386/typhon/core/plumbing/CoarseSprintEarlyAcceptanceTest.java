package me.alex4386.typhon.core.plumbing;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * {@link CoarseSprintAcceptanceTest} at 300 y, while the body still fills the bottom cell layer: the
 * coarse column holds the same body on the way, not only at the end. Its own class, so that the two
 * long runs go to separate forks.
 */
class CoarseSprintEarlyAcceptanceTest {
    @Tag("long")
    @Test
    void matchesTheExactModelAt300Years() {
        CoarseSprintAcceptanceTest.check(300);
    }
}
