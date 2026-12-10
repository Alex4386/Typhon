package me.alex4386.typhon.core.plumbing;

/**
 * Who supplies magma and who opens conduits. Neither mode switches physics off: a body that exists
 * keeps cooling, crystallising, pressurising and, if it ruptures, sending dikes.
 */
public enum ControlMode {
    /** The user opens and closes conduits and feeds them an imposed flux; the site's deep supply is not applied. */
    MANUAL,
    /** The site's deep supply is applied and dikes open the conduits. */
    DYNAMICS
}
