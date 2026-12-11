package me.alex4386.typhon.core.plumbing;

import java.util.Locale;

/**
 * Who supplies magma and who starts and ends eruptions. No mode switches physics off: a body that
 * exists keeps cooling, crystallising and pressurising in every mode.
 */
public enum ControlMode {
    /** The site's deep supply is applied, dikes open conduits, and physics starts and ends every eruption. */
    DYNAMICS,
    /**
     * The site's deep supply is applied, but no body erupts by itself: no dike leaves a body and no
     * conduit opens unless a user asks. A user starts an eruption by naming a style; the style solver
     * finds the configuration, the conduit calculation runs it, and physics (or {@code stop}) ends it.
     */
    GUIDED,
    /**
     * No supply; the user starts and stops eruptions. A start holds the body under the vent at the
     * pressure that gives the asked flux and refills it from below by what erupts, until stop.
     */
    MANUAL;

    /** The name in files and commands: {@code dynamics}, {@code guided}, {@code manual}. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The mode of that name (any case), or null. */
    public static ControlMode of(String id) {
        for (ControlMode m : values()) if (m.id().equalsIgnoreCase(id)) return m;
        return null;
    }

    /** Whether the site's deep supply is applied. */
    public boolean supplied() {
        return this != MANUAL;
    }

    /** Whether bodies may send dikes and open conduits by themselves. */
    public boolean selfErupting() {
        return this == DYNAMICS;
    }
}
