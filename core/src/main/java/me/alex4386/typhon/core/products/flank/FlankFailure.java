package me.alex4386.typhon.core.products.flank;

/**
 * A trial surface of a volcano's flank whose factor of safety fell below 1 (products plan P22e): the hand-off to the
 * debris avalanche of P23. P22 writes no blocks for it; what fails, and how, is P23's.
 *
 * <p>Coordinates are those of the search: metres, x along the world's x and y along its z ({@code block · m per
 * block}), z up. {@link #blockX} and {@link #blockZ} are the mass's centre in blocks.
 *
 * @param uid the volcano
 * @param cx the sphere's centre (m)
 * @param radius the sphere's radius (m)
 * @param factorOfSafety Bishop's simplified F of the surface (below 1)
 * @param slipDirection azimuth of slip (radians, counter-clockwise from +x towards +y, the world's +z)
 * @param volumeM3 volume of the mass above the surface
 * @param areaM2 horizontal area of the mass
 * @param weightN weight of the mass
 * @param columns active columns of the mass
 * @param cellM width of those columns (m)
 * @param flank the compass flank the mass lies on, as {@link FlankStability#flankName} gives it
 */
public record FlankFailure(long uid, double cx, double cy, double cz, double radius, double factorOfSafety, double slipDirection,
                           double volumeM3, double areaM2, double weightN, int columns, double cellM, int blockX, int blockZ, String flank) {}
