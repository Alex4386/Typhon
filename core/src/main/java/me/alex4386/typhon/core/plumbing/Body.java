package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;

/** A body that holds magma under pressure and can give it to a dike or take it back: the deep source, or a reservoir. */
public interface Body {
    /** 0 for the deep source, else the reservoir's id. */
    int bodyId();

    Magma magma();

    double overpressurePa();

    /** V β with the gas (m³/Pa). */
    double capacityM3PerPa();

    /** Removes volume; the pressure falls by what the capacity says. */
    void take(double m3);

    /** Adds volume of a magma; it mixes in. */
    void give(double m3, Magma magma);

    /** Elevation of the top of the body (m over the datum), and its horizontal extent (m). */
    double topM();

    double breadthM();

    /** Centre of the body, in blocks. */
    double centreX();

    double centreZ();
}
