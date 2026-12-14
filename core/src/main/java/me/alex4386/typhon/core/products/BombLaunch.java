package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.physics.Column;

/**
 * One drawn bomb (products plan P4): what the display tier hands to the displays and the mod.
 *
 * @param x,y,z          the block column it leaves from and the top of the vent there; it starts at the column's centre
 * @param metresPerBlock the vent's scale
 * @param diameterM,densityKgPerM3,drag the clast; {@code speedMPerS}, {@code polarRad}, {@code azimuthRad} its launch
 * @param reducedDragM   Eject!'s reduced-drag reach
 * @param temperatureC   at launch; {@code glowS}: physical seconds its surface stays over the Draper point
 * @param landYM         where it lands, over the launch point (m)
 * @param secondsPerTick physical seconds a display tick stands for
 * @param air            the air it flew through
 * @param path           its flight, offsets from the launch point (m) at every display tick ({@link BombFlight#path})
 * @param silicaWt       of its magma: which rock it shows cold
 * @param tick           the server tick it was launched
 */
public record BombLaunch(long uid, String vent, int x, int y, int z, double metresPerBlock, double diameterM, double densityKgPerM3,
                         double drag, double speedMPerS, double polarRad, double azimuthRad, double reducedDragM, double temperatureC,
                         double glowS, double landYM, double secondsPerTick, Column.Air air, float[] path, double silicaWt, long tick) {
    /** Display ticks of the flight. */
    public int ticks() {
        return BombFlight.ticks(path);
    }

    /** Highest point of the flight over the launch point (m). */
    public double apexM() {
        double top = 0;
        for (int i = 1; i < path.length; i += 3) top = Math.max(top, path[i]);
        return top;
    }
}
